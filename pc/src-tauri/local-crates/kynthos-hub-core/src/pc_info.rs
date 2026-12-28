//! What the PC tells the hub about itself in the hand-over, so the hub can wake it and tell
//! whether it is up with no manual setup: network card addresses, home-network addresses, the
//! broadcast addresses of those networks and the URLs that answer while the PC is awake.

use serde::{Deserialize, Serialize};
use std::net::Ipv4Addr;

/// Most entries kept per list (a PC has a few network cards, never dozens).
const MAX_ENTRIES: usize = 8;
/// Longest URL accepted.
const MAX_URL: usize = 200;

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct PcInfo {
    /// Network card addresses, `AA:BB:CC:DD:EE:FF` (the wired and the Wi-Fi card).
    pub macs: Vec<String>,
    /// The PC's home-network IPv4 addresses.
    pub addresses: Vec<String>,
    /// The broadcast addresses of those networks (a directed Wake-on-LAN goes to each).
    pub broadcasts: Vec<String>,
    /// URLs that answer 2xx while the PC is awake.
    pub hello_urls: Vec<String>,
}

/// `AA:BB:CC:DD:EE:FF` or with dashes, as upper-case colon text. `None` for anything else, and for
/// the all-zero and all-ones addresses (a card that is not real).
pub fn clean_mac(text: &str) -> Option<String> {
    let parts: Vec<&str> = text.trim().split([':', '-']).collect();
    if parts.len() != 6 {
        return None;
    }
    let mut bytes = [0u8; 6];
    for (slot, part) in bytes.iter_mut().zip(&parts) {
        if part.len() != 2 {
            return None;
        }
        *slot = u8::from_str_radix(part, 16).ok()?;
    }
    if bytes == [0; 6] || bytes == [0xFF; 6] {
        return None;
    }
    Some(
        bytes
            .iter()
            .map(|b| format!("{b:02X}"))
            .collect::<Vec<_>>()
            .join(":"),
    )
}

/// RFC1918 private space or Tailscale's CGNAT range (100.64.0.0/10): where this PC can be.
fn is_home_or_tailnet(ip: Ipv4Addr) -> bool {
    let [a, b, ..] = ip.octets();
    ip.is_private() || (a == 100 && (64..=127).contains(&b))
}

/// A home or tailnet address (never a public one: the hub sends packets and requests there).
fn clean_home_ip(text: &str) -> Option<String> {
    let ip = text.trim().parse::<Ipv4Addr>().ok()?;
    is_home_or_tailnet(ip).then(|| ip.to_string())
}

/// True when `broadcast` is the directed broadcast of a subnet (prefix 8 to 30) that holds `address`.
fn is_broadcast_of(broadcast: Ipv4Addr, address: Ipv4Addr) -> bool {
    (8..=30u32).any(|prefix| {
        let mask = u32::MAX << (32 - prefix);
        broadcast_of(address, Ipv4Addr::from(mask)) == broadcast
    })
}

/// A hello URL the hub may probe (with TLS checks off): `http(s)://<home or tailnet or loopback
/// IPv4>:<port>/api/v1/hello` and exactly that.
fn clean_url(text: &str) -> Option<String> {
    let url = text.trim();
    let rest = url
        .strip_prefix("http://")
        .or_else(|| url.strip_prefix("https://"))?;
    let (authority, path) = rest.split_once('/')?;
    if path != "api/v1/hello" || url.len() > MAX_URL {
        return None;
    }
    let (host, port) = authority.split_once(':')?;
    let ip = host.parse::<Ipv4Addr>().ok()?;
    let port_ok = !port.is_empty()
        && port.bytes().all(|b| b.is_ascii_digit())
        && port.parse::<u32>().is_ok_and(|p| (1..=65535).contains(&p));
    (port_ok && (is_home_or_tailnet(ip) || ip.is_loopback())).then(|| url.to_string())
}
fn keep<F: Fn(&str) -> Option<String>>(list: &[String], clean: F) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for item in list {
        if let Some(value) = clean(item)
            && !out.contains(&value)
        {
            out.push(value);
        }
        if out.len() == MAX_ENTRIES {
            break;
        }
    }
    out
}

impl PcInfo {
    /// The same info with every entry checked and tidied; unusable entries are dropped. The hub
    /// runs this on whatever a hand-over carries.
    pub fn cleaned(&self) -> PcInfo {
        let addresses = keep(&self.addresses, clean_home_ip);
        let known: Vec<Ipv4Addr> = addresses.iter().filter_map(|a| a.parse().ok()).collect();
        // A broadcast is kept only when it is the limited broadcast or the directed broadcast of
        // one of the PC's own subnets, so the hub never sends packets to a stranger's network.
        let broadcasts = keep(&self.broadcasts, |text| {
            let b = text.trim().parse::<Ipv4Addr>().ok()?;
            (b == Ipv4Addr::BROADCAST || known.iter().any(|a| is_broadcast_of(b, *a)))
                .then(|| b.to_string())
        });
        PcInfo {
            macs: keep(&self.macs, clean_mac),
            addresses,
            broadcasts,
            hello_urls: keep(&self.hello_urls, clean_url),
        }
    }

    pub fn is_empty(&self) -> bool {
        self.macs.is_empty()
            && self.addresses.is_empty()
            && self.broadcasts.is_empty()
            && self.hello_urls.is_empty()
    }
}

/// The broadcast address of `ip` on a network with `netmask`.
pub fn broadcast_of(ip: Ipv4Addr, netmask: Ipv4Addr) -> Ipv4Addr {
    Ipv4Addr::from(u32::from(ip) | !u32::from(netmask))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn macs_are_tidied_and_fake_ones_dropped() {
        assert_eq!(
            clean_mac("aa-bb-01-02-03-ff").as_deref(),
            Some("AA:BB:01:02:03:FF")
        );
        assert_eq!(clean_mac("00:00:00:00:00:00"), None);
        assert_eq!(clean_mac("ff:ff:ff:ff:ff:ff"), None);
        assert_eq!(clean_mac("aa:bb:01:02:03"), None);
        assert_eq!(clean_mac("aa:bb:01:02:03:zz"), None);
        assert_eq!(clean_mac(""), None);
    }

    #[test]
    fn cleaning_keeps_good_entries_once_and_drops_the_rest() {
        let info = PcInfo {
            macs: vec![
                "aa:bb:cc:dd:ee:01".into(),
                "AA-BB-CC-DD-EE-01".into(),
                "nope".into(),
            ],
            addresses: vec!["192.168.1.50".into(), " 10.0.0.2 ".into(), "x.y".into()],
            broadcasts: vec!["192.168.1.255".into(), "1.2.3".into()],
            hello_urls: vec![
                "http://100.64.0.10:47110/api/v1/hello".into(),
                "https://192.168.1.50:47111/api/v1/hello".into(),
                "ftp://pc/".into(),
                "http://user@pc/".into(),
                "http://".into(),
            ],
        }
        .cleaned();
        assert_eq!(info.macs, ["AA:BB:CC:DD:EE:01"]);
        assert_eq!(info.addresses, ["192.168.1.50", "10.0.0.2"]);
        assert_eq!(info.broadcasts, ["192.168.1.255"]);
        assert_eq!(info.hello_urls.len(), 2);
    }

    #[test]
    fn hello_urls_must_be_a_home_ip_with_a_port_and_the_hello_path() {
        let ok = |u: &str| clean_url(u).is_some();
        assert!(ok("http://127.0.0.1:47110/api/v1/hello"));
        assert!(ok("https://10.1.2.3:47111/api/v1/hello"));
        assert!(ok("http://100.64.0.1:1/api/v1/hello"));
        assert!(ok("http://172.16.0.5:9/api/v1/hello"));
        for bad in [
            "http://8.8.8.8:80/api/v1/hello",
            "http://169.254.169.254:80/api/v1/hello",
            "http://192.168.1.50/api/v1/hello",
            "http://192.168.1.50:0/api/v1/hello",
            "http://192.168.1.50:70000/api/v1/hello",
            "http://192.168.1.50:80/api/v1/other",
            "http://192.168.1.50:80/api/v1/hello?x=1",
            "http://192.168.1.50:80/",
            "http://pc.local:80/api/v1/hello",
            "http://192.168.1.50@evil:80/api/v1/hello",
            "http://100.128.0.1:80/api/v1/hello",
        ] {
            assert!(!ok(bad), "{bad}");
        }
    }

    #[test]
    fn addresses_and_broadcasts_stay_on_the_pcs_own_home_networks() {
        let info = PcInfo {
            addresses: vec![
                "192.168.1.50".into(),
                "8.8.8.8".into(),
                "100.64.0.10".into(),
                "172.20.0.4".into(),
            ],
            broadcasts: vec![
                "192.168.1.255".into(),
                "255.255.255.255".into(),
                "8.8.8.255".into(),
                "192.168.2.255".into(),
                "10.255.255.255".into(),
                "172.31.255.255".into(),
                "192.168.1.50".into(),
            ],
            ..PcInfo::default()
        }
        .cleaned();
        assert_eq!(
            info.addresses,
            ["192.168.1.50", "100.64.0.10", "172.20.0.4"]
        );
        assert_eq!(
            info.broadcasts,
            ["192.168.1.255", "255.255.255.255", "172.31.255.255"]
        );
        // With no addresses at all nothing but the limited broadcast can stand.
        let alone = PcInfo {
            broadcasts: vec!["192.168.1.255".into(), "255.255.255.255".into()],
            ..PcInfo::default()
        }
        .cleaned();
        assert_eq!(alone.broadcasts, ["255.255.255.255"]);
    }
    #[test]
    fn lists_are_capped() {
        let many: Vec<String> = (0..30).map(|n| format!("10.0.0.{n}")).collect();
        let info = PcInfo {
            addresses: many,
            ..PcInfo::default()
        }
        .cleaned();
        assert_eq!(info.addresses.len(), MAX_ENTRIES);
    }

    #[test]
    fn the_broadcast_follows_the_netmask() {
        let b = |ip: [u8; 4], mask: [u8; 4]| broadcast_of(Ipv4Addr::from(ip), Ipv4Addr::from(mask));
        assert_eq!(
            b([192, 168, 1, 102], [255, 255, 255, 0]),
            Ipv4Addr::new(192, 168, 1, 255)
        );
        assert_eq!(
            b([10, 1, 2, 3], [255, 255, 0, 0]),
            Ipv4Addr::new(10, 1, 255, 255)
        );
    }

    #[test]
    fn a_missing_field_is_an_empty_list() {
        let info: PcInfo = serde_json::from_str(r#"{"macs":["aa:bb:cc:dd:ee:01"]}"#).unwrap();
        assert!(info.addresses.is_empty());
        assert!(!info.is_empty());
        assert!(PcInfo::default().is_empty());
    }
}
