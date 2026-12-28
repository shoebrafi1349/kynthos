//! `/library/options`: the phone's game sheet reads and changes one game's
//! options (default shape, resolution boost, quit on disconnect, save backup).

use crate::Shared;
use crate::routes::{ApiError, ApiResult, internal};
use axum::{
    Json, Router,
    extract::{Query, State},
    http::StatusCode,
    routing::{get, post},
};
use kynthos_apollo::ApolloService;
use kynthos_apollo::profile::Orientation;
use kynthos_apollo::service::GameOptions;
use kynthos_launch::Routines;
use kynthos_launch::keeper_page::SavesView;
use serde::Deserialize;
use std::sync::Arc;
use tauri::Manager;

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/library/options", get(options).post(set_options))
        .route("/library/backup-now", post(backup_now))
        .route("/library/saves", get(saves))
        .route("/library/saves/copy", post(saves_copy))
        .route("/library/saves/bring-back", post(saves_bring_back))
        .route("/library/saves/on", post(saves_on))
}

fn apollo(state: &Shared) -> Result<Arc<ApolloService>, ApiError> {
    state
        .app
        .try_state::<Arc<ApolloService>>()
        .map(|s| s.inner().clone())
        .ok_or_else(|| {
            ApiError(
                StatusCode::SERVICE_UNAVAILABLE,
                "The streaming host link is still starting".into(),
            )
        })
}

#[derive(Deserialize)]
struct KeyQuery {
    key: String,
}

async fn options(State(state): State<Shared>, Query(q): Query<KeyQuery>) -> ApiResult<GameOptions> {
    Ok(Json(
        apollo(&state)?
            .game_options(&q.key)
            .await
            .map_err(internal)?,
    ))
}

#[derive(Deserialize)]
struct SaveBackup {
    /// The game's save folder on the PC.
    source: String,
    /// Where backups go.
    dest: String,
}

#[derive(Deserialize)]
struct OptionsRequest {
    key: String,
    default_shape: Option<Orientation>,
    resolution_boost: Option<u64>,
    quit_on_disconnect: Option<bool>,
    /// `{source, dest}` turns save backup on; `{}` with empty strings turns it off.
    save_backup: Option<SaveBackup>,
}

async fn set_options(
    State(state): State<Shared>,
    Json(req): Json<OptionsRequest>,
) -> ApiResult<GameOptions> {
    let apollo = apollo(&state)?;
    if let Some(shape) = req.default_shape {
        apollo
            .set_orientation(&req.key, shape)
            .await
            .map_err(internal)?;
    }
    if let Some(b) = req.save_backup {
        let target = (!b.source.trim().is_empty()).then_some((b.source, b.dest));
        apollo
            .set_save_backup(&req.key, target)
            .await
            .map_err(|e| crate::routes::hidden(StatusCode::BAD_REQUEST, e))?;
    }
    if req.resolution_boost.is_some() || req.quit_on_disconnect.is_some() {
        apollo
            .set_game_options(&req.key, req.resolution_boost, req.quit_on_disconnect)
            .await
            .map_err(|e| crate::routes::hidden(StatusCode::BAD_REQUEST, e))?;
    }
    Ok(Json(apollo.game_options(&req.key).await.map_err(internal)?))
}

#[derive(Deserialize)]
struct BackupNowRequest {
    key: String,
}

/// `POST /library/backup-now {key}`: copies the game's saves right now (no 3 hour wait) and answers
/// with the game's options, `last_backup` included.
async fn backup_now(
    State(state): State<Shared>,
    Json(req): Json<BackupNowRequest>,
) -> ApiResult<GameOptions> {
    Ok(Json(
        apollo(&state)?
            .backup_saves_now(&req.key)
            .await
            .map_err(|e| crate::routes::hidden(StatusCode::BAD_REQUEST, e))?,
    ))
}

/// Runs one save-copy action for the game; its refusal ("The game is running...") reaches the phone as it is.
async fn with_saves(
    state: &Shared,
    key: &str,
    f: impl FnOnce(Arc<Routines>, kynthos_catalog::GameId) -> Result<SavesView, String> + Send + 'static,
) -> ApiResult<SavesView> {
    let id = apollo(state)?.catalog_id(key).map_err(internal)?;
    let play = state
        .app
        .try_state::<Arc<Routines>>()
        .map(|s| s.inner().clone())
        .ok_or_else(|| crate::routes::not_ready("The game library"))?;
    tokio::task::spawn_blocking(move || f(play, id))
        .await
        .map_err(internal)?
        .map(Json)
        .map_err(|e| ApiError(StatusCode::CONFLICT, e))
}

/// `GET /library/saves?key=`: the game's save copies. Paired phones with full control only.
async fn saves(State(state): State<Shared>, Query(q): Query<KeyQuery>) -> ApiResult<SavesView> {
    with_saves(&state, &q.key, |play, id| play.saves(&id)).await
}

async fn saves_copy(
    State(state): State<Shared>,
    Json(req): Json<BackupNowRequest>,
) -> ApiResult<SavesView> {
    with_saves(&state, &req.key, |play, id| play.copy_save_now(&id)).await
}

#[derive(Deserialize)]
struct BringBackRequest {
    key: String,
    /// A `file` from the list; anything else is refused.
    file: String,
}

async fn saves_bring_back(
    State(state): State<Shared>,
    Json(req): Json<BringBackRequest>,
) -> ApiResult<SavesView> {
    with_saves(&state, &req.key, move |play, id| {
        play.bring_back_save(&id, &req.file)
    })
    .await
}

#[derive(Deserialize)]
struct SavesOnRequest {
    key: String,
    on: bool,
}

/// Switches copies around playing on or off. The folder is the one chosen on the PC.
async fn saves_on(
    State(state): State<Shared>,
    Json(req): Json<SavesOnRequest>,
) -> ApiResult<SavesView> {
    apollo(&state)?
        .set_saves_on(&req.key, req.on)
        .map_err(|e| ApiError(StatusCode::CONFLICT, e.to_string()))?;
    with_saves(&state, &req.key, |play, id| play.saves(&id)).await
}
