//! `setup-state.json`: where setup is. Never holds a secret.

use crate::state::SetupState;
use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};

pub const SCHEMA_VERSION: u32 = 1;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct EngineRecord {
    pub version: String,
    pub sha256: String,
    pub install_path: String,
    pub installed_at: Option<String>,
    /// The engine version installed before this one (for rolling back a bad update).
    pub previous_version: String,
    pub previous_sha256: String,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct TailscaleRecord {
    pub state: String,
    pub installed: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct FailureRecord {
    pub step: String,
    pub code: String,
    pub message: String,
    pub details: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Persisted {
    pub schema_version: u32,
    pub state: SetupState,
    pub step: u32,
    pub started_at: Option<String>,
    pub updated_at: String,
    pub engine: EngineRecord,
    /// True once the host login is in Credential Manager. The login itself is not here.
    pub host_login_saved: bool,
    pub tailscale: TailscaleRecord,
    pub last_failure: Option<FailureRecord>,
    /// "existing" when Kynthos found a working install and skipped setup.
    pub reason: Option<String>,
    /// Drive chosen for games on the check screen.
    pub drive: Option<String>,
    /// The engine was already there, so download and install were skipped.
    pub install_skipped: bool,
    /// The service start type, firewall rules and service rights were applied (by the install
    /// step itself, or on its own when the install was skipped).
    pub extras_done: bool,
}

impl Default for Persisted {
    fn default() -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            state: SetupState::NotStarted,
            step: 0,
            started_at: None,
            updated_at: String::new(),
            engine: EngineRecord::default(),
            host_login_saved: false,
            tailscale: TailscaleRecord::default(),
            last_failure: None,
            reason: None,
            drive: None,
            install_skipped: false,
            extras_done: false,
        }
    }
}

/// Now, in IST, as RFC 3339 (never UTC).
pub fn now_ist() -> String {
    let ist = chrono::FixedOffset::east_opt(5 * 3600 + 30 * 60).expect("valid offset");
    chrono::Utc::now().with_timezone(&ist).to_rfc3339()
}

#[derive(Debug, Clone)]
pub struct PersistStore {
    path: PathBuf,
}

impl PersistStore {
    pub fn new(path: PathBuf) -> Self {
        Self { path }
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    /// Missing file: a fresh state. A file that cannot be read: also fresh, and
    /// the problem is logged (the file is left alone until the next save).
    pub fn load(&self) -> Persisted {
        let bytes = match std::fs::read(&self.path) {
            Ok(b) => b,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Persisted::default(),
            Err(e) => {
                tracing::warn!("setup state unreadable, starting fresh: {e}");
                return Persisted::default();
            }
        };
        serde_json::from_slice(&bytes).unwrap_or_else(|e| {
            tracing::warn!("setup state corrupt, starting fresh: {e}");
            Persisted::default()
        })
    }

    pub fn exists(&self) -> bool {
        self.path.exists()
    }

    /// Writes a `.new` sibling, then swaps it in.
    pub fn save(&self, p: &Persisted) -> std::io::Result<()> {
        if let Some(dir) = self.path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let tmp = self.path.with_extension("json.new");
        std::fs::write(&tmp, serde_json::to_vec_pretty(p)?)?;
        std::fs::rename(&tmp, &self.path)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn missing_file_is_a_fresh_state() {
        let dir = tempfile::tempdir().unwrap();
        let s = PersistStore::new(dir.path().join("setup").join("setup-state.json"));
        assert_eq!(s.load().state, SetupState::NotStarted);
        assert!(!s.exists());
    }

    #[test]
    fn save_then_load_round_trips_and_leaves_no_new_file() {
        let dir = tempfile::tempdir().unwrap();
        let s = PersistStore::new(dir.path().join("setup").join("setup-state.json"));
        let mut p = Persisted {
            state: SetupState::ConnectDevices,
            host_login_saved: true,
            ..Persisted::default()
        };
        p.engine.version = "2.0.0".into();
        p.last_failure = Some(FailureRecord {
            step: "download".into(),
            code: "downloadFailed".into(),
            message: "m".into(),
            details: None,
        });
        s.save(&p).unwrap();
        s.save(&p).unwrap();
        assert_eq!(s.load(), p);
        assert!(
            !dir.path()
                .join("setup")
                .join("setup-state.json.new")
                .exists()
        );
    }

    #[test]
    fn corrupt_file_starts_fresh_and_old_files_without_new_fields_load() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("s.json");
        std::fs::write(&path, b"{ not json").unwrap();
        assert_eq!(
            PersistStore::new(path.clone()).load().state,
            SetupState::NotStarted
        );
        std::fs::write(&path, br#"{"state":"ready","step":4}"#).unwrap();
        let p = PersistStore::new(path).load();
        assert_eq!(p.state, SetupState::Ready);
        assert!(!p.host_login_saved);
    }

    #[test]
    fn the_file_uses_camel_case_and_holds_no_secret_fields() {
        let json = serde_json::to_string(&Persisted::default()).unwrap();
        assert!(json.contains("hostLoginSaved"));
        for banned in ["password", "token", "username", "passphrase"] {
            assert!(!json.to_lowercase().contains(banned), "{banned}");
        }
    }

    #[test]
    fn now_ist_has_the_ist_offset() {
        assert!(now_ist().ends_with("+05:30"));
    }
}
