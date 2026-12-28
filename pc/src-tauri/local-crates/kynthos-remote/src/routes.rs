//! `/api/v1` routes. Everything except `/hello` and `/pair*` (see `hello`) requires
//! `Authorization: Bearer <token>`.

use crate::Shared;
use crate::auth::{DeviceAccess, DeviceRole};
use axum::{
    Json, Router,
    body::Body,
    extract::{Path, Query, Request, State},
    http::{StatusCode, header},
    middleware::{self, Next},
    response::{
        IntoResponse, Response,
        sse::{Event, KeepAlive, Sse},
    },
    routing::{get, post},
};
use chrono::Utc;
use futures::StreamExt;
use kynthos_apollo::{ApolloService, profile::Orientation};
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use tauri::Manager;
use tokio_stream::wrappers::BroadcastStream;

pub(crate) use kynthos_hub_core::error::ApiResult;

pub use kynthos_hub_core::error::{ApiError, hidden, internal};

pub(crate) fn not_ready(what: &str) -> ApiError {
    ApiError(
        StatusCode::SERVICE_UNAVAILABLE,
        format!("{what} is still starting"),
    )
}

pub fn router(state: Shared) -> Router {
    let protected = Router::new()
        .route("/status", get(status))
        .route("/downloads", get(no_downloads))
        .route("/search", get(no_search))
        .route("/library", get(library))
        .route("/library/collections", get(library_collections))
        .route("/library/orientation", post(set_orientation))
        .route("/launch-orientation", post(launch_orientation))
        .route("/covers/{uuid}", get(cover))
        .route("/events", get(events))
        .route("/notifications", get(notifications))
        .merge(crate::catalog::routes())
        .merge(crate::images::routes())
        .merge(crate::sessions::routes())
        .merge(crate::kynthos::routes())
        .merge(crate::pc::routes())
        .merge(crate::ready::routes())
        .merge(crate::power::routes())
        .merge(crate::laptop::routes())
        .merge(crate::pc_live::routes())
        .merge(crate::hw_api::routes())
        .merge(crate::lights::routes())
        .merge(crate::playtime::routes())
        .merge(crate::play::routes())
        .merge(crate::live::routes())
        .merge(crate::setup_health::routes())
        .merge(crate::launcher::routes())
        .merge(crate::streams::routes())
        .merge(crate::storage::routes())
        .merge(crate::art::routes())
        .merge(crate::uninstall::routes())
        .merge(crate::game_options::routes())
        .merge(crate::library_edit::routes())
        .merge(crate::missing::routes())
        .merge(crate::apollo_apps::routes())
        .merge(crate::files::routes())
        .merge(crate::host_pair::routes())
        .merge(crate::tv_channel::routes().with_state(state.tv.clone()))
        .merge(crate::wake_unlock::routes().with_state(state.unlock.clone()))
        .merge(crate::game_finds::routes::routes())
        .route_layer(middleware::from_fn_with_state(
            state.devices.clone(),
            require_token,
        ));

    // Only `crate::hello::PUBLIC_PATHS` answer without a token.
    Router::new()
        .nest("/api/v1", crate::hello::public_routes().merge(protected))
        .with_state(state)
        // Outermost: a web page's request or a rebinding host name never reaches a route.
        .layer(middleware::from_fn(crate::guard::host_and_origin))
}

/// Wraps routes so they need a paired device's bearer token (also used by tests).
pub(crate) async fn require_token(
    State(devices): State<crate::pair_state::DevicesHandle>,
    mut req: Request,
    next: Next,
) -> Response {
    let token = req
        .headers()
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.strip_prefix("Bearer "))
        .map(str::to_string);
    let from = req
        .extensions()
        .get::<axum::extract::ConnectInfo<std::net::SocketAddr>>()
        .map(|c| c.0.ip());
    let at_home = crate::pair_state::came_from_home(req.extensions());
    let store = devices.clone();
    let device = match token {
        Some(t) => {
            let mut devices = devices.lock().await;
            let found = match devices.authenticate_on(&t, Utc::now(), from, at_home) {
                Ok(d) => Some(d),
                Err(crate::auth::NoEntry::HomeOnly) => return crate::pair_state::home_only(),
                Err(crate::auth::NoEntry::Unknown) => None,
            };
            if let (Some(d), Some(v)) = (&found, crate::auth::reported_app_version(req.headers())) {
                devices.set_app_version(&d.id, &v);
            }
            found
        }
        None => None,
    };
    let Some(device) = device else {
        return ApiError(StatusCode::UNAUTHORIZED, "Not paired".into()).into_response();
    };
    // Nested routers may or may not see the /api/v1 prefix; compare without it.
    let path = req.uri().path();
    let path = path.strip_prefix("/api/v1").unwrap_or(path).to_string();
    if !device.allows(req.method().as_str(), &path) {
        let why = match device.role {
            _ if device.is_guest() => "A guest pass can only start and quit games.".into(),
            crate::auth::DeviceRole::Tv => {
                format!(
                    "{} is paired as a TV and can only browse and play",
                    device.name
                )
            }
            crate::auth::DeviceRole::Phone => {
                "This phone can only play. To allow more, open Devices in Kynthos on the PC.".into()
            }
        };
        return ApiError(StatusCode::FORBIDDEN, why).into_response();
    }
    // Handlers can see which device is calling (session history records it).
    let guest = device.is_guest().then(|| device.id.clone());
    req.extensions_mut().insert(device);
    let answer = next.run(req).await;
    match guest {
        Some(id) => until_the_pass_ends(store, id, answer).await,
        None => answer,
    }
}

/// How often an answer that stays open (events, a long download) looks whether the pass still runs.
const PASS_CHECK: std::time::Duration = if cfg!(test) {
    std::time::Duration::from_millis(20)
} else {
    std::time::Duration::from_secs(5)
};

/// Cuts an answer to a guest off when the pass ends. Whole answers are only checked once more, in
/// case the handler waited past the end.
async fn until_the_pass_ends(
    devices: crate::pair_state::DevicesHandle,
    id: String,
    answer: Response,
) -> Response {
    if !devices.lock().await.still_in(&id, Utc::now()) {
        return ApiError(StatusCode::UNAUTHORIZED, "Not paired".into()).into_response();
    }
    if axum::body::HttpBody::size_hint(answer.body())
        .exact()
        .is_some()
    {
        return answer;
    }
    let ended = async move {
        loop {
            tokio::time::sleep(PASS_CHECK).await;
            if !devices.lock().await.still_in(&id, Utc::now()) {
                return;
            }
        }
    };
    let (parts, body) = answer.into_parts();
    let body = body.into_data_stream().take_until(Box::pin(ended));
    Response::from_parts(parts, Body::from_stream(body))
}

pub(crate) fn apollo(state: &Shared) -> Result<Arc<ApolloService>, ApiError> {
    state
        .app
        .try_state::<Arc<ApolloService>>()
        .map(|s| s.inner().clone())
        .ok_or_else(|| not_ready("The streaming host link"))
}

#[derive(Serialize)]
struct StatusResponse {
    app_version: String,
    apollo_reachable: bool,
    host_name: String,
    host_uuid: String,
    /// The Kynthos id of this PC (`host_id`): the one key a device stores it under.
    pc_id: String,
    /// The Windows computer name, read now.
    pc_name: String,
    /// `laptop` or `desktop`.
    kind: &'static str,
    /// Every address a device may use (`docs/connection-core-spec.md`).
    endpoints: Vec<crate::identity::EndpointView>,
    /// Home networks that are not served because Windows calls them public (`reason: "public"`),
    /// so the app can explain why a home address is missing.
    #[serde(rename = "ignoredNetworks")]
    ignored_networks: Vec<crate::adapters::IgnoredNetwork>,
    /// The PC's home-network IPv4 addresses (phones use them to tell home from away).
    lan_ips: Vec<String>,
    /// SHA-256 of the home-network certificate (lowercase hex, as in `/hello`); only while LAN
    /// mode is on. A device that learned it over the encrypted tunnel pins the LAN address to it.
    #[serde(skip_serializing_if = "Option::is_none")]
    lan_fp: Option<String>,
    /// The PC's Tailscale address (100.64.0.0/10), when Tailscale is up. A phone paired at home by
    /// code learns it here, so it can reach the PC away from home (2026-12-11).
    #[serde(skip_serializing_if = "Option::is_none")]
    tailscale_ip: Option<String>,
    /// The home-server wake relay settings (`{urls, pc, token}`), or null when not set up.
    /// This route needs a paired device's token.
    #[serde(rename = "wakeRelay")]
    wake_relay: Option<crate::wake_relay::WakeRelayView>,
    /// What the asking phone may do here (`full` or `player`), so it can leave out what would only
    /// be refused. Absent for a TV, which has its own rules.
    #[serde(skip_serializing_if = "Option::is_none")]
    access: Option<DeviceAccess>,
    /// When the asking phone's guest pass ends. Absent for everybody else.
    #[serde(rename = "guestUntil", skip_serializing_if = "Option::is_none")]
    guest_until: Option<String>,
}

impl StatusResponse {
    /// The same answer without anything about being away from home or waking the PC.
    fn for_guest(self, until: Option<chrono::DateTime<Utc>>) -> Self {
        Self {
            access: Some(DeviceAccess::Player),
            guest_until: until.map(|t| t.to_rfc3339()),
            endpoints: crate::identity::only_home(self.endpoints),
            ignored_networks: Vec::new(),
            tailscale_ip: None,
            wake_relay: None,
            ..self
        }
    }
}

/// The access to tell a device about: a phone's own, nothing for a TV.
fn told_access(device: &crate::auth::PairedDevice) -> Option<DeviceAccess> {
    (device.role == DeviceRole::Phone).then_some(device.access)
}

async fn status(
    State(state): State<Shared>,
    device: Option<axum::Extension<crate::auth::PairedDevice>>,
) -> ApiResult<StatusResponse> {
    let apollo = apollo(&state)?.status().await;
    let guest = device.as_ref().filter(|d| d.is_guest());
    let guest_until = guest.map(|d| d.expires_at);
    let all = StatusResponse {
        guest_until: None,
        access: device.as_ref().and_then(|d| told_access(&d.0)),
        wake_relay: crate::wake_relay::view(),
        app_version: state.app.package_info().version.to_string(),
        apollo_reachable: apollo.reachable,
        host_name: apollo.host_name,
        host_uuid: apollo.host_uuid,
        pc_id: state.pair.info.host_id.clone(),
        pc_name: crate::identity::computer_name(),
        kind: crate::identity::pc_kind(),
        endpoints: crate::identity::live_endpoints(&state.pair),
        ignored_networks: crate::identity::live_ignored_networks(),
        lan_ips: crate::network::lan_ipv4()
            .iter()
            .map(ToString::to_string)
            .collect(),
        lan_fp: state.pair.lan_fingerprint(),
        tailscale_ip: crate::network::tailscale_ipv4().map(|ip| ip.to_string()),
    };
    Ok(Json(match guest_until {
        Some(until) => all.for_guest(until),
        None => all,
    }))
}

/// Downloads were removed. Older phones and TVs still ask for the list, so it answers empty.
async fn no_downloads() -> Json<Vec<serde_json::Value>> {
    Json(Vec::new())
}

/// The repack search was removed; older phones get no results.
async fn no_search() -> Json<Vec<serde_json::Value>> {
    Json(Vec::new())
}

#[derive(Serialize, Deserialize)]
struct LibraryEntry {
    game_key: String,
    title: String,
    apollo_uuid: String,
    orientation: Orientation,
    exe_exists: bool,
    kept: bool,
    can_reinstall: bool,
    store: Option<kynthos_apollo::Store>,
    /// Relative URL of the cover, served by `/covers/{uuid}` (needs the token).
    cover: Option<String>,
    /// The game's colour for the PC lights (from its cover, or custom colour), `null` when it has none.
    light_color: Option<String>,
    lights_enabled: bool,
    light_mode: Option<crate::lights::model::GameLightMode>,
    light_profile_id: Option<String>,
    #[serde(default)]
    collections: Vec<String>,
    #[serde(default)]
    stream_profile: Option<String>,
    focus: Option<[f32; 2]>,
    logo_style: Option<String>,
    /// One of the desktop entries. `title` stays the host's name.
    #[serde(default)]
    is_desktop: bool,
    /// The name to show instead of `title`, when one is set.
    #[serde(default)]
    display_name: Option<String>,
}

fn library_entry_from(
    g: kynthos_apollo::service::LinkedGame,
    light_color: Option<String>,
    lights_enabled: bool,
    light_mode: Option<crate::lights::model::GameLightMode>,
    light_profile_id: Option<String>,
    collections: Vec<String>,
    stream_profile: Option<String>,
) -> LibraryEntry {
    LibraryEntry {
        light_color,
        lights_enabled,
        light_mode,
        light_profile_id,
        collections,
        stream_profile,
        cover: g
            .cover_file
            .as_ref()
            .map(|_| format!("/api/v1/covers/{}", g.link.apollo_uuid)),
        game_key: g.link.game_key,
        is_desktop: kynthos_apollo::screen_guard::is_desktop(&g.link.title),
        display_name: g.link.display_name,
        title: g.link.title,
        apollo_uuid: g.link.apollo_uuid,
        orientation: g.link.orientation,
        exe_exists: g.exe_exists,
        kept: g.kept,
        can_reinstall: g.can_reinstall,
        store: g.store,
        focus: g.link.focus,
        logo_style: g.link.logo_style,
    }
}

#[derive(Serialize)]
struct LibraryCollection {
    id: String,
    name: String,
    color: String,
    show_on_phone: bool,
    count: u32,
}

async fn library_collections(State(state): State<Shared>) -> ApiResult<Vec<LibraryCollection>> {
    let rows = apollo(&state)?
        .list_collections_raw()
        .map_err(internal)?
        .into_iter()
        .map(|c| LibraryCollection {
            id: c.id,
            name: c.name,
            color: c.color,
            show_on_phone: c.show_on_phone,
            count: c.count,
        })
        .collect();
    Ok(Json(rows))
}

async fn library(State(state): State<Shared>) -> ApiResult<Vec<LibraryEntry>> {
    let svc = apollo(&state)?;
    let mut games = svc.linked_games().await.map_err(internal)?;
    games.sort_by(|a, b| a.link.title.cmp(&b.link.title));
    let mut extras = svc.library_catalog_extras().map_err(internal)?;
    let lights = crate::hw_api::library_lights_info(
        &games
            .iter()
            .map(|g| (g.link.game_key.clone(), g.cover_file.clone()))
            .collect::<Vec<_>>(),
    )
    .await;
    Ok(Json(
        games
            .into_iter()
            .map(|g| {
                let light = lights.get(&g.link.game_key);
                let light_color = light.and_then(|l| l.color.clone());
                let lights_enabled = light.is_none_or(|l| l.enabled);
                let light_mode = light.map(|l| l.mode);
                let light_profile_id = light.and_then(|l| l.profile_id.clone());
                let (collections, stream_profile) =
                    extras.remove(&g.link.game_key).unwrap_or_default();
                library_entry_from(
                    g,
                    light_color,
                    lights_enabled,
                    light_mode,
                    light_profile_id,
                    collections,
                    stream_profile,
                )
            })
            .collect(),
    ))
}

async fn cover(
    State(state): State<Shared>,
    Path(uuid): Path<String>,
) -> Result<Response, ApiError> {
    let games = apollo(&state)?.linked_games().await.map_err(internal)?;
    // Only files Fit itself cached for a linked app, never an arbitrary path.
    let file = games
        .into_iter()
        .find(|g| g.link.apollo_uuid == uuid)
        .and_then(|g| g.cover_file)
        .ok_or_else(|| ApiError(StatusCode::NOT_FOUND, "No cover".into()))?;
    let bytes = tokio::fs::read(file).await.map_err(internal)?;
    Ok(([(header::CONTENT_TYPE, "image/png")], Body::from(bytes)).into_response())
}

#[derive(Deserialize)]
struct OrientationRequest {
    game_key: String,
    orientation: Orientation,
}

async fn set_orientation(
    State(state): State<Shared>,
    Json(req): Json<OrientationRequest>,
) -> ApiResult<serde_json::Value> {
    apollo(&state)?
        .set_orientation(&req.game_key, req.orientation)
        .await
        .map_err(internal)?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

#[derive(Deserialize)]
struct LaunchOrientationRequest {
    apollo_uuid: String,
    orientation: Orientation,
}

/// "Launch in X" / "Relaunch in X": applied just before the stream client connects.
async fn launch_orientation(
    State(state): State<Shared>,
    Json(req): Json<LaunchOrientationRequest>,
) -> ApiResult<serde_json::Value> {
    apollo(&state)?
        .apply_launch_orientation(&req.apollo_uuid, req.orientation)
        .await
        .map_err(internal)?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

/// The only events a phone that may only play gets: the library, and what is running.
const PLAYER_EVENTS: &[&str] = &[
    "library::changed",
    "library::uninstalled",
    "apollo::added",
    "session::changed",
    "stream::live",
];

/// What a guest hears: the games, and what is running. Not how somebody else is connected.
const GUEST_EVENTS: &[&str] = &[
    "library::changed",
    "library::uninstalled",
    "apollo::added",
    "session::changed",
];

/// Phone-only events: a TV never receives phone game-discovery events or PC missing-games alerts.
const PHONE_ONLY_EVENTS: &[&str] = &[
    "discovery::updated",
    "discovery::progress",
    "discovery::settings",
    "library::changed",
    "lights::changed",
    "playtime::changed",
];

fn hidden_from(d: &crate::auth::PairedDevice, event: &str) -> bool {
    if d.is_guest() {
        return !GUEST_EVENTS.contains(&event);
    }
    match (d.role, d.access) {
        (DeviceRole::Tv, _) => PHONE_ONLY_EVENTS.contains(&event),
        (DeviceRole::Phone, DeviceAccess::Player) => !PLAYER_EVENTS.contains(&event),
        (DeviceRole::Phone, DeviceAccess::Full) => false,
    }
}

/// Whether the device may see `event` now. `None`: it was removed or ran out since it connected.
async fn sees_event(state: &Shared, id: &str, event: &str) -> Option<bool> {
    let device = state.devices.lock().await.device(id)?;
    (!device.is_expired(chrono::Utc::now())).then(|| !hidden_from(&device, event))
}

async fn events(
    State(state): State<Shared>,
    device: Option<axum::Extension<crate::auth::PairedDevice>>,
) -> impl IntoResponse {
    let id = device.map(|d| d.0.id.clone());
    // The device is looked up for every event, so removing or limiting it counts at once.
    let stream = BroadcastStream::new(state.events.subscribe())
        .then(move |item| {
            let (state, id) = (state.clone(), id.clone());
            async move {
                let Ok(e) = item else { return Some(None) };
                let sees = match id.as_deref() {
                    Some(id) => sees_event(&state, id, &e.event).await?,
                    None => true,
                };
                Some(sees.then_some(e))
            }
        })
        .take_while(|step| std::future::ready(step.is_some()))
        .filter_map(|step| async move {
            step.flatten().map(|e| {
                Ok::<Event, std::convert::Infallible>(Event::default().event(e.event).data(e.data))
            })
        });
    Sse::new(stream).keep_alive(KeepAlive::default())
}

#[derive(Deserialize)]
struct FeedQuery {
    #[serde(default)]
    after: i64,
}

/// Notable events since `after`, for the phone's hourly check (phones only).
async fn notifications(
    State(state): State<Shared>,
    Query(q): Query<FeedQuery>,
) -> ApiResult<Vec<crate::events::FeedItem>> {
    Ok(Json(state.events.feed_after(q.after)))
}

#[cfg(test)]
mod status_lan_fp_tests {
    use super::*;

    #[test]
    fn a_phone_hears_what_it_may_do_and_a_tv_does_not() {
        let device = |role: &str, access: &str| -> crate::auth::PairedDevice {
            serde_json::from_value(serde_json::json!({
                "id": "a", "name": "x", "role": role, "access": access,
                "paired_at": "2026-12-24T10:00:00Z"
            }))
            .unwrap()
        };
        assert_eq!(
            told_access(&device("phone", "player")),
            Some(DeviceAccess::Player)
        );
        assert_eq!(
            told_access(&device("phone", "full")),
            Some(DeviceAccess::Full)
        );
        assert_eq!(told_access(&device("tv", "full")), None);
        assert_eq!(body(None)["access"], serde_json::json!("player"));
    }

    #[test]
    fn a_guest_is_told_nothing_about_away_or_waking() {
        use crate::adapters::Role;
        let view = |ip: &str, role| crate::identity::EndpointView {
            ip: ip.into(),
            port: 47110,
            role,
            prefix: 24,
            tls: true,
        };
        let mut all = answer(Some("ab"));
        all.endpoints = vec![
            view("192.168.1.5", Role::Home),
            view("100.64.0.7", Role::Tailscale),
        ];
        all.wake_relay = Some(crate::wake_relay::WakeRelayView {
            urls: vec!["http://192.168.1.24:8099".into()],
            pc: "pc".into(),
            token: "relay-secret".into(),
        });
        all.access = Some(DeviceAccess::Full);
        let until = chrono::DateTime::parse_from_rfc3339("2026-12-25T18:30:00Z").unwrap();
        let b = serde_json::to_value(all.for_guest(Some(until.into()))).unwrap();
        let text = b.to_string();
        for secret in ["100.64", "tailscale", "relay-secret", "8099"] {
            assert!(!text.contains(secret), "{secret} in {text}");
        }
        assert!(b["wakeRelay"].is_null());
        assert_eq!(b["access"], serde_json::json!("player"));
        assert_eq!(
            b["guestUntil"],
            serde_json::json!("2026-12-25T18:30:00+00:00")
        );
        assert_eq!(b["endpoints"].as_array().unwrap().len(), 1);
        assert!(body(None).get("guestUntil").is_none());
    }

    fn body(lan_fp: Option<&str>) -> serde_json::Value {
        serde_json::to_value(answer(lan_fp)).unwrap()
    }

    fn answer(lan_fp: Option<&str>) -> StatusResponse {
        StatusResponse {
            app_version: "1".into(),
            apollo_reachable: true,
            host_name: "pc".into(),
            host_uuid: "u".into(),
            pc_id: "0123456789abcdef".into(),
            pc_name: "pc".into(),
            kind: "desktop",
            endpoints: Vec::new(),
            ignored_networks: vec![crate::adapters::IgnoredNetwork {
                adapter: "Wi-Fi".into(),
                reason: "public",
            }],
            lan_ips: vec!["192.168.1.5".into()],
            lan_fp: lan_fp.map(str::to_string),
            tailscale_ip: Some("100.64.0.7".into()),
            wake_relay: None,
            access: Some(DeviceAccess::Player),
            guest_until: None,
        }
    }

    #[test]
    fn status_wake_relay_is_null_when_not_set_up() {
        assert!(body(None)["wakeRelay"].is_null());
    }

    #[test]
    fn status_lists_ignored_networks_in_camel_case() {
        assert_eq!(
            body(None)["ignoredNetworks"],
            serde_json::json!([{"adapter": "Wi-Fi", "reason": "public"}])
        );
    }

    #[test]
    fn status_carries_the_tailscale_address() {
        assert_eq!(body(None)["tailscale_ip"], serde_json::json!("100.64.0.7"));
    }

    #[test]
    fn status_carries_identity_and_endpoints() {
        let b = body(None);
        assert_eq!(b["pc_id"], serde_json::json!("0123456789abcdef"));
        assert_eq!(b["kind"], serde_json::json!("desktop"));
        assert_eq!(b["endpoints"], serde_json::json!([]));
    }

    #[test]
    fn status_carries_lan_fp_when_lan_mode_is_on() {
        let fp = "ab".repeat(32);
        assert_eq!(body(Some(&fp))["lan_fp"], serde_json::json!(fp));
    }

    #[test]
    fn status_has_no_lan_fp_key_when_lan_mode_is_off() {
        assert!(body(None).get("lan_fp").is_none());
    }

    #[test]
    fn library_entry_json_includes_missing_fields_with_defaults() {
        use kynthos_apollo::links::{AppLink, SyncedFields};
        use kynthos_apollo::profile::LandscapeSettings;
        use kynthos_apollo::service::LinkedGame;
        use std::collections::HashMap;

        let link = AppLink {
            art: HashMap::new(),
            art_auto: HashMap::new(),
            crops: HashMap::new(),
            focus: None,
            logo_style: None,
            apollo_uuid: "U1".into(),
            game_key: "apollo:U1".into(),
            title: "Portal 2".into(),
            display_name: None,
            sgdb_game_id: None,
            orientation: Orientation::Landscape,
            landscape: LandscapeSettings {
                virtual_display: false,
                scale_factor: 100,
            },
            last_synced: SyncedFields::default(),
        };
        let default_entry = library_entry_from(
            LinkedGame {
                link: link.clone(),
                cover_file: None,
                exe_exists: true,
                kept: false,
                can_reinstall: false,
                store: None,
            },
            None,
            true,
            Some(crate::lights::model::GameLightMode::Auto),
            None,
            Vec::new(),
            None,
        );
        let v = serde_json::to_value(&default_entry).unwrap();
        assert_eq!(v["exe_exists"], serde_json::json!(true));
        assert_eq!(v["kept"], serde_json::json!(false));
        assert_eq!(v["can_reinstall"], serde_json::json!(false));
        assert!(v["store"].is_null());
        assert_eq!(v["light_mode"], serde_json::json!("auto"));
        assert!(v["light_profile_id"].is_null());
        assert_eq!(v["collections"], serde_json::json!([]));
        assert!(v["stream_profile"].is_null());
        assert!(v["focus"].is_null());
        assert!(v["logo_style"].is_null());
        assert_eq!(v["is_desktop"], serde_json::json!(false));
        assert!(v["display_name"].is_null());

        let mut desktop_link = link.clone();
        desktop_link.title = "Windows Desktop".into();
        desktop_link.display_name = Some("My PC".into());
        let desktop = serde_json::to_value(library_entry_from(
            LinkedGame {
                link: desktop_link,
                cover_file: None,
                exe_exists: true,
                kept: false,
                can_reinstall: false,
                store: None,
            },
            None,
            true,
            None,
            None,
            Vec::new(),
            None,
        ))
        .unwrap();
        assert_eq!(desktop["title"], serde_json::json!("Windows Desktop"));
        assert_eq!(desktop["is_desktop"], serde_json::json!(true));
        assert_eq!(desktop["display_name"], serde_json::json!("My PC"));

        let mut studio_link = link.clone();
        studio_link.focus = Some([0.3, 0.25]);
        studio_link.logo_style = Some("glow".into());
        let studio_entry = library_entry_from(
            LinkedGame {
                link: studio_link,
                cover_file: None,
                exe_exists: true,
                kept: false,
                can_reinstall: false,
                store: None,
            },
            None,
            true,
            None,
            None,
            Vec::new(),
            None,
        );
        let vs = serde_json::to_value(&studio_entry).unwrap();
        assert_eq!(vs["focus"][0].as_f64().unwrap() as f32, 0.3);
        assert_eq!(vs["focus"][1].as_f64().unwrap() as f32, 0.25);
        assert_eq!(vs["logo_style"], serde_json::json!("glow"));

        let missing_entry = library_entry_from(
            LinkedGame {
                link,
                cover_file: None,
                exe_exists: false,
                kept: true,
                can_reinstall: true,
                store: Some(kynthos_apollo::Store::Steam),
            },
            None,
            true,
            Some(crate::lights::model::GameLightMode::Off),
            None,
            vec!["c1".into(), "c2".into()],
            Some("good".into()),
        );
        let v2 = serde_json::to_value(&missing_entry).unwrap();
        assert_eq!(v2["exe_exists"], serde_json::json!(false));
        assert_eq!(v2["kept"], serde_json::json!(true));
        assert_eq!(v2["can_reinstall"], serde_json::json!(true));
        assert_eq!(v2["store"], serde_json::json!("steam"));
        assert_eq!(v2["light_mode"], serde_json::json!("off"));
        assert_eq!(v2["collections"], serde_json::json!(["c1", "c2"]));
        assert_eq!(v2["stream_profile"], serde_json::json!("good"));

        // Deserialising an entry without collections/stream_profile uses defaults.
        let mut legacy = v2.clone();
        legacy.as_object_mut().unwrap().remove("collections");
        legacy.as_object_mut().unwrap().remove("stream_profile");
        let decoded_legacy: LibraryEntry = serde_json::from_value(legacy).unwrap();
        assert!(decoded_legacy.collections.is_empty());
        assert_eq!(decoded_legacy.stream_profile, None);

        // Deserialising an entry with collections/stream_profile preserves them.
        let decoded_full: LibraryEntry = serde_json::from_value(v2).unwrap();
        assert_eq!(decoded_full.collections, vec!["c1", "c2"]);
        assert_eq!(decoded_full.stream_profile.as_deref(), Some("good"));
    }

    #[tokio::test]
    async fn library_collections_route_requires_token_and_allows_phone_and_tv() {
        use axum::{body::Body, http::Request, middleware};
        use tower::ServiceExt;

        async fn call_route(role: crate::auth::DeviceRole, method: &str, with_token: bool) -> u16 {
            let mut store = crate::auth::DeviceStore::default();
            let (_, tok) = store.add_device("Dev", role, "test", None, chrono::Utc::now());
            let devices = Arc::new(tokio::sync::Mutex::new(store));
            let app: Router = Router::new()
                .route("/library/collections", get(|| async { "ok" }))
                .route_layer(middleware::from_fn_with_state(devices, require_token));
            let mut req = Request::builder()
                .method(method)
                .uri("/library/collections");
            if with_token {
                req = req.header("authorization", format!("Bearer {tok}"));
            }
            app.oneshot(req.body(Body::empty()).unwrap())
                .await
                .unwrap()
                .status()
                .as_u16()
        }

        use crate::auth::DeviceRole::{Phone, Tv};
        assert_eq!(call_route(Phone, "GET", false).await, 401);
        assert_eq!(call_route(Tv, "GET", false).await, 401);
        assert_eq!(call_route(Phone, "GET", true).await, 200);
        assert_eq!(call_route(Tv, "GET", true).await, 200);
        assert_eq!(call_route(Tv, "POST", true).await, 403);
    }

    #[test]
    fn library_changed_and_lights_changed_events_are_phone_only() {
        assert!(PHONE_ONLY_EVENTS.contains(&"library::changed"));
        assert!(PHONE_ONLY_EVENTS.contains(&"lights::changed"));
    }
}

#[cfg(test)]
mod event_tests {
    use super::hidden_from;
    use crate::auth::{DeviceAccess, DeviceRole, DeviceStore};

    #[test]
    fn a_play_only_phone_hears_only_about_games() {
        let mut store = DeviceStore::default();
        let at = chrono::Utc::now();
        let (mut d, _) = store.add_device("Phone", DeviceRole::Phone, "test", None, at);
        assert!(!hidden_from(&d, "inbox::added"));
        d.access = DeviceAccess::Player;
        for event in [
            "inbox::added",
            "files::received",
            "pc::message",
            "new::one",
        ] {
            assert!(hidden_from(&d, event), "{event}");
        }
        assert!(!hidden_from(&d, "library::changed") && !hidden_from(&d, "session::changed"));
        let (guest, _) = store.add_guest("Sam", at + chrono::Duration::hours(2), None, at);
        assert!(!hidden_from(&guest, "session::changed"));
        for event in ["stream::live", "inbox::added", "new::one"] {
            assert!(hidden_from(&guest, event), "{event}");
        }
        d.role = DeviceRole::Tv;
        assert!(hidden_from(&d, "discovery::updated") && !hidden_from(&d, "inbox::added"));
    }
}
