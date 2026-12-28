//! Everything the public pairing routes need, with no Tauri handle inside, so
//! the routes can be tested with plain requests.

use crate::auth::DeviceStore;
use crate::host_pair::HostPairBackend;
use crate::pair_request::PairRequests;
use crate::rate_limit::{FailureGuard, RateLimiter, retry_after_secs};
use axum::{
    Json,
    extract::{ConnectInfo, FromRequestParts},
    http::{HeaderValue, StatusCode, header, request::Parts},
    response::{IntoResponse, Response},
};
use chrono::Utc;
use serde::Serialize;
use std::convert::Infallible;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::sync::Mutex as AsyncMutex;

pub type DevicesHandle = Arc<AsyncMutex<DeviceStore>>;

/// Sends an app event (name, JSON payload) to the PC's own UI.
pub type Emitter = Arc<dyn Fn(&str, serde_json::Value) + Send + Sync>;

/// Facts `/hello` reports.
#[derive(Debug, Clone)]
pub struct HostInfo {
    pub version: String,
    pub host_name: String,
    pub host_id: String,
    pub port: u16,
}

/// Marks a request as having come in on the home-network (TLS) listener. The LAN router adds it
/// to every request; the Tailscale and localhost routers never do, so the older pairing flow on
/// those stays exactly as it was.
#[derive(Debug, Clone)]
pub struct LanListener {
    /// SHA-256 of the certificate this listener serves (64 lowercase hex characters).
    pub fp: String,
}

#[derive(Clone)]
pub struct PairState {
    pub devices: DevicesHandle,
    pub requests: Arc<Mutex<PairRequests>>,
    pub limiter: Arc<RateLimiter>,
    pub failures: Arc<FailureGuard>,
    pub info: Arc<HostInfo>,
    pub emit: Emitter,
    pub host_pair: Arc<dyn HostPairBackend>,
    /// Fingerprint of the home-network certificate while LAN mode is on.
    pub lan_fp: Arc<Mutex<Option<String>>>,
    /// Addresses the home-network listeners are bound to, each with its own port (empty while LAN
    /// mode is off). Endpoint lists only offer a home or hotspot address while it is bound.
    pub lan_bound: Arc<Mutex<Vec<(Ipv4Addr, u16)>>>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PairingStatus {
    pub open: bool,
    pub expires_in_seconds: i64,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Hello {
    pub product: &'static str,
    pub version: String,
    pub host_name: String,
    pub host_id: String,
    /// Same value as `host_id`: the one key a phone or TV stores this PC under.
    pub pc_id: String,
    /// The Windows computer name, read now.
    pub pc_name: String,
    /// `laptop` (a battery exists) or `desktop`.
    pub kind: &'static str,
    pub api_port: u16,
    pub api_path: &'static str,
    pub pairing: PairingStatus,
    /// SHA-256 of the home-network certificate (lowercase hex); only while LAN mode is on.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub fp: Option<String>,
}

impl PairState {
    pub fn new(
        devices: DevicesHandle,
        info: HostInfo,
        emit: Emitter,
        host_pair: Arc<dyn HostPairBackend>,
    ) -> Self {
        Self {
            devices,
            requests: Arc::new(Mutex::new(PairRequests::default())),
            limiter: Arc::new(RateLimiter::public_defaults()),
            failures: Arc::new(FailureGuard::default()),
            info: Arc::new(info),
            emit,
            host_pair,
            lan_fp: Arc::new(Mutex::new(None)),
            lan_bound: Arc::new(Mutex::new(Vec::new())),
        }
    }

    /// Keeps the app variant a device reported with its pairing request.
    pub fn set_request_variant(&self, request_id: &str, variant: Option<String>) {
        if let Ok(mut requests) = self.requests.lock() {
            requests.set_variant(request_id, variant);
        }
    }

    pub fn emit(&self, event: &str, payload: serde_json::Value) {
        (self.emit)(event, payload);
    }

    /// Records (or clears) the home-network certificate fingerprint.
    pub fn set_lan_fp(&self, fp: Option<String>) {
        if let Ok(mut slot) = self.lan_fp.lock() {
            *slot = fp;
        }
    }

    /// Records which home-network addresses are being served now.
    pub fn set_lan_bound(&self, bound: Vec<(Ipv4Addr, u16)>) {
        if let Ok(mut slot) = self.lan_bound.lock() {
            *slot = bound;
        }
    }

    pub fn lan_bound(&self) -> Vec<(Ipv4Addr, u16)> {
        self.lan_bound.lock().map(|s| s.clone()).unwrap_or_default()
    }

    pub fn lan_fingerprint(&self) -> Option<String> {
        self.lan_fp.lock().ok().and_then(|s| s.clone())
    }

    /// Removes a paired device, and its streaming host client when no other device uses the same
    /// name there. Returns whether the device existed.
    pub async fn revoke_device(&self, device_id: &str) -> bool {
        let (gone, keep_host_client) = {
            let mut devices = self.devices.lock().await;
            let gone = devices.revoke_device(device_id);
            let keep = gone
                .as_ref()
                .and_then(|d| d.host_client_name.as_deref())
                .is_some_and(|name| devices.host_name_in_use(name, device_id));
            (gone, keep)
        };
        let Some(device) = gone else {
            return false;
        };
        if let Ok(mut requests) = self.requests.lock() {
            requests.forget_device(device_id);
        }
        if let Some(name) = device.host_client_name.as_deref()
            && !keep_host_client
            && let Err(e) = self.remove_host_client(name, device.is_guest()).await
        {
            tracing::warn!("could not remove {name} from the streaming host: {e:?}");
        }
        true
    }

    /// Removes a host client of a device that is gone. A guest's stream is ended with it.
    pub async fn remove_host_client(
        &self,
        name: &str,
        guest: bool,
    ) -> Result<usize, crate::host_pair::HostPairError> {
        if guest {
            self.host_pair.end_client(name).await
        } else {
            self.host_pair.unpair_client(name).await
        }
    }

    /// Whether a pairing code is active, and for how long.
    pub async fn pairing_status(&self) -> PairingStatus {
        let now = Utc::now();
        let until = self.devices.lock().await.pairing_open_until(now);
        match until {
            Some(t) => PairingStatus {
                open: true,
                expires_in_seconds: (t - now).num_seconds().max(0),
            },
            None => PairingStatus {
                open: false,
                expires_in_seconds: 0,
            },
        }
    }

    pub async fn hello(&self) -> Hello {
        Hello {
            product: "Kynthos",
            version: self.info.version.clone(),
            host_name: self.info.host_name.clone(),
            host_id: self.info.host_id.clone(),
            pc_id: self.info.host_id.clone(),
            pc_name: crate::identity::computer_name(),
            kind: crate::identity::pc_kind(),
            api_port: self.info.port,
            api_path: "/api/v1",
            pairing: self.pairing_status().await,
            fp: self.lan_fingerprint(),
        }
    }

    /// The `/hello` JSON as text (the UDP beacon's answer).
    pub async fn hello_json(&self) -> String {
        serde_json::to_string(&self.hello().await).unwrap_or_default()
    }

    /// `Err` is the 429 answer to send.
    #[allow(clippy::result_large_err)]
    pub fn rate_check(&self, ip: IpAddr) -> Result<(), Response> {
        self.limiter.check(ip, Instant::now()).map_err(too_many)
    }
}

/// The caller's address; localhost when the server gave none (router tests).
pub struct ClientIp(pub IpAddr);

impl<S: Send + Sync> FromRequestParts<S> for ClientIp {
    type Rejection = Infallible;

    async fn from_request_parts(parts: &mut Parts, _: &S) -> Result<Self, Self::Rejection> {
        Ok(ClientIp(client_ip(parts)))
    }
}

/// `came_from_home` for handlers.
pub struct FromHome(pub bool);

impl<S: Send + Sync> FromRequestParts<S> for FromHome {
    type Rejection = Infallible;

    async fn from_request_parts(parts: &mut Parts, _: &S) -> Result<Self, Self::Rejection> {
        Ok(FromHome(came_from_home(&parts.extensions)))
    }
}

/// The certificate fingerprint when the request came in on the home-network (TLS) listener.
pub struct LanFp(pub Option<String>);

impl<S: Send + Sync> FromRequestParts<S> for LanFp {
    type Rejection = Infallible;

    async fn from_request_parts(parts: &mut Parts, _: &S) -> Result<Self, Self::Rejection> {
        Ok(LanFp(
            parts.extensions.get::<LanListener>().map(|l| l.fp.clone()),
        ))
    }
}

/// Whether a peer address is one of the home network's own. The away connection's addresses
/// (100.64.0.0/10) and this PC itself are not.
pub fn is_home_peer(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => v4.is_private() || v4.is_link_local(),
        IpAddr::V6(_) => false,
    }
}

/// Whether a request came in on the home-network listener from a home address: the only way a
/// guest gets in. No known address means no.
pub fn came_from_home(extensions: &axum::http::Extensions) -> bool {
    extensions.get::<LanListener>().is_some()
        && extensions
            .get::<ConnectInfo<SocketAddr>>()
            .is_some_and(|c| is_home_peer(c.0.ip()))
}

/// The 403 for a guest pass used away from home.
pub fn home_only() -> Response {
    error_with_reason(
        StatusCode::FORBIDDEN,
        "A guest pass only works on the home Wi-Fi.",
        "homeOnly",
    )
}

pub fn client_ip(parts: &Parts) -> IpAddr {
    parts
        .extensions
        .get::<ConnectInfo<SocketAddr>>()
        .map(|c| c.0.ip())
        .unwrap_or(IpAddr::V4(Ipv4Addr::LOCALHOST))
}

/// `{"error": ..., "reason": ...}` with a status.
pub fn error_with_reason(status: StatusCode, message: &str, reason: &str) -> Response {
    (
        status,
        Json(serde_json::json!({ "error": message, "reason": reason })),
    )
        .into_response()
}

/// Parses a small public body by hand. The handlers take the body as bytes and call this only
/// after `rate_check`, so a malformed body still costs the caller a token.
#[allow(clippy::result_large_err)]
pub fn parse_body<T: serde::de::DeserializeOwned>(bytes: &[u8]) -> Result<T, Response> {
    serde_json::from_slice(bytes).map_err(|_| {
        error_with_reason(
            StatusCode::BAD_REQUEST,
            "The request body is not valid.",
            "invalid",
        )
    })
}

/// 429 with `Retry-After`.
pub fn too_many(wait: Duration) -> Response {
    too_many_because(wait, "Too many tries. Wait a minute and try again.")
}

/// 429 with `Retry-After` and a specific message.
pub fn too_many_because(wait: Duration, message: &str) -> Response {
    let secs = retry_after_secs(wait);
    let mut res = (
        StatusCode::TOO_MANY_REQUESTS,
        Json(serde_json::json!({
            "error": message,
            "reason": "rateLimited",
            "retryAfterSeconds": secs,
        })),
    )
        .into_response();
    if let Ok(v) = HeaderValue::from_str(&secs.to_string()) {
        res.headers_mut().insert(header::RETRY_AFTER, v);
    }
    res
}
