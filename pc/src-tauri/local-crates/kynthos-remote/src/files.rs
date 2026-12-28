//! `/files`: sharing files between the phone and the PC through one folder (see
//! `shared_dir`). The phone sends (Android's share sheet, or "Send a file") and
//! lists, downloads and deletes what is there. Nothing outside the folder is
//! reachable: names are plain file names, never paths. Phone role only.

use crate::Shared;
use crate::routes::{ApiError, ApiResult};
use crate::shared_folder::shared_dir;
use axum::{
    Json, Router,
    body::Body,
    extract::{DefaultBodyLimit, Path, Query},
    http::{HeaderMap, StatusCode, header},
    response::{IntoResponse, Response},
    routing::{get, post},
};
use chrono::{DateTime, Utc};
use futures::StreamExt;
use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use tauri::Emitter;
use tokio::io::AsyncWriteExt;

const LIST_LIMIT: usize = 200;
/// The biggest single file the phone may send (8 GiB: videos and archives, not disk images).
pub const MAX_UPLOAD_BYTES: u64 = 8 * 1024 * 1024 * 1024;
/// An upload never takes the drive below this much free space.
pub const KEEP_FREE_BYTES: u64 = 5 * 1024 * 1024 * 1024;

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/files", get(list).post(upload))
        .route("/files/{name}", get(download))
        .route("/files/{name}/delete", post(delete))
        // Videos and archives are far over axum's 2 MB default. The real cap is checked while
        // the upload streams (`room_for`), since a streamed body is not limited by this layer.
        .layer(DefaultBodyLimit::max(MAX_UPLOAD_BYTES as usize))
}

/// What a person reads when a file step fails. The detail goes to the log, never to the phone.
pub fn plain_io_error(what: &str, e: &std::io::Error) -> ApiError {
    tracing::warn!("shared files: {what}: {e}");
    use std::io::ErrorKind::{NotFound, PermissionDenied, StorageFull};
    let (code, text) = match e.kind() {
        StorageFull => (
            StatusCode::INSUFFICIENT_STORAGE,
            "The PC has no room left for this file.",
        ),
        PermissionDenied => (
            StatusCode::FORBIDDEN,
            "Kynthos is not allowed to use the shared folder on the PC.",
        ),
        NotFound => (
            StatusCode::NOT_FOUND,
            "The shared folder or the file could not be found on the PC.",
        ),
        _ => (
            StatusCode::INTERNAL_SERVER_ERROR,
            "The PC could not use the shared folder. Check that the drive is connected and has room.",
        ),
    };
    ApiError(code, text.into())
}

fn dir() -> Result<PathBuf, ApiError> {
    let d = shared_dir();
    std::fs::create_dir_all(&d).map_err(|e| plain_io_error("create the folder", &e))?;
    Ok(d)
}

/// How many bytes an upload may write: the announced size (when the phone says it) must fit under
/// the cap and leave `KEEP_FREE_BYTES` free; without an announced size, the room that is left is
/// the limit while the file streams.
pub fn room_for(announced: Option<u64>, free_bytes: u64) -> Result<u64, ApiError> {
    let room = free_bytes
        .saturating_sub(KEEP_FREE_BYTES)
        .min(MAX_UPLOAD_BYTES);
    if let Some(size) = announced {
        if size > MAX_UPLOAD_BYTES {
            return Err(ApiError(
                StatusCode::PAYLOAD_TOO_LARGE,
                "That file is too big to send (the limit is 8 GB).".into(),
            ));
        }
        if size > room {
            return Err(ApiError(
                StatusCode::INSUFFICIENT_STORAGE,
                "The PC does not have enough free space for that file.".into(),
            ));
        }
    }
    Ok(room)
}

fn announced_size(headers: &HeaderMap) -> Option<u64> {
    headers
        .get(header::CONTENT_LENGTH)?
        .to_str()
        .ok()?
        .parse()
        .ok()
}

/// Names Windows keeps for devices, with or without an extension (`CON`, `nul.txt`, `COM1`).
fn is_windows_device(name: &str) -> bool {
    let stem = name.split('.').next().unwrap_or(name).trim_end();
    let stem = stem.to_ascii_uppercase();
    if matches!(
        stem.as_str(),
        "CON" | "PRN" | "AUX" | "NUL" | "CONIN$" | "CONOUT$"
    ) {
        return true;
    }
    let Some(rest) = stem
        .strip_prefix("COM")
        .or_else(|| stem.strip_prefix("LPT"))
    else {
        return false;
    };
    let mut chars = rest.chars();
    matches!(
        (chars.next(), chars.next()),
        (Some('0'..='9' | '\u{b9}' | '\u{b2}' | '\u{b3}'), None)
    )
}

/// A plain file name, or an error: no separators, no "..", nothing hidden,
/// nothing Windows would refuse.
pub fn safe_name(raw: &str) -> Result<String, ApiError> {
    let name = raw.trim().trim_end_matches(['.', ' ']).to_string();
    let bad = name.is_empty()
        || is_windows_device(&name)
        || name.starts_with('.')
        || name.len() > 200
        || name
            .chars()
            .any(|c| r#"<>:"/\|?*"#.contains(c) || c.is_control());
    if bad {
        return Err(ApiError(
            StatusCode::BAD_REQUEST,
            format!("{raw} is not a usable file name"),
        ));
    }
    Ok(name)
}

/// `photo.jpg` -> `photo (2).jpg` when the name is taken.
fn free_name(dir: &std::path::Path, name: &str) -> PathBuf {
    let taken = |p: &PathBuf| p.exists() || part_path(p).exists();
    let first = dir.join(name);
    if !taken(&first) {
        return first;
    }
    let (stem, ext) = match name.rsplit_once('.') {
        Some((s, e)) if !s.is_empty() => (s.to_string(), format!(".{e}")),
        _ => (name.to_string(), String::new()),
    };
    (2..10_000)
        .map(|n| dir.join(format!("{stem} ({n}){ext}")))
        .find(|p| !taken(p))
        .unwrap_or(first)
}

#[derive(Serialize)]
struct Entry {
    name: String,
    size_bytes: u64,
    modified: Option<DateTime<Utc>>,
}

/// Newest first.
async fn list() -> ApiResult<Vec<Entry>> {
    let d = dir()?;
    let mut out: Vec<Entry> = std::fs::read_dir(&d)
        .map_err(|e| plain_io_error("list the folder", &e))?
        .flatten()
        .filter(|e| e.file_type().is_ok_and(|t| t.is_file()))
        .filter_map(|e| {
            let meta = e.metadata().ok()?;
            Some(Entry {
                name: e.file_name().to_string_lossy().into_owned(),
                size_bytes: meta.len(),
                modified: meta.modified().ok().map(DateTime::<Utc>::from),
            })
        })
        .filter(|e| !e.name.ends_with(".part") && !e.name.starts_with('.'))
        .collect();
    out.sort_by_key(|e| std::cmp::Reverse(e.modified));
    out.truncate(LIST_LIMIT);
    Ok(Json(out))
}

#[derive(Deserialize)]
struct UploadQuery {
    name: String,
}

/// The error for a file that grew past `room` while streaming.
fn grew_past(room: u64) -> ApiError {
    if room >= MAX_UPLOAD_BYTES {
        room_for(Some(MAX_UPLOAD_BYTES + 1), room).unwrap_err()
    } else {
        ApiError(
            StatusCode::INSUFFICIENT_STORAGE,
            "The PC ran out of free space for that file.".into(),
        )
    }
}

/// The free space is read again each time this many bytes have been written.
pub const RECHECK_EVERY_BYTES: u64 = 64 * 1024 * 1024;

/// One upload at a time, so concurrent uploads cannot each count the same free space.
static UPLOAD_SLOT: tokio::sync::Semaphore = tokio::sync::Semaphore::const_new(1);

/// Whether `written` crossed a `RECHECK_EVERY_BYTES` boundary since `before`.
pub fn recheck_due(before: u64, written: u64) -> bool {
    before / RECHECK_EVERY_BYTES != written / RECHECK_EVERY_BYTES
}

/// Whether the drive has fallen below the floor an upload must leave free.
pub fn below_floor(free_bytes: u64) -> bool {
    free_bytes < KEEP_FREE_BYTES
}

/// `<name>.part`, the file an upload is written to.
fn part_path(target: &std::path::Path) -> PathBuf {
    target.with_file_name(format!(
        "{}.part",
        target.file_name().unwrap_or_default().to_string_lossy()
    ))
}

/// Tells Windows the file came from another device, so opening a program asks first (the same mark
/// a browser puts on a download). A drive without this feature just does without.
async fn mark_as_received(target: &std::path::Path) {
    let mut mark = target.as_os_str().to_owned();
    mark.push(":Zone.Identifier");
    if let Err(e) = tokio::fs::write(&mark, "[ZoneTransfer]\r\nZoneId=3\r\n").await {
        tracing::info!("shared files: no origin mark: {e}");
    }
}

/// An upload that sends nothing for this long is dropped, so it cannot hold the only slot.
const UPLOAD_IDLE: std::time::Duration = std::time::Duration::from_secs(30);
/// Nor one that only trickles: after the first minute it has to average this many bytes a second.
const UPLOAD_MIN_RATE: u64 = 16 * 1024;
const UPLOAD_GRACE: std::time::Duration = std::time::Duration::from_secs(60);

fn too_slow(written: u64, spent: std::time::Duration) -> bool {
    spent > UPLOAD_GRACE + std::time::Duration::from_secs(written / UPLOAD_MIN_RATE)
}

/// Streams the body into `file`, at most `room` bytes, and stops when the drive (in `dir`) drops
/// under the free-space floor. The caller removes the `.part` on `Err`.
async fn copy_body(
    body: Body,
    mut file: tokio::fs::File,
    room: u64,
    dir: &std::path::Path,
    idle: std::time::Duration,
) -> Result<u64, ApiError> {
    let mut stream = body.into_data_stream();
    let mut written: u64 = 0;
    let started = std::time::Instant::now();
    loop {
        let Ok(next) = tokio::time::timeout(idle, stream.next()).await else {
            return Err(ApiError(
                StatusCode::REQUEST_TIMEOUT,
                "The upload stopped halfway. Try again.".into(),
            ));
        };
        let Some(chunk) = next else { break };
        let chunk = chunk.map_err(|e| {
            tracing::info!("shared files: upload broke off: {e}");
            ApiError(
                StatusCode::BAD_REQUEST,
                "The upload broke off. Try again.".into(),
            )
        })?;
        let before = written;
        written += chunk.len() as u64;
        if written > room {
            return Err(grew_past(room));
        }
        if too_slow(written, started.elapsed()) {
            return Err(ApiError(
                StatusCode::REQUEST_TIMEOUT,
                "The connection is too slow for this file. Try again closer to the router.".into(),
            ));
        }
        if recheck_due(before, written) && fs2::available_space(dir).is_ok_and(below_floor) {
            return Err(grew_past(0));
        }
        file.write_all(&chunk)
            .await
            .map_err(|e| plain_io_error("write the file", &e))?;
    }
    file.flush()
        .await
        .map_err(|e| plain_io_error("finish the file", &e))?;
    Ok(written)
}

/// The request body is the file. Written to `<name>.part`, renamed when complete.
async fn upload(
    state: axum::extract::State<Shared>,
    Query(q): Query<UploadQuery>,
    headers: HeaderMap,
    body: Body,
) -> ApiResult<serde_json::Value> {
    let name = safe_name(&q.name)?;
    let _slot = UPLOAD_SLOT.try_acquire().map_err(|_| {
        ApiError(
            StatusCode::TOO_MANY_REQUESTS,
            "The PC is already receiving a file. Try again when it is done.".into(),
        )
    })?;
    let d = dir()?;
    let free = fs2::available_space(&d).map_err(|e| plain_io_error("read free space", &e))?;
    let room = room_for(announced_size(&headers), free)?;
    let target = free_name(&d, &name);
    let part = part_path(&target);
    let file = tokio::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&part)
        .await
        .map_err(|e| plain_io_error("create the file", &e))?;
    let written = match copy_body(body, file, room, &d, UPLOAD_IDLE).await {
        Ok(n) => n,
        Err(e) => {
            let _ = tokio::fs::remove_file(&part).await;
            return Err(e);
        }
    };
    tokio::fs::rename(&part, &target)
        .await
        .map_err(|e| plain_io_error("save the file", &e))?;
    mark_as_received(&target).await;
    let saved = target
        .file_name()
        .unwrap_or_default()
        .to_string_lossy()
        .into_owned();
    let _ = state.0.app.emit("files::received", &saved);
    Ok(Json(
        serde_json::json!({ "name": saved, "size_bytes": written }),
    ))
}

async fn download(Path(name): Path<String>) -> Result<Response, ApiError> {
    let name = safe_name(&name)?;
    let path = dir()?.join(&name);
    let file = tokio::fs::File::open(&path).await.map_err(|_| {
        ApiError(
            StatusCode::NOT_FOUND,
            format!("{name} is not in the shared folder"),
        )
    })?;
    let len = file
        .metadata()
        .await
        .map_err(|e| plain_io_error("read the file size", &e))?
        .len();
    let stream = tokio_util::io::ReaderStream::new(file);
    let disposition = format!("attachment; filename=\"{}\"", name.replace('"', "'"));
    Ok((
        [
            (header::CONTENT_TYPE, "application/octet-stream".to_string()),
            (header::CONTENT_LENGTH, len.to_string()),
            (header::CONTENT_DISPOSITION, disposition),
        ],
        Body::from_stream(stream),
    )
        .into_response())
}

async fn delete(Path(name): Path<String>) -> ApiResult<serde_json::Value> {
    let name = safe_name(&name)?;
    let path = dir()?.join(&name);
    tokio::fs::remove_file(&path).await.map_err(|_| {
        ApiError(
            StatusCode::NOT_FOUND,
            format!("{name} is not in the shared folder"),
        )
    })?;
    Ok(Json(serde_json::json!({ "deleted": name })))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_trickle_is_dropped_but_a_slow_real_upload_is_not() {
        let secs = std::time::Duration::from_secs;
        assert!(!too_slow(1, secs(59)));
        assert!(too_slow(100, secs(62)));
        assert!(!too_slow(600 * 1024 * 1024, secs(3600)));
    }

    #[test]
    fn names_windows_keeps_for_devices_are_refused() {
        for bad in [
            "CON",
            "nul.txt",
            "Com1",
            "LPT9.zip",
            "aux .jpg",
            "COM\u{b9}",
            "conin$",
        ] {
            assert!(safe_name(bad).is_err(), "{bad:?} was accepted");
        }
        for ok in [
            "Console.txt",
            "com10.txt",
            "com.txt",
            "nullable.rs",
            "my CON.txt",
        ] {
            assert!(safe_name(ok).is_ok(), "{ok:?} was refused");
        }
    }

    #[tokio::test]
    async fn an_upload_that_goes_quiet_is_dropped() {
        let d = tempfile::tempdir().unwrap();
        let file = tokio::fs::File::create(d.path().join("a.part"))
            .await
            .unwrap();
        let body = Body::from_stream(futures::stream::pending::<Result<Vec<u8>, std::io::Error>>());
        let idle = std::time::Duration::from_millis(20);
        let got = copy_body(body, file, 1000, d.path(), idle).await;
        assert_eq!(got.unwrap_err().0, StatusCode::REQUEST_TIMEOUT);
    }

    #[tokio::test]
    async fn a_received_file_carries_the_download_mark() {
        let d = tempfile::tempdir().unwrap();
        let f = d.path().join("setup.exe");
        std::fs::write(&f, b"x").unwrap();
        mark_as_received(&f).await;
        let mark = std::fs::read_to_string(format!("{}:Zone.Identifier", f.display())).unwrap();
        assert!(mark.contains("ZoneId=3"));
        assert_eq!(std::fs::read(&f).unwrap(), b"x");
    }

    #[test]
    fn only_plain_file_names_are_accepted() {
        assert_eq!(
            safe_name("holiday photo.jpg").ok().as_deref(),
            Some("holiday photo.jpg")
        );
        for bad in [
            "",
            "..",
            "../x.txt",
            r"..\x.txt",
            "a/b.txt",
            r"C:\x.txt",
            ".hidden",
            "con:x",
            "a\u{0}b",
        ] {
            assert!(safe_name(bad).is_err(), "{bad:?} was accepted");
        }
    }

    const GIB: u64 = 1024 * 1024 * 1024;

    #[test]
    fn a_file_that_fits_is_allowed_and_leaves_five_gb_free() {
        assert_eq!(room_for(Some(GIB), 100 * GIB).unwrap(), 8 * GIB);
        assert_eq!(room_for(None, 7 * GIB).unwrap(), 2 * GIB);
        assert!(room_for(Some(2 * GIB), 7 * GIB).is_ok());
        assert!(room_for(Some(2 * GIB + 1), 7 * GIB).is_err());
    }

    #[test]
    fn a_file_over_the_cap_or_over_the_room_is_refused_in_plain_words() {
        let big = room_for(Some(9 * GIB), 100 * GIB).unwrap_err();
        assert_eq!(big.0, StatusCode::PAYLOAD_TOO_LARGE);
        assert!(big.1.contains("too big"));
        let full = room_for(Some(3 * GIB), 6 * GIB).unwrap_err();
        assert_eq!(full.0, StatusCode::INSUFFICIENT_STORAGE);
        assert!(full.1.contains("free space"));
        assert_eq!(room_for(None, 4 * GIB).unwrap(), 0);
    }

    #[test]
    fn a_stream_that_outgrows_its_room_is_refused() {
        assert_eq!(grew_past(MAX_UPLOAD_BYTES).0, StatusCode::PAYLOAD_TOO_LARGE);
        assert_eq!(grew_past(GIB).0, StatusCode::INSUFFICIENT_STORAGE);
    }

    #[test]
    fn file_errors_never_show_raw_os_text() {
        let denied = std::io::Error::from_raw_os_error(5);
        let e = plain_io_error("test", &denied);
        assert_eq!(e.0, StatusCode::FORBIDDEN);
        assert!(!e.1.to_lowercase().contains("os error"));
        let full = plain_io_error(
            "test",
            &std::io::Error::from(std::io::ErrorKind::StorageFull),
        );
        assert_eq!(full.0, StatusCode::INSUFFICIENT_STORAGE);
        let other = plain_io_error(
            "test",
            &std::io::Error::other("raw \\\\?\\C:\\secret detail"),
        );
        assert!(!other.1.contains("secret"));
    }

    #[test]
    fn the_announced_size_comes_from_content_length() {
        let mut h = HeaderMap::new();
        assert_eq!(announced_size(&h), None);
        h.insert(header::CONTENT_LENGTH, "1234".parse().unwrap());
        assert_eq!(announced_size(&h), Some(1234));
        h.insert(header::CONTENT_LENGTH, "nope".parse().unwrap());
        assert_eq!(announced_size(&h), None);
    }

    #[test]
    fn free_space_is_rechecked_every_64_mib() {
        let mib = 1024 * 1024;
        assert!(!recheck_due(0, 63 * mib));
        assert!(recheck_due(63 * mib, 65 * mib));
        assert!(!recheck_due(65 * mib, 100 * mib));
        assert!(recheck_due(100 * mib, 200 * mib));
    }

    #[test]
    fn the_floor_is_five_gib_free() {
        assert!(below_floor(KEEP_FREE_BYTES - 1));
        assert!(!below_floor(KEEP_FREE_BYTES));
    }

    #[test]
    fn a_second_upload_is_refused_while_one_runs() {
        let first = UPLOAD_SLOT.try_acquire().expect("the slot starts free");
        assert!(UPLOAD_SLOT.try_acquire().is_err());
        drop(first);
        assert!(UPLOAD_SLOT.try_acquire().is_ok());
    }

    #[test]
    fn a_leftover_part_file_blocks_its_name_and_create_new_never_clobbers() {
        let dir = std::env::temp_dir().join(format!("kynthos-part-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("a.txt.part"), b"x").unwrap();
        let next = free_name(&dir, "a.txt");
        assert_eq!(next, dir.join("a (2).txt"));
        let part = part_path(&dir.join("a.txt"));
        let again = std::fs::OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&part);
        assert!(again.is_err());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn taken_names_get_a_number() {
        let dir = std::env::temp_dir().join(format!("kynthos-shared-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("a.txt"), b"x").unwrap();
        assert_eq!(free_name(&dir, "a.txt"), dir.join("a (2).txt"));
        assert_eq!(free_name(&dir, "b.txt"), dir.join("b.txt"));
        let _ = std::fs::remove_dir_all(&dir);
    }
}
