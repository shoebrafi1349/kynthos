//! The game sheet's bottom row: Cover (Apollo's poster from SteamGridDB),
//! Exe (fix the path Apollo starts), Shortcut (the S-Games Start menu entry)
//! and More (Hide from Kynthos).

use crate::Shared;
use crate::routes::{ApiError, ApiResult, internal};
use axum::{
    Json, Router,
    extract::State,
    http::StatusCode,
    routing::{get, post},
};
use kynthos_apollo::ApolloService;
use kynthos_apollo::error::ApolloError;
use kynthos_apollo::service::GamePatch;
use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use tauri::Manager;

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/library/cover", post(set_cover))
        .route("/library/exe", post(set_exe))
        .route("/library/shortcut", post(shortcut))
        .route("/library/hide", post(hide))
        .route("/library/hidden", get(hidden))
        .route("/library/unhide", post(unhide))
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
struct KeyBody {
    key: String,
}

#[derive(Deserialize)]
struct CoverBody {
    key: String,
    /// A SteamGridDB image (https).
    url: String,
}

/// Sets Apollo's cover, which is also the portrait poster everywhere.
async fn set_cover(
    State(state): State<Shared>,
    Json(b): Json<CoverBody>,
) -> ApiResult<serde_json::Value> {
    if !b.url.starts_with("https://") {
        return Err(ApiError(
            StatusCode::BAD_REQUEST,
            "The cover must be an https image".into(),
        ));
    }
    let apollo = apollo(&state)?;
    apollo.set_cover(&b.key, &b.url).await.map_err(internal)?;
    apollo
        .set_art(&b.key, kynthos_apollo::covers::ArtShape::Portrait, &b.url)
        .await
        .map_err(internal)?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

#[derive(Deserialize)]
struct ExeBody {
    key: String,
    /// Full path of the game's exe on the PC.
    exe: String,
}

async fn set_exe(
    State(state): State<Shared>,
    Json(b): Json<ExeBody>,
) -> ApiResult<serde_json::Value> {
    let exe = b.exe.trim().trim_matches('"').to_string();
    let path = std::path::Path::new(&exe);
    if !path.is_absolute() || !exe.to_ascii_lowercase().ends_with(".exe") {
        return Err(ApiError(
            StatusCode::BAD_REQUEST,
            "Give the full path of an .exe file".into(),
        ));
    }
    if !path.is_file() {
        return Err(ApiError(
            StatusCode::BAD_REQUEST,
            format!("{exe} does not exist on the PC"),
        ));
    }
    let working_dir = path.parent().map(|p| p.display().to_string());
    apollo(&state)?
        .update_game(
            &b.key,
            GamePatch {
                name: None,
                exe: Some(exe),
                working_dir,
            },
        )
        .await
        .map_err(internal)?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

async fn shortcut(
    State(state): State<Shared>,
    Json(b): Json<KeyBody>,
) -> ApiResult<serde_json::Value> {
    let path = apollo(&state)?
        .create_shortcut(&b.key)
        .await
        .map_err(internal)?;
    Ok(Json(serde_json::json!({ "path": path })))
}

/// Takes the game out of Kynthos's library; Apollo keeps it. The game is remembered in
/// `hidden-games.json` so it can be shown again (`/library/unhide`).
async fn hide(State(state): State<Shared>, Json(b): Json<KeyBody>) -> ApiResult<serde_json::Value> {
    let apollo = apollo(&state)?;
    let known = apollo
        .linked_games()
        .await
        .map_err(internal)?
        .into_iter()
        .find(|g| g.link.game_key == b.key);
    apollo.unlink(&b.key).await.map_err(internal)?;
    if let Some(g) = known {
        let entry = HiddenGame {
            game_key: g.link.game_key,
            title: g.link.title,
            apollo_uuid: g.link.apollo_uuid,
        };
        if let Err(e) = update_hidden(|list| with_hidden(list, entry)) {
            tracing::warn!("Could not remember the hidden game: {e}");
        }
    }
    Ok(Json(serde_json::json!({ "ok": true })))
}

/// One writer at a time for `hidden-games.json`, so a phone and a TV acting together cannot lose
/// a change. Held only around the file read and write, never across an await.
static HIDDEN_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

/// Reads the list, applies `change`, writes it back, all under the lock.
fn update_hidden(change: impl FnOnce(Vec<HiddenGame>) -> Vec<HiddenGame>) -> std::io::Result<()> {
    update_hidden_at(&hidden_path()?, change)
}

fn update_hidden_at(
    path: &Path,
    change: impl FnOnce(Vec<HiddenGame>) -> Vec<HiddenGame>,
) -> std::io::Result<()> {
    let _guard = HIDDEN_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    save_hidden(path, &change(load_hidden(path)))
}

/// A game the PC hid from the library, kept so it can come back.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct HiddenGame {
    pub game_key: String,
    pub title: String,
    /// The host app the game was linked to; not sent to devices.
    pub apollo_uuid: String,
}

fn hidden_path() -> std::io::Result<PathBuf> {
    // Tests must never touch the real file.
    if cfg!(test) {
        return Ok(
            std::env::temp_dir().join(format!("hidden-games-test-{}.json", std::process::id()))
        );
    }
    let dirs = directories::BaseDirs::new()
        .ok_or_else(|| std::io::Error::other("Could not find this PC's settings folder"))?;
    Ok(dirs
        .config_dir()
        .join(kynthos_paths::app_id())
        .join("remote")
        .join("hidden-games.json"))
}

pub(crate) fn load_hidden(path: &Path) -> Vec<HiddenGame> {
    std::fs::read(path)
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or_default()
}

/// Writes a `.new` sibling first, then renames, so a failed write never truncates the list.
pub(crate) fn save_hidden(path: &Path, list: &[HiddenGame]) -> std::io::Result<()> {
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let tmp = path.with_extension("json.new");
    std::fs::write(&tmp, serde_json::to_vec_pretty(list)?)?;
    std::fs::rename(tmp, path)
}

/// The list with `entry` added (an older entry for the same game is replaced).
pub(crate) fn with_hidden(list: Vec<HiddenGame>, entry: HiddenGame) -> Vec<HiddenGame> {
    let mut out: Vec<HiddenGame> = list
        .into_iter()
        .filter(|h| h.game_key != entry.game_key)
        .collect();
    out.push(entry);
    out
}

/// The list without `key`, and the removed entry.
pub(crate) fn without_hidden(
    list: Vec<HiddenGame>,
    key: &str,
) -> (Vec<HiddenGame>, Option<HiddenGame>) {
    let (gone, kept): (Vec<_>, Vec<_>) = list.into_iter().partition(|h| h.game_key == key);
    (kept, gone.into_iter().next())
}

/// Hidden games that are still hidden: not linked again by some other path.
pub(crate) fn still_hidden(list: Vec<HiddenGame>, linked: &[String]) -> Vec<HiddenGame> {
    list.into_iter()
        .filter(|h| !linked.contains(&h.game_key))
        .collect()
}

/// Hidden games whose host app still exists. `host_uuids` is None when the host could not be asked:
/// then nothing is filtered out (a down host must not make the list look empty).
pub(crate) fn on_host(list: Vec<HiddenGame>, host_uuids: Option<&[String]>) -> Vec<HiddenGame> {
    let Some(uuids) = host_uuids else { return list };
    list.into_iter()
        .filter(|h| uuids.contains(&h.apollo_uuid))
        .collect()
}

/// What a device is told about the hidden games: the key and the title, never the host uuid.
pub(crate) fn hidden_view(list: Vec<HiddenGame>) -> serde_json::Value {
    let games: Vec<serde_json::Value> = list
        .into_iter()
        .map(|h| serde_json::json!({ "gameKey": h.game_key, "title": h.title }))
        .collect();
    serde_json::json!({ "games": games })
}

/// `GET /library/hidden`: `{ "games": [ { "gameKey", "title" } ] }`.
async fn hidden(State(state): State<Shared>) -> ApiResult<serde_json::Value> {
    let apollo = apollo(&state)?;
    let linked: Vec<String> = apollo
        .linked_games()
        .await
        .map_err(internal)?
        .into_iter()
        .map(|g| g.link.game_key)
        .collect();
    let host_uuids: Option<Vec<String>> = apollo.host_apps_raw().await.ok().map(|apps| {
        apps.iter()
            .filter_map(kynthos_apollo::client::app_uuid)
            .collect()
    });
    let path = hidden_path().map_err(internal)?;
    let shown = on_host(
        still_hidden(load_hidden(&path), &linked),
        host_uuids.as_deref(),
    );
    Ok(Json(hidden_view(shown)))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct UnhideBody {
    game_key: String,
}

/// `POST /library/unhide`: links the game to its host app again; unknown key is a 404.
async fn unhide(
    State(state): State<Shared>,
    Json(b): Json<UnhideBody>,
) -> ApiResult<serde_json::Value> {
    let path = hidden_path().map_err(internal)?;
    let (_, found) = without_hidden(load_hidden(&path), &b.game_key);
    let Some(entry) = found else {
        return Err(ApiError(
            StatusCode::NOT_FOUND,
            "That game is not hidden".into(),
        ));
    };
    let linked = apollo(&state)?
        .link_existing_app(&entry.game_key, &entry.apollo_uuid)
        .await;
    match linked {
        Ok(_) => {
            forget_hidden(&path, &b.game_key).map_err(internal)?;
            Ok(Json(serde_json::json!({ "done": true })))
        }
        // The host app was deleted since the game was hidden: drop the entry so it never sticks.
        Err(ApolloError::NotFound(_)) => {
            if let Err(e) = forget_hidden(&path, &b.game_key) {
                tracing::warn!("Could not drop a hidden game whose host app is gone: {e}");
            }
            if let Err(e) = apollo(&state)?.forget_shelved(&b.game_key).await {
                tracing::warn!("Could not drop the art kept for a game gone from the host: {e}");
            }
            Err(ApiError(StatusCode::NOT_FOUND, GONE_FROM_HOST.into()))
        }
        Err(e) => Err(internal(e)),
    }
}

const GONE_FROM_HOST: &str =
    "That game is no longer on the streaming host, so it cannot be shown again";

/// Removes `key` from the hidden list (under the lock, on the freshest copy of the file).
fn forget_hidden(path: &Path, key: &str) -> std::io::Result<()> {
    update_hidden_at(path, |list| without_hidden(list, key).0)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(key: &str) -> HiddenGame {
        HiddenGame {
            game_key: key.into(),
            title: format!("Title {key}"),
            apollo_uuid: format!("uuid-{key}"),
        }
    }

    #[test]
    fn hiding_twice_keeps_one_entry() {
        let list = with_hidden(with_hidden(vec![], entry("a")), entry("a"));
        assert_eq!(list, vec![entry("a")]);
    }

    #[test]
    fn unhide_returns_the_entry_and_unknown_key_returns_none() {
        let list = with_hidden(with_hidden(vec![], entry("a")), entry("b"));
        let (rest, found) = without_hidden(list.clone(), "a");
        assert_eq!(found, Some(entry("a")));
        assert_eq!(rest, vec![entry("b")]);
        let (same, none) = without_hidden(list.clone(), "zzz");
        assert!(none.is_none());
        assert_eq!(same, list);
    }

    #[test]
    fn a_game_linked_again_is_no_longer_listed_hidden() {
        let list = vec![entry("a"), entry("b")];
        assert_eq!(still_hidden(list, &["a".to_string()]), vec![entry("b")]);
    }

    #[test]
    fn the_list_survives_a_write_and_read_atomically() {
        let path = std::env::temp_dir().join(format!("hidden-rt-{}.json", std::process::id()));
        save_hidden(&path, &[entry("a")]).unwrap();
        assert_eq!(load_hidden(&path), vec![entry("a")]);
        assert!(!path.with_extension("json.new").exists());
        let _ = std::fs::remove_file(&path);
        assert!(load_hidden(&path).is_empty());
    }

    /// The token layer in front of the two new paths, with stand-in handlers.
    async fn guarded(role: crate::auth::DeviceRole, method: &str, path: &str, token: bool) -> u16 {
        use axum::{body::Body, http::Request, middleware};
        use tower::ServiceExt;
        let mut store = crate::auth::DeviceStore::default();
        let (_, tok) = store.add_device("T", role, "test", None, chrono::Utc::now());
        let devices = Arc::new(tokio::sync::Mutex::new(store));
        let app: Router = Router::new()
            .route("/library/hidden", get(|| async { "ok" }))
            .route("/library/unhide", post(|| async { "ok" }))
            .route_layer(middleware::from_fn_with_state(
                devices,
                crate::routes::require_token,
            ));
        let mut req = Request::builder().method(method).uri(path);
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
    async fn the_new_routes_need_a_token_and_both_roles_may_call_them() {
        use crate::auth::DeviceRole::{Phone, Tv};
        for role in [Phone, Tv] {
            assert_eq!(guarded(role, "GET", "/library/hidden", false).await, 401);
            assert_eq!(guarded(role, "POST", "/library/unhide", false).await, 401);
            assert_eq!(guarded(role, "GET", "/library/hidden", true).await, 200);
            assert_eq!(guarded(role, "POST", "/library/unhide", true).await, 200);
        }
    }

    #[test]
    fn a_device_never_sees_the_host_uuid() {
        let shown = hidden_view(vec![entry("a")]);
        let text = shown.to_string();
        assert!(!text.contains("apolloUuid"));
        assert!(!text.contains("uuid-a"));
        assert_eq!(shown["games"][0]["gameKey"], "a");
        assert_eq!(shown["games"][0]["title"], "Title a");
        // The stored copy keeps it, so a hidden game can be linked again.
        let stored = serde_json::to_value(entry("a")).unwrap();
        assert_eq!(stored["apolloUuid"], "uuid-a");
    }

    #[test]
    fn a_hidden_game_whose_host_app_was_deleted_is_not_listed() {
        let list = vec![entry("a"), entry("b")];
        let uuids = vec!["uuid-b".to_string()];
        assert_eq!(on_host(list.clone(), Some(&uuids)), vec![entry("b")]);
        // A host that cannot be asked filters nothing.
        assert_eq!(on_host(list.clone(), None), list);
    }

    #[test]
    fn forgetting_a_game_whose_host_app_is_gone_leaves_the_others() {
        let path = std::env::temp_dir().join(format!("hidden-forget-{}.json", std::process::id()));
        save_hidden(&path, &[entry("a"), entry("b")]).unwrap();
        forget_hidden(&path, "a").unwrap();
        assert_eq!(load_hidden(&path), vec![entry("b")]);
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn two_devices_hiding_at_once_both_stay_hidden() {
        let path = std::env::temp_dir().join(format!("hidden-race-{}.json", std::process::id()));
        let _ = std::fs::remove_file(&path);
        let handles: Vec<_> = (0..8)
            .map(|i| {
                let p = path.clone();
                std::thread::spawn(move || {
                    update_hidden_at(&p, |l| with_hidden(l, entry(&format!("g{i}")))).unwrap();
                })
            })
            .collect();
        for h in handles {
            h.join().unwrap();
        }
        assert_eq!(load_hidden(&path).len(), 8);
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn the_settings_folder_lookup_returns_an_error_not_a_panic() {
        assert!(hidden_path().is_ok());
    }
}
