//! LAN mode and pairing commands (WP-B). Names and JSON shapes follow
//! docs/family-edition-tech.md section (b), with the matching-number changes written down in
//! docs/family-edition-http.md. `remote_start_pairing` lives in `commands.rs`.

use crate::Shared;
use crate::auth::{DeviceAccess, DeviceRole, PairedDevice};
use crate::pair_request::PendingPairRequest;
use serde::Serialize;
use specta::{Type, specta};
use tauri::State;

#[derive(Debug, Serialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct LanStatus {
    pub enabled: bool,
    pub addresses: Vec<String>,
    pub port: u16,
    pub advertising: bool,
    pub firewall_ok: Option<bool>,
    /// SHA-256 of the home-network certificate (64 lowercase hex characters) while LAN mode is
    /// on; the number in the QR link's `fp` field.
    pub fingerprint: Option<String>,
}

async fn lan_status_now(state: &Shared) -> LanStatus {
    let snap = state.lan.status();
    LanStatus {
        enabled: snap.enabled,
        addresses: snap.addresses.iter().map(ToString::to_string).collect(),
        port: snap.port,
        advertising: snap.advertising,
        firewall_ok: crate::firewall::check().await,
        fingerprint: state.pair.lan_fingerprint(),
    }
}

/// Whether LAN mode is on, where it listens, and whether the firewall rule exists.
#[tauri::command]
#[specta]
pub async fn remote_lan_status(state: State<'_, Shared>) -> Result<LanStatus, String> {
    Ok(lan_status_now(state.inner()).await)
}

/// Turns LAN mode on or off (saved). Off by default.
#[tauri::command]
#[specta]
pub async fn remote_set_lan_mode(
    state: State<'_, Shared>,
    enabled: bool,
) -> Result<LanStatus, String> {
    state.lan.set_enabled(enabled).await?;
    if !enabled {
        crate::wake_unlock::tidy_power_on_later(state.inner().clone());
    }
    let mut status = lan_status_now(state.inner()).await;
    if enabled && status.firewall_ok != Some(true) {
        // The firewall rule is what lets a phone reach this PC: add it now, with one Windows
        // permission question. A "No" or a failure leaves LAN mode on and `firewallOk` false;
        // the screen then points to Settings > Health, which can fix it later.
        match open_firewall().await {
            Ok(()) => status = lan_status_now(state.inner()).await,
            Err(why) => tracing::warn!("LAN mode: the firewall step did not finish: {why}"),
        }
    }
    Ok(status)
}

async fn open_firewall() -> Result<(), String> {
    use kynthos_setup::elevate::ExitOutcome;
    let exe = std::env::current_exe().map_err(|e| e.to_string())?;
    match kynthos_setup::install_engine::run_firewall(&exe)
        .await
        .map_err(|e| e.to_string())?
    {
        ExitOutcome::Success | ExitOutcome::RestartNeeded => Ok(()),
        ExitOutcome::UserCancelled => Err("the permission question was answered No".into()),
        other => Err(format!("{other:?}")),
    }
}

/// Closes the pairing window: every pending code is thrown away.
#[tauri::command]
#[specta]
pub async fn remote_cancel_pairing(state: State<'_, Shared>) -> Result<(), String> {
    state.devices.lock().await.cancel_codes();
    Ok(())
}

/// The devices waiting for an answer right now (for a screen opened after the prompt arrived).
#[tauri::command]
#[specta]
pub async fn remote_pair_requests(
    state: State<'_, Shared>,
) -> Result<Vec<PendingPairRequest>, String> {
    Ok(state.pair.waiting_requests().await)
}

/// "Allow Galaxy S24?": allow or deny a device that asked to pair.
///
/// Allowing needs `number`, the number the screen showed for that device (6 digits for a device
/// that picked this PC, 4 for one that used the code; the person has compared it with the
/// device's screen); a different number is refused. `role` is the person's
/// choice; without it the PC uses the pairing session's role, else TV. The device's own claim
/// about what it is never decides. `access` is what a phone may do; without it, only play.
#[tauri::command]
#[specta]
pub async fn remote_accept_pair_request(
    state: State<'_, Shared>,
    request_id: String,
    approve: Option<bool>,
    number: Option<String>,
    role: Option<DeviceRole>,
    access: Option<DeviceAccess>,
) -> Result<(), String> {
    // Without `approve` this is an Allow (the frontend sends the number only); Deny has its own
    // command, and `approve: false` still works.
    let approve = approve.unwrap_or(true);
    if approve && number.is_none() {
        return Err("Compare the number on both screens first.".to_string());
    }
    state
        .pair
        .decide_request_with(&request_id, approve, number.as_deref(), role, access)
        .await
        .map(|_| ())
        .map_err(|e| e.message().to_string())
}

/// "Deny": the same as `remote_accept_pair_request` with `approve: false`.
#[tauri::command]
#[specta]
pub async fn remote_deny_pair_request(
    state: State<'_, Shared>,
    request_id: String,
) -> Result<(), String> {
    state
        .pair
        .decide_request(&request_id, false, None, None)
        .await
        .map(|_| ())
        .map_err(|e| e.message().to_string())
}

/// The 6 digit number a device shows on its own screen (a TV with no camera), typed on the PC:
/// allows the one waiting device that shows that number. The argument is still called `code`
/// (the command's shape is unchanged); since pairing v2.1 it is that number, not a code the
/// device made up. No match answers "No device is showing that number.".
#[tauri::command]
#[specta]
pub async fn remote_submit_device_code(
    state: State<'_, Shared>,
    code: String,
    role: Option<DeviceRole>,
) -> Result<PairedDevice, String> {
    state
        .pair
        .submit_number(&code, role)
        .await
        .map_err(|e| e.message().to_string())
}
