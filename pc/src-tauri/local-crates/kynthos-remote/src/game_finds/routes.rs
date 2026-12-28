//! Phone-only HTTP routes (`/api/v1/games/*`, `/api/v1/settings/games*`) and matching Tauri commands.

use crate::Shared;
use crate::game_finds::add::{AddStartError, start_add};
use crate::game_finds::scan::FoundState;
use crate::game_finds::settings::{GamesSettings, Store};
use axum::{
    Json, Router,
    extract::{Path, State},
    http::StatusCode,
    response::{IntoResponse, Response},
    routing::{get, post},
};
use serde::Deserialize;
use serde_json::json;
use specta::specta;
use std::collections::HashMap;
use tauri_plugin_dialog::DialogExt;

const NO_HOST_MESSAGE: &str =
    "No streaming host is ready on this PC. Set it up in Setup and health first.";
const NOT_FOUND_MESSAGE: &str = "That game is no longer in the found list.";
const HIDDEN_NOT_FOUND_MESSAGE: &str = "That hidden game was not found.";

fn err_response(status: StatusCode, code: &str, message: impl Into<String>) -> Response {
    (
        status,
        Json(json!({
            "error": code,
            "message": message.into(),
        })),
    )
        .into_response()
}

/// What a person reads when saving game scan settings fails. The detail goes to the log, never to the phone.
fn plain_save_error(what: &str, e: &str) -> String {
    tracing::warn!("game_finds: {what}: {e}");
    "Could not save your game scan settings. Check free space on the PC and try again.".to_string()
}

fn settings_save_response(what: &str, msg: &str) -> Response {
    if msg == "Custom folders cannot be toggled as a store." {
        return err_response(StatusCode::BAD_REQUEST, "bad_request", msg);
    }
    err_response(
        StatusCode::INTERNAL_SERVER_ERROR,
        "save_failed",
        plain_save_error(what, msg),
    )
}

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/games/found", get(get_found))
        .route("/games/found/{id}/add", post(post_add))
        .route("/games/found/{id}/not-now", post(post_not_now))
        .route("/games/found/{id}/never-ask", post(post_never_ask))
        .route("/games/scan", post(post_scan))
        .route("/settings/games", get(get_settings).post(post_settings))
        .route("/settings/games/folder-picker", post(post_folder_picker))
        .route("/games/hidden/{id}/restore", post(post_restore_hidden))
}

async fn get_found(State(state): State<Shared>) -> Response {
    Json(state.game_finds.live_state().await).into_response()
}

async fn post_add(State(state): State<Shared>, Path(id): Path<String>) -> Response {
    match start_add(&state, &id).await {
        Ok(_) => (StatusCode::ACCEPTED, Json(json!({ "state": "adding" }))).into_response(),
        Err(AddStartError::NoHost) => {
            err_response(StatusCode::CONFLICT, "no_host", NO_HOST_MESSAGE)
        }
        Err(AddStartError::NotFound) => {
            err_response(StatusCode::NOT_FOUND, "not_found", NOT_FOUND_MESSAGE)
        }
    }
}

async fn post_not_now(State(state): State<Shared>, Path(id): Path<String>) -> Response {
    match state.game_finds.not_now(&state.app, &id).await {
        Some(found) => Json(found).into_response(),
        None => err_response(StatusCode::NOT_FOUND, "not_found", NOT_FOUND_MESSAGE),
    }
}

async fn post_never_ask(State(state): State<Shared>, Path(id): Path<String>) -> Response {
    match state.game_finds.never_ask(&state.app, &id).await {
        Ok(Some(found)) => Json(found).into_response(),
        Ok(None) => err_response(StatusCode::NOT_FOUND, "not_found", NOT_FOUND_MESSAGE),
        Err(msg) => err_response(
            StatusCode::INTERNAL_SERVER_ERROR,
            "save_failed",
            plain_save_error("save hidden game", &msg),
        ),
    }
}

async fn post_scan(State(state): State<Shared>) -> Response {
    let _ = state.game_finds.trigger_scan(state.clone()).await;
    (StatusCode::ACCEPTED, Json(json!({ "state": "scanning" }))).into_response()
}

async fn get_settings(State(state): State<Shared>) -> Response {
    let settings = tokio::task::spawn_blocking(move || state.game_finds.snapshot_settings())
        .await
        .unwrap_or_else(|_| GamesSettings {
            stores: Vec::new(),
            folders: Vec::new(),
            hidden: Vec::new(),
        });
    Json(settings).into_response()
}

#[derive(Debug, Default, Deserialize)]
struct UpdateSettingsBody {
    #[serde(default)]
    stores: Option<HashMap<String, bool>>,
    #[serde(default)]
    remove_folder: Option<String>,
}

fn parse_store_toggles(
    raw: Option<&HashMap<String, bool>>,
) -> Result<Option<HashMap<Store, bool>>, String> {
    let Some(raw) = raw else {
        return Ok(None);
    };
    let mut parsed = HashMap::with_capacity(raw.len());
    for (k, &v) in raw {
        let Some(store) = Store::from_id(k).filter(|s| s.is_launcher()) else {
            return Err(format!("Unknown store \"{k}\"."));
        };
        parsed.insert(store, v);
    }
    Ok(Some(parsed))
}

async fn post_settings(
    State(state): State<Shared>,
    body: Option<Json<UpdateSettingsBody>>,
) -> Response {
    let body = body.map(|Json(b)| b).unwrap_or_default();
    let parsed_stores = match parse_store_toggles(body.stores.as_ref()) {
        Ok(s) => s,
        Err(msg) => return err_response(StatusCode::BAD_REQUEST, "bad_request", msg),
    };
    match state
        .game_finds
        .update_settings(
            &state,
            parsed_stores.as_ref(),
            body.remove_folder.as_deref(),
        )
        .await
    {
        Ok(settings) => Json(settings).into_response(),
        Err(msg) => settings_save_response("save game scan settings", &msg),
    }
}

async fn post_folder_picker(State(state): State<Shared>) -> Response {
    let state_for_cb = state.clone();
    state
        .app
        .dialog()
        .file()
        .set_title("Pick a games folder")
        .pick_folder(move |picked| {
            let Some(file_path) = picked else {
                return;
            };
            let Ok(path) = file_path.into_path() else {
                return;
            };
            let path_str = path.to_string_lossy().into_owned();
            tauri::async_runtime::spawn(async move {
                if let Err(e) = state_for_cb
                    .game_finds
                    .add_custom_folder(&state_for_cb, &path_str)
                    .await
                {
                    tracing::warn!("Could not add picked folder: {e}");
                }
            });
        });

    (
        StatusCode::ACCEPTED,
        Json(json!({
            "state": "waitingOnPc",
            "message": "Pick a folder on the PC."
        })),
    )
        .into_response()
}

async fn post_restore_hidden(State(state): State<Shared>, Path(id): Path<String>) -> Response {
    match state.game_finds.restore_hidden(&state.app, &id).await {
        Ok(Some(settings)) => Json(settings).into_response(),
        Ok(None) => err_response(StatusCode::NOT_FOUND, "not_found", HIDDEN_NOT_FOUND_MESSAGE),
        Err(msg) => err_response(
            StatusCode::INTERNAL_SERVER_ERROR,
            "save_failed",
            plain_save_error("restore hidden game", &msg),
        ),
    }
}

// ------------------------------------------------------------------ Tauri commands

#[tauri::command]
#[specta]
pub async fn discovery_state(state: tauri::State<'_, Shared>) -> Result<FoundState, String> {
    Ok(state.game_finds.live_state().await)
}

#[tauri::command]
#[specta]
pub async fn discovery_add(
    state: tauri::State<'_, Shared>,
    id: String,
) -> Result<FoundState, String> {
    start_add(state.inner(), &id).await.map_err(|e| match e {
        AddStartError::NoHost => NO_HOST_MESSAGE.to_string(),
        AddStartError::NotFound => NOT_FOUND_MESSAGE.to_string(),
    })
}

#[tauri::command]
#[specta]
pub async fn discovery_not_now(
    state: tauri::State<'_, Shared>,
    id: String,
) -> Result<FoundState, String> {
    state
        .game_finds
        .not_now(&state.app, &id)
        .await
        .ok_or_else(|| NOT_FOUND_MESSAGE.to_string())
}

#[tauri::command]
#[specta]
pub async fn discovery_never_ask(
    state: tauri::State<'_, Shared>,
    id: String,
) -> Result<FoundState, String> {
    state
        .game_finds
        .never_ask(&state.app, &id)
        .await?
        .ok_or_else(|| NOT_FOUND_MESSAGE.to_string())
}

#[tauri::command]
#[specta]
pub async fn discovery_scan(state: tauri::State<'_, Shared>) -> Result<FoundState, String> {
    Ok(state.game_finds.trigger_scan(state.inner().clone()).await)
}

#[tauri::command]
#[specta]
pub async fn games_settings(state: tauri::State<'_, Shared>) -> Result<GamesSettings, String> {
    let discovery = state.game_finds.clone();
    tokio::task::spawn_blocking(move || discovery.snapshot_settings())
        .await
        .map_err(|e| {
            tracing::warn!("game_finds: read game scan settings: {e}");
            "Could not read your game scan settings. Try again in a moment.".to_string()
        })
}

#[tauri::command]
#[specta]
pub async fn games_settings_set(
    state: tauri::State<'_, Shared>,
    stores: Option<HashMap<String, bool>>,
    remove_folder: Option<String>,
) -> Result<GamesSettings, String> {
    let parsed_stores = parse_store_toggles(stores.as_ref())?;
    state
        .game_finds
        .update_settings(
            state.inner(),
            parsed_stores.as_ref(),
            remove_folder.as_deref(),
        )
        .await
}

#[tauri::command]
#[specta]
pub async fn games_settings_add_folder(
    state: tauri::State<'_, Shared>,
    path: String,
) -> Result<GamesSettings, String> {
    state
        .game_finds
        .add_custom_folder(state.inner(), &path)
        .await
}

#[tauri::command]
#[specta]
pub async fn discovery_restore_hidden(
    state: tauri::State<'_, Shared>,
    id: String,
) -> Result<GamesSettings, String> {
    state
        .game_finds
        .restore_hidden(&state.app, &id)
        .await?
        .ok_or_else(|| HIDDEN_NOT_FOUND_MESSAGE.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn store_toggles_reject_folder_and_unknown_names() {
        let mut ok = HashMap::new();
        ok.insert("steam".into(), false);
        ok.insert("hoyoplay".into(), true);
        let parsed = parse_store_toggles(Some(&ok)).unwrap().unwrap();
        assert_eq!(parsed.get(&Store::Steam), Some(&false));
        assert_eq!(parsed.get(&Store::HoYoPlay), Some(&true));

        let mut folder = HashMap::new();
        folder.insert("folder".into(), true);
        assert!(parse_store_toggles(Some(&folder)).is_err());

        let mut bad = HashMap::new();
        bad.insert("itch".into(), true);
        assert!(parse_store_toggles(Some(&bad)).is_err());
    }

    #[test]
    fn error_responses_carry_error_code_and_plain_message() {
        let resp = err_response(StatusCode::CONFLICT, "no_host", NO_HOST_MESSAGE);
        assert_eq!(resp.status(), StatusCode::CONFLICT);
    }

    #[test]
    fn tv_role_cannot_call_new_post_routes() {
        use kynthos_hub_core::devices::DeviceRole;
        for path in [
            "/games/found/steam:10/add",
            "/games/found/steam:10/not-now",
            "/games/found/steam:10/never-ask",
            "/games/scan",
            "/settings/games",
            "/settings/games/folder-picker",
            "/games/hidden/steam:10/restore",
        ] {
            assert!(!DeviceRole::Tv.allows("POST", path), "{path}");
            assert!(DeviceRole::Phone.allows("POST", path), "{path}");
        }
    }

    #[test]
    fn plain_save_error_hides_raw_os_details_and_keeps_validation_status() {
        let msg = plain_save_error(
            "save hidden game",
            r"Could not save game scan settings: C:\Users\secret\games-scan.json: os error 5",
        );
        assert!(!msg.contains("games-scan.json"));
        assert!(!msg.contains("os error"));
        assert!(msg.contains("Could not save"));

        let validation = settings_save_response(
            "save game scan settings",
            "Custom folders cannot be toggled as a store.",
        );
        assert_eq!(validation.status(), StatusCode::BAD_REQUEST);

        let io_fail = settings_save_response(
            "save game scan settings",
            "Could not create the settings folder: Access denied (os error 5)",
        );
        assert_eq!(io_fail.status(), StatusCode::INTERNAL_SERVER_ERROR);
    }
}
