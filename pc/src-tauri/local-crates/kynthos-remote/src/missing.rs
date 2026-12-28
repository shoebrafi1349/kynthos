//! Missing games endpoints (`/library/missing/keep|remove|reinstall`), matching Tauri commands,
//! and the 5-minute file-existence watcher that emits `library::changed`.
//!
//! All routes here are phone-only (never added to `TV_ACTIONS`).

use crate::Shared;
use axum::{
    Json, Router,
    extract::State as AxumState,
    http::StatusCode,
    response::{IntoResponse, Response},
    routing::post,
};
use kynthos_apollo::ApolloService;
use kynthos_apollo::error::ApolloError;
use kynthos_apollo::missing::{
    LibraryChanged, is_valid_reinstall_uri, no_store_message, reinstall_link, store_of,
};
use serde::Deserialize;
use serde_json::json;
use specta::specta;
use std::sync::Arc;
use tauri::{AppHandle, Emitter, Manager, State};

/// Event emitted when a listed game's on-disk availability flips (`{ game_key, exe_exists }`).
pub const LIBRARY_CHANGED_EVENT: &str = "library::changed";

const MISSING_WATCH_EVERY: std::time::Duration = std::time::Duration::from_secs(5 * 60);

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/library/missing/keep", post(keep))
        .route("/library/missing/remove", post(remove))
        .route("/library/missing/reinstall", post(reinstall))
}

#[derive(Deserialize)]
struct GameKeyBody {
    game_key: String,
}

fn error_response(status: StatusCode, code: &str, message: impl Into<String>) -> Response {
    (
        status,
        Json(json!({
            "error": code,
            "message": message.into(),
        })),
    )
        .into_response()
}

#[allow(clippy::result_large_err)]
fn apollo_svc(state: &Shared) -> Result<Arc<ApolloService>, Response> {
    state
        .app
        .try_state::<Arc<ApolloService>>()
        .map(|s| s.inner().clone())
        .ok_or_else(|| {
            error_response(
                StatusCode::SERVICE_UNAVAILABLE,
                "not_ready",
                "The streaming host link is still starting.",
            )
        })
}

fn apollo_cmd_svc(state: &Shared) -> Result<Arc<ApolloService>, String> {
    state
        .app
        .try_state::<Arc<ApolloService>>()
        .map(|s| s.inner().clone())
        .ok_or_else(|| "The streaming host link is still starting.".to_string())
}

#[derive(Debug)]
enum MissingOpError {
    NotFound,
    NoStore(String),
    NotMissing(String),
    Failed(String),
}

impl MissingOpError {
    fn into_response(self) -> Response {
        match self {
            MissingOpError::NotFound => error_response(
                StatusCode::NOT_FOUND,
                "not_found",
                "That game was not found.",
            ),
            MissingOpError::NoStore(message) => {
                error_response(StatusCode::CONFLICT, "no_store", message)
            }
            MissingOpError::NotMissing(message) => {
                error_response(StatusCode::CONFLICT, "not_missing", message)
            }
            MissingOpError::Failed(detail) => {
                tracing::warn!("missing games operation failed: {detail}");
                error_response(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    "failed",
                    "Something went wrong on the PC.",
                )
            }
        }
    }

    fn into_command_error(self) -> String {
        match self {
            MissingOpError::NotFound => "That game was not found.".to_string(),
            MissingOpError::NoStore(message) | MissingOpError::NotMissing(message) => message,
            MissingOpError::Failed(detail) => {
                tracing::warn!("missing games command failed: {detail}");
                "Something went wrong on the PC.".to_string()
            }
        }
    }
}

fn map_apollo_err(err: ApolloError) -> MissingOpError {
    match err {
        ApolloError::NotFound(_) => MissingOpError::NotFound,
        ApolloError::NotMissing(message) => MissingOpError::NotMissing(message),
        other => MissingOpError::Failed(other.to_string()),
    }
}

async fn run_keep(svc: Arc<ApolloService>, game_key: String) -> Result<(), MissingOpError> {
    let key = game_key.trim().to_string();
    if key.is_empty() {
        return Err(MissingOpError::NotFound);
    }
    tokio::task::spawn_blocking(move || svc.keep_missing_game(&key))
        .await
        .map_err(|e| MissingOpError::Failed(e.to_string()))?
        .map_err(map_apollo_err)
}

async fn run_remove(svc: Arc<ApolloService>, game_key: String) -> Result<(), MissingOpError> {
    let key = game_key.trim().to_string();
    if key.is_empty() {
        return Err(MissingOpError::NotFound);
    }
    tokio::task::spawn_blocking(move || svc.remove_missing_game(&key))
        .await
        .map_err(|e| MissingOpError::Failed(e.to_string()))?
        .map_err(map_apollo_err)
}

async fn run_reinstall(
    svc: Arc<ApolloService>,
    game_key: String,
) -> Result<String, MissingOpError> {
    let key = game_key.trim().to_string();
    if key.is_empty() {
        return Err(MissingOpError::NotFound);
    }
    tokio::task::spawn_blocking(move || {
        let rec = svc.missing_game_record(&key).map_err(map_apollo_err)?;
        let Some(link) = reinstall_link(&rec) else {
            let store = store_of(&rec);
            return Err(MissingOpError::NoStore(no_store_message(store)));
        };
        open_reinstall_uri(&link.uri).map_err(MissingOpError::Failed)?;
        Ok(link.message)
    })
    .await
    .map_err(|e| MissingOpError::Failed(e.to_string()))?
}

/// Opens a strictly validated store install URI using `rundll32 url.dll,FileProtocolHandler`
/// without showing a console window.
fn open_reinstall_uri(uri: &str) -> Result<(), String> {
    if !is_valid_reinstall_uri(uri) {
        return Err("Kynthos would not open that store link.".into());
    }
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        let rundll32 = kynthos_setup::elevate::system32_dir().join("rundll32.exe");
        std::process::Command::new(rundll32)
            .args(["url.dll,FileProtocolHandler", uri])
            .creation_flags(CREATE_NO_WINDOW)
            .spawn()
            .map(|_| ())
            .map_err(|e| format!("Kynthos could not open the store: {e}"))
    }
    #[cfg(not(windows))]
    {
        let _ = uri;
        Err("Store install links only open on Windows.".into())
    }
}

async fn keep(AxumState(state): AxumState<Shared>, Json(body): Json<GameKeyBody>) -> Response {
    let svc = match apollo_svc(&state) {
        Ok(s) => s,
        Err(resp) => return resp,
    };
    match run_keep(svc, body.game_key).await {
        Ok(()) => Json(json!({ "ok": true })).into_response(),
        Err(e) => e.into_response(),
    }
}

async fn remove(AxumState(state): AxumState<Shared>, Json(body): Json<GameKeyBody>) -> Response {
    let svc = match apollo_svc(&state) {
        Ok(s) => s,
        Err(resp) => return resp,
    };
    match run_remove(svc, body.game_key).await {
        Ok(()) => Json(json!({ "ok": true })).into_response(),
        Err(e) => e.into_response(),
    }
}

async fn reinstall(AxumState(state): AxumState<Shared>, Json(body): Json<GameKeyBody>) -> Response {
    let svc = match apollo_svc(&state) {
        Ok(s) => s,
        Err(resp) => return resp,
    };
    match run_reinstall(svc, body.game_key).await {
        Ok(message) => Json(json!({ "message": message })).into_response(),
        Err(e) => e.into_response(),
    }
}

// ------------------------------------------------------------------ PC app commands

/// Marks a missing game as kept so Kynthos stops prompting about its missing files.
#[tauri::command]
#[specta]
pub async fn missing_keep(state: State<'_, Shared>, game_key: String) -> Result<(), String> {
    let svc = apollo_cmd_svc(state.inner())?;
    run_keep(svc, game_key)
        .await
        .map_err(MissingOpError::into_command_error)
}

/// Removes a missing game from Kynthos and the streaming host while keeping its play history.
#[tauri::command]
#[specta]
pub async fn missing_remove(state: State<'_, Shared>, game_key: String) -> Result<(), String> {
    let svc = apollo_cmd_svc(state.inner())?;
    run_remove(svc, game_key)
        .await
        .map_err(MissingOpError::into_command_error)
}

/// Opens the game's store install flow on this PC and returns a plain message naming the store.
#[tauri::command]
#[specta]
pub async fn missing_reinstall(
    state: State<'_, Shared>,
    game_key: String,
) -> Result<String, String> {
    let svc = apollo_cmd_svc(state.inner())?;
    run_reinstall(svc, game_key)
        .await
        .map_err(MissingOpError::into_command_error)
}

// ------------------------------------------------------------------ watcher

/// Connects `ApolloService` missing-game flips to `library::changed` Tauri and SSE events.
pub fn install_notifier(app: &AppHandle) {
    let Some(svc) = app.try_state::<Arc<ApolloService>>() else {
        return;
    };
    let handle = app.clone();
    svc.set_missing_notifier(Arc::new(move |change: LibraryChanged| {
        if let Err(e) = handle.emit(LIBRARY_CHANGED_EVENT, change) {
            tracing::warn!("Could not emit {LIBRARY_CHANGED_EVENT}: {e}");
        }
    }));
}

/// Spawns the 5-minute light check for missing or recovered game files.
pub fn spawn(state: Shared) {
    install_notifier(&state.app);
    tauri::async_runtime::spawn(async move {
        let mut ticker = tokio::time::interval(MISSING_WATCH_EVERY);
        ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        loop {
            ticker.tick().await;
            let Some(svc) = state
                .app
                .try_state::<Arc<ApolloService>>()
                .map(|s| s.inner().clone())
            else {
                continue;
            };
            match tokio::task::spawn_blocking(move || svc.check_missing_sync()).await {
                Ok(Ok(_)) => {}
                Ok(Err(e)) => tracing::debug!("Missing-games check failed: {e}"),
                Err(e) => tracing::debug!("Missing-games check task failed: {e}"),
            }
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    async fn guarded(role: crate::auth::DeviceRole, path: &str, token: bool) -> u16 {
        use axum::{body::Body, http::Request, middleware};
        use tower::ServiceExt;
        let mut store = crate::auth::DeviceStore::default();
        let (_, tok) = store.add_device("T", role, "test", None, chrono::Utc::now());
        let devices = Arc::new(tokio::sync::Mutex::new(store));
        let app: Router = Router::new()
            .route("/library/missing/keep", post(|| async { "ok" }))
            .route("/library/missing/remove", post(|| async { "ok" }))
            .route("/library/missing/reinstall", post(|| async { "ok" }))
            .route_layer(middleware::from_fn_with_state(
                devices,
                crate::routes::require_token,
            ));
        let mut req = Request::builder().method("POST").uri(path);
        if token {
            req = req.header("authorization", format!("Bearer {tok}"));
        }
        app.oneshot(req.body(Body::empty()).unwrap())
            .await
            .unwrap()
            .status()
            .as_u16()
    }

    #[tokio::test]
    async fn missing_routes_require_a_token_and_are_phone_only() {
        use crate::auth::DeviceRole::{Phone, Tv};
        for path in [
            "/library/missing/keep",
            "/library/missing/remove",
            "/library/missing/reinstall",
        ] {
            assert_eq!(guarded(Phone, path, false).await, 401, "{path}");
            assert_eq!(guarded(Phone, path, true).await, 200, "{path}");
            assert_eq!(guarded(Tv, path, true).await, 403, "{path}");
        }
    }

    #[tokio::test]
    async fn error_bodies_carry_code_and_plain_message() {
        use http_body_util::BodyExt;
        let resp =
            MissingOpError::NoStore("Xbox app does not support this.".into()).into_response();
        assert_eq!(resp.status(), StatusCode::CONFLICT);
        let bytes = resp.into_body().collect().await.unwrap().to_bytes();
        let v: serde_json::Value = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(v["error"], "no_store");
        assert_eq!(v["message"], "Xbox app does not support this.");

        let present = MissingOpError::NotMissing(
            "Portal 2 is on this PC, so Kynthos did not change it.".into(),
        )
        .into_response();
        assert_eq!(present.status(), StatusCode::CONFLICT);
        let bytes = present.into_body().collect().await.unwrap().to_bytes();
        let v: serde_json::Value = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(v["error"], "not_missing");
        assert_eq!(
            v["message"],
            "Portal 2 is on this PC, so Kynthos did not change it."
        );

        let not_found = MissingOpError::NotFound.into_response();
        assert_eq!(not_found.status(), StatusCode::NOT_FOUND);
        let bytes = not_found.into_body().collect().await.unwrap().to_bytes();
        let v: serde_json::Value = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(v["error"], "not_found");
        assert!(v["message"].as_str().is_some_and(|s| !s.is_empty()));
    }

    #[test]
    fn open_reinstall_uri_refuses_non_allowlisted_uris() {
        assert!(open_reinstall_uri("https://evil.example.com").is_err());
        assert!(open_reinstall_uri("steam://run/10").is_err());
        assert!(open_reinstall_uri("calc.exe").is_err());
    }
}
