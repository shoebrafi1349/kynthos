//! Art pictures kept on this PC: a retrying download cache for SteamGridDB
//! pictures, and the images rendered from a crop (see crop.rs).
//!
//! The webview used to load SteamGridDB's CDN directly; one stalled transfer
//! left a broken picture (the Genshin Impact poster). Now the app fetches each
//! picture once, with retries, and every screen reads the local copy.

use crate::covers::ArtShape;
use crate::crop::{ArtCrop, render};
use crate::error::ApolloError;
use std::path::{Path, PathBuf};
use std::time::Duration;
use tracing::warn;

type Result<T> = std::result::Result<T, ApolloError>;

const ATTEMPTS: u32 = 3;
const FETCH_TIMEOUT: Duration = Duration::from_secs(40);
const RETRY_PAUSE: Duration = Duration::from_millis(700);
/// No art picture is anywhere near this large.
const MAX_BYTES: usize = 20 * 1024 * 1024;
const USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 \
     (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36";

fn root() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .data_local_dir()
        .join(kynthos_paths::app_id())
}

/// FNV-1a of a string, as 16 hex digits: a stable file name for a URL.
fn fnv(text: &str) -> String {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for b in text.bytes() {
        h ^= u64::from(b);
        h = h.wrapping_mul(0x0100_0000_01b3);
    }
    format!("{h:016x}")
}

/// Only public https pictures: no IP literals, nothing local.
pub fn is_public_https(url: &str) -> bool {
    let Ok(url) = reqwest::Url::parse(url) else {
        return false;
    };
    let Some(host) = url.host_str() else {
        return false;
    };
    let host = host.to_ascii_lowercase();
    url.scheme() == "https"
        && host.parse::<std::net::IpAddr>().is_err()
        && !host.starts_with('[')
        && host != "localhost"
        && !host.ends_with(".local")
        && !host.ends_with(".internal")
}

/// Crops are only made from SteamGridDB pictures, which is all the picker offers.
pub fn is_steamgriddb(url: &str) -> bool {
    reqwest::Url::parse(url)
        .ok()
        .and_then(|u| u.host_str().map(str::to_ascii_lowercase))
        .is_some_and(|h| h == "steamgriddb.com" || h.ends_with(".steamgriddb.com"))
        && is_public_https(url)
}

fn extension(bytes: &[u8]) -> Option<&'static str> {
    match image::guess_format(bytes).ok()? {
        image::ImageFormat::Png => Some("png"),
        image::ImageFormat::Jpeg => Some("jpg"),
        image::ImageFormat::WebP => Some("webp"),
        _ => None,
    }
}

async fn fetch_once(url: &str) -> Result<Vec<u8>> {
    crate::safe_fetch::download(url, MAX_BYTES, FETCH_TIMEOUT, USER_AGENT)
        .await
        .map_err(|e| ApolloError::Other(e.to_string()))
}

async fn fetch(url: &str) -> Result<Vec<u8>> {
    let mut last = ApolloError::Other("No attempt made".into());
    for attempt in 1..=ATTEMPTS {
        match fetch_once(url).await {
            Ok(bytes) => return Ok(bytes),
            Err(e) => {
                warn!("Picture download {attempt}/{ATTEMPTS} failed for {url}: {e}");
                last = e;
                tokio::time::sleep(RETRY_PAUSE).await;
            }
        }
    }
    Err(last)
}

/// Writes next to the target first, so a failed write never leaves half a file.
async fn write_file(path: &Path, bytes: &[u8]) -> Result<()> {
    if let Some(dir) = path.parent() {
        tokio::fs::create_dir_all(dir).await?;
    }
    let tmp = path.with_extension("part");
    tokio::fs::write(&tmp, bytes).await?;
    tokio::fs::rename(&tmp, path).await?;
    Ok(())
}

async fn existing(stem: &Path, extensions: &[&str]) -> Option<PathBuf> {
    for ext in extensions {
        let path = stem.with_extension(ext);
        if tokio::fs::try_exists(&path).await.unwrap_or(false) {
            return Some(path);
        }
    }
    None
}

/// The picture at `url` as a file on this PC, downloaded once.
pub async fn local_copy(url: &str) -> Result<PathBuf> {
    if !is_public_https(url) {
        return Err(ApolloError::Other(
            "Art must be a public https picture".into(),
        ));
    }
    let stem = root().join("art-cache").join(fnv(url));
    if let Some(found) = existing(&stem, &["png", "jpg", "webp"]).await {
        return Ok(found);
    }
    let bytes = fetch(url).await?;
    let ext = extension(&bytes)
        .ok_or_else(|| ApolloError::Image("Not a PNG, JPEG or WebP picture".into()))?;
    let path = stem.with_extension(ext);
    write_file(&path, &bytes).await?;
    Ok(path)
}

/// The image made from `crop` for `shape`, rendered once and kept. The file
/// name carries the crop, so a changed crop is a new file (and a new ETag).
pub async fn cropped_file(crop: &ArtCrop, shape: ArtShape) -> Result<PathBuf> {
    if !is_steamgriddb(&crop.url) {
        return Err(ApolloError::Other(
            "Crops are made from game pictures only".into(),
        ));
    }
    let path = root().join("art-crops").join(format!(
        "{}-{}.png",
        shape.name(),
        crate::crop::crop_id(crop)
    ));
    if tokio::fs::try_exists(&path).await.unwrap_or(false) {
        return Ok(path);
    }
    let source = tokio::fs::read(local_copy(&crop.url).await?).await?;
    let job = crop.clone();
    let png = tokio::task::spawn_blocking(move || render(&source, &job, shape))
        .await
        .map_err(|e| ApolloError::Other(e.to_string()))??;
    write_file(&path, &png).await?;
    Ok(path)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_public_https_pictures_are_fetched() {
        assert!(is_public_https("https://cdn2.steamgriddb.com/grid/a.png"));
        assert!(!is_public_https("http://cdn2.steamgriddb.com/grid/a.png"));
        assert!(!is_public_https("https://127.0.0.1/a.png"));
        assert!(!is_public_https("https://192.168.1.5:47990/a.png"));
        assert!(!is_public_https("https://localhost/a.png"));
        assert!(!is_public_https("https://[::1]/a.png"));
        assert!(!is_public_https("not a url"));
    }

    #[test]
    fn crops_come_from_steamgriddb_only() {
        assert!(is_steamgriddb("https://cdn2.steamgriddb.com/grid/a.png"));
        assert!(is_steamgriddb("https://steamgriddb.com/a.png"));
        assert!(!is_steamgriddb("https://evilsteamgriddb.com/a.png"));
        assert!(!is_steamgriddb("https://example.com/steamgriddb.com/a.png"));
    }

    #[test]
    fn file_names_are_stable_per_url() {
        assert_eq!(fnv("a"), fnv("a"));
        assert_ne!(fnv("a"), fnv("b"));
        assert_eq!(fnv("a").len(), 16);
    }

    #[test]
    fn extension_follows_the_picture_not_the_url() {
        assert_eq!(extension(b"\x89PNG\r\n\x1a\n rest"), Some("png"));
        assert_eq!(extension(b"\xFF\xD8\xFF\xE0 rest"), Some("jpg"));
        assert_eq!(extension(b"<html>not a picture</html>"), None);
    }
}
