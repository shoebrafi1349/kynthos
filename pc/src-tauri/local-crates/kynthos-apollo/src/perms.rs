//! Giving a freshly paired client the permissions it needs to launch apps.
//!
//! The host gives a new client a restricted mask that cannot launch anything.
//! When that exact mask shows up, it is replaced: by the mask and per-client
//! keys of a reference client when this PC has one (a hand-written
//! `reference-client.json`, or another client already at `REFERENCE_MASK`),
//! otherwise by `DEFAULT_MASK` and `family_defaults`. A client with any other
//! mask is never touched, except that a device Kynthos lets only play is held
//! to `PLAYER_MASK`.
//!
//! The permission bits come from the Vibepollo web UI (see
//! `docs/vibepollo-settings.md`).

use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use specta::Type;
use std::collections::HashSet;
use std::path::PathBuf;
use std::sync::RwLock;

/// Vibepollo permission bits: what a client may send as input.
pub const PERM_INPUT_CONTROLLER: u64 = 256;
pub const PERM_INPUT_TOUCH: u64 = 512;
pub const PERM_INPUT_PEN: u64 = 1024;
pub const PERM_INPUT_MOUSE: u64 = 2048;
pub const PERM_INPUT_KEYBOARD: u64 = 4096;
/// Operations: clipboard, file transfer and host commands.
pub const PERM_CLIPBOARD_SET: u64 = 65_536;
pub const PERM_CLIPBOARD_READ: u64 = 131_072;
pub const PERM_FILE_UPLOAD: u64 = 262_144;
pub const PERM_FILE_DOWNLOAD: u64 = 524_288;
pub const PERM_SERVER_COMMANDS: u64 = 1_048_576;
/// Actions: see the app list, view a stream, launch an app.
pub const PERM_LIST: u64 = 16_777_216;
pub const PERM_VIEW: u64 = 33_554_432;
pub const PERM_LAUNCH: u64 = 67_108_864;

const ALL_INPUT: u64 = PERM_INPUT_CONTROLLER
    | PERM_INPUT_TOUCH
    | PERM_INPUT_PEN
    | PERM_INPUT_MOUSE
    | PERM_INPUT_KEYBOARD;
/// What a newly paired client starts with: list and view only, no launch permission.
pub const RESTRICTED_MASK: u64 = PERM_LIST | PERM_VIEW;
/// What Kynthos gives a new device when there is no reference client: every action and every input
/// plus the clipboard. Not file upload or download, and not host (server) commands, so a device
/// paired by a stranger cannot run commands on the PC.
pub const DEFAULT_MASK: u64 =
    RESTRICTED_MASK | PERM_LAUNCH | ALL_INPUT | PERM_CLIPBOARD_SET | PERM_CLIPBOARD_READ;
/// The first personal phone's mask (`DEFAULT_MASK` plus host commands): how a reference client is
/// recognised when no name is configured.
pub const REFERENCE_MASK: u64 = DEFAULT_MASK | PERM_SERVER_COMMANDS;
/// What a phone that may only play gets: the list, the picture, launching and every input. No
/// clipboard, no files, no host commands.
pub const PLAYER_MASK: u64 = RESTRICTED_MASK | PERM_LAUNCH | ALL_INPUT;

/// What Kynthos knows about the host's clients, by the name the host has for them.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct KnownClients {
    /// Never above `PLAYER_MASK`: play-only phones, and removed devices until the host let them go.
    pub play_only: HashSet<String>,
    /// Devices with full control.
    pub full: HashSet<String>,
}

static KNOWN: RwLock<Option<KnownClients>> = RwLock::new(None);

/// The device list says who may do what, each time it changes.
pub fn set_known_clients(known: KnownClients) {
    *KNOWN.write().unwrap_or_else(|e| e.into_inner()) = Some(known);
}

pub fn known_clients() -> KnownClients {
    KNOWN
        .read()
        .unwrap_or_else(|e| e.into_inner())
        .clone()
        .unwrap_or_default()
}

/// Optional file naming a paired client whose per-client keys are copied:
/// `%APPDATA%\app.kynthos.pc\apollo\reference-client.json`, `{"name":"..."}`.
/// Absent (a family PC) means no named reference: any other client already at
/// `REFERENCE_MASK` serves, and with none at all `family_defaults` apply.
const REFERENCE_FILE: &str = "reference-client.json";
/// Per-client keys used when there is no reference client. Vibepollo's own
/// defaults, except `always_use_virtual_display`, which is on so the stream
/// stays off the main screen. Keys with no documented default (`display_mode`,
/// `do`, `undo`) are left out and the host keeps its own.
pub fn family_defaults() -> Value {
    json!({
        "enable_legacy_ordering": true,
        "allow_client_commands": true,
        "always_use_virtual_display": true,
    })
}
/// Per-client keys that travel with the mask (same list as the Python tool).
pub const COPIED_KEYS: [&str; 6] = [
    "display_mode",
    "do",
    "undo",
    "enable_legacy_ordering",
    "allow_client_commands",
    "always_use_virtual_display",
];

/// The name inside a `reference-client.json` body; empty or malformed means none.
pub fn parse_reference_name(bytes: &[u8]) -> Option<String> {
    let v: Value = serde_json::from_slice(bytes).ok()?;
    let name = v.get("name")?.as_str()?.trim();
    (!name.is_empty()).then(|| name.to_string())
}

/// Reads the reference client name from the file, each time it is needed, so the
/// same exe serves a personal install (file written by hand) and a family PC.
pub fn reference_name() -> Option<String> {
    parse_reference_name(&std::fs::read(apollo_dir().join(REFERENCE_FILE)).ok()?)
}

/// One update to send to the host.
#[derive(Debug, Clone, PartialEq)]
pub struct Grant {
    pub name: String,
    /// True when it takes rights away; that also happens with automatic granting off.
    pub lowers: bool,
    pub update: Value,
}

fn named_certs(list: &Value) -> &[Value] {
    list.get("named_certs")
        .and_then(Value::as_array)
        .map_or(&[], Vec::as_slice)
}

fn perm_of(client: &Value) -> Option<u64> {
    client.get("perm").and_then(Value::as_u64)
}

/// The per-client keys to copy: from the named reference client, else from any
/// other client already at the reference mask.
fn reference_client<'a>(
    clients: &'a [Value],
    target_uuid: &str,
    reference_name: Option<&str>,
) -> Option<&'a Value> {
    clients
        .iter()
        .find(|c| {
            reference_name.is_some() && c.get("name").and_then(Value::as_str) == reference_name
        })
        .or_else(|| {
            clients.iter().find(|c| {
                perm_of(c) == Some(REFERENCE_MASK)
                    && c.get("uuid").and_then(Value::as_str) != Some(target_uuid)
            })
        })
}

/// The mask a reference client lends: its own when it can launch apps, else the built-in default.
fn reference_mask(reference: &Value) -> u64 {
    perm_of(reference)
        .filter(|p| p & PERM_LAUNCH != 0)
        .unwrap_or(DEFAULT_MASK)
}

/// The change a play-only client needs, if any: a new one gets `PLAYER_MASK`, and one that has more
/// loses the rest, host commands included. One the person limited further is left alone.
fn player_grant(client: &Value) -> Option<Grant> {
    let uuid = client.get("uuid").and_then(Value::as_str)?;
    let name = client.get("name").and_then(Value::as_str)?;
    let perm = perm_of(client)?;
    let lowers = perm & !PLAYER_MASK != 0;
    (lowers || perm == RESTRICTED_MASK).then(|| Grant {
        name: name.to_string(),
        lowers,
        update: json!({
            "uuid": uuid,
            "name": name,
            "perm": PLAYER_MASK,
            "do": [],
            "undo": [],
            "enable_legacy_ordering": true,
            "allow_client_commands": false,
            "always_use_virtual_display": true,
        }),
    })
}

/// Which clients should be changed, and what to send for each. Rights are only ever added to a
/// client at exactly the restricted mask, or to one Kynthos itself limited that now has full control.
pub fn grants_for(list: &Value) -> Vec<Grant> {
    grants_for_with(list, reference_name().as_deref(), &known_clients())
}

/// `grants_for` with an explicit reference client name and known devices.
pub fn grants_for_with(
    list: &Value,
    reference_name: Option<&str>,
    known: &KnownClients,
) -> Vec<Grant> {
    let name_of = |c: &Value| {
        c.get("name")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_string()
    };
    let (limited, others): (Vec<&Value>, Vec<&Value>) = named_certs(list)
        .iter()
        .partition(|c| known.play_only.contains(&name_of(c)));
    let mut grants: Vec<Grant> = limited.into_iter().filter_map(player_grant).collect();
    grants.extend(full_grants(list, &others, reference_name, |c| {
        perm_of(c) == Some(RESTRICTED_MASK)
            || (perm_of(c) == Some(PLAYER_MASK) && known.full.contains(&name_of(c)))
    }));
    grants
}

fn full_grants(
    list: &Value,
    candidates: &[&Value],
    reference_name: Option<&str>,
    wanted: impl Fn(&Value) -> bool,
) -> Vec<Grant> {
    let clients = named_certs(list);
    candidates
        .iter()
        .filter(|c| wanted(c))
        .filter_map(|c| {
            let uuid = c.get("uuid").and_then(Value::as_str)?;
            let name = c.get("name").and_then(Value::as_str).unwrap_or_default();
            let mut update = json!({ "uuid": uuid, "name": name, "perm": DEFAULT_MASK });
            if let Some(reference) = reference_client(clients, uuid, reference_name) {
                update["perm"] = json!(reference_mask(reference));
                for key in COPIED_KEYS {
                    if let Some(v) = reference.get(key) {
                        update[key] = v.clone();
                    }
                }
            } else if let (Some(obj), Some(defaults)) =
                (update.as_object_mut(), family_defaults().as_object())
            {
                for (k, v) in defaults {
                    obj.insert(k.clone(), v.clone());
                }
            }
            Some(Grant {
                name: name.to_string(),
                lowers: false,
                update,
            })
        })
        .collect()
}

/// The setting and what the automation has done so far.
#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(default)]
pub struct AutoGrantSettings {
    /// `auto_grant_permissions`: on by default, and only ever for the restricted mask.
    pub auto_grant_permissions: bool,
    pub granted_count: u32,
    pub last_client: Option<String>,
    /// When the last grant happened, IST, "2026-10-09 12:16".
    pub last_at: Option<String>,
}

impl Default for AutoGrantSettings {
    fn default() -> Self {
        Self {
            auto_grant_permissions: true,
            granted_count: 0,
            last_client: None,
            last_at: None,
        }
    }
}

fn apollo_dir() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id())
        .join("apollo")
}

fn path() -> PathBuf {
    apollo_dir().join("permissions.json")
}

impl AutoGrantSettings {
    pub fn load() -> Self {
        std::fs::read(path())
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default()
    }

    /// Writes a `.new` sibling first, then swaps it in.
    pub fn save(&self) -> std::io::Result<()> {
        let target = path();
        if let Some(dir) = target.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let tmp = target.with_extension("json.new");
        std::fs::write(&tmp, serde_json::to_vec_pretty(self)?)?;
        std::fs::rename(tmp, target)
    }

    pub fn record(&mut self, client: &str, at: String) {
        self.granted_count += 1;
        self.last_client = Some(client.to_string());
        self.last_at = Some(at);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn list() -> Value {
        json!({ "named_certs": [
            { "uuid": "s24", "name": "Reference phone", "perm": REFERENCE_MASK,
              "display_mode": "1080x2340x120", "do": [{"cmd": "x"}], "undo": [],
              "enable_legacy_ordering": true, "allow_client_commands": true,
              "always_use_virtual_display": false, "connected": true },
            { "uuid": "tv", "name": "TV", "perm": RESTRICTED_MASK },
            { "uuid": "custom", "name": "Tablet", "perm": 67_108_864u64 },
            { "uuid": "better", "name": "PC", "perm": 134_217_728u64 },
        ]})
    }

    #[test]
    fn the_masks_are_the_documented_numbers() {
        assert_eq!(RESTRICTED_MASK, 50_331_648);
        assert_eq!(REFERENCE_MASK, 118_693_632);
        assert_eq!(DEFAULT_MASK, 117_645_056);
    }

    #[test]
    fn the_default_mask_launches_and_inputs_but_never_transfers_files_or_runs_commands() {
        assert_ne!(DEFAULT_MASK & PERM_LAUNCH, 0);
        assert_ne!(DEFAULT_MASK & PERM_LIST, 0);
        assert_ne!(DEFAULT_MASK & PERM_VIEW, 0);
        assert_eq!(DEFAULT_MASK & ALL_INPUT, ALL_INPUT);
        assert_eq!(
            DEFAULT_MASK & (PERM_FILE_UPLOAD | PERM_FILE_DOWNLOAD | PERM_SERVER_COMMANDS),
            0
        );
        assert_eq!(RESTRICTED_MASK & PERM_LAUNCH, 0);
    }

    #[test]
    fn only_the_restricted_mask_is_granted() {
        let grants = grants_for(&list());
        assert_eq!(grants.len(), 1);
        assert_eq!(grants[0].name, "TV");
        assert_eq!(grants[0].update["uuid"], "tv");
        assert_eq!(grants[0].update["perm"], REFERENCE_MASK);
    }

    #[test]
    fn with_no_reference_the_built_in_default_mask_is_used() {
        let l = json!({ "named_certs": [{ "uuid": "t", "name": "T", "perm": RESTRICTED_MASK }] });
        assert_eq!(
            grants_for_with(&l, None, &KnownClients::default())[0].update["perm"],
            DEFAULT_MASK
        );
    }

    #[test]
    fn a_reference_that_cannot_launch_lends_no_mask() {
        let l = json!({ "named_certs": [
            { "uuid": "r", "name": "Ref", "perm": RESTRICTED_MASK, "display_mode": "720p" },
            { "uuid": "t", "name": "T", "perm": RESTRICTED_MASK },
        ]});
        let g = grants_for_with(&l, Some("Ref"), &KnownClients::default());
        let t = g.iter().find(|x| x.update["uuid"] == "t").unwrap();
        assert_eq!(t.update["perm"], DEFAULT_MASK);
    }

    #[test]
    fn the_reference_clients_per_client_keys_come_along() {
        let g = &grants_for(&list())[0].update;
        assert_eq!(g["display_mode"], "1080x2340x120");
        assert_eq!(g["enable_legacy_ordering"], true);
        assert_eq!(g["allow_client_commands"], true);
        assert_eq!(g["always_use_virtual_display"], false);
        assert!(g.get("connected").is_none());
        assert!(g["do"].is_array() && g["undo"].is_array());
    }

    #[test]
    fn without_a_reference_the_family_defaults_are_sent() {
        let l = json!({ "named_certs": [{ "uuid": "tv", "name": "TV", "perm": RESTRICTED_MASK }] });
        let grants = grants_for_with(&l, None, &KnownClients::default());
        assert_eq!(
            grants[0].update,
            json!({
                "uuid": "tv", "name": "TV", "perm": DEFAULT_MASK,
                "enable_legacy_ordering": true,
                "allow_client_commands": true,
                "always_use_virtual_display": true,
            })
        );
    }

    #[test]
    fn a_named_reference_wins_over_the_mask_match() {
        let l = json!({ "named_certs": [
            { "uuid": "a", "name": "Other", "perm": REFERENCE_MASK, "display_mode": "720p" },
            { "uuid": "b", "name": "Mine", "perm": 67_108_864u64, "display_mode": "1440p" },
            { "uuid": "tv", "name": "TV", "perm": RESTRICTED_MASK },
        ]});
        assert_eq!(
            grants_for_with(&l, Some("Mine"), &KnownClients::default())[0].update["display_mode"],
            "1440p"
        );
        assert_eq!(
            grants_for_with(&l, None, &KnownClients::default())[0].update["display_mode"],
            "720p"
        );
    }

    #[test]
    fn the_reference_name_comes_from_the_file_body() {
        assert_eq!(
            parse_reference_name(br#"{"name":" Reference phone "}"#).as_deref(),
            Some("Reference phone")
        );
        assert_eq!(parse_reference_name(br#"{"name":""}"#), None);
        assert_eq!(parse_reference_name(br#"{"other":1}"#), None);
        assert_eq!(parse_reference_name(b"not json"), None);
        assert_eq!(parse_reference_name(b""), None);
    }

    #[test]
    fn any_other_client_at_the_reference_mask_serves_as_reference() {
        let l = json!({ "named_certs": [
            { "uuid": "a", "name": "Other phone", "perm": REFERENCE_MASK, "display_mode": "720p" },
            { "uuid": "tv", "name": "TV", "perm": RESTRICTED_MASK },
        ]});
        assert_eq!(grants_for(&l)[0].update["display_mode"], "720p");
    }

    #[test]
    fn nothing_to_do_for_empty_or_odd_lists() {
        assert!(grants_for(&json!({})).is_empty());
        assert!(grants_for(&json!({ "named_certs": [] })).is_empty());
        assert!(grants_for(&json!({ "named_certs": [{ "uuid": "x" }] })).is_empty());
        assert!(grants_for(&json!(null)).is_empty());
    }

    #[test]
    fn the_setting_defaults_to_on_and_old_files_keep_it_on() {
        assert!(AutoGrantSettings::default().auto_grant_permissions);
        let s: AutoGrantSettings = serde_json::from_str("{}").unwrap();
        assert!(s.auto_grant_permissions);
        let off: AutoGrantSettings =
            serde_json::from_str(r#"{"auto_grant_permissions":false}"#).unwrap();
        assert!(!off.auto_grant_permissions);
    }

    fn known(play_only: &[&str], full: &[&str]) -> KnownClients {
        let set = |n: &[&str]| n.iter().map(|s| (*s).to_string()).collect();
        KnownClients {
            play_only: set(play_only),
            full: set(full),
        }
    }

    #[test]
    fn a_play_only_phone_never_copies_the_reference_clients_rights() {
        let l = json!({ "named_certs": [
            { "uuid": "r", "name": "Ref", "perm": REFERENCE_MASK, "do": [{ "cmd": "x" }], "allow_client_commands": true },
            { "uuid": "p", "name": "Guest", "perm": RESTRICTED_MASK },
        ]});
        let g = grants_for_with(&l, Some("Ref"), &known(&["Guest"], &["Ref"]));
        assert_eq!(g.len(), 1);
        assert_eq!(g[0].update["perm"], PLAYER_MASK);
        assert_eq!(g[0].update["do"], json!([]));
        assert_eq!(g[0].update["allow_client_commands"], false);
        assert!(!g[0].lowers);
        let extra = PERM_SERVER_COMMANDS | PERM_CLIPBOARD_READ | PERM_CLIPBOARD_SET;
        assert_eq!(
            PLAYER_MASK & (extra | PERM_FILE_UPLOAD | PERM_FILE_DOWNLOAD),
            0
        );
    }

    #[test]
    fn a_demoted_phone_loses_the_rest_and_a_promoted_one_gets_it_back() {
        let at =
            |perm: u64| json!({ "named_certs": [{ "uuid": "p", "name": "Phone", "perm": perm }] });
        let down = grants_for_with(&at(REFERENCE_MASK), None, &known(&["Phone"], &[]));
        assert!(down[0].lowers);
        assert_eq!(down[0].update["perm"], PLAYER_MASK);
        // Settled: nothing more to send.
        assert!(grants_for_with(&at(PLAYER_MASK), None, &known(&["Phone"], &[])).is_empty());
        let up = grants_for_with(&at(PLAYER_MASK), None, &known(&[], &["Phone"]));
        assert_eq!(up[0].update["perm"], DEFAULT_MASK);
        // A client Kynthos does not know keeps what the person gave it.
        assert!(grants_for_with(&at(PLAYER_MASK), None, &known(&[], &[])).is_empty());
        // Limited further by hand: left alone.
        assert!(grants_for_with(&at(PERM_VIEW), None, &known(&["Phone"], &[])).is_empty());
    }
}
