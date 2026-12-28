//! Phone HTTP routes (`/api/v1/pc/lights/*`).

use super::cities;
use super::model::{GameLightMode, LightsState, Look, ScheduleInput};
use super::ops::{
    OpError, op_daylight_set, op_default_set, op_games_auto, op_part_find, op_part_set,
    op_profile_apply, op_profile_create, op_profile_delete, op_profile_duplicate,
    op_profile_update, op_resume, op_schedule_create, op_schedule_delete, op_schedule_order,
    op_schedule_update, op_schedules_pause, op_screen_match, op_set, op_signal_dismiss,
    op_signal_preview, op_signal_set, op_state, op_state_seen,
};
use crate::Shared;
use crate::hw_lights_api::LightsChange;
use axum::{
    Json, Router,
    extract::{Path, Query, State as AxumState},
    response::{IntoResponse, Response},
    routing::{get, post, put},
};
use serde::Deserialize;

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/pc/lights/state", get(get_state))
        .route("/pc/lights/resume", post(post_resume))
        .route("/pc/lights/profiles", post(post_profile_create))
        .route(
            "/pc/lights/profiles/{id}",
            put(put_profile_update).delete(delete_profile),
        )
        .route(
            "/pc/lights/profiles/{id}/duplicate",
            post(post_profile_duplicate),
        )
        .route("/pc/lights/profiles/{id}/apply", post(post_profile_apply))
        .route("/pc/lights/default", post(post_default))
        .route("/pc/lights/schedules", post(post_schedule_create))
        .route("/pc/lights/schedules/order", put(put_schedule_order))
        .route("/pc/lights/schedules/pause", post(post_schedule_pause))
        .route(
            "/pc/lights/schedules/{id}",
            put(put_schedule_update).delete(delete_schedule),
        )
        .route("/pc/lights/cities", get(get_cities))
        .route("/pc/lights/daylight", post(post_daylight))
        .route("/pc/lights/games/auto", post(post_games_auto))
        .route("/pc/lights/signals/{id}", post(post_signal_set))
        .route("/pc/lights/signals/{id}/preview", post(post_signal_preview))
        .route("/pc/lights/signal/dismiss", post(post_signal_dismiss))
        .route("/pc/lights/screen-match", post(post_screen_match))
        .route("/pc/lights/parts/{id}", post(post_part_set))
        .route("/pc/lights/parts/{id}/find", post(post_part_find))
}

fn response_of(res: Result<LightsState, OpError>) -> Response {
    match res {
        Ok(st) => Json(st).into_response(),
        Err(e) => e.into_response(),
    }
}

/// Handles `POST /pc/lights` when called with the `{look?, on?}` shape.
pub async fn handle_post_lights_v2(shared: &Shared, c: LightsChange) -> Response {
    response_of(op_set(Some(shared), c.look, c.on).await)
}

#[derive(Deserialize)]
struct ProfileCreateBody {
    name: String,
    look: Look,
}

#[derive(Deserialize, Default)]
struct ProfileUpdateBody {
    #[serde(default)]
    name: Option<String>,
    #[serde(default)]
    look: Option<Look>,
}

#[derive(Deserialize)]
struct DefaultBody {
    profile_id: String,
}

#[derive(Deserialize)]
struct ScheduleOrderBody {
    ids: Vec<String>,
}

#[derive(Deserialize)]
struct SchedulePauseBody {
    paused: bool,
}

#[derive(Deserialize, Default)]
struct CitiesQuery {
    #[serde(default)]
    q: Option<String>,
}

#[derive(Deserialize)]
struct DaylightBody {
    city_id: String,
}

#[derive(Deserialize)]
struct GamesAutoBody {
    enabled: bool,
}

#[derive(Deserialize)]
struct SignalSetBody {
    enabled: bool,
}

#[derive(Deserialize)]
struct ScreenMatchBody {
    on: bool,
}

#[derive(Deserialize, Default)]
struct PartSetBody {
    #[serde(default)]
    name: Option<String>,
    #[serde(default)]
    hidden: Option<bool>,
}

#[derive(Deserialize, Default)]
pub struct GameLightsBody {
    #[serde(default)]
    pub mode: Option<GameLightMode>,
    #[serde(default)]
    pub color: Option<String>,
    #[serde(default)]
    pub profile_id: Option<String>,
    #[serde(default)]
    pub enabled: Option<bool>,
}

#[derive(Deserialize, Default)]
struct StateQuery {
    #[serde(default)]
    seen: Option<String>,
}

fn query_is_truthy(val: Option<&str>) -> bool {
    matches!(
        val.map(str::trim),
        Some("1") | Some("true") | Some("TRUE") | Some("yes")
    )
}

async fn get_state(AxumState(state): AxumState<Shared>, Query(q): Query<StateQuery>) -> Response {
    if query_is_truthy(q.seen.as_deref()) {
        response_of(op_state_seen(Some(&state)).await)
    } else {
        response_of(op_state().await)
    }
}

async fn post_resume(AxumState(state): AxumState<Shared>) -> Response {
    response_of(op_resume(Some(&state)).await)
}

async fn post_profile_create(
    AxumState(state): AxumState<Shared>,
    Json(body): Json<ProfileCreateBody>,
) -> Response {
    response_of(op_profile_create(Some(&state), body.name, body.look).await)
}

async fn put_profile_update(
    AxumState(state): AxumState<Shared>,
    Path(id): Path<String>,
    Json(body): Json<ProfileUpdateBody>,
) -> Response {
    response_of(op_profile_update(Some(&state), id, body.name, body.look).await)
}

async fn delete_profile(AxumState(state): AxumState<Shared>, Path(id): Path<String>) -> Response {
    response_of(op_profile_delete(Some(&state), id).await)
}

async fn post_profile_duplicate(
    AxumState(state): AxumState<Shared>,
    Path(id): Path<String>,
) -> Response {
    response_of(op_profile_duplicate(Some(&state), id).await)
}

async fn post_profile_apply(
    AxumState(state): AxumState<Shared>,
    Path(id): Path<String>,
) -> Response {
    response_of(op_profile_apply(Some(&state), id).await)
}

async fn post_default(
    AxumState(state): AxumState<Shared>,
    Json(body): Json<DefaultBody>,
) -> Response {
    response_of(op_default_set(Some(&state), body.profile_id).await)
}

async fn post_schedule_create(
    AxumState(state): AxumState<Shared>,
    Json(body): Json<ScheduleInput>,
) -> Response {
    response_of(op_schedule_create(Some(&state), body).await)
}

async fn put_schedule_update(
    AxumState(state): AxumState<Shared>,
    Path(id): Path<String>,
    Json(body): Json<ScheduleInput>,
) -> Response {
    response_of(op_schedule_update(Some(&state), id, body).await)
}

async fn delete_schedule(AxumState(state): AxumState<Shared>, Path(id): Path<String>) -> Response {
    response_of(op_schedule_delete(Some(&state), id).await)
}

async fn put_schedule_order(
    AxumState(state): AxumState<Shared>,
    Json(body): Json<ScheduleOrderBody>,
) -> Response {
    response_of(op_schedule_order(Some(&state), body.ids).await)
}

async fn post_schedule_pause(
    AxumState(state): AxumState<Shared>,
    Json(body): Json<SchedulePauseBody>,
) -> Response {
    response_of(op_schedules_pause(Some(&state), body.paused).await)
}

async fn get_cities(Query(q): Query<CitiesQuery>) -> Response {
    Json(cities::search(q.q.as_deref().unwrap_or(""), 20)).into_response()
}

async fn post_daylight(
    AxumState(state): AxumState<Shared>,
    Json(body): Json<DaylightBody>,
) -> Response {
    response_of(op_daylight_set(Some(&state), body.city_id).await)
}

async fn post_games_auto(
    AxumState(state): AxumState<Shared>,
    Json(body): Json<GamesAutoBody>,
) -> Response {
    response_of(op_games_auto(Some(&state), body.enabled).await)
}

async fn post_signal_set(
    AxumState(state): AxumState<Shared>,
    Path(id): Path<String>,
    Json(body): Json<SignalSetBody>,
) -> Response {
    response_of(op_signal_set(Some(&state), id, body.enabled).await)
}

async fn post_signal_preview(
    AxumState(state): AxumState<Shared>,
    Path(id): Path<String>,
) -> Response {
    response_of(op_signal_preview(Some(&state), id).await)
}

async fn post_signal_dismiss(AxumState(state): AxumState<Shared>) -> Response {
    response_of(op_signal_dismiss(Some(&state)).await)
}

async fn post_screen_match(
    AxumState(state): AxumState<Shared>,
    Json(body): Json<ScreenMatchBody>,
) -> Response {
    response_of(op_screen_match(Some(&state), body.on).await)
}

async fn post_part_set(
    AxumState(state): AxumState<Shared>,
    Path(id): Path<String>,
    Json(body): Json<PartSetBody>,
) -> Response {
    response_of(op_part_set(Some(&state), id, body.name, body.hidden).await)
}

async fn post_part_find(AxumState(state): AxumState<Shared>, Path(id): Path<String>) -> Response {
    response_of(op_part_find(Some(&state), id).await)
}

#[cfg(test)]
mod tests {
    use kynthos_hub_core::devices::DeviceRole;

    #[test]
    fn tv_role_cannot_call_lights_reads_or_writes() {
        for path in ["/pc/lights/state", "/pc/lights/cities"] {
            assert!(!DeviceRole::Tv.allows("GET", path), "{path}");
            assert!(DeviceRole::Phone.allows("GET", path), "{path}");
        }
        for path in [
            "/pc/lights",
            "/pc/lights/resume",
            "/pc/lights/profiles",
            "/pc/lights/schedules",
            "/pc/lights/daylight",
            "/pc/lights/games/auto",
            "/pc/lights/signals/download_done",
            "/pc/lights/signal/dismiss",
            "/pc/lights/screen-match",
            "/pc/lights/parts/0-abc:all/find",
        ] {
            assert!(!DeviceRole::Tv.allows("POST", path), "{path}");
            assert!(DeviceRole::Phone.allows("POST", path), "{path}");
        }
    }

    #[test]
    fn seen_query_only_triggers_on_truthy_values() {
        assert!(super::query_is_truthy(Some("1")));
        assert!(super::query_is_truthy(Some(" true ")));
        assert!(!super::query_is_truthy(None));
        assert!(!super::query_is_truthy(Some("0")));
        assert!(!super::query_is_truthy(Some("false")));
        assert!(!super::query_is_truthy(Some("")));
    }
}
