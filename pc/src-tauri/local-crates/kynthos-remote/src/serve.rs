//! The accept loop every listener shares (home network with TLS, Tailscale and localhost in
//! plain HTTP): handshake and header timeouts, a cap on open connections, and a cap per peer
//! address so one host cannot use up every place (security review items L4, M2 and H1).

use axum::{Router, extract::ConnectInfo};
use hyper::{Request, body::Incoming, server::conn::http1, service::service_fn};
use hyper_util::rt::{TokioIo, TokioTimer};
use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::net::TcpListener;
use tokio::sync::Semaphore;
use tokio_rustls::TlsAcceptor;
use tower::Service;
use tracing::warn;

/// How long a client gets to finish the TLS handshake.
pub const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);
/// How long a client gets to send the request headers.
pub const HEADER_TIMEOUT: Duration = Duration::from_secs(15);
/// Connections served at once on one listener.
pub const MAX_CONNECTIONS: usize = 128;
/// Connections one peer address may hold at once on one listener. A phone with widgets, event
/// streams and a stream running held 6 to 13; the Android app now shares one connection pool.
pub const MAX_CONNECTIONS_PER_ADDRESS: usize = 32;

/// Counts things in flight per address (connections, or public pairing requests).
pub struct AddressGate {
    limit: usize,
    counts: Mutex<HashMap<IpAddr, usize>>,
}

/// Frees the place when dropped.
pub struct GatePlace {
    gate: Arc<AddressGate>,
    ip: IpAddr,
}

impl Drop for GatePlace {
    fn drop(&mut self) {
        if let Ok(mut counts) = self.gate.counts.lock()
            && let Some(n) = counts.get_mut(&self.ip)
        {
            *n = n.saturating_sub(1);
            if *n == 0 {
                counts.remove(&self.ip);
            }
        }
    }
}

impl AddressGate {
    pub fn new(limit: usize) -> Arc<Self> {
        Arc::new(Self {
            limit,
            counts: Mutex::new(HashMap::new()),
        })
    }

    /// A place for `ip`, or `None` when it already holds `limit` of them.
    pub fn enter(self: &Arc<Self>, ip: IpAddr) -> Option<GatePlace> {
        let mut counts = self.counts.lock().ok()?;
        let n = counts.entry(ip).or_insert(0);
        if *n >= self.limit {
            return None;
        }
        *n += 1;
        Some(GatePlace {
            gate: self.clone(),
            ip,
        })
    }
}

/// What differs between listeners.
#[derive(Default, Clone)]
pub struct ServeOptions {
    /// Wraps every connection in TLS when set.
    pub tls: Option<TlsAcceptor>,
    /// Peers this listener answers; a connection from any other address is closed at once.
    pub peer_ok: Option<fn(IpAddr) -> bool>,
}

/// Serves `router` on `listener` until the task is dropped.
pub async fn serve(listener: TcpListener, router: Router, options: ServeOptions) {
    let permits = Arc::new(Semaphore::new(MAX_CONNECTIONS));
    let per_address = AddressGate::new(MAX_CONNECTIONS_PER_ADDRESS);
    loop {
        let (tcp, peer) = match listener.accept().await {
            Ok(pair) => pair,
            Err(e) => {
                warn!("Kynthos listener could not accept: {e}");
                tokio::time::sleep(Duration::from_millis(100)).await;
                continue;
            }
        };
        if options.peer_ok.is_some_and(|ok| !ok(peer.ip())) {
            continue;
        }
        let Some(place) = per_address.enter(peer.ip()) else {
            continue;
        };
        let Ok(permit) = permits.clone().try_acquire_owned() else {
            continue;
        };
        let tls = options.tls.clone();
        let router = router.clone();
        tokio::spawn(async move {
            let _held = (place, permit);
            match tls {
                Some(acceptor) => {
                    let Ok(Ok(stream)) =
                        tokio::time::timeout(HANDSHAKE_TIMEOUT, acceptor.accept(tcp)).await
                    else {
                        return;
                    };
                    run_connection(TokioIo::new(stream), router, peer).await;
                }
                None => run_connection(TokioIo::new(tcp), router, peer).await,
            }
        });
    }
}

async fn run_connection<T>(io: TokioIo<T>, router: Router, peer: SocketAddr)
where
    T: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + Send + 'static,
{
    let service = service_fn(move |mut req: Request<Incoming>| {
        let mut router = router.clone();
        async move {
            req.extensions_mut().insert(ConnectInfo(peer));
            router.call(req).await
        }
    });
    let mut conn = http1::Builder::new();
    conn.timer(TokioTimer::new())
        .header_read_timeout(HEADER_TIMEOUT);
    if let Err(e) = conn.serve_connection(io, service).await {
        tracing::debug!("Kynthos connection from {peer} ended: {e}");
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    #[test]
    fn one_address_cannot_hold_more_than_its_share() {
        let gate = AddressGate::new(2);
        let a: IpAddr = [10, 0, 0, 1].into();
        let b: IpAddr = [10, 0, 0, 2].into();
        let first = gate.enter(a).unwrap();
        let _second = gate.enter(a).unwrap();
        assert!(gate.enter(a).is_none(), "a third place for one address");
        assert!(gate.enter(b).is_some(), "another address is not affected");
        drop(first);
        assert!(gate.enter(a).is_some(), "a freed place can be used again");
    }

    fn app() -> Router {
        Router::new().route("/ping", axum::routing::get(|| async { "pong" }))
    }

    async fn get(addr: SocketAddr) -> String {
        let mut tcp = tokio::net::TcpStream::connect(addr).await.unwrap();
        tcp.write_all(b"GET /ping HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
            .await
            .unwrap();
        let mut out = String::new();
        let _ = tokio::time::timeout(Duration::from_secs(2), tcp.read_to_string(&mut out)).await;
        out
    }

    #[tokio::test]
    async fn a_plain_listener_answers_and_a_refused_peer_gets_nothing() {
        let open = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let open_addr = open.local_addr().unwrap();
        let task = tokio::spawn(serve(open, app(), ServeOptions::default()));
        assert!(get(open_addr).await.contains("pong"));
        task.abort();

        let closed = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let closed_addr = closed.local_addr().unwrap();
        let options = ServeOptions {
            tls: None,
            peer_ok: Some(|_| false),
        };
        let task = tokio::spawn(serve(closed, app(), options));
        assert!(!get(closed_addr).await.contains("pong"));
        task.abort();
    }

    #[test]
    fn one_phone_may_hold_32_connections_within_the_listener_total() {
        assert_eq!(MAX_CONNECTIONS_PER_ADDRESS, 32);
        assert_eq!(MAX_CONNECTIONS, 128);
    }

    #[tokio::test]
    async fn a_peer_over_its_connection_cap_is_dropped_while_others_keep_working() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let task = tokio::spawn(serve(listener, app(), ServeOptions::default()));
        // Hold the whole per-address share with idle connections.
        let mut held = Vec::new();
        for _ in 0..MAX_CONNECTIONS_PER_ADDRESS {
            held.push(tokio::net::TcpStream::connect(addr).await.unwrap());
        }
        tokio::time::sleep(Duration::from_millis(200)).await;
        assert!(!get(addr).await.contains("pong"), "the extra one is cut");
        drop(held);
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert!(get(addr).await.contains("pong"), "places come back");
        task.abort();
    }
}
