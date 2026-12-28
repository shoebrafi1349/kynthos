use crate::{
    REMOTE_PORT, Shared,
    auth::{DeviceAccess, DeviceRole, ExtendError, PairedDevice, RenameError},
    host_pair::HostPairBackend,
    identity, network,
    pair_codes::Via,
    pair_state::DevicesHandle,
};
use chrono::Utc;
use serde::Serialize;
use specta::{Type, specta};
use tauri::State;

/// What the "Connect a device" screen shows. The snake_case fields are the
/// original shape (kept so the current Settings page keeps working); the
/// camelCase fields are the family edition's.
#[derive(Debug, Serialize, Type)]
pub struct PairingInfo {
    pub code: String,
    pub expires_at: String,
    /// Tailscale address the phone should use; `None` when Tailscale is down.
    pub host: Option<String>,
    pub port: u16,
    /// `kynthosremote://pair?...` link the QR encodes.
    pub link: String,
    /// The QR code as an SVG document.
    pub qr_svg: String,
    #[serde(rename = "expiresAt")]
    pub expires_at_camel: String,
    /// Home-network address, when LAN mode is on and one is up.
    #[serde(rename = "lanHost")]
    pub lan_host: Option<String>,
    #[serde(rename = "qrSvg")]
    pub qr_svg_camel: String,
    #[serde(rename = "hostId")]
    pub host_id: String,
    /// The PC's name.
    pub name: String,
    #[serde(rename = "expiresInSeconds")]
    pub expires_in_seconds: i64,
    /// SHA-256 of the home-network certificate (64 lowercase hex characters). Present exactly
    /// when `lanHost` is: the device must trust that certificate and nothing else.
    pub fp: Option<String>,
    /// When the guest pass ends (UTC, RFC 3339); only for a guest code.
    #[serde(rename = "guestUntil")]
    pub guest_until: Option<String>,
}

/// The original link: host, port and code.
pub fn pair_link(host: &str, port: u16, code: &str) -> String {
    format!("kynthosremote://pair?host={host}&port={port}&code={code}")
}

/// Percent-encodes everything but RFC 3986 unreserved characters.
pub fn url_encode(text: &str) -> String {
    let mut out = String::new();
    for b in text.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

/// The family edition link: the original fields plus `v=2`, `alt`, `id`, `name` and, for the
/// home-network address, `fp` (the certificate fingerprint the device must pin).
///
/// `port` belongs to `host`; `alt` is the Tailscale address with its own port, written as
/// `altport` (an older device ignores it and uses `port` for both).
pub fn pair_link_v2(
    host: &str,
    alt: Option<(&str, u16)>,
    port: u16,
    code: &str,
    host_id: &str,
    name: &str,
    fp: Option<&str>,
) -> String {
    let mut link = format!("kynthosremote://pair?v=2&host={host}");
    if let Some((alt, alt_port)) = alt {
        link.push_str(&format!("&alt={alt}&altport={alt_port}"));
    }
    link.push_str(&format!(
        "&port={port}&code={code}&id={host_id}&name={}",
        url_encode(name)
    ));
    if let Some(fp) = fp {
        link.push_str(&format!("&fp={fp}"));
    }
    link
}

const NO_HOME: &str = "A guest pass needs the home Wi-Fi switch in Kynthos to be on, and this PC \
                       connected to your home network.";

const NO_ADDRESS: &str = "No address to show yet. Turn on the home Wi-Fi switch in Kynthos or \
                          sign in to Tailscale on this PC, then try again.";

/// Adds `eps=ip:port:role,...` (every address of this PC) to a pairing link. New apps read it;
/// older ones keep using `host` and `alt`.
pub fn with_endpoints(link: &str, eps: &str) -> String {
    if eps.is_empty() {
        link.to_string()
    } else {
        format!("{link}&eps={eps}")
    }
}

/// Starts a pairing window (the "Connect a device" session) for a phone or, with `role`, a TV.
/// The code lasts 10 minutes when LAN mode is on, 5 otherwise. Only while a window is open does
/// the PC accept `/pair` and `/pair/request` from a device on the home network.
#[tauri::command]
#[specta]
pub async fn remote_start_pairing(
    state: State<'_, Shared>,
    role: Option<DeviceRole>,
) -> Result<PairingInfo, String> {
    let tailscale = network::tailscale_ipv4().map(|ip| ip.to_string());
    // The home-network address is only offered together with its certificate fingerprint.
    let fp = state.pair.lan_fingerprint();
    let lan_on = state.lan.enabled();
    let lan_primary = if lan_on {
        state.lan.primary_endpoint()
    } else {
        None
    };
    if lan_on && fp.is_none() {
        // LAN mode is on but there is no certificate fingerprint: say that, rather than quietly
        // handing out a QR without the home address.
        return Err(format!(
            "The home-network certificate could not be loaded: {}",
            state
                .lan
                .certificate_error()
                .unwrap_or_else(|| "it is not ready yet, try again in a moment".to_string())
        ));
    }
    let (lan_host, lan_port) = match lan_primary.filter(|_| fp.is_some()) {
        Some((ip, port)) => (Some(ip.to_string()), Some(port)),
        None => (None, None),
    };
    let fp = fp.filter(|_| lan_host.is_some());
    if lan_host.is_none() && tailscale.is_none() {
        return Err(NO_ADDRESS.to_string());
    }
    let via = if lan_host.is_some() {
        Via::Lan
    } else if tailscale.is_some() {
        Via::Tailscale
    } else {
        Via::Local
    };
    let now = Utc::now();
    let (code, expires_at) =
        state
            .devices
            .lock()
            .await
            .new_code_via(now, role.unwrap_or_default(), via);
    let info = &state.pair.info;
    let (host, alt, port) = match (&lan_host, &tailscale) {
        (Some(lan), ts) => (
            lan.clone(),
            ts.clone(),
            lan_port.unwrap_or_else(|| state.lan.port()),
        ),
        (None, Some(ts)) => (ts.clone(), None, REMOTE_PORT),
        (None, None) => return Err(NO_ADDRESS.to_string()),
    };
    let link = with_endpoints(
        &pair_link_v2(
            &host,
            alt.as_deref().map(|a| (a, REMOTE_PORT)),
            port,
            &code,
            &info.host_id,
            &info.host_name,
            fp.as_deref(),
        ),
        &identity::eps_param(&identity::live_endpoints(&state.pair)),
    );
    let qr_svg = qr_of(&link)?;
    let expires = expires_at.to_rfc3339();
    Ok(PairingInfo {
        code,
        expires_at: expires.clone(),
        host: tailscale,
        port,
        link,
        qr_svg: qr_svg.clone(),
        expires_at_camel: expires,
        lan_host,
        qr_svg_camel: qr_svg,
        host_id: info.host_id.clone(),
        name: info.host_name.clone(),
        expires_in_seconds: (expires_at - now).num_seconds(),
        fp,
        guest_until: None,
    })
}

fn qr_of(link: &str) -> Result<String, String> {
    Ok(qrcode::QrCode::new(link.as_bytes())
        .map_err(|e| e.to_string())?
        .render::<qrcode::render::svg::Color>()
        .min_dimensions(220, 220)
        .build())
}

/// Starts a guest pass: a code that lets one phone play until the next midnight on this PC's clock
/// (one hour after 23:00), over the home network only. The code and its QR never carry the away
/// address. Any other open code is thrown away.
#[tauri::command]
#[specta]
pub async fn remote_start_guest_pass(state: State<'_, Shared>) -> Result<PairingInfo, String> {
    let home = state
        .lan
        .enabled()
        .then(|| state.lan.primary_endpoint())
        .flatten()
        .zip(state.pair.lan_fingerprint());
    let Some(((ip, port), fp)) = home else {
        return Err(NO_HOME.to_string());
    };
    let now = Utc::now();
    let until = kynthos_hub_core::guest::pass_end(now, &chrono::Local);
    let (code, expires_at) = state.pair.open_guest_code(now, until).await;
    let info = &state.pair.info;
    let host = ip.to_string();
    let link = with_endpoints(
        &pair_link_v2(
            &host,
            None,
            port,
            &code,
            &info.host_id,
            &info.host_name,
            Some(&fp),
        ),
        &identity::eps_param(&identity::home_endpoints(&state.pair)),
    );
    let qr_svg = qr_of(&link)?;
    let expires = expires_at.to_rfc3339();
    Ok(PairingInfo {
        code,
        expires_at: expires.clone(),
        host: None,
        port,
        link,
        qr_svg: qr_svg.clone(),
        expires_at_camel: expires,
        lan_host: Some(host),
        qr_svg_camel: qr_svg,
        host_id: info.host_id.clone(),
        name: info.host_name.clone(),
        expires_in_seconds: (expires_at - now).num_seconds(),
        fp: Some(fp),
        guest_until: Some(until.to_rfc3339()),
    })
}

/// "One more hour" for a guest. Returns the new end (UTC, RFC 3339). Only this window can do it; no
/// call from the network can.
#[tauri::command]
#[specta]
pub async fn remote_extend_guest(
    state: State<'_, Shared>,
    device_id: String,
) -> Result<String, String> {
    let done = state
        .devices
        .lock()
        .await
        .extend_guest(&device_id, Utc::now());
    done.map(|end| end.to_rfc3339()).map_err(|e| {
        match e {
            ExtendError::Over => "This guest pass has already ended.",
            ExtendError::TooLong => "A guest pass can run for one day at most.",
            ExtendError::Save => "Kynthos could not save this. Please try again.",
        }
        .to_string()
    })
}

#[tauri::command]
#[specta]
pub async fn remote_devices(state: State<'_, Shared>) -> Result<Vec<PairedDevice>, String> {
    Ok(state.devices.lock().await.devices())
}

#[tauri::command]
#[specta]
pub async fn remote_set_device_role(
    state: State<'_, Shared>,
    device_id: String,
    role: DeviceRole,
) -> Result<bool, String> {
    if role != DeviceRole::Phone {
        // Only a phone may unlock the PC, and changing back later must not bring it back.
        state.unlock.forget(&device_id);
    }
    let done = state.devices.lock().await.set_role(&device_id, role);
    crate::wake_unlock::tidy_power_on_later(state.inner().clone());
    Ok(done)
}

/// Changes what a paired phone may do: everything, or only play. A phone that may only play also
/// loses its place in Wake and unlock, and changing back later does not bring that back.
#[tauri::command]
#[specta]
pub async fn remote_set_device_access(
    state: State<'_, Shared>,
    device_id: String,
    access: DeviceAccess,
) -> Result<bool, String> {
    let done = state.devices.lock().await.set_access(&device_id, access);
    if done && access != DeviceAccess::Full {
        state.unlock.forget(&device_id);
        crate::wake_unlock::tidy_power_on_later(state.inner().clone());
    }
    Ok(done)
}

/// What a rename did to the streaming host's client of the same device.
#[derive(Debug, Clone, PartialEq, Serialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct RenameResult {
    /// True when the host's client now carries the new name too.
    pub host_name_changed: bool,
    /// Plain words, only when the device has a host client whose name was not changed.
    pub host_note: Option<String>,
}

/// Renames a paired device (1 to 40 characters). Roles and tokens stay as they are. When the device
/// has a streaming host client (the stored `host_client_name`), that client is renamed too and the
/// stored name follows it, so a revoke still finds it. If the host cannot be renamed the Kynthos
/// rename still stands and `host_note` says the host name was not changed. An unknown id answers a
/// plain "404".
#[tauri::command]
#[specta]
pub async fn remote_rename_device(
    state: State<'_, Shared>,
    device_id: String,
    name: String,
) -> Result<RenameResult, String> {
    let outcome = rename_device_and_host(
        &state.devices,
        state.pair.host_pair.as_ref(),
        &device_id,
        &name,
    )
    .await;
    rename_error_text(outcome)
}

const HOST_NOT_CHANGED: &str = "The name was changed in Kynthos, but the streaming host still knows \
    this device by its old name.";

const HOST_NAME_TAKEN: &str = "The streaming host already has a device with that name, so its \
    name there was not changed.";

const HOST_DEVICE_GONE: &str = "This device was removed while it was being renamed, so the \
    streaming host may still list it under the new name.";

fn host_note(why: &str) -> RenameResult {
    RenameResult {
        host_name_changed: false,
        host_note: Some(format!("{HOST_NOT_CHANGED} {why}")),
    }
}

async fn rename_device_and_host(
    devices: &DevicesHandle,
    host: &dyn HostPairBackend,
    device_id: &str,
    name: &str,
) -> Result<RenameResult, RenameError> {
    let (old_host, new_name, shared, taken) = {
        let mut store = devices.lock().await;
        store.set_name(device_id, name)?;
        let device = store.device(device_id).ok_or(RenameError::NotFound)?;
        if device.is_guest() {
            // The host keeps the guest's own name, which nobody else can have.
            return Ok(RenameResult {
                host_name_changed: false,
                host_note: None,
            });
        }
        let old_host = device.host_client_name.clone();
        let shared = old_host
            .as_deref()
            .is_some_and(|h| store.host_name_in_use(h, device_id));
        let taken = store.host_name_in_use(&device.name, device_id);
        (old_host, device.name, shared, taken)
    };
    // No host client yet (the device never asked for a streaming code), or nothing to change.
    let Some(old_host) = old_host.filter(|h| *h != new_name) else {
        return Ok(RenameResult {
            host_name_changed: false,
            host_note: None,
        });
    };
    if shared || taken {
        return Ok(host_note("Another device uses the same host name."));
    }
    // Two host clients with one name would both go when either is unpaired by name.
    match host.client_exists(&new_name).await {
        Ok(true) => {
            return Ok(RenameResult {
                host_name_changed: false,
                host_note: Some(HOST_NAME_TAKEN.to_string()),
            });
        }
        Ok(false) => {}
        Err(e) => {
            tracing::warn!("could not look up {new_name} on the streaming host: {e:?}");
            return Ok(host_note("The streaming host could not be reached."));
        }
    }
    match host.rename_client(&old_host, &new_name).await {
        Ok(0) => Ok(host_note("The host has no client under the old name.")),
        Ok(_) => Ok(remember_host_name(devices, device_id, &new_name).await),
        Err(e) => {
            tracing::warn!("could not rename {old_host} on the streaming host: {e:?}");
            Ok(host_note("The streaming host could not be reached."))
        }
    }
}

/// Stores the new host name for the device. A revoke that happened while the host was being
/// asked leaves nothing to store: say so rather than reporting a clean rename.
async fn remember_host_name(
    devices: &DevicesHandle,
    device_id: &str,
    new_name: &str,
) -> RenameResult {
    let stored = devices
        .lock()
        .await
        .set_host_client_name(device_id, new_name);
    if stored {
        return RenameResult {
            host_name_changed: true,
            host_note: None,
        };
    }
    RenameResult {
        host_name_changed: false,
        host_note: Some(HOST_DEVICE_GONE.to_string()),
    }
}

fn rename_error_text<T>(result: Result<T, RenameError>) -> Result<T, String> {
    result.map_err(|e| match e {
        RenameError::NotFound => "404".to_string(),
        RenameError::Invalid => "Use 1 to 40 characters, with no control characters.".to_string(),
        RenameError::Save => "Kynthos could not save the new name.".to_string(),
    })
}

#[tauri::command]
#[specta]
pub async fn remote_revoke_device(
    state: State<'_, Shared>,
    device_id: String,
) -> Result<bool, String> {
    // Also removes it from the streaming host so it cannot keep streaming.
    let gone = state.pair.revoke_device(&device_id).await;
    state.unlock.forget(&device_id);
    // It must not do the first sign-in either. Windows asks, so the answer is not waited for; a No stays
    // visible on the Wake and unlock page.
    crate::wake_unlock::tidy_power_on_later(state.inner().clone());
    Ok(gone)
}

/// Removes every paired phone and TV, here and on the streaming host. Returns how many went.
#[tauri::command]
#[specta]
pub async fn remote_revoke_all_devices(state: State<'_, Shared>) -> Result<u32, String> {
    let ids: Vec<String> = {
        let mut store = state.devices.lock().await;
        // An open code would let a device straight back in.
        store.cancel_codes();
        store.devices().into_iter().map(|d| d.id).collect()
    };
    let mut gone = 0;
    for id in &ids {
        if state.pair.revoke_device(id).await {
            gone += 1;
        }
        state.unlock.forget(id);
    }
    crate::wake_unlock::tidy_power_on_later(state.inner().clone());
    Ok(gone)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rename_errors_are_plain_words_and_an_unknown_id_is_a_plain_404() {
        assert_eq!(rename_error_text(Ok(())), Ok(()));
        assert_eq!(
            rename_error_text::<()>(Err(RenameError::NotFound)),
            Err("404".to_string())
        );
        assert!(
            rename_error_text::<()>(Err(RenameError::Invalid))
                .unwrap_err()
                .contains("1 to 40")
        );
        assert!(rename_error_text::<()>(Err(RenameError::Save)).is_err());
    }

    use crate::host_pair::HostPairError;
    use crate::host_pair::fake::FakeHostPair;
    use std::sync::Arc;
    use tokio::sync::Mutex;

    /// A store with one device; `host_name` makes it already known to the host by that name.
    fn store_with(name: &str, host_name: Option<&str>) -> (DevicesHandle, String) {
        let mut store = crate::auth::DeviceStore::default();
        let (device, _) = store.add_device(name, DeviceRole::Tv, "test", None, Utc::now());
        if let Some(h) = host_name {
            store.begin_host_pair(&device.id, h).unwrap();
        }
        (Arc::new(Mutex::new(store)), device.id)
    }

    #[tokio::test]
    async fn renaming_a_device_also_renames_its_host_client_and_remembers_the_new_host_name() {
        let (devices, id) = store_with("SCG06", Some("SCG06"));
        let host = FakeHostPair::default();
        let out = rename_device_and_host(&devices, &host, &id, " Living room TV ")
            .await
            .unwrap();
        assert_eq!(
            out,
            RenameResult {
                host_name_changed: true,
                host_note: None
            }
        );
        assert_eq!(
            *host.calls.lock().unwrap(),
            vec!["rename:SCG06:Living room TV"]
        );
        let device = devices.lock().await.device(&id).unwrap();
        assert_eq!(device.name, "Living room TV");
        assert_eq!(device.host_client_name.as_deref(), Some("Living room TV"));
    }

    #[tokio::test]
    async fn a_failed_host_rename_keeps_the_kynthos_rename_and_says_so_in_plain_words() {
        for host in [
            FakeHostPair {
                not_set_up: true,
                ..Default::default()
            },
            FakeHostPair {
                error: Some(HostPairError::Unreachable),
                ..Default::default()
            },
            FakeHostPair {
                rename_matches: Some(0),
                ..Default::default()
            },
        ] {
            let (devices, id) = store_with("SCG06", Some("SCG06"));
            let out = rename_device_and_host(&devices, &host, &id, "TV")
                .await
                .unwrap();
            assert!(!out.host_name_changed);
            assert!(out.host_note.unwrap().contains("still knows this device"));
            let device = devices.lock().await.device(&id).unwrap();
            assert_eq!(device.name, "TV");
            // Revoking must still look for the name the host really has.
            assert_eq!(device.host_client_name.as_deref(), Some("SCG06"));
        }
    }

    #[tokio::test]
    async fn a_device_with_no_host_client_never_calls_the_host() {
        let (devices, id) = store_with("Phone", None);
        let host = FakeHostPair::default();
        let out = rename_device_and_host(&devices, &host, &id, "Pixel")
            .await
            .unwrap();
        assert!(!out.host_name_changed && out.host_note.is_none());
        assert!(host.calls.lock().unwrap().is_empty());
    }

    #[tokio::test]
    async fn a_bad_name_or_unknown_id_fails_before_the_host_is_asked() {
        let (devices, id) = store_with("SCG06", Some("SCG06"));
        let host = FakeHostPair::default();
        assert_eq!(
            rename_device_and_host(&devices, &host, &id, "").await,
            Err(RenameError::Invalid)
        );
        assert_eq!(
            rename_device_and_host(&devices, &host, "missing", "TV").await,
            Err(RenameError::NotFound)
        );
        assert!(host.calls.lock().unwrap().is_empty());
    }

    #[tokio::test]
    async fn a_host_name_another_device_uses_is_left_alone() {
        let (devices, id) = store_with("SCG06", Some("SCG06"));
        let other = {
            let mut store = devices.lock().await;
            let (d, _) = store.add_device("Twin", DeviceRole::Tv, "test", None, Utc::now());
            // New devices get their own name; lists from before 2026-12-25 can still share one.
            assert_eq!(store.begin_host_pair(&d.id, "SCG06").unwrap(), "SCG06 2");
            assert!(store.set_host_client_name(&d.id, "SCG06"));
            d.id
        };
        let host = FakeHostPair::default();
        let out = rename_device_and_host(&devices, &host, &id, "Bedroom")
            .await
            .unwrap();
        assert!(!out.host_name_changed && out.host_note.is_some());
        assert!(host.calls.lock().unwrap().is_empty());
        let _ = other;
    }

    #[tokio::test]
    async fn a_host_client_already_named_that_blocks_only_the_host_rename() {
        let (devices, id) = store_with("SCG06", Some("SCG06"));
        let host = FakeHostPair {
            existing: vec!["Bedroom".into()],
            ..Default::default()
        };
        let out = rename_device_and_host(&devices, &host, &id, "Bedroom")
            .await
            .unwrap();
        assert!(!out.host_name_changed);
        assert_eq!(
            out.host_note.as_deref(),
            Some(
                "The streaming host already has a device with that name, so its name there was not changed."
            )
        );
        assert!(host.calls.lock().unwrap().is_empty(), "no rename was sent");
        let device = devices.lock().await.device(&id).unwrap();
        assert_eq!(device.name, "Bedroom", "the Kynthos rename stands");
        assert_eq!(device.host_client_name.as_deref(), Some("SCG06"));
    }

    #[tokio::test]
    async fn a_revoke_during_the_host_rename_is_reported() {
        let (devices, id) = store_with("SCG06", Some("SCG06"));
        devices.lock().await.revoke_device(&id);
        let out = remember_host_name(&devices, &id, "Bedroom").await;
        assert!(!out.host_name_changed);
        assert!(out.host_note.unwrap().contains("removed while"));
    }

    #[test]
    fn pair_link_carries_host_port_and_code() {
        assert_eq!(
            pair_link("100.101.102.103", 47110, "042917"),
            "kynthosremote://pair?host=100.101.102.103&port=47110&code=042917"
        );
    }

    #[test]
    fn the_v2_link_adds_alt_id_and_an_encoded_name_and_keeps_the_old_fields() {
        let link = pair_link_v2(
            "192.168.1.20",
            Some(("100.101.102.103", 47110)),
            47110,
            "482917",
            "3f9a1c7e5b2d4a60",
            "Sam's PC & Co",
            None,
        );
        assert_eq!(
            link,
            "kynthosremote://pair?v=2&host=192.168.1.20&alt=100.101.102.103&altport=47110&port=47110&code=482917\
             &id=3f9a1c7e5b2d4a60&name=Sam%27s%20PC%20%26%20Co"
        );
        for field in ["host=192.168.1.20", "port=47110", "code=482917"] {
            assert!(link.contains(field));
        }
    }

    #[test]
    fn the_v2_link_leaves_out_alt_when_tailscale_is_down() {
        let link = pair_link_v2("192.168.1.20", None, 47110, "000001", "id", "PC", None);
        assert!(!link.contains("alt="));
        assert!(!link.contains("altport="));
        assert!(!link.contains("fp="));
        assert!(link.starts_with("kynthosremote://pair?v=2&host=192.168.1.20&port=47110"));
    }

    #[test]
    fn the_alt_port_is_separate_from_a_changed_home_port() {
        let link = pair_link_v2(
            "192.168.1.20",
            Some(("100.101.102.103", 47110)),
            50000,
            "482917",
            "id",
            "PC",
            None,
        );
        assert!(
            link.contains("&alt=100.101.102.103&altport=47110&port=50000&"),
            "{link}"
        );
    }

    #[test]
    fn the_v2_link_carries_the_certificate_fingerprint_for_the_home_address() {
        let fp = "6da8bcdb0d45a214cae0e8a88c2987ad48dec134bf04dffb9c05f1354c02b0b4";
        let link = pair_link_v2(
            "192.168.1.20",
            Some(("100.101.102.103", 47110)),
            47110,
            "482917",
            "3f9a1c7e5b2d4a60",
            "PC",
            Some(fp),
        );
        assert!(link.ends_with(&format!("&name=PC&fp={fp}")), "{link}");
    }

    #[test]
    fn endpoints_ride_along_after_the_old_fields() {
        let link = with_endpoints(
            "kynthosremote://pair?v=2&host=192.168.1.101&port=47110&code=1&id=x&name=PC",
            "192.168.1.101:47110:home,100.64.0.20:47110:tailscale",
        );
        assert!(link.ends_with("&eps=192.168.1.101:47110:home,100.64.0.20:47110:tailscale"));
        assert_eq!(with_endpoints("l", ""), "l");
    }

    #[test]
    fn url_encode_handles_unicode_and_reserved() {
        assert_eq!(url_encode("a b"), "a%20b");
        assert_eq!(url_encode("é"), "%C3%A9");
        assert_eq!(url_encode("A-z_0.9~"), "A-z_0.9~");
    }
}
