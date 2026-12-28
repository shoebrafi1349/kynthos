//! The away relay: the hub's TV channel, published to the internet through Tailscale Funnel.
//!
//! It replaces the Supabase relay for phones that are away from home (and for the TV they talk to).
//! The same device tokens as at home, the same TV-channel routes and JSON, so a client only needs
//! another base address. A separate plain-HTTP listener on 127.0.0.1 (Funnel terminates TLS and
//! proxies to it) serves ONLY these routes under `/relay/v1`; the home API, updates, the PC and
//! the hand-over are never reachable there.
//!
//! * `GET  /relay/v1/hello`   public, says what this is
//! * `POST /relay/v1/claim`   public, rate limited: a one-time code from the TV becomes a phone token
//! * `POST /relay/v1/invite`  TV only: makes the one-time code (10 minutes, one use)
//! * `POST /relay/v1/revoke`  TV only: removes a phone that claimed through the relay
//! * `/relay/v1/tv/...`       the TV channel (events, photos, wall, state, edge) with a device token
//!
//! The TV keeps its live connection with the long-poll `GET /tv/events` (held 20 s), which works
//! through Funnel as it is; no WebSocket is needed.

use crate::app::{HubState, Shared};
use crate::store::HandOverError;
use axum::{
    Extension, Json, Router,
    extract::{ConnectInfo, DefaultBodyLimit, Request, State},
    http::{HeaderMap, StatusCode, header},
    middleware::{self, Next},
    response::{IntoResponse, Response},
    routing::{get, post},
};
use chrono::{DateTime, Duration, Utc};
use kynthos_hub_core::devices::{DeviceAccess, DeviceRole, PairedDevice, RelayLink, hash_token};
use kynthos_hub_core::error::{ApiError, ApiResult};
use rand::Rng;
use serde::Deserialize;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::sync::{Arc, Mutex};

/// How long an invite code lives.
pub const INVITE_MINUTES: i64 = 10;
/// Open (unused, unexpired) invites at once.
const MAX_OPEN_INVITES: usize = 20;
/// No 0, O, 1 or I: a code read off a TV screen and typed on a phone.
const CODE_ALPHABET: &[u8] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
const CODE_LENGTH: usize = 8;
const MAX_NAME_CHARS: usize = 30;
/// Claim, invite and revoke bodies are tiny.
const SMALL_BODY_LIMIT: usize = 4 * 1024;
const MAX_CONNECTIONS: usize = 64;
const HEADER_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(10);

/// Claim attempts over the whole relay in a minute, whoever they come from.
const CLAIMS_PER_MINUTE: usize = 60;
/// Requests with an unknown token over the whole relay in a minute. Beyond it unknown tokens get a 429
/// at once; a known token is never held back by this.
const BAD_TOKENS_PER_MINUTE: usize = 120;
const WINDOW: std::time::Duration = std::time::Duration::from_secs(60);
/// Requests one address may have running at once.
const MAX_IN_FLIGHT_PER_ADDRESS: usize = 8;
/// A normal request must finish within this; the long polls and photo uploads get the longer one.
const REQUEST_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(10);
const LONG_REQUEST_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(30);

/// A sliding one-minute count with one bucket for everybody (not per address).
#[derive(Default)]
pub struct Window(Mutex<std::collections::VecDeque<std::time::Instant>>);

impl Window {
    /// Counts one attempt; false when `limit` attempts already happened in the last minute (the
    /// refused attempt is not counted).
    pub fn hit(&self, limit: usize) -> bool {
        let mut at = self.0.lock().unwrap_or_else(|e| e.into_inner());
        let now = std::time::Instant::now();
        while at.front().is_some_and(|t| now - *t >= WINDOW) {
            at.pop_front();
        }
        if at.len() >= limit {
            return false;
        }
        at.push_back(now);
        true
    }
}

/// Requests running now, per address, so one address cannot use up the relay's connections.
#[derive(Default)]
pub struct InFlight(Mutex<HashMap<IpAddr, usize>>);

pub struct InFlightGuard<'a> {
    owner: &'a InFlight,
    ip: IpAddr,
}

impl InFlight {
    /// A place for `ip`, or `None` when it already has `cap` requests running.
    pub fn enter(&self, ip: IpAddr, cap: usize) -> Option<InFlightGuard<'_>> {
        let mut map = self.0.lock().unwrap_or_else(|e| e.into_inner());
        let n = map.entry(ip).or_insert(0);
        if *n >= cap {
            return None;
        }
        *n += 1;
        Some(InFlightGuard { owner: self, ip })
    }

    #[cfg(test)]
    pub(crate) fn tracked(&self) -> usize {
        self.0.lock().unwrap_or_else(|e| e.into_inner()).len()
    }
}

impl Drop for InFlightGuard<'_> {
    fn drop(&mut self) {
        let mut map = self.owner.0.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(n) = map.get_mut(&self.ip) {
            *n -= 1;
            if *n == 0 {
                map.remove(&self.ip);
            }
        }
    }
}

/// How long a request to `path` may take in all (headers excluded: hyper times those out).
pub fn request_timeout(path: &str) -> std::time::Duration {
    const LONG: [&str; 3] = [
        "/relay/v1/tv/events",
        "/relay/v1/tv/edge",
        "/relay/v1/tv/photo",
    ];
    if LONG.contains(&path) {
        LONG_REQUEST_TIMEOUT
    } else {
        REQUEST_TIMEOUT
    }
}

/// The one-time codes the TV made, by hash (the code itself is never kept). Memory only: a restart
/// of the hub cancels open codes, which is harmless (the TV makes another). Also holds the relay's
/// global attempt windows.
#[derive(Default)]
pub struct Invites {
    open: Mutex<HashMap<String, Invite>>,
    /// Claim attempts, all addresses together.
    claims: Window,
    /// Requests with an unknown token, all addresses together.
    bad_tokens: Window,
}

struct Invite {
    name: String,
    expires: DateTime<Utc>,
}

#[derive(Debug, PartialEq, Eq)]
pub enum InviteError {
    TooMany,
}

fn code_hash(code: &str) -> String {
    Sha256::digest(code.trim().to_ascii_uppercase().as_bytes())
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect()
}

fn make_code() -> String {
    let mut rng = rand::rng();
    (0..CODE_LENGTH)
        .map(|_| CODE_ALPHABET[rng.random_range(0..CODE_ALPHABET.len())] as char)
        .collect()
}

impl Invites {
    /// A new code for a phone called `name`, valid `INVITE_MINUTES` from `now`.
    pub fn make(
        &self,
        name: &str,
        now: DateTime<Utc>,
    ) -> Result<(String, DateTime<Utc>), InviteError> {
        let mut open = self.open.lock().unwrap_or_else(|e| e.into_inner());
        open.retain(|_, i| i.expires > now);
        if open.len() >= MAX_OPEN_INVITES {
            return Err(InviteError::TooMany);
        }
        let code = make_code();
        let expires = now + Duration::minutes(INVITE_MINUTES);
        open.insert(
            code_hash(&code),
            Invite {
                name: name.to_string(),
                expires,
            },
        );
        Ok((code, expires))
    }

    /// Uses the code up: its name when it is open and unexpired, `None` otherwise (or used before).
    pub fn redeem(&self, code: &str, now: DateTime<Utc>) -> Option<String> {
        let mut open = self.open.lock().unwrap_or_else(|e| e.into_inner());
        open.retain(|_, i| i.expires > now);
        open.remove(&code_hash(code)).map(|i| i.name)
    }
}

fn random_hex(bytes: usize) -> String {
    let mut buf = vec![0u8; bytes];
    rand::rng().fill(&mut buf[..]);
    buf.iter().map(|b| format!("{b:02x}")).collect()
}

/// The address the local proxy (Funnel) appended to `X-Forwarded-For`: the RIGHTMOST entry of the last
/// header line. Earlier entries are whatever the client sent and prove nothing. `None` for a missing
/// header or an entry that is not an IP address.
pub fn forwarded_ip(headers: &HeaderMap) -> Option<IpAddr> {
    headers
        .get_all("x-forwarded-for")
        .iter()
        .next_back()
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.rsplit(',').next())
        .and_then(|last| last.trim().parse::<IpAddr>().ok())
}

/// The address a request really came from: the peer, or, when the peer is this machine (Funnel's
/// proxy: nothing else can reach the loopback listener), the address the proxy appended. With no
/// usable header every such request shares the peer's address, which the global limits bound.
/// (The exact header Funnel sends must be checked live; see docs/architecture/hub-relay.md.)
pub fn client_ip(peer: IpAddr, headers: &HeaderMap) -> IpAddr {
    if !peer.is_loopback() {
        return peer;
    }
    forwarded_ip(headers).unwrap_or(peer)
}
fn caller(req: &Request) -> IpAddr {
    let peer = req
        .extensions()
        .get::<ConnectInfo<SocketAddr>>()
        .map_or(IpAddr::V4(Ipv4Addr::UNSPECIFIED), |c| c.0.ip());
    client_ip(peer, req.headers())
}

fn too_many_failures() -> Response {
    ApiError(
        StatusCode::TOO_MANY_REQUESTS,
        "Too many wrong tries, wait a minute".into(),
    )
    .into_response()
}

/// Token check for the relay's protected routes: the hub's device tokens (paired through the PC, or
/// claimed through this relay), the same per-address lockout as the home listener, and the same
/// role rules for the TV-channel paths.
async fn require_relay_token(
    State(state): State<Shared>,
    mut req: Request,
    next: Next,
) -> Response {
    let ip = caller(&req);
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
    // A known token is never held back by the lockouts below (they exist to slow guessing; a bucket
    // shared by everyone behind the proxy must not be a way to lock real devices out).
    let Some(device) = device else {
        if state.failures.blocked(ip) || !state.invites.bad_tokens.hit(BAD_TOKENS_PER_MINUTE) {
            return too_many_failures();
        }
        state.failures.record(ip);
        return ApiError(StatusCode::UNAUTHORIZED, "Not paired".into()).into_response();
    };
    let path = req.uri().path();
    let path = path.strip_prefix("/relay/v1").unwrap_or(path).to_string();
    // Invite and revoke are the relay's own; their handlers check the role (the TV only).
    let own = matches!(path.as_str(), "/invite" | "/revoke");
    if !own && !device.allows(req.method().as_str(), &path) {
        return ApiError(
            StatusCode::FORBIDDEN,
            format!("{} is not allowed to do that", device.name),
        )
        .into_response();
    }
    req.extensions_mut().insert(device);
    next.run(req).await
}

pub fn router(state: Shared) -> Router {
    let tv = kynthos_hub_core::tv_channel::routes().with_state(state.tv.clone());
    let small = || DefaultBodyLimit::max(SMALL_BODY_LIMIT);
    let protected = Router::new()
        .merge(tv)
        .route("/invite", post(invite).layer(small()))
        .route("/revoke", post(revoke).layer(small()))
        .route_layer(middleware::from_fn_with_state(
            state.clone(),
            require_relay_token,
        ));
    let public = Router::new()
        .route("/hello", get(hello))
        .route("/claim", post(claim).layer(small()));
    Router::new()
        .nest("/relay/v1", public.merge(protected))
        .with_state(state)
}

async fn hello(State(state): State<Shared>) -> Json<Value> {
    Json(json!({
        "product": "Kynthos hub relay",
        "role": "relay",
        "name": state.config.name,
        "version": env!("CARGO_PKG_VERSION"),
        "apiPath": "/relay/v1",
    }))
}

fn clean_name(raw: &str) -> Option<String> {
    let name = raw.trim();
    let ok = !name.is_empty()
        && name.chars().count() <= MAX_NAME_CHARS
        && !name.chars().any(char::is_control);
    ok.then(|| name.to_string())
}

#[derive(Deserialize)]
pub(crate) struct InviteBody {
    name: String,
}

pub(crate) async fn invite(
    State(state): State<Shared>,
    Extension(device): Extension<PairedDevice>,
    Json(body): Json<InviteBody>,
) -> ApiResult<Value> {
    if device.role != DeviceRole::Tv {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Only the TV can invite a phone".into(),
        ));
    }
    let name = clean_name(&body.name).ok_or_else(|| {
        ApiError(
            StatusCode::BAD_REQUEST,
            "Give the phone a name of 1 to 30 characters".into(),
        )
    })?;
    let (code, expires) = state.invites.make(&name, Utc::now()).map_err(|_| {
        ApiError(
            StatusCode::TOO_MANY_REQUESTS,
            "Too many open invites, use one or wait".into(),
        )
    })?;
    Ok(Json(
        json!({ "code": code, "expires_at": expires.to_rfc3339() }),
    ))
}

#[derive(Deserialize)]
struct ClaimBody {
    code: String,
    #[serde(default)]
    name: String,
}

async fn claim(
    State(state): State<Shared>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    Json(body): Json<ClaimBody>,
) -> ApiResult<Value> {
    let ip = client_ip(peer.ip(), &headers);
    if state.failures.blocked(ip) {
        return Err(ApiError(
            StatusCode::TOO_MANY_REQUESTS,
            "Too many wrong tries, wait a minute".into(),
        ));
    }
    if !state.invites.claims.hit(CLAIMS_PER_MINUTE) {
        return Err(ApiError(
            StatusCode::TOO_MANY_REQUESTS,
            "Too many tries, wait a minute".into(),
        ));
    }
    let code = body.code.trim();
    let invite_name = (6..=64)
        .contains(&code.len())
        .then(|| state.invites.redeem(code, Utc::now()))
        .flatten();
    let Some(invite_name) = invite_name else {
        state.failures.record(ip);
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "That code did not work. It may have run out; ask the TV for a new one.".into(),
        ));
    };
    let name = clean_name(&invite_name)
        .or_else(|| clean_name(&body.name))
        .unwrap_or_else(|| "Phone".to_string());
    let token = random_hex(32);
    let device = PairedDevice {
        id: random_hex(6),
        name: name.clone(),
        role: DeviceRole::Phone,
        paired_at: Utc::now(),
        last_seen: None,
        app_version: None,
        created_via: Some("relay".into()),
        last_ip: None,
        token_hash: hash_token(&token),
        host_client_name: None,
        host_pair_tries: 0,
        guest: false,
        expires_at: None,
        // Nobody pressed Allow on the PC for it.
        access: DeviceAccess::Player,
        relay: RelayLink::default(),
    };
    let id = device.id.clone();
    state
        .relay_devices
        .lock()
        .await
        .add(device)
        .map_err(|e| match e {
            HandOverError::TooMany => ApiError(
                StatusCode::INSUFFICIENT_STORAGE,
                "Too many phones are joined; remove one first".into(),
            ),
            other => {
                tracing::error!("hub could not save a relay device: {other:?}");
                ApiError(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    "The phone could not be saved".into(),
                )
            }
        })?;
    Ok(Json(
        json!({ "device_id": id, "token": token, "role": "phone", "name": name }),
    ))
}

#[derive(Deserialize)]
pub(crate) struct RevokeBody {
    device_id: String,
}

pub(crate) async fn revoke(
    State(state): State<Shared>,
    Extension(device): Extension<PairedDevice>,
    Json(body): Json<RevokeBody>,
) -> ApiResult<Value> {
    if device.role != DeviceRole::Tv {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Only the TV can remove a phone".into(),
        ));
    }
    let removed = state
        .relay_devices
        .lock()
        .await
        .remove(body.device_id.trim())
        .map_err(|e| {
            tracing::error!("hub could not save the relay devices: {e:?}");
            ApiError(
                StatusCode::INTERNAL_SERVER_ERROR,
                "The change could not be saved".into(),
            )
        })?;
    if removed {
        Ok(Json(json!({ "ok": true })))
    } else {
        Err(ApiError(
            StatusCode::NOT_FOUND,
            "No such phone joined through away mode".into(),
        ))
    }
}

/// Serves `router` as plain HTTP on `listener` for ever (Funnel proxies to it; the listener is
/// bound to 127.0.0.1 by the caller). Slow clients are cut off and open connections are capped.
pub async fn serve(listener: tokio::net::TcpListener, router: Router) {
    use hyper::{body::Incoming, server::conn::http1};
    use hyper_util::rt::{TokioIo, TokioTimer};
    use tower::Service;
    let permits = Arc::new(tokio::sync::Semaphore::new(MAX_CONNECTIONS));
    let in_flight = Arc::new(InFlight::default());
    loop {
        let (tcp, peer) = match listener.accept().await {
            Ok(pair) => pair,
            Err(e) => {
                tracing::warn!("relay could not accept: {e}");
                tokio::time::sleep(std::time::Duration::from_millis(100)).await;
                continue;
            }
        };
        let Ok(permit) = permits.clone().try_acquire_owned() else {
            continue;
        };
        let router = router.clone();
        let in_flight = in_flight.clone();
        tokio::spawn(async move {
            let _permit = permit;
            let service = hyper::service::service_fn(move |mut req: hyper::Request<Incoming>| {
                let mut router = router.clone();
                let in_flight = in_flight.clone();
                async move {
                    let ip = client_ip(peer.ip(), req.headers());
                    let Some(_place) = in_flight.enter(ip, MAX_IN_FLIGHT_PER_ADDRESS) else {
                        return Ok(too_many_failures());
                    };
                    let limit = request_timeout(req.uri().path());
                    req.extensions_mut().insert(ConnectInfo(peer));
                    // The whole request, body included, must be done in time (a trickling body or a
                    // stuck handler gives its place back); the long poll gets the longer limit.
                    match tokio::time::timeout(limit, router.call(req)).await {
                        Ok(answer) => answer,
                        Err(_) => Ok(ApiError(
                            StatusCode::REQUEST_TIMEOUT,
                            "That took too long".into(),
                        )
                        .into_response()),
                    }
                }
            });
            let mut conn = http1::Builder::new();
            conn.timer(TokioTimer::new())
                .header_read_timeout(HEADER_TIMEOUT);
            if let Err(e) = conn.serve_connection(TokioIo::new(tcp), service).await {
                tracing::debug!("relay connection from {peer} ended: {e}");
            }
        });
    }
}
impl HubState {
    /// The device a bearer token belongs to: devices handed over by the PC first, then phones that
    /// joined through the relay.
    pub async fn authenticate(&self, token: &str, now: DateTime<Utc>) -> Option<PairedDevice> {
        if let Some(d) = self.devices.lock().await.authenticate(token, now) {
            return Some(d);
        }
        self.relay_devices.lock().await.authenticate(token, now)
    }
}
