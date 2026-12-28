//! The round 96 PC hardware API (`docs/pc-hardware-api.md`): readings, lights, power and the
//! per-game lights switch, plus what happens when a stream starts and ends. Fan control was removed
//! 2026-12-16.
//!
//! Every answer is the full `GET /pc/hardware` body. A reading the PC cannot give is `null`; a
//! feature the PC does not have answers `409 {"error":"notAvailable","message":"..."}`.

use crate::Shared;
use crate::hw_gpu::{CpuReading, GpuReading, read_cpu, read_gpu};
use crate::hw_lights::{self, Found, LightsEngine, Owner};
use crate::hw_lights_api::{LightsBody, LightsChange, apply_change, check_lights, lights_body};
use crate::hw_settings::{self, HwSettings, to_hex};
use crate::{foreground, hw_power};
use axum::{
    Json, Router,
    extract::{Path, State},
    http::StatusCode,
    response::{IntoResponse, Response},
    routing::{get, post},
};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

/// How long a look at the PC's lighting software is reused.
const FOUND_CACHE: Duration = Duration::from_secs(10);
/// How long to wait for OpenRGB's SDK server after starting it.
const OPENRGB_START_WAIT: Duration = Duration::from_secs(10);
/// How long to wait for the person at the PC to answer Windows' permission prompt.
const PROMPT_WAIT: Duration = Duration::from_secs(4);

// ------------------------------------------------------------------ state

struct Hw {
    path: std::path::PathBuf,
    settings: Mutex<HwSettings>,
    lights: LightsEngine,
    found: Mutex<Option<(Instant, Found)>>,
    streaming: Mutex<Option<StreamMemo>>,
}

#[derive(Clone)]
pub(crate) struct StreamMemo {
    pub app_uuid: String,
    pub app_name: String,
    pub game_key: Option<String>,
    pub art_color: Option<String>,
}

static HW: OnceLock<Hw> = OnceLock::new();

fn hw() -> &'static Hw {
    HW.get_or_init(|| {
        let path = hw_settings::default_path();
        let settings = hw_settings::load(&path);
        Hw {
            lights: LightsEngine::new_with_look_resolver(
                settings.lights.clone(),
                std::sync::Arc::new(crate::lights::engine_bridge::resolve_engine_look),
            ),
            path,
            settings: Mutex::new(settings),
            found: Mutex::new(None),
            streaming: Mutex::new(None),
        }
    })
}

static EXIT_SAVED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// Saves the simple built-in look per device once when the app exits, bounded by a 3 s timeout.
pub fn shutdown_lights() {
    if EXIT_SAVED.swap(true, std::sync::atomic::Ordering::SeqCst) {
        return;
    }
    let Some(h) = HW.get() else {
        return;
    };
    let engine = h.lights.clone();
    let (tx, rx) = std::sync::mpsc::sync_channel(1);
    tauri::async_runtime::spawn(async move {
        let _ = tokio::time::timeout(Duration::from_secs(3), engine.save_let_go()).await;
        let _ = tx.send(());
    });
    let _ = rx.recv_timeout(Duration::from_secs(3));
}

pub(crate) fn hw_settings() -> HwSettings {
    hw().settings()
}

pub(crate) fn hw_update(f: impl FnOnce(HwSettings) -> HwSettings) -> Result<HwSettings, String> {
    hw().update(f)
}

pub(crate) fn hw_try_update<E>(
    f: impl FnOnce(HwSettings) -> Result<HwSettings, E>,
) -> Result<Result<HwSettings, E>, String> {
    let mut g = hw().settings.lock().unwrap_or_else(|e| e.into_inner());
    match f(g.clone()) {
        Ok(next) => {
            hw_settings::save(&hw().path, &next)?;
            *g = next.clone();
            Ok(Ok(next))
        }
        Err(e) => Ok(Err(e)),
    }
}

pub(crate) async fn hw_found_async(fresh: bool) -> Result<Found, String> {
    blocking(move || hw().found(fresh)).await
}

pub(crate) fn hw_lights_engine() -> &'static LightsEngine {
    &hw().lights
}

pub(crate) fn hw_streaming_memo() -> Option<StreamMemo> {
    hw().streaming
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .clone()
}

pub(crate) async fn refresh_streaming_lights(state: &Shared, app_uuid: &str) {
    apply_game_lights(state, app_uuid).await;
}

impl Hw {
    fn settings(&self) -> HwSettings {
        self.settings
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    /// Changes the settings with `f`, saves them and returns the new ones.
    fn update(&self, f: impl FnOnce(HwSettings) -> HwSettings) -> Result<HwSettings, String> {
        let mut g = self.settings.lock().unwrap_or_else(|e| e.into_inner());
        let next = f(g.clone());
        hw_settings::save(&self.path, &next)?;
        *g = next.clone();
        Ok(next)
    }

    fn found(&self, fresh: bool) -> Found {
        let mut g = self.found.lock().unwrap_or_else(|e| e.into_inner());
        if !fresh
            && let Some((at, f)) = *g
            && at.elapsed() < FOUND_CACHE
        {
            return f;
        }
        let f = hw_lights::look();
        *g = Some((Instant::now(), f));
        f
    }
}

/// Starts the lights engine and the sleep watcher; call once from `start`.
pub fn start() {
    hw().lights.spawn();
    hw_lights::spawn_openrgb_keeper();
    crate::lights::repair::spawn_watcher(hw().lights.clone());
    sleep::watch(hw().lights.clone());
}

// ------------------------------------------------------------------ body

#[derive(Serialize)]
struct PowerBody {
    plan: Option<&'static str>,
    plans: Vec<&'static str>,
    stay_awake_streaming: bool,
}

#[derive(Serialize)]
struct HardwareBody {
    cpu: CpuReading,
    gpu: GpuReading,
    lights: LightsBody,
    power: PowerBody,
    is_laptop: bool,
}

async fn blocking<T: Send + 'static>(f: impl FnOnce() -> T + Send + 'static) -> Result<T, String> {
    tokio::task::spawn_blocking(f)
        .await
        .map_err(|_| "The PC took too long to answer.".to_string())
}

async fn body() -> Result<HardwareBody, String> {
    let (cpu, gpu, found, plan, plans) = blocking(|| {
        (
            read_cpu(),
            read_gpu(),
            hw().found(false),
            hw_power::current_plan(),
            hw_power::available_plans(),
        )
    })
    .await?;
    let s = hw().settings();
    let owner = hw_lights::decide_owner(
        found.sdk_reachable,
        found.vendor_running,
        found.openrgb_installed,
    );
    Ok(HardwareBody {
        cpu,
        gpu,
        lights: lights_body(&s.lights, owner, &hw().lights.parts()),
        power: PowerBody {
            plan,
            plans,
            stay_awake_streaming: s.power.stay_awake_streaming,
        },
        is_laptop: crate::laptop::is_laptop(),
    })
}

async fn ok_body() -> Response {
    match body().await {
        Ok(b) => Json(b).into_response(),
        Err(m) => failure(StatusCode::INTERNAL_SERVER_ERROR, "failed", &m),
    }
}

fn failure(status: StatusCode, code: &str, message: &str) -> Response {
    (status, Json(json!({ "error": code, "message": message }))).into_response()
}

fn not_available(message: &str) -> Response {
    failure(StatusCode::CONFLICT, "notAvailable", message)
}

fn bad_request(message: &str) -> Response {
    failure(StatusCode::BAD_REQUEST, "badRequest", message)
}

/// What a person reads when a hardware step fails internally. The detail goes to the log, never to the phone.
fn plain_hw_error(what: &str, e: &str) -> String {
    tracing::warn!("hw_api: {what}: {e}");
    match what {
        "save hardware settings" => {
            "The PC settings could not be saved. Check free space on the PC and try again."
                .to_string()
        }
        "start OpenRGB" => {
            "OpenRGB could not be started. Check that OpenRGB is installed and try again."
                .to_string()
        }
        "run elevated lights script" => {
            "Kynthos could not ask Windows for permission. Try again on the PC.".to_string()
        }
        _ => "The PC could not finish that request right now. Try again in a moment.".to_string(),
    }
}

// ------------------------------------------------------------------ requests

async fn lights_owner() -> Result<Owner, String> {
    let f = blocking(|| hw().found(false)).await?;
    Ok(hw_lights::decide_owner(
        f.sdk_reachable,
        f.vendor_running,
        f.openrgb_installed,
    ))
}

const SETUP_NEEDED: &str =
    "The lights are not set up for Kynthos yet. Open the lights setup on this PC's page first.";

async fn post_lights(State(state): State<Shared>, Json(c): Json<LightsChange>) -> Response {
    if !c.has_legacy_fields() {
        return crate::lights::routes::handle_post_lights_v2(&state, c).await;
    }
    if let Err(m) = check_lights(&c) {
        return bad_request(&m);
    }
    match lights_owner().await {
        Ok(Owner::Kynthos) => {}
        Ok(Owner::Vendor) => return not_available(SETUP_NEEDED),
        Ok(Owner::None) => {
            return not_available(
                "This PC has no lights that Kynthos can control. Install OpenRGB first.",
            );
        }
        Err(m) => return failure(StatusCode::INTERNAL_SERVER_ERROR, "failed", &m),
    }
    let devices = hw().lights.discovered_devices();
    let now_unix = chrono::Utc::now().timestamp();
    let saved = hw().update(|mut s| {
        s.lights = apply_change(s.lights, &c);
        let parts = crate::lights::parts::discover_parts(&devices, &s.part_names, &s.part_hidden);
        s.manual = Some(crate::lights::engine_bridge::light_settings_to_look(
            &s.lights, &parts,
        ));
        s.manual_set_at = Some(now_unix);
        s
    });
    match saved {
        Ok(s) => {
            hw().lights.set_settings(s.lights);
            if let Ok(st) = crate::lights::state::current_state_async().await {
                crate::lights::state::emit_changed(&state, &st);
            }
            ok_body().await
        }
        Err(m) => failure(
            StatusCode::INTERNAL_SERVER_ERROR,
            "failed",
            &plain_hw_error("save hardware settings", &m),
        ),
    }
}

async fn wait_until(limit: Duration, done: fn() -> bool) -> bool {
    let end = Instant::now() + limit;
    loop {
        if tokio::task::spawn_blocking(done).await.unwrap_or(false) {
            return true;
        }
        if Instant::now() >= end {
            return false;
        }
        tokio::time::sleep(Duration::from_millis(500)).await;
    }
}

/// Outcome of asking Kynthos to take control of PC lights from a vendor RGB app.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TakeoverOutcome {
    Done,
    WaitingOnPc,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TakeoverError {
    Internal(String),
    NotAvailable(String),
    Refused(String),
}

impl TakeoverError {
    pub fn message(self) -> String {
        match self {
            Self::Internal(m) | Self::NotAvailable(m) | Self::Refused(m) => m,
        }
    }
}

fn vendor_gone() -> bool {
    !hw().found(true).vendor_running
}

fn sdk_up() -> bool {
    hw().found(true).sdk_reachable
}

/// Starts OpenRGB and waits up to 10 s for its SDK server to answer.
pub async fn start_openrgb_and_wait() -> Result<(), String> {
    blocking(hw_lights::start_openrgb)
        .await?
        .map_err(|e| plain_hw_error("start OpenRGB", &e))?;
    if wait_until(OPENRGB_START_WAIT, sdk_up).await {
        Ok(())
    } else {
        Err(
            "OpenRGB started but is not sharing the lights. In OpenRGB open SDK Server and press Start Server."
                .into(),
        )
    }
}

/// One-time setup: stop the vendor lighting programs, start OpenRGB.
pub async fn takeover() -> Result<TakeoverOutcome, TakeoverError> {
    let found = blocking(|| hw().found(true))
        .await
        .map_err(TakeoverError::Internal)?;
    if !found.openrgb_installed && !found.sdk_reachable {
        return Err(TakeoverError::NotAvailable(
            "OpenRGB is not installed on this PC. Install OpenRGB 1.0 or newer first, then try again."
                .into(),
        ));
    }
    hw_lights::set_handed_back(false);
    // Always run the script: even with the vendor app closed, its autostart must be switched off.
    let script = hw_lights::takeover_script();
    blocking(move || hw_lights::run_elevated(&script))
        .await
        .map_err(TakeoverError::Internal)?
        .map_err(|e| TakeoverError::Refused(plain_hw_error("run elevated lights script", &e)))?;
    if found.vendor_running && !wait_until(PROMPT_WAIT, vendor_gone).await {
        return Ok(TakeoverOutcome::WaitingOnPc);
    }
    let reachable = blocking(|| hw().found(true).sdk_reachable)
        .await
        .map_err(TakeoverError::Internal)?;
    if !reachable {
        start_openrgb_and_wait()
            .await
            .map_err(TakeoverError::Refused)?;
    }
    hw().lights.set_settings(hw().settings().lights);
    Ok(TakeoverOutcome::Done)
}

/// One-time setup: stop the vendor lighting programs, start OpenRGB.
async fn post_takeover() -> Response {
    match takeover().await {
        Ok(TakeoverOutcome::Done) => ok_body().await,
        Ok(TakeoverOutcome::WaitingOnPc) => (
            StatusCode::ACCEPTED,
            Json(json!({
                "state": "waitingOnPc",
                "message": "Windows is asking for permission on the PC. Press Yes there, then try again."
            })),
        )
            .into_response(),
        Err(TakeoverError::Internal(m)) => failure(StatusCode::INTERNAL_SERVER_ERROR, "failed", &m),
        Err(TakeoverError::NotAvailable(m)) => not_available(&m),
        Err(TakeoverError::Refused(m)) => failure(StatusCode::CONFLICT, "refused", &m),
    }
}

/// Gives the lights back to the vendor app.
async fn post_handback() -> Response {
    hw_lights::set_handed_back(true);
    let _ = tokio::time::timeout(Duration::from_secs(3), hw().lights.save_let_go()).await;
    let _ = blocking(hw_lights::stop_openrgb).await;
    if let Err(m) = hw_lights::run_elevated(&hw_lights::handback_script()) {
        return failure(
            StatusCode::CONFLICT,
            "refused",
            &plain_hw_error("run elevated lights script", &m),
        );
    }
    let _ = blocking(|| hw().found(true)).await;
    ok_body().await
}

#[derive(Deserialize)]
struct PlanChange {
    plan: String,
}

async fn post_plan(Json(c): Json<PlanChange>) -> Response {
    if !hw_power::PLANS.contains(&c.plan.as_str()) {
        return bad_request("That power plan does not exist.");
    }
    let plan = c.plan;
    match blocking(move || hw_power::set_plan(&plan)).await {
        Ok(Ok(_)) => ok_body().await,
        Ok(Err(m)) => not_available(&m),
        Err(m) => failure(StatusCode::INTERNAL_SERVER_ERROR, "failed", &m),
    }
}

#[derive(Deserialize)]
struct AwakeChange {
    enabled: bool,
}

async fn post_stay_awake(Json(c): Json<AwakeChange>) -> Response {
    let streaming = hw()
        .streaming
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .is_some();
    let saved = hw().update(|mut s| {
        s.power.stay_awake_streaming = c.enabled;
        s
    });
    if let Err(m) = saved {
        return failure(
            StatusCode::INTERNAL_SERVER_ERROR,
            "failed",
            &plain_hw_error("save hardware settings", &m),
        );
    }
    // A stream already running follows the switch at once.
    if streaming && let Err(m) = hw_power::stay_awake(c.enabled) {
        return failure(StatusCode::CONFLICT, "refused", &m);
    }
    ok_body().await
}

async fn get_hardware() -> Response {
    ok_body().await
}

async fn post_game_lights(
    State(state): State<Shared>,
    Path(game_key): Path<String>,
    Json(body): Json<crate::lights::routes::GameLightsBody>,
) -> Response {
    if body.mode.is_some() {
        return match crate::lights::ops::op_game_set(
            Some(&state),
            game_key,
            body.mode,
            body.color,
            body.profile_id,
            body.enabled,
        )
        .await
        {
            Ok(st) => Json(st).into_response(),
            Err(e) => e.into_response(),
        };
    }
    let Some(enabled) = body.enabled else {
        return bad_request("Choose a game lights mode or set enabled.");
    };
    let key = game_key.clone();
    let saved = hw().update(|s| s.with_game_lights(&key, enabled));
    if let Err(m) = saved {
        return failure(
            StatusCode::INTERNAL_SERVER_ERROR,
            "failed",
            &plain_hw_error("save hardware settings", &m),
        );
    }
    // If this game is streaming right now, the lights follow the switch.
    let memo = hw()
        .streaming
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .clone();
    if let Some(m) = memo {
        apply_game_lights(&state, &m.app_uuid).await;
    } else if let Ok(st) = crate::lights::state::current_state_async().await {
        crate::lights::state::emit_changed(&state, &st);
    }
    Json(json!({ "game_key": game_key, "lights_enabled": enabled })).into_response()
}

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/pc/hardware", get(get_hardware))
        .route("/pc/lights", post(post_lights))
        .route("/pc/lights/takeover", post(post_takeover))
        .route("/pc/lights/handback", post(post_handback))
        .route("/pc/power/plan", post(post_plan))
        .route("/pc/power/stay-awake", post(post_stay_awake))
        .route("/games/{game_key}/lights", post(post_game_lights))
}

// ------------------------------------------------------------------ per game colours

#[derive(Debug, Clone)]
pub struct LibraryLightInfo {
    pub color: Option<String>,
    pub enabled: bool,
    pub mode: crate::lights::model::GameLightMode,
    pub profile_id: Option<String>,
}

/// Light colour, enabled switch, mode, and profile per game, for `GET /library`.
pub async fn library_lights_info(
    games: &[(String, Option<String>)],
) -> std::collections::HashMap<String, LibraryLightInfo> {
    let wanted: Vec<(String, Option<String>)> = games.to_vec();
    let settings = hw().settings();
    tokio::task::spawn_blocking(move || {
        let mut cache = load_cache();
        let mut changed = false;
        let mut out = std::collections::HashMap::new();
        for (key, cover) in wanted {
            let cover_color = cover
                .as_deref()
                .map(|c| color_of_cover(&mut cache, &key, std::path::Path::new(c), &mut changed))
                .unwrap_or(None);
            let pref = settings.game_prefs.get(&key);
            let mode = pref.map_or_else(
                || {
                    if settings.game_lights_enabled(&key) {
                        crate::lights::model::GameLightMode::Auto
                    } else {
                        crate::lights::model::GameLightMode::Off
                    }
                },
                |p| p.mode,
            );
            let enabled = mode != crate::lights::model::GameLightMode::Off;
            let color = if mode == crate::lights::model::GameLightMode::Custom {
                pref.and_then(|p| p.color.clone()).or(cover_color)
            } else {
                cover_color
            };
            let profile_id = if mode == crate::lights::model::GameLightMode::Profile {
                pref.and_then(|p| p.profile_id.clone())
            } else {
                None
            };
            out.insert(
                key,
                LibraryLightInfo {
                    color,
                    enabled,
                    mode,
                    profile_id,
                },
            );
        }
        if changed {
            save_cache(&cache);
        }
        out
    })
    .await
    .unwrap_or_default()
}

/// Light colour and lights switch per game, for `GET /library`.
pub async fn library_lights(
    games: &[(String, Option<String>)],
) -> std::collections::HashMap<String, (Option<String>, bool)> {
    library_lights_info(games)
        .await
        .into_iter()
        .map(|(k, v)| (k, (v.color, v.enabled)))
        .collect()
}

fn load_cache() -> hw_settings::ColorCache {
    std::fs::read_to_string(hw_settings::color_cache_path())
        .ok()
        .and_then(|t| serde_json::from_str(&t).ok())
        .unwrap_or_default()
}

fn save_cache(cache: &hw_settings::ColorCache) {
    let path = hw_settings::color_cache_path();
    if let Some(dir) = path.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    if let Ok(text) = serde_json::to_string(cache) {
        let tmp = path.with_extension("json.new");
        if std::fs::write(&tmp, text).is_ok() {
            let _ = std::fs::rename(&tmp, &path);
        }
    }
}

/// The cover's light colour, measured once and then read from the cache until the file changes.
fn color_of_cover(
    cache: &mut hw_settings::ColorCache,
    key: &str,
    cover: &std::path::Path,
    changed: &mut bool,
) -> Option<String> {
    let meta = std::fs::metadata(cover).ok()?;
    let stamp = format!(
        "{}-{}",
        meta.len(),
        meta.modified()
            .ok()
            .and_then(|m| m.duration_since(std::time::UNIX_EPOCH).ok())
            .map_or(0, |d| d.as_secs())
    );
    if let Some(hit) = cache.0.get(key)
        && hit.stamp == stamp
    {
        return hit.color.clone();
    }
    let color = image::open(cover)
        .ok()
        .and_then(|i| hw_lights::dominant_color(&i.to_rgba8()))
        .map(to_hex);
    cache.0.insert(
        key.to_string(),
        hw_settings::CachedColor {
            stamp,
            color: color.clone(),
        },
    );
    *changed = true;
    color
}

/// Points the lights at the streaming game's colour, or releases it.
async fn apply_game_lights(state: &Shared, app_uuid: &str) {
    let s = hw().settings();
    let service = match crate::routes::apollo(state) {
        Ok(a) => a,
        Err(_) => return,
    };
    let games = service.linked_games().await.unwrap_or_default();
    let Some(game) = games.into_iter().find(|g| g.link.apollo_uuid == app_uuid) else {
        hw().lights.set_game_color(None);
        return;
    };
    let key = game.link.game_key.clone();
    let title = game
        .link
        .display_name
        .clone()
        .unwrap_or_else(|| game.link.title.clone());
    let cover_color = library_lights(&[(key.clone(), game.cover_file)])
        .await
        .get(&key)
        .and_then(|(c, _)| c.clone());
    {
        let mut memo = hw().streaming.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(m) = memo.as_mut()
            && m.app_uuid == app_uuid
        {
            m.app_name = title;
            m.game_key = Some(key.clone());
            m.art_color = cover_color.clone();
        }
    }
    let color = if s.lights.match_game && s.game_lights_enabled(&key) {
        cover_color.as_deref().and_then(hw_settings::parse_hex)
    } else {
        None
    };
    hw().lights.set_game_color(color);
    hw().lights.wake_now();
    if let Ok(st) = crate::lights::state::current_state_async().await {
        crate::lights::state::emit_changed(state, &st);
    }
}

// ------------------------------------------------------------------ streams

/// What a `session::changed` payload says.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SessionView {
    pub app_uuid: String,
    pub app_name: String,
    pub connected: bool,
}

pub fn parse_session(payload: &str) -> Option<SessionView> {
    let v: serde_json::Value = serde_json::from_str(payload).ok()?;
    let text = |k: &str| {
        v.get(k)
            .and_then(|x| x.as_str())
            .unwrap_or_default()
            .to_string()
    };
    Some(SessionView {
        app_uuid: text("app_uuid"),
        app_name: text("app_name"),
        connected: v
            .get("connected")
            .and_then(|x| x.as_bool())
            .unwrap_or(false),
    })
}

/// What to do when the session changes from `before` to `now`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StreamPlan {
    pub game_started: bool,
    pub stream_started: bool,
    pub stream_ended: bool,
}

pub fn plan_stream(before: Option<&SessionView>, now: &SessionView) -> StreamPlan {
    let was_live = before.is_some_and(|b| b.connected && !b.app_uuid.is_empty());
    let is_live = now.connected && !now.app_uuid.is_empty();
    let new_game = !now.app_uuid.is_empty() && before.is_none_or(|b| b.app_uuid != now.app_uuid);
    StreamPlan {
        game_started: new_game,
        stream_started: is_live
            && (!was_live || before.is_some_and(|b| b.app_uuid != now.app_uuid)),
        stream_ended: was_live && !is_live,
    }
}

/// Reacts to stream starts and ends; call once from `start`.
pub fn listen(state: Shared) {
    use tauri::Listener;
    let last: std::sync::Arc<Mutex<Option<SessionView>>> = Default::default();
    let app = state.app.clone();
    app.listen("session::changed", move |event| {
        let Some(now) = parse_session(event.payload()) else {
            return;
        };
        let plan = {
            let mut g = last.lock().unwrap_or_else(|e| e.into_inner());
            let plan = plan_stream(g.as_ref(), &now);
            *g = Some(now.clone());
            plan
        };
        let state = state.clone();
        tauri::async_runtime::spawn(async move {
            if plan.game_started {
                bring_game_forward(&state, &now).await;
            }
            if plan.stream_started {
                stream_started(&state, &now).await;
            }
            if plan.stream_ended {
                stream_ended().await;
            }
        });
    });
}

async fn bring_game_forward(state: &Shared, now: &SessionView) {
    let Ok(service) = crate::routes::apollo(state) else {
        return;
    };
    let apps = service.host_apps_raw().await.unwrap_or_default();
    let app = apps
        .iter()
        .find(|a| a.get("uuid").and_then(|u| u.as_str()) == Some(now.app_uuid.as_str()))
        .cloned()
        .unwrap_or_default();
    let since = chrono::Utc::now().timestamp();
    foreground::spawn_bring_to_front(foreground::hint_from_app(&app, &now.app_name, since));
}

async fn stream_started(state: &Shared, now: &SessionView) {
    *hw().streaming.lock().unwrap_or_else(|e| e.into_inner()) = Some(StreamMemo {
        app_uuid: now.app_uuid.clone(),
        app_name: now.app_name.clone(),
        game_key: None,
        art_color: None,
    });
    let s = hw().settings();
    if s.power.stay_awake_streaming
        && let Err(m) = hw_power::stay_awake(true)
    {
        tracing::warn!("stay awake while streaming: {m}");
    }
    apply_game_lights(state, &now.app_uuid).await;
}

async fn stream_ended() {
    *hw().streaming.lock().unwrap_or_else(|e| e.into_inner()) = None;
    let _ = hw_power::stay_awake(false);
    hw().lights.set_game_color(None);
    hw().lights.wake_now();
    if let Some(shared) = crate::shared()
        && let Ok(st) = crate::lights::state::current_state_async().await
    {
        crate::lights::state::emit_changed(&shared, &st);
    }
}

// ------------------------------------------------------------------ sleep

#[cfg(windows)]
mod sleep {
    use crate::hw_lights::LightsEngine;
    use std::ffi::c_void;
    use std::sync::OnceLock;
    use windows::Win32::Foundation::HANDLE;
    use windows::Win32::UI::WindowsAndMessaging::REGISTER_NOTIFICATION_FLAGS;
    /// DEVICE_NOTIFY_CALLBACK: the recipient is a callback, not a window.
    const NOTIFY_CALLBACK: REGISTER_NOTIFICATION_FLAGS = REGISTER_NOTIFICATION_FLAGS(2);
    use windows::Win32::System::Power::{
        DEVICE_NOTIFY_SUBSCRIBE_PARAMETERS, PowerRegisterSuspendResumeNotification,
    };

    static ENGINE: OnceLock<LightsEngine> = OnceLock::new();
    const PBT_APMSUSPEND: u32 = 4;
    const PBT_APMRESUMESUSPEND: u32 = 7;
    const PBT_APMRESUMEAUTOMATIC: u32 = 18;

    unsafe extern "system" fn callback(
        _ctx: *const c_void,
        kind: u32,
        _setting: *const c_void,
    ) -> u32 {
        if let Some(engine) = ENGINE.get() {
            match kind {
                PBT_APMSUSPEND => {
                    let _ = tauri::async_runtime::block_on(tokio::time::timeout(
                        std::time::Duration::from_secs(3),
                        engine.blackout_now(),
                    ));
                }
                PBT_APMRESUMESUSPEND | PBT_APMRESUMEAUTOMATIC => engine.set_sleeping(false),
                _ => {}
            }
        }
        if kind == PBT_APMRESUMESUSPEND || kind == PBT_APMRESUMEAUTOMATIC {
            crate::hotspot_sleep::restore_after_resume();
        }
        0
    }

    /// Lights go dark just before the PC sleeps and come back when it wakes.
    pub fn watch(engine: LightsEngine) {
        let _ = ENGINE.set(engine);
        // The parameters must stay alive for as long as the registration, so they are leaked.
        let params = Box::leak(Box::new(DEVICE_NOTIFY_SUBSCRIBE_PARAMETERS {
            Callback: Some(callback),
            Context: std::ptr::null_mut(),
        }));
        let mut handle: *mut c_void = std::ptr::null_mut();
        // SAFETY: `params` lives forever; the callback follows the documented signature.
        let code = unsafe {
            PowerRegisterSuspendResumeNotification(
                NOTIFY_CALLBACK,
                HANDLE(params as *mut _ as *mut c_void),
                &mut handle,
            )
        };
        if code.0 != 0 {
            tracing::warn!(
                "lights will not follow the PC to sleep (Windows error {})",
                code.0
            );
        }
    }
}

#[cfg(not(windows))]
mod sleep {
    pub fn watch(_: crate::hw_lights::LightsEngine) {}
}

#[cfg(test)]
mod tests {
    use super::*;

    fn view(uuid: &str, connected: bool) -> SessionView {
        SessionView {
            app_uuid: uuid.into(),
            app_name: "G".into(),
            connected,
        }
    }

    #[test]
    fn the_session_payload_is_read_and_an_empty_one_means_nothing_runs() {
        let v = parse_session(
            r#"{"app_uuid":"u1","app_name":"Elden Ring","device":"S24","connected":true}"#,
        )
        .unwrap();
        assert_eq!(
            v,
            SessionView {
                app_uuid: "u1".into(),
                app_name: "Elden Ring".into(),
                connected: true
            }
        );
        let none = parse_session("{}").unwrap();
        assert!(none.app_uuid.is_empty() && !none.connected);
        assert!(parse_session("not json").is_none());
    }

    #[test]
    fn a_stream_starts_when_a_device_connects_and_ends_when_it_leaves() {
        let idle = view("", false);
        let launched = view("u1", false);
        let live = view("u1", true);
        let p = plan_stream(Some(&idle), &launched);
        assert_eq!(
            p,
            StreamPlan {
                game_started: true,
                stream_started: false,
                stream_ended: false
            }
        );
        let p = plan_stream(Some(&launched), &live);
        assert_eq!(
            p,
            StreamPlan {
                game_started: false,
                stream_started: true,
                stream_ended: false
            }
        );
        let p = plan_stream(Some(&live), &view("u1", false));
        assert_eq!(
            p,
            StreamPlan {
                game_started: false,
                stream_started: false,
                stream_ended: true
            }
        );
        let p = plan_stream(Some(&live), &view("", false));
        assert!(p.stream_ended && !p.stream_started);
    }

    #[test]
    fn a_launch_and_connect_in_one_step_does_both() {
        let p = plan_stream(None, &view("u1", true));
        assert!(p.game_started && p.stream_started && !p.stream_ended);
    }

    #[test]
    fn switching_games_mid_stream_starts_a_new_stream_without_ending_the_old_one_twice() {
        let p = plan_stream(Some(&view("u1", true)), &view("u2", true));
        assert!(p.game_started && p.stream_started);
    }

    #[test]
    fn bad_light_requests_are_refused_in_plain_words() {
        assert!(check_lights(&LightsChange::default()).is_ok());
        let bad = LightsChange {
            effect: Some("strobe".into()),
            ..Default::default()
        };
        assert!(check_lights(&bad).is_err());
    }

    #[test]
    fn the_body_has_the_contract_keys() {
        let s = HwSettings::default();
        let b = HardwareBody {
            cpu: CpuReading::default(),
            gpu: GpuReading::default(),
            lights: lights_body(&s.lights, Owner::None, &[]),
            power: PowerBody {
                plan: None,
                plans: vec![],
                stay_awake_streaming: false,
            },
            is_laptop: true,
        };
        let v = serde_json::to_value(b).unwrap();
        for k in ["cpu", "gpu", "lights", "power", "is_laptop"] {
            assert!(v.get(k).is_some(), "missing {k}");
        }
        assert!(v.get("fans").is_none());
        assert!(v["gpu"]["fan_rpm"].is_null() && v["cpu"]["celsius"].is_null());
        assert_eq!(v["lights"]["match_game"], false);
        assert!(v["power"]["plan"].is_null());
    }

    #[test]
    fn plain_hw_error_strips_raw_os_details_and_paths() {
        let saved = plain_hw_error(
            "save hardware settings",
            r"could not save the PC settings: C:\Users\secret\hardware.json: Access is denied. (os error 5)",
        );
        assert!(!saved.contains("hardware.json"));
        assert!(!saved.contains("os error"));
        assert!(saved.contains("could not be saved"));

        let openrgb = plain_hw_error("start OpenRGB", "OpenRGB would not start: os error 2");
        assert!(!openrgb.contains("os error"));
        assert!(openrgb.contains("OpenRGB could not be started"));

        let elevated = plain_hw_error(
            "run elevated lights script",
            "Could not ask Windows for permission: os error 740",
        );
        assert!(!elevated.contains("os error"));
        assert!(elevated.contains("Windows"));
    }
}
