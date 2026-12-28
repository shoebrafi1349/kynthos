//! The phone's PC tab: `/pc/health`, `/pc/display`, `/pc/volume`, `/pc/power`,
//! and the TV's "Send to phone" inbox (`/inbox`).
//!
//! Power is deliberately two-step for Restart and Shut down: the first call
//! returns a confirmation token and a warning, and only a second call with
//! that token within a minute acts. Lock and Sleep act at once: Sleep uses
//! standby (never hibernate), which the TV can wake with a Magic Packet.

use crate::Shared;
use crate::adapters::{self, Endpoint, Role};
use crate::routes::{ApiError, ApiResult, internal};
use axum::{
    Json, Router,
    extract::State,
    http::StatusCode,
    routing::{get, post},
};
use chrono::{DateTime, Utc};
use kynthos_config::space;
use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use tauri::Emitter;

/// Drive shown when Windows lists no fixed drive at all.
const LAST_RESORT_DRIVE: &str = "C:\\";

/// Roots like `C:\` for the given fixed drives; the system drive when there are none.
pub(crate) fn roots_of(drives: &[kynthos_config::games_root::Drive]) -> Vec<String> {
    let roots: Vec<String> = drives
        .iter()
        .map(|d| d.root.to_string_lossy().into_owned())
        .collect();
    if roots.is_empty() {
        vec![LAST_RESORT_DRIVE.to_string()]
    } else {
        roots
    }
}

/// The drives the PC tab shows: every fixed drive Windows lists (not removable, not network).
pub(crate) fn drive_roots() -> Vec<String> {
    roots_of(&kynthos_config::games_root::fixed_drives())
}

/// The system drive as "C:" from the `SystemDrive` variable; "C:" when it is missing or odd.
pub(crate) fn system_drive_from(var: Option<&str>) -> String {
    let letter = var
        .map(|v| v.trim().trim_end_matches(['\\', '/']))
        .filter(|v| v.len() == 2 && v.ends_with(':'))
        .and_then(|v| v.chars().next())
        .filter(char::is_ascii_alphabetic);
    match letter {
        Some(c) => format!("{}:", c.to_ascii_uppercase()),
        None => "C:".to_string(),
    }
}

/// Absolute path of a Windows program in System32 (never one found next to Kynthos).
fn system_exe(name: &str) -> PathBuf {
    kynthos_setup::elevate::system32_dir().join(name)
}
/// How long a Restart / Shut down confirmation stays valid.
const CONFIRM_SECONDS: i64 = 60;
/// Seconds Windows waits before restarting or shutting down (cancellable on the PC).
const POWER_DELAY_SECONDS: u32 = 15;
/// Seconds between answering a Sleep request and going to sleep.
const SLEEP_DELAY_SECONDS: u64 = 2;
/// Inbox entries kept.
const INBOX_MAX: usize = 20;

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/pc/health", get(health))
        .route("/pc/display", get(display_state).post(set_display))
        .route("/pc/volume", get(volume_state).post(set_volume))
        .route("/pc/power", post(power))
        .route("/pc/info", get(info))
        .route("/inbox", get(inbox).post(add_to_inbox))
        .route("/inbox/clear", post(clear_inbox))
}

// ---------------------------------------------------------------- Health

#[derive(Serialize)]
struct Drive {
    root: String,
    free_bytes: u64,
    total_bytes: u64,
    floor_bytes: u64,
    below_floor: bool,
}

#[derive(Serialize)]
struct Health {
    drives: Vec<Drive>,
    /// The Windows system drive with a colon, such as "C:".
    #[serde(rename = "systemDrive")]
    system_drive: String,
    downloading: usize,
    queued: usize,
    installing: usize,
    idle_seconds: Option<u64>,
}

async fn health(State(_state): State<Shared>) -> ApiResult<Health> {
    let drives = drive_roots()
        .iter()
        .filter_map(|root| {
            let path = Path::new(root);
            let free = fs2::available_space(path).ok()?;
            let total = fs2::total_space(path).ok()?;
            Some(Drive {
                root: root.trim_end_matches('\\').to_string(),
                free_bytes: free,
                total_bytes: total,
                floor_bytes: space::floor_for_total(total),
                below_floor: free < space::floor_for_total(total),
            })
        })
        .collect();
    // The PC no longer downloads anything: the counts stay in the answer, always zero, for older phones.
    let (downloading, queued, installing) = (0, 0, 0);
    Ok(Json(Health {
        drives,
        system_drive: system_drive_from(std::env::var("SystemDrive").ok().as_deref()),
        downloading,
        queued,
        installing,
        idle_seconds: idle_seconds(),
    }))
}

#[cfg(windows)]
pub(crate) fn idle_seconds() -> Option<u64> {
    use windows::Win32::System::SystemInformation::GetTickCount;
    use windows::Win32::UI::Input::KeyboardAndMouse::{GetLastInputInfo, LASTINPUTINFO};
    let mut info = LASTINPUTINFO {
        cbSize: std::mem::size_of::<LASTINPUTINFO>() as u32,
        dwTime: 0,
    };
    // SAFETY: `info` is a valid, correctly sized LASTINPUTINFO.
    let ok = unsafe { GetLastInputInfo(&mut info) }.as_bool();
    // SAFETY: GetTickCount has no preconditions.
    let now = unsafe { GetTickCount() };
    ok.then(|| u64::from(now.wrapping_sub(info.dwTime)) / 1000)
}

#[cfg(not(windows))]
pub(crate) fn idle_seconds() -> Option<u64> {
    None
}

// ---------------------------------------------------------------- Display

fn display_script() -> Result<PathBuf, ApiError> {
    kynthos_apollo::extras::install_display_script().map_err(internal)
}

/// Runs the display script and returns its JSON output.
pub(crate) async fn run_display(args: Vec<String>) -> Result<serde_json::Value, ApiError> {
    let script = display_script()?;
    let output = tokio::task::spawn_blocking(move || {
        let mut cmd = std::process::Command::new(kynthos_setup::elevate::powershell_exe());
        cmd.args(["-NoProfile", "-ExecutionPolicy", "Bypass", "-File"])
            .arg(&script)
            .args(&args);
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            const CREATE_NO_WINDOW: u32 = 0x0800_0000;
            cmd.creation_flags(CREATE_NO_WINDOW);
        }
        cmd.output()
    })
    .await
    .map_err(internal)?
    .map_err(internal)?;
    if !output.status.success() {
        return Err(internal(
            String::from_utf8_lossy(&output.stderr).trim().to_string(),
        ));
    }
    let text = String::from_utf8_lossy(&output.stdout);
    let json = text
        .lines()
        .rev()
        .find(|l| l.trim_start().starts_with('{'))
        .ok_or_else(|| internal("The display script printed no state"))?;
    serde_json::from_str(json).map_err(internal)
}

async fn display_state() -> ApiResult<serde_json::Value> {
    Ok(Json(
        run_display(vec!["-Mode".into(), "json".into()]).await?,
    ))
}

#[derive(Deserialize)]
struct DisplayRequest {
    /// Windows scaling for every active display; 0 = recommended.
    scale: Option<u32>,
    taskbar_always_visible: Option<bool>,
}

/// Scaling steps Windows offers (and 0 for "recommended").
pub(crate) const SCALES: &[u32] = &[0, 100, 125, 150, 175, 200, 225, 250, 300];

async fn set_display(Json(req): Json<DisplayRequest>) -> ApiResult<serde_json::Value> {
    let mut args = vec!["-Mode".to_string(), "set".to_string()];
    if let Some(scale) = req.scale {
        if !SCALES.contains(&scale) {
            return Err(ApiError(
                StatusCode::BAD_REQUEST,
                format!("Unsupported scale {scale}%"),
            ));
        }
        args.extend(["-Scale".into(), scale.to_string()]);
    }
    if let Some(visible) = req.taskbar_always_visible {
        args.extend([
            "-Taskbar".into(),
            if visible { "visible" } else { "autohide" }.into(),
        ]);
    }
    Ok(Json(run_display(args).await?))
}

// ---------------------------------------------------------------- Volume

#[derive(Serialize, Deserialize)]
pub(crate) struct Volume {
    /// 0-100.
    pub(crate) level: u32,
    pub(crate) muted: bool,
}

#[cfg(windows)]
mod audio {
    use windows::Win32::Media::Audio::Endpoints::IAudioEndpointVolume;
    use windows::Win32::Media::Audio::{
        IMMDeviceEnumerator, MMDeviceEnumerator, eConsole, eRender,
    };
    use windows::Win32::System::Com::{
        CLSCTX_ALL, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx,
    };

    /// Runs `f` on the default playback device's volume control.
    pub fn with_endpoint<T>(
        f: impl FnOnce(&IAudioEndpointVolume) -> windows::core::Result<T>,
    ) -> Result<T, String> {
        // SAFETY: plain COM calls on this (blocking) thread; the interfaces
        // are released when they drop.
        unsafe {
            let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
            let devices: IMMDeviceEnumerator =
                CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL)
                    .map_err(|e| e.to_string())?;
            let device = devices
                .GetDefaultAudioEndpoint(eRender, eConsole)
                .map_err(|e| e.to_string())?;
            let volume: IAudioEndpointVolume = device
                .Activate(CLSCTX_ALL, None)
                .map_err(|e| e.to_string())?;
            f(&volume).map_err(|e| e.to_string())
        }
    }
}

#[cfg(windows)]
pub(crate) fn read_volume() -> Result<Volume, String> {
    audio::with_endpoint(|v| {
        // SAFETY: `v` is a live IAudioEndpointVolume.
        let level = unsafe { v.GetMasterVolumeLevelScalar()? };
        let muted = unsafe { v.GetMute()? }.as_bool();
        Ok(Volume {
            level: (level * 100.0).round() as u32,
            muted,
        })
    })
}

#[cfg(windows)]
pub(crate) fn write_volume(level: Option<u32>, muted: Option<bool>) -> Result<Volume, String> {
    audio::with_endpoint(|v| {
        // SAFETY: `v` is a live IAudioEndpointVolume; a null event context is allowed.
        unsafe {
            if let Some(level) = level {
                v.SetMasterVolumeLevelScalar(level.min(100) as f32 / 100.0, std::ptr::null())?;
            }
            if let Some(muted) = muted {
                v.SetMute(muted, std::ptr::null())?;
            }
        }
        Ok(())
    })?;
    read_volume()
}

#[cfg(not(windows))]
pub(crate) fn read_volume() -> Result<Volume, String> {
    Err("Volume control is Windows only".into())
}

#[cfg(not(windows))]
pub(crate) fn write_volume(_: Option<u32>, _: Option<bool>) -> Result<Volume, String> {
    read_volume()
}

async fn volume_state() -> ApiResult<Volume> {
    let v = tokio::task::spawn_blocking(read_volume)
        .await
        .map_err(internal)?
        .map_err(internal)?;
    Ok(Json(v))
}

#[derive(Deserialize)]
struct VolumeRequest {
    level: Option<u32>,
    muted: Option<bool>,
}

async fn set_volume(Json(req): Json<VolumeRequest>) -> ApiResult<Volume> {
    let v = tokio::task::spawn_blocking(move || write_volume(req.level, req.muted))
        .await
        .map_err(internal)?
        .map_err(internal)?;
    Ok(Json(v))
}

// ---------------------------------------------------------------- Power

#[derive(Debug, Clone, Copy, PartialEq, Deserialize, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum PowerAction {
    Lock,
    Sleep,
    Restart,
    Shutdown,
}

impl PowerAction {
    /// Restart and Shut down ask for a confirmation token first; Lock and Sleep do not.
    pub fn needs_confirm(self) -> bool {
        matches!(self, PowerAction::Restart | PowerAction::Shutdown)
    }

    /// What a TV may ask for: Sleep, Lock, and Shut down (which still needs the confirmation
    /// token). A TV may not restart the PC.
    pub fn allowed_for_tv(self) -> bool {
        !matches!(self, PowerAction::Restart)
    }
}

/// Whether `token` confirms `action` against the pending confirmation (one use, a minute).
fn confirmation_valid(
    pending: Option<(String, PowerAction, DateTime<Utc>)>,
    token: &str,
    action: PowerAction,
    now: DateTime<Utc>,
) -> bool {
    pending.is_some_and(|(t, a, until)| t == token && a == action && now <= until)
}

#[derive(Deserialize)]
struct PowerRequest {
    action: PowerAction,
    /// The token from the first call (Restart / Shut down only).
    confirm: Option<String>,
}

#[derive(Serialize)]
struct PowerResponse {
    done: bool,
    /// Set on the first Restart / Shut down call; send it back to go ahead.
    confirm: Option<String>,
    warning: Option<String>,
}

/// Pending confirmation: token, action, expiry.
static PENDING_POWER: Mutex<Option<(String, PowerAction, DateTime<Utc>)>> = Mutex::new(None);

/// What would be interrupted, in words, for the confirmation dialog.
pub fn power_warning(action: PowerAction, downloading: usize, installing: usize) -> String {
    let verb = match action {
        PowerAction::Restart => "restart",
        _ => "shut down",
    };
    let mut busy = Vec::new();
    if downloading > 0 {
        busy.push(format!(
            "{downloading} download{} will pause",
            if downloading == 1 { "" } else { "s" }
        ));
    }
    if installing > 0 {
        busy.push(format!(
            "{installing} install{} will be interrupted",
            if installing == 1 { "" } else { "s" }
        ));
    }
    let mut text = format!("The PC will {verb} in {POWER_DELAY_SECONDS} seconds.");
    if !busy.is_empty() {
        text += &format!(" {}.", busy.join(" and "));
    }
    if action == PowerAction::Shutdown {
        text += " Kynthos cannot turn it back on.";
    }
    text
}

async fn power(
    State(_state): State<Shared>,
    device: Option<axum::Extension<crate::auth::PairedDevice>>,
    Json(req): Json<PowerRequest>,
) -> ApiResult<PowerResponse> {
    let is_tv = device
        .as_ref()
        .is_some_and(|d| d.0.role == crate::auth::DeviceRole::Tv);
    if is_tv && !req.action.allowed_for_tv() {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "A TV can sleep, lock or shut down the PC, not restart it".into(),
        ));
    }
    if !req.action.needs_confirm() {
        match req.action {
            PowerAction::Sleep => sleep_pc()?,
            _ => lock_pc()?,
        }
        return Ok(Json(PowerResponse {
            done: true,
            confirm: None,
            warning: None,
        }));
    }
    let now = Utc::now();
    if let Some(token) = req.confirm {
        let pending = PENDING_POWER
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .take();
        if !confirmation_valid(pending, &token, req.action, now) {
            return Err(ApiError(
                StatusCode::CONFLICT,
                "That confirmation expired; try again".into(),
            ));
        }
        shutdown(req.action)?;
        return Ok(Json(PowerResponse {
            done: true,
            confirm: None,
            warning: None,
        }));
    }
    let (downloading, installing) = (0, 0);
    let token = format!("{:016x}", rand::random::<u64>());
    *PENDING_POWER.lock().unwrap_or_else(|e| e.into_inner()) = Some((
        token.clone(),
        req.action,
        now + chrono::Duration::seconds(CONFIRM_SECONDS),
    ));
    Ok(Json(PowerResponse {
        done: false,
        confirm: Some(token),
        warning: Some(power_warning(req.action, downloading, installing)),
    }))
}

#[cfg(windows)]
fn lock_pc() -> Result<(), ApiError> {
    // SAFETY: LockWorkStation has no preconditions; it needs the user's session,
    // which Kynthos runs in.
    unsafe { windows::Win32::System::Shutdown::LockWorkStation() }.map_err(internal)
}

#[cfg(not(windows))]
fn lock_pc() -> Result<(), ApiError> {
    Err(internal("Lock is Windows only"))
}

/// Puts the PC in standby (S0 low power idle or S3), never hibernate: the API call asks for
/// sleep with no force, and runs a moment later so this answer reaches the caller first.
#[cfg(windows)]
fn sleep_pc() -> Result<(), ApiError> {
    std::thread::Builder::new()
        .name("kynthos-sleep".into())
        .spawn(|| {
            std::thread::sleep(std::time::Duration::from_secs(SLEEP_DELAY_SECONDS));
            // The Mobile Hotspot blocks real sleep (Away Mode only): stop it, restore on resume.
            crate::hotspot_sleep::prepare_for_sleep();
            // SAFETY: SetSuspendState has no pointer arguments; (false, false, false) means
            // sleep, not hibernate, and do not force.
            let _ = unsafe { windows::Win32::System::Power::SetSuspendState(false, false, false) };
        })
        .map(|_| ())
        .map_err(internal)
}

#[cfg(not(windows))]
fn sleep_pc() -> Result<(), ApiError> {
    Err(internal("Sleep is Windows only"))
}

fn shutdown(action: PowerAction) -> Result<(), ApiError> {
    let flag = if action == PowerAction::Restart {
        "/r"
    } else {
        "/s"
    };
    let status = std::process::Command::new(system_exe("shutdown.exe"))
        .args([
            flag,
            "/t",
            &POWER_DELAY_SECONDS.to_string(),
            "/c",
            "Requested from Kynthos",
        ])
        .status()
        .map_err(internal)?;
    if !status.success() {
        return Err(internal(format!("shutdown.exe answered {status}")));
    }
    Ok(())
}

// ---------------------------------------------------------------- Info

/// `GET /pc/info`: what the TV needs to wake this PC (Wake on LAN) and to know it is awake.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PcInfo {
    app_version: String,
    /// The Kynthos id of this PC (`host_id`).
    pc_id: String,
    /// The Windows computer name, read now.
    pc_name: String,
    /// `laptop` or `desktop`.
    kind: &'static str,
    /// Every address a device may use (`docs/connection-core-spec.md`).
    endpoints: Vec<crate::identity::EndpointView>,
    /// Wake adapters: `home` ones can wake the PC for phones, `link` ones only for a relay.
    adapters: Vec<WakeAdapterInfo>,
    lan_ips: Vec<String>,
    /// MAC addresses of the `home` adapters, `AA:BB:CC:DD:EE:FF`.
    mac_addresses: Vec<String>,
    /// Directed IPv4 broadcast addresses of the `home` adapters.
    broadcast: Vec<String>,
    /// Always true: a sleeping PC cannot answer.
    awake: bool,
    /// Can this PC be woken over the network? `true`, `false`, or `null` when unknown.
    can_wake: Option<bool>,
    /// Why, as a short code: `ok`, `no_adapter`, `adapter_unsupported`, `wol_disabled`,
    /// `modern_standby`, `modern_standby_connected`, `wifi_only`, `sleep_unknown`.
    can_wake_reason: &'static str,
    /// Extra facts: `hibernate_available`, `fast_startup_available`.
    wake_notes: Vec<&'static str>,
    /// The home-server wake relay settings (`{urls, pc, token}`), or null when not set up.
    /// Only for paired devices: this route needs a token.
    wake_relay: Option<crate::wake_relay::WakeRelayView>,
}

/// One adapter that could wake this PC, as listed in `adapters`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
struct WakeAdapterInfo {
    mac: String,
    role: Role,
    /// Directed IPv4 broadcast address of the adapter's network.
    broadcast: String,
    /// Magic Packet wake is on (`Some(true)`), off (`Some(false)`) or Windows did not say.
    #[serde(skip_serializing_if = "Option::is_none")]
    wake_armed: Option<bool>,
}

/// The adapters worth listing for wake: `home` and `link`, one entry per MAC. A link adapter is
/// listed for a wake relay on that wire but never counts for phones. `wake` is what PowerShell
/// reported (matched by MAC to say whether wake is armed).
fn wake_adapters(
    endpoints: &[Endpoint],
    wake: &[kynthos_setup::wake::WakeAdapter],
) -> Vec<WakeAdapterInfo> {
    let mut out: Vec<WakeAdapterInfo> = Vec::new();
    for e in endpoints {
        if !matches!(e.role, Role::Home | Role::Link)
            || e.mac.is_empty()
            || out.iter().any(|a| a.mac == e.mac)
        {
            continue;
        }
        let armed = wake
            .iter()
            .find(|w| w.mac.eq_ignore_ascii_case(&e.mac))
            .and_then(|w| match w.wake_on_magic_packet.as_str() {
                "Enabled" => Some(true),
                "Disabled" => Some(false),
                _ => None,
            });
        out.push(WakeAdapterInfo {
            mac: e.mac.clone(),
            role: e.role,
            broadcast: adapters::broadcast_of(e.ip, e.prefix).to_string(),
            wake_armed: armed,
        });
    }
    out
}

/// The MACs and broadcast addresses sent to the TV (`mac_addresses`, `broadcast`): `home`
/// adapters only, so a cable to another PC or the hotspot never gets a Magic Packet from a phone.
fn wake_targets(listed: &[WakeAdapterInfo]) -> (Vec<String>, Vec<String>) {
    let mut macs: Vec<String> = Vec::new();
    let mut broadcast: Vec<String> = Vec::new();
    for a in listed.iter().filter(|a| a.role == Role::Home) {
        macs.push(a.mac.clone());
        broadcast.push(a.broadcast.clone());
    }
    macs.sort();
    macs.dedup();
    broadcast.sort();
    broadcast.dedup();
    (macs, broadcast)
}

/// The PowerShell wake rows that belong to a `home` adapter (what the verdict may look at).
fn home_wake_rows(
    listed: &[WakeAdapterInfo],
    wake: &[kynthos_setup::wake::WakeAdapter],
) -> Vec<kynthos_setup::wake::WakeAdapter> {
    wake.iter()
        .filter(|w| {
            listed
                .iter()
                .any(|a| a.role == Role::Home && a.mac.eq_ignore_ascii_case(&w.mac))
        })
        .cloned()
        .collect()
}

/// How long the sleep type is remembered (it changes only when someone edits power settings).
const SLEEP_CACHE: std::time::Duration = std::time::Duration::from_secs(600);

type SleepCache = Mutex<Option<(std::time::Instant, kynthos_setup::wake_check::SleepStates)>>;

async fn sleep_states() -> kynthos_setup::wake_check::SleepStates {
    static CACHE: SleepCache = Mutex::new(None);
    if let Some((at, found)) = *CACHE.lock().unwrap_or_else(|e| e.into_inner())
        && at.elapsed() < SLEEP_CACHE
    {
        return found;
    }
    let found = tokio::task::spawn_blocking(kynthos_setup::wake_check::read_sleep_states)
        .await
        .unwrap_or_default();
    if found.known {
        *CACHE.lock().unwrap_or_else(|e| e.into_inner()) = Some((std::time::Instant::now(), found));
    }
    found
}

/// The physical network cards as Windows reports them (empty when PowerShell fails).
async fn read_adapters() -> Vec<kynthos_setup::wake::WakeAdapter> {
    tokio::task::spawn_blocking(kynthos_setup::wake::read_adapters)
        .await
        .ok()
        .and_then(Result::ok)
        .unwrap_or_default()
}

async fn info(
    State(state): State<Shared>,
    device: Option<axum::Extension<crate::auth::PairedDevice>>,
) -> ApiResult<PcInfo> {
    let lan_ips = crate::network::lan_ipv4()
        .iter()
        .map(ToString::to_string)
        .collect();
    if device.is_some_and(|d| d.is_guest()) {
        // A guest learns who this PC is, and nothing about waking it or reaching it from away.
        return Ok(Json(PcInfo {
            app_version: state.app.package_info().version.to_string(),
            pc_id: state.pair.info.host_id.clone(),
            pc_name: crate::identity::computer_name(),
            kind: crate::identity::pc_kind(),
            endpoints: crate::identity::home_endpoints(&state.pair),
            adapters: Vec::new(),
            lan_ips,
            mac_addresses: Vec::new(),
            broadcast: Vec::new(),
            awake: true,
            can_wake: Some(false),
            can_wake_reason: "no_adapter",
            wake_notes: Vec::new(),
            wake_relay: None,
        }));
    }
    let wake = read_adapters().await;
    let found = adapters::snapshot();
    let listed = wake_adapters(&found, &wake);
    let (mac_addresses, broadcast) = wake_targets(&listed);
    let verdict =
        kynthos_setup::wake_check::verdict(&home_wake_rows(&listed, &wake), sleep_states().await);
    Ok(Json(PcInfo {
        can_wake: verdict.can_wake,
        can_wake_reason: verdict.reason,
        wake_notes: verdict.notes,
        app_version: state.app.package_info().version.to_string(),
        pc_id: state.pair.info.host_id.clone(),
        pc_name: crate::identity::computer_name(),
        kind: crate::identity::pc_kind(),
        endpoints: crate::identity::live_endpoints(&state.pair),
        lan_ips,
        mac_addresses,
        broadcast,
        adapters: listed,
        awake: true,
        wake_relay: crate::wake_relay::view(),
    }))
}

// ---------------------------------------------------------------- Inbox

#[derive(Debug, Clone, Serialize, Deserialize)]
struct InboxEntry {
    href: String,
    title: String,
    #[serde(default)]
    img: String,
    /// The sending device.
    from: String,
    at: DateTime<Utc>,
}

fn inbox_path() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id())
        .join("remote")
        .join("inbox.json")
}

fn read_inbox() -> Vec<InboxEntry> {
    std::fs::read(inbox_path())
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or_default()
}

fn write_inbox(entries: &[InboxEntry]) -> std::io::Result<()> {
    let path = inbox_path();
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let tmp = path.with_extension("json.new");
    std::fs::write(&tmp, serde_json::to_vec_pretty(entries)?)?;
    std::fs::rename(tmp, path)
}

async fn inbox() -> ApiResult<Vec<InboxEntry>> {
    Ok(Json(read_inbox()))
}

#[derive(Deserialize)]
struct InboxRequest {
    href: String,
    title: String,
    #[serde(default)]
    img: String,
}

async fn add_to_inbox(
    State(state): State<Shared>,
    device: Option<axum::Extension<crate::auth::PairedDevice>>,
    Json(req): Json<InboxRequest>,
) -> ApiResult<serde_json::Value> {
    if !req.href.starts_with("https://") {
        return Err(ApiError(StatusCode::BAD_REQUEST, "Not a game page".into()));
    }
    let mut entries = read_inbox();
    entries.retain(|e| e.href != req.href);
    let entry = InboxEntry {
        href: req.href,
        title: req.title.chars().take(200).collect(),
        img: req.img,
        from: device
            .map(|d| d.0.name.clone())
            .unwrap_or_else(|| "TV".into()),
        at: Utc::now(),
    };
    entries.insert(0, entry.clone());
    entries.truncate(INBOX_MAX);
    write_inbox(&entries).map_err(internal)?;
    let _ = state.app.emit("inbox::added", &entry.title);
    Ok(Json(serde_json::json!({ "ok": true })))
}

async fn clear_inbox() -> ApiResult<serde_json::Value> {
    write_inbox(&[]).map_err(internal)?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn power_warnings_say_what_would_be_interrupted() {
        assert_eq!(
            power_warning(PowerAction::Restart, 0, 0),
            "The PC will restart in 15 seconds."
        );
        let w = power_warning(PowerAction::Shutdown, 1, 2);
        assert!(w.contains("shut down"), "{w}");
        assert!(w.contains("1 download will pause"), "{w}");
        assert!(w.contains("2 installs will be interrupted"), "{w}");
        assert!(w.ends_with("Kynthos cannot turn it back on."), "{w}");
    }

    #[test]
    fn power_actions_parse_in_lower_case() {
        for (word, action) in [
            ("lock", PowerAction::Lock),
            ("sleep", PowerAction::Sleep),
            ("restart", PowerAction::Restart),
            ("shutdown", PowerAction::Shutdown),
        ] {
            let req: PowerRequest = serde_json::from_str(&format!(r#"{{"action":"{word}"}}"#))
                .expect("a known action parses");
            assert_eq!(req.action, action);
            assert!(req.confirm.is_none());
        }
        assert!(serde_json::from_str::<PowerRequest>(r#"{"action":"hibernate"}"#).is_err());
        assert!(serde_json::from_str::<PowerRequest>(r#"{"action":"Sleep"}"#).is_err());
    }

    #[test]
    fn only_restart_and_shutdown_need_confirmation() {
        assert!(!PowerAction::Lock.needs_confirm());
        assert!(!PowerAction::Sleep.needs_confirm());
        assert!(PowerAction::Restart.needs_confirm());
        assert!(PowerAction::Shutdown.needs_confirm());
    }

    #[test]
    fn a_tv_may_sleep_lock_and_shut_down_but_not_restart() {
        assert!(PowerAction::Sleep.allowed_for_tv());
        assert!(PowerAction::Lock.allowed_for_tv());
        assert!(PowerAction::Shutdown.allowed_for_tv());
        assert!(!PowerAction::Restart.allowed_for_tv());
        // Shut down keeps its confirmation for everyone, a TV included.
        assert!(PowerAction::Shutdown.needs_confirm());
    }

    #[test]
    fn a_confirmation_matches_token_action_and_time() {
        let now = Utc::now();
        let later = now + chrono::Duration::seconds(CONFIRM_SECONDS);
        let pending = || Some(("tok".to_string(), PowerAction::Restart, later));
        assert!(confirmation_valid(
            pending(),
            "tok",
            PowerAction::Restart,
            now
        ));
        assert!(!confirmation_valid(
            pending(),
            "bad",
            PowerAction::Restart,
            now
        ));
        assert!(!confirmation_valid(
            pending(),
            "tok",
            PowerAction::Shutdown,
            now
        ));
        assert!(!confirmation_valid(
            pending(),
            "tok",
            PowerAction::Sleep,
            now
        ));
        let after = later + chrono::Duration::seconds(1);
        assert!(!confirmation_valid(
            pending(),
            "tok",
            PowerAction::Restart,
            after
        ));
        assert!(!confirmation_valid(None, "tok", PowerAction::Restart, now));
    }

    fn adapter(name: &str, desc: &str, up: bool, mac: &str) -> kynthos_setup::wake::WakeAdapter {
        kynthos_setup::wake::WakeAdapter {
            name: name.into(),
            description: desc.into(),
            connected: up,
            mac: mac.into(),
            wake_on_magic_packet: "Enabled".into(),
            wake_on_pattern: "Enabled".into(),
        }
    }

    fn endpoint(ip: [u8; 4], prefix: u8, role: Role, mac: &str) -> Endpoint {
        Endpoint {
            ip: std::net::Ipv4Addr::from(ip),
            prefix,
            role,
            adapter: "x".into(),
            mac: mac.into(),
            category: None,
            iface_id: 0,
            served: role != Role::Link,
        }
    }

    fn real_machine() -> Vec<Endpoint> {
        vec![
            endpoint([192, 168, 1, 101], 24, Role::Home, "AA:BB:CC:00:11:22"),
            endpoint([192, 168, 137, 1], 24, Role::Hotspot, "AA:BB:CC:00:11:23"),
            endpoint([100, 64, 0, 20], 32, Role::Tailscale, ""),
            endpoint([10, 10, 10, 1], 24, Role::Link, "AA:BB:CC:33:44:55"),
        ]
    }

    #[test]
    fn wake_lists_home_and_link_but_phones_get_only_home() {
        let wake = vec![
            adapter("Wi-Fi", "MediaTek", true, "AA:BB:CC:00:11:22"),
            kynthos_setup::wake::WakeAdapter {
                wake_on_magic_packet: "Disabled".into(),
                ..adapter("Ethernet", "Realtek", true, "AA:BB:CC:33:44:55")
            },
        ];
        let listed = wake_adapters(&real_machine(), &wake);
        assert_eq!(listed.len(), 2);
        assert_eq!(listed[0].role, Role::Home);
        assert_eq!(listed[0].broadcast, "192.168.1.255");
        assert_eq!(listed[0].wake_armed, Some(true));
        assert_eq!(listed[1].role, Role::Link);
        assert_eq!(listed[1].broadcast, "10.10.10.255");
        assert_eq!(listed[1].wake_armed, Some(false));
        let (macs, broadcast) = wake_targets(&listed);
        assert_eq!(macs, vec!["AA:BB:CC:00:11:22"]);
        assert_eq!(broadcast, vec!["192.168.1.255"]);
        let rows = home_wake_rows(&listed, &wake);
        assert_eq!(rows.len(), 1, "the verdict never sees the link adapter");
        assert_eq!(rows[0].mac, "AA:BB:CC:00:11:22");
    }

    #[test]
    fn a_pc_with_only_a_link_cannot_wake_for_phones() {
        let only_link = [endpoint(
            [10, 10, 10, 1],
            24,
            Role::Link,
            "AA:BB:CC:33:44:55",
        )];
        let wake = vec![adapter("Ethernet", "Realtek", true, "AA:BB:CC:33:44:55")];
        let listed = wake_adapters(&only_link, &wake);
        assert_eq!(listed.len(), 1);
        assert!(wake_targets(&listed).0.is_empty());
        let rows = home_wake_rows(&listed, &wake);
        assert!(rows.is_empty());
        let v = kynthos_setup::wake_check::verdict(&rows, Default::default());
        assert_ne!(v.can_wake, Some(true));
    }

    #[test]
    fn wake_armed_is_left_out_when_windows_did_not_say() {
        let mut w = adapter("Wi-Fi", "MediaTek", true, "AA:BB:CC:00:11:22");
        w.wake_on_magic_packet = "Unknown".into();
        let listed = wake_adapters(&real_machine(), &[w]);
        let json = serde_json::to_value(&listed[0]).unwrap();
        assert!(json.get("wakeArmed").is_none());
        assert_eq!(json["role"], "home");
    }

    fn drive(root: &str) -> kynthos_config::games_root::Drive {
        kynthos_config::games_root::Drive {
            root: PathBuf::from(root),
            free_bytes: 1,
        }
    }

    #[test]
    fn every_fixed_drive_is_listed_not_just_c_and_d() {
        let roots = roots_of(&[drive("C:\\"), drive("E:\\"), drive("G:\\")]);
        assert_eq!(roots, vec!["C:\\", "E:\\", "G:\\"]);
    }

    #[test]
    fn no_listed_drive_falls_back_to_the_system_drive() {
        assert_eq!(roots_of(&[]), vec!["C:\\"]);
    }

    #[test]
    fn the_system_drive_is_a_letter_and_colon() {
        assert_eq!(system_drive_from(Some("C:")), "C:");
        assert_eq!(system_drive_from(Some("d:\\")), "D:");
        assert_eq!(system_drive_from(None), "C:");
        assert_eq!(system_drive_from(Some("..")), "C:");
        assert_eq!(system_drive_from(Some("1:")), "C:");
        assert_eq!(system_drive_from(Some("")), "C:");
    }

    #[test]
    fn health_carries_the_system_drive_field() {
        let h = Health {
            drives: vec![],
            system_drive: "C:".into(),
            downloading: 0,
            queued: 0,
            installing: 0,
            idle_seconds: None,
        };
        assert_eq!(serde_json::to_value(h).unwrap()["systemDrive"], "C:");
    }

    #[test]
    fn windows_programs_come_from_system32() {
        let p = system_exe("shutdown.exe");
        assert!(p.is_absolute());
        assert!(p.to_string_lossy().to_lowercase().contains("system32"));
    }

    #[test]
    fn only_windows_scaling_steps_are_accepted() {
        assert!(SCALES.contains(&175) && SCALES.contains(&0));
        assert!(!SCALES.contains(&130));
    }
}
