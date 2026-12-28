//! `trust.json`: what the power-on service knows. The setup program writes it with administrator rights, and normal
//! programs can neither read nor change it.

use serde::{Deserialize, Serialize};

pub const FILE_NAME: &str = "trust.json";
/// More is not a list a person made.
pub const MAX_PHONES: usize = 16;

#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Trust {
    pub pc_id: String,
    pub pc_name: String,
    /// `laptop` or `desktop`, as Kynthos tells phones.
    pub pc_kind: String,
    pub app_version: String,
    pub port: u16,
    /// The certificate phones already know (DER, hex), and its private key (PKCS#8, hex).
    pub cert: String,
    pub cert_key: String,
    /// Also answer on the Tailscale address.
    pub away: bool,
    pub phones: Vec<TrustedPhone>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TrustedPhone {
    pub id: String,
    pub name: String,
    /// SHA-256 of the phone's token (hex). The token itself is never kept.
    pub token_hash: String,
    /// The phone's public key (hex point).
    pub key: String,
}

/// What every user may know about the list, so Kynthos shows what is really there and not what it remembers.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Summary {
    pub away: bool,
    /// The setup turned on "run unattended" in Tailscale, so it also turns it off again.
    pub tailscale_changed: bool,
    pub phones: Vec<SummaryPhone>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SummaryPhone {
    pub id: String,
    pub name: String,
    /// The number the phone shows too. It belongs to the phone's key.
    pub number: String,
}

/// Leaves the private key out of every log.
impl std::fmt::Debug for Trust {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Trust")
            .field("pc_id", &self.pc_id)
            .field("away", &self.away)
            .field("phones", &self.phones)
            .finish_non_exhaustive()
    }
}

fn is_hex(text: &str, bytes: usize) -> bool {
    text.len() == bytes * 2 && text.bytes().all(|b| b.is_ascii_hexdigit())
}

impl Trust {
    /// Anything odd gives an error, and then the service answers nobody.
    pub fn parse(bytes: &[u8]) -> Result<Trust, String> {
        let trust: Trust = serde_json::from_slice(bytes).map_err(|e| e.to_string())?;
        if trust.pc_id.is_empty() || trust.port == 0 {
            return Err("the PC is not named".into());
        }
        if trust.phones.is_empty() || trust.phones.len() > MAX_PHONES {
            return Err("the number of phones is odd".into());
        }
        for (at, phone) in trust.phones.iter().enumerate() {
            let plain = |text: &str| !text.is_empty() && !text.chars().any(char::is_control);
            let good = plain(&phone.id)
                && plain(&phone.name)
                && phone.name.chars().count() <= 100
                && is_hex(&phone.token_hash, 32)
                && is_hex(&phone.key, 65);
            let twice = trust.phones[..at]
                .iter()
                .any(|p| p.id == phone.id || p.token_hash == phone.token_hash);
            if !good || twice {
                return Err(format!("phone {} is not valid", at + 1));
            }
        }
        Ok(trust)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn trust() -> Trust {
        Trust {
            pc_id: "pc1".into(),
            pc_name: "PC".into(),
            pc_kind: "desktop".into(),
            app_version: "4.2.0".into(),
            port: 47110,
            cert: "aa".into(),
            cert_key: "5ec4e7".into(),
            away: true,
            phones: vec![TrustedPhone {
                id: "p1".into(),
                name: "Phone".into(),
                token_hash: "ab".repeat(32),
                key: "04".repeat(65),
            }],
        }
    }

    fn parsed(trust: &Trust) -> Result<Trust, String> {
        Trust::parse(&serde_json::to_vec(trust).unwrap())
    }

    #[test]
    fn a_good_list_is_read_and_its_key_is_never_shown() {
        assert_eq!(parsed(&trust()).unwrap(), trust());
        assert!(!format!("{:?}", trust()).contains("5ec4e7"));
    }

    #[test]
    fn odd_lists_are_refused() {
        let bad: [fn(&mut Trust); 7] = [
            |t| t.phones.clear(),
            |t| t.pc_id.clear(),
            |t| t.port = 0,
            |t| t.phones[0].key.clear(),
            |t| t.phones[0].token_hash = "zz".repeat(32),
            |t| t.phones[0].name = "a\nb".into(),
            |t| t.phones.push(t.phones[0].clone()),
        ];
        for change in bad {
            let mut odd = trust();
            change(&mut odd);
            assert!(parsed(&odd).is_err(), "{odd:?}");
        }
        assert!(Trust::parse(b"{}").is_err() && Trust::parse(b"").is_err());
    }
}
