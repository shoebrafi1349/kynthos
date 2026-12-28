//! `/apollo/apps`: every app in Apollo, not only Kynthos's games, so Kynthos
//! (one app now) can start Desktop, Steam Big Picture and the rest from its
//! Library, as the stream client's app grid did.

use crate::Shared;
use crate::routes::{ApiError, ApiResult, internal};
use axum::{
    Json, Router,
    body::Body,
    extract::{Path, State},
    http::{StatusCode, header},
    response::{IntoResponse, Response},
    routing::get,
};
use kynthos_apollo::ApolloService;
use serde::Deserialize;
use serde::Serialize;
use std::sync::Arc;
use tauri::Manager;

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/apollo/apps", get(apps))
        .route("/apollo/apps/{uuid}/image", get(image).post(set_image))
        .route(
            "/apollo/apps/{uuid}/options",
            get(app_options).post(set_app_options),
        )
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

#[derive(Serialize)]
struct AppView {
    uuid: String,
    name: String,
    linked: bool,
    /// One of the desktop entries. `name` stays the host's name.
    is_desktop: bool,
    /// The name to show instead of `name`, when one is set.
    display_name: Option<String>,
    /// Relative URL of its picture (needs the token), when it has one.
    image: Option<String>,
}

async fn apps(State(state): State<Shared>) -> ApiResult<Vec<AppView>> {
    let list = apollo(&state)?.apollo_apps().await.map_err(internal)?;
    Ok(Json(
        list.into_iter()
            .map(|a| AppView {
                image: a
                    .image
                    .as_ref()
                    .map(|_| format!("/api/v1/apollo/apps/{}/image", a.uuid)),
                uuid: a.uuid,
                name: a.name,
                linked: a.linked,
                is_desktop: a.is_desktop,
                display_name: a.display_name,
            })
            .collect(),
    ))
}

/// Only the picture Apollo itself lists for that app, never another path.
async fn image(
    State(state): State<Shared>,
    Path(uuid): Path<String>,
) -> Result<Response, ApiError> {
    let file = apollo(&state)?
        .apollo_apps()
        .await
        .map_err(internal)?
        .into_iter()
        .find(|a| a.uuid == uuid)
        .and_then(|a| a.image)
        .ok_or_else(|| ApiError(StatusCode::NOT_FOUND, "No picture".into()))?;
    let kind = if file
        .extension()
        .is_some_and(|e| e.eq_ignore_ascii_case("png"))
    {
        "image/png"
    } else {
        "image/jpeg"
    };
    let bytes = tokio::fs::read(file).await.map_err(internal)?;
    Ok(([(header::CONTENT_TYPE, kind)], Body::from(bytes)).into_response())
}

#[derive(Deserialize)]
struct ImageRequest {
    /// A .png or .jpg already in Apollo's covers folder.
    path: String,
}

/// Sets an app's picture (Desktop and the other non-game apps).
async fn set_image(
    State(state): State<Shared>,
    Path(uuid): Path<String>,
    Json(req): Json<ImageRequest>,
) -> ApiResult<serde_json::Value> {
    apollo(&state)?
        .set_app_image(&uuid, std::path::Path::new(&req.path))
        .await
        .map_err(|e| crate::routes::hidden(StatusCode::BAD_REQUEST, e))?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

#[derive(Deserialize)]
struct AppOptionsRequest {
    resolution_boost: Option<u64>,
    quit_on_disconnect: Option<bool>,
}

async fn app_options(
    State(state): State<Shared>,
    Path(uuid): Path<String>,
) -> ApiResult<kynthos_apollo::service::AppOptions> {
    let opts = apollo(&state)?
        .app_options(&uuid)
        .await
        .map_err(|e| crate::routes::hidden(StatusCode::BAD_REQUEST, e))?;
    Ok(Json(opts))
}

async fn set_app_options(
    State(state): State<Shared>,
    Path(uuid): Path<String>,
    Json(req): Json<AppOptionsRequest>,
) -> ApiResult<kynthos_apollo::service::AppOptions> {
    let opts = apollo(&state)?
        .set_app_options(&uuid, req.resolution_boost, req.quit_on_disconnect)
        .await
        .map_err(|e| crate::routes::hidden(StatusCode::BAD_REQUEST, e))?;
    Ok(Json(opts))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn test_app_options_request_deserialization() {
        let empty = json!({});
        let req: AppOptionsRequest = serde_json::from_value(empty).unwrap();
        assert_eq!(req.resolution_boost, None);
        assert_eq!(req.quit_on_disconnect, None);

        let partial = json!({"resolution_boost": 150});
        let req: AppOptionsRequest = serde_json::from_value(partial).unwrap();
        assert_eq!(req.resolution_boost, Some(150));
        assert_eq!(req.quit_on_disconnect, None);

        let full = json!({"resolution_boost": 130, "quit_on_disconnect": true});
        let req: AppOptionsRequest = serde_json::from_value(full).unwrap();
        assert_eq!(req.resolution_boost, Some(130));
        assert_eq!(req.quit_on_disconnect, Some(true));
    }
}
