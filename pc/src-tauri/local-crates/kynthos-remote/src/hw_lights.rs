//! PC lights through OpenRGB: who owns the lights, the colour and effect maths, and the engine
//! that keeps the lights as the settings say (also while the PC sleeps and per game).
//!
//! Only one program may drive the RGB chip. On a PC with Gigabyte Control Center, that program
//! owns it until the user runs the one-time takeover (stops its RGB services, starts OpenRGB).

use crate::hw_effects::{DevicePlan, Part, plan_all, plan_device, wanted};
use crate::hw_settings::LightSettings;
use crate::lights::direct::{
    DeviceDriveMode, DirectDriver, decide_device_mode, hardware_device_params,
};
use crate::lights::engine_bridge::EngineResolved;
use crate::lights::save_look::save_look_to_devices;
use crate::lights::screen_match::ScreenMatchController;
use crate::lights::zones::{ZonePart, discover_zones, set_live_devices};
use crate::openrgb::{DEVICE_TYPE_GPU, Device, OpenRgb, RgbError, SDK_PORT};
use std::collections::HashMap;
use std::net::{Ipv4Addr, SocketAddr};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};
use tokio::sync::Notify;

/// Vendor programs that drive the lights of Gigabyte boards.
/// `GCC` and `GBT_DL_LIB` are Gigabyte Control Center; the other two are the older RGB programs.
pub const VENDOR_PROCESSES: [&str; 4] = [
    "GCC",
    "GBT_DL_LIB",
    "GBT_RGB_Sync_Control",
    "GBT_rgbMotherboard_UC",
];
/// Windows services of the older Gigabyte RGB programs (stopped and set to manual).
const VENDOR_SERVICES: [&str; 2] = ["GBT_RGB_Sync_Control", "GBT_rgbMotherboard_UC"];
/// The scheduled task that starts Gigabyte Control Center at logon (disabled, not removed).
const VENDOR_TASKS: [&str; 1] = ["GCC"];
/// Under `%ProgramData%`: what the takeover changed, so the hand-back restores exactly that.
const TAKEOVER_RECORD: &str = r"Kynthos\lights-takeover.json";
const OPENRGB_PROCESS: &str = "OpenRGB";
/// How often the engine looks again (for the night window, a lost connection). The lights run
/// their own effects, so nothing is sent between changes.
const IDLE_STEP: Duration = Duration::from_secs(5);

#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize, serde::Deserialize, specta::Type)]
#[serde(rename_all = "lowercase")]
pub enum Owner {
    /// Kynthos drives the lights through OpenRGB.
    Kynthos,
    /// Another program (Gigabyte Control Center) has them: setup needed.
    Vendor,
    /// Nothing that can drive the lights is on this PC.
    None,
}

/// Who owns the lights, from what was found on the PC.
pub fn decide_owner(sdk_reachable: bool, vendor_running: bool, openrgb_installed: bool) -> Owner {
    if vendor_running {
        Owner::Vendor
    } else if sdk_reachable || openrgb_installed {
        Owner::Kynthos
    } else {
        Owner::None
    }
}

/// Process names from `tasklist /FO CSV /NH` output, without the `.exe`.
pub fn process_names(tasklist_csv: &str) -> Vec<String> {
    tasklist_csv
        .lines()
        .filter_map(|l| l.trim().strip_prefix('"'))
        .filter_map(|l| l.split('"').next())
        .map(|n| {
            n.trim_end_matches(".exe")
                .trim_end_matches(".EXE")
                .to_string()
        })
        .collect()
}

pub fn any_running(names: &[String], wanted: &[&str]) -> bool {
    names
        .iter()
        .any(|n| wanted.iter().any(|w| n.eq_ignore_ascii_case(w)))
}

/// What a quick look at the PC found.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Found {
    pub sdk_reachable: bool,
    pub vendor_running: bool,
    pub openrgb_running: bool,
    pub openrgb_installed: bool,
}

pub fn openrgb_exe() -> Option<PathBuf> {
    let mut roots: Vec<PathBuf> = ["ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA"]
        .iter()
        .filter_map(std::env::var_os)
        .map(PathBuf::from)
        .collect();
    roots.push(PathBuf::from(r"C:\Software"));
    roots.push(PathBuf::from(r"C:\Programs"));
    roots.iter().find_map(|root| {
        [
            root.join("OpenRGB").join("OpenRGB.exe"),
            root.join("Programs").join("OpenRGB").join("OpenRGB.exe"),
        ]
        .into_iter()
        .find(|p| p.exists())
    })
}

fn tasklist() -> Vec<String> {
    crate::pc_live::run_hidden(
        &kynthos_setup::elevate::system32_dir()
            .join("tasklist.exe")
            .to_string_lossy(),
        &["/FO", "CSV", "/NH"],
    )
    .map(|t| process_names(&t))
    .unwrap_or_default()
}

pub fn sdk_addr() -> SocketAddr {
    SocketAddr::from((Ipv4Addr::LOCALHOST, SDK_PORT))
}

pub fn sdk_reachable() -> bool {
    std::net::TcpStream::connect_timeout(&sdk_addr(), Duration::from_millis(400)).is_ok()
}

/// Looks at the PC (blocking, about a tenth of a second).
pub fn look() -> Found {
    let names = tasklist();
    Found {
        sdk_reachable: sdk_reachable(),
        vendor_running: any_running(&names, &VENDOR_PROCESSES),
        openrgb_running: any_running(&names, &[OPENRGB_PROCESS]),
        openrgb_installed: openrgb_exe().is_some(),
    }
}

// ------------------------------------------------------------------ takeover scripts

fn ps_list(names: &[&str]) -> String {
    names
        .iter()
        .map(|n| format!("'{n}'"))
        .collect::<Vec<_>>()
        .join(",")
}

const TAKEOVER_PS: &str = r#"$ErrorActionPreference = 'SilentlyContinue'
$file = Join-Path $env:ProgramData '@RECORD@'
New-Item -ItemType Directory -Force -Path (Split-Path $file) | Out-Null
$tasks = @(); $services = @()
if (Test-Path $file) {
  $old = Get-Content $file -Raw | ConvertFrom-Json
  $tasks = @($old.tasks | Where-Object { $_ }); $services = @($old.services | Where-Object { $_ })
}
foreach ($t in @(Get-ScheduledTask | Where-Object { @(@TASKS@) -contains $_.TaskName })) {
  if ($t.State -ne 'Disabled') {
    $tasks += [pscustomobject]@{ path = $t.TaskPath; name = $t.TaskName }
    Disable-ScheduledTask -TaskPath $t.TaskPath -TaskName $t.TaskName | Out-Null
  }
}
foreach ($s in @(Get-CimInstance Win32_Service | Where-Object { @(@SERVICES@) -contains $_.Name })) {
  if ($s.StartMode -eq 'Auto') {
    $services += [pscustomobject]@{ name = $s.Name }
    Set-Service -Name $s.Name -StartupType Manual
  }
  Stop-Service -Name $s.Name -Force
}
@{ tasks = $tasks; services = $services } | ConvertTo-Json -Depth 4 | Set-Content -Path $file -Encoding UTF8
Get-Process -Name @PROCS@ | Stop-Process -Force
"#;

const HANDBACK_PS: &str = r#"$ErrorActionPreference = 'SilentlyContinue'
$file = Join-Path $env:ProgramData '@RECORD@'
if (Test-Path $file) {
  $rec = Get-Content $file -Raw | ConvertFrom-Json
  foreach ($t in @($rec.tasks | Where-Object { $_ })) {
    Enable-ScheduledTask -TaskPath $t.path -TaskName $t.name | Out-Null
  }
  foreach ($s in @($rec.services | Where-Object { $_ })) {
    Set-Service -Name $s.name -StartupType Automatic
    Start-Service -Name $s.name
  }
  Remove-Item $file -Force
}
foreach ($t in @(Get-ScheduledTask | Where-Object { @(@TASKS@) -contains $_.TaskName -and $_.State -ne 'Disabled' })) {
  Start-ScheduledTask -TaskPath $t.TaskPath -TaskName $t.TaskName
}
"#;

fn fill_script(template: &str) -> String {
    template
        .replace("@RECORD@", TAKEOVER_RECORD)
        .replace("@TASKS@", &ps_list(&VENDOR_TASKS))
        .replace("@SERVICES@", &ps_list(&VENDOR_SERVICES))
        .replace("@PROCS@", &ps_list(&VENDOR_PROCESSES))
}

/// Runs as administrator: stops the vendor RGB programs and keeps them from starting at login
/// without uninstalling anything. It disables only the autostart entries it finds enabled (the
/// scheduled task "GCC", the older RGB services) and records them in the takeover record. A
/// second run keeps what the first one recorded.
pub fn takeover_script() -> String {
    fill_script(TAKEOVER_PS)
}

/// Runs as administrator: undoes exactly what the takeover recorded, then starts Gigabyte
/// Control Center again.
pub fn handback_script() -> String {
    fill_script(HANDBACK_PS)
}

/// UTF-16 little endian base64, what `powershell -EncodedCommand` wants.
pub fn encode_command(script: &str) -> String {
    let bytes: Vec<u8> = script
        .encode_utf16()
        .flat_map(|u| u.to_le_bytes())
        .collect();
    base64_encode(&bytes)
}

fn base64_encode(data: &[u8]) -> String {
    const T: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::new();
    for chunk in data.chunks(3) {
        let n = chunk
            .iter()
            .enumerate()
            .fold(0u32, |a, (i, b)| a | u32::from(*b) << (16 - 8 * i));
        for i in 0..4 {
            if i <= chunk.len() {
                out.push(T[((n >> (18 - 6 * i)) & 63) as usize] as char);
            } else {
                out.push('=');
            }
        }
    }
    out
}

/// Starts a hidden PowerShell that asks Windows for administrator rights (the PC shows its own
/// confirm prompt) and runs `script` there. Does not wait for the answer.
pub fn run_elevated(script: &str) -> Result<(), String> {
    let inner = encode_command(script);
    let outer = format!(
        "Start-Process -FilePath powershell -Verb RunAs -WindowStyle Hidden -ArgumentList \
         '-NoProfile','-EncodedCommand','{inner}'"
    );
    let mut cmd = std::process::Command::new(kynthos_setup::elevate::powershell_exe());
    cmd.args(["-NoProfile", "-WindowStyle", "Hidden", "-Command", &outer]);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000);
    }
    cmd.spawn()
        .map(|_| ())
        .map_err(|e| format!("Could not ask Windows for permission: {e}"))
}

struct SpawnedOpenRgb {
    pid: u32,
    child: std::process::Child,
}

static STARTED_OPENRGB: OnceLock<Mutex<Option<SpawnedOpenRgb>>> = OnceLock::new();

fn started_openrgb_store() -> &'static Mutex<Option<SpawnedOpenRgb>> {
    STARTED_OPENRGB.get_or_init(|| Mutex::new(None))
}

/// True when Kynthos itself spawned an OpenRGB process that is still running.
pub fn kynthos_started_openrgb() -> bool {
    let mut g = started_openrgb_store()
        .lock()
        .unwrap_or_else(|e| e.into_inner());
    let Some(entry) = g.as_mut() else {
        return false;
    };
    match entry.child.try_wait() {
        Ok(None) => true,
        Ok(Some(_)) | Err(_) => {
            *g = None;
            false
        }
    }
}

/// PID of the currently running OpenRGB process spawned by Kynthos, if any.
pub fn started_openrgb_pid() -> Option<u32> {
    let mut g = started_openrgb_store()
        .lock()
        .unwrap_or_else(|e| e.into_inner());
    let entry = g.as_mut()?;
    match entry.child.try_wait() {
        Ok(None) => Some(entry.pid),
        Ok(Some(_)) | Err(_) => {
            *g = None;
            None
        }
    }
}

/// Stops ONLY the OpenRGB process that Kynthos itself spawned (by its recorded PID, never by
/// process name). Returns `Some(pid)` if a running process was stopped.
pub fn stop_started_openrgb() -> Option<u32> {
    let mut entry = started_openrgb_store()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .take()?;
    match entry.child.try_wait() {
        Ok(Some(_)) => None,
        Ok(None) | Err(_) => {
            let pid = entry.pid;
            let _ = entry.child.kill();
            let _ = entry.child.wait();
            Some(pid)
        }
    }
}

/// Consecutive "OpenRGB is not answering" failures before restarting a Kynthos-started OpenRGB.
pub const UNREACHABLE_RESTART_THRESHOLD: u32 = 3;
/// Wait between unreachable probes once OpenRGB stopped answering (~10 s apart).
pub const UNREACHABLE_RETRY_WAIT: Duration = Duration::from_secs(10);
/// Minimum cooldown between Kynthos-initiated OpenRGB restarts so it cannot loop tightly.
pub const OPENRGB_RESTART_COOLDOWN: Duration = Duration::from_secs(60);

/// Decision for handling consecutive OpenRGB "not answering" failures.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum UnreachableAction {
    None,
    Restart,
    ReportOnly,
}

/// Pure decision: restart only after 3 consecutive unreachable answers, only when Kynthos itself
/// started OpenRGB, and never faster than `OPENRGB_RESTART_COOLDOWN`.
pub fn decide_unreachable_action(
    consecutive_failures: u32,
    started_by_kynthos: bool,
    since_last_restart: Option<Duration>,
) -> UnreachableAction {
    if consecutive_failures < UNREACHABLE_RESTART_THRESHOLD {
        return UnreachableAction::None;
    }
    if !started_by_kynthos {
        return UnreachableAction::ReportOnly;
    }
    if since_last_restart.is_some_and(|elapsed| elapsed < OPENRGB_RESTART_COOLDOWN) {
        return UnreachableAction::ReportOnly;
    }
    UnreachableAction::Restart
}

/// Wait before the next unreachable probe: quick on the very first startup try, then 10 s apart.
pub(crate) fn unreachable_retry_wait(failures: u32, has_connected: bool) -> Duration {
    if !has_connected && failures <= 1 {
        RECONNECT_WAIT
    } else {
        UNREACHABLE_RETRY_WAIT
    }
}

/// Starts OpenRGB with its SDK server on (the lights stay controllable without its window).
pub fn start_openrgb() -> Result<(), String> {
    let exe = openrgb_exe().ok_or_else(|| {
        "OpenRGB is not installed on this PC. Install OpenRGB 1.0 or newer first.".to_string()
    })?;
    let mut cmd = std::process::Command::new(exe);
    cmd.args(["--server", "--startminimized"]);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000);
    }
    let child = cmd
        .spawn()
        .map_err(|e| format!("OpenRGB would not start: {e}"))?;
    let pid = child.id();
    tracing::info!("lights: spawned OpenRGB (pid {pid})");
    *started_openrgb_store()
        .lock()
        .unwrap_or_else(|e| e.into_inner()) = Some(SpawnedOpenRgb { pid, child });
    Ok(())
}

static HANDED_BACK: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
const KEEPER_STEP: Duration = Duration::from_secs(10);
const KEEPER_AFTER_START: Duration = Duration::from_secs(20);

/// After a hand-back the keeper leaves OpenRGB closed; a takeover lets it run again.
pub fn set_handed_back(handed_back: bool) {
    HANDED_BACK.store(handed_back, std::sync::atomic::Ordering::SeqCst);
}

pub fn is_handed_back() -> bool {
    HANDED_BACK.load(std::sync::atomic::Ordering::SeqCst)
}

/// True while a board repair has OpenRGB closed: nothing else may start it or connect to it.
static REPAIRING: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

fn repairing() -> bool {
    REPAIRING.load(std::sync::atomic::Ordering::SeqCst)
}

/// Pauses the engine and the keeper while it lives; dropping it lets them go and repaints.
pub(crate) struct RepairPause(LightsEngine);

impl Drop for RepairPause {
    fn drop(&mut self) {
        self.0.forget_connection();
        REPAIRING.store(false, std::sync::atomic::Ordering::SeqCst);
        self.0.wake_now();
    }
}

/// Whether Kynthos should start OpenRGB now: it is installed and the lights are Kynthos's (no
/// vendor app running, no hand-back), but nothing serves the SDK and no OpenRGB is running.
pub fn should_start_openrgb(f: &Found, handed_back: bool) -> bool {
    !handed_back
        && f.openrgb_installed
        && !f.vendor_running
        && !f.sdk_reachable
        && !f.openrgb_running
}

/// Keeps OpenRGB running while the lights are Kynthos's: starts it at Kynthos start and again
/// whenever it exits. Call once.
pub fn spawn_openrgb_keeper() {
    tauri::async_runtime::spawn(async {
        loop {
            let handed_back = is_handed_back();
            let found = tauri::async_runtime::spawn_blocking(look).await;
            let mut wait = KEEPER_STEP;
            if let Ok(f) = found
                && !repairing()
                && should_start_openrgb(&f, handed_back)
            {
                match start_openrgb() {
                    Ok(()) => {
                        tracing::info!("lights: started OpenRGB (it was not running)");
                        wait = KEEPER_AFTER_START;
                    }
                    Err(m) => tracing::warn!("lights: could not start OpenRGB: {m}"),
                }
            }
            tokio::time::sleep(wait).await;
        }
    });
}

/// Closes OpenRGB (hand-back).
pub fn stop_openrgb() {
    *started_openrgb_store()
        .lock()
        .unwrap_or_else(|e| e.into_inner()) = None;
    let _ = crate::pc_live::run_hidden(
        &kynthos_setup::elevate::system32_dir()
            .join("taskkill.exe")
            .to_string_lossy(),
        &["/IM", "OpenRGB.exe", "/F"],
    );
}

// ------------------------------------------------------------------ colour from a picture

/// The most striking colour of a picture: bright, saturated pixels grouped by hue, the biggest
/// group's average wins. `None` for grey or very dark pictures.
pub fn dominant_color(img: &image::RgbaImage) -> Option<[u8; 3]> {
    const BINS: usize = 12;
    let small = image::imageops::thumbnail(img, 48, 48);
    let mut weight = [0f32; BINS];
    let mut sum = [[0f32; 3]; BINS];
    for p in small.pixels() {
        let [r, g, b, a] = p.0;
        if a < 128 {
            continue;
        }
        let (rf, gf, bf) = (
            f32::from(r) / 255.0,
            f32::from(g) / 255.0,
            f32::from(b) / 255.0,
        );
        let max = rf.max(gf).max(bf);
        let min = rf.min(gf).min(bf);
        let (v, s) = (max, if max == 0.0 { 0.0 } else { (max - min) / max });
        if s < 0.3 || v < 0.25 {
            continue;
        }
        let d = max - min;
        let h = if max == rf {
            ((gf - bf) / d).rem_euclid(6.0)
        } else if max == gf {
            (bf - rf) / d + 2.0
        } else {
            (rf - gf) / d + 4.0
        } * 60.0;
        let bin = ((h / 360.0 * BINS as f32) as usize).min(BINS - 1);
        let w = s * v;
        weight[bin] += w;
        sum[bin][0] += f32::from(r) * w;
        sum[bin][1] += f32::from(g) * w;
        sum[bin][2] += f32::from(b) * w;
    }
    let (best, total) = weight
        .iter()
        .enumerate()
        .max_by(|a, b| a.1.total_cmp(b.1))
        .map(|(i, w)| (i, *w))?;
    (total > 0.0).then(|| sum[best].map(|c| (c / total).round().clamp(0.0, 255.0) as u8))
}

// ------------------------------------------------------------------ engine

/// Minimal OpenRGB device identity cached for `lights::parts::discover_parts`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DiscoveredDevice {
    pub index: u32,
    pub name: String,
    pub device_type: u32,
}

/// Bumped by every path that changes what the lights should show (settings write, signal fire or
/// dismiss, Find it, streaming game, screen colour, `wake_now`), so `step_v2` re-resolves at once.
static LIGHTS_GENERATION: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

/// How often the look is re-resolved when nothing announced a change.
const RESOLVE_EVERY: Duration = Duration::from_millis(500);

pub fn bump_lights_generation() {
    LIGHTS_GENERATION.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
}

fn lights_generation() -> u64 {
    LIGHTS_GENERATION.load(std::sync::atomic::Ordering::SeqCst)
}

/// Whether the look must be resolved again: first time, something changed, or 500 ms passed.
pub(crate) fn should_resolve(
    last_gen: u64,
    gen_now: u64,
    last_resolve: Option<Instant>,
    now: Instant,
) -> bool {
    match last_resolve {
        None => true,
        Some(at) => gen_now != last_gen || now.saturating_duration_since(at) >= RESOLVE_EVERY,
    }
}

/// If a look change arrived while the engine was talking to OpenRGB, re-run at once.
pub(crate) fn effective_step_wait(
    next_wait: Duration,
    resolved_gen: u64,
    gen_now: u64,
) -> Duration {
    if gen_now != resolved_gen {
        Duration::ZERO
    } else {
        next_wait
    }
}

struct Inner {
    /// The last resolved look, reused between resolves, with when and at which generation.
    cached: Option<EngineResolved>,
    last_resolve: Option<Instant>,
    last_gen: u64,
    settings: LightSettings,
    game_color: Option<[u8; 3]>,
    screen_color: Option<[u8; 3]>,
    sleeping: bool,
    conn: Option<OpenRgb>,
    /// What each device was last told, so an unchanged state is sent once.
    last_sent: Option<Vec<DevicePlan>>,
    /// Per-device last sent hardware plan (used alongside Direct mode).
    last_hw_plans: HashMap<u32, DevicePlan>,
    /// Direct-mode frame buffers and timing state.
    direct: DirectDriver,
    /// No new connection before this moment (a server that is not ready is asked again later).
    next_connect: Instant,
    /// Consecutive "OpenRGB is not answering" connection failures.
    consecutive_unreachable: u32,
    /// True once OpenRGB answered with devices at least once.
    has_connected: bool,
    /// When Kynthos last restarted a Kynthos-started OpenRGB (cooldown guard).
    last_openrgb_restart: Option<Instant>,
    /// What was last logged about the link, so the log only shows changes.
    link_note: String,
    /// The parts that had a device when OpenRGB was last read.
    parts: Vec<Part>,
    /// Connected OpenRGB device metadata when last read.
    devices_info: Vec<DiscoveredDevice>,
    /// Full OpenRGB devices (with zones and modes) when last read.
    openrgb_devices: Vec<Device>,
}

type SettingsResolver = Arc<dyn Fn(&[DiscoveredDevice]) -> LightSettings + Send + Sync>;
type LookResolver =
    Arc<dyn Fn(&[Device], &[DiscoveredDevice], Option<[u8; 3]>) -> EngineResolved + Send + Sync>;

/// LEDs given to an addressable header that OpenRGB lists with none (3 fans of 12 LEDs).
const ARGB_HEADER_LEDS: u32 = 36;

/// How long to wait before asking OpenRGB again after it was unreachable or had no devices.
const RECONNECT_WAIT: Duration = Duration::from_secs(3);

/// Keeps the lights as wanted. Cheap when idle: it wakes for a change, and every few seconds to
/// reconnect or to check the night window. The effects themselves run inside the lights.
#[derive(Clone)]
pub struct LightsEngine {
    inner: Arc<Mutex<Inner>>,
    wake: Arc<Notify>,
    resolver: Option<SettingsResolver>,
    look_resolver: Option<LookResolver>,
    screen_match: ScreenMatchController,
}

impl LightsEngine {
    pub fn new(settings: LightSettings) -> Self {
        Self {
            inner: Arc::new(Mutex::new(Inner {
                cached: None,
                last_resolve: None,
                last_gen: 0,
                settings,
                game_color: None,
                screen_color: None,
                sleeping: false,
                conn: None,
                last_sent: None,
                last_hw_plans: HashMap::new(),
                direct: DirectDriver::new(),
                next_connect: Instant::now(),
                consecutive_unreachable: 0,
                has_connected: false,
                last_openrgb_restart: None,
                link_note: String::new(),
                parts: Vec::new(),
                devices_info: Vec::new(),
                openrgb_devices: Vec::new(),
            })),
            wake: Arc::new(Notify::new()),
            resolver: None,
            look_resolver: None,
            screen_match: ScreenMatchController::new(),
        }
    }

    pub fn new_with_resolver(settings: LightSettings, resolver: SettingsResolver) -> Self {
        let mut engine = Self::new(settings);
        engine.resolver = Some(resolver);
        engine
    }

    pub fn new_with_look_resolver(settings: LightSettings, resolver: LookResolver) -> Self {
        let mut engine = Self::new(settings);
        engine.look_resolver = Some(resolver);
        engine
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, Inner> {
        self.inner.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn wake_now(&self) {
        bump_lights_generation();
        self.wake.notify_one();
    }

    pub fn discovered_devices(&self) -> Vec<DiscoveredDevice> {
        self.lock().devices_info.clone()
    }

    pub fn set_settings(&self, settings: LightSettings) {
        bump_lights_generation();
        let mut g = self.lock();
        g.settings = settings;
        g.last_sent = None;
        g.last_hw_plans.clear();
        drop(g);
        self.wake.notify_one();
    }

    /// The colour of the game being streamed (`None` when no game or no match).
    pub fn set_game_color(&self, color: Option<[u8; 3]>) {
        bump_lights_generation();
        let mut g = self.lock();
        g.game_color = color;
        g.last_sent = None;
        g.last_hw_plans.clear();
        drop(g);
        self.wake.notify_one();
    }

    /// The faded colour from screen match (`None` when screen match is off).
    pub fn set_screen_color(&self, color: Option<[u8; 3]>) {
        bump_lights_generation();
        let mut g = self.lock();
        if g.screen_color != color {
            g.screen_color = color;
            g.last_sent = None;
            g.last_hw_plans.clear();
            drop(g);
            self.wake.notify_one();
        }
    }

    pub fn set_sleeping(&self, sleeping: bool) {
        bump_lights_generation();
        let mut g = self.lock();
        g.sleeping = sleeping;
        g.last_sent = None;
        g.last_hw_plans.clear();
        if !sleeping {
            g.direct.reset();
        }
        drop(g);
        self.wake.notify_one();
    }

    pub(crate) fn is_sleeping(&self) -> bool {
        self.lock().sleeping
    }

    pub(crate) fn pause_for_repair(&self) -> RepairPause {
        REPAIRING.store(true, std::sync::atomic::Ordering::SeqCst);
        self.forget_connection();
        RepairPause(self.clone())
    }

    /// Drops the link and everything remembered as sent, so the next pass paints it all again.
    fn forget_connection(&self) {
        let mut g = self.lock();
        g.conn = None;
        g.last_sent = None;
        g.last_hw_plans.clear();
        g.direct.reset();
        g.consecutive_unreachable = 0;
        g.next_connect = Instant::now();
    }

    /// The parts that have a device in OpenRGB (empty until the first connection).
    pub fn parts(&self) -> Vec<Part> {
        self.lock().parts.clone()
    }

    /// Spawns the loop; call once.
    pub fn spawn(&self) {
        let me = self.clone();
        tauri::async_runtime::spawn(async move {
            loop {
                let wait = me.step(false).await;
                let _ = tokio::time::timeout(wait, me.wake.notified()).await;
            }
        });
    }

    /// One pass: work out what each device should show and send it when it changed. `eager`
    /// connects even inside the reconnect wait (used just before the PC sleeps).
    /// Returns how long to wait before the next pass.
    async fn step(&self, eager: bool) -> Duration {
        if repairing() {
            return Duration::from_secs(1);
        }
        if let Some(look_resolver) = self.look_resolver.clone() {
            return self.step_v2(eager, look_resolver).await;
        }
        self.step_legacy(eager).await;
        IDLE_STEP
    }

    async fn step_v2(&self, eager: bool, look_resolver: LookResolver) -> Duration {
        let (sleeping, openrgb_devices, devices_info, screen_color) = {
            let g = self.lock();
            (
                g.sleeping,
                g.openrgb_devices.clone(),
                g.devices_info.clone(),
                g.screen_color,
            )
        };

        let now_gen = lights_generation();
        let (cached, last_resolve, last_gen) = {
            let g = self.lock();
            (g.cached.clone(), g.last_resolve, g.last_gen)
        };
        let fresh =
            cached.is_none() || should_resolve(last_gen, now_gen, last_resolve, Instant::now());
        let mut resolved = match cached {
            Some(c) if !fresh => c,
            _ => {
                let r = look_resolver(&openrgb_devices, &devices_info, screen_color);
                self.screen_match
                    .sync(r.screen_match_active && !sleeping, self);
                r
            }
        };

        {
            let mut g = self.lock();
            if g.settings != resolved.light_settings {
                g.settings = resolved.light_settings.clone();
                g.last_sent = None;
            }
        }

        if sleeping {
            return IDLE_STEP;
        }

        let (mut conn, mut last_hw_plans, mut direct, next_connect) = {
            let mut g = self.lock();
            (
                g.conn.take(),
                std::mem::take(&mut g.last_hw_plans),
                std::mem::take(&mut g.direct),
                g.next_connect,
            )
        };

        let stale = conn
            .as_mut()
            .is_some_and(|c| c.led_total() == 0 || c.needs_refresh());
        if stale {
            self.note("OpenRGB device list changed or was empty: reconnecting");
            conn = None;
        }
        if stale {
            last_hw_plans.clear();
            direct.reset();
        }
        if conn.is_none() && (eager || Instant::now() >= next_connect) {
            conn = self.connect_ready(true).await;
            last_hw_plans.clear();
            direct.reset();
            if let Some(c) = &conn {
                set_live_devices(&c.devices);
                let infos = discovered_from_devices(&c.devices);
                resolved = look_resolver(&c.devices, &infos, screen_color);
                self.lock().last_resolve = None;
            }
        }

        let now_inst = Instant::now();
        let mut gpu_anim = false;
        let mut board_anim = false;
        let mut hw_sent_vec = Vec::new();
        let mut failed = false;
        let mut wrote_to_openrgb = false;

        if let Some(c) = conn.as_mut() {
            set_live_devices(&c.devices);
            direct.sync_epoch(
                resolved.look.as_ref(),
                resolved.find_part.is_some(),
                now_inst,
            );
            let zone_parts = discover_zones(&c.devices);

            let devices_now = c.devices.clone();
            for device in &devices_now {
                let dev_zones: Vec<&ZonePart> = zone_parts
                    .iter()
                    .filter(|zp| zp.device_index == device.index)
                    .collect();
                match decide_device_mode(
                    device,
                    &dev_zones,
                    &resolved.parts,
                    resolved.look.as_ref(),
                    resolved.find_part.is_some(),
                ) {
                    DeviceDriveMode::Hardware => {
                        direct.clear_device(device.index);
                        let (want, dev_settings) = hardware_device_params(
                            &dev_zones,
                            &resolved.parts,
                            resolved.look.as_ref(),
                            resolved.master_on,
                            &resolved.light_settings,
                        );
                        if let Some(plan) = plan_device(device, &want, &dev_settings) {
                            if last_hw_plans.get(&device.index) != Some(&plan) {
                                if let Err(e) = send_device_plan(c, &plan).await {
                                    self.note(&format!("could not set the lights: {e}"));
                                    failed = true;
                                    break;
                                }
                                last_hw_plans.insert(device.index, plan.clone());
                                wrote_to_openrgb = true;
                            }
                            hw_sent_vec.push(plan);
                        }
                    }
                    DeviceDriveMode::Direct => {
                        last_hw_plans.remove(&device.index);
                        match direct
                            .drive_device_checked(
                                c,
                                device,
                                &dev_zones,
                                &resolved.parts,
                                resolved.look.as_ref(),
                                resolved.find_part.as_ref(),
                                now_inst,
                            )
                            .await
                        {
                            Ok((animated, wrote)) => {
                                wrote_to_openrgb |= wrote;
                                if animated {
                                    if device.device_type == DEVICE_TYPE_GPU {
                                        gpu_anim = true;
                                    } else {
                                        board_anim = true;
                                    }
                                }
                            }
                            Err(e) => {
                                self.note(&format!("could not set the lights: {e}"));
                                failed = true;
                                break;
                            }
                        }
                    }
                }
            }
            if !failed
                && wrote_to_openrgb
                && let Err(e) = c.sync().await
            {
                self.note(&format!("could not set the lights: {e}"));
                failed = true;
            }
        }

        if failed {
            conn = None;
            last_hw_plans.clear();
            direct.reset();
            gpu_anim = false;
            board_anim = false;
        }

        let post_io = Instant::now();
        let mut next_wait =
            direct.next_wake(conn.is_some(), gpu_anim, board_anim, post_io, IDLE_STEP);
        let gen_after = lights_generation();

        let mut g = self.lock();
        if fresh {
            g.last_resolve = Some(now_inst);
            g.last_gen = now_gen;
        }
        if conn.is_none() && g.next_connect > post_io {
            next_wait = next_wait.min(g.next_connect.saturating_duration_since(post_io));
        }
        next_wait = effective_step_wait(next_wait, g.last_gen, gen_after);
        g.cached = Some(resolved);
        g.last_hw_plans = last_hw_plans;
        g.last_sent = (!hw_sent_vec.is_empty()).then_some(hw_sent_vec);
        g.direct = direct;
        if let Some(c) = &conn {
            g.parts = Part::ALL
                .into_iter()
                .filter(|p| c.devices.iter().any(|d| Part::of_device(d) == *p))
                .collect();
            g.devices_info = discovered_from_devices(&c.devices);
            g.openrgb_devices = c.devices.clone();
        }
        g.conn = conn;
        next_wait
    }

    async fn step_legacy(&self, eager: bool) {
        use chrono::Timelike;
        if let Some(resolver) = self.resolver.clone() {
            let devices = self.discovered_devices();
            let resolved = resolver(&devices);
            let mut g = self.lock();
            if g.settings != resolved {
                g.settings = resolved;
                g.last_sent = None;
            }
        }
        let (settings, game, sleeping, mut conn, last) = {
            let mut g = self.lock();
            (
                g.settings.clone(),
                g.game_color,
                g.sleeping,
                g.conn.take(),
                g.last_sent.take(),
            )
        };
        let now = chrono::Local::now();
        let want = wanted(&settings, game, sleeping, now.hour() * 60 + now.minute());
        // A server that listed no LEDs (OpenRGB starts its server before it has found the
        // hardware) or that announced a changed device list has a stale picture: start over.
        let stale = conn
            .as_mut()
            .is_some_and(|c| c.led_total() == 0 || c.needs_refresh());
        if stale {
            self.note("OpenRGB device list changed or was empty: reconnecting");
            conn = None;
        }
        let mut last = if stale { None } else { last };
        if conn.is_none() && (eager || Instant::now() >= self.lock().next_connect) {
            conn = self.connect_ready(true).await;
            last = None;
        }
        let mut sent = last;
        if let Some(c) = conn.as_mut() {
            let plans = plan_all(&c.devices, &want, &settings);
            if sent.as_ref() != Some(&plans) {
                sent = match send_plans(c, &plans).await {
                    Ok(()) => match c.sync().await {
                        Ok(()) => Some(plans),
                        Err(e) => {
                            self.note(&format!("could not set the lights: {e}"));
                            conn = None;
                            None
                        }
                    },
                    Err(e) => {
                        self.note(&format!("could not set the lights: {e}"));
                        conn = None;
                        None
                    }
                };
            }
        }
        let mut g = self.lock();
        g.last_sent = sent;
        if let Some(c) = &conn {
            g.parts = Part::ALL
                .into_iter()
                .filter(|p| c.devices.iter().any(|d| Part::of_device(d) == *p))
                .collect();
            g.devices_info = discovered_from_devices(&c.devices);
            g.openrgb_devices = c.devices.clone();
        }
        g.conn = conn;
    }

    /// Logs `text` once, until something else is logged.
    fn note(&self, text: &str) {
        let mut g = self.lock();
        if g.link_note != text {
            g.link_note = text.to_string();
            tracing::info!("lights: {text}");
        }
    }

    async fn restart_kynthos_openrgb(&self) -> bool {
        if is_handed_back() || repairing() {
            return false;
        }
        let res = tokio::task::spawn_blocking(|| -> Result<u32, String> {
            let stopped_pid = stop_started_openrgb()
                .ok_or_else(|| "OpenRGB was not started by Kynthos".to_string())?;
            tracing::warn!(
                "lights: stopped unresponsive OpenRGB (pid {stopped_pid}), starting a fresh one"
            );
            start_openrgb()?;
            Ok(stopped_pid)
        })
        .await;
        match res {
            Ok(Ok(_stopped_pid)) => true,
            Ok(Err(m)) => {
                self.note(&format!("could not restart OpenRGB: {m}"));
                false
            }
            Err(e) => {
                self.note(&format!("could not restart OpenRGB: {e}"));
                false
            }
        }
    }

    /// Connects and gives the empty addressable headers their LEDs. Gives `None` (and waits a few
    /// seconds before the next try) when OpenRGB is not there or knows no LEDs yet. When OpenRGB
    /// was started by Kynthos and stops answering 3 times in a row (~10 s apart), restarts only the
    /// Kynthos-started OpenRGB process (respecting the cooldown) and reconnects.
    async fn connect_ready(&self, allow_restart: bool) -> Option<OpenRgb> {
        let mut c = match OpenRgb::connect(sdk_addr()).await {
            Ok(c) => {
                self.lock().consecutive_unreachable = 0;
                c
            }
            Err(RgbError::Unreachable) => {
                self.note("OpenRGB is not reachable: OpenRGB is not answering");
                let (failures, has_connected, since_restart) = {
                    let mut g = self.lock();
                    g.consecutive_unreachable = g.consecutive_unreachable.saturating_add(1);
                    let since = g
                        .last_openrgb_restart
                        .map(|at| Instant::now().saturating_duration_since(at));
                    (g.consecutive_unreachable, g.has_connected, since)
                };
                let started_by_kynthos = kynthos_started_openrgb();
                match decide_unreachable_action(failures, started_by_kynthos, since_restart) {
                    UnreachableAction::Restart if allow_restart => {
                        {
                            let mut g = self.lock();
                            g.last_openrgb_restart = Some(Instant::now());
                            g.consecutive_unreachable = 0;
                            g.has_connected = false;
                        }
                        if !self.restart_kynthos_openrgb().await {
                            self.lock().next_connect = Instant::now() + UNREACHABLE_RETRY_WAIT;
                            return None;
                        }
                        for _ in 0..12 {
                            tokio::time::sleep(Duration::from_millis(500)).await;
                            if tokio::task::spawn_blocking(sdk_reachable)
                                .await
                                .unwrap_or(false)
                            {
                                break;
                            }
                        }
                        match OpenRgb::connect(sdk_addr()).await {
                            Ok(c) => c,
                            Err(e) => {
                                self.note(&format!("OpenRGB is not reachable: {e}"));
                                self.lock().next_connect = Instant::now() + RECONNECT_WAIT;
                                return None;
                            }
                        }
                    }
                    UnreachableAction::Restart | UnreachableAction::ReportOnly => {
                        if !started_by_kynthos {
                            self.note(
                                "OpenRGB is not reachable: OpenRGB is not answering (not restarted because Kynthos did not start it)",
                            );
                        } else if allow_restart {
                            self.note(
                                "OpenRGB is not reachable: OpenRGB is not answering (restart cooling down)",
                            );
                        }
                        self.lock().next_connect = Instant::now() + UNREACHABLE_RETRY_WAIT;
                        return None;
                    }
                    UnreachableAction::None => {
                        self.lock().next_connect =
                            Instant::now() + unreachable_retry_wait(failures, has_connected);
                        return None;
                    }
                }
            }
            Err(e) => {
                self.lock().consecutive_unreachable = 0;
                self.note(&format!("OpenRGB is not reachable: {e}"));
                self.lock().next_connect = Instant::now() + RECONNECT_WAIT;
                return None;
            }
        };
        match c.size_empty_headers(ARGB_HEADER_LEDS).await {
            Ok(sized) => {
                for (device, zone, n) in sized {
                    tracing::info!("lights: gave {device} / {zone} {n} LEDs (it had none)");
                }
            }
            Err(e) => self.note(&format!("could not size the ARGB headers: {e}")),
        }
        if c.led_total() == 0 {
            self.note("OpenRGB is up but lists no LEDs yet (still detecting?), will ask again");
            self.lock().next_connect = Instant::now() + RECONNECT_WAIT;
            return None;
        }
        self.lock().has_connected = true;
        self.note(&format!(
            "connected to OpenRGB: {} devices, {} LEDs",
            c.devices.len(),
            c.led_total()
        ));
        Some(c)
    }

    /// Saves the closest simple built-in hardware look per device when Kynthos lets go (sleep,
    /// app exit, or hand-back). When the look is off, devices are saved off.
    pub async fn save_let_go(&self) {
        if repairing() {
            return;
        }
        self.screen_match.sync(false, self);
        let (mut conn, openrgb_devices, devices_info, screen_color, settings) = {
            let mut g = self.lock();
            (
                g.conn.take(),
                g.openrgb_devices.clone(),
                g.devices_info.clone(),
                g.screen_color,
                g.settings.clone(),
            )
        };
        if conn.is_none() {
            conn = self.connect_ready(false).await;
        }
        let Some(mut c) = conn else {
            return;
        };

        let infos = if c.devices.is_empty() {
            devices_info
        } else {
            discovered_from_devices(&c.devices)
        };
        let devs = if c.devices.is_empty() {
            &openrgb_devices
        } else {
            &c.devices
        };

        let (look, master_on, parts) = if let Some(look_resolver) = self.look_resolver.clone() {
            let resolved = look_resolver(devs, &infos, screen_color);
            (resolved.look, resolved.master_on, resolved.parts)
        } else {
            let look = crate::lights::engine_bridge::light_settings_to_look(&settings, &[]);
            (Some(look), settings.on, Vec::new())
        };

        let ok = save_look_to_devices(&mut c, look.as_ref(), master_on, &parts)
            .await
            .is_ok();
        let mut g = self.lock();
        g.last_sent = None;
        g.last_hw_plans.clear();
        g.direct.reset();
        g.conn = ok.then_some(c);
    }

    /// Before the PC sleeps: pauses live engine updates and saves the simple hardware look (or
    /// saves off when the lights are off).
    pub async fn blackout_now(&self) {
        self.set_sleeping(true);
        self.save_let_go().await;
    }
}

fn discovered_from_devices(devices: &[Device]) -> Vec<DiscoveredDevice> {
    devices
        .iter()
        .map(|d| DiscoveredDevice {
            index: d.index,
            name: d.name.clone(),
            device_type: d.device_type,
        })
        .collect()
}

async fn send_device_plan(c: &mut OpenRgb, p: &DevicePlan) -> Result<(), crate::openrgb::RgbError> {
    c.update_mode(p.device, p.mode_index, &p.mode).await?;
    if let Some(rgb) = p.leds {
        c.set_device_color(p.device, rgb).await?;
    }
    Ok(())
}

/// Sends each device its mode (once), then the LED colour for modes that take colour per LED.
async fn send_plans(c: &mut OpenRgb, plans: &[DevicePlan]) -> Result<(), crate::openrgb::RgbError> {
    for p in plans {
        send_device_plan(c, p).await?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn unreachable_action_requires_three_failures_kynthos_ownership_and_cooldown() {
        // Fewer than 3 consecutive failures never restart or escalate.
        for count in 0..3 {
            assert_eq!(
                decide_unreachable_action(count, true, None),
                UnreachableAction::None
            );
            assert_eq!(
                decide_unreachable_action(count, false, None),
                UnreachableAction::None
            );
        }

        // At 3+ failures: never restart an OpenRGB Kynthos did not start.
        assert_eq!(
            decide_unreachable_action(3, false, None),
            UnreachableAction::ReportOnly
        );
        assert_eq!(
            decide_unreachable_action(5, false, Some(Duration::from_secs(300))),
            UnreachableAction::ReportOnly
        );

        // At 3+ failures with Kynthos-started OpenRGB and no prior restart -> Restart.
        assert_eq!(
            decide_unreachable_action(3, true, None),
            UnreachableAction::Restart
        );

        // Inside cooldown -> ReportOnly (cannot restart in a tight loop).
        assert_eq!(
            decide_unreachable_action(3, true, Some(Duration::from_secs(0))),
            UnreachableAction::ReportOnly
        );
        assert_eq!(
            decide_unreachable_action(
                3,
                true,
                Some(OPENRGB_RESTART_COOLDOWN - Duration::from_secs(1))
            ),
            UnreachableAction::ReportOnly
        );

        // Once cooldown has elapsed -> Restart again.
        assert_eq!(
            decide_unreachable_action(3, true, Some(OPENRGB_RESTART_COOLDOWN)),
            UnreachableAction::Restart
        );
    }

    #[test]
    fn unreachable_retry_wait_is_fast_on_first_boot_then_ten_seconds() {
        assert_eq!(unreachable_retry_wait(1, false), RECONNECT_WAIT);
        assert_eq!(unreachable_retry_wait(2, false), UNREACHABLE_RETRY_WAIT);
        assert_eq!(unreachable_retry_wait(1, true), UNREACHABLE_RETRY_WAIT);
        assert_eq!(unreachable_retry_wait(2, true), UNREACHABLE_RETRY_WAIT);
    }

    #[test]
    fn effective_step_wait_wakes_immediately_when_generation_advances() {
        let idle = Duration::from_secs(5);
        assert_eq!(effective_step_wait(idle, 7, 7), idle);
        assert_eq!(effective_step_wait(idle, 7, 8), Duration::ZERO);
    }

    #[test]
    fn the_look_is_resolved_on_change_or_every_half_second() {
        let t0 = Instant::now();
        assert!(should_resolve(0, 0, None, t0));
        assert!(!should_resolve(
            3,
            3,
            Some(t0),
            t0 + Duration::from_millis(100)
        ));
        assert!(should_resolve(
            3,
            4,
            Some(t0),
            t0 + Duration::from_millis(10)
        ));
        assert!(should_resolve(
            3,
            3,
            Some(t0),
            t0 + Duration::from_millis(500)
        ));
        assert!(!should_resolve(
            3,
            3,
            Some(t0),
            t0 + Duration::from_millis(499)
        ));
    }

    #[test]
    fn owner_follows_what_is_on_the_pc() {
        assert_eq!(decide_owner(false, true, true), Owner::Vendor);
        assert_eq!(decide_owner(true, true, true), Owner::Vendor);
        assert_eq!(decide_owner(true, false, true), Owner::Kynthos);
        assert_eq!(decide_owner(false, false, true), Owner::Kynthos);
        assert_eq!(decide_owner(false, false, false), Owner::None);
    }

    #[test]
    fn tasklist_names_are_found_without_the_exe() {
        let csv = "\"System\",\"4\",\"Services\",\"0\",\"1 K\"\r\n\
                   \"GBT_RGB_Sync_Control.exe\",\"900\",\"Services\",\"0\",\"9 K\"\r\n\
                   \"OpenRGB.exe\",\"12\",\"Console\",\"1\",\"9 K\"\r\n";
        let names = process_names(csv);
        assert!(any_running(&names, &VENDOR_PROCESSES));
        assert!(any_running(&names, &["openrgb"]));
        assert!(!any_running(&names, &["GBT_rgbMotherboard_UC"]));
        let gcc = process_names("\"GCC.exe\",\"7\",\"Console\",\"1\",\"9 K\"\r\n");
        assert!(any_running(&gcc, &VENDOR_PROCESSES));
        let dl = process_names("\"GBT_DL_LIB.exe\",\"7\",\"Console\",\"1\",\"9 K\"\r\n");
        assert!(any_running(&dl, &VENDOR_PROCESSES));
    }

    #[test]
    fn openrgb_is_started_only_when_the_lights_are_kynthos() {
        let idle = Found {
            sdk_reachable: false,
            vendor_running: false,
            openrgb_running: false,
            openrgb_installed: true,
        };
        assert!(should_start_openrgb(&idle, false));
        assert!(!should_start_openrgb(&idle, true), "after a hand-back");
        assert!(!should_start_openrgb(
            &Found {
                vendor_running: true,
                ..idle
            },
            false
        ));
        assert!(!should_start_openrgb(
            &Found {
                sdk_reachable: true,
                ..idle
            },
            false
        ));
        assert!(!should_start_openrgb(
            &Found {
                openrgb_running: true,
                ..idle
            },
            false
        ));
        assert!(!should_start_openrgb(
            &Found {
                openrgb_installed: false,
                ..idle
            },
            false
        ));
    }

    #[test]
    fn a_cover_gives_its_most_vivid_colour() {
        let mut img = image::RgbaImage::from_pixel(60, 60, image::Rgba([40, 40, 40, 255]));
        for x in 0..40 {
            for y in 0..60 {
                img.put_pixel(x, y, image::Rgba([220, 30, 30, 255]));
            }
        }
        let c = dominant_color(&img).unwrap();
        assert!(c[0] > 200 && c[1] < 60 && c[2] < 60, "got {c:?}");
        let grey = image::RgbaImage::from_pixel(10, 10, image::Rgba([128, 128, 128, 255]));
        assert_eq!(dominant_color(&grey), None);
    }

    #[test]
    fn scripts_name_only_the_vendor_rgb_programs() {
        let t = takeover_script();
        assert!(t.contains("GBT_RGB_Sync_Control") && t.contains("Stop-Service"));
        assert!(t.contains("StartupType Manual"));
        assert!(t.contains("'GCC'") && t.contains("'GBT_DL_LIB'"));
        assert!(t.contains("Disable-ScheduledTask") && t.contains("lights-takeover.json"));
        assert!(
            !t.contains("@RECORD@") && !t.contains("@PROCS@"),
            "placeholders are filled"
        );
        let h = handback_script();
        assert!(h.contains("StartupType Automatic") && h.contains("Start-Service"));
        assert!(h.contains("Enable-ScheduledTask") && h.contains("Start-ScheduledTask"));
        assert!(h.contains("lights-takeover.json") && !h.contains("@TASKS@"));
        assert!(h.contains("'GCC'"));
        // Neither script touches the Gigabyte update service or any other service.
        assert!(!t.contains("GigabyteUpdateService") && !h.contains("GigabyteUpdateService"));
    }

    #[test]
    fn powershell_encoded_commands_are_utf16_base64() {
        // "A" in UTF-16LE is 41 00 -> "QQA="
        assert_eq!(encode_command("A"), "QQA=");
        assert_eq!(base64_encode(b"Man"), "TWFu");
        assert_eq!(base64_encode(b"Ma"), "TWE=");
    }

    /// Needs OpenRGB on 127.0.0.1:6742: runs the engine for real, once per effect, and ends on
    /// Static white at full brightness. `cargo test live_ -- --ignored --nocapture`.
    #[tokio::test]
    #[ignore]
    async fn live_engine_applies_every_effect_and_ends_on_static_white() {
        let engine = LightsEngine::new(LightSettings::default());
        for effect in [
            "still",
            "breathe",
            "flash",
            "double_flash",
            "colour_cycle",
            "wave",
            "random",
            "gradient",
            "colour_shift",
            "dazzle",
        ] {
            engine.set_settings(LightSettings {
                effect: effect.into(),
                brightness: 100,
                ..LightSettings::default()
            });
            engine.step(true).await;
            assert!(
                engine.lock().last_sent.is_some(),
                "{effect} did not reach OpenRGB"
            );
            eprintln!(
                "{effect}: {:?}",
                engine.lock().last_sent.as_ref().map(|p| {
                    p.iter()
                        .map(|d| (d.mode.name.clone(), d.shows))
                        .collect::<Vec<_>>()
                })
            );
            tokio::time::sleep(Duration::from_millis(1500)).await;
        }
        engine.set_settings(LightSettings {
            hue: 0,
            saturation: 0,
            value: 100,
            color: "#ffffff".into(),
            brightness: 100,
            ..LightSettings::default()
        });
        engine.step(true).await;
        assert!(engine.lock().last_sent.is_some());
        assert_eq!(engine.parts(), vec![Part::Gpu, Part::Board]);
    }
}
