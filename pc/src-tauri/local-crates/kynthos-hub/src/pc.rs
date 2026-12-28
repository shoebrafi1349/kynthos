//! The PC from the hub's side: wake it with a Wake-on-LAN packet and tell whether it is up.

use crate::config::{HubConfig, parse_mac};
use chrono::{DateTime, Utc};
use kynthos_hub_core::pc_info::PcInfo;
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{DigitallySignedStruct, SignatureScheme};
use std::net::{Ipv4Addr, SocketAddr};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpStream, UdpSocket};

/// How long an answer about the PC is reused.
pub const STATUS_CACHE: Duration = Duration::from_secs(5);
/// How long a probe waits for the PC.
const PROBE_TIMEOUT: Duration = Duration::from_secs(3);
/// A second wake request this soon after the first is turned away.
pub const WAKE_GAP: Duration = Duration::from_secs(5);
const WOL_PORTS: [u16; 2] = [9, 7];

/// The Wake-on-LAN magic packet: six 0xFF bytes, then the MAC sixteen times.
pub fn magic_packet(mac: [u8; 6]) -> [u8; 102] {
    let mut packet = [0xFFu8; 102];
    for chunk in packet[6..].chunks_mut(6) {
        chunk.copy_from_slice(&mac);
    }
    packet
}

/// Everything a wake needs, from `hub.json` (typed by hand, wins first) and from what the PC
/// handed over (see `PcInfo`).
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct WakePlan {
    pub macs: Vec<[u8; 6]>,
    pub addresses: Vec<String>,
    pub broadcasts: Vec<String>,
}

pub fn wake_plan(config: &HubConfig, info: &PcInfo) -> WakePlan {
    let mut macs: Vec<[u8; 6]> = Vec::new();
    for text in std::iter::once(&config.pc_mac).chain(&info.macs) {
        if let Some(mac) = parse_mac(text)
            && !macs.contains(&mac)
        {
            macs.push(mac);
        }
    }
    let mut addresses = config.pc_addresses.clone();
    for a in &info.addresses {
        if !addresses.contains(a) {
            addresses.push(a.clone());
        }
    }
    WakePlan {
        macs,
        addresses,
        broadcasts: info.broadcasts.clone(),
    }
}

/// The URLs that tell whether the PC is up: the one in `hub.json` first, then the PC's own list.
pub fn hello_urls(config: &HubConfig, info: &PcInfo) -> Vec<String> {
    let mut urls = Vec::new();
    let typed = config.pc_hello_url.trim();
    if !typed.is_empty() {
        urls.push(typed.to_string());
    }
    for url in &info.hello_urls {
        if !urls.contains(url) {
            urls.push(url.clone());
        }
    }
    urls
}

/// Where to broadcast: the whole LAN, the explicit broadcast address of each of the PC's
/// networks, and the /24 of every known PC address (for a PC that did not send broadcasts).
pub fn broadcast_targets(addresses: &[String], broadcasts: &[String]) -> Vec<SocketAddr> {
    let mut hosts = vec![Ipv4Addr::BROADCAST];
    for text in broadcasts {
        if let Ok(ip) = text.trim().parse::<Ipv4Addr>()
            && !hosts.contains(&ip)
        {
            hosts.push(ip);
        }
    }
    for text in addresses {
        if let Ok(ip) = text.trim().parse::<Ipv4Addr>() {
            let [a, b, c, _] = ip.octets();
            let directed = Ipv4Addr::new(a, b, c, 255);
            if !hosts.contains(&directed) {
                hosts.push(directed);
            }
        }
    }
    hosts
        .into_iter()
        .flat_map(|h| WOL_PORTS.map(|p| SocketAddr::from((h, p))))
        .collect()
}

#[derive(Debug, PartialEq, Eq)]
pub enum WakeError {
    NotConfigured,
    Send(String),
}

/// Sends the magic packet for every known network card to every target. Returns how many
/// packets went out.
pub async fn wake(plan: &WakePlan) -> Result<usize, WakeError> {
    if plan.macs.is_empty() {
        return Err(WakeError::NotConfigured);
    }
    let socket = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0))
        .await
        .map_err(|e| WakeError::Send(e.to_string()))?;
    socket
        .set_broadcast(true)
        .map_err(|e| WakeError::Send(e.to_string()))?;
    let mut sent = 0;
    for mac in &plan.macs {
        let packet = magic_packet(*mac);
        for target in broadcast_targets(&plan.addresses, &plan.broadcasts) {
            if socket.send_to(&packet, target).await.is_ok() {
                sent += 1;
            }
        }
    }
    if sent == 0 {
        return Err(WakeError::Send("no broadcast could be sent".into()));
    }
    Ok(sent)
}

/// `scheme://host[:port]/path` taken apart.
#[derive(Debug, PartialEq, Eq)]
pub struct Target {
    pub tls: bool,
    pub host: String,
    pub port: u16,
    pub path: String,
}

pub fn parse_url(url: &str) -> Option<Target> {
    let (tls, rest) = if let Some(r) = url.strip_prefix("https://") {
        (true, r)
    } else {
        (false, url.strip_prefix("http://")?)
    };
    let (authority, path) = match rest.find('/') {
        Some(i) => (&rest[..i], &rest[i..]),
        None => (rest, "/"),
    };
    let (host, port) = match authority.rsplit_once(':') {
        Some((h, p)) => (h, p.parse().ok()?),
        None => (authority, if tls { 443 } else { 80 }),
    };
    if host.is_empty() || host.contains(['@', ' ']) {
        return None;
    }
    Some(Target {
        tls,
        host: host.to_string(),
        port,
        path: path.to_string(),
    })
}

/// Accepts any certificate: the PC's hello is public, and only whether it answers matters here.
#[derive(Debug)]
struct AcceptAny(Arc<rustls::crypto::CryptoProvider>);

impl ServerCertVerifier for AcceptAny {
    fn verify_server_cert(
        &self,
        _: &CertificateDer<'_>,
        _: &[CertificateDer<'_>],
        _: &ServerName<'_>,
        _: &[u8],
        _: UnixTime,
    ) -> Result<rustls::client::danger::ServerCertVerified, rustls::Error> {
        Ok(rustls::client::danger::ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &self.0.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &self.0.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.0.signature_verification_algorithms.supported_schemes()
    }
}

/// True when any of the URLs answers 2xx (all are asked at once). No URL means asleep.
pub async fn probe_any(urls: &[String]) -> bool {
    let mut set = tokio::task::JoinSet::new();
    for url in urls {
        let url = url.clone();
        set.spawn(async move { probe(&url).await });
    }
    while let Some(done) = set.join_next().await {
        if done.unwrap_or(false) {
            return true;
        }
    }
    false
}

/// True when `GET <url>` answers with a 2xx status. Any failure or timeout means asleep.
pub async fn probe(url: &str) -> bool {
    let Some(target) = parse_url(url) else {
        return false;
    };
    tokio::time::timeout(PROBE_TIMEOUT, fetch_ok(&target))
        .await
        .unwrap_or(false)
}

async fn fetch_ok(target: &Target) -> bool {
    let Ok(tcp) = TcpStream::connect((target.host.as_str(), target.port)).await else {
        return false;
    };
    let request = format!(
        "GET {} HTTP/1.1\r\nHost: {}\r\nConnection: close\r\nAccept: application/json\r\n\r\n",
        target.path, target.host
    );
    if target.tls {
        let provider = Arc::new(rustls::crypto::ring::default_provider());
        let Ok(builder) = rustls::ClientConfig::builder_with_provider(provider.clone())
            .with_safe_default_protocol_versions()
        else {
            return false;
        };
        let config = builder
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(AcceptAny(provider)))
            .with_no_client_auth();
        let Ok(name) = ServerName::try_from(target.host.clone()) else {
            return false;
        };
        let connector = tokio_rustls::TlsConnector::from(Arc::new(config));
        let Ok(stream) = connector.connect(name, tcp).await else {
            return false;
        };
        read_status(stream, &request).await
    } else {
        read_status(tcp, &request).await
    }
}

async fn read_status<S: AsyncReadExt + AsyncWriteExt + Unpin>(
    mut stream: S,
    request: &str,
) -> bool {
    if stream.write_all(request.as_bytes()).await.is_err() {
        return false;
    }
    let mut head = [0u8; 12];
    if stream.read_exact(&mut head).await.is_err() {
        return false;
    }
    // "HTTP/1.1 200"
    head.starts_with(b"HTTP/1.") && head[9] == b'2'
}

/// What the PC status route answers, cached for a few seconds.
#[derive(Default)]
pub struct PcStatus {
    last: Mutex<Option<(Instant, bool, DateTime<Utc>)>>,
    last_wake: Mutex<Option<Instant>>,
}

impl PcStatus {
    pub fn cached(&self) -> Option<(bool, DateTime<Utc>)> {
        let last = self.last.lock().unwrap_or_else(|e| e.into_inner());
        last.filter(|(at, _, _)| at.elapsed() < STATUS_CACHE)
            .map(|(_, awake, checked)| (awake, checked))
    }

    pub fn store(&self, awake: bool) -> (bool, DateTime<Utc>) {
        let checked = Utc::now();
        *self.last.lock().unwrap_or_else(|e| e.into_inner()) =
            Some((Instant::now(), awake, checked));
        (awake, checked)
    }

    /// Whether a wake request may go out now (not within `WAKE_GAP` of the last one).
    pub fn may_wake(&self) -> bool {
        let mut last = self.last_wake.lock().unwrap_or_else(|e| e.into_inner());
        if last.is_some_and(|at| at.elapsed() < WAKE_GAP) {
            return false;
        }
        *last = Some(Instant::now());
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_magic_packet_is_six_ff_then_the_mac_sixteen_times() {
        let p = magic_packet([1, 2, 3, 4, 5, 6]);
        assert_eq!(p.len(), 102);
        assert!(p[..6].iter().all(|b| *b == 0xFF));
        assert!(p[6..].chunks(6).all(|c| c == [1, 2, 3, 4, 5, 6]));
    }

    #[test]
    fn broadcasts_cover_the_lan_and_each_pc_subnet_once() {
        let t = broadcast_targets(
            &[
                "192.168.1.50".into(),
                "192.168.1.14".into(),
                "100.64.0.10".into(),
                "not an address".into(),
            ],
            &[],
        );
        let hosts: Vec<String> = t.iter().map(|a| a.ip().to_string()).collect();
        assert!(hosts.contains(&"255.255.255.255".to_string()));
        assert!(hosts.contains(&"192.168.1.255".to_string()));
        assert!(hosts.contains(&"100.64.0.255".to_string()));
        assert_eq!(t.len(), 3 * WOL_PORTS.len());
    }

    #[test]
    fn explicit_broadcasts_are_added_once_beside_the_derived_ones() {
        let t = broadcast_targets(
            &["192.168.1.50".into()],
            &["192.168.1.255".into(), "10.1.255.255".into(), "bad".into()],
        );
        let hosts: Vec<String> = t.iter().map(|a| a.ip().to_string()).collect();
        assert_eq!(
            hosts.iter().filter(|h| *h == "192.168.1.255").count(),
            WOL_PORTS.len(),
            "the derived /24 and the explicit one are the same address"
        );
        assert!(hosts.contains(&"10.1.255.255".to_string()));
        assert_eq!(t.len(), 3 * WOL_PORTS.len());
    }

    #[test]
    fn the_wake_plan_merges_hub_json_with_the_hand_over_and_drops_duplicates() {
        let config = HubConfig {
            pc_mac: "aa:bb:cc:dd:ee:01".into(),
            pc_addresses: vec!["192.168.1.50".into()],
            pc_hello_url: "http://typed/hello".into(),
            ..HubConfig::default()
        };
        let info = PcInfo {
            macs: vec!["AA:BB:CC:DD:EE:01".into(), "AA:BB:CC:DD:EE:02".into()],
            addresses: vec!["192.168.1.50".into(), "192.168.1.14".into()],
            broadcasts: vec!["192.168.1.255".into()],
            hello_urls: vec!["http://typed/hello".into(), "http://pc/hello".into()],
        };
        let plan = wake_plan(&config, &info);
        assert_eq!(
            plan.macs,
            vec![
                [0xaa, 0xbb, 0xcc, 0xdd, 0xee, 1],
                [0xaa, 0xbb, 0xcc, 0xdd, 0xee, 2]
            ]
        );
        assert_eq!(plan.addresses, ["192.168.1.50", "192.168.1.14"]);
        assert_eq!(plan.broadcasts, ["192.168.1.255"]);
        assert_eq!(
            hello_urls(&config, &info),
            ["http://typed/hello", "http://pc/hello"]
        );
    }

    #[test]
    fn with_nothing_known_a_wake_is_not_configured_and_the_pc_is_asleep() {
        let plan = wake_plan(&HubConfig::default(), &PcInfo::default());
        assert_eq!(plan, WakePlan::default());
        assert!(hello_urls(&HubConfig::default(), &PcInfo::default()).is_empty());
    }

    #[tokio::test]
    async fn wake_without_a_card_address_says_not_configured() {
        assert_eq!(
            wake(&WakePlan::default()).await,
            Err(WakeError::NotConfigured)
        );
    }

    #[tokio::test]
    async fn the_pc_is_up_when_any_one_url_answers() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let (mut s, _) = listener.accept().await.unwrap();
            let mut buf = [0u8; 256];
            let _ = s.read(&mut buf).await;
            let _ = s
                .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}")
                .await;
        });
        let dead = "http://127.0.0.1:1/hello".to_string();
        let live = format!("http://127.0.0.1:{port}/hello");
        assert!(probe_any(&[dead.clone(), live]).await);
        assert!(!probe_any(&[dead]).await);
        assert!(!probe_any(&[]).await);
    }

    #[test]
    fn urls_are_taken_apart() {
        assert_eq!(
            parse_url("http://100.64.0.10:47110/api/v1/hello"),
            Some(Target {
                tls: false,
                host: "100.64.0.10".into(),
                port: 47110,
                path: "/api/v1/hello".into()
            })
        );
        assert_eq!(
            parse_url("https://pc").map(|t| (t.port, t.path)),
            Some((443, "/".into()))
        );
        assert_eq!(parse_url("ftp://pc/"), None);
        assert_eq!(parse_url("http://:80/"), None);
        assert_eq!(parse_url("http://a@b/"), None);
    }

    #[tokio::test]
    async fn a_pc_that_answers_is_awake_and_a_closed_port_is_asleep() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let (mut s, _) = listener.accept().await.unwrap();
            let mut buf = [0u8; 256];
            let _ = s.read(&mut buf).await;
            let _ = s
                .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}")
                .await;
        });
        assert!(probe(&format!("http://127.0.0.1:{port}/api/v1/hello")).await);
        // The listener is gone now: nothing answers.
        assert!(!probe(&format!("http://127.0.0.1:{port}/api/v1/hello")).await);
        assert!(!probe("").await);
    }

    #[test]
    fn wake_requests_are_spaced_out() {
        let s = PcStatus::default();
        assert!(s.may_wake());
        assert!(!s.may_wake());
    }

    #[test]
    fn a_status_is_cached() {
        let s = PcStatus::default();
        assert!(s.cached().is_none());
        s.store(true);
        assert_eq!(s.cached().map(|c| c.0), Some(true));
    }
}
