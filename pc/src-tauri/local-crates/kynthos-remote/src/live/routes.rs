//! `/api/v1/stream/live` HTTP routes (GET for any paired device, POST for streaming clients).

use super::model::LiveReportIn;
use super::store;
use crate::Shared;
use crate::auth::PairedDevice;
use crate::routes::ApiResult;
use axum::{Extension, Json, Router, extract::State, routing::get};
use chrono::Local;
use serde_json::{Value, json};

pub fn routes() -> Router<Shared> {
    Router::new().route("/stream/live", get(get_live).post(post_live))
}

async fn get_live(State(state): State<Shared>) -> ApiResult<Value> {
    let view = store::current_live_view(&state).await;
    Ok(Json(match view {
        Some(v) => serde_json::to_value(v).unwrap_or_else(|_| json!({})),
        None => json!({}),
    }))
}

async fn post_live(
    State(state): State<Shared>,
    device: Option<Extension<PairedDevice>>,
    Json(input): Json<LiveReportIn>,
) -> ApiResult<Value> {
    let device_name = device.map_or_else(|| "Unknown device".to_string(), |d| d.0.name.clone());
    let now = Local::now();
    if input.ended {
        store::mark_ended(&device_name, now);
    } else {
        store::record_report(&device_name, input, now);
    }
    let view = store::current_live_view(&state).await;
    store::emit_live_event(&state.app, view.as_ref());
    Ok(Json(json!({ "ok": true })))
}
