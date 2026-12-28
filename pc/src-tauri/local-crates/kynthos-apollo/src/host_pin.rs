//! Pins the streaming host's web page certificate.
//!
//! The host serves a self-signed certificate on `https://localhost:47990`, so normal
//! certificate checks cannot work. Instead the first successful connection pins the
//! certificate's SHA-256 fingerprint (`apollo/host-cert-pin.json`, written atomically) and
//! every later connection must present the same one. A different certificate is refused
//! with a plain message, so a rogue program that took over the port never sees the host
//! login.
//!
//! The pin is cleared when the engine is reinstalled or its version changes
//! (`note_engine_version`, `clear_pin`); deleting `host-cert-pin.json` also resets it.

use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::{CryptoProvider, WebPkiSupportedAlgorithms};
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{DigitallySignedStruct, SignatureScheme};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::path::PathBuf;
use std::sync::Arc;

/// Marker inside the TLS error so callers can tell a refused pin from a network problem.
const MISMATCH_MARKER: &str = "host certificate changed";

/// What people read when the pin refuses a connection.
pub const MISMATCH_MESSAGE: &str = "The streaming engine's security certificate is not the one Kynthos trusted before. \
If you just reinstalled or updated the engine, use Fix it on the Health page and Kynthos will trust the new one. \
Otherwise another program may be answering on the engine's port.";

/// True when `text` (from `explain`) is the refused-certificate message.
pub fn is_mismatch(text: &str) -> bool {
    text == MISMATCH_MESSAGE
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct Pin {
    /// Lowercase hex SHA-256 of the certificate.
    pub sha256: String,
    /// Engine version when known; a different version clears the pin.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub engine_version: Option<String>,
}

#[derive(Debug, PartialEq, Eq)]
pub enum PinDecision {
    /// Same certificate as the pin.
    Accept,
    /// Nothing pinned yet: trust this one and remember it.
    AcceptAndStore,
    Refuse,
}

/// The pure rule: no pin pins the first certificate seen, a pin only accepts its own.
pub fn decide(stored: Option<&str>, seen: &str) -> PinDecision {
    match stored {
        None => PinDecision::AcceptAndStore,
        Some(s) if s.eq_ignore_ascii_case(seen) => PinDecision::Accept,
        Some(_) => PinDecision::Refuse,
    }
}

/// What the pin file holds.
#[derive(Debug, PartialEq)]
pub enum PinState {
    /// No pin file: nothing trusted yet.
    Empty,
    Pinned(Pin),
    /// The file is there but unreadable or corrupt.
    Unreadable,
}

/// The pure rule with the file state: an unreadable pin refuses like a different certificate.
pub fn decide_state(state: &PinState, seen: &str) -> PinDecision {
    match state {
        PinState::Empty => decide(None, seen),
        PinState::Pinned(p) => decide(Some(&p.sha256), seen),
        PinState::Unreadable => PinDecision::Refuse,
    }
}

/// Lowercase hex SHA-256 of a DER certificate.
pub fn fingerprint(der: &[u8]) -> String {
    Sha256::digest(der)
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect()
}

/// After a version change the pin is dropped; the first sighting of a version only records it.
/// Returns the pin to keep (None = cleared).
pub fn apply_engine_version(pin: Pin, current: Option<&str>) -> Option<Pin> {
    match (pin.engine_version.as_deref(), current) {
        (Some(old), Some(new)) if old != new => None,
        (None, Some(new)) => Some(Pin {
            engine_version: Some(new.to_string()),
            ..pin
        }),
        _ => Some(pin),
    }
}

/// Where the pin lives.
#[derive(Debug, Clone)]
pub struct PinStore {
    path: PathBuf,
}

impl PinStore {
    pub fn new(path: PathBuf) -> Self {
        Self { path }
    }

    /// Beside the other apollo settings (`links.json`).
    pub fn default_store() -> Self {
        let dir = directories::BaseDirs::new()
            .map_or_else(std::env::temp_dir, |d| d.config_dir().to_path_buf());
        Self::new(
            dir.join(kynthos_paths::app_id())
                .join("apollo")
                .join("host-cert-pin.json"),
        )
    }

    /// The pin, or None when there is none (or it cannot be read; see `state` to tell those apart).
    pub fn load(&self) -> Option<Pin> {
        match self.state() {
            PinState::Pinned(pin) => Some(pin),
            PinState::Empty | PinState::Unreadable => None,
        }
    }

    /// What the pin file holds. A missing file is `Empty` (the first certificate is trusted); a file
    /// that exists but cannot be read or understood is `Unreadable` and must fail closed: silently
    /// pinning again would let a program that damaged the file choose the certificate.
    pub fn state(&self) -> PinState {
        match std::fs::read(&self.path) {
            Ok(bytes) => {
                serde_json::from_slice(&bytes).map_or(PinState::Unreadable, PinState::Pinned)
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => PinState::Empty,
            Err(_) => PinState::Unreadable,
        }
    }

    /// Writes a `.new` sibling, then renames over the pin.
    pub fn save(&self, pin: &Pin) -> std::io::Result<()> {
        if let Some(dir) = self.path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let tmp = self.path.with_extension("json.new");
        std::fs::write(&tmp, serde_json::to_vec_pretty(pin)?)?;
        std::fs::rename(tmp, &self.path)
    }

    /// Forgets the pin; the next connection pins whatever the host presents.
    pub fn clear(&self) {
        match std::fs::remove_file(&self.path) {
            Ok(()) => tracing::info!("Streaming host certificate pin cleared"),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
            Err(e) => tracing::warn!("Could not clear the host certificate pin: {e}"),
        }
    }

    pub fn note_engine_version(&self, current: Option<&str>) {
        let Some(pin) = self.load() else { return };
        match apply_engine_version(pin.clone(), current) {
            None => self.clear(),
            Some(next) if next != pin => {
                if let Err(e) = self.save(&next) {
                    tracing::warn!("Could not save the host certificate pin: {e}");
                }
            }
            Some(_) => {}
        }
    }
}

/// Clears the saved pin (after the engine is reinstalled).
pub fn clear_pin() {
    PinStore::default_store().clear();
}

/// Clears the pin on the person's request and says so in plain words. A missing file is fine
/// (nothing was pinned); a file that cannot be removed is an error, so the person is never told
/// the pin is gone while it is not. The next successful connection pins afresh.
pub fn reset_pin_with(store: &PinStore) -> Result<String, String> {
    match std::fs::remove_file(&store.path) {
        Ok(()) => Ok(RESET_DONE.to_string()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(RESET_NOTHING.to_string()),
        Err(e) => {
            tracing::warn!("Could not reset the host certificate pin: {e}");
            Err("Kynthos could not reset the saved certificate. Close other programs using the Kynthos \
                 settings folder and try again."
                .to_string())
        }
    }
}

const RESET_DONE: &str = "Kynthos forgot the saved certificate. It will trust the streaming engine's \
    certificate the next time it connects.";
const RESET_NOTHING: &str = "No certificate was saved, so there was nothing to reset.";

/// `reset_pin_with` on the real pin file.
pub fn reset_pin() -> Result<String, String> {
    reset_pin_with(&PinStore::default_store())
}

/// Tells the pin which engine version is installed; a changed version clears it.
pub fn note_engine_version(current: Option<&str>) {
    PinStore::default_store().note_engine_version(current);
}

/// Plain words for an error from a pinned client: the pin message for a refused certificate,
/// the error's own text otherwise.
pub fn explain(e: &reqwest::Error) -> String {
    let mut source: Option<&(dyn std::error::Error + 'static)> = Some(e);
    while let Some(s) = source {
        if s.to_string().contains(MISMATCH_MARKER) {
            return MISMATCH_MESSAGE.to_string();
        }
        source = s.source();
    }
    e.to_string()
}

#[derive(Debug)]
struct PinVerifier {
    store: PinStore,
    algorithms: WebPkiSupportedAlgorithms,
}

impl ServerCertVerifier for PinVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        let seen = fingerprint(end_entity.as_ref());
        match decide_state(&self.store.state(), &seen) {
            PinDecision::Accept => Ok(ServerCertVerified::assertion()),
            PinDecision::AcceptAndStore => {
                let pin = Pin {
                    sha256: seen,
                    engine_version: None,
                };
                if let Err(e) = self.store.save(&pin) {
                    tracing::warn!("Could not save the host certificate pin: {e}");
                }
                Ok(ServerCertVerified::assertion())
            }
            PinDecision::Refuse => Err(rustls::Error::General(MISMATCH_MARKER.into())),
        }
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(message, cert, dss, &self.algorithms)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(message, cert, dss, &self.algorithms)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.algorithms.supported_schemes()
    }
}

/// TLS settings for a client that talks to the host's web page: any certificate on the
/// first use, only the pinned one afterwards.
pub fn pinned_tls_config() -> Result<rustls::ClientConfig, rustls::Error> {
    pinned_tls_config_with(PinStore::default_store())
}

pub fn pinned_tls_config_with(store: PinStore) -> Result<rustls::ClientConfig, rustls::Error> {
    let provider: Arc<CryptoProvider> = Arc::new(rustls::crypto::ring::default_provider());
    let verifier = PinVerifier {
        store,
        algorithms: provider.signature_verification_algorithms,
    };
    Ok(rustls::ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()?
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(verifier))
        .with_no_client_auth())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_store(name: &str) -> PinStore {
        let dir = std::env::temp_dir().join(format!("kynthos-pin-{name}-{}", std::process::id()));
        PinStore::new(dir.join("host-cert-pin.json"))
    }

    fn pin(sha: &str, version: Option<&str>) -> Pin {
        Pin {
            sha256: sha.into(),
            engine_version: version.map(String::from),
        }
    }

    #[test]
    fn the_first_certificate_is_pinned_and_a_different_one_is_refused() {
        assert_eq!(decide(None, "aa"), PinDecision::AcceptAndStore);
        assert_eq!(decide(Some("aa"), "aa"), PinDecision::Accept);
        assert_eq!(decide(Some("AA"), "aa"), PinDecision::Accept);
        assert_eq!(decide(Some("aa"), "bb"), PinDecision::Refuse);
    }

    #[test]
    fn the_fingerprint_is_lowercase_sha256_hex() {
        let f = fingerprint(b"abc");
        assert_eq!(
            f,
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
    }

    #[test]
    fn a_new_engine_version_clears_the_pin_but_the_first_sighting_only_records_it() {
        assert_eq!(
            apply_engine_version(pin("a", Some("2.0.0")), Some("2.0.0")),
            Some(pin("a", Some("2.0.0")))
        );
        assert_eq!(
            apply_engine_version(pin("a", Some("2.0.0")), Some("2.1.0")),
            None
        );
        assert_eq!(
            apply_engine_version(pin("a", None), Some("2.0.0")),
            Some(pin("a", Some("2.0.0")))
        );
        // Version unknown right now (probe failed): keep the pin.
        assert_eq!(
            apply_engine_version(pin("a", Some("2.0.0")), None),
            Some(pin("a", Some("2.0.0")))
        );
    }

    #[test]
    fn the_pin_is_saved_atomically_loaded_and_cleared() {
        let store = temp_store("rt");
        assert!(store.load().is_none());
        store.save(&pin("abc", Some("2.0.0"))).unwrap();
        assert_eq!(store.load(), Some(pin("abc", Some("2.0.0"))));
        assert!(!store.path.with_extension("json.new").exists());
        store.note_engine_version(Some("2.0.0"));
        assert!(store.load().is_some());
        store.note_engine_version(Some("3.0.0"));
        assert!(store.load().is_none());
        store.save(&pin("abc", None)).unwrap();
        store.clear();
        assert!(store.load().is_none());
        store.clear();
        let _ = std::fs::remove_dir_all(store.path.parent().unwrap());
    }

    #[test]
    fn a_corrupt_pin_file_refuses_instead_of_pinning_again() {
        let store = temp_store("corrupt");
        std::fs::create_dir_all(store.path.parent().unwrap()).unwrap();
        std::fs::write(&store.path, b"{ not json").unwrap();
        assert_eq!(store.state(), PinState::Unreadable);
        assert_eq!(decide_state(&store.state(), "aa"), PinDecision::Refuse);
        let verifier = PinVerifier {
            store: store.clone(),
            algorithms: rustls::crypto::ring::default_provider().signature_verification_algorithms,
        };
        let name = ServerName::try_from("localhost").unwrap();
        let now = UnixTime::since_unix_epoch(std::time::Duration::from_secs(0));
        let cert = CertificateDer::from(vec![1u8, 2, 3]);
        let err = verifier
            .verify_server_cert(&cert, &[], &name, &[], now)
            .unwrap_err();
        assert!(err.to_string().contains(MISMATCH_MARKER));
        // The file was not replaced by a new pin.
        assert_eq!(std::fs::read(&store.path).unwrap(), b"{ not json");
        // Clearing is the recovery: the next connection pins afresh.
        store.clear();
        assert_eq!(store.state(), PinState::Empty);
        assert!(
            verifier
                .verify_server_cert(&cert, &[], &name, &[], now)
                .is_ok()
        );
        let _ = std::fs::remove_dir_all(store.path.parent().unwrap());
    }

    #[test]
    fn resetting_the_pin_removes_it_and_the_next_certificate_is_pinned() {
        let store = temp_store("reset");
        store.save(&pin("aa", Some("2.0.0"))).unwrap();
        let said = reset_pin_with(&store).unwrap();
        assert!(said.contains("forgot the saved certificate"));
        assert_eq!(store.state(), PinState::Empty);
        assert_eq!(
            decide_state(&store.state(), "bb"),
            PinDecision::AcceptAndStore
        );
        let _ = std::fs::remove_dir_all(store.path.parent().unwrap());
    }

    #[test]
    fn resetting_with_no_pin_says_there_was_nothing_and_a_corrupt_pin_is_cleared() {
        let store = temp_store("reset-none");
        assert!(reset_pin_with(&store).unwrap().contains("nothing to reset"));
        std::fs::create_dir_all(store.path.parent().unwrap()).unwrap();
        std::fs::write(&store.path, b"{ not json").unwrap();
        assert!(reset_pin_with(&store).unwrap().contains("forgot"));
        assert_eq!(store.state(), PinState::Empty);
        let _ = std::fs::remove_dir_all(store.path.parent().unwrap());
    }

    #[test]
    fn a_pin_that_cannot_be_removed_is_an_error_not_a_false_success() {
        // A directory where the file should be cannot be removed with remove_file.
        let store = temp_store("reset-stuck");
        std::fs::create_dir_all(&store.path).unwrap();
        assert!(reset_pin_with(&store).is_err());
        let _ = std::fs::remove_dir_all(store.path.parent().unwrap());
    }

    #[test]
    fn the_pin_state_tells_missing_from_pinned() {
        let store = temp_store("state");
        assert_eq!(store.state(), PinState::Empty);
        assert_eq!(
            decide_state(&PinState::Empty, "aa"),
            PinDecision::AcceptAndStore
        );
        store.save(&pin("aa", None)).unwrap();
        assert_eq!(store.state(), PinState::Pinned(pin("aa", None)));
        assert_eq!(decide_state(&store.state(), "aa"), PinDecision::Accept);
        assert_eq!(decide_state(&store.state(), "bb"), PinDecision::Refuse);
        assert!(is_mismatch(MISMATCH_MESSAGE));
        assert!(!is_mismatch("timed out"));
        let _ = std::fs::remove_dir_all(store.path.parent().unwrap());
    }

    #[test]
    fn the_verifier_pins_on_first_use_and_refuses_a_change() {
        let store = temp_store("verify");
        let config = pinned_tls_config_with(store.clone()).unwrap();
        let _ = config; // builds with the ring provider
        let verifier = PinVerifier {
            store: store.clone(),
            algorithms: rustls::crypto::ring::default_provider().signature_verification_algorithms,
        };
        let name = ServerName::try_from("localhost").unwrap();
        let now = UnixTime::since_unix_epoch(std::time::Duration::from_secs(0));
        let first = CertificateDer::from(vec![1u8, 2, 3]);
        let other = CertificateDer::from(vec![9u8, 9, 9]);
        let check = |c: &CertificateDer<'_>| verifier.verify_server_cert(c, &[], &name, &[], now);
        assert!(check(&first).is_ok());
        assert_eq!(store.load().unwrap().sha256, fingerprint(&[1, 2, 3]));
        assert!(check(&first).is_ok());
        let err = check(&other).unwrap_err();
        assert!(err.to_string().contains(MISMATCH_MARKER));
        // Reset path: after clearing, the new certificate is pinned.
        store.clear();
        assert!(check(&other).is_ok());
        let _ = std::fs::remove_dir_all(store.path.parent().unwrap());
    }
}
