//! The hub's pinned TLS: a self-signed certificate made on first start with rcgen and kept in the
//! data dir (`cert.der`, `key.der`). Phones and the TV trust exactly its SHA-256 fingerprint, the
//! same model as the PC's home-network listener (`lan_tls.rs`).

use crate::files::{hex, write_atomic, write_private};
use axum::{Router, extract::ConnectInfo};
use hyper::{Request, body::Incoming, server::conn::http1, service::service_fn};
use hyper_util::rt::{TokioIo, TokioTimer};
use rcgen::{CertificateParams, DnType, KeyPair};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
use sha2::{Digest, Sha256};
use std::path::Path;
use std::sync::Arc;
use std::time::Duration;
use tokio::net::TcpListener;
use tokio::sync::Semaphore;
use tokio_rustls::TlsAcceptor;
use tower::Service;

const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);
const HEADER_TIMEOUT: Duration = Duration::from_secs(15);
const MAX_CONNECTIONS: usize = 128;

pub struct HubTls {
    fingerprint: String,
    config: Arc<rustls::ServerConfig>,
}

fn build_config(cert_der: &[u8], key_der: &[u8]) -> Result<Arc<rustls::ServerConfig>, String> {
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let mut config = rustls::ServerConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|e| e.to_string())?
        .with_no_client_auth()
        .with_single_cert(
            vec![CertificateDer::from(cert_der.to_vec())],
            PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(key_der.to_vec())),
        )
        .map_err(|e| e.to_string())?;
    config.alpn_protocols = vec![b"http/1.1".to_vec()];
    Ok(Arc::new(config))
}

fn key_matches_cert(cert_der: &[u8], key_der: &[u8]) -> bool {
    let Ok(pair) = KeyPair::try_from(key_der) else {
        return false;
    };
    let public = pair.public_key_raw();
    !public.is_empty() && cert_der.windows(public.len()).any(|w| w == public)
}

fn generate() -> Result<(Vec<u8>, Vec<u8>), String> {
    let key_pair = KeyPair::generate().map_err(|e| e.to_string())?;
    let mut params =
        CertificateParams::new(vec!["kynthos-hub.local".to_string()]).map_err(|e| e.to_string())?;
    params
        .distinguished_name
        .push(DnType::CommonName, "Kynthos hub");
    params.not_before = rcgen::date_time_ymd(2025, 1, 1);
    params.not_after = rcgen::date_time_ymd(2125, 1, 1);
    let cert = params.self_signed(&key_pair).map_err(|e| e.to_string())?;
    Ok((cert.der().to_vec(), key_pair.serialize_der()))
}

/// SHA-256 of a DER certificate as 64 lowercase hex characters.
pub fn fingerprint_of(cert_der: &[u8]) -> String {
    hex(&Sha256::digest(cert_der))
}

impl HubTls {
    fn from_parts(cert_der: &[u8], key_der: &[u8]) -> Result<Self, String> {
        Ok(Self {
            fingerprint: fingerprint_of(cert_der),
            config: build_config(cert_der, key_der)?,
        })
    }

    /// Loads the saved certificate, or makes one when it is missing or does not match its key.
    pub fn load_or_create(data: &Path) -> Result<Self, String> {
        let (cert_path, key_path) = (data.join("cert.der"), data.join("key.der"));
        if let (Ok(cert), Ok(key)) = (std::fs::read(&cert_path), std::fs::read(&key_path))
            && key_matches_cert(&cert, &key)
            && let Ok(tls) = Self::from_parts(&cert, &key)
        {
            return Ok(tls);
        }
        let (cert, key) = generate()?;
        // Key first: a certificate without its key is useless, the other way round is harmless.
        write_private(&key_path, &key).map_err(|e| e.to_string())?;
        write_atomic(&cert_path, &cert).map_err(|e| e.to_string())?;
        Self::from_parts(&cert, &key)
    }

    pub fn fingerprint(&self) -> &str {
        &self.fingerprint
    }

    pub fn acceptor(&self) -> TlsAcceptor {
        TlsAcceptor::from(self.config.clone())
    }
}

/// Serves `router` over TLS on `listener` for ever. Slow clients are cut off and the number of
/// open connections is capped.
pub async fn serve_tls(listener: TcpListener, acceptor: TlsAcceptor, router: Router) {
    let permits = Arc::new(Semaphore::new(MAX_CONNECTIONS));
    loop {
        let (tcp, peer) = match listener.accept().await {
            Ok(pair) => pair,
            Err(e) => {
                tracing::warn!("hub could not accept: {e}");
                tokio::time::sleep(Duration::from_millis(100)).await;
                continue;
            }
        };
        let Ok(permit) = permits.clone().try_acquire_owned() else {
            continue;
        };
        let acceptor = acceptor.clone();
        let router = router.clone();
        tokio::spawn(async move {
            let _permit = permit;
            let Ok(Ok(stream)) =
                tokio::time::timeout(HANDSHAKE_TIMEOUT, acceptor.accept(tcp)).await
            else {
                return;
            };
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
            if let Err(e) = conn.serve_connection(TokioIo::new(stream), service).await {
                tracing::debug!("hub connection from {peer} ended: {e}");
            }
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::files::tests::temp_dir;

    #[test]
    fn the_certificate_is_made_once_and_then_reused() {
        let dir = temp_dir("tls");
        let first = HubTls::load_or_create(&dir).unwrap();
        let again = HubTls::load_or_create(&dir).unwrap();
        assert_eq!(first.fingerprint(), again.fingerprint());
        assert_eq!(first.fingerprint().len(), 64);
        assert!(
            first
                .fingerprint()
                .bytes()
                .all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
        );
    }

    #[test]
    fn a_foreign_key_makes_a_new_certificate() {
        let dir = temp_dir("tls-foreign");
        let first = HubTls::load_or_create(&dir).unwrap();
        let (_, other_key) = generate().unwrap();
        std::fs::write(dir.join("key.der"), other_key).unwrap();
        let second = HubTls::load_or_create(&dir).unwrap();
        assert_ne!(first.fingerprint(), second.fingerprint());
    }
}
