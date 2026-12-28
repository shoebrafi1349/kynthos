//! `/launcher/layout`: the backup of a TV's Kynthos launcher layout (rows, app
//! order, hidden and renamed apps), so a reset or new TV gets it back in one
//! step. Kept per paired device (`remote\launcher-layout\<device id>.json`,
//! the previous one as `<device id>.prev.json`), so one device's edits (the
//! emulator's tests, say) never replace another's backup. A device with no
//! backup of its own yet reads the old shared `launcher-layout.json`.

use crate::Shared;
use crate::auth::PairedDevice;
use crate::routes::{ApiError, ApiResult, internal};
use axum::{Extension, Json, Router, http::StatusCode, routing::get};
use std::path::{Path, PathBuf};

/// Largest layout accepted (a layout is a few kilobytes).
const MAX_BYTES: usize = 512 * 1024;

pub fn routes() -> Router<Shared> {
    Router::new().route("/launcher/layout", get(load).post(save))
}

/// `remote\` in the app's config folder.
fn remote_dir() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id())
        .join("remote")
}

/// A device id as a file name: only letters, digits, `-` and `_` survive.
fn file_stem(device_id: &str) -> Option<String> {
    let stem: String = device_id
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
        .take(80)
        .collect();
    (!stem.is_empty()).then_some(stem)
}

/// This device's backup file under `remote`.
fn device_path(remote: &Path, device_id: &str) -> Result<PathBuf, ApiError> {
    let stem = file_stem(device_id)
        .ok_or_else(|| ApiError(StatusCode::BAD_REQUEST, "Unusable device id".into()))?;
    Ok(remote.join("launcher-layout").join(format!("{stem}.json")))
}

/// The old single backup every device shared.
fn legacy_path(remote: &Path) -> PathBuf {
    remote.join("launcher-layout.json")
}

async fn read_json(path: &Path) -> Result<Option<serde_json::Value>, ApiError> {
    match tokio::fs::read(path).await {
        Ok(b) => Ok(Some(serde_json::from_slice(&b).map_err(internal)?)),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(None),
        Err(e) => Err(internal(e)),
    }
}

/// The device's own backup, else the old shared one.
async fn load_from(remote: &Path, device_id: &str) -> ApiResult<serde_json::Value> {
    if let Some(v) = read_json(&device_path(remote, device_id)?).await? {
        return Ok(Json(v));
    }
    match read_json(&legacy_path(remote)).await? {
        Some(v) => Ok(Json(v)),
        None => Err(ApiError(
            StatusCode::NOT_FOUND,
            "No layout saved yet".into(),
        )),
    }
}

/// Replaces the device's backup, keeping its previous one as `.prev.json`.
async fn save_to(
    remote: &Path,
    device_id: &str,
    layout: serde_json::Value,
) -> ApiResult<serde_json::Value> {
    if !layout.is_object() || layout.get("rows").is_none() {
        return Err(ApiError(
            StatusCode::BAD_REQUEST,
            "Not a launcher layout".into(),
        ));
    }
    let bytes = serde_json::to_vec_pretty(&layout).map_err(internal)?;
    if bytes.len() > MAX_BYTES {
        return Err(ApiError(
            StatusCode::PAYLOAD_TOO_LARGE,
            "Layout is too large".into(),
        ));
    }
    let target = device_path(remote, device_id)?;
    if let Some(dir) = target.parent() {
        tokio::fs::create_dir_all(dir).await.map_err(internal)?;
    }
    if tokio::fs::try_exists(&target).await.unwrap_or(false) {
        let _ = tokio::fs::copy(&target, target.with_extension("prev.json")).await;
    }
    let tmp = target.with_extension("json.new");
    tokio::fs::write(&tmp, &bytes).await.map_err(internal)?;
    tokio::fs::rename(&tmp, &target).await.map_err(internal)?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

async fn load(Extension(device): Extension<PairedDevice>) -> ApiResult<serde_json::Value> {
    load_from(&remote_dir(), &device.id).await
}

async fn save(
    Extension(device): Extension<PairedDevice>,
    Json(layout): Json<serde_json::Value>,
) -> ApiResult<serde_json::Value> {
    save_to(&remote_dir(), &device.id, layout).await
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_remote(name: &str) -> PathBuf {
        let dir = std::env::temp_dir()
            .join("kynthos-launcher-tests")
            .join(format!("{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn layout(tag: &str) -> serde_json::Value {
        serde_json::json!({ "rows": [], "tag": tag })
    }

    #[tokio::test]
    async fn rejects_documents_that_are_not_layouts() {
        let remote = temp_remote("reject");
        let err = save_to(&remote, "tv", serde_json::json!([1, 2]))
            .await
            .err()
            .map(|e| e.0);
        assert_eq!(err, Some(StatusCode::BAD_REQUEST));
        let err = save_to(&remote, "tv", serde_json::json!({ "version": 1 }))
            .await
            .err()
            .map(|e| e.0);
        assert_eq!(err, Some(StatusCode::BAD_REQUEST));
    }

    #[tokio::test]
    async fn each_device_keeps_its_own_backup() {
        let remote = temp_remote("per-device");
        // The old shared backup, from before backups were per device.
        std::fs::write(legacy_path(&remote), layout("old").to_string()).unwrap();

        let _ = save_to(&remote, "real-tv", layout("tv-1")).await.unwrap();
        let _ = save_to(&remote, "emulator", layout("emu")).await.unwrap();
        let _ = save_to(&remote, "real-tv", layout("tv-2")).await.unwrap();

        assert_eq!(
            load_from(&remote, "real-tv").await.unwrap().0["tag"],
            "tv-2"
        );
        assert_eq!(
            load_from(&remote, "emulator").await.unwrap().0["tag"],
            "emu"
        );
        // A device with nothing saved yet falls back to the shared file.
        assert_eq!(load_from(&remote, "new-tv").await.unwrap().0["tag"], "old");
        // The previous save of the same device is kept beside it.
        let prev = std::fs::read(remote.join("launcher-layout").join("real-tv.prev.json")).unwrap();
        let prev: serde_json::Value = serde_json::from_slice(&prev).unwrap();
        assert_eq!(prev["tag"], "tv-1");
        // The shared file is never overwritten.
        let legacy: serde_json::Value =
            serde_json::from_slice(&std::fs::read(legacy_path(&remote)).unwrap()).unwrap();
        assert_eq!(legacy["tag"], "old");
    }

    #[tokio::test]
    async fn nothing_saved_anywhere_is_not_found() {
        let remote = temp_remote("empty");
        let err = load_from(&remote, "tv").await.err().map(|e| e.0);
        assert_eq!(err, Some(StatusCode::NOT_FOUND));
    }

    #[test]
    fn device_ids_cannot_leave_the_folder() {
        assert_eq!(file_stem("../../evil").as_deref(), Some("evil"));
        assert_eq!(file_stem("a1-b_2").as_deref(), Some("a1-b_2"));
        assert_eq!(file_stem("..\\.."), None);
    }
}
