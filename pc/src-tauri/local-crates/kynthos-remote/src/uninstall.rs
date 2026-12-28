//! `/library/uninstall-plan` and `/library/uninstall`: removing a game from
//! the phone, behind a hold-to-confirm. Phone role only (see auth.rs).

use crate::Shared;
use crate::routes::{ApiError, ApiResult, internal};
use axum::{
    Json, Router,
    extract::{Query, State},
    http::StatusCode,
    routing::{get, post},
};
use kynthos_apollo::ApolloService;
use kynthos_apollo::uninstall::{UninstallPlan, folder_size};
use serde::Deserialize;
use std::path::PathBuf;
use std::sync::Arc;
use tauri::{Emitter, Manager};

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/library/uninstall-plan", get(plan))
        .route("/library/uninstall", post(uninstall))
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

/// Extra folders that count as games roots besides the streaming host's own list. The PC no longer
/// downloads or installs games itself, so there are none (it used to be the download folder).
pub(crate) async fn install_roots(_state: &Shared) -> Vec<PathBuf> {
    Vec::new()
}

/// Adds the folder's size and the drive's free space after deleting it.
pub(crate) async fn with_sizes(mut plan: UninstallPlan) -> UninstallPlan {
    if let Some(folder) = plan.folder.clone() {
        let path = PathBuf::from(&folder);
        plan.size_bytes = tokio::task::spawn_blocking(move || folder_size(&path))
            .await
            .unwrap_or(0);
        let free = fs2::available_space(PathBuf::from(&folder)).unwrap_or(0);
        plan.free_after_bytes = free + plan.size_bytes;
    }
    plan
}

#[derive(Deserialize)]
struct PlanQuery {
    key: String,
}

async fn plan(State(state): State<Shared>, Query(q): Query<PlanQuery>) -> ApiResult<UninstallPlan> {
    let roots = install_roots(&state).await;
    let plan = apollo(&state)?
        .uninstall_plan(&q.key, &roots)
        .await
        .map_err(internal)?;
    Ok(Json(with_sizes(plan).await))
}

#[derive(Deserialize)]
struct UninstallRequest {
    key: String,
    /// Must be the plan's folder: what the person saw is what gets deleted.
    folder: String,
    #[serde(default)]
    delete_saves: bool,
}

async fn uninstall(
    State(state): State<Shared>,
    Json(req): Json<UninstallRequest>,
) -> ApiResult<UninstallPlan> {
    let roots = install_roots(&state).await;
    let plan = with_sizes(
        apollo(&state)?
            .uninstall_plan(&req.key, &roots)
            .await
            .map_err(internal)?,
    )
    .await;
    let done = apollo(&state)?
        .uninstall(&req.key, &req.folder, req.delete_saves, &roots)
        .await
        .map_err(|e| crate::routes::hidden(StatusCode::CONFLICT, e))?;
    // Kynthos's own library list, if the game was downloaded through Fit.
    // By href (the game key): the list stores full repack titles, not the link title.
    if !kynthos_library::commands::remove_downloaded_game_by_href(&req.key).await {
        tracing::info!("{} was not in the library list after uninstall", req.key);
    }
    let _ = state.app.emit("library::uninstalled", &done.title);
    Ok(Json(UninstallPlan {
        size_bytes: plan.size_bytes,
        free_after_bytes: plan.free_after_bytes,
        ..done
    }))
}
