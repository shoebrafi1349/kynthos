//! Where the remote API may listen: localhost, Tailscale's CGNAT range (100.64.0.0/10) and, in
//! LAN mode, the served adapters `adapters::classify` calls home or hotspot. Never a public
//! interface.

use crate::adapters::{self, Endpoint, Role};
use std::net::{IpAddr, Ipv4Addr};

pub fn is_tailscale(ip: &Ipv4Addr) -> bool {
    let [a, b, ..] = ip.octets();
    a == 100 && (64..=127).contains(&b)
}

/// The Tailscale address, when Tailscale is up. `Err` when the adapter table cannot be read
/// (the caller keeps what it had instead of treating that as "Tailscale is down").
/// This also refreshes the shared endpoint snapshot (the Tailscale watcher calls it every tick).
pub fn tailscale_ipv4_checked() -> Result<Option<Ipv4Addr>, String> {
    Ok(adapters::refresh_snapshot()?
        .iter()
        .find(|e| e.role == Role::Tailscale)
        .map(|e| e.ip))
}

/// The Tailscale address from the latest snapshot.
pub fn tailscale_ipv4() -> Option<Ipv4Addr> {
    adapters::snapshot()
        .iter()
        .find(|e| e.role == Role::Tailscale)
        .map(|e| e.ip)
}

/// Whether a connecting peer can be a tailnet device (its address is in 100.64.0.0/10). Windows
/// accepts packets for this address from other adapters too, so the peer is checked as well.
pub fn is_tailnet_peer(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => is_tailscale(&v4),
        IpAddr::V6(_) => false,
    }
}

/// Adapter names that are virtual (VPN, WSL, Hyper-V, Docker, VMs, Bluetooth).
pub fn is_virtual_name(name: &str) -> bool {
    const MARKERS: &[&str] = &[
        "vethernet",
        "wsl",
        "docker",
        "virtualbox",
        "vbox",
        "vmware",
        "vmnet",
        "hyper-v",
        "loopback",
        "tailscale",
        "bluetooth",
        "veth",
        "br-",
        "podman",
        // VPN adapters (a VPN address in 10.x must never get the API or an advertisement).
        "vpn",
        "wireguard",
        "nordlynx",
        "openvpn",
        "tap-windows",
        "tap-",
        "wintun",
        "proton",
        "mullvad",
        "cisco",
        "anyconnect",
        "zerotier",
        "hamachi",
        "fortinet",
        "globalprotect",
        "ppp",
    ];
    let lower = name.to_ascii_lowercase();
    MARKERS.iter().any(|m| lower.contains(m))
}

/// Home-network candidates: RFC 1918, not Tailscale, loopback or link-local.
pub fn is_lan_address(ip: &Ipv4Addr) -> bool {
    ip.is_private() && !is_tailscale(ip) && !ip.is_loopback() && !ip.is_link_local()
}

/// The addresses LAN mode listens on: served home networks and the hotspot (Tailscale has its own
/// listener, a link is never served). Reading them refreshes the shared endpoint snapshot, so
/// the LAN sync tick keeps everything else current. `Err` when the adapter table cannot be read.
pub fn lan_candidates() -> Result<Vec<Ipv4Addr>, String> {
    Ok(lan_listen_ips(&adapters::refresh_snapshot()?))
}

/// Which adapter instance each served address sits on, from the latest snapshot (so call it
/// right after `lan_candidates`). A changed value means Windows recreated the adapter.
pub fn interface_stamps() -> std::collections::HashMap<Ipv4Addr, u64> {
    adapters::snapshot()
        .iter()
        .map(|e| (e.ip, e.iface_id))
        .collect()
}

/// The listener set for a classified endpoint list.
pub fn lan_listen_ips(endpoints: &[Endpoint]) -> Vec<Ipv4Addr> {
    let mut out: Vec<Ipv4Addr> = endpoints
        .iter()
        .filter(|e| e.served && e.role != Role::Tailscale)
        .map(|e| e.ip)
        .collect();
    out.sort();
    out.dedup();
    out
}

/// The PC's addresses a phone on the same network can tell "home" from: served home and hotspot
/// addresses (never a cable link to another PC), from the latest snapshot.
pub fn lan_ipv4() -> Vec<Ipv4Addr> {
    adapters::snapshot()
        .iter()
        .filter(|e| e.served && matches!(e.role, Role::Home | Role::Hotspot))
        .map(|e| e.ip)
        .collect()
}

pub fn listen_addresses() -> Vec<IpAddr> {
    let mut out = vec![IpAddr::V4(Ipv4Addr::LOCALHOST)];
    if let Some(ts) = tailscale_ipv4() {
        out.push(IpAddr::V4(ts));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_tailscale_range_counts() {
        assert!(is_tailscale(&Ipv4Addr::new(100, 64, 0, 21)));
        assert!(is_tailscale(&Ipv4Addr::new(100, 64, 0, 1)));
        assert!(is_tailscale(&Ipv4Addr::new(100, 127, 255, 254)));
        assert!(!is_tailscale(&Ipv4Addr::new(100, 128, 0, 1)));
        assert!(!is_tailscale(&Ipv4Addr::new(192, 168, 1, 10)));
        assert!(!is_tailscale(&Ipv4Addr::new(100, 63, 0, 1)));
    }

    #[test]
    fn only_tailnet_addresses_are_answered_on_the_tailscale_listener() {
        assert!(is_tailnet_peer(IpAddr::from([100, 64, 0, 22])));
        assert!(!is_tailnet_peer(IpAddr::from([192, 168, 1, 7])));
        assert!(!is_tailnet_peer(IpAddr::from([127, 0, 0, 1])));
    }

    #[test]
    fn virtual_adapter_names_are_recognised() {
        assert!(is_virtual_name("vEthernet (Default Switch)"));
        assert!(is_virtual_name("VMware Network Adapter VMnet8"));
        assert!(!is_virtual_name("Wi-Fi"));
        assert!(!is_virtual_name("Ethernet"));
        for vpn in [
            "WireGuard Tunnel",
            "NordLynx",
            "OpenVPN Data Channel Offload",
            "TAP-Windows Adapter V9",
            "ProtonVPN",
            "Cisco AnyConnect Secure Mobility Client",
        ] {
            assert!(is_virtual_name(vpn), "{vpn}");
        }
    }
}
