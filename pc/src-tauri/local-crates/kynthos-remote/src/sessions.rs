//! `/session`, `/session/end` and `/history`: what runs on the PC now, ending
//! it, and every past stream with per-game totals (see kynthos-apollo's
//! history.rs, which records them from Apollo).

use crate::Shared;
use crate::auth::PairedDevice;
use crate::routes::{ApiError, ApiResult, internal};
use axum::{
    Extension, Json, Router,
    extract::{Query, State},
    http::StatusCode,
    routing::{get, post},
};
use kynthos_apollo::ApolloService;
use kynthos_apollo::history::{AppStats, Session};
use kynthos_apollo::service::CurrentSession;
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use tauri::Manager;

/// Past streams returned when the caller does not say.
const DEFAULT_LIMIT: usize = 50;
const MAX_LIMIT: usize = 500;

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/session", get(session))
        .route("/session/end", post(end_session))
        .route("/history", get(history))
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
struct SessionResponse {
    /// The game running on the PC (see `connected`); `None` when nothing runs.
    session: Option<CurrentSession>,
}

async fn session(State(state): State<Shared>) -> ApiResult<SessionResponse> {
    Ok(Json(SessionResponse {
        session: apollo(&state)?.current_session().await,
    }))
}

/// A guest may quit only what it plays itself: nobody else is connected, and it is streaming now or
/// was the last one to stream the running game.
fn guest_may_end(connected: &[String], last: Option<&str>, guest: Option<&str>) -> bool {
    let Some(guest) = guest else {
        return false;
    };
    connected.iter().all(|name| name == guest) && (!connected.is_empty() || last == Some(guest))
}

async fn end_session(
    State(state): State<Shared>,
    device: Option<Extension<PairedDevice>>,
) -> ApiResult<serde_json::Value> {
    let apollo = apollo(&state)?;
    if let Some(guest) = device.filter(|d| d.is_guest()) {
        let clients = apollo.clients().await.map_err(internal)?;
        let last = apollo.current_session().await.map(|s| s.device);
        let connected = kynthos_apollo::client::connected_names(&clients);
        if !guest_may_end(
            &connected,
            last.as_deref(),
            guest.host_client_name.as_deref(),
        ) {
            return Err(ApiError(
                StatusCode::FORBIDDEN,
                "Somebody else is playing on this PC.".into(),
            ));
        }
    }
    apollo.end_session().await.map_err(internal)?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

#[derive(Deserialize)]
struct HistoryQuery {
    limit: Option<usize>,
}

#[derive(Serialize)]
struct HistoryResponse {
    /// Newest first.
    sessions: Vec<Session>,
    /// Per game, most recently played first.
    games: Vec<AppStats>,
}

async fn history(
    State(state): State<Shared>,
    Query(q): Query<HistoryQuery>,
) -> ApiResult<HistoryResponse> {
    let apollo = apollo(&state)?;
    let limit = q.limit.unwrap_or(DEFAULT_LIMIT).min(MAX_LIMIT);
    Ok(Json(HistoryResponse {
        sessions: apollo.history(limit).await,
        games: apollo.stats().await,
    }))
}

#[cfg(test)]
mod tests {
    use super::guest_may_end;

    #[test]
    fn a_guest_quits_only_its_own_game() {
        let on = |names: &[&str]| names.iter().map(ToString::to_string).collect::<Vec<_>>();
        let me = Some("Sam (guest a1)");
        assert!(guest_may_end(&on(&["Sam (guest a1)"]), None, me));
        assert!(guest_may_end(&[], me, me));
        assert!(!guest_may_end(&on(&["TV"]), Some("TV"), me));
        assert!(!guest_may_end(&on(&["Sam (guest a1)", "TV"]), me, me));
        assert!(!guest_may_end(&[], Some("TV"), me));
        assert!(!guest_may_end(&[], None, me));
        assert!(!guest_may_end(&[], None, None));
    }
}
