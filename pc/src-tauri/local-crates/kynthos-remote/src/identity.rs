//! Who this PC is and where it can be reached, for `/hello`, `/status`, `/pc/info`, the pairing
//! QR and the pairing answer (`docs/connection-core-spec.md`, sections 1 and 2).

use crate::REMOTE_PORT;
use crate::adapters::{self, Endpoint, Role};
use crate::pair_state::PairState;
use serde::Serialize;
use std::net::Ipv4Addr;

/// The Windows computer name, read now (it can change while the app runs).
pub fn computer_name() -> String {
    std::env::var("COMPUTERNAME")
        .ok()
        .map(|n| n.trim().to_string())
        .filter(|n| !n.is_empty())
        .unwrap_or_else(|| "PC".to_string())
}

/// `laptop` when a battery exists, else `desktop`.
pub fn kind_for(has_battery: bool) -> &'static str {
    if has_battery { "laptop" } else { "desktop" }
}

pub fn pc_kind() -> &'static str {
    kind_for(crate::power::has_battery())
}

/// One address in an `endpoints` list.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct EndpointView {
    pub ip: String,
    pub port: u16,
    pub role: Role,
    pub prefix: u8,
    pub tls: bool,
}

/// The endpoints worth telling a device about: Tailscale whenever it is up, and a served home or
/// hotspot address only while a LAN-mode listener is bound to it, with that listener's own port.
/// A link is never offered. Already in role order.
pub fn views_for(
    found: &[Endpoint],
    lan_bound: &[(Ipv4Addr, u16)],
    tailscale_port: u16,
) -> Vec<EndpointView> {
    found
        .iter()
        .filter_map(|e| {
            let port = if e.role == Role::Tailscale {
                tailscale_port
            } else if e.served && e.role != Role::Link {
                lan_bound.iter().find(|(ip, _)| *ip == e.ip)?.1
            } else {
                return None;
            };
            Some(EndpointView {
                ip: e.ip.to_string(),
                port,
                role: e.role,
                prefix: e.prefix,
                tls: e.role.is_tls(),
            })
        })
        .collect()
}

/// The endpoints right now, from the shared snapshot (the LAN tick and the Tailscale watcher
/// keep it current; a failed read keeps the last good one).
pub fn live_endpoints(pair: &PairState) -> Vec<EndpointView> {
    views_for(&adapters::snapshot(), &pair.lan_bound(), REMOTE_PORT)
}

/// What a guest is told: the home and hotspot addresses, never the away one.
pub fn home_endpoints(pair: &PairState) -> Vec<EndpointView> {
    only_home(live_endpoints(pair))
}

pub fn only_home(mut views: Vec<EndpointView>) -> Vec<EndpointView> {
    views.retain(|v| matches!(v.role, Role::Home | Role::Hotspot));
    views
}

/// Home networks that are not served (Windows calls them public), for `/status`.
pub fn live_ignored_networks() -> Vec<adapters::IgnoredNetwork> {
    adapters::ignored_networks(&adapters::snapshot())
}

/// The compact `ip:port:role` list the pairing QR carries (`eps=`), comma separated.
pub fn eps_param(views: &[EndpointView]) -> String {
    views
        .iter()
        .map(|v| format!("{}:{}:{}", v.ip, v.port, v.role.as_str()))
        .collect::<Vec<_>>()
        .join(",")
}

/// `pcId`, `pcName`, `kind` and `endpoints`, to merge into a pairing answer.
pub fn identity_json(pair: &PairState) -> serde_json::Value {
    serde_json::json!({
        "pcId": pair.info.host_id,
        "pcName": computer_name(),
        "kind": pc_kind(),
        "endpoints": live_endpoints(pair),
    })
}

/// Adds the identity fields to an object answer (the pairing answers).
pub fn merge_identity(answer: &mut serde_json::Value, pair: &PairState) {
    if let (Some(into), serde_json::Value::Object(extra)) =
        (answer.as_object_mut(), identity_json(pair))
    {
        into.extend(extra);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ep(ip: [u8; 4], prefix: u8, role: Role) -> Endpoint {
        Endpoint {
            ip: Ipv4Addr::from(ip),
            prefix,
            role,
            adapter: "x".into(),
            mac: String::new(),
            category: None,
            iface_id: 0,
            served: role != Role::Link,
        }
    }

    fn found() -> Vec<Endpoint> {
        vec![
            ep([192, 168, 1, 101], 24, Role::Home),
            ep([192, 168, 137, 1], 24, Role::Hotspot),
            ep([100, 64, 0, 20], 32, Role::Tailscale),
            ep([10, 10, 10, 1], 24, Role::Link),
        ]
    }

    #[test]
    fn a_battery_means_laptop() {
        assert_eq!(kind_for(true), "laptop");
        assert_eq!(kind_for(false), "desktop");
    }

    #[test]
    fn with_lan_mode_off_only_tailscale_is_offered() {
        let v = views_for(&found(), &[], 47110);
        assert_eq!(v.len(), 1);
        assert_eq!(v[0].role, Role::Tailscale);
        assert!(!v[0].tls);
    }

    #[test]
    fn bound_addresses_follow_the_spec_shape_and_a_link_is_never_offered() {
        let bound = [
            (Ipv4Addr::new(192, 168, 1, 101), 47112),
            (Ipv4Addr::new(192, 168, 137, 1), 47113),
            (Ipv4Addr::new(10, 10, 10, 1), 47114),
        ];
        let v = views_for(&found(), &bound, 47110);
        assert_eq!(
            eps_param(&v),
            "192.168.1.101:47112:home,192.168.137.1:47113:hotspot,100.64.0.20:47110:tailscale"
        );
        let json = serde_json::to_value(&v).unwrap();
        assert_eq!(
            json[2],
            serde_json::json!({"ip":"100.64.0.20","port":47110,"role":"tailscale","prefix":32,"tls":false})
        );
        assert_eq!(json[0]["tls"], serde_json::json!(true));
    }

    #[test]
    fn a_guest_is_never_told_the_away_address() {
        let bound = [(Ipv4Addr::new(192, 168, 1, 101), 47112)];
        let v = only_home(views_for(&found(), &bound, 47110));
        assert_eq!(eps_param(&v), "192.168.1.101:47112:home");
    }

    #[test]
    fn each_endpoint_carries_its_own_bound_port() {
        let bound = [
            (Ipv4Addr::new(192, 168, 1, 101), 50001),
            (Ipv4Addr::new(192, 168, 137, 1), 50002),
        ];
        let v = views_for(&found(), &bound, 47110);
        assert_eq!(v[0].port, 50001);
        assert_eq!(v[1].port, 50002);
    }

    #[test]
    fn an_unbound_or_unserved_address_is_not_offered() {
        let v = views_for(&found(), &[(Ipv4Addr::new(192, 168, 1, 101), 47110)], 47110);
        let roles: Vec<_> = v.iter().map(|e| e.role.as_str()).collect();
        assert_eq!(roles, ["home", "tailscale"]);
        let mut public_home = found();
        public_home[0].served = false;
        let v = views_for(
            &public_home,
            &[(Ipv4Addr::new(192, 168, 1, 101), 47110)],
            47110,
        );
        assert_eq!(
            v.len(),
            1,
            "a home address on a public network is not offered"
        );
    }
}
