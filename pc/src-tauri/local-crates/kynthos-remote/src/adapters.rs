//! The PC's network adapters as Windows reports them (`GetAdaptersAddresses`), and the
//! endpoints a phone or TV may use to reach this PC (`docs/connection-core-spec.md`, section 2).
//!
//! Reading is separate from deciding: `read_adapters` talks to Windows, `classify` is a pure
//! function over what was read, so the role rules are tested with fixtures.

use crate::network::{is_lan_address, is_tailscale, is_virtual_name};
use serde::Serialize;
use std::net::Ipv4Addr;
use std::sync::{Arc, Mutex};

/// Interface types that never carry an endpoint (IANA ifType numbers).
const IF_TYPE_PPP: u32 = 23;
const IF_TYPE_LOOPBACK: u32 = 24;
/// What Windows reports for virtual adapters such as Tailscale's (`IF_TYPE_PROP_VIRTUAL`).
const IF_TYPE_PROP_VIRTUAL: u32 = 53;
const IF_TYPE_TUNNEL: u32 = 131;

/// What Windows says about a network (the Private / Public choice in Settings).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum NetworkCategory {
    Public,
    Private,
    DomainAuthenticated,
}

impl NetworkCategory {
    /// Private and domain networks are trusted enough to serve the home-network API on.
    pub fn is_trusted(self) -> bool {
        self != NetworkCategory::Public
    }
}

/// What the PC's address is good for. The derived order is the order endpoints are listed in.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Role {
    /// A physical adapter with a default gateway: the home network.
    Home,
    /// Windows Mobile Hotspot: phones that join this PC's own Wi-Fi.
    Hotspot,
    /// The Tailscale adapter.
    Tailscale,
    /// A physical adapter with a private address and no gateway (a cable to another PC).
    Link,
}

impl Role {
    pub fn as_str(self) -> &'static str {
        match self {
            Role::Home => "home",
            Role::Hotspot => "hotspot",
            Role::Tailscale => "tailscale",
            Role::Link => "link",
        }
    }

    /// Whether the listener on this address uses TLS (everything but Tailscale).
    pub fn is_tls(self) -> bool {
        self != Role::Tailscale
    }
}

/// One adapter as read from Windows.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Adapter {
    pub name: String,
    pub description: String,
    /// The adapter GUID (`GetAdaptersAddresses` `AdapterName`), lowercase without braces.
    pub guid: String,
    /// `AA:BB:CC:DD:EE:FF`, empty when the adapter has none.
    pub mac: String,
    /// Operational status is "up".
    pub up: bool,
    pub if_type: u32,
    /// IPv4 addresses with their prefix length.
    pub addrs: Vec<(Ipv4Addr, u8)>,
    /// Has an IPv4 default gateway.
    pub has_gateway: bool,
    /// The Windows network category of the network this adapter is on; `None` when it could not
    /// be read (treated as not trusted).
    pub category: Option<NetworkCategory>,
    /// Identifies this adapter instance: it changes when Windows deletes and recreates the adapter
    /// (the Mobile Hotspot does this), even though the name and address stay the same. 0 = unknown.
    pub iface_id: u64,
}

/// An address a device might use to reach this PC.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Endpoint {
    pub ip: Ipv4Addr,
    pub prefix: u8,
    pub role: Role,
    /// The adapter's friendly name.
    pub adapter: String,
    pub mac: String,
    pub category: Option<NetworkCategory>,
    /// The adapter instance (see `Adapter::iface_id`); a listener bound before it changed is dead.
    pub iface_id: u64,
    /// Whether a listener may run on this address and devices may be told about it: hotspot
    /// and Tailscale always, home only on a Private or domain network, link never.
    pub served: bool,
}

/// A home network that is not served, so the UI can explain why.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct IgnoredNetwork {
    pub adapter: String,
    /// `public` (Windows calls it a public network) or `unknown` (the category could not be read).
    pub reason: &'static str,
}

/// The home endpoints that are listed but not served, one per adapter.
pub fn ignored_networks(endpoints: &[Endpoint]) -> Vec<IgnoredNetwork> {
    let mut out: Vec<IgnoredNetwork> = Vec::new();
    for e in endpoints
        .iter()
        .filter(|e| e.role == Role::Home && !e.served)
    {
        if out.iter().all(|i| i.adapter != e.adapter) {
            out.push(IgnoredNetwork {
                adapter: e.adapter.clone(),
                reason: if e.category.is_some() {
                    "public"
                } else {
                    "unknown"
                },
            });
        }
    }
    out
}

fn mentions_tailscale(a: &Adapter) -> bool {
    a.name.to_ascii_lowercase().starts_with("tailscale")
        || (a.description.to_ascii_lowercase().contains("tailscale")
            && matches!(a.if_type, IF_TYPE_PROP_VIRTUAL | IF_TYPE_TUNNEL))
}

/// The Wi-Fi Direct virtual adapter that Windows Mobile Hotspot runs on.
fn is_hotspot_adapter(a: &Adapter) -> bool {
    let d = a.description.to_ascii_lowercase();
    d.contains("wi-fi direct virtual") || d.contains("hosted network virtual")
}

fn is_virtual(a: &Adapter) -> bool {
    is_virtual_name(&a.name) || is_virtual_name(&a.description)
}

/// The role of one address of one adapter, `None` when it is not offered.
///
/// A hotspot is only the Wi-Fi Direct virtual adapter Windows Mobile Hotspot runs on. The fixed
/// address 192.168.137.1 alone proves nothing: Windows also gives it to a wired adapter when its
/// internet is shared to another PC (ICS), and that is a cable to a PC, not a network phones join,
/// so such an adapter falls through to `link` (no gateway).
fn role_of(a: &Adapter, ip: Ipv4Addr) -> Option<Role> {
    if ip.is_loopback() || ip.is_link_local() || ip.is_unspecified() {
        return None;
    }
    // The hotspot check comes first: its adapter is "virtual" by name but must be listed.
    if is_lan_address(&ip) && is_hotspot_adapter(a) {
        return Some(Role::Hotspot);
    }
    if mentions_tailscale(a) {
        return is_tailscale(&ip).then_some(Role::Tailscale);
    }
    if is_virtual(a) || !is_lan_address(&ip) {
        return None;
    }
    Some(if a.has_gateway {
        Role::Home
    } else {
        Role::Link
    })
}

/// Whether the address is served (a listener runs on it and devices are told about it).
fn is_served(role: Role, category: Option<NetworkCategory>) -> bool {
    match role {
        Role::Tailscale | Role::Hotspot => true,
        Role::Home => category.is_some_and(NetworkCategory::is_trusted),
        Role::Link => false,
    }
}

/// Maps adapters to endpoints: home, hotspot, tailscale, link (in that order, then by address).
/// An address found on two adapters is listed once, under the best role (then the adapter name),
/// so the answer does not depend on the order Windows listed the adapters in.
pub fn classify(adapters: &[Adapter]) -> Vec<Endpoint> {
    let mut all: Vec<Endpoint> = Vec::new();
    for a in adapters {
        let skip_type = match a.if_type {
            IF_TYPE_LOOPBACK | IF_TYPE_PPP => true,
            IF_TYPE_TUNNEL => !mentions_tailscale(a),
            _ => false,
        };
        if !a.up || skip_type {
            continue;
        }
        for &(ip, prefix) in &a.addrs {
            let Some(role) = role_of(a, ip) else {
                continue;
            };
            all.push(Endpoint {
                ip,
                prefix,
                role,
                adapter: a.name.clone(),
                mac: a.mac.clone(),
                category: a.category,
                iface_id: a.iface_id,
                served: is_served(role, a.category),
            });
        }
    }
    // One entry per address: the best role wins, then the adapter name and MAC.
    all.sort_by(|x, y| (x.ip, x.role, &x.adapter, &x.mac).cmp(&(y.ip, y.role, &y.adapter, &y.mac)));
    all.dedup_by_key(|e| e.ip);
    all.sort_by_key(|e| (e.role, e.ip));
    all
}

/// The subnet mask for a prefix length.
pub fn mask_of(prefix: u8) -> Ipv4Addr {
    let bits = u32::MAX
        .checked_shl(32 - u32::from(prefix.min(32)))
        .unwrap_or(0);
    Ipv4Addr::from(bits)
}

/// The directed broadcast address of `ip/prefix`.
pub fn broadcast_of(ip: Ipv4Addr, prefix: u8) -> Ipv4Addr {
    let mask = u32::from(mask_of(prefix));
    Ipv4Addr::from(u32::from(ip) | !mask)
}

/// Reads and classifies the adapters now. `Err` is a plain reason the table could not be read.
pub fn current_endpoints() -> Result<Vec<Endpoint>, String> {
    read_adapters().map(|list| classify(&list))
}

static SNAPSHOT: Mutex<Option<Arc<Vec<Endpoint>>>> = Mutex::new(None);

/// Reads the adapters and stores the result as the one snapshot everything else uses. On a failed
/// read the last good snapshot stays (an unreadable table says nothing about the network) and the
/// error is returned so the caller can log it once.
pub fn refresh_snapshot() -> Result<Arc<Vec<Endpoint>>, String> {
    let found = Arc::new(current_endpoints()?);
    *SNAPSHOT.lock().unwrap_or_else(|e| e.into_inner()) = Some(found.clone());
    Ok(found)
}

/// The latest snapshot. The first call before any refresh reads the adapters once; if that fails
/// and there is nothing stored, the list is empty (and a warning is logged).
pub fn snapshot() -> Arc<Vec<Endpoint>> {
    let stored = SNAPSHOT.lock().unwrap_or_else(|e| e.into_inner()).clone();
    if let Some(found) = stored {
        return found;
    }
    refresh_snapshot().unwrap_or_else(|e| {
        tracing::warn!("could not read the network adapters: {e}");
        Arc::new(Vec::new())
    })
}

#[cfg(windows)]
pub fn read_adapters() -> Result<Vec<Adapter>, String> {
    use windows::Win32::NetworkManagement::IpHelper::{
        GAA_FLAG_INCLUDE_GATEWAYS, GAA_FLAG_SKIP_ANYCAST, GAA_FLAG_SKIP_DNS_SERVER,
        GAA_FLAG_SKIP_MULTICAST, GetAdaptersAddresses, IP_ADAPTER_ADDRESSES_LH,
    };
    const AF_INET: u32 = 2;
    const ERROR_BUFFER_OVERFLOW: u32 = 111;
    let flags = GAA_FLAG_INCLUDE_GATEWAYS
        | GAA_FLAG_SKIP_ANYCAST
        | GAA_FLAG_SKIP_MULTICAST
        | GAA_FLAG_SKIP_DNS_SERVER;
    let mut size: u32 = 16 * 1024;
    for _ in 0..4 {
        // u64 elements keep the buffer 8-byte aligned, as the adapter structs need.
        let mut buf = vec![0u64; (size as usize).div_ceil(8)];
        let head = buf.as_mut_ptr().cast::<IP_ADAPTER_ADDRESSES_LH>();
        // SAFETY: `buf` is at least `size` bytes, aligned, and outlives the call; `size` is a
        // valid in/out length.
        let code = unsafe { GetAdaptersAddresses(AF_INET, flags, None, Some(head), &mut size) };
        match code {
            0 => {
                // SAFETY: on success `buf` holds a valid linked list of adapters that stays alive
                // (and unmodified) while `walk` reads it.
                let mut list = unsafe { walk(head) };
                apply_categories(&mut list);
                return Ok(list);
            }
            ERROR_BUFFER_OVERFLOW => continue,
            other => return Err(format!("GetAdaptersAddresses failed with code {other}")),
        }
    }
    Err("GetAdaptersAddresses kept asking for a bigger buffer".to_string())
}

/// Copies the adapter list into owned values.
///
/// # Safety
/// `head` must point at a valid `GetAdaptersAddresses` result that outlives this call.
#[cfg(windows)]
unsafe fn walk(
    head: *const windows::Win32::NetworkManagement::IpHelper::IP_ADAPTER_ADDRESSES_LH,
) -> Vec<Adapter> {
    let mut out = Vec::new();
    let mut cur = head;
    while !cur.is_null() {
        // SAFETY: `cur` is non-null and part of the valid list.
        let a = unsafe { &*cur };
        let mut addrs = Vec::new();
        let mut u = a.FirstUnicastAddress;
        while !u.is_null() {
            // SAFETY: `u` is non-null and part of the valid list.
            let ua = unsafe { &*u };
            // SAFETY: the sockaddr belongs to the same buffer.
            if let Some(ip) = unsafe { sockaddr_v4(ua.Address.lpSockaddr) } {
                addrs.push((ip, ua.OnLinkPrefixLength));
            }
            u = ua.Next;
        }
        let mut has_gateway = false;
        let mut g = a.FirstGatewayAddress;
        while !g.is_null() {
            // SAFETY: `g` is non-null and part of the valid list.
            let ga = unsafe { &*g };
            // SAFETY: the sockaddr belongs to the same buffer.
            if let Some(ip) = unsafe { sockaddr_v4(ga.Address.lpSockaddr) }
                && !ip.is_unspecified()
            {
                has_gateway = true;
            }
            g = ga.Next;
        }
        let len = (a.PhysicalAddressLength as usize).min(a.PhysicalAddress.len());
        let mac = a.PhysicalAddress[..len]
            .iter()
            .map(|b| format!("{b:02X}"))
            .collect::<Vec<_>>()
            .join(":");
        out.push(Adapter {
            // SAFETY: both strings are NUL-terminated and live in the same buffer.
            name: unsafe { wide(a.FriendlyName.0) },
            description: unsafe { wide(a.Description.0) },
            // SAFETY: `AdapterName` is a NUL-terminated ANSI string in the same buffer.
            guid: unsafe { ansi(a.AdapterName.0) }
                .trim_matches(|c| c == '{' || c == '}')
                .to_ascii_lowercase(),
            mac,
            up: a.OperStatus.0 == 1,
            if_type: a.IfType,
            addrs,
            has_gateway,
            category: None,
            // SAFETY: both union views are plain integers, valid for a successful read.
            iface_id: unsafe { a.Luid.Value ^ (u64::from(a.Anonymous1.Anonymous.IfIndex) << 48) },
        });
        cur = a.Next;
    }
    out
}

/// The IPv4 address in a `SOCKADDR`, `None` for other families or a null pointer.
#[cfg(windows)]
unsafe fn sockaddr_v4(
    sa: *const windows::Win32::Networking::WinSock::SOCKADDR,
) -> Option<Ipv4Addr> {
    use windows::Win32::Networking::WinSock::SOCKADDR_IN;
    if sa.is_null() {
        return None;
    }
    // SAFETY: non-null sockaddr from the adapter list; the family field is read first.
    if unsafe { (*sa).sa_family.0 } != 2 {
        return None;
    }
    // SAFETY: family AF_INET means the memory is a SOCKADDR_IN.
    let sin = unsafe { &*sa.cast::<SOCKADDR_IN>() };
    // SAFETY: reading the address union as its 32-bit form is always valid.
    let raw = unsafe { sin.sin_addr.S_un.S_addr };
    Some(Ipv4Addr::from(raw.to_ne_bytes()))
}

/// A NUL-terminated UTF-16 string; empty for null.
#[cfg(windows)]
unsafe fn wide(p: *mut u16) -> String {
    if p.is_null() {
        return String::new();
    }
    // SAFETY: caller guarantees NUL termination.
    let len = (0..).take_while(|&i| unsafe { *p.add(i) } != 0).count();
    // SAFETY: `len` units were just read from valid memory.
    String::from_utf16_lossy(unsafe { std::slice::from_raw_parts(p, len) })
}

/// A NUL-terminated single-byte string; empty for null.
#[cfg(windows)]
unsafe fn ansi(p: *mut u8) -> String {
    if p.is_null() {
        return String::new();
    }
    // SAFETY: caller guarantees NUL termination.
    unsafe { std::ffi::CStr::from_ptr(p.cast()) }
        .to_string_lossy()
        .into_owned()
}

/// Fills in each adapter's network category from the Network List Manager, matched by adapter
/// GUID. When it cannot be read every category stays `None` (not trusted); that is logged once.
#[cfg(windows)]
fn apply_categories(list: &mut [Adapter]) {
    use std::sync::atomic::{AtomicBool, Ordering};
    static LOGGED: AtomicBool = AtomicBool::new(false);
    match read_categories() {
        Ok(map) => {
            LOGGED.store(false, Ordering::Relaxed);
            for a in list.iter_mut() {
                a.category = map.iter().find(|(g, _)| *g == a.guid).map(|(_, c)| *c);
            }
        }
        Err(e) => {
            if !LOGGED.swap(true, Ordering::Relaxed) {
                tracing::warn!(
                    "could not read the Windows network categories ({e}): home networks are not \
                     served until they can be read"
                );
            }
        }
    }
}

/// `(adapter guid, category)` for every network connection Windows knows.
#[cfg(windows)]
fn read_categories() -> Result<Vec<(String, NetworkCategory)>, String> {
    use windows::Win32::Networking::NetworkListManager::{
        INetworkListManager, NLM_NETWORK_CATEGORY_DOMAIN_AUTHENTICATED,
        NLM_NETWORK_CATEGORY_PRIVATE, NLM_NETWORK_CATEGORY_PUBLIC, NetworkListManager,
    };
    use windows::Win32::System::Com::{
        CLSCTX_ALL, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx,
    };
    let mut out = Vec::new();
    // SAFETY: plain COM calls on this thread; the interfaces are released when they drop.
    // `CoInitializeEx` may report that COM is already set up here, which is fine.
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        let manager: INetworkListManager =
            CoCreateInstance(&NetworkListManager, None, CLSCTX_ALL).map_err(|e| e.to_string())?;
        let connections = manager.GetNetworkConnections().map_err(|e| e.to_string())?;
        loop {
            let mut slot = [None];
            let mut fetched = 0u32;
            connections
                .Next(&mut slot, Some(&mut fetched))
                .map_err(|e| e.to_string())?;
            let Some(connection) = slot[0].take() else {
                break;
            };
            let (Ok(id), Ok(network)) = (connection.GetAdapterId(), connection.GetNetwork()) else {
                continue;
            };
            let Ok(raw) = network.GetCategory() else {
                continue;
            };
            let category = match raw {
                NLM_NETWORK_CATEGORY_PRIVATE => NetworkCategory::Private,
                NLM_NETWORK_CATEGORY_DOMAIN_AUTHENTICATED => NetworkCategory::DomainAuthenticated,
                NLM_NETWORK_CATEGORY_PUBLIC => NetworkCategory::Public,
                _ => continue,
            };
            let guid = format!(
                "{:08x}-{:04x}-{:04x}-{:02x}{:02x}-{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}",
                id.data1,
                id.data2,
                id.data3,
                id.data4[0],
                id.data4[1],
                id.data4[2],
                id.data4[3],
                id.data4[4],
                id.data4[5],
                id.data4[6],
                id.data4[7]
            );
            out.push((guid, category));
        }
    }
    Ok(out)
}

/// Fallback for other systems (development): no gateway information, so every private
/// address counts as `home`.
#[cfg(not(windows))]
pub fn read_adapters() -> Result<Vec<Adapter>, String> {
    let list = if_addrs::get_if_addrs().map_err(|e| e.to_string())?;
    let mut out: Vec<Adapter> = Vec::new();
    for iface in list {
        let if_addrs::IfAddr::V4(v4) = &iface.addr else {
            continue;
        };
        let prefix = u32::from(v4.netmask).count_ones() as u8;
        match out.iter_mut().find(|a| a.name == iface.name) {
            Some(a) => a.addrs.push((v4.ip, prefix)),
            None => out.push(Adapter {
                name: iface.name.clone(),
                description: String::new(),
                guid: String::new(),
                mac: String::new(),
                up: true,
                if_type: 6,
                addrs: vec![(v4.ip, prefix)],
                has_gateway: true,
                category: Some(NetworkCategory::Private),
                iface_id: 0,
            }),
        }
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn adapter(
        name: &str,
        description: &str,
        addrs: &[([u8; 4], u8)],
        has_gateway: bool,
    ) -> Adapter {
        Adapter {
            name: name.into(),
            description: description.into(),
            guid: String::new(),
            mac: "AA:BB:CC:00:00:01".into(),
            up: true,
            if_type: 6,
            addrs: addrs
                .iter()
                .map(|(ip, p)| (Ipv4Addr::from(*ip), *p))
                .collect(),
            has_gateway,
            category: Some(NetworkCategory::Private),
            iface_id: 0,
        }
    }

    fn with_category(mut a: Adapter, category: Option<NetworkCategory>) -> Adapter {
        a.category = category;
        a
    }

    /// The real machine this was written against.
    fn fixture() -> Vec<Adapter> {
        vec![
            with_category(
                adapter(
                    "Ethernet",
                    "Realtek Gaming 2.5GbE Family Controller",
                    &[([10, 10, 10, 1], 24)],
                    false,
                ),
                Some(NetworkCategory::Public),
            ),
            adapter(
                "Wi-Fi",
                "MediaTek Wi-Fi 7 MT7902 160MHz Wireless LAN Card",
                &[([192, 168, 1, 101], 24)],
                true,
            ),
            with_category(
                adapter(
                    "Local Area Connection* 10",
                    "Microsoft Wi-Fi Direct Virtual Adapter #2",
                    &[([192, 168, 137, 1], 24)],
                    false,
                ),
                Some(NetworkCategory::Public),
            ),
            adapter(
                "Tailscale",
                "Tailscale Tunnel",
                &[([100, 64, 0, 20], 32)],
                false,
            ),
        ]
    }

    fn summary(list: &[Endpoint]) -> Vec<(String, u8, &'static str)> {
        list.iter()
            .map(|e| (e.ip.to_string(), e.prefix, e.role.as_str()))
            .collect()
    }

    #[test]
    fn the_real_machine_gives_home_hotspot_tailscale_then_link() {
        assert_eq!(
            summary(&classify(&fixture())),
            vec![
                ("192.168.1.101".into(), 24, "home"),
                ("192.168.137.1".into(), 24, "hotspot"),
                ("100.64.0.20".into(), 32, "tailscale"),
                ("10.10.10.1".into(), 24, "link"),
            ]
        );
    }

    #[test]
    fn vpn_hyper_v_wsl_and_docker_are_never_listed() {
        let mut list = fixture();
        list.extend([
            adapter(
                "vEthernet (Default Switch)",
                "Hyper-V Virtual Ethernet Adapter",
                &[([172, 20, 0, 1], 20)],
                true,
            ),
            adapter(
                "vEthernet (WSL)",
                "Hyper-V Virtual Ethernet Adapter #2",
                &[([172, 27, 16, 1], 20)],
                false,
            ),
            adapter(
                "Ethernet 3",
                "NordLynx Tunnel",
                &[([10, 5, 0, 2], 24)],
                true,
            ),
            adapter(
                "Ethernet 4",
                "Cisco AnyConnect Secure Mobility Client Virtual Miniport",
                &[([10, 9, 0, 2], 24)],
                true,
            ),
            adapter("docker0", "Docker bridge", &[([172, 17, 0, 1], 16)], true),
            adapter(
                "VirtualBox Host-Only Network",
                "VirtualBox Host-Only Ethernet Adapter",
                &[([192, 168, 56, 1], 24)],
                false,
            ),
        ]);
        assert_eq!(classify(&list), classify(&fixture()));
    }

    #[test]
    fn a_hyper_v_adapter_on_the_hotspot_address_is_not_a_hotspot() {
        let list = [adapter(
            "vEthernet (Default Switch)",
            "Hyper-V Virtual Ethernet Adapter",
            &[([192, 168, 137, 1], 24)],
            false,
        )];
        assert!(classify(&list).is_empty());
    }

    #[test]
    fn the_hotspot_address_on_a_wired_adapter_is_a_link_not_a_hotspot() {
        // Windows gives 192.168.137.1 to a wired adapter whose internet is shared (ICS): a cable
        // to another PC. Only the Wi-Fi Direct virtual adapter is a hotspot.
        for name in ["Local Area Connection* 3", "Ethernet 2"] {
            let list = [adapter(
                name,
                "Some Wireless Adapter",
                &[([192, 168, 137, 1], 24)],
                false,
            )];
            assert_eq!(summary(&classify(&list))[0].2, "link", "{name}");
            assert!(!classify(&list)[0].served);
        }
    }

    #[test]
    fn a_public_home_network_is_listed_but_not_served_and_is_reported_as_ignored() {
        let list = [with_category(
            adapter("Wi-Fi", "MediaTek", &[([192, 168, 1, 101], 24)], true),
            Some(NetworkCategory::Public),
        )];
        let found = classify(&list);
        assert_eq!(found.len(), 1);
        assert!(!found[0].served);
        assert_eq!(
            ignored_networks(&found),
            vec![IgnoredNetwork {
                adapter: "Wi-Fi".into(),
                reason: "public"
            }]
        );
        assert_eq!(
            serde_json::to_value(ignored_networks(&found)).unwrap(),
            serde_json::json!([{"adapter": "Wi-Fi", "reason": "public"}])
        );
    }

    #[test]
    fn private_and_domain_home_networks_are_served_and_an_unreadable_one_is_not() {
        for (cat, served) in [
            (Some(NetworkCategory::Private), true),
            (Some(NetworkCategory::DomainAuthenticated), true),
            (Some(NetworkCategory::Public), false),
            (None, false),
        ] {
            let list = [with_category(
                adapter("Wi-Fi", "MediaTek", &[([192, 168, 1, 101], 24)], true),
                cat,
            )];
            assert_eq!(classify(&list)[0].served, served, "{cat:?}");
        }
        let unknown = classify(&[with_category(
            adapter("Wi-Fi", "MediaTek", &[([192, 168, 1, 101], 24)], true),
            None,
        )]);
        assert_eq!(ignored_networks(&unknown)[0].reason, "unknown");
    }

    #[test]
    fn the_hotspot_is_served_on_a_public_network_and_a_link_never_is() {
        let found = classify(&fixture());
        let by_role = |r: Role| found.iter().find(|e| e.role == r).unwrap();
        assert_eq!(
            by_role(Role::Hotspot).category,
            Some(NetworkCategory::Public)
        );
        assert!(by_role(Role::Hotspot).served);
        assert!(by_role(Role::Home).served);
        assert!(by_role(Role::Tailscale).served);
        assert!(!by_role(Role::Link).served);
        assert!(
            ignored_networks(&found).is_empty(),
            "link and hotspot are not 'ignored'"
        );
        // A link on a Private network is still not served.
        let private_link = classify(&[with_category(
            adapter("Ethernet", "Realtek", &[([10, 10, 10, 1], 24)], false),
            Some(NetworkCategory::Private),
        )]);
        assert!(!private_link[0].served);
    }

    #[test]
    fn tailscale_is_found_by_name_or_by_description_on_a_virtual_adapter() {
        let by_name = adapter("Tailscale", "", &[([100, 80, 1, 2], 32)], false);
        assert_eq!(summary(&classify(&[by_name]))[0].2, "tailscale");
        for if_type in [IF_TYPE_PROP_VIRTUAL, IF_TYPE_TUNNEL] {
            let mut a = adapter(
                "Ethernet 5",
                "Tailscale Tunnel",
                &[([100, 80, 1, 2], 32)],
                false,
            );
            a.if_type = if_type;
            assert_eq!(summary(&classify(&[a]))[0].2, "tailscale", "type {if_type}");
        }
        // A physical adapter whose description merely mentions Tailscale is not it.
        let plain = adapter(
            "Ethernet 5",
            "Tailscale Tunnel",
            &[([100, 80, 1, 2], 32)],
            false,
        );
        assert!(classify(&[plain]).is_empty());
        let late = adapter("My Tailscale", "", &[([100, 80, 1, 2], 32)], false);
        assert!(
            classify(&[late]).is_empty(),
            "the name must start with tailscale"
        );
        // Carrier-grade NAT on a plain adapter is not Tailscale and is not offered.
        let cgnat = [adapter(
            "Ethernet 2",
            "Realtek",
            &[([100, 80, 1, 2], 10)],
            true,
        )];
        assert!(classify(&cgnat).is_empty());
        // The Tailscale adapter with a non-Tailscale address gives nothing.
        let odd = [adapter(
            "Tailscale",
            "Tailscale Tunnel",
            &[([192, 168, 5, 5], 24)],
            false,
        )];
        assert!(classify(&odd).is_empty());
    }

    #[test]
    fn down_loopback_link_local_and_public_addresses_are_skipped() {
        let mut down = adapter("Wi-Fi", "Wi-Fi", &[([192, 168, 1, 101], 24)], true);
        down.up = false;
        let mut lo = adapter(
            "Loopback",
            "Software Loopback",
            &[([127, 0, 0, 1], 8)],
            false,
        );
        lo.if_type = IF_TYPE_LOOPBACK;
        let apipa = adapter("Ethernet 2", "Realtek", &[([169, 254, 3, 4], 16)], false);
        let public = adapter("Ethernet 3", "Realtek", &[([8, 8, 8, 8], 24)], true);
        assert!(classify(&[down, lo, apipa, public]).is_empty());
    }

    #[test]
    fn a_duplicate_address_keeps_the_best_role_whatever_the_adapter_order() {
        let gateway = adapter("Wi-Fi", "MediaTek", &[([192, 168, 1, 101], 24)], true);
        let cable = adapter("Ethernet", "Realtek", &[([192, 168, 1, 101], 24)], false);
        for list in [
            [gateway.clone(), cable.clone()],
            [cable.clone(), gateway.clone()],
        ] {
            let got = classify(&list);
            assert_eq!(got.len(), 1);
            assert_eq!(got[0].role, Role::Home);
            assert_eq!(got[0].adapter, "Wi-Fi");
        }
        // Same role on two adapters: the adapter name decides, not the order.
        let a = adapter("Wi-Fi 2", "MediaTek", &[([192, 168, 1, 101], 24)], true);
        let b = adapter("Wi-Fi", "MediaTek", &[([192, 168, 1, 101], 24)], true);
        assert_eq!(classify(&[a.clone(), b.clone()]), classify(&[b, a]));
    }

    #[test]
    fn an_adapter_with_two_addresses_lists_both_and_duplicates_collapse() {
        let list = [
            adapter(
                "Wi-Fi",
                "MediaTek",
                &[([192, 168, 1, 101], 24), ([10, 0, 0, 5], 24)],
                true,
            ),
            adapter("Wi-Fi 2", "MediaTek", &[([192, 168, 1, 101], 24)], true),
        ];
        let got = summary(&classify(&list));
        assert_eq!(got.len(), 2);
        assert!(got.iter().all(|e| e.2 == "home"));
    }

    #[test]
    fn broadcast_follows_the_prefix_length() {
        assert_eq!(
            broadcast_of(Ipv4Addr::new(192, 168, 1, 101), 24),
            Ipv4Addr::new(192, 168, 1, 255)
        );
        assert_eq!(
            broadcast_of(Ipv4Addr::new(10, 1, 2, 3), 16),
            Ipv4Addr::new(10, 1, 255, 255)
        );
        assert_eq!(
            broadcast_of(Ipv4Addr::new(10, 1, 2, 3), 0),
            Ipv4Addr::new(255, 255, 255, 255)
        );
        assert_eq!(
            broadcast_of(Ipv4Addr::new(10, 1, 2, 3), 32),
            Ipv4Addr::new(10, 1, 2, 3)
        );
    }

    #[cfg(windows)]
    #[test]
    fn windows_answers_with_a_non_empty_adapter_table() {
        let list = read_adapters().expect("the adapter table reads");
        assert!(!list.is_empty());
    }
}

#[cfg(all(test, windows))]
mod live_check {
    /// Prints this machine's endpoints (run by hand with `--ignored --nocapture`).
    #[test]
    #[ignore]
    fn print_this_machines_endpoints() {
        for a in super::read_adapters().expect("adapter table") {
            println!(
                "ADAPTER {:?} guid={} type={} up={} gw={} category={:?} addrs={:?}",
                a.name, a.guid, a.if_type, a.up, a.has_gateway, a.category, a.addrs
            );
        }
        let found = super::current_endpoints().expect("endpoints");
        for e in &found {
            println!(
                "ENDPOINT {} /{} {:?} {} category={:?} served={}",
                e.ip, e.prefix, e.role, e.adapter, e.category, e.served
            );
        }
        println!("IGNORED {:?}", super::ignored_networks(&found));
    }
}
