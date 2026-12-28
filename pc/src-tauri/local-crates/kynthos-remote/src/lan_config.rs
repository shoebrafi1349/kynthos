//! `remote\lan.json`: whether LAN mode is on (default ON when there is no file), the port, and
//! this PC's stable Kynthos id.

use rand::Rng;
use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};

pub const SCHEMA_VERSION: u32 = 1;
pub const DEFAULT_PORT: u16 = 47110;

fn default_port() -> u16 {
    DEFAULT_PORT
}

/// A file that exists but has no `enabled` field was written before LAN mode defaulted to on:
/// it means off. Only an absent file defaults to on (`LanConfig::default`).
fn missing_enabled() -> bool {
    false
}

fn schema() -> u32 {
    SCHEMA_VERSION
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LanConfig {
    #[serde(default = "missing_enabled")]
    pub enabled: bool,
    #[serde(default = "default_port")]
    pub port: u16,
    #[serde(default = "schema")]
    pub schema_version: u32,
    /// Stable random id of this PC (16 hex characters).
    #[serde(default)]
    pub host_id: String,
    /// Windows MachineGuid this identity belongs to; a different one means the data was copied.
    #[serde(default)]
    pub machine_id: String,
    /// Set when `lan.json` exists but could not be read: this identity is temporary and
    /// `save_to` refuses to write it, so a locked file never gets a new `host_id` saved over it.
    #[serde(skip)]
    pub volatile: bool,
}

impl Default for LanConfig {
    fn default() -> Self {
        Self {
            enabled: true,
            port: DEFAULT_PORT,
            schema_version: SCHEMA_VERSION,
            host_id: String::new(),
            machine_id: String::new(),
            volatile: false,
        }
    }
}

/// Whether the test and dry-run environment variables count: debug builds and builds made with
/// the `test-env` feature only. A release build ignores them, so a stale variable can never move
/// the app's data or steer an elevated step.
pub const fn test_env_allowed() -> bool {
    cfg!(debug_assertions) || cfg!(feature = "test-env")
}

/// The app data folder; `KYNTHOS_SETUP_DATA_DIR` replaces it (tests and dry runs, never in a
/// release build).
pub fn data_dir() -> PathBuf {
    if test_env_allowed()
        && let Some(dir) = std::env::var_os("KYNTHOS_SETUP_DATA_DIR").filter(|d| !d.is_empty())
    {
        return PathBuf::from(dir);
    }
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id())
}

pub fn default_path() -> PathBuf {
    data_dir().join("remote").join("lan.json")
}

/// The public home-network certificate (the private key is in Credential Manager).
pub fn cert_path() -> PathBuf {
    data_dir().join("remote").join("lan-cert.der")
}

/// Moves a file that cannot be parsed aside as `<name>.broken-<yyyy-MM-dd>` (with the time added
/// when that name is taken), so it is kept for inspection and never silently replaced.
fn move_broken_aside(path: &Path) -> Option<PathBuf> {
    let now = chrono::Local::now();
    let mut target = path.as_os_str().to_owned();
    target.push(format!(".broken-{}", now.format("%Y-%m-%d")));
    let mut target = PathBuf::from(target);
    if target.exists() {
        let mut longer = target.into_os_string();
        longer.push(format!("-{}", now.format("%H%M%S")));
        target = PathBuf::from(longer);
    }
    match std::fs::rename(path, &target) {
        Ok(()) => Some(target),
        Err(e) => {
            tracing::error!("could not move the broken {} aside: {e}", path.display());
            None
        }
    }
}

/// Read attempts after the first one when the file exists but cannot be read (locked by an
/// antivirus scan or a backup, for instance), and the wait between them.
const READ_RETRIES: u32 = 3;
const READ_RETRY_DELAY: std::time::Duration = std::time::Duration::from_millis(200);

/// What reading `lan.json` gave.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Loaded {
    pub cfg: LanConfig,
    /// False when the file exists but could not be read (or could not be moved aside): the
    /// config is a stand-in and must not be saved.
    pub persist: bool,
    /// The config was rebuilt from a damaged file and should be saved now.
    pub save: bool,
}

/// A valid `hostId`: 16 hex characters.
fn is_valid_host_id(id: &str) -> bool {
    id.len() == 16 && id.bytes().all(|b| b.is_ascii_hexdigit())
}

/// Recovers what it can from a file that is not valid as a whole: `hostId`, `machineId`,
/// `enabled` and `port`, each only when present and valid. `None` when no valid `hostId` is
/// there (then a new identity is the only option). A field that is absent or invalid keeps its
/// existing-file default (`enabled` off).
pub fn recover(bytes: &[u8]) -> Option<LanConfig> {
    let text = String::from_utf8_lossy(bytes);
    let text = text.trim_start_matches('\u{feff}');
    let mut cfg = LanConfig {
        enabled: false,
        ..LanConfig::default()
    };
    if let Ok(serde_json::Value::Object(map)) = serde_json::from_str::<serde_json::Value>(text) {
        let host_id = map.get("hostId").and_then(|v| v.as_str())?;
        if !is_valid_host_id(host_id) {
            return None;
        }
        cfg.host_id = host_id.to_string();
        if let Some(m) = map.get("machineId").and_then(|v| v.as_str()) {
            cfg.machine_id = m.to_string();
        }
        if let Some(e) = map.get("enabled").and_then(|v| v.as_bool()) {
            cfg.enabled = e;
        }
        if let Some(p) = map
            .get("port")
            .and_then(|v| v.as_u64())
            .filter(|p| (1..=u64::from(u16::MAX)).contains(p))
        {
            cfg.port = p as u16;
        }
        return Some(cfg);
    }
    // Not JSON at all (cut off in the middle, say): the id is still readable as text.
    let at = text.find("\"hostId\"")?;
    let rest = &text[at + "\"hostId\"".len()..];
    let rest = rest.trim_start().strip_prefix(':')?.trim_start();
    let id = rest.strip_prefix('"')?.get(..16)?;
    if !is_valid_host_id(id) {
        return None;
    }
    cfg.host_id = id.to_string();
    Some(cfg)
}

/// Reads the file with `retries` more tries (`delay` apart) when it exists but cannot be read.
///
/// - Missing file: the defaults (LAN mode on), `persist` true.
/// - Unreadable after the retries: the defaults, `persist` false, logged as an error.
/// - Unparsable: moved to `lan.json.broken-<date>` first, then whatever `recover` finds is kept
///   (and saved); with no valid `hostId` the defaults are used and a new id follows.
pub fn load_checked(path: &Path, retries: u32, delay: std::time::Duration) -> Loaded {
    let mut attempt = 0;
    let bytes = loop {
        match std::fs::read(path) {
            Ok(b) => break b,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                return Loaded {
                    cfg: LanConfig::default(),
                    persist: true,
                    save: false,
                };
            }
            Err(e) if attempt < retries => {
                attempt += 1;
                tracing::warn!("could not read {} ({e}), trying again", path.display());
                std::thread::sleep(delay);
            }
            Err(e) => {
                tracing::error!(
                    "could not read {}: {e}; using a temporary identity and not saving it",
                    path.display()
                );
                return Loaded {
                    cfg: LanConfig::default(),
                    persist: false,
                    save: false,
                };
            }
        }
    };
    match serde_json::from_slice(bytes.strip_prefix(b"\xEF\xBB\xBF").unwrap_or(&bytes)) {
        Ok(cfg) => Loaded {
            cfg,
            persist: true,
            save: false,
        },
        Err(e) => {
            let kept = move_broken_aside(path);
            let recovered = recover(&bytes);
            tracing::error!(
                "{} is not valid ({e}); kept as {:?}, recovered the identity: {}",
                path.display(),
                kept,
                recovered.is_some()
            );
            Loaded {
                save: recovered.is_some(),
                cfg: recovered.unwrap_or_default(),
                // Never overwrite a broken file that could not be set aside.
                persist: kept.is_some(),
            }
        }
    }
}

/// `load_checked` with the standard retries.
pub fn load_from(path: &Path) -> LanConfig {
    load_checked(path, READ_RETRIES, READ_RETRY_DELAY).cfg
}

pub fn save_to(path: &Path, cfg: &LanConfig) -> std::io::Result<()> {
    if cfg.volatile {
        return Err(std::io::Error::other(
            "lan.json could not be read, so Kynthos will not overwrite it",
        ));
    }
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let tmp = path.with_extension("json.new");
    std::fs::write(&tmp, serde_json::to_vec_pretty(cfg)?)?;
    std::fs::rename(tmp, path)
}

fn new_host_id() -> String {
    let bytes: [u8; 8] = rand::rng().random();
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// This machine's Windows MachineGuid (readable without admin); `None` when unavailable.
#[cfg(windows)]
pub fn read_machine_id() -> Option<String> {
    use winreg::{RegKey, enums::*};
    RegKey::predef(HKEY_LOCAL_MACHINE)
        .open_subkey_with_flags(
            "SOFTWARE\\Microsoft\\Cryptography",
            KEY_READ | KEY_WOW64_64KEY,
        )
        .ok()?
        .get_value::<String, _>("MachineGuid")
        .ok()
        .map(|s| s.trim().to_lowercase())
        .filter(|s| !s.is_empty())
}

#[cfg(not(windows))]
pub fn read_machine_id() -> Option<String> {
    None
}

/// What the stored identity means on this machine.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum IdentityDecision {
    /// Nothing to change.
    Keep,
    /// First run with a machine id: record it, keep the host id.
    Record,
    /// The data came from another PC: new host id, drop the copied devices.
    Renew,
}

pub fn decide_identity(stored: &str, current: Option<&str>) -> IdentityDecision {
    match (stored.is_empty(), current) {
        (_, None) => IdentityDecision::Keep,
        (true, Some(_)) => IdentityDecision::Record,
        (false, Some(c)) if c == stored => IdentityDecision::Keep,
        (false, Some(_)) => IdentityDecision::Renew,
    }
}

/// Moves the copied paired-devices file aside (`devices.json.copied-<date>`).
fn back_up_copied_devices(devices_path: &Path) {
    if !devices_path.exists() {
        return;
    }
    let date = chrono::Local::now().format("%Y-%m-%d");
    let mut name = devices_path.as_os_str().to_owned();
    name.push(format!(".copied-{date}"));
    if let Err(e) = std::fs::rename(devices_path, PathBuf::from(name)) {
        tracing::warn!("could not back up the copied devices file: {e}");
        let _ = std::fs::remove_file(devices_path);
    }
}

/// Loads the config, makes sure it has a host id, and binds it to this machine. Call before the
/// device store is loaded, because a copied identity also clears the copied devices.
pub fn load_or_init_for_machine(
    path: &Path,
    devices_path: &Path,
    read_id: impl Fn() -> Option<String>,
) -> LanConfig {
    init_with(path, devices_path, read_id, READ_RETRIES, READ_RETRY_DELAY)
}

fn init_with(
    path: &Path,
    devices_path: &Path,
    read_id: impl Fn() -> Option<String>,
    retries: u32,
    delay: std::time::Duration,
) -> LanConfig {
    let loaded = load_checked(path, retries, delay);
    let mut cfg = loaded.cfg;
    if !loaded.persist {
        // The file is there but unreadable: run on a temporary identity, save nothing, keep the
        // copied-devices check out of it (it cannot be judged without the file).
        cfg.host_id = new_host_id();
        cfg.volatile = true;
        return cfg;
    }
    let mut dirty = loaded.save;
    if !is_valid_host_id(&cfg.host_id) {
        cfg.host_id = new_host_id();
        dirty = true;
    }
    let current = read_id();
    match decide_identity(&cfg.machine_id, current.as_deref()) {
        IdentityDecision::Keep => {}
        IdentityDecision::Record => {
            cfg.machine_id = current.unwrap_or_default();
            dirty = true;
        }
        IdentityDecision::Renew => {
            tracing::warn!(
                "Kynthos data came from another PC: new identity, pair your devices again"
            );
            cfg.host_id = new_host_id();
            cfg.machine_id = current.unwrap_or_default();
            back_up_copied_devices(devices_path);
            dirty = true;
        }
    }
    if dirty && let Err(e) = save_to(path, &cfg) {
        tracing::error!("could not save {}: {e}", path.display());
    }
    cfg
}

/// Loads the config and makes sure it has a host id (saving it when new).
pub fn load_or_init(path: &Path) -> LanConfig {
    load_or_init_for_machine(path, &path.with_file_name("devices.json"), read_machine_id)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("kynthos-lan-{name}-{}", new_host_id()));
        dir.join("remote").join("lan.json")
    }

    #[test]
    fn lan_mode_is_on_when_there_is_no_file() {
        assert!(LanConfig::default().enabled);
        assert!(load_from(&temp("missing")).enabled);
    }

    #[test]
    fn a_saved_off_stays_off() {
        let p = temp("off");
        let cfg = LanConfig {
            enabled: false,
            ..LanConfig::default()
        };
        save_to(&p, &cfg).unwrap();
        assert!(!load_from(&p).enabled);
        assert!(!load_or_init(&p).enabled);
    }

    #[test]
    fn a_corrupt_file_is_kept_as_broken_and_the_defaults_are_used() {
        let p = temp("corrupt");
        std::fs::create_dir_all(p.parent().unwrap()).unwrap();
        std::fs::write(&p, b"{nope").unwrap();
        assert!(load_from(&p).enabled);
        assert!(!p.exists(), "the broken file is moved, not left in place");
        let date = chrono::Local::now().format("%Y-%m-%d");
        let kept = p.with_file_name(format!("lan.json.broken-{date}"));
        assert_eq!(std::fs::read(&kept).unwrap(), b"{nope");
    }

    #[test]
    fn the_host_id_is_created_once_and_kept() {
        let p = temp("id");
        let first = load_or_init(&p);
        assert_eq!(first.host_id.len(), 16);
        assert!(first.enabled);
        assert_eq!(load_or_init(&p).host_id, first.host_id);
    }

    #[test]
    fn saved_settings_round_trip_in_camel_case() {
        let p = temp("rt");
        let cfg = LanConfig {
            enabled: true,
            port: 5000,
            ..LanConfig::default()
        };
        save_to(&p, &cfg).unwrap();
        let text = std::fs::read_to_string(&p).unwrap();
        assert!(text.contains("schemaVersion"));
        assert_eq!(load_from(&p), cfg);
    }

    #[test]
    fn identity_decision_covers_no_same_and_different_ids() {
        assert_eq!(decide_identity("", Some("a")), IdentityDecision::Record);
        assert_eq!(decide_identity("a", Some("a")), IdentityDecision::Keep);
        assert_eq!(decide_identity("a", Some("b")), IdentityDecision::Renew);
        assert_eq!(decide_identity("a", None), IdentityDecision::Keep);
    }

    #[test]
    fn an_existing_install_keeps_its_host_id_and_gains_a_machine_id() {
        let p = temp("rec");
        let old = LanConfig {
            host_id: "0123456789abcdef".into(),
            ..LanConfig::default()
        };
        save_to(&p, &old).unwrap();
        let dev = p.with_file_name("devices.json");
        let cfg = load_or_init_for_machine(&p, &dev, || Some("m1".into()));
        assert_eq!(cfg.host_id, "0123456789abcdef");
        assert_eq!(load_from(&p).machine_id, "m1");
    }

    #[test]
    fn copied_data_gets_a_new_identity_and_loses_its_devices() {
        let p = temp("copy");
        let old = LanConfig {
            host_id: "0123456789abcdef".into(),
            machine_id: "laptop".into(),
            ..LanConfig::default()
        };
        save_to(&p, &old).unwrap();
        let dev = p.with_file_name("devices.json");
        std::fs::write(&dev, b"{\"devices\":[]}").unwrap();
        let cfg = load_or_init_for_machine(&p, &dev, || Some("newpc".into()));
        assert_ne!(cfg.host_id, "0123456789abcdef");
        assert_eq!(cfg.host_id.len(), 16);
        assert_eq!(load_from(&p).machine_id, "newpc");
        assert!(!dev.exists());
        let kept = std::fs::read_dir(dev.parent().unwrap())
            .unwrap()
            .filter_map(Result::ok)
            .any(|e| {
                e.file_name()
                    .to_string_lossy()
                    .starts_with("devices.json.copied-")
            });
        assert!(kept);
        let again = load_or_init_for_machine(&p, &dev, || Some("newpc".into()));
        assert_eq!(again.host_id, cfg.host_id);
    }

    const NO_WAIT: std::time::Duration = std::time::Duration::ZERO;

    #[test]
    fn an_unreadable_file_is_retried_then_not_persisted_and_never_gets_a_new_saved_id() {
        let p = temp("locked");
        // A folder where the file should be: it exists but cannot be read (not "not found").
        std::fs::create_dir_all(&p).unwrap();
        let loaded = load_checked(&p, 3, NO_WAIT);
        assert!(!loaded.persist);
        let dev = p.with_file_name("devices.json");
        let cfg = init_with(&p, &dev, || Some("m1".into()), 3, NO_WAIT);
        assert!(cfg.volatile);
        assert_eq!(cfg.host_id.len(), 16);
        assert!(
            save_to(&p, &cfg).is_err(),
            "a temporary identity is never saved"
        );
        assert!(p.is_dir(), "the unreadable path was left alone");
    }

    #[test]
    fn a_missing_file_is_not_an_error_and_is_retried_zero_times() {
        let loaded = load_checked(&temp("nofile"), 3, std::time::Duration::from_secs(30));
        assert!(loaded.persist);
        assert!(loaded.cfg.enabled);
    }

    #[test]
    fn a_broken_file_keeps_its_host_id_machine_id_enabled_and_port() {
        let p = temp("recover");
        std::fs::create_dir_all(p.parent().unwrap()).unwrap();
        // Valid JSON with a wrong type for `port`: the struct parse fails, the fields survive.
        std::fs::write(
            &p,
            br#"{"hostId":"0123456789abcdef","machineId":"m9","enabled":true,"port":"oops"}"#,
        )
        .unwrap();
        let dev = p.with_file_name("devices.json");
        let cfg = init_with(&p, &dev, || Some("m9".into()), 0, NO_WAIT);
        assert_eq!(cfg.host_id, "0123456789abcdef");
        assert_eq!(cfg.machine_id, "m9");
        assert!(cfg.enabled);
        assert_eq!(cfg.port, DEFAULT_PORT, "an invalid port falls back");
        assert_eq!(load_from(&p), cfg, "the recovered config was saved");
        let date = chrono::Local::now().format("%Y-%m-%d");
        assert!(p.with_file_name(format!("lan.json.broken-{date}")).exists());
    }

    #[test]
    fn a_cut_off_file_still_gives_its_host_id_but_garbage_gets_a_new_one() {
        assert_eq!(
            recover(b"{\"hostId\": \"0123456789abcdef\", \"mach")
                .unwrap()
                .host_id,
            "0123456789abcdef"
        );
        assert!(recover(b"{\"hostId\":\"short\"}").is_none());
        assert!(recover(b"{nope").is_none());
        let p = temp("garbage");
        std::fs::create_dir_all(p.parent().unwrap()).unwrap();
        std::fs::write(&p, b"{nope").unwrap();
        let dev = p.with_file_name("devices.json");
        let cfg = init_with(&p, &dev, || None, 0, NO_WAIT);
        assert_eq!(cfg.host_id.len(), 16);
        assert!(!cfg.volatile);
    }

    #[test]
    fn a_missing_enabled_field_in_an_existing_file_means_off() {
        let p = temp("noenabled");
        std::fs::create_dir_all(p.parent().unwrap()).unwrap();
        std::fs::write(&p, br#"{"hostId":"0123456789abcdef","port":47110}"#).unwrap();
        assert!(!load_from(&p).enabled);
        // A file with a BOM still reads.
        std::fs::write(&p, b"\xEF\xBB\xBF{\"enabled\":true}").unwrap();
        assert!(load_from(&p).enabled);
        // Only an absent file is on.
        assert!(load_from(&temp("absent")).enabled);
    }
}
