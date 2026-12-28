//! Paired device records, roles and the token check, shared by the PC app and the Kynthos hub.
//! Only SHA-256 hashes of tokens are stored.

use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use specta::Type;

/// What a paired device may do. Devices paired before roles existed are phones.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum DeviceRole {
    /// Everything: downloads, uninstall, settings, PC controls.
    #[default]
    Phone,
    /// Read anything, launch and quit games, send a game to the phone,
    /// pause and resume downloads.
    Tv,
}

impl DeviceRole {
    /// Whether this role may ask the PC to pair it with the streaming host. Both phone and TV
    /// stream; a role added later must opt in.
    pub fn can_stream(self) -> bool {
        match self {
            DeviceRole::Phone | DeviceRole::Tv => true,
        }
    }

    /// Whether this role may call `method` on `path` (relative to /api/v1).
    pub fn allows(self, method: &str, path: &str) -> bool {
        match self {
            DeviceRole::Phone => true,
            DeviceRole::Tv => {
                let path = path.trim_end_matches('/');
                (method.eq_ignore_ascii_case("GET") && !PHONE_ONLY_READS.contains(&path))
                    || TV_ACTIONS.contains(&path)
                    || is_job_pause_or_resume(path)
                    || (is_tv_thumb(path)
                        && (method.eq_ignore_ascii_case("PUT")
                            || method.eq_ignore_ascii_case("DELETE")))
            }
        }
    }
}

/// How much of the PC a paired phone may use. A TV has its own short list (`DeviceRole::Tv`) and
/// ignores this.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum DeviceAccess {
    /// Everything the Kynthos phone app offers. Devices paired before this existed keep it.
    #[default]
    Full,
    /// Browse, play, wake the PC and use the phone as the TV remote. No settings, files, screen
    /// picture, power, programs or unlock. While it streams it still moves the PC's mouse and
    /// keyboard, because that is what streaming is.
    Player,
}

impl DeviceAccess {
    /// Whether this access allows `method` on `path` (relative to /api/v1). Everything that is not
    /// listed is refused, so a new route is closed to a player until somebody opens it.
    pub fn allows(self, method: &str, path: &str) -> bool {
        match self {
            DeviceAccess::Full => true,
            DeviceAccess::Player => {
                let path = path.trim_end_matches('/');
                if method.eq_ignore_ascii_case("GET") {
                    PLAYER_READS.contains(&path) || is_player_read(path)
                } else {
                    method.eq_ignore_ascii_case("POST") && PLAYER_ACTIONS.contains(&path)
                }
            }
        }
    }
}

/// What a player may read: the library, its pictures, what is running, and the TV.
const PLAYER_READS: &[&str] = &[
    "/status",
    "/ping",
    "/events",
    "/home",
    "/library",
    "/library/collections",
    "/library/cover",
    "/art",
    "/img",
    "/session",
    "/stream/live",
    "/streams/reports",
    "/launcher/layout",
    "/pc/info",
    "/pc/ready",
    "/pc/ready/speed",
    "/pc/volume",
    "/apollo/apps",
    "/kynthos/latest",
    "/kynthos/apk",
    "/tv/events",
    "/tv/state",
    "/tv/edge",
    "/tv/wall",
    "/tv/alarms",
];

/// What a player may do.
const PLAYER_ACTIONS: &[&str] = &[
    "/launch-orientation",
    "/session/end",
    "/stream/live",
    "/streams/report",
    "/host/pair",
    "/tonight",
    "/pc/volume",
    "/pc/wake",
    "/tv/event",
];

/// `/covers/<id>`, `/apollo/apps/<id>/image`, `/tv/thumb/<kind>/<name>` and `/tv/event/photo/<id>`.
fn is_player_read(path: &str) -> bool {
    let parts: Vec<&str> = path.split('/').collect();
    match parts.as_slice() {
        ["", "covers", id] | ["", "apollo", "apps", id, "image"] => !id.is_empty(),
        ["", "tv", "thumb", kind, name] => !kind.is_empty() && !name.is_empty(),
        ["", "tv", "event", "photo", id] => !id.is_empty(),
        _ => false,
    }
}

/// A device that has not called for this long has to be paired again.
pub const IDLE_DAYS_UNTIL_EXPIRED: i64 = 90;

/// Reads a TV may not make: the live picture of the PC's screen.
const PHONE_ONLY_READS: &[&str] = &[
    "/pc/screen",
    "/notifications",
    "/pc/laptop",
    "/pc/lights/state",
    "/pc/lights/cities",
    "/pc/playtime/summary",
    "/pc/playtime/game",
    "/pc/unlock",
    "/pc/unlock/log",
    "/settings-questions",
    "/library/saves",
];

/// The only changes a TV may make.
const TV_ACTIONS: &[&str] = &[
    "/launch-orientation",
    "/session/end",
    "/inbox",
    "/downloads/pause-all",
    "/downloads/resume-all",
    "/launcher/layout",
    "/streams/report",
    // Showing a hidden game again (the list itself is a plain read).
    "/library/unhide",
    // The TV's quick menu: the PC's volume from the couch, and its power (sleep, lock, shut down;
    // restart is refused in the handler).
    "/pc/volume",
    // This is the POST (power actions); `GET /pc/power` (battery state) is a plain read the TV does not need.
    "/pc/power",
    // Pairing the TV with the streaming host right after pairing with Kynthos.
    "/host/pair",
    // The Tonight row (a POST because the TV sends its installed apps). `/ask` stays phone-only.
    "/tonight",
    // The TV shares its Family wall (a PUT) so phones can read it; phones send changes as events.
    "/tv/wall",
    // The TV shares its live state (volume, now playing, screen) in memory; phones read it with a GET.
    "/tv/state",
    // Round 62: the TV tells the phone its D-pad hit the end of a row (`remote.edge`, a direction only).
    "/tv/edge",
    // The device tells the PC which relay device id it got, so the PC can revoke it later.
    "/relay/linked",
    // The hub wakes a sleeping PC when someone presses Play on the TV.
    "/pc/wake",
    // A device paired before the relay existed asks to join away mode.
    "/relay/join",
    // The hub's away relay: the TV makes a one-time code for a phone and can remove a phone that joined
    // that way (the same two calls exist under /relay/v1 on the public address).
    "/relay/invite",
    "/relay/revoke",
];

/// `/downloads/<id>/pause`, `/resume` or `/remove` (clears a finished job,
/// files kept): one id segment, nothing else.
fn is_job_pause_or_resume(path: &str) -> bool {
    let parts: Vec<&str> = path.split('/').collect();
    matches!(parts.as_slice(), ["", "downloads", id, "pause" | "resume" | "remove"] if !id.is_empty())
}

/// `/tv/thumb/<kind>/<name>`: the TV puts and deletes its thumbnails (any device reads them with a GET).
fn is_tv_thumb(path: &str) -> bool {
    let parts: Vec<&str> = path.split('/').collect();
    matches!(parts.as_slice(), ["", "tv", "thumb", kind, name] if !kind.is_empty() && !name.is_empty())
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
pub struct PairedDevice {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub role: DeviceRole,
    #[serde(default)]
    pub access: DeviceAccess,
    pub paired_at: DateTime<Utc>,
    #[serde(default)]
    pub last_seen: Option<DateTime<Utc>>,
    /// The Kynthos app version the device reported (`X-Kynthos-Version`, or a
    /// `Kynthos/<version>` user agent), once it has said.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub app_version: Option<String>,
    /// How the device paired: `lan`, `tailscale`, `local`, `request` or `guest`.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub created_via: Option<String>,
    /// The address the device last called from.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub last_ip: Option<String>,
    /// Hex SHA-256 of the token; never exposed to the UI.
    #[serde(skip_serializing_if = "String::is_empty", default)]
    #[specta(skip)]
    pub token_hash: String,
    /// The name the streaming host knows this device by, once it asked for host pairing.
    /// Revoking the device removes that host client too.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[specta(skip)]
    pub host_client_name: Option<String>,
    /// How many one-time host pairing codes this approved pairing already got.
    #[serde(default, skip_serializing_if = "is_zero")]
    #[specta(skip)]
    pub host_pair_tries: u32,
    /// A friend's phone with a guest pass (see `guest`). Ask `is_guest`, which also knows a pass whose
    /// marker was lost.
    #[serde(
        default,
        deserialize_with = "crate::guest::read_marker",
        skip_serializing_if = "std::ops::Not::not"
    )]
    pub guest: bool,
    /// When the guest pass ends. Only guests have one.
    #[serde(
        default,
        deserialize_with = "crate::guest::read_end",
        skip_serializing_if = "Option::is_none"
    )]
    pub expires_at: Option<DateTime<Utc>>,
    /// Where the device stands with the Supabase relay (away mode).
    #[serde(default)]
    pub relay: RelayLink,
}

impl PairedDevice {
    /// Whether this device may call `method` on `path` (relative to /api/v1).
    pub fn allows(&self, method: &str, path: &str) -> bool {
        if self.is_guest() {
            return crate::guest::guest_allows(method, path);
        }
        self.role.allows(method, path)
            && (self.role == DeviceRole::Tv || self.access.allows(method, path))
    }

    /// Whether this is a guest, by any trace of a pass.
    pub fn is_guest(&self) -> bool {
        self.guest
            || self.expires_at.is_some()
            || self.created_via.as_deref() == Some(crate::guest::GUEST_VIA)
    }

    /// Whether the token no longer counts: a guest pass that is over, or a device that has been
    /// away too long.
    pub fn is_expired(&self, now: DateTime<Utc>) -> bool {
        let runs = |end: DateTime<Utc>| now < end && end - now <= crate::guest::longest_believed();
        if self.is_guest() && !self.expires_at.is_some_and(runs) {
            return true;
        }
        let seen = self.last_seen.unwrap_or(self.paired_at).max(self.paired_at);
        now - seen > chrono::Duration::days(IDLE_DAYS_UNTIL_EXPIRED)
    }
}

/// A device's relay state. The PC cannot read the relay's device list, so it records what it
/// did (an invite) and what the device reported (its relay device id after claiming).
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct RelayLink {
    /// The relay role the invite was made for: `phone` or `tv`.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub role: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub invited_at: Option<DateTime<Utc>>,
    /// The id the device got when it claimed the invite; needed to revoke it.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub device_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub revoked_at: Option<DateTime<Utc>>,
    /// The app variant the device reported when it paired (`phone` or `tv`).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reported_variant: Option<String>,
}

/// A relay device id is a UUID: 36 characters of hex and dashes.
pub fn is_relay_device_id(id: &str) -> bool {
    id.len() == 36 && id.chars().all(|c| c.is_ascii_hexdigit() || c == '-')
}

fn is_zero(n: &u32) -> bool {
    *n == 0
}

pub fn hash_token(token: &str) -> String {
    let digest = Sha256::digest(token.as_bytes());
    digest.iter().map(|b| format!("{b:02x}")).collect()
}

/// The app version a request announces: `X-Kynthos-Version`, else the version
/// after `Kynthos/` in the user agent. Short and plain, or ignored.
pub fn reported_app_version(headers: &axum::http::HeaderMap) -> Option<String> {
    let plain = |v: &str| {
        let v = v.trim();
        let ok = !v.is_empty()
            && v.len() <= 40
            && v.chars()
                .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_' | '+'));
        ok.then(|| v.to_string())
    };
    let header = |name: &str| headers.get(name).and_then(|v| v.to_str().ok());
    header("x-kynthos-version").and_then(plain).or_else(|| {
        let agent = header("user-agent")?;
        let rest = agent.split("Kynthos/").nth(1)?;
        plain(rest.split([' ', ';', '(']).next()?)
    })
}

/// Compares without exiting early on the first differing byte.
pub fn constant_time_eq(a: &str, b: &str) -> bool {
    a.len() == b.len()
        && a.bytes()
            .zip(b.bytes())
            .fold(0u8, |acc, (x, y)| acc | (x ^ y))
            == 0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_phone_may_do_anything_and_a_tv_only_reads_plus_its_few_actions() {
        assert!(DeviceRole::Phone.allows("POST", "/tv/event"));
        assert!(DeviceRole::Phone.allows("GET", "/library/collections"));
        assert!(DeviceRole::Tv.allows("GET", "/library/collections"));
        assert!(!DeviceRole::Tv.allows("POST", "/library/collections"));
        assert!(DeviceRole::Tv.allows("GET", "/tv/events"));
        assert!(DeviceRole::Tv.allows("GET", "/pc/ready/speed"));
        assert!(DeviceRole::Tv.allows("PUT", "/tv/wall"));
        assert!(DeviceRole::Tv.allows("POST", "/pc/wake"));
        assert!(!DeviceRole::Tv.allows("POST", "/tv/event"));
        assert!(!DeviceRole::Tv.allows("GET", "/pc/screen"));
        assert!(!DeviceRole::Tv.allows("GET", "/pc/lights/state"));
        assert!(!DeviceRole::Tv.allows("GET", "/pc/lights/cities"));
        assert!(DeviceRole::Phone.allows("GET", "/pc/lights/state"));
        assert!(DeviceRole::Phone.allows("GET", "/pc/lights/cities"));
        assert!(!DeviceRole::Tv.allows("POST", "/pc/lights"));
        assert!(!DeviceRole::Tv.allows("POST", "/pc/lights/resume"));
    }

    #[test]
    fn a_player_plays_and_nothing_else() {
        let p = DeviceAccess::Player;
        for (m, path) in [
            ("GET", "/library"),
            ("GET", "/art"),
            ("GET", "/pc/ready/speed"),
            ("GET", "/apollo/apps/ab-12/image"),
            ("GET", "/tv/thumb/album/1.jpg"),
            ("POST", "/session/end"),
            ("POST", "/host/pair"),
            ("POST", "/tv/event"),
            ("POST", "/pc/wake"),
        ] {
            assert!(p.allows(m, path), "{m} {path}");
        }
        for (m, path) in [
            ("GET", "/pc/screen"),
            ("GET", "/files"),
            ("GET", "/files/a.txt"),
            ("GET", "/notifications"),
            ("GET", "/pc/unlock"),
            ("GET", "/a/new/route"),
            ("GET", "/covers/"),
            ("GET", "/apollo/apps/ab/options"),
            ("POST", "/library/exe"),
            ("GET", "/library/saves"),
            ("POST", "/library/saves/bring-back"),
            ("POST", "/library/uninstall"),
            ("POST", "/files"),
            ("POST", "/pc/power"),
            ("POST", "/pc/unlock/key"),
            ("POST", "/apollo/apps/ab/options"),
            ("POST", "/tv/thumb/album/1.jpg"),
            ("DELETE", "/library"),
            ("PUT", "/tv/wall"),
        ] {
            assert!(!p.allows(m, path), "{m} {path}");
        }
        assert!(DeviceAccess::Full.allows("POST", "/library/exe"));
    }

    #[test]
    fn an_older_device_keeps_full_access_and_a_tv_ignores_it() {
        let old: PairedDevice =
            serde_json::from_str(r#"{"id":"a","name":"Phone","paired_at":"2026-10-01T00:00:00Z"}"#)
                .unwrap();
        assert_eq!(old.access, DeviceAccess::Full);
        assert!(old.allows("POST", "/pc/power"));
        let tv = PairedDevice {
            role: DeviceRole::Tv,
            access: DeviceAccess::Player,
            ..old
        };
        assert!(tv.allows("PUT", "/tv/wall"));
        assert!(!tv.allows("GET", "/pc/screen"));
    }

    #[test]
    fn a_device_expires_after_ninety_days_without_a_call() {
        let mut d: PairedDevice =
            serde_json::from_str(r#"{"id":"a","name":"Phone","paired_at":"2026-01-01T00:00:00Z"}"#)
                .unwrap();
        let day = |n| d.paired_at + chrono::Duration::days(n);
        let (ok, late, seen) = (day(90), day(91), day(80));
        assert!(!d.is_expired(ok));
        assert!(d.is_expired(late));
        d.last_seen = Some(seen);
        assert!(!d.is_expired(late));
    }

    #[test]
    fn playtime_reads_are_phone_only_and_never_allowed_on_tv() {
        assert!(DeviceRole::Phone.allows("GET", "/pc/playtime/summary"));
        assert!(DeviceRole::Phone.allows("GET", "/pc/playtime/game"));
        assert!(!DeviceRole::Tv.allows("GET", "/pc/playtime/summary"));
        assert!(!DeviceRole::Tv.allows("GET", "/pc/playtime/game"));
    }

    #[test]
    fn a_tv_may_put_and_delete_its_thumbnails_and_nothing_else_there() {
        assert!(DeviceRole::Tv.allows("PUT", "/tv/thumb/album/1.jpg"));
        assert!(DeviceRole::Tv.allows("DELETE", "/tv/thumb/sketch/a.jpg"));
        assert!(DeviceRole::Tv.allows("GET", "/tv/thumb/album/1.jpg"));
        assert!(!DeviceRole::Tv.allows("POST", "/tv/thumb/album/1.jpg"));
        assert!(!DeviceRole::Tv.allows("PUT", "/tv/thumb/album/1.jpg/extra"));
        assert!(!DeviceRole::Tv.allows("PUT", "/tv/thumb/album"));
    }

    #[test]
    fn tokens_hash_to_sha256_hex_and_compare_in_constant_time() {
        let h = hash_token("abc");
        assert_eq!(
            h,
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        assert!(constant_time_eq(&h, &hash_token("abc")));
        assert!(!constant_time_eq(&h, &hash_token("abd")));
        assert!(!constant_time_eq("a", "ab"));
    }

    #[test]
    fn the_app_version_comes_from_the_header_or_the_user_agent() {
        let mut headers = axum::http::HeaderMap::new();
        headers.insert("user-agent", "Kynthos/20.2.6 (Android)".parse().unwrap());
        assert_eq!(reported_app_version(&headers).as_deref(), Some("20.2.6"));
        headers.insert("x-kynthos-version", "9.9".parse().unwrap());
        assert_eq!(reported_app_version(&headers).as_deref(), Some("9.9"));
        headers.insert("x-kynthos-version", "bad value!".parse().unwrap());
        assert_eq!(reported_app_version(&headers).as_deref(), Some("20.2.6"));
    }
}
