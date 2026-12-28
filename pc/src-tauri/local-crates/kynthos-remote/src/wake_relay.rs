//! The wake relay settings a paired phone receives from the PC, so nobody types them.
//!
//! The relay runs on the always-on home server (`docs/wake-relay.md`). The non-secret parts (relay
//! addresses and this PC's relay name) live in `remote\wake-relay.json`; the shared token lives in
//! Windows Credential Manager (`kynthos-wake-relay-token.kynthos`). Only the
//! authenticated routes `GET /status` and `GET /pc/info` hand them out, as `wakeRelay`
//! (`{urls, pc, token}`, or null when not set up). The token is never logged.

use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};
use std::sync::Mutex;

/// Where the token lives (a trait so tests use memory).
pub trait TokenStore: Send + Sync {
    fn load(&self) -> Result<Option<String>, String>;
    /// An empty token deletes the entry.
    fn save(&self, token: &str) -> Result<(), String>;
}

/// Windows Credential Manager.
pub struct CredentialTokenStore;

impl TokenStore for CredentialTokenStore {
    fn load(&self) -> Result<Option<String>, String> {
        kynthos_apollo::credentials::wake_relay_token().map_err(|e| e.to_string())
    }

    fn save(&self, token: &str) -> Result<(), String> {
        kynthos_apollo::credentials::set_wake_relay_token(token).map_err(|e| e.to_string())
    }
}

/// Keeps the token in memory (tests).
#[derive(Default)]
pub struct MemoryTokenStore(Mutex<Option<String>>);

impl TokenStore for MemoryTokenStore {
    fn load(&self) -> Result<Option<String>, String> {
        Ok(self.0.lock().map_err(|_| "token store busy")?.clone())
    }

    fn save(&self, token: &str) -> Result<(), String> {
        let mut slot = self.0.lock().map_err(|_| "token store busy")?;
        *slot = (!token.is_empty()).then(|| token.to_string());
        Ok(())
    }
}

/// The non-secret part, as stored in `wake-relay.json`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
struct Stored {
    urls: Vec<String>,
    pc: String,
}

/// What a paired device receives as `wakeRelay`.
#[derive(Clone, PartialEq, Eq, Serialize)]
pub struct WakeRelayView {
    /// Relay addresses as `host:port`, tried in order (home address first, then Tailscale).
    pub urls: Vec<String>,
    /// This PC's name at the relay (`POST /wake/<pc>`).
    pub pc: String,
    pub token: String,
}

// A derived Debug would print the token into any log that formats this value.
impl std::fmt::Debug for WakeRelayView {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("WakeRelayView")
            .field("urls", &self.urls)
            .field("pc", &self.pc)
            .field("token", &"<hidden>")
            .finish()
    }
}

const MIN_TOKEN_LEN: usize = 16;

fn path() -> PathBuf {
    crate::lan_config::data_dir()
        .join("remote")
        .join("wake-relay.json")
}

fn is_host_port(text: &str) -> bool {
    let (host, port) = match text.split_once(':') {
        Some((h, p)) => (h, Some(p)),
        None => (text, None),
    };
    let host_ok = !host.is_empty()
        && host
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'-');
    let port_ok =
        port.is_none_or(|p| (1..=5).contains(&p.len()) && p.bytes().all(|b| b.is_ascii_digit()));
    host_ok && port_ok
}

/// `http://host:8080/` and `host:8080` both become `host:8080`.
fn clean_url(raw: &str) -> Option<String> {
    let t = raw.trim();
    let t = t.strip_prefix("http://").unwrap_or(t).trim_end_matches('/');
    is_host_port(t).then(|| t.to_string())
}

fn is_relay_name(pc: &str) -> bool {
    !pc.is_empty()
        && !pc.starts_with('-')
        && !pc.ends_with('-')
        && pc
            .bytes()
            .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-')
}

fn is_token(token: &str) -> bool {
    token.len() >= MIN_TOKEN_LEN
        && token
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

/// The settings to hand out, or `None` when the relay is not set up (missing or damaged file,
/// no token, or nothing usable in it).
pub fn view_with(file: &Path, store: &dyn TokenStore) -> Option<WakeRelayView> {
    let stored: Stored = serde_json::from_slice(&std::fs::read(file).ok()?).ok()?;
    let token = store.load().ok().flatten()?;
    if stored.urls.is_empty() || !is_relay_name(&stored.pc) || !is_token(&token) {
        return None;
    }
    Some(WakeRelayView {
        urls: stored.urls,
        pc: stored.pc,
        token,
    })
}

/// Validates and saves the settings. The token goes to the store first, then the file.
pub fn set_with(
    file: &Path,
    store: &dyn TokenStore,
    urls: &[String],
    pc: &str,
    token: &str,
) -> Result<(), String> {
    let urls: Vec<String> = urls.iter().filter_map(|u| clean_url(u)).collect();
    if urls.is_empty() {
        return Err("Give at least one relay address like 192.168.1.110:8080".into());
    }
    let pc = pc.trim().to_ascii_lowercase();
    if !is_relay_name(&pc) {
        return Err("The PC name at the relay uses lower case letters, digits and dashes".into());
    }
    let token = token.trim();
    if !is_token(token) {
        return Err("That does not look like a relay token".into());
    }
    store.save(token)?;
    if let Some(dir) = file.parent() {
        std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    }
    let body = serde_json::to_vec_pretty(&Stored { urls, pc }).map_err(|e| e.to_string())?;
    let tmp = file.with_extension("json.new");
    std::fs::write(&tmp, body).map_err(|e| e.to_string())?;
    std::fs::rename(tmp, file).map_err(|e| e.to_string())
}

/// Removes the settings (file and token). Nothing to remove is not an error.
pub fn clear_with(file: &Path, store: &dyn TokenStore) -> Result<(), String> {
    store.save("")?;
    match std::fs::remove_file(file) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(e.to_string()),
    }
}

/// What `/status` and `/pc/info` add for a paired device.
pub fn view() -> Option<WakeRelayView> {
    view_with(&path(), &CredentialTokenStore)
}

/// Whether wake relay settings are saved (never the token).
#[derive(Debug, Serialize, specta::Type)]
#[serde(rename_all = "camelCase")]
pub struct WakeRelayState {
    pub configured: bool,
    pub urls: Vec<String>,
    pub pc: String,
}

/// Saves the relay settings that phones then receive on connect. `urls` are relay addresses
/// (`host:port`, a leading `http://` is accepted), `pc` is the name at the relay, `token` the
/// shared token (kept in Credential Manager, never shown again).
#[tauri::command]
#[specta::specta]
pub async fn remote_set_wake_relay(
    urls: Vec<String>,
    pc: String,
    token: String,
) -> Result<(), String> {
    set_with(&path(), &CredentialTokenStore, &urls, &pc, &token)
}

/// Removes the relay settings; phones stop receiving them.
#[tauri::command]
#[specta::specta]
pub async fn remote_clear_wake_relay() -> Result<(), String> {
    clear_with(&path(), &CredentialTokenStore)
}

/// What is set up, without the token.
#[tauri::command]
#[specta::specta]
pub async fn remote_wake_relay_state() -> Result<WakeRelayState, String> {
    Ok(match view() {
        Some(v) => WakeRelayState {
            configured: true,
            urls: v.urls,
            pc: v.pc,
        },
        None => WakeRelayState {
            configured: false,
            urls: Vec::new(),
            pc: String::new(),
        },
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    const TOKEN: &str = "abcdEFGH1234_-xyz9876";

    fn temp(name: &str) -> PathBuf {
        let dir =
            std::env::temp_dir().join(format!("kynthos-wake-relay-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        dir.join("wake-relay.json")
    }

    fn urls() -> Vec<String> {
        vec![
            "192.168.1.110:8080".into(),
            "http://100.64.0.22:8080/".into(),
        ]
    }

    #[test]
    fn nothing_saved_gives_null() {
        let store = MemoryTokenStore::default();
        assert_eq!(view_with(&temp("none"), &store), None);
        let json = serde_json::to_value(view_with(&temp("none2"), &store)).unwrap();
        assert!(json.is_null());
    }

    #[test]
    fn saved_settings_give_the_object_the_phone_reads() {
        let (file, store) = (temp("set"), MemoryTokenStore::default());
        set_with(&file, &store, &urls(), " My-PC ", TOKEN).unwrap();
        let json = serde_json::to_value(view_with(&file, &store)).unwrap();
        assert_eq!(
            json,
            serde_json::json!({
                "urls": ["192.168.1.110:8080", "100.64.0.22:8080"],
                "pc": "my-pc",
                "token": TOKEN,
            })
        );
    }

    #[test]
    fn the_token_is_not_written_to_the_json_file() {
        let (file, store) = (temp("file"), MemoryTokenStore::default());
        set_with(&file, &store, &urls(), "my-pc", TOKEN).unwrap();
        assert!(!std::fs::read_to_string(&file).unwrap().contains(TOKEN));
    }

    #[test]
    fn a_missing_token_or_file_gives_null() {
        let (file, store) = (temp("half"), MemoryTokenStore::default());
        set_with(&file, &store, &urls(), "my-pc", TOKEN).unwrap();
        store.save("").unwrap();
        assert_eq!(view_with(&file, &store), None);
        let other = MemoryTokenStore::default();
        other.save(TOKEN).unwrap();
        assert_eq!(view_with(&temp("nofile"), &other), None);
    }

    #[test]
    fn bad_input_is_refused_and_saves_nothing() {
        let (file, store) = (temp("bad"), MemoryTokenStore::default());
        assert!(set_with(&file, &store, &[], "my-pc", TOKEN).is_err());
        assert!(set_with(&file, &store, &["a b".into()], "my-pc", TOKEN).is_err());
        assert!(set_with(&file, &store, &urls(), "Bad Name!", TOKEN).is_err());
        assert!(set_with(&file, &store, &urls(), "my-pc", "short").is_err());
        assert!(!file.exists());
        assert_eq!(store.load().unwrap(), None);
    }

    #[test]
    fn clearing_removes_both_and_is_repeatable() {
        let (file, store) = (temp("clear"), MemoryTokenStore::default());
        set_with(&file, &store, &urls(), "my-pc", TOKEN).unwrap();
        clear_with(&file, &store).unwrap();
        assert_eq!(view_with(&file, &store), None);
        assert_eq!(store.load().unwrap(), None);
        clear_with(&file, &store).unwrap();
    }

    #[test]
    fn debug_output_hides_the_token() {
        let view = WakeRelayView {
            urls: vec!["h:1".into()],
            pc: "p".into(),
            token: TOKEN.into(),
        };
        assert!(!format!("{view:?}").contains(TOKEN));
    }

    #[test]
    fn unauthenticated_paths_never_carry_it() {
        for p in crate::hello::PUBLIC_PATHS {
            assert!(!p.contains("wake") && !p.contains("status") && !p.contains("info"));
        }
    }
}
