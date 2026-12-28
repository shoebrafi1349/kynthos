//! `hub.json` in the data directory: where the hub listens and what it knows about the PC.

use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};

pub const DEFAULT_PORT: u16 = 47120;
pub const DEFAULT_RELAY_PORT: u16 = 47121;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(default)]
pub struct HubConfig {
    /// Shown in `/hello`.
    pub name: String,
    pub port: u16,
    /// Folder with `kynthos-latest.json` and the APKs; empty means `<data>/builds`.
    pub builds_dir: String,
    /// The PC's addresses on the home network (used for directed Wake-on-LAN broadcasts).
    pub pc_addresses: Vec<String>,
    /// The PC's network card, `AA:BB:CC:DD:EE:FF`; empty turns Wake-on-LAN off.
    pub pc_mac: String,
    /// What the hub fetches to tell whether the PC is awake (usually its `/api/v1/hello`).
    pub pc_hello_url: String,
    /// The away relay listens on this port on 127.0.0.1 only (plain HTTP, Tailscale Funnel proxies to
    /// it); 0 turns the relay off.
    pub relay_port: u16,
    /// The relay's public address, `https://kynthos-hub.<tailnet>.ts.net`, once Funnel is on. Shown in
    /// `/hello` so devices learn it; empty until then.
    pub relay_public_url: String,
}

impl Default for HubConfig {
    fn default() -> Self {
        Self {
            name: "Kynthos hub".to_string(),
            port: DEFAULT_PORT,
            builds_dir: String::new(),
            pc_addresses: Vec::new(),
            pc_mac: String::new(),
            pc_hello_url: String::new(),
            relay_port: DEFAULT_RELAY_PORT,
            relay_public_url: String::new(),
        }
    }
}

impl HubConfig {
    /// Reads `hub.json`; writes a default one the first time so there is a file to edit.
    pub fn load_or_init(data: &Path) -> Result<Self, String> {
        let path = data.join("hub.json");
        match std::fs::read(&path) {
            Ok(bytes) => {
                serde_json::from_slice(&bytes).map_err(|e| format!("{}: {e}", path.display()))
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                let cfg = Self::default();
                let text = serde_json::to_vec_pretty(&cfg).map_err(|e| e.to_string())?;
                crate::files::write_atomic(&path, &text).map_err(|e| e.to_string())?;
                Ok(cfg)
            }
            Err(e) => Err(format!("{}: {e}", path.display())),
        }
    }

    /// The relay's public address when `relay_public_url` is a Tailscale name (`https://<name>.ts.net`
    /// with an optional port); `None` for anything else, so a typo or a foreign host never reaches
    /// the devices (they send their token there).
    pub fn public_relay_url(&self) -> Option<String> {
        kynthos_hub_core::relay_url::clean(&self.relay_public_url)
    }
    pub fn builds_path(&self, data: &Path) -> PathBuf {
        if self.builds_dir.trim().is_empty() {
            data.join("builds")
        } else {
            PathBuf::from(&self.builds_dir)
        }
    }
}

/// `AA:BB:CC:DD:EE:FF` (or with dashes) as six bytes.
pub fn parse_mac(text: &str) -> Option<[u8; 6]> {
    let parts: Vec<&str> = text.trim().split([':', '-']).collect();
    if parts.len() != 6 {
        return None;
    }
    let mut mac = [0u8; 6];
    for (slot, part) in mac.iter_mut().zip(&parts) {
        if part.len() != 2 {
            return None;
        }
        *slot = u8::from_str_radix(part, 16).ok()?;
    }
    Some(mac)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_mac_parses_with_colons_or_dashes_and_nothing_else() {
        assert_eq!(
            parse_mac("AA:bb:01:02:03:ff"),
            Some([0xaa, 0xbb, 1, 2, 3, 0xff])
        );
        assert_eq!(
            parse_mac("aa-bb-01-02-03-ff"),
            parse_mac("AA:BB:01:02:03:FF")
        );
        assert_eq!(parse_mac("aa:bb:01:02:03"), None);
        assert_eq!(parse_mac("aa:bb:01:02:03:zz"), None);
        assert_eq!(parse_mac(""), None);
    }

    #[test]
    fn missing_fields_fall_back_to_defaults() {
        let cfg: HubConfig = serde_json::from_str(r#"{"port": 5000}"#).unwrap();
        assert_eq!(cfg.port, 5000);
        assert_eq!(cfg.name, "Kynthos hub");
        assert!(cfg.pc_mac.is_empty());
    }

    #[test]
    fn the_public_relay_address_must_be_a_plain_https_host() {
        let with = |url: &str| HubConfig {
            relay_public_url: url.into(),
            ..HubConfig::default()
        };
        assert_eq!(
            with("https://kynthos-hub.tail1234.ts.net/")
                .public_relay_url()
                .as_deref(),
            Some("https://kynthos-hub.tail1234.ts.net")
        );
        assert_eq!(
            with("https://h.ts.net:8443").public_relay_url().as_deref(),
            Some("https://h.ts.net:8443")
        );
        for bad in [
            "",
            "http://h.ts.net",
            "https://",
            "https://h.ts.net/path",
            "https://u@h.ts.net",
            "h.ts.net",
            "https://evil.com",
            "https://h:8443",
            "https://h.ts.net:99999",
        ] {
            assert_eq!(with(bad).public_relay_url(), None, "{bad}");
        }
        assert_eq!(HubConfig::default().relay_port, DEFAULT_RELAY_PORT);
    }

    #[test]
    fn builds_default_to_a_folder_in_the_data_dir() {
        let cfg = HubConfig::default();
        assert_eq!(
            cfg.builds_path(Path::new("/d")),
            Path::new("/d").join("builds")
        );
    }
}
