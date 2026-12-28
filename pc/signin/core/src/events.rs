//! What the power-on service did, for the owner to read in Kynthos. Every user of the PC may read it: no secrets.

use serde::{Deserialize, Serialize};
use std::path::Path;

pub const FOLDER: &str = "log";
pub const FILE_NAME: &str = "events.json";
const MAX_EVENTS: usize = 50;
const MAX_BYTES: u64 = 256 * 1024;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Kind {
    SignedIn,
    Failed,
    WrongProof,
    /// Too many wrong proofs: this phone may not ask any more.
    Stopped,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Event {
    pub at_unix_ms: u64,
    pub phone: String,
    pub kind: Kind,
    pub detail: String,
}

impl Event {
    pub fn now(phone: &str, kind: Kind, detail: &str) -> Event {
        Event {
            at_unix_ms: crate::sys::now().wall,
            phone: phone.to_owned(),
            kind,
            detail: detail.to_owned(),
        }
    }
}

/// Newest first. Anything unreadable is an empty log.
pub fn read(folder: &Path) -> Vec<Event> {
    let file = folder.join(FILE_NAME);
    if std::fs::metadata(&file).map_or(true, |m| m.len() > MAX_BYTES) {
        return Vec::new();
    }
    std::fs::read(file)
        .ok()
        .and_then(|bytes| serde_json::from_slice(&bytes).ok())
        .unwrap_or_default()
}

pub fn add(folder: &Path, event: Event) -> std::io::Result<()> {
    let mut events = read(folder);
    events.insert(0, event);
    events.truncate(MAX_EVENTS);
    let fresh = folder.join("events.new");
    std::fs::write(&fresh, serde_json::to_vec(&events)?)?;
    std::fs::rename(fresh, folder.join(FILE_NAME))
}
