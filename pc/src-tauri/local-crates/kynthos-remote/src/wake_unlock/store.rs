//! What is kept: each phone's key and switch, and the unlock log. No secrets: a phone's public key
//! only checks signatures.

use serde::{Deserialize, Serialize, de::DeserializeOwned};
use specta::Type;
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

/// Log lines kept, newest first.
pub const LOG_MAX: usize = 100;
/// Wrong proofs in a row before a phone is switched off until the owner allows it again on the PC.
pub const MAX_BAD_PROOFS: u32 = 5;

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Phone {
    /// The owner's switch on this PC. It belongs to `key`: a new key turns it off.
    #[serde(default)]
    pub allowed: bool,
    /// The phone's public key (hex point), once it sent one.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub key: Option<String>,
    #[serde(default)]
    pub bad_proofs: u32,
    /// Switched off after too many wrong proofs.
    #[serde(default)]
    pub stopped: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum LogKind {
    Ok,
    Warn,
    Bad,
}

/// One line of the unlock log.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct LogEntry {
    /// Local time with its offset, like `2026-12-22T18:42:00+05:30`.
    pub at: String,
    /// The phone's name, or "This PC".
    pub device: String,
    pub text: String,
    pub kind: LogKind,
    pub detail: String,
}

/// Where the two files are; `None` keeps everything in memory (tests).
#[derive(Debug, Clone, Default)]
pub struct Files {
    dir: Option<PathBuf>,
}

pub type Phones = BTreeMap<String, Phone>;

impl Files {
    pub fn in_dir(dir: PathBuf) -> Self {
        Self { dir: Some(dir) }
    }

    fn path(&self, name: &str) -> Option<PathBuf> {
        self.dir.as_ref().map(|d| d.join(name))
    }

    pub fn load(&self) -> (Phones, Vec<LogEntry>) {
        (
            load_or_default(self.path(PHONES_FILE)),
            load_or_default(self.path(LOG_FILE)),
        )
    }

    pub fn save_phones(&self, phones: &Phones) -> Result<(), String> {
        save(self.path(PHONES_FILE), phones)
    }

    pub fn save_log(&self, log: &[LogEntry]) -> Result<(), String> {
        save(self.path(LOG_FILE), log)
    }
}

const PHONES_FILE: &str = "unlock.json";
const LOG_FILE: &str = "unlock-log.json";

/// A missing file is an empty one. A damaged file is set aside, and then no phone may unlock.
fn load_or_default<T: DeserializeOwned + Default>(path: Option<PathBuf>) -> T {
    let Some(path) = path else {
        return T::default();
    };
    let bytes = match std::fs::read(&path) {
        Ok(bytes) => bytes,
        Err(e) => {
            if e.kind() != std::io::ErrorKind::NotFound {
                tracing::error!("{} could not be read: {e}", path.display());
            }
            return T::default();
        }
    };
    serde_json::from_slice(&bytes).unwrap_or_else(|e| {
        tracing::error!("{} is damaged ({e}); keeping it aside", path.display());
        if let Err(e) = std::fs::rename(&path, path.with_extension("json.broken")) {
            tracing::error!("{} could not be set aside: {e}", path.display());
        }
        T::default()
    })
}

fn save<T: Serialize + ?Sized>(path: Option<PathBuf>, value: &T) -> Result<(), String> {
    let Some(path) = path else {
        return Ok(());
    };
    write_new_then_swap(&path, value).map_err(|e| {
        tracing::error!("{} could not be saved: {e}", path.display());
        format!("Kynthos could not save this change on the PC ({e}).")
    })
}

fn write_new_then_swap<T: Serialize + ?Sized>(path: &Path, value: &T) -> std::io::Result<()> {
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let new = path.with_extension("json.new");
    std::fs::write(&new, serde_json::to_vec_pretty(value)?)?;
    std::fs::rename(new, path)
}

/// Adds a line on top and drops the oldest ones.
pub fn push_log(log: &mut Vec<LogEntry>, entry: LogEntry) {
    log.insert(0, entry);
    log.truncate(LOG_MAX);
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(n: usize) -> LogEntry {
        LogEntry {
            at: "2026-12-22T18:42:00+05:30".into(),
            device: "Phone".into(),
            text: n.to_string(),
            kind: LogKind::Ok,
            detail: String::new(),
        }
    }

    #[test]
    fn the_log_keeps_the_newest_lines() {
        let mut log = Vec::new();
        for n in 0..LOG_MAX + 5 {
            push_log(&mut log, entry(n));
        }
        assert_eq!(log.len(), LOG_MAX);
        assert_eq!(log[0].text, (LOG_MAX + 4).to_string());
    }

    #[test]
    fn files_round_trip_and_a_damaged_one_allows_nobody() {
        let dir = std::env::temp_dir().join(format!("kynthos-unlock-store-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let files = Files::in_dir(dir.clone());
        assert_eq!(files.load(), Default::default());
        let phones = Phones::from([(
            "a".to_string(),
            Phone {
                allowed: true,
                key: Some("04".into()),
                ..Phone::default()
            },
        )]);
        files.save_phones(&phones).unwrap();
        files.save_log(&[entry(1)]).unwrap();
        assert_eq!(files.load(), (phones, vec![entry(1)]));
        std::fs::write(dir.join(PHONES_FILE), "{oops").unwrap();
        assert!(files.load().0.is_empty());
        assert!(dir.join("unlock.json.broken").exists());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
