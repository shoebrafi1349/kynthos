//! The hub's list of paired devices. The PC hands it over (`POST /hub/devices`); phones and the TV
//! then use the tokens they already have. Only token hashes are kept.

use crate::files::write_atomic;
use chrono::{DateTime, Utc};
use kynthos_hub_core::devices::{PairedDevice, constant_time_eq, hash_token};
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::path::PathBuf;

/// Most devices a hand-over may carry (the house has a handful).
pub const MAX_DEVICES: usize = 64;
const MAX_NAME_CHARS: usize = 80;
const MAX_ID_CHARS: usize = 64;

#[derive(Debug, PartialEq, Eq)]
pub enum HandOverError {
    TooMany,
    BadDevice(&'static str),
    Save(String),
}

#[derive(Serialize, Deserialize, Default)]
struct Stored {
    devices: Vec<PairedDevice>,
}

#[derive(Default)]
pub struct HubDevices {
    devices: Vec<PairedDevice>,
    path: Option<PathBuf>,
}

fn is_sha256_hex(text: &str) -> bool {
    text.len() == 64 && text.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
}

fn check(devices: &[PairedDevice]) -> Result<(), HandOverError> {
    if devices.len() > MAX_DEVICES {
        return Err(HandOverError::TooMany);
    }
    let mut ids = HashSet::new();
    let mut hashes = HashSet::new();
    for d in devices {
        if d.id.is_empty()
            || d.id.chars().count() > MAX_ID_CHARS
            || d.id.chars().any(char::is_control)
        {
            return Err(HandOverError::BadDevice("A device id is not usable"));
        }
        if d.name.chars().count() > MAX_NAME_CHARS || d.name.chars().any(char::is_control) {
            return Err(HandOverError::BadDevice("A device name is not usable"));
        }
        if !is_sha256_hex(&d.token_hash) {
            return Err(HandOverError::BadDevice("A device has no token hash"));
        }
        if !ids.insert(d.id.as_str()) || !hashes.insert(d.token_hash.as_str()) {
            return Err(HandOverError::BadDevice("A device is listed twice"));
        }
    }
    Ok(())
}

impl HubDevices {
    /// Loads the saved list; a missing or unreadable file means no devices yet.
    pub fn load(path: PathBuf) -> Self {
        let stored: Stored = std::fs::read(&path)
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default();
        let devices = if check(&stored.devices).is_ok() {
            stored.devices
        } else {
            tracing::warn!("ignoring unusable {}", path.display());
            Vec::new()
        };
        Self {
            devices,
            path: Some(path),
        }
    }

    /// The ids of the devices in the list.
    #[cfg(test)]
    pub fn ids(&self) -> Vec<String> {
        self.devices.iter().map(|d| d.id.clone()).collect()
    }

    pub fn len(&self) -> usize {
        self.devices.len()
    }

    #[cfg(test)]
    pub fn is_empty(&self) -> bool {
        self.devices.is_empty()
    }

    /// Replaces the whole list. Saved first (`.new`, then rename); the live list changes only when
    /// the save worked, so a failed write leaves the old list in charge.
    /// Guests are left out: a guest pass is for the home network, and the hub also answers from away.
    pub fn replace(&mut self, mut devices: Vec<PairedDevice>) -> Result<usize, HandOverError> {
        devices.retain(|d| !d.is_guest());
        check(&devices)?;
        if let Some(path) = &self.path {
            let bytes = serde_json::to_vec_pretty(&Stored {
                devices: devices.clone(),
            })
            .map_err(|e| HandOverError::Save(e.to_string()))?;
            write_atomic(path, &bytes).map_err(|e| HandOverError::Save(e.to_string()))?;
        }
        let count = devices.len();
        self.devices = devices;
        Ok(count)
    }

    /// Adds one device (a phone that claimed an away invite). Saved first; the live list changes only
    /// when the save worked.
    pub fn add(&mut self, device: PairedDevice) -> Result<(), HandOverError> {
        let mut next = self.devices.clone();
        next.push(device);
        self.replace(next).map(|_| ())
    }

    /// Removes the device with this id; false when there is none. Saved like `add`.
    pub fn remove(&mut self, id: &str) -> Result<bool, HandOverError> {
        if !self.devices.iter().any(|d| d.id == id) {
            return Ok(false);
        }
        let next: Vec<PairedDevice> = self
            .devices
            .iter()
            .filter(|d| d.id != id)
            .cloned()
            .collect();
        self.replace(next).map(|_| true)
    }

    /// The device a bearer token belongs to (without its hash), noting when it was last seen.
    /// Every device is compared, so the time does not show which one matched.
    pub fn authenticate(&mut self, token: &str, now: DateTime<Utc>) -> Option<PairedDevice> {
        let hash = hash_token(token);
        let mut found = None;
        for (i, d) in self.devices.iter().enumerate() {
            if constant_time_eq(&d.token_hash, &hash) {
                found = Some(i);
            }
        }
        let device = &mut self.devices[found?];
        if device.is_guest() || device.is_expired(now) {
            return None;
        }
        device.last_seen = Some(now);
        Some(PairedDevice {
            token_hash: String::new(),
            ..device.clone()
        })
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use crate::files::tests::temp_dir;
    use kynthos_hub_core::devices::{DeviceRole, RelayLink};

    pub fn device(id: &str, token: &str, role: DeviceRole) -> PairedDevice {
        PairedDevice {
            id: id.to_string(),
            name: format!("Device {id}"),
            role,
            paired_at: Utc::now(),
            last_seen: None,
            app_version: None,
            created_via: None,
            last_ip: None,
            token_hash: hash_token(token),
            host_client_name: None,
            host_pair_tries: 0,
            guest: false,
            expires_at: None,
            access: Default::default(),
            relay: RelayLink::default(),
        }
    }

    #[test]
    fn a_handed_over_token_authenticates_and_an_unknown_one_does_not() {
        let mut s = HubDevices::default();
        s.replace(vec![device("a", "tok-a", DeviceRole::Phone)])
            .unwrap();
        let got = s.authenticate("tok-a", Utc::now()).unwrap();
        assert_eq!(got.id, "a");
        assert!(got.token_hash.is_empty());
        assert!(s.authenticate("tok-b", Utc::now()).is_none());
        assert!(s.authenticate("", Utc::now()).is_none());
    }

    #[test]
    fn a_guest_never_gets_in_through_the_hub() {
        let mut guest = device("g", "tok-g", DeviceRole::Phone);
        guest.guest = true;
        guest.expires_at = Some(Utc::now() + chrono::Duration::hours(2));
        let mut s = HubDevices::default();
        let count = s.replace(vec![device("a", "tok-a", DeviceRole::Phone), guest.clone()]);
        assert_eq!(count, Ok(1));
        assert!(s.authenticate("tok-g", Utc::now()).is_none());
        // Not even from a list saved some other way.
        s.devices.push(guest);
        assert!(s.authenticate("tok-g", Utc::now()).is_none());
        assert!(s.authenticate("tok-a", Utc::now()).is_some());
    }

    #[test]
    fn the_list_is_replaced_not_merged() {
        let mut s = HubDevices::default();
        s.replace(vec![device("a", "tok-a", DeviceRole::Phone)])
            .unwrap();
        s.replace(vec![device("b", "tok-b", DeviceRole::Tv)])
            .unwrap();
        assert!(s.authenticate("tok-a", Utc::now()).is_none());
        assert_eq!(
            s.authenticate("tok-b", Utc::now()).unwrap().role,
            DeviceRole::Tv
        );
    }

    #[test]
    fn a_bad_list_is_refused_and_the_old_one_stays() {
        let mut s = HubDevices::default();
        s.replace(vec![device("a", "tok-a", DeviceRole::Phone)])
            .unwrap();
        let mut no_hash = device("b", "tok-b", DeviceRole::Phone);
        no_hash.token_hash.clear();
        assert!(matches!(
            s.replace(vec![no_hash]),
            Err(HandOverError::BadDevice(_))
        ));
        let twice = vec![
            device("c", "tok-c", DeviceRole::Phone),
            device("c", "tok-d", DeviceRole::Phone),
        ];
        assert!(matches!(s.replace(twice), Err(HandOverError::BadDevice(_))));
        let many: Vec<_> = (0..=MAX_DEVICES)
            .map(|i| device(&i.to_string(), &format!("t{i}"), DeviceRole::Phone))
            .collect();
        assert_eq!(s.replace(many), Err(HandOverError::TooMany));
        assert!(s.authenticate("tok-a", Utc::now()).is_some());
    }

    #[test]
    fn the_list_survives_a_restart_without_a_new_file_left_over() {
        let dir = temp_dir("devices");
        let path = dir.join("devices.json");
        let mut s = HubDevices::load(path.clone());
        assert!(s.is_empty());
        s.replace(vec![device("a", "tok-a", DeviceRole::Phone)])
            .unwrap();
        assert!(!dir.join("devices.json.new").exists());
        let mut again = HubDevices::load(path);
        assert_eq!(again.len(), 1);
        assert!(again.authenticate("tok-a", Utc::now()).is_some());
    }

    #[test]
    fn a_corrupt_file_means_no_devices() {
        let dir = temp_dir("devices-bad");
        let path = dir.join("devices.json");
        std::fs::write(&path, b"{ nope").unwrap();
        assert!(HubDevices::load(path).is_empty());
    }
}
