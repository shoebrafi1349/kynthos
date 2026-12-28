//! Around a play, for the other side of the network:
//!
//! - `POST /play/hook`, on the 127.0.0.1 listener only: the streaming host's pre-launch command says that a
//!   streamed game is starting or has ended. It carries no steps and cannot make or change any.
//! - `GET /settings-questions` and `POST /settings-questions/answer`, for paired phones: the "Keep your changes?"
//!   question. Nothing else about settings or steps is reachable remotely.

use crate::Shared;
use crate::auth::{DeviceRole, PairedDevice};
use crate::routes::{ApiError, ApiResult, internal, not_ready};
use axum::{
    Json, Router,
    extract::State,
    http::{HeaderMap, StatusCode},
    routing::{get, post},
};
use kynthos_catalog::GameId;
use kynthos_launch::{By, Routines, Screen};
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use tauri::Manager;

const KEY_HEADER: &str = "x-kynthos-play";

/// The screen a stream plays on: the role of the paired device the host names. Unknown or two different kinds of
/// device under one name: `None`, and nothing is swapped. Tablets pair as phones.
fn screen_for_client(client: &str, devices: &[PairedDevice]) -> Option<Screen> {
    let client = client.trim();
    if client.is_empty() {
        return None;
    }
    let mut roles = devices
        .iter()
        .filter(|d| {
            d.host_client_name
                .as_deref()
                .unwrap_or(&d.name)
                .trim()
                .eq_ignore_ascii_case(client)
        })
        .map(|d| d.role);
    let first = roles.next()?;
    roles.all(|r| r == first).then_some(match first {
        DeviceRole::Phone => Screen::Phone,
        DeviceRole::Tv => Screen::Tv,
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "lowercase")]
enum HookPhase {
    Before,
    After,
}

#[derive(Deserialize)]
struct HookCall {
    phase: HookPhase,
    game: String,
    #[serde(default)]
    client: String,
}

fn routines(state: &Shared) -> Result<Arc<Routines>, ApiError> {
    state
        .app
        .try_state::<Arc<Routines>>()
        .map(|s| s.inner().clone())
        .ok_or_else(|| not_ready("The game library"))
}

async fn hook(
    State((state, key)): State<(Shared, Arc<str>)>,
    headers: HeaderMap,
    Json(call): Json<HookCall>,
) -> ApiResult<serde_json::Value> {
    let sent = headers.get(KEY_HEADER).and_then(|v| v.to_str().ok());
    if !sent.is_some_and(|s| crate::pair_codes::constant_time_eq(s, &key)) {
        return Err(ApiError(StatusCode::UNAUTHORIZED, "Not allowed".into()));
    }
    let play = routines(&state)?;
    let game = GameId(call.game);
    match call.phase {
        HookPhase::Before => {
            let screen = screen_for_client(&call.client, &state.devices.lock().await.devices());
            // The host waits for this answer, so the steps are done before the game starts.
            tokio::task::spawn_blocking(move || play.before(&game, screen, By::Stream))
                .await
                .map_err(internal)?;
        }
        HookPhase::After => {
            tokio::task::spawn_blocking(move || play.after(&game, By::Stream));
        }
    }
    Ok(Json(serde_json::json!({ "ok": true })))
}

/// The loopback route. Without a key file it stays off (streams then start without steps).
pub fn hook_router(state: Shared) -> Router {
    match kynthos_apollo::play_hook::key() {
        Ok(key) => Router::new()
            .route("/play/hook", post(hook))
            .with_state((state, Arc::from(key))),
        Err(e) => {
            tracing::error!("steps around streams stay off, their key could not be made: {e}");
            Router::new()
        }
    }
}

#[derive(Serialize)]
struct QuestionOut {
    game_id: String,
    game_key: String,
    apollo_uuid: Option<String>,
    title: String,
    /// "tv", "phone" or "desk".
    screen: Screen,
}

async fn questions(State(state): State<Shared>) -> ApiResult<Vec<QuestionOut>> {
    let play = routines(&state)?;
    let apollo = crate::routes::apollo(&state)?;
    let out = tokio::task::spawn_blocking(move || {
        play.questions()?
            .into_iter()
            .map(|q| {
                let rec = apollo.catalog_record(&q.game_id)?;
                Ok(rec.map(|r| QuestionOut {
                    game_id: q.game_id.0,
                    game_key: kynthos_apollo::views::game_key(&r),
                    apollo_uuid: r.streaming.host_app_uuid,
                    title: q.title,
                    screen: q.screen,
                }))
            })
            .filter_map(Result::transpose)
            .collect::<Result<Vec<_>, String>>()
    })
    .await
    .map_err(internal)?
    .map_err(internal)?;
    Ok(Json(out))
}

#[derive(Deserialize)]
struct Answer {
    game_id: String,
    keep: bool,
}

async fn answer(
    State(state): State<Shared>,
    Json(a): Json<Answer>,
) -> ApiResult<serde_json::Value> {
    let play = routines(&state)?;
    tokio::task::spawn_blocking(move || play.answer(&GameId(a.game_id), a.keep))
        .await
        .map_err(internal)?
        // For example "the game is running": shown on the phone as it is.
        .map_err(|e| ApiError(StatusCode::CONFLICT, e))?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/settings-questions", get(questions))
        .route("/settings-questions/answer", post(answer))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn device(name: &str, role: DeviceRole, host: Option<&str>) -> PairedDevice {
        let mut d: PairedDevice = serde_json::from_value(serde_json::json!({
            "id": name, "name": name, "token_hash": "", "paired_at": "2026-12-01T00:00:00Z"
        }))
        .unwrap();
        d.role = role;
        d.host_client_name = host.map(str::to_string);
        d
    }

    #[test]
    fn the_screen_is_the_paired_devices_role_or_unknown() {
        let devices = [
            device("Example TV", DeviceRole::Tv, None),
            device("Renamed", DeviceRole::Phone, Some("Old Name")),
            device("Same", DeviceRole::Phone, None),
            device("same", DeviceRole::Tv, None),
        ];
        assert_eq!(screen_for_client("example tv", &devices), Some(Screen::Tv));
        assert_eq!(screen_for_client("Old Name", &devices), Some(Screen::Phone));
        assert_eq!(screen_for_client("Renamed", &devices), None);
        assert_eq!(screen_for_client("Same", &devices), None);
        assert_eq!(screen_for_client("", &devices), None);
        assert_eq!(screen_for_client("Stranger", &devices), None);
    }

    #[test]
    fn a_tv_may_not_read_or_answer_the_question() {
        assert!(DeviceRole::Phone.allows("POST", "/settings-questions/answer"));
        assert!(!DeviceRole::Tv.allows("GET", "/settings-questions"));
        assert!(!DeviceRole::Tv.allows("POST", "/settings-questions/answer"));
    }
}
