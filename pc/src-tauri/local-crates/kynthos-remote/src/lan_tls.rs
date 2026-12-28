//! Pinned TLS for the home-network listener (and only that one).
//!
//! Kynthos makes a self-signed certificate for this install. The private key lives with the other
//! secrets (Windows Credential Manager); the certificate (public) is kept in `remote\lan-cert.der`.
//! The SHA-256 of the certificate (`fp`, 64 lowercase hex characters) goes into the QR link and
//! the mDNS record, and a phone or TV trusts exactly that certificate and nothing else.
//! The Tailscale and localhost listeners stay plain HTTP (Tailscale encrypts its own traffic).

use axum::Router;
use rcgen::{CertificateParams, DnType, KeyPair};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
use sha2::{Digest, Sha256};
use std::path::Path;
use std::sync::{Arc, Mutex};
use tokio::net::TcpListener;
use tokio_rustls::TlsAcceptor;
use tracing::{info, warn};

/// Where the private key lives (a trait so tests use memory).
pub trait KeyStore: Send + Sync {
    fn load(&self) -> Result<Option<String>, String>;
    fn save(&self, key_hex: &str) -> Result<(), String>;
}

/// Windows Credential Manager, target `kynthos-lan-tls-key.kynthos`.
pub struct CredentialKeyStore;

impl KeyStore for CredentialKeyStore {
    fn load(&self) -> Result<Option<String>, String> {
        kynthos_apollo::credentials::lan_tls_key().map_err(|e| e.to_string())
    }

    fn save(&self, key_hex: &str) -> Result<(), String> {
        kynthos_apollo::credentials::set_lan_tls_key(key_hex).map_err(|e| e.to_string())
    }
}

/// Keeps the key in memory (tests, dry runs).
#[derive(Default)]
pub struct MemoryKeyStore(Mutex<Option<String>>);

impl KeyStore for MemoryKeyStore {
    fn load(&self) -> Result<Option<String>, String> {
        Ok(self.0.lock().map_err(|_| "key store busy")?.clone())
    }

    fn save(&self, key_hex: &str) -> Result<(), String> {
        *self.0.lock().map_err(|_| "key store busy")? = Some(key_hex.to_string());
        Ok(())
    }
}

/// This install's certificate and what is needed to serve it.
pub struct LanTls {
    cert_der: Vec<u8>,
    fingerprint: String,
    config: Arc<rustls::ServerConfig>,
}

impl std::fmt::Debug for LanTls {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("LanTls")
            .field("fingerprint", &self.fingerprint)
            .finish()
    }
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn unhex(text: &str) -> Option<Vec<u8>> {
    let text = text.trim();
    if !text.len().is_multiple_of(2) || !text.is_ascii() {
        return None;
    }
    (0..text.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&text[i..i + 2], 16).ok())
        .collect()
}

/// SHA-256 of a DER certificate as 64 lowercase hex characters.
pub fn fingerprint_of(cert_der: &[u8]) -> String {
    hex(&Sha256::digest(cert_der))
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

/// True when `key_der` is the private half of the key in `cert_der`.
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
        CertificateParams::new(vec!["kynthos.local".to_string()]).map_err(|e| e.to_string())?;
    params
        .distinguished_name
        .push(DnType::CommonName, "Kynthos");
    params.not_before = rcgen::date_time_ymd(2025, 1, 1);
    params.not_after = rcgen::date_time_ymd(2125, 1, 1);
    let cert = params.self_signed(&key_pair).map_err(|e| e.to_string())?;
    Ok((cert.der().to_vec(), key_pair.serialize_der()))
}

/// Saves `key` to `store` and reads it back; true only when the read-back equals what was saved.
fn save_verified(name: &str, store: &dyn KeyStore, key: &[u8]) -> bool {
    let text = hex(key);
    if let Err(e) = store.save(&text) {
        warn!("Could not save the home-network key to the {name}: {e}");
        return false;
    }
    match store.load() {
        Ok(Some(back)) if back == text => true,
        Ok(_) => {
            warn!("The {name} did not keep the home-network key (read-back differs)");
            false
        }
        Err(e) => {
            warn!("Could not read back the home-network key from the {name}: {e}");
            false
        }
    }
}

/// Puts the good key into a store that lacked it (best effort: a failure is only logged).
fn keep_in_step(name: &str, store: &dyn KeyStore, key: &[u8]) {
    if save_verified(name, store, key) {
        info!("Copied the home-network key into the {name}");
    }
}

/// `remote\lan-cert-changed.json`, next to the certificate.
pub fn changed_path(cert_path: &Path) -> std::path::PathBuf {
    cert_path.with_file_name("lan-cert-changed.json")
}

/// What the PC app can show to explain why phones must pair again.
#[derive(Debug, serde::Serialize, serde::Deserialize)]
pub struct CertChange {
    pub old_fingerprint: String,
    pub new_fingerprint: String,
    pub reason: String,
    /// When it happened (RFC 3339, UTC).
    pub changed_at: String,
}

/// Best effort: a failed write is logged, never blocks the new certificate.
fn record_change(cert_path: &Path, old_fp: &str, new_fp: &str, reason: &str) {
    let change = CertChange {
        old_fingerprint: old_fp.to_string(),
        new_fingerprint: new_fp.to_string(),
        reason: reason.to_string(),
        changed_at: chrono::Utc::now().to_rfc3339(),
    };
    let path = changed_path(cert_path);
    let result = serde_json::to_vec_pretty(&change)
        .map_err(|e| e.to_string())
        .and_then(|bytes| std::fs::write(&path, bytes).map_err(|e| e.to_string()));
    if let Err(e) = result {
        warn!("Could not record the certificate change: {e}");
    }
}

impl LanTls {
    fn from_parts(cert_der: Vec<u8>, key_der: &[u8]) -> Result<Self, String> {
        let config = build_config(&cert_der, key_der)?;
        Ok(Self {
            fingerprint: fingerprint_of(&cert_der),
            cert_der,
            config,
        })
    }

    /// A throwaway certificate that is never stored (tests).
    pub fn ephemeral() -> Result<Self, String> {
        let (cert, key) = generate()?;
        Self::from_parts(cert, &key)
    }

    /// Loads this install's certificate, or makes one the first time (or when the key or the
    /// certificate is missing or they do not belong together).
    pub fn load_or_create(cert_path: &Path, store: &dyn KeyStore) -> Result<Self, String> {
        Self::load_or_create_with(cert_path, store, None)
    }

    /// As [`Self::load_or_create`], with a second key store (`backup`, the DPAPI file) that is tried
    /// when the first has no matching key and is kept in step with it. A new certificate is made
    /// only when neither store has the key that belongs to the saved certificate; that is logged
    /// with its reason and recorded in `lan-cert-changed.json` (see [`changed_path`]), because
    /// every phone that paired with the old certificate has to pair again.
    pub fn load_or_create_with(
        cert_path: &Path,
        store: &dyn KeyStore,
        backup: Option<&dyn KeyStore>,
    ) -> Result<Self, String> {
        let saved_cert = std::fs::read(cert_path).ok();
        let stores: Vec<(&str, &dyn KeyStore)> =
            [("credential manager", Some(store)), ("key file", backup)]
                .into_iter()
                .filter_map(|(name, s)| s.map(|s| (name, s)))
                .collect();
        let mut found = Vec::new();
        let mut had_key = false;
        for (name, s) in &stores {
            match s.load() {
                Ok(Some(text)) => match unhex(&text) {
                    Some(key) => {
                        had_key = true;
                        found.push((*name, Some(key)));
                    }
                    None => {
                        warn!("The home-network key in the {name} is unreadable");
                        found.push((*name, None));
                    }
                },
                Ok(None) => found.push((*name, None)),
                Err(e) => {
                    warn!("Could not read the home-network key from the {name}: {e}");
                    found.push((*name, None));
                }
            }
        }
        if let Some(cert) = &saved_cert {
            let good = found
                .iter()
                .filter_map(|(_, k)| k.as_ref())
                .find(|k| key_matches_cert(cert, k));
            if let Some(key) = good
                && let Ok(tls) = Self::from_parts(cert.clone(), key)
            {
                for (i, (name, have)) in found.iter().enumerate() {
                    if have.as_deref() != Some(key.as_slice()) {
                        keep_in_step(name, stores[i].1, key);
                    }
                }
                return Ok(tls);
            }
        }
        let reason = match (&saved_cert, had_key) {
            (None, _) => "there was no saved certificate",
            (Some(_), false) => "no key was found in the credential manager or the key file",
            (Some(_), true) => "the saved keys do not belong to the saved certificate",
        };
        let old_fp = saved_cert.as_deref().map(fingerprint_of);
        let (cert, key) = generate()?;
        // Keys first: a certificate without its key is useless, the other way round is harmless.
        let kept = stores
            .iter()
            .filter(|(name, s)| save_verified(name, *s, &key))
            .count();
        if kept == 0 {
            return Err("the home-network key could not be saved anywhere".into());
        }
        if let Some(dir) = cert_path.parent() {
            std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
        }
        let tmp = cert_path.with_extension("der.new");
        std::fs::write(&tmp, &cert).map_err(|e| e.to_string())?;
        std::fs::rename(&tmp, cert_path).map_err(|e| e.to_string())?;
        let tls = Self::from_parts(cert, &key)?;
        if let Some(old) = old_fp {
            warn!(
                "Kynthos made a NEW home-network certificate ({reason}); phones paired with the old one \
                 ({old}) must pair again"
            );
            record_change(cert_path, &old, tls.fingerprint(), reason);
        } else {
            info!("Kynthos made a new home-network certificate ({reason})");
        }
        Ok(tls)
    }

    /// The saved certificate and its key in hex, for the power-on service. Makes nothing new.
    pub fn saved_pair(
        cert_path: &Path,
        stores: &[&dyn KeyStore],
    ) -> Result<(String, String), String> {
        let missing =
            "Kynthos has no home-network certificate yet. Turn on the home network first.";
        let cert = std::fs::read(cert_path).map_err(|_| missing)?;
        stores
            .iter()
            .filter_map(|store| unhex(&store.load().ok()??))
            .find(|key| key_matches_cert(&cert, key))
            .map(|key| (hex(&cert), hex(&key)))
            .ok_or_else(|| missing.into())
    }

    /// SHA-256 of the certificate, 64 lowercase hex characters.
    pub fn fingerprint(&self) -> &str {
        &self.fingerprint
    }

    pub fn cert_der(&self) -> &[u8] {
        &self.cert_der
    }

    pub fn acceptor(&self) -> TlsAcceptor {
        TlsAcceptor::from(self.config.clone())
    }
}

/// Serves `router` over TLS on `listener` until the task is dropped. Slow or stuck clients are
/// cut off (handshake and header timeouts) and open connections are capped, in total and per
/// address (see `serve`).
pub async fn serve_tls(listener: TcpListener, tls: Arc<LanTls>, router: Router) {
    let options = crate::serve::ServeOptions {
        tls: Some(tls.acceptor()),
        peer_ok: None,
    };
    crate::serve::serve(listener, router, options).await;
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::extract::ConnectInfo;
    use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerifier};
    use rustls::pki_types::{ServerName, UnixTime};
    use rustls::{DigitallySignedStruct, SignatureScheme};
    use std::time::Duration;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    fn temp_cert_path(name: &str) -> std::path::PathBuf {
        std::env::temp_dir()
            .join(format!("kynthos-tls-{name}-{}", rand::random::<u32>()))
            .join("lan-cert.der")
    }

    #[test]
    fn the_certificate_is_made_once_and_then_reused() {
        let path = temp_cert_path("reuse");
        let store = MemoryKeyStore::default();
        let first = LanTls::load_or_create(&path, &store).unwrap();
        let again = LanTls::load_or_create(&path, &store).unwrap();
        assert_eq!(first.fingerprint(), again.fingerprint());
        assert_eq!(first.fingerprint().len(), 64);
        assert!(first.fingerprint().bytes().all(|b| b.is_ascii_hexdigit()));
        assert_eq!(
            first.fingerprint(),
            first.fingerprint().to_ascii_lowercase()
        );
        assert_eq!(first.fingerprint(), fingerprint_of(first.cert_der()));
    }

    #[test]
    fn a_missing_key_or_a_foreign_key_makes_a_new_certificate() {
        let path = temp_cert_path("regen");
        let store = MemoryKeyStore::default();
        let first = LanTls::load_or_create(&path, &store).unwrap();
        // The key store was wiped (new Windows profile): a new certificate, never a broken one.
        let wiped = MemoryKeyStore::default();
        let second = LanTls::load_or_create(&path, &wiped).unwrap();
        assert_ne!(first.fingerprint(), second.fingerprint());
        // A key that belongs to another certificate is not used with this one.
        let (_, other_key) = generate().unwrap();
        let foreign = MemoryKeyStore::default();
        foreign.save(&hex(&other_key)).unwrap();
        let third = LanTls::load_or_create(&path, &foreign).unwrap();
        assert_ne!(second.fingerprint(), third.fingerprint());
        assert!(key_matches_cert(
            third.cert_der(),
            &unhex(&foreign.load().unwrap().unwrap()).unwrap()
        ));
    }

    #[test]
    fn two_installs_never_share_a_certificate() {
        let a = LanTls::ephemeral().unwrap();
        let b = LanTls::ephemeral().unwrap();
        assert_ne!(a.fingerprint(), b.fingerprint());
    }

    /// A store that says yes to a save and forgets it (a Credential Manager write that does not persist).
    struct ForgetfulStore;

    impl KeyStore for ForgetfulStore {
        fn load(&self) -> Result<Option<String>, String> {
            Ok(None)
        }

        fn save(&self, _: &str) -> Result<(), String> {
            Ok(())
        }
    }

    fn made(path: &Path, vault: &dyn KeyStore, backup: &dyn KeyStore) -> LanTls {
        LanTls::load_or_create_with(path, vault, Some(backup)).unwrap()
    }

    #[test]
    fn a_key_only_in_the_vault_keeps_the_certificate_and_fills_the_file() {
        let path = temp_cert_path("vault-only");
        let (vault, backup) = (MemoryKeyStore::default(), MemoryKeyStore::default());
        let first = made(&path, &vault, &backup);
        *backup.0.lock().unwrap() = None;
        let again = made(&path, &vault, &backup);
        assert_eq!(first.fingerprint(), again.fingerprint());
        assert_eq!(backup.load().unwrap(), vault.load().unwrap());
        assert!(!changed_path(&path).exists());
    }

    #[test]
    fn a_key_only_in_the_file_keeps_the_certificate_and_fills_the_vault() {
        let path = temp_cert_path("file-only");
        let (vault, backup) = (MemoryKeyStore::default(), MemoryKeyStore::default());
        let first = made(&path, &vault, &backup);
        *vault.0.lock().unwrap() = None;
        let again = made(&path, &vault, &backup);
        assert_eq!(first.fingerprint(), again.fingerprint());
        assert_eq!(vault.load().unwrap(), backup.load().unwrap());
        assert!(!changed_path(&path).exists());
    }

    #[test]
    fn a_vault_that_forgets_cannot_break_pairing_while_the_file_has_the_key() {
        let path = temp_cert_path("forgetful");
        let backup = MemoryKeyStore::default();
        let first = made(&path, &ForgetfulStore, &backup);
        let second = made(&path, &ForgetfulStore, &backup);
        assert_eq!(first.fingerprint(), second.fingerprint());
    }

    #[test]
    fn with_no_key_anywhere_a_new_certificate_is_made_and_the_change_is_recorded() {
        let path = temp_cert_path("neither");
        let (vault, backup) = (MemoryKeyStore::default(), MemoryKeyStore::default());
        let first = made(&path, &vault, &backup);
        assert!(!changed_path(&path).exists(), "first run is not a change");
        let (vault2, backup2) = (MemoryKeyStore::default(), MemoryKeyStore::default());
        let second = made(&path, &vault2, &backup2);
        assert_ne!(first.fingerprint(), second.fingerprint());
        let note: CertChange =
            serde_json::from_slice(&std::fs::read(changed_path(&path)).unwrap()).unwrap();
        assert_eq!(note.old_fingerprint, first.fingerprint());
        assert_eq!(note.new_fingerprint, second.fingerprint());
        assert!(note.reason.contains("no key"));
        assert!(!note.changed_at.is_empty());
        assert!(vault2.load().unwrap().is_some() && backup2.load().unwrap().is_some());
    }

    #[test]
    fn keys_that_do_not_match_the_certificate_make_a_new_one() {
        let path = temp_cert_path("mismatch");
        let (vault, backup) = (MemoryKeyStore::default(), MemoryKeyStore::default());
        let first = made(&path, &vault, &backup);
        let (_, other) = generate().unwrap();
        vault.save(&hex(&other)).unwrap();
        backup.save(&hex(&other)).unwrap();
        let second = made(&path, &vault, &backup);
        assert_ne!(first.fingerprint(), second.fingerprint());
        let note: CertChange =
            serde_json::from_slice(&std::fs::read(changed_path(&path)).unwrap()).unwrap();
        assert!(note.reason.contains("do not belong"));
        assert!(key_matches_cert(
            second.cert_der(),
            &unhex(&backup.load().unwrap().unwrap()).unwrap()
        ));
    }

    #[test]
    fn a_save_that_is_kept_nowhere_is_an_error_not_a_silent_new_certificate() {
        let path = temp_cert_path("nowhere");
        let result = LanTls::load_or_create_with(&path, &ForgetfulStore, Some(&ForgetfulStore));
        assert!(result.is_err());
    }

    /// What a phone does: accept exactly one certificate, identified by its SHA-256.
    #[derive(Debug)]
    struct Pin(String);

    impl ServerCertVerifier for Pin {
        fn verify_server_cert(
            &self,
            end_entity: &CertificateDer<'_>,
            _: &[CertificateDer<'_>],
            _: &ServerName<'_>,
            _: &[u8],
            _: UnixTime,
        ) -> Result<rustls::client::danger::ServerCertVerified, rustls::Error> {
            if fingerprint_of(end_entity.as_ref()) == self.0 {
                Ok(rustls::client::danger::ServerCertVerified::assertion())
            } else {
                Err(rustls::Error::General(
                    "certificate is not the pinned one".into(),
                ))
            }
        }

        fn verify_tls12_signature(
            &self,
            _: &[u8],
            _: &CertificateDer<'_>,
            _: &DigitallySignedStruct,
        ) -> Result<HandshakeSignatureValid, rustls::Error> {
            Ok(HandshakeSignatureValid::assertion())
        }

        fn verify_tls13_signature(
            &self,
            _: &[u8],
            _: &CertificateDer<'_>,
            _: &DigitallySignedStruct,
        ) -> Result<HandshakeSignatureValid, rustls::Error> {
            Ok(HandshakeSignatureValid::assertion())
        }

        fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
            rustls::crypto::ring::default_provider()
                .signature_verification_algorithms
                .supported_schemes()
        }
    }

    async fn pinned_get(addr: std::net::SocketAddr, pin: &str) -> Result<String, String> {
        let provider = Arc::new(rustls::crypto::ring::default_provider());
        let config = rustls::ClientConfig::builder_with_provider(provider)
            .with_safe_default_protocol_versions()
            .map_err(|e| e.to_string())?
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(Pin(pin.to_string())))
            .with_no_client_auth();
        let connector = tokio_rustls::TlsConnector::from(Arc::new(config));
        let tcp = tokio::net::TcpStream::connect(addr)
            .await
            .map_err(|e| e.to_string())?;
        let name = ServerName::try_from("kynthos.local").map_err(|e| e.to_string())?;
        let mut tls = connector
            .connect(name, tcp)
            .await
            .map_err(|e| e.to_string())?;
        tls.write_all(b"GET /api/v1/hello HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
            .await
            .map_err(|e| e.to_string())?;
        let mut out = String::new();
        let _ = tls.read_to_string(&mut out).await;
        Ok(out)
    }

    #[tokio::test]
    async fn a_client_that_pins_the_fingerprint_gets_through_and_any_other_is_refused() {
        let tls = Arc::new(LanTls::ephemeral().unwrap());
        let router = Router::new().route(
            "/api/v1/hello",
            axum::routing::get(
                |ConnectInfo(peer): ConnectInfo<std::net::SocketAddr>| async move {
                    format!("hello {}", peer.ip())
                },
            ),
        );
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let task = tokio::spawn(serve_tls(listener, tls.clone(), router));

        let good = pinned_get(addr, tls.fingerprint()).await.unwrap();
        assert!(good.starts_with("HTTP/1.1 200"), "{good}");
        assert!(good.contains("hello 127.0.0.1"), "{good}");

        let other = LanTls::ephemeral().unwrap();
        assert!(pinned_get(addr, other.fingerprint()).await.is_err());

        // Plain HTTP to the TLS port gets no answer.
        let mut tcp = tokio::net::TcpStream::connect(addr).await.unwrap();
        tcp.write_all(b"GET /api/v1/hello HTTP/1.1\r\nHost: x\r\n\r\n")
            .await
            .unwrap();
        let mut buf = String::new();
        let _ = tokio::time::timeout(Duration::from_secs(2), tcp.read_to_string(&mut buf)).await;
        assert!(!buf.contains("hello"), "{buf}");
        task.abort();
    }
}
