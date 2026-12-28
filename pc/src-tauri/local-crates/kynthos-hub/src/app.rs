//! The hub's routes under `/api/v1`: same JSON and same device-token auth as the PC.

use crate::config::HubConfig;
use crate::pc::{self, PcStatus, WakeError};
use crate::store::{HandOverError, HubDevices};
use axum::{
    Json, Router,
    extract::{ConnectInfo, DefaultBodyLimit, Query, Request, State},
    http::{HeaderMap, StatusCode, header},
    middleware::{self, Next},
    response::{IntoResponse, Response},
    routing::{get, post},
};
use chrono::Utc;
use kynthos_hub_core::devices::{constant_time_eq, reported_app_version};
use kynthos_hub_core::error::{ApiError, ApiResult};
use kynthos_hub_core::pc_info::PcInfo;
use kynthos_hub_core::tv_channel::TvChannel;
use kynthos_hub_core::updates::{self, AbiQuery, Latest};
use serde::Deserialize;
use serde_json::{Value, json};
use std::collections::{HashMap, VecDeque};
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// The header that carries the hub admin secret on a hand-over.
pub const ADMIN_HEADER: &str = "x-kynthos-hub-admin";
/// Wrong tokens or wrong admin secrets one address may try per minute before it is turned away.
pub(crate) const MAX_FAILURES_PER_MINUTE: usize = 20;
const FAILURE_WINDOW: Duration = Duration::from_secs(60);
/// A hand-over is a few device records and maybe the wall.
const HAND_OVER_BODY_LIMIT: usize = 256 * 1024;

/// Failed logins per address, for the per-minute limit.
#[derive(Default)]
pub struct Failures(Mutex<HashMap<IpAddr, VecDeque<Instant>>>);

/// Addresses remembered at once; the oldest is dropped past this, so a flood of spoofed addresses
/// cannot grow the map or make every call walk a huge one.
pub(crate) const MAX_TRACKED_ADDRESSES: usize = 1024;

impl Failures {
    fn trim(at: &mut VecDeque<Instant>, now: Instant) {
        while at.front().is_some_and(|t| now - *t >= FAILURE_WINDOW) {
            at.pop_front();
        }
    }

    fn prune(map: &mut HashMap<IpAddr, VecDeque<Instant>>, now: Instant) {
        map.retain(|_, at| {
            Self::trim(at, now);
            !at.is_empty()
        });
    }

    pub fn blocked(&self, ip: IpAddr) -> bool {
        let mut map = self.0.lock().unwrap_or_else(|e| e.into_inner());
        let Some(at) = map.get_mut(&ip) else {
            return false;
        };
        Self::trim(at, Instant::now());
        if at.is_empty() {
            map.remove(&ip);
            return false;
        }
        at.len() >= MAX_FAILURES_PER_MINUTE
    }

    pub fn record(&self, ip: IpAddr) {
        let mut map = self.0.lock().unwrap_or_else(|e| e.into_inner());
        let now = Instant::now();
        if map.len() >= MAX_TRACKED_ADDRESSES && !map.contains_key(&ip) {
            Self::prune(&mut map, now);
            if map.len() >= MAX_TRACKED_ADDRESSES {
                let oldest = map
                    .iter()
                    .filter_map(|(ip, at)| at.back().map(|t| (*t, *ip)))
                    .min()
                    .map(|(_, ip)| ip);
                if let Some(oldest) = oldest {
                    map.remove(&oldest);
                }
            }
        }
        let at = map.entry(ip).or_default();
        Self::trim(at, now);
        if at.len() >= MAX_FAILURES_PER_MINUTE * 2 {
            at.pop_front();
        }
        at.push_back(now);
    }

    #[cfg(test)]
    pub(crate) fn tracked(&self) -> usize {
        self.0.lock().unwrap_or_else(|e| e.into_inner()).len()
    }
}
pub struct HubState {
    pub config: HubConfig,
    pub builds: PathBuf,
    pub tv: Arc<TvChannel>,
    pub devices: tokio::sync::Mutex<HubDevices>,
    /// Phones that joined through the away relay (a one-time code from the TV). Kept apart from
    /// `devices` because the PC's hand-over replaces that list whole.
    pub relay_devices: tokio::sync::Mutex<HubDevices>,
    /// The one-time codes the TV made for the relay.
    pub invites: crate::relay::Invites,
    pub admin_secret: String,
    pub fingerprint: String,
    pub pc: PcStatus,
    /// What the PC handed over about itself (cards, addresses, hello URLs); see `pc_info`.
    pub pc_info: Mutex<PcInfo>,
    /// Where `pc_info` is kept so a hub restart does not forget how to wake the PC.
    pub pc_info_path: PathBuf,
    pub failures: Failures,
}

impl HubState {
    pub fn pc_info(&self) -> PcInfo {
        self.pc_info
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    /// Keeps the PC info a hand-over carried (checked and tidied), in memory and on disk.
    fn remember_pc_info(&self, info: &PcInfo) {
        // An explicit pc object replaces what was stored, empty lists included (so stale cards can be
        // cleared); a hand-over with no pc key never gets here and keeps the old one.
        let info = info.cleaned();
        match serde_json::to_vec_pretty(&info) {
            Ok(bytes) => {
                if let Err(e) = crate::files::write_atomic(&self.pc_info_path, &bytes) {
                    tracing::warn!("could not save the PC info: {e}");
                }
            }
            Err(e) => tracing::warn!("could not write the PC info: {e}"),
        }
        *self.pc_info.lock().unwrap_or_else(|e| e.into_inner()) = info;
    }
}

/// The PC info saved by an earlier hand-over; empty when there is none.
pub fn load_pc_info(path: &std::path::Path) -> PcInfo {
    std::fs::read(path)
        .ok()
        .and_then(|bytes| serde_json::from_slice::<PcInfo>(&bytes).ok())
        .map(|info| info.cleaned())
        .unwrap_or_default()
}

pub type Shared = Arc<HubState>;

fn caller(req_ext: &axum::http::Extensions) -> IpAddr {
    req_ext
        .get::<ConnectInfo<SocketAddr>>()
        .map_or(IpAddr::V4(Ipv4Addr::UNSPECIFIED), |c| c.0.ip())
}

fn too_many_failures() -> Response {
    ApiError(
        StatusCode::TOO_MANY_REQUESTS,
        "Too many wrong tries, wait a minute".into(),
    )
    .into_response()
}

pub fn router(state: Shared) -> Router {
    let protected = Router::new()
        .merge(kynthos_hub_core::tv_channel::routes().with_state(state.tv.clone()))
        .route("/kynthos/latest", get(latest))
        .route("/kynthos/apk", get(apk))
        .route("/pc/wake", post(pc_wake))
        .route("/pc/status", get(pc_status))
        // The TV makes codes for away phones and removes them from the home network too.
        .route("/relay/invite", post(crate::relay::invite))
        .route("/relay/revoke", post(crate::relay::revoke))
        .route_layer(middleware::from_fn_with_state(state.clone(), require_token));
    let public = Router::new().route("/hello", get(hello)).route(
        "/hub/devices",
        post(hand_over).layer(DefaultBodyLimit::max(HAND_OVER_BODY_LIMIT)),
    );
    Router::new()
        .nest("/api/v1", public.merge(protected))
        .with_state(state)
}

async fn require_token(State(state): State<Shared>, mut req: Request, next: Next) -> Response {
    let ip = caller(req.extensions());
    if state.failures.blocked(ip) {
        return too_many_failures();
    }
    let token = req
        .headers()
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.strip_prefix("Bearer "))
        .map(str::to_string);
    let device = match token {
        Some(t) => state.authenticate(&t, Utc::now()).await,
        None => None,
    };
    let Some(mut device) = device else {
        state.failures.record(ip);
        return ApiError(StatusCode::UNAUTHORIZED, "Not paired".into()).into_response();
    };
    device.app_version = reported_app_version(req.headers());
    device.last_ip = Some(ip.to_string());
    // Nested routers may or may not see the /api/v1 prefix; compare without it.
    let path = req.uri().path();
    let path = path.strip_prefix("/api/v1").unwrap_or(path).to_string();
    if !device.allows(req.method().as_str(), &path) {
        return ApiError(
            StatusCode::FORBIDDEN,
            format!("{} is not allowed to do that", device.name),
        )
        .into_response();
    }
    req.extensions_mut().insert(device);
    next.run(req).await
}

async fn hello(State(state): State<Shared>) -> Json<Value> {
    Json(json!({
        "product": "Kynthos hub",
        "name": state.config.name,
        "hostName": state.config.name,
        "role": "hub",
        "version": env!("CARGO_PKG_VERSION"),
        "apiPort": state.config.port,
        "apiPath": "/api/v1",
        "fp": state.fingerprint,
        "relayUrl": state.config.public_relay_url(),
    }))
}

#[derive(Deserialize)]
struct HandOver {
    devices: Vec<kynthos_hub_core::devices::PairedDevice>,
    #[serde(default)]
    wall: Option<Value>,
    /// Replace a wall the hub already has (otherwise the hub keeps its own: it is the newer copy).
    #[serde(default)]
    replace_wall: bool,
    /// How to wake the PC and tell whether it is up (sent with every hand-over).
    #[serde(default)]
    pc: Option<PcInfo>,
}

fn admin_ok(state: &HubState, headers: &HeaderMap) -> bool {
    headers
        .get(ADMIN_HEADER)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|given| constant_time_eq(given.trim(), &state.admin_secret))
}

async fn hand_over(
    State(state): State<Shared>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    Json(body): Json<HandOver>,
) -> ApiResult<Value> {
    if state.failures.blocked(peer.ip()) {
        return Err(ApiError(
            StatusCode::TOO_MANY_REQUESTS,
            "Too many wrong tries, wait a minute".into(),
        ));
    }
    if !admin_ok(&state, &headers) {
        state.failures.record(peer.ip());
        return Err(ApiError(StatusCode::UNAUTHORIZED, "Not allowed".into()));
    }
    apply_hand_over(&state, body).await
}

async fn apply_hand_over(state: &HubState, body: HandOver) -> ApiResult<Value> {
    let pc_info = body.pc.clone();
    // The wall first: a wall the channel refuses changes nothing at all.
    let take_wall = body.replace_wall || !state.tv.has_wall();
    if let Some(wall) = body.wall.filter(|w| take_wall && !w.is_null()) {
        state
            .tv
            .set_wall(wall)
            .map_err(|_| ApiError(StatusCode::BAD_REQUEST, "That wall is not usable".into()))?;
    }
    let count = state
        .devices
        .lock()
        .await
        .replace(body.devices)
        .map_err(|e| match e {
            HandOverError::TooMany => {
                ApiError(StatusCode::PAYLOAD_TOO_LARGE, "Too many devices".into())
            }
            HandOverError::BadDevice(why) => ApiError(StatusCode::BAD_REQUEST, why.into()),
            HandOverError::Save(e) => {
                tracing::error!("hub could not save the device list: {e}");
                ApiError(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    "The device list could not be saved".into(),
                )
            }
        })?;
    if let Some(info) = &pc_info {
        state.remember_pc_info(info);
    }
    Ok(Json(json!({ "ok": true, "devices": count })))
}

async fn latest(State(state): State<Shared>, Query(q): Query<AbiQuery>) -> ApiResult<Latest> {
    updates::latest(&state.builds, &q)
}

async fn apk(State(state): State<Shared>, Query(q): Query<AbiQuery>) -> Result<Response, ApiError> {
    updates::apk(&state.builds, &q).await
}

async fn pc_wake(State(state): State<Shared>) -> ApiResult<Value> {
    if !state.pc.may_wake() {
        return Err(ApiError(
            StatusCode::TOO_MANY_REQUESTS,
            "The PC was just asked to wake".into(),
        ));
    }
    let plan = pc::wake_plan(&state.config, &state.pc_info());
    match pc::wake(&plan).await {
        Ok(sent) => Ok(Json(json!({ "ok": true, "sent": sent }))),
        Err(WakeError::NotConfigured) => Err(ApiError(
            StatusCode::SERVICE_UNAVAILABLE,
            "The hub does not know the PC's address yet".into(),
        )),
        Err(WakeError::Send(e)) => {
            tracing::warn!("wake-on-lan failed: {e}");
            Err(ApiError(
                StatusCode::BAD_GATEWAY,
                "The wake signal could not be sent".into(),
            ))
        }
    }
}

async fn pc_status(State(state): State<Shared>) -> ApiResult<Value> {
    let (awake, checked) = match state.pc.cached() {
        Some(hit) => hit,
        None => {
            let urls = pc::hello_urls(&state.config, &state.pc_info());
            let awake = pc::probe_any(&urls).await;
            state.pc.store(awake)
        }
    };
    Ok(Json(
        json!({ "awake": awake, "checked_at": checked.to_rfc3339() }),
    ))
}
