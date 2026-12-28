//! Where the service listens. The Windows firewall rules narrow it further: home addresses only on private networks.

use std::net::{IpAddr, Ipv4Addr};

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum Place {
    /// TLS with the certificate the phones know.
    Home(Ipv4Addr),
    /// Inside the tunnel, which is encrypted itself. Plain, as Kynthos does it.
    Tailscale(Ipv4Addr),
}

pub fn is_tailnet(ip: Ipv4Addr) -> bool {
    let [a, b, ..] = ip.octets();
    a == 100 && (64..128).contains(&b)
}

/// Other adapters can carry packets for the tunnel's address too, so the caller is checked as well.
pub fn may_talk(place: Place, peer: IpAddr) -> bool {
    match (place, peer) {
        (Place::Tailscale(_), IpAddr::V4(ip)) => is_tailnet(ip),
        (Place::Home(_), IpAddr::V4(ip)) => ip.is_private(),
        (_, IpAddr::V6(_)) => false,
    }
}

pub fn places(adapters: &[(String, IpAddr)], away: bool) -> Vec<Place> {
    let mut found: Vec<Place> = adapters
        .iter()
        .filter_map(|(name, ip)| match ip {
            IpAddr::V4(ip) if name.eq_ignore_ascii_case("tailscale") => {
                (away && is_tailnet(*ip)).then_some(Place::Tailscale(*ip))
            }
            IpAddr::V4(ip) if ip.is_private() => Some(Place::Home(*ip)),
            _ => None,
        })
        .collect();
    found.sort();
    found.dedup();
    found
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_home_and_wanted_tailscale_addresses() {
        let list: Vec<(String, IpAddr)> = [
            ("Wi-Fi", "192.168.1.20"),
            ("Tailscale", "100.90.0.1"),
            ("Loopback", "127.0.0.1"),
            ("Mobile", "203.0.113.7"),
            ("Not Tailscale", "100.90.0.2"),
            ("Wi-Fi", "fe80::1"),
        ]
        .map(|(name, ip)| (name.to_owned(), ip.parse().unwrap()))
        .into();
        let home = Place::Home(Ipv4Addr::new(192, 168, 1, 20));
        let tunnel = Place::Tailscale(Ipv4Addr::new(100, 90, 0, 1));
        assert_eq!(places(&list, false), [home]);
        assert_eq!(places(&list, true), [home, tunnel]);
        let ip = |text: &str| text.parse::<IpAddr>().unwrap();
        assert!(may_talk(tunnel, ip("100.100.1.1")) && !may_talk(tunnel, ip("192.168.1.2")));
        assert!(may_talk(home, ip("192.168.1.2")) && !may_talk(home, ip("203.0.113.7")));
    }
}
