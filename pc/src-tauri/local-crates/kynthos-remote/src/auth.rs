//! Phone pairing: a short-lived 6-digit code shown as a QR in Fit, exchanged
//! once for a long-lived bearer token. Only SHA-256 hashes of tokens are stored.

use chrono::{DateTime, Duration, Utc};
use rand::Rng;
use serde::{Deserialize, Serialize};
use std::net::IpAddr;
use std::path::PathBuf;

use crate::pair_codes::{PairCodes, Via, constant_time_eq};
pub use kynthos_hub_core::devices::{
    DeviceAccess, DeviceRole, PairedDevice, RelayLink, hash_token, reported_app_version,
};

/// How long a code started without a network choice stays valid (Tailscale and local).
/// LAN codes live `pair_codes::LAN_CODE_MINUTES`.
pub const PAIRING_CODE_MINUTES: i64 = crate::pair_codes::TAILSCALE_CODE_MINUTES;
/// Wrong codes allowed before a code is thrown away.
pub const MAX_PAIRING_FAILURES: u32 = crate::pair_codes::MAX_CODE_FAILURES;

/// The device has no host pairing tries left (or is gone).
#[derive(Debug, PartialEq, Eq)]
pub struct HostPairLimit;

/// One approved pairing gets this many one-time host pairing codes (the first, and a couple of
/// retries when the person was too slow). Pairing the device again starts over.
pub const MAX_HOST_PAIR_TRIES: u32 = 3;

/// The longest device name a person can give.
pub const MAX_DEVICE_NAME_CHARS: usize = 40;

/// Why a token does not let its device in.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NoEntry {
    /// No such device, or its time is over.
    Unknown,
    /// A guest calling from somewhere else than the home network.
    HomeOnly,
}

/// Why a guest pass could not be made longer.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ExtendError {
    /// No guest has that id, or the pass is over already.
    Over,
    /// It would end more than a day from now.
    TooLong,
    /// The device list could not be written.
    Save,
}

/// Why a device could not be renamed.
#[derive(Debug, PartialEq, Eq)]
pub enum RenameError {
    /// No paired device has that id.
    NotFound,
    /// The name is empty, too long or has control characters.
    Invalid,
    /// The device list could not be written.
    Save,
}

/// A name a person typed: trimmed, 1 to 40 characters, no control characters.
pub fn clean_device_name(raw: &str) -> Option<String> {
    let name = raw.trim();
    let ok = !name.is_empty()
        && name.chars().count() <= MAX_DEVICE_NAME_CHARS
        && !name
            .chars()
            .any(|c| c.is_control() || crate::pair_abuse::is_hidden_format_char(c));
    ok.then(|| name.to_string())
}

#[derive(Debug, Default, Serialize, Deserialize)]
struct Stored {
    devices: Vec<PairedDevice>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    leaving: Vec<LeavingClient>,
}

/// A host client whose device is gone. It is removed at once and again after `until`, because a
/// one-time code the device already had could still finish pairing in between.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LeavingClient {
    pub name: String,
    pub until: DateTime<Utc>,
    /// A guest: it is removed on every sweep until `until`, not only once afterwards.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub guest: bool,
}

/// Longer than a one-time host code lives.
const LEAVING_SECONDS: i64 = crate::host_pair::OTP_SECONDS as i64 + 60;
/// A host that cannot be asked for this long is not asked any more.
const LEAVING_GIVE_UP_DAYS: i64 = 30;

#[derive(Debug, Default)]
pub struct DeviceStore {
    devices: Vec<PairedDevice>,
    leaving: Vec<LeavingClient>,
    codes: PairCodes,
    path: Option<PathBuf>,
}

#[derive(Debug, PartialEq)]
pub enum PairError {
    NoCode,
    Expired,
    Wrong,
    TooManyAttempts,
}

fn random_token() -> String {
    let bytes: [u8; 32] = rand::rng().random();
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

impl DeviceStore {
    pub fn default_path() -> PathBuf {
        crate::lan_config::data_dir()
            .join("remote")
            .join("devices.json")
    }

    pub fn load(path: PathBuf) -> Self {
        let stored: Stored = std::fs::read(&path)
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default();
        let store = Self {
            devices: stored.devices,
            leaving: stored.leaving,
            codes: PairCodes::default(),
            path: Some(path),
        };
        kynthos_apollo::perms::set_known_clients(store.known_clients());
        store
    }

    /// Who may do what on the streaming host. A name both a limited and a full device use counts as
    /// limited.
    fn known_clients(&self) -> kynthos_apollo::perms::KnownClients {
        let mut known = kynthos_apollo::perms::KnownClients::default();
        known
            .play_only
            .extend(self.leaving.iter().map(|l| l.name.clone()));
        for d in &self.devices {
            let Some(name) = d.host_client_name.clone() else {
                continue;
            };
            if d.is_guest() || (d.role == DeviceRole::Phone && d.access == DeviceAccess::Player) {
                known.play_only.insert(name);
            } else {
                known.full.insert(name);
            }
        }
        known
    }

    fn leave_host(&mut self, name: Option<String>, guest: bool, now: DateTime<Utc>) {
        if let Some(name) = name
            && !self.host_name_in_use(&name, "")
        {
            self.leaving.retain(|l| l.name != name);
            self.leaving.push(LeavingClient {
                name,
                until: now + Duration::seconds(LEAVING_SECONDS),
                guest,
            });
        }
    }

    /// Takes every guest whose pass is over off the list and returns them. From here on the token
    /// belongs to nobody, whatever the clock does later.
    pub fn end_guests(&mut self, now: DateTime<Utc>) -> Vec<PairedDevice> {
        let over = |d: &mut PairedDevice| d.is_guest() && d.is_expired(now);
        let mut gone: Vec<PairedDevice> = self.devices.extract_if(.., over).collect();
        for d in &mut gone {
            d.token_hash.clear();
            self.leave_host(d.host_client_name.clone(), true, now);
        }
        if !gone.is_empty() {
            let _ = self.save();
        }
        gone
    }

    #[cfg(test)]
    pub fn set_end_for_test(&mut self, device_id: &str, end: DateTime<Utc>) {
        let device = self.devices.iter_mut().find(|d| d.id == device_id);
        device.unwrap().expires_at = Some(end);
    }

    /// Whether this leaving host client was a guest's.
    pub fn is_leaving_guest(&self, name: &str) -> bool {
        self.leaving.iter().any(|l| l.name == name && l.guest)
    }

    /// Host clients to remove (again) now. Devices that ran out are put on the list first.
    pub fn due_to_leave(&mut self, now: DateTime<Utc>) -> Vec<String> {
        let mut gone = Vec::new();
        for d in &mut self.devices {
            if d.is_expired(now) {
                let guest = d.is_guest();
                gone.extend(d.host_client_name.take().map(|name| (name, guest)));
            }
        }
        let give_up = now - Duration::days(LEAVING_GIVE_UP_DAYS);
        let before = self.leaving.len();
        self.leaving.retain(|l| l.until > give_up);
        let changed = !gone.is_empty() || before != self.leaving.len();
        for (name, guest) in gone {
            self.leave_host(Some(name), guest, now);
        }
        if changed {
            let _ = self.save();
        }
        let due = self.leaving.iter().filter(|l| l.guest || l.until <= now);
        due.map(|l| l.name.clone()).collect()
    }

    /// The host has no client of this name any more. A guest stays on the list until no one-time
    /// code can be used any more.
    pub fn has_left(&mut self, name: &str, now: DateTime<Utc>) {
        let before = self.leaving.len();
        self.leaving
            .retain(|l| l.name != name || (l.guest && l.until > now));
        if before != self.leaving.len() {
            let _ = self.save();
        }
    }

    fn save(&self) -> std::io::Result<()> {
        let Some(path) = &self.path else {
            return Ok(());
        };
        // The host must not keep giving more than the list allows, even when the file cannot be
        // written.
        kynthos_apollo::perms::set_known_clients(self.known_clients());
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let tmp = path.with_extension("json.new");
        let data = serde_json::to_vec_pretty(&Stored {
            devices: self.devices.clone(),
            leaving: self.leaving.clone(),
        })?;
        std::fs::write(&tmp, data)?;
        std::fs::rename(tmp, path)
    }

    pub fn devices(&self) -> Vec<PairedDevice> {
        self.devices
            .iter()
            .map(|d| PairedDevice {
                token_hash: String::new(),
                ..d.clone()
            })
            .collect()
    }

    /// Starts a pairing window for a device of `role` (Tailscale lifetime) and returns the code to show.
    pub fn new_code(&mut self, now: DateTime<Utc>, role: DeviceRole) -> (String, DateTime<Utc>) {
        self.new_code_via(now, role, Via::Tailscale)
    }

    /// Like `new_code`, with the lifetime that fits how the code is offered.
    pub fn new_code_via(
        &mut self,
        now: DateTime<Utc>,
        role: DeviceRole,
        via: Via,
    ) -> (String, DateTime<Utc>) {
        self.codes.issue(now, role, via)
    }

    /// The end of the guest pass being given out right now, if that is what is open.
    pub fn guest_session(&self, now: DateTime<Utc>) -> Option<DateTime<Utc>> {
        self.codes.guest_session(now)
    }

    /// Throws every pending code away.
    pub fn cancel_codes(&mut self) {
        self.codes.cancel();
    }

    /// Whether `code` is a live pairing code (read only; counts no failure).
    pub fn code_is_live(&self, code: &str, now: DateTime<Utc>) -> bool {
        self.codes.is_live(code, now)
    }

    /// A wrong guess an endpoint lock turned away: it counts against the live codes like any
    /// other wrong try (see `PairCodes::count_blocked_guess`).
    pub fn count_blocked_guess(&mut self, now: DateTime<Utc>, ip: Option<IpAddr>) {
        self.codes.count_blocked_guess(now, ip);
    }

    /// When the last open code expires, `None` when no code is open.
    pub fn pairing_open_until(&mut self, now: DateTime<Utc>) -> Option<DateTime<Utc>> {
        self.codes.open_until(now)
    }

    /// Exchanges a valid code for a new token. The code works once.
    pub fn pair(
        &mut self,
        code: &str,
        device_name: &str,
        now: DateTime<Utc>,
    ) -> Result<String, PairError> {
        self.pair_from(code, device_name, now, None)
            .map(|(_, token)| token)
    }

    /// `pair`, also returning the new device and remembering the caller's address.
    pub fn pair_from(
        &mut self,
        code: &str,
        device_name: &str,
        now: DateTime<Utc>,
        ip: Option<IpAddr>,
    ) -> Result<(PairedDevice, String), PairError> {
        let (role, via) = self.codes.redeem(code, now, ip)?;
        Ok(match via.guest_until() {
            Some(until) => self.add_guest(device_name, until, ip, now),
            None => self.add_device(device_name, role, via.label(), ip, now),
        })
    }

    /// Checks a code without using it up (the person still has to allow the device). Wrong tries
    /// count like in `pair_from`.
    pub fn check_code(
        &mut self,
        code: &str,
        now: DateTime<Utc>,
        ip: Option<IpAddr>,
    ) -> Result<(DeviceRole, Via), PairError> {
        self.codes.check(code, now, ip)
    }

    /// Uses a code up and returns what it was for.
    pub fn redeem_code(
        &mut self,
        code: &str,
        now: DateTime<Utc>,
        ip: Option<IpAddr>,
    ) -> Result<(DeviceRole, Via), PairError> {
        self.codes.redeem(code, now, ip)
    }

    /// The role of the pairing session the person opened last (still alive), if any.
    pub fn session_role(&mut self, now: DateTime<Utc>) -> Option<DeviceRole> {
        self.codes.latest_role(now)
    }

    /// Adds a device and returns it (without its hash) with its new token.
    pub fn add_device(
        &mut self,
        device_name: &str,
        role: DeviceRole,
        via: &str,
        ip: Option<IpAddr>,
        now: DateTime<Utc>,
    ) -> (PairedDevice, String) {
        self.insert(device_name, role, via, ip, now, None)
    }

    /// Adds a friend's phone that may only play, until `until`.
    pub fn add_guest(
        &mut self,
        device_name: &str,
        until: DateTime<Utc>,
        ip: Option<IpAddr>,
        now: DateTime<Utc>,
    ) -> (PairedDevice, String) {
        let via = kynthos_hub_core::guest::GUEST_VIA;
        self.insert(device_name, DeviceRole::Phone, via, ip, now, Some(until))
    }

    fn insert(
        &mut self,
        device_name: &str,
        role: DeviceRole,
        via: &str,
        ip: Option<IpAddr>,
        now: DateTime<Utc>,
        guest_until: Option<DateTime<Utc>>,
    ) -> (PairedDevice, String) {
        let token = random_token();
        // Control and direction-override characters never reach the stored name (pairing v2.1).
        let name = crate::pair_abuse::clean_display_name(device_name);
        let name = if name.is_empty() {
            match role {
                DeviceRole::Phone => "Phone".to_string(),
                DeviceRole::Tv => "TV".to_string(),
            }
        } else {
            name
        };
        let device = PairedDevice {
            id: random_token()[..12].to_string(),
            name,
            role,
            access: if guest_until.is_some() {
                DeviceAccess::Player
            } else {
                DeviceAccess::Full
            },
            paired_at: now,
            last_seen: None,
            app_version: None,
            created_via: Some(via.to_string()),
            last_ip: ip.map(|i| i.to_string()),
            token_hash: hash_token(&token),
            host_client_name: None,
            host_pair_tries: 0,
            guest: guest_until.is_some(),
            expires_at: guest_until,
            relay: RelayLink::default(),
        };
        self.devices.push(device.clone());
        let _ = self.save();
        (
            PairedDevice {
                token_hash: String::new(),
                ..device
            },
            token,
        )
    }

    /// The device a bearer token belongs to, recording when it was last seen.
    pub fn authenticate(&mut self, token: &str, now: DateTime<Utc>) -> Option<PairedDevice> {
        self.authenticate_from(token, now, None)
    }

    /// `authenticate`, also remembering the address the call came from. A guest is refused here,
    /// because nothing says the call came in on the home network (see `authenticate_on`).
    pub fn authenticate_from(
        &mut self,
        token: &str,
        now: DateTime<Utc>,
        ip: Option<IpAddr>,
    ) -> Option<PairedDevice> {
        self.authenticate_on(token, now, ip, false).ok()
    }

    /// `authenticate_from` for a call that came in on the home network when `at_home` says so.
    pub fn authenticate_on(
        &mut self,
        token: &str,
        now: DateTime<Utc>,
        ip: Option<IpAddr>,
        at_home: bool,
    ) -> Result<PairedDevice, NoEntry> {
        let hash = hash_token(token);
        let device = self
            .devices
            .iter_mut()
            .find(|d| constant_time_eq(&d.token_hash, &hash))
            .ok_or(NoEntry::Unknown)?;
        if device.is_expired(now) {
            return Err(NoEntry::Unknown);
        }
        if device.is_guest() && !at_home {
            return Err(NoEntry::HomeOnly);
        }
        let mut refresh = device
            .last_seen
            .is_none_or(|t| now - t > Duration::minutes(5));
        if let Some(ip) = ip.map(|i| i.to_string())
            && device.last_ip.as_deref() != Some(ip.as_str())
        {
            device.last_ip = Some(ip);
            refresh = true;
        }
        device.last_seen = Some(now);
        let found = device.clone();
        if refresh {
            let _ = self.save();
        }
        Ok(found)
    }

    /// Whether the device is still paired and its time is not over.
    pub fn still_in(&self, device_id: &str, now: DateTime<Utc>) -> bool {
        self.devices
            .iter()
            .any(|d| d.id == device_id && !d.is_expired(now))
    }

    /// Gives a guest one more hour and returns the new end. A pass that is over stays over.
    pub fn extend_guest(
        &mut self,
        device_id: &str,
        now: DateTime<Utc>,
    ) -> Result<DateTime<Utc>, ExtendError> {
        let at = self
            .devices
            .iter()
            .position(|d| d.id == device_id && d.is_guest() && !d.is_expired(now))
            .ok_or(ExtendError::Over)?;
        let before = self.devices[at].expires_at.ok_or(ExtendError::Over)?;
        let until = before + kynthos_hub_core::guest::one_more();
        if until - now > kynthos_hub_core::guest::longest_ahead() {
            return Err(ExtendError::TooLong);
        }
        self.devices[at].expires_at = Some(until);
        if self.save().is_err() {
            self.devices[at].expires_at = Some(before);
            return Err(ExtendError::Save);
        }
        Ok(until)
    }

    /// Remembers the app version a device reported; saved only when it changed.
    pub fn set_app_version(&mut self, device_id: &str, version: &str) {
        let Some(device) = self.devices.iter_mut().find(|d| d.id == device_id) else {
            return;
        };
        if device.app_version.as_deref() != Some(version) {
            device.app_version = Some(version.to_string());
            let _ = self.save();
        }
    }

    /// False for a guest, which stays a phone that may only play.
    pub fn set_role(&mut self, device_id: &str, role: DeviceRole) -> bool {
        let Some(device) = self
            .devices
            .iter_mut()
            .find(|d| d.id == device_id && !d.is_guest())
        else {
            return false;
        };
        device.role = role;
        let _ = self.save();
        true
    }

    /// What a phone may do on this PC (see `DeviceAccess`). False when the device is gone, is a guest
    /// (always play only), or the list could not be written.
    pub fn set_access(&mut self, device_id: &str, access: DeviceAccess) -> bool {
        let Some(at) = self
            .devices
            .iter()
            .position(|d| d.id == device_id && !d.is_guest())
        else {
            return false;
        };
        let before = std::mem::replace(&mut self.devices[at].access, access);
        if self.save().is_err() {
            self.devices[at].access = before;
            return false;
        }
        true
    }

    /// Gives a paired device a new name. Roles, the token and the streaming host client name
    /// (`host_client_name`, which revoking uses) stay as they are.
    pub fn set_name(&mut self, device_id: &str, name: &str) -> Result<(), RenameError> {
        let clean = clean_device_name(name).ok_or(RenameError::Invalid)?;
        let device = self
            .devices
            .iter_mut()
            .find(|d| d.id == device_id)
            .ok_or(RenameError::NotFound)?;
        let before = std::mem::replace(&mut device.name, clean);
        if self.save().is_err() {
            if let Some(d) = self.devices.iter_mut().find(|d| d.id == device_id) {
                d.name = before;
            }
            return Err(RenameError::Save);
        }
        Ok(())
    }

    /// Records the name the streaming host knows the device by after the host renamed it, so
    /// revoking still finds the host client. False when the device is gone.
    pub fn set_host_client_name(&mut self, device_id: &str, host_name: &str) -> bool {
        let Some(device) = self.devices.iter_mut().find(|d| d.id == device_id) else {
            return false;
        };
        device.host_client_name = Some(host_name.to_string());
        let _ = self.save();
        true
    }

    pub fn revoke(&mut self, device_id: &str) -> bool {
        self.revoke_device(device_id).is_some()
    }

    /// Removes a device and returns it, so the caller can also remove its streaming host client.
    pub fn revoke_device(&mut self, device_id: &str) -> Option<PairedDevice> {
        let at = self.devices.iter().position(|d| d.id == device_id)?;
        let gone = self.devices.remove(at);
        self.leave_host(gone.host_client_name.clone(), gone.is_guest(), Utc::now());
        let _ = self.save();
        Some(PairedDevice {
            token_hash: String::new(),
            ..gone
        })
    }

    /// Only for the power-on list, which knows a phone by the same hash.
    pub(crate) fn token_hashes(&self) -> std::collections::HashMap<String, String> {
        let pair = |d: &PairedDevice| (d.id.clone(), d.token_hash.clone());
        self.devices.iter().map(pair).collect()
    }

    /// A device by id (without its token hash).
    pub fn device(&self, device_id: &str) -> Option<PairedDevice> {
        self.devices
            .iter()
            .find(|d| d.id == device_id)
            .map(|d| PairedDevice {
                token_hash: String::new(),
                ..d.clone()
            })
    }

    /// Counts one more host pairing code for a device and returns the host name it is known by.
    /// A name stored by an earlier try is kept (the device may have been renamed since, and a second
    /// host client under the new name would orphan the first); `host_name` is stored only the first
    /// time. A guest's name always carries its id, so it can never be mistaken for a client somebody
    /// else paired with the host. `Err` when the device has used up its tries or is gone.
    pub fn begin_host_pair(
        &mut self,
        device_id: &str,
        host_name: &str,
    ) -> Result<String, HostPairLimit> {
        let guest = self.device(device_id).is_some_and(|d| d.is_guest());
        let wanted = if guest {
            let tag: String = device_id.chars().take(6).collect();
            format!("{host_name} (guest {tag})")
        } else {
            host_name.to_string()
        };
        let free = self.free_host_name(device_id, &wanted);
        let device = self
            .devices
            .iter_mut()
            .find(|d| d.id == device_id)
            .ok_or(HostPairLimit)?;
        if device.host_pair_tries >= MAX_HOST_PAIR_TRIES {
            return Err(HostPairLimit);
        }
        device.host_pair_tries += 1;
        let name = device.host_client_name.get_or_insert(free).clone();
        let _ = self.save();
        Ok(name)
    }

    /// `wanted`, or `wanted 2` and so on: a device picks its own name, and two host clients with one
    /// name could not be told apart when one of them is limited or removed.
    fn free_host_name(&self, device_id: &str, wanted: &str) -> String {
        let taken = |n: &str| {
            self.host_name_in_use(n, device_id) || self.leaving.iter().any(|l| l.name == n)
        };
        let mut name = wanted.to_string();
        let mut n = 2;
        while taken(&name) {
            name = format!("{wanted} {n}");
            n += 1;
        }
        name
    }

    /// Gives a try back (the host did not use the code).
    pub fn refund_host_pair(&mut self, device_id: &str) {
        if let Some(d) = self.devices.iter_mut().find(|d| d.id == device_id) {
            d.host_pair_tries = d.host_pair_tries.saturating_sub(1);
            let _ = self.save();
        }
    }

    /// True when another paired device is known to the host under the same name (then the host
    /// client must stay when one of them is revoked).
    pub fn host_name_in_use(&self, host_name: &str, except_device: &str) -> bool {
        self.devices
            .iter()
            .any(|d| d.id != except_device && d.host_client_name.as_deref() == Some(host_name))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_removed_or_expired_device_leaves_the_host_once_its_code_has_run_out() {
        let mut s = DeviceStore::default();
        let at = Utc::now();
        let (a, _) = s.add_device("Phone", DeviceRole::Phone, "test", None, at);
        let (b, _) = s.add_device("Phone", DeviceRole::Phone, "test", None, at);
        assert_eq!(s.begin_host_pair(&a.id, "Phone").unwrap(), "Phone");
        assert_eq!(s.begin_host_pair(&b.id, "Phone").unwrap(), "Phone 2");
        assert!(s.set_access(&b.id, DeviceAccess::Player));
        let known = s.known_clients();
        assert!(known.full.contains("Phone") && known.play_only.contains("Phone 2"));
        s.revoke(&a.id);
        assert!(
            s.known_clients().play_only.contains("Phone"),
            "limited until it is gone"
        );
        assert!(s.due_to_leave(at + Duration::seconds(100)).is_empty());
        let later = at + Duration::seconds(LEAVING_SECONDS + 5);
        assert_eq!(s.due_to_leave(later), ["Phone"]);
        s.has_left("Phone", later);
        assert!(s.due_to_leave(later).is_empty());
        // The other one is never used again.
        let old = at + Duration::days(91);
        assert!(s.due_to_leave(old).is_empty());
        assert_eq!(
            s.due_to_leave(old + Duration::seconds(LEAVING_SECONDS)),
            ["Phone 2"]
        );
    }

    #[test]
    fn a_token_stops_working_after_ninety_days_without_a_call() {
        let mut s = DeviceStore::default();
        let (_, token) = s.add_device("Phone", DeviceRole::Phone, "test", None, now());
        let day = |n| now() + Duration::days(n);
        assert!(s.authenticate(&token, day(60)).is_some());
        assert!(s.authenticate(&token, day(140)).is_some());
        assert!(s.authenticate(&token, day(231)).is_none());
    }

    #[test]
    fn access_is_changed_for_one_device_only() {
        let mut s = DeviceStore::default();
        let (a, _) = s.add_device("A", DeviceRole::Phone, "test", None, now());
        s.add_device("B", DeviceRole::Phone, "test", None, now());
        assert!(s.set_access(&a.id, DeviceAccess::Player));
        assert!(!s.set_access("missing", DeviceAccess::Player));
        assert_eq!(s.devices()[0].access, DeviceAccess::Player);
        assert_eq!(s.devices()[1].access, DeviceAccess::Full);
    }

    fn now() -> DateTime<Utc> {
        DateTime::parse_from_rfc3339("2026-09-30T10:00:00Z")
            .unwrap()
            .with_timezone(&Utc)
    }

    #[test]
    fn a_code_pairs_once_and_the_token_authenticates() {
        let mut s = DeviceStore::default();
        let (code, _) = s.new_code(now(), DeviceRole::Phone);
        let token = s.pair(&code, "S24", now()).unwrap();
        assert_eq!(token.len(), 64);
        assert_eq!(s.authenticate(&token, now()).unwrap().name, "S24");
        assert_eq!(s.pair(&code, "again", now()), Err(PairError::NoCode));
    }

    #[test]
    fn expired_code_is_rejected() {
        let mut s = DeviceStore::default();
        let (code, _) = s.new_code(now(), DeviceRole::Phone);
        let later = now() + Duration::minutes(PAIRING_CODE_MINUTES + 1);
        assert_eq!(s.pair(&code, "S24", later), Err(PairError::Expired));
    }

    #[test]
    fn repeated_wrong_codes_use_up_the_address_not_the_code() {
        let mut s = DeviceStore::default();
        let (code, _) = s.new_code(now(), DeviceRole::Phone);
        let wrong = if code == "000000" { "111111" } else { "000000" };
        for _ in 0..MAX_PAIRING_FAILURES - 1 {
            assert_eq!(s.pair(wrong, "x", now()), Err(PairError::Wrong));
        }
        assert_eq!(s.pair(wrong, "x", now()), Err(PairError::TooManyAttempts));
        // The same address is out of tries, even with the right code.
        assert_eq!(s.pair(&code, "x", now()), Err(PairError::TooManyAttempts));
        assert!(
            s.pair_from(&code, "x", now(), Some([10, 0, 0, 5].into()))
                .is_ok()
        );
    }

    #[test]
    fn unknown_or_revoked_tokens_fail() {
        let mut s = DeviceStore::default();
        assert!(s.authenticate("nope", now()).is_none());
        let (code, _) = s.new_code(now(), DeviceRole::Phone);
        let token = s.pair(&code, "S24", now()).unwrap();
        let id = s.devices()[0].id.clone();
        assert!(s.revoke(&id));
        assert!(s.authenticate(&token, now()).is_none());
    }

    #[test]
    fn tv_pairing_gives_a_tv_role_that_can_read_and_play_only() {
        let mut s = DeviceStore::default();
        let (code, _) = s.new_code(now(), DeviceRole::Tv);
        let token = s.pair(&code, "Living room TV", now()).unwrap();
        let tv = s.authenticate(&token, now()).unwrap();
        assert_eq!(tv.role, DeviceRole::Tv);
        assert!(tv.role.allows("GET", "/library"));
        assert!(tv.role.allows("GET", "/library/collections"));
        assert!(!tv.role.allows("POST", "/library/collections"));
        assert!(tv.role.allows("POST", "/launch-orientation"));
        assert!(tv.role.allows("POST", "/session/end"));
        assert!(tv.role.allows("POST", "/inbox"));
        assert!(!tv.role.allows("POST", "/downloads"));
        // The TV reads the phone event channel but never writes to it.
        assert!(tv.role.allows("GET", "/tv/events"));
        assert!(tv.role.allows("PUT", "/tv/wall"));
        assert!(tv.role.allows("PUT", "/tv/state"));
        assert!(tv.role.allows("POST", "/tv/edge"));
        assert!(!tv.role.allows("POST", "/tv/event"));
        assert!(!tv.role.allows("POST", "/tv/photo"));
        assert!(tv.role.allows("POST", "/tonight"));
        assert!(!tv.role.allows("POST", "/ask"));
        assert!(tv.role.allows("GET", "/tv/event/photo/7"));
        assert!(!tv.role.allows("POST", "/downloads/abc/cancel"));
        assert!(tv.role.allows("POST", "/downloads/abc/pause"));
        assert!(tv.role.allows("POST", "/downloads/abc/resume"));
        assert!(tv.role.allows("POST", "/downloads/abc/remove"));
        assert!(tv.role.allows("POST", "/downloads/pause-all"));
        assert!(!tv.role.allows("POST", "/downloads/abc/x/pause"));
        assert!(!tv.role.allows("POST", "/downloads//pause"));
        assert!(!tv.role.allows("POST", "/downloads/reorder"));
        assert!(!tv.role.allows("POST", "/library/orientation"));
        assert!(tv.role.allows("GET", "/library/hidden"));
        assert!(tv.role.allows("POST", "/library/unhide"));
        assert!(!tv.role.allows("POST", "/library/hide"));
        assert!(DeviceRole::Phone.allows("POST", "/library/unhide"));
        assert!(tv.role.allows("POST", "/pc/power"));
        assert!(!tv.role.allows("GET", "/pc/screen"));
        assert!(tv.role.allows("POST", "/launcher/layout"));
        assert!(tv.role.allows("GET", "/pc/sensors"));
        assert!(DeviceRole::Phone.allows("POST", "/pc/power"));
    }

    #[test]
    fn devices_paired_before_roles_are_phones_and_roles_can_change() {
        let old: PairedDevice = serde_json::from_str(
            r#"{"id":"a","name":"S24","paired_at":"2026-09-30T10:00:00Z","token_hash":"x"}"#,
        )
        .unwrap();
        assert_eq!(old.role, DeviceRole::Phone);
        let mut s = DeviceStore::default();
        let (code, _) = s.new_code(now(), DeviceRole::Phone);
        s.pair(&code, "S24", now()).unwrap();
        let id = s.devices()[0].id.clone();
        assert!(s.set_role(&id, DeviceRole::Tv));
        assert_eq!(s.devices()[0].role, DeviceRole::Tv);
        assert!(!s.set_role("missing", DeviceRole::Tv));
    }

    fn paired(name: &str, role: DeviceRole) -> (DeviceStore, String, String) {
        let mut s = DeviceStore::default();
        let (code, _) = s.new_code(now(), role);
        let token = s.pair(&code, name, now()).unwrap();
        let id = s.devices()[0].id.clone();
        (s, id, token)
    }

    #[test]
    fn a_name_is_trimmed_and_limited_to_40_characters_without_control_characters() {
        assert_eq!(
            clean_device_name("  Galaxy S24 ").as_deref(),
            Some("Galaxy S24")
        );
        assert_eq!(
            clean_device_name(&"a".repeat(40)).map(|n| n.len()),
            Some(40)
        );
        assert_eq!(clean_device_name(&"a".repeat(41)), None);
        assert_eq!(clean_device_name("   "), None);
        assert_eq!(clean_device_name(""), None);
        assert_eq!(clean_device_name("Pho\nne"), None);
        assert_eq!(clean_device_name("Pho\u{7}ne"), None);
        for hidden in [
            '\u{200B}', '\u{200C}', '\u{200D}', '\u{200E}', '\u{200F}', '\u{202A}', '\u{202E}',
            '\u{2060}', '\u{2066}', '\u{2069}', '\u{FEFF}', '\u{061C}', '\u{00AD}',
        ] {
            assert_eq!(
                clean_device_name(&format!("Pho{hidden}ne")),
                None,
                "{hidden:?}"
            );
        }
        // Characters, not bytes: 40 accented letters fit.
        assert!(clean_device_name(&"é".repeat(40)).is_some());
    }

    #[test]
    fn renaming_changes_only_the_name() {
        let (mut s, id, token) = paired("SCG06", DeviceRole::Tv);
        s.begin_host_pair(&id, "SCG06").unwrap();
        assert_eq!(s.set_name(&id, "  Living room TV "), Ok(()));
        let d = s.device(&id).unwrap();
        assert_eq!(d.name, "Living room TV");
        assert_eq!(d.role, DeviceRole::Tv);
        assert_eq!(d.host_client_name.as_deref(), Some("SCG06"));
        assert_eq!(d.host_pair_tries, 1);
        assert_eq!(
            s.authenticate(&token, now()).unwrap().name,
            "Living room TV"
        );
    }

    #[test]
    fn a_rename_between_two_host_pair_tries_keeps_the_first_host_name() {
        let (mut s, id, _) = paired("SCG06", DeviceRole::Tv);
        assert_eq!(s.begin_host_pair(&id, "SCG06").as_deref(), Ok("SCG06"));
        assert_eq!(s.set_name(&id, "Living room TV"), Ok(()));
        // The second try offers the new name; the stored one wins.
        assert_eq!(
            s.begin_host_pair(&id, "Living room TV").as_deref(),
            Ok("SCG06")
        );
        let d = s.device(&id).unwrap();
        assert_eq!(d.host_client_name.as_deref(), Some("SCG06"));
        assert_eq!(d.host_pair_tries, 2);
    }

    #[test]
    fn renaming_an_unknown_device_is_not_found_and_a_bad_name_changes_nothing() {
        let (mut s, id, _) = paired("S24", DeviceRole::Phone);
        assert_eq!(s.set_name("missing", "Phone"), Err(RenameError::NotFound));
        assert_eq!(s.set_name(&id, ""), Err(RenameError::Invalid));
        assert_eq!(s.set_name(&id, &"x".repeat(41)), Err(RenameError::Invalid));
        assert_eq!(s.device(&id).unwrap().name, "S24");
    }

    #[test]
    fn a_new_name_is_written_to_the_device_file() {
        let dir = std::env::temp_dir().join(format!(
            "kynthos-rename-test-{}-{}",
            std::process::id(),
            Utc::now().timestamp_nanos_opt().unwrap_or_default()
        ));
        let path = dir.join("devices.json");
        let mut s = DeviceStore::load(path.clone());
        let (code, _) = s.new_code(now(), DeviceRole::Phone);
        s.pair(&code, "SCG06", now()).unwrap();
        let id = s.devices()[0].id.clone();
        s.set_name(&id, "Galaxy S24").unwrap();
        let again = DeviceStore::load(path.clone());
        assert_eq!(again.devices()[0].name, "Galaxy S24");
        assert!(!path.with_extension("json.new").exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn listed_devices_never_carry_the_token_hash() {
        let mut s = DeviceStore::default();
        let (code, _) = s.new_code(now(), DeviceRole::Phone);
        s.pair(&code, "S24", now()).unwrap();
        assert!(s.devices()[0].token_hash.is_empty());
    }

    #[test]
    fn constant_time_eq_matches_plain_eq() {
        assert!(constant_time_eq("abc", "abc"));
        assert!(!constant_time_eq("abc", "abd"));
        assert!(!constant_time_eq("abc", "ab"));
    }
}

#[cfg(test)]
mod version_tests {
    use super::*;
    use axum::http::{HeaderMap, HeaderValue};

    fn headers(pairs: &[(&'static str, &str)]) -> HeaderMap {
        let mut h = HeaderMap::new();
        for (k, v) in pairs {
            h.insert(*k, HeaderValue::from_str(v).unwrap());
        }
        h
    }

    #[test]
    fn the_version_header_wins_over_the_user_agent() {
        let h = headers(&[
            ("x-kynthos-version", "20.2.6-kynthos.261009.0025"),
            ("user-agent", "Kynthos/1.0 okhttp"),
        ]);
        assert_eq!(
            reported_app_version(&h).as_deref(),
            Some("20.2.6-kynthos.261009.0025")
        );
    }

    #[test]
    fn a_kynthos_user_agent_gives_the_version() {
        let h = headers(&[("user-agent", "Kynthos/20.2.6 (Android 15)")]);
        assert_eq!(reported_app_version(&h).as_deref(), Some("20.2.6"));
    }

    #[test]
    fn other_agents_and_odd_values_are_ignored() {
        assert_eq!(
            reported_app_version(&headers(&[("user-agent", "okhttp/4.12")])),
            None
        );
        assert_eq!(
            reported_app_version(&headers(&[("x-kynthos-version", "<script>")])),
            None
        );
        assert_eq!(reported_app_version(&HeaderMap::new()), None);
    }

    #[test]
    fn a_reported_version_is_kept_on_the_device() {
        let mut s = DeviceStore::default();
        let now = Utc::now();
        let (code, _) = s.new_code(now, DeviceRole::Phone);
        s.pair(&code, "S24", now).unwrap();
        let id = s.devices()[0].id.clone();
        assert_eq!(s.devices()[0].app_version, None);
        s.set_app_version(&id, "20.2.6");
        assert_eq!(s.devices()[0].app_version.as_deref(), Some("20.2.6"));
    }
}
