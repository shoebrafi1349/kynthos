//! Poster art in every shape: `/art` serves a game's chosen art (shrunk and
//! cached like `/img`), `/art/candidates` lists SteamGridDB choices for the
//! Posters picker, `POST /art` saves a choice, and `/art/look` gives a game's TV look
//! (accent colour and extra scrim, see `look.rs`).

use crate::Shared;
use crate::routes::{ApiError, ApiResult, internal};
use axum::{
    Json, Router,
    extract::{Query, State},
    http::{HeaderMap, StatusCode, header},
    response::{IntoResponse, Response},
    routing::get,
};
use kynthos_apollo::ApolloService;
use kynthos_apollo::covers::{ArtShape, CoverCandidate};
use serde::Deserialize;
use std::collections::HashMap;
use std::sync::{Arc, LazyLock, Mutex};
use tauri::Manager;

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/art", get(art).post(set_art))
        .route("/art/candidates", get(candidates))
        .route("/art/look", get(look))
}

/// Looks already worked out, by the art's version tag, so a game's hero is analysed once.
static LOOKS: LazyLock<Mutex<HashMap<String, crate::look::Look>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));
/// More looks than any library has games; past this the memory is simply started again.
const LOOKS_KEPT: usize = 500;
/// The hero is analysed from a small copy; anything bigger than this is not a small copy.
const LOOK_SOURCE_MAX: usize = 4 * 1024 * 1024;
const LOOK_SOURCE_WIDTH: u32 = 480;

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

fn shape(name: &str) -> Result<ArtShape, ApiError> {
    ArtShape::parse(name).ok_or_else(|| {
        ApiError(
            StatusCode::BAD_REQUEST,
            format!("Unknown shape {name}: use portrait, galaxy, square, landscape, hero or logo"),
        )
    })
}

#[derive(Deserialize)]
struct ArtQuery {
    /// Library game key (download page address, or `apollo:<uuid>`).
    key: String,
    shape: String,
    w: Option<u32>,
}

/// A version for a piece of art that changes only when the art does: FNV-1a
/// of where it comes from. Stable across builds, so a device's saved poster
/// stays valid until the art itself is changed.
fn art_tag(source: &str) -> String {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for b in source.bytes() {
        h ^= u64::from(b);
        h = h.wrapping_mul(0x0100_0000_01b3);
    }
    format!("\"{h:016x}\"")
}

/// 304 when the device already holds this version (widgets keep posters
/// offline and only ask whether they changed).
fn unchanged(headers: &HeaderMap, tag: &str) -> Option<Response> {
    let sent = headers.get(header::IF_NONE_MATCH)?.to_str().ok()?;
    (sent == tag)
        .then(|| (StatusCode::NOT_MODIFIED, [(header::ETAG, tag.to_string())]).into_response())
}

fn tagged(mut res: Response, tag: &str) -> Response {
    if let Ok(v) = header::HeaderValue::from_str(tag) {
        res.headers_mut().insert(header::ETAG, v);
    }
    res
}

/// The game's art for a shape: the saved choice, else SteamGridDB's top match
/// (see `ApolloService::art_url`). Portrait with neither is Apollo's cover,
/// so every screen, widget and TV row can ask for "portrait" alone.
async fn art(
    State(state): State<Shared>,
    headers: HeaderMap,
    Query(q): Query<ArtQuery>,
) -> Result<Response, ApiError> {
    let apollo = apollo(&state)?;
    let wanted = shape(&q.shape)?;
    if let Some(url) = apollo.art_url(&q.key, wanted).await.map_err(internal)? {
        // A cropped slot serves the rendered crop; its file name carries the crop,
        // so the ETag changes when the crop does and phones refresh.
        if let Some(file) = apollo
            .art_crop_file(&q.key, wanted)
            .await
            .map_err(internal)?
        {
            let id = file
                .file_name()
                .map_or_else(String::new, |n| n.to_string_lossy().into_owned());
            let tag = art_tag(&format!("v2|crop|{id}"));
            if let Some(not_modified) = unchanged(&headers, &tag) {
                return Ok(not_modified);
            }
            return Ok(tagged(
                crate::images::serve_file(&file, &format!("crop|{id}"), q.w).await?,
                &tag,
            ));
        }
        // Versioned with the image cache (images.rs cache_key), so devices refetch when the
        // re-encoding changes, not only when the source URL does.
        let tag = art_tag(&format!("v2|{url}"));
        if let Some(not_modified) = unchanged(&headers, &tag) {
            return Ok(not_modified);
        }
        return Ok(tagged(crate::images::serve(&url, q.w).await?, &tag));
    }
    if wanted != ArtShape::Portrait {
        return Err(ApiError(
            StatusCode::NOT_FOUND,
            "No art of that shape".into(),
        ));
    }
    // Only a cover Fit itself cached for this linked game, never another path.
    let file = apollo
        .linked_games()
        .await
        .map_err(internal)?
        .into_iter()
        .find(|g| g.link.game_key == q.key)
        .and_then(|g| g.cover_file)
        .ok_or_else(|| ApiError(StatusCode::NOT_FOUND, "No cover".into()))?;
    let meta = tokio::fs::metadata(&file).await.map_err(internal)?;
    let modified = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map_or(0, |d| d.as_secs());
    let tag = art_tag(&format!("{file}|{modified}|{}", meta.len()));
    if let Some(not_modified) = unchanged(&headers, &tag) {
        return Ok(not_modified);
    }
    let bytes = tokio::fs::read(file).await.map_err(internal)?;
    Ok(tagged(
        (
            [(header::CONTENT_TYPE, "image/png")],
            axum::body::Body::from(bytes),
        )
            .into_response(),
        &tag,
    ))
}

#[derive(Deserialize)]
struct LookQuery {
    key: String,
}

/// The accent colour and extra scrim for a game's hero, worked out on this PC so the TV does no
/// colour work. 404 when the game has no hero art.
async fn look(
    State(state): State<Shared>,
    Query(q): Query<LookQuery>,
) -> ApiResult<crate::look::Look> {
    let hero = ArtQuery {
        key: q.key,
        shape: "hero".into(),
        w: Some(LOOK_SOURCE_WIDTH),
    };
    let res = art(State(state), HeaderMap::new(), Query(hero)).await?;
    let tag = res
        .headers()
        .get(header::ETAG)
        .and_then(|v| v.to_str().ok())
        .map(str::to_string);
    if let Some(known) = tag.as_ref().and_then(|t| {
        LOOKS
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(t)
            .cloned()
    }) {
        return Ok(Json(known));
    }
    let bytes = axum::body::to_bytes(res.into_body(), LOOK_SOURCE_MAX)
        .await
        .map_err(internal)?;
    let found = tokio::task::spawn_blocking(move || {
        image::load_from_memory(&bytes).map(|img| crate::look::compute(&img))
    })
    .await
    .map_err(internal)?
    .map_err(|_| ApiError(StatusCode::BAD_GATEWAY, "Unreadable image".into()))?;
    if let Some(tag) = tag {
        let mut looks = LOOKS.lock().unwrap_or_else(|e| e.into_inner());
        if looks.len() >= LOOKS_KEPT {
            looks.clear();
        }
        looks.insert(tag, found.clone());
    }
    Ok(Json(found))
}

#[derive(Deserialize)]
struct CandidatesQuery {
    key: String,
    shape: String,
}

async fn candidates(
    State(state): State<Shared>,
    Query(q): Query<CandidatesQuery>,
) -> ApiResult<Vec<CoverCandidate>> {
    let list = apollo(&state)?
        .art_candidates(&q.key, shape(&q.shape)?)
        .await
        .map_err(internal)?;
    Ok(Json(list))
}

#[derive(Deserialize)]
struct SetArt {
    key: String,
    shape: String,
    url: String,
}

async fn set_art(
    State(state): State<Shared>,
    Json(req): Json<SetArt>,
) -> ApiResult<serde_json::Value> {
    if !req.url.starts_with("https://") {
        return Err(ApiError(
            StatusCode::BAD_REQUEST,
            "Art must be an https image".into(),
        ));
    }
    apollo(&state)?
        .set_art(&req.key, shape(&req.shape)?, &req.url)
        .await
        .map_err(internal)?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn shape_names_cover_galaxy_and_reject_unknown() {
        for name in ["portrait", "galaxy", "square", "landscape", "hero", "logo"] {
            assert_eq!(shape(name).ok().map(ArtShape::name), Some(name));
        }
        let Err(err) = shape("poster") else {
            panic!("poster is not a shape");
        };
        assert_eq!(err.0, StatusCode::BAD_REQUEST);
        assert!(err.1.contains("galaxy"));
    }

    #[test]
    fn art_tag_is_stable_and_quoted() {
        let a = art_tag("https://cdn2.steamgriddb.com/grid/abc.png");
        assert_eq!(a, art_tag("https://cdn2.steamgriddb.com/grid/abc.png"));
        assert_ne!(a, art_tag("https://cdn2.steamgriddb.com/grid/abd.png"));
        assert!(a.starts_with('"') && a.ends_with('"') && a.len() == 18);
    }

    #[test]
    fn unchanged_answers_304_only_for_the_same_tag() {
        let tag = art_tag("x");
        let mut h = HeaderMap::new();
        h.insert(header::IF_NONE_MATCH, tag.parse().unwrap());
        assert_eq!(
            unchanged(&h, &tag).map(|r| r.status()),
            Some(StatusCode::NOT_MODIFIED)
        );
        assert!(unchanged(&h, &art_tag("y")).is_none());
        assert!(unchanged(&HeaderMap::new(), &tag).is_none());
    }
}
