//! Finding the PC on the home network: mDNS (`_kynthos._tcp`) with a UDP
//! broadcast beacon as the fallback for networks that block multicast.

use crate::pair_state::{HostInfo, PairState};
use mdns_sd::{IfKind, ServiceDaemon, ServiceInfo};
use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use tokio::net::UdpSocket;
use tokio::task::JoinHandle;
use tracing::{info, warn};

pub const SERVICE_TYPE: &str = "_kynthos._tcp.local.";
/// UDP port of the beacon: send `KYNTHOS?`, get the `/hello` JSON back.
pub const BEACON_PORT: u16 = 47111;
const BEACON_QUESTION: &str = "KYNTHOS?";
/// A TXT value may not exceed 255 bytes with its key; the name is cut well short.
const MAX_NAME_CHARS: usize = 60;

/// The TXT records of the advertisement.
pub fn txt_records(
    host_id: &str,
    name: &str,
    pair_open: bool,
    fp: Option<&str>,
) -> Vec<(String, String)> {
    let name: String = name.chars().take(MAX_NAME_CHARS).collect();
    let mut out = vec![
        ("v".into(), "1".into()),
        ("id".into(), host_id.to_string()),
        ("name".into(), name),
        ("pair".into(), if pair_open { "1" } else { "0" }.into()),
        ("api".into(), "/api/v1".into()),
    ];
    if let Some(fp) = fp {
        // The certificate the device must pin when it talks to this address (https).
        out.push(("fp".into(), fp.to_string()));
    }
    out
}

/// A DNS-safe host name unique to this PC: `kynthos-<first 8 of the id>.local.`
pub fn mdns_host_name(host_id: &str) -> String {
    let short: String = host_id
        .chars()
        .filter(char::is_ascii_alphanumeric)
        .take(8)
        .collect();
    format!("kynthos-{short}.local.")
}

fn build_service(
    ips: &[Ipv4Addr],
    port: u16,
    host_id: &str,
    name: &str,
    pair_open: bool,
    fp: Option<&str>,
) -> Result<ServiceInfo, String> {
    let ip_list = ips
        .iter()
        .map(ToString::to_string)
        .collect::<Vec<_>>()
        .join(",");
    let props: HashMap<String, String> = txt_records(host_id, name, pair_open, fp)
        .into_iter()
        .collect();
    ServiceInfo::new(
        SERVICE_TYPE,
        name,
        &mdns_host_name(host_id),
        ip_list,
        port,
        props,
    )
    .map_err(|e| e.to_string())
}

/// A running mDNS advertisement.
pub struct Advert {
    daemon: ServiceDaemon,
    fullname: String,
    ips: Vec<Ipv4Addr>,
    port: u16,
    host_id: String,
    name: String,
    pair_open: bool,
    fp: Option<String>,
}

impl Advert {
    /// Advertises on exactly `ips` (never Tailscale or virtual adapters). `fp` is the
    /// certificate fingerprint devices must pin.
    pub fn start(
        ips: &[Ipv4Addr],
        port: u16,
        host_id: &str,
        name: &str,
        pair_open: bool,
        fp: Option<&str>,
    ) -> Result<Self, String> {
        let daemon = ServiceDaemon::new().map_err(|e| e.to_string())?;
        daemon
            .disable_interface(IfKind::All)
            .map_err(|e| e.to_string())?;
        for ip in ips {
            daemon
                .enable_interface(IfKind::Addr(IpAddr::V4(*ip)))
                .map_err(|e| e.to_string())?;
        }
        let service = build_service(ips, port, host_id, name, pair_open, fp)?;
        let fullname = service.get_fullname().to_string();
        daemon.register(service).map_err(|e| e.to_string())?;
        info!("Kynthos advertised as {fullname} on {ips:?}");
        Ok(Self {
            daemon,
            fullname,
            ips: ips.to_vec(),
            port,
            host_id: host_id.to_string(),
            name: name.to_string(),
            pair_open,
            fp: fp.map(str::to_string),
        })
    }

    /// Updates the `pair=` flag when a pairing window opens or closes.
    pub fn set_pairing_open(&mut self, open: bool) {
        if self.pair_open == open {
            return;
        }
        match build_service(
            &self.ips,
            self.port,
            &self.host_id,
            &self.name,
            open,
            self.fp.as_deref(),
        ) {
            Ok(service) => {
                if let Err(e) = self.daemon.register(service) {
                    warn!("could not update the Kynthos advertisement: {e}");
                    return;
                }
                self.pair_open = open;
            }
            Err(e) => warn!("could not build the Kynthos advertisement: {e}"),
        }
    }

    pub fn addresses(&self) -> &[Ipv4Addr] {
        &self.ips
    }

    pub fn fullname(&self) -> &str {
        &self.fullname
    }

    pub fn stop(self) {
        let _ = self.daemon.unregister(&self.fullname);
        let _ = self.daemon.shutdown();
    }
}

/// The UDP beacon: one socket per home-network address.
pub struct Beacon {
    tasks: Vec<JoinHandle<()>>,
}

fn may_answer(from: IpAddr) -> bool {
    match from {
        IpAddr::V4(v4) => v4.is_private() || v4.is_loopback(),
        IpAddr::V6(_) => false,
    }
}

async fn beacon_loop(socket: UdpSocket, pair: PairState) {
    let mut buf = [0u8; 64];
    loop {
        let Ok((n, from)) = socket.recv_from(&mut buf).await else {
            continue;
        };
        let asked = std::str::from_utf8(&buf[..n]).unwrap_or("").trim();
        if asked != BEACON_QUESTION || !may_answer(from.ip()) {
            continue;
        }
        if pair
            .limiter
            .check(from.ip(), std::time::Instant::now())
            .is_err()
        {
            continue;
        }
        let json = pair.hello_json().await;
        let _ = socket.send_to(json.as_bytes(), from).await;
    }
}

impl Beacon {
    /// Binds `ip:port` for each address; those that fail are skipped.
    pub async fn start(ips: &[Ipv4Addr], port: u16, pair: &PairState) -> (Self, Vec<SocketAddr>) {
        let mut tasks = Vec::new();
        let mut bound = Vec::new();
        for ip in ips {
            match UdpSocket::bind(SocketAddr::new(IpAddr::V4(*ip), port)).await {
                Ok(socket) => {
                    if let Ok(addr) = socket.local_addr() {
                        bound.push(addr);
                    }
                    tasks.push(tokio::spawn(beacon_loop(socket, pair.clone())));
                }
                Err(e) => warn!("Kynthos beacon could not bind {ip}:{port}: {e}"),
            }
        }
        (Self { tasks }, bound)
    }

    pub async fn stop(self) {
        for t in &self.tasks {
            t.abort();
        }
        for t in self.tasks {
            let _ = t.await;
        }
    }
}

/// Facts the advertisement needs, from the host info.
pub fn advert_facts(info: &HostInfo) -> (String, String) {
    (info.host_id.clone(), info.host_name.clone())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn txt_records_carry_the_documented_fields() {
        let txt: HashMap<_, _> = txt_records("3f9a1c7e5b2d4a60", "SAMS-PC", true, None)
            .into_iter()
            .collect();
        assert_eq!(txt["v"], "1");
        assert_eq!(txt["id"], "3f9a1c7e5b2d4a60");
        assert_eq!(txt["name"], "SAMS-PC");
        assert_eq!(txt["pair"], "1");
        assert_eq!(txt["api"], "/api/v1");
        assert_eq!(txt.len(), 5);
        let closed: HashMap<_, _> = txt_records("x", "PC", false, None).into_iter().collect();
        assert_eq!(closed["pair"], "0");
    }

    #[test]
    fn the_certificate_fingerprint_is_advertised_when_there_is_one() {
        let fp = "6da8bcdb0d45a214cae0e8a88c2987ad48dec134bf04dffb9c05f1354c02b0b4";
        let txt: HashMap<_, _> = txt_records("x", "PC", false, Some(fp))
            .into_iter()
            .collect();
        assert_eq!(txt["fp"], fp);
        assert_eq!(txt.len(), 6);
    }

    #[test]
    fn a_long_name_is_cut_to_fit_a_txt_value() {
        let long = "x".repeat(300);
        let txt: HashMap<_, _> = txt_records("id", &long, false, None).into_iter().collect();
        assert_eq!(txt["name"].len(), MAX_NAME_CHARS);
    }

    #[test]
    fn the_mdns_host_name_is_dns_safe() {
        assert_eq!(
            mdns_host_name("3f9a1c7e5b2d4a60"),
            "kynthos-3f9a1c7e.local."
        );
    }

    #[test]
    fn the_service_info_builds_with_the_service_type() {
        let s = build_service(
            &[Ipv4Addr::new(192, 168, 1, 20)],
            47110,
            "3f9a1c7e5b2d4a60",
            "My PC",
            false,
            Some("ab"),
        )
        .unwrap();
        assert_eq!(s.get_property_val_str("fp"), Some("ab"));
        assert!(s.get_type().starts_with("_kynthos._tcp"));
        assert_eq!(s.get_port(), 47110);
        assert_eq!(s.get_property_val_str("id"), Some("3f9a1c7e5b2d4a60"));
    }

    #[test]
    fn the_beacon_answers_only_home_network_senders() {
        assert!(may_answer(IpAddr::V4(Ipv4Addr::new(192, 168, 1, 7))));
        assert!(may_answer(IpAddr::V4(Ipv4Addr::LOCALHOST)));
        assert!(!may_answer(IpAddr::V4(Ipv4Addr::new(8, 8, 8, 8))));
        assert!(!may_answer(IpAddr::V4(Ipv4Addr::new(100, 64, 0, 21))));
    }
}
