//! Phone-only HTTP routes (`/api/v1/pc/playtime/summary` and `/api/v1/pc/playtime/game`).

use super::model::{PlaytimeGameInfo, PlaytimeSummary, SummaryRange};
use super::recorder;
use crate::Shared;
use crate::routes::{ApiError, ApiResult};
use axum::{Json, Router, extract::Query, http::StatusCode, routing::get};
use serde::Deserialize;

/// Maximum accepted length of a `game_key` query parameter.
pub const MAX_GAME_KEY_LEN: usize = 512;

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/pc/playtime/summary", get(get_summary))
        .route("/pc/playtime/game", get(get_game))
}

#[derive(Deserialize, Default)]
struct SummaryQuery {
    #[serde(default)]
    range: Option<String>,
}

#[derive(Deserialize, Default)]
struct GameQuery {
    #[serde(default)]
    key: Option<String>,
}

/// Validates `?range=week|month|last_month`.
pub fn validate_range(raw: Option<&str>) -> Result<SummaryRange, String> {
    let value = raw.ok_or_else(|| "Missing range parameter.".to_string())?;
    SummaryRange::parse(value)
}

/// Validates `?key=<game_key>`: non-empty, length-limited, no control characters.
pub fn validate_game_key(raw: Option<&str>) -> Result<String, String> {
    let value = raw.ok_or_else(|| "Missing game key.".to_string())?;
    let trimmed = value.trim();
    if trimmed.is_empty() {
        return Err("Game key cannot be empty.".to_string());
    }
    if trimmed.len() > MAX_GAME_KEY_LEN {
        return Err("Game key is too long.".to_string());
    }
    if trimmed.chars().any(char::is_control) {
        return Err("Game key contains invalid characters.".to_string());
    }
    Ok(trimmed.to_string())
}

fn handle_summary(
    q: SummaryQuery,
    fetch: impl FnOnce(SummaryRange) -> PlaytimeSummary,
) -> ApiResult<PlaytimeSummary> {
    let range =
        validate_range(q.range.as_deref()).map_err(|msg| ApiError(StatusCode::BAD_REQUEST, msg))?;
    Ok(Json(fetch(range)))
}

fn handle_game(
    q: GameQuery,
    fetch: impl FnOnce(&str) -> PlaytimeGameInfo,
) -> ApiResult<PlaytimeGameInfo> {
    let key = validate_game_key(q.key.as_deref())
        .map_err(|msg| ApiError(StatusCode::BAD_REQUEST, msg))?;
    Ok(Json(fetch(&key)))
}

async fn get_summary(Query(q): Query<SummaryQuery>) -> ApiResult<PlaytimeSummary> {
    handle_summary(q, recorder::summary)
}

async fn get_game(Query(q): Query<GameQuery>) -> ApiResult<PlaytimeGameInfo> {
    handle_game(q, recorder::game_info)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::auth::{DeviceRole, DeviceStore};
    use crate::playtime::model::{DayPlaytime, GamePlaytime};
    use crate::routes::require_token;
    use axum::{body::Body, http::Request, middleware};
    use chrono::Utc;
    use http_body_util::BodyExt;
    use std::sync::Arc;
    use tokio::sync::Mutex;
    use tower::ServiceExt;

    fn fake_summary(range: SummaryRange) -> PlaytimeSummary {
        PlaytimeSummary {
            range,
            total_minutes: 90,
            total_stream_minutes: 60,
            per_game: vec![GamePlaytime {
                game_key: "w3".into(),
                name: "Witcher 3".into(),
                minutes: 90,
                stream_minutes: 60,
            }],
            per_day: vec![DayPlaytime {
                date: "2026-12-17".into(),
                minutes: 90,
                top_game: Some("w3".into()),
            }],
        }
    }

    fn fake_game(key: &str) -> PlaytimeGameInfo {
        PlaytimeGameInfo {
            game_key: key.to_string(),
            minutes_month: 90,
            last_played: Some("2026-12-17".into()),
        }
    }

    #[test]
    fn validates_range_and_game_key() {
        assert_eq!(validate_range(Some("week")), Ok(SummaryRange::Week));
        assert_eq!(validate_range(Some("month")), Ok(SummaryRange::Month));
        assert_eq!(
            validate_range(Some("last_month")),
            Ok(SummaryRange::LastMonth)
        );
        assert!(validate_range(None).is_err());
        assert!(validate_range(Some("")).is_err());
        assert!(validate_range(Some("year")).is_err());

        assert_eq!(
            validate_game_key(Some("  apollo:123  ")).unwrap(),
            "apollo:123"
        );
        assert!(validate_game_key(None).is_err());
        assert!(validate_game_key(Some("   ")).is_err());
        assert!(validate_game_key(Some(&"a".repeat(MAX_GAME_KEY_LEN + 1))).is_err());
        assert!(validate_game_key(Some("bad\nkey")).is_err());
    }

    #[tokio::test]
    async fn route_validation_and_tv_rejection_work() {
        let mut store = DeviceStore::default();
        let (_, phone_token) =
            store.add_device("Phone", DeviceRole::Phone, "test", None, Utc::now());
        let (_, tv_token) = store.add_device("TV", DeviceRole::Tv, "test", None, Utc::now());
        let devices = Arc::new(Mutex::new(store));

        let app = Router::new()
            .route(
                "/pc/playtime/summary",
                get(|Query(q): Query<SummaryQuery>| async move { handle_summary(q, fake_summary) }),
            )
            .route(
                "/pc/playtime/game",
                get(|Query(q): Query<GameQuery>| async move { handle_game(q, fake_game) }),
            )
            .route_layer(middleware::from_fn_with_state(devices, require_token));

        let bad = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/pc/playtime/summary?range=invalid")
                    .header("authorization", format!("Bearer {phone_token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(bad.status(), StatusCode::BAD_REQUEST);

        let bad_key = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/pc/playtime/game?key=")
                    .header("authorization", format!("Bearer {phone_token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(bad_key.status(), StatusCode::BAD_REQUEST);

        let tv_blocked = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/pc/playtime/summary?range=week")
                    .header("authorization", format!("Bearer {tv_token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(tv_blocked.status(), StatusCode::FORBIDDEN);

        let tv_game_blocked = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/pc/playtime/game?key=abc")
                    .header("authorization", format!("Bearer {tv_token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(tv_game_blocked.status(), StatusCode::FORBIDDEN);

        let ok = app
            .clone()
            .oneshot(
                Request::builder()
                    .uri("/pc/playtime/summary?range=week")
                    .header("authorization", format!("Bearer {phone_token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(ok.status(), StatusCode::OK);
        let bytes = ok.into_body().collect().await.unwrap().to_bytes();
        let body: PlaytimeSummary = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(body.range, SummaryRange::Week);
        assert_eq!(body.total_minutes, 90);
        assert_eq!(body.total_stream_minutes, 60);

        let ok_game = app
            .oneshot(
                Request::builder()
                    .uri("/pc/playtime/game?key=w3")
                    .header("authorization", format!("Bearer {phone_token}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(ok_game.status(), StatusCode::OK);
        let g_bytes = ok_game.into_body().collect().await.unwrap().to_bytes();
        let g_body: PlaytimeGameInfo = serde_json::from_slice(&g_bytes).unwrap();
        assert_eq!(g_body.game_key, "w3");
        assert_eq!(g_body.minutes_month, 90);
        assert_eq!(g_body.last_played.as_deref(), Some("2026-12-17"));
    }
}
