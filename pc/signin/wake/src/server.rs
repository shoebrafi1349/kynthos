//! Listens on the right addresses until somebody has signed in.

use crate::net::{Place, may_talk, places};
use crate::rules::Rules;
use axum::Router;
use hyper::server::conn::http1;
use hyper_util::rt::{TokioIo, TokioTimer};
use hyper_util::service::TowerToHyperService;
use kynthos_unlock::proof::from_hex;
use std::collections::{BTreeMap, HashMap};
use std::io;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;
use tokio::io::{AsyncRead, AsyncWrite};
use tokio::net::TcpListener;
use tokio::sync::Semaphore;
use tokio::task::JoinHandle;
use tokio_rustls::TlsAcceptor;
use tokio_rustls::rustls::ServerConfig;
use tokio_rustls::rustls::crypto::CryptoProvider;
use tokio_rustls::rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};

const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);
const HEADER_TIMEOUT: Duration = Duration::from_secs(10);
/// A phone needs a few short requests, never a long one.
const CONNECTION_TIMEOUT: Duration = Duration::from_secs(60);
const MAX_CONNECTIONS: usize = 32;
/// So one device cannot take all of them.
const MAX_PER_ADDRESS: usize = 6;
const LOOK_EVERY: Duration = Duration::from_secs(1);
/// So the phone can still read "unlocked". Then the port is free for Kynthos.
const LINGER: Duration = Duration::from_secs(5);

/// The same one as in Kynthos, so phones meet the same TLS. Newer versions mark it only for having no post-quantum keys.
#[allow(deprecated)]
pub fn crypto() -> Arc<CryptoProvider> {
    Arc::new(tokio_rustls::rustls::crypto::ring::default_provider())
}

pub fn tls_from(cert: &str, key: &str) -> io::Result<TlsAcceptor> {
    let bad = || io::Error::other("the certificate is not readable");
    let cert = CertificateDer::from(from_hex(cert).ok_or_else(bad)?);
    let key = PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(from_hex(key).ok_or_else(bad)?));
    let mut config = ServerConfig::builder_with_provider(crypto())
        .with_safe_default_protocol_versions()
        .map_err(io::Error::other)?
        .with_no_client_auth()
        .with_single_cert(vec![cert], key)
        .map_err(io::Error::other)?;
    config.alpn_protocols = vec![b"http/1.1".to_vec()];
    Ok(TlsAcceptor::from(Arc::new(config)))
}

async fn talk<S: AsyncRead + AsyncWrite + Unpin + Send + 'static>(stream: S, router: Router) {
    let connection = http1::Builder::new()
        .timer(TokioTimer::new())
        .header_read_timeout(HEADER_TIMEOUT)
        .serve_connection(TokioIo::new(stream), TowerToHyperService::new(router));
    let _ = tokio::time::timeout(CONNECTION_TIMEOUT, connection).await;
}

pub async fn serve(
    listener: TcpListener,
    place: Place,
    tls: TlsAcceptor,
    router: Router,
    room: Arc<Semaphore>,
) {
    let mut busy: HashMap<IpAddr, Arc<Semaphore>> = HashMap::new();
    loop {
        let Ok((stream, peer)) = listener.accept().await else {
            tokio::time::sleep(Duration::from_millis(100)).await;
            continue;
        };
        if !may_talk(place, peer.ip()) {
            continue;
        }
        busy.retain(|_, own| own.available_permits() < MAX_PER_ADDRESS);
        let own = busy
            .entry(peer.ip())
            .or_insert_with(|| Arc::new(Semaphore::new(MAX_PER_ADDRESS)))
            .clone();
        let Ok(own) = own.try_acquire_owned() else {
            continue;
        };
        let Ok(permit) = room.clone().try_acquire_owned() else {
            continue;
        };
        let (tls, router) = (tls.clone(), router.clone());
        tokio::spawn(async move {
            let _held = (permit, own);
            match place {
                Place::Tailscale(_) => talk(stream, router).await,
                Place::Home(_) => {
                    let hello = tokio::time::timeout(HANDSHAKE_TIMEOUT, tls.accept(stream));
                    if let Ok(Ok(stream)) = hello.await {
                        talk(stream, router).await;
                    }
                }
            }
        });
    }
}

fn address(place: Place) -> Ipv4Addr {
    match place {
        Place::Home(ip) | Place::Tailscale(ip) => ip,
    }
}

/// Runs until `stop` is set, or a little after somebody signed in. Wi-Fi and Tailscale can come up late and change.
pub async fn run(rules: Arc<Rules>, router: Router, stop: Arc<AtomicBool>) -> io::Result<()> {
    let trust = &rules.trust;
    let tls = tls_from(&trust.cert, &trust.cert_key)?;
    let room = Arc::new(Semaphore::new(MAX_CONNECTIONS));
    let mut open: BTreeMap<Place, JoinHandle<()>> = BTreeMap::new();
    while !stop.load(Ordering::SeqCst) {
        let asked = rules.clone();
        let somebody = tokio::task::spawn_blocking(move || asked.somebody_signed_in()).await;
        // Early in a start Windows cannot say yet. That is no reason to give up.
        if let Ok(Some(true)) = somebody {
            tokio::time::sleep(LINGER).await;
            break;
        }
        // A failed look says nothing about the addresses: keep what is open.
        if let Ok(found) = if_addrs::get_if_addrs() {
            let list: Vec<_> = found
                .into_iter()
                .map(|a| (a.name.clone(), a.ip()))
                .collect();
            let wanted = places(&list, trust.away);
            open.retain(|place, task| {
                let keep = wanted.contains(place) && !task.is_finished();
                if !keep {
                    task.abort();
                }
                keep
            });
            for place in wanted {
                if open.contains_key(&place) {
                    continue;
                }
                let at = SocketAddr::from((address(place), trust.port));
                if let Ok(listener) = TcpListener::bind(at).await {
                    let task = serve(listener, place, tls.clone(), router.clone(), room.clone());
                    open.insert(place, tokio::spawn(task));
                }
            }
        }
        tokio::time::sleep(LOOK_EVERY).await;
    }
    for task in open.values() {
        task.abort();
    }
    Ok(())
}
