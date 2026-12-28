//! `/img?url=&w=`: covers and screenshots for the phone, shrunk to the width
//! it shows them at and cached on this PC. repack's image hosts serve
//! 0.5-2 MB originals; a phone card needs a few dozen KB.

use crate::Shared;
use crate::routes::ApiError;
use axum::{
    Router,
    body::Body,
    extract::Query,
    http::{StatusCode, header},
    response::{IntoResponse, Response},
    routing::get,
};
use image::imageops::FilterType;
use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::io::Cursor;
use std::path::PathBuf;
use std::time::Duration;

/// Widths a device may ask for are clamped to this range (1920: a TV hero at full width).
const MIN_WIDTH: u32 = 64;
const MAX_WIDTH: u32 = 1920;
/// Larger downloads are refused (no cover or screenshot is anywhere near this).
const MAX_SOURCE_BYTES: usize = 20 * 1024 * 1024;
const JPEG_QUALITY: u8 = 82;
const FETCH_TIMEOUT: Duration = Duration::from_secs(20);
/// Cached images never change for a given URL and width.
const CACHE_CONTROL: &str = "private, max-age=2592000, immutable";

/// The browser-like user agent the image fetch always used (moved here from the repack resolver crate).
const BROWSER_USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 \
     (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36 Edg/140.0.0.0";

pub fn routes() -> Router<Shared> {
    Router::new().route("/img", get(image))
}

#[derive(Deserialize)]
struct ImageQuery {
    url: String,
    w: Option<u32>,
}

fn cache_dir() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .cache_dir()
        .join(kynthos_paths::app_id())
        .join("remote-images")
}

/// Only public web images: https, a real host name, nothing local.
fn allowed(url: &reqwest::Url) -> bool {
    if url.scheme() != "https" {
        return false;
    }
    let Some(host) = url.host_str() else {
        return false;
    };
    let host = host
        .trim_start_matches('[')
        .trim_end_matches(']')
        .to_ascii_lowercase();
    // IP literals could point anywhere on the LAN.
    host.parse::<std::net::IpAddr>().is_err()
        && host != "localhost"
        && !host.ends_with(".local")
        && !host.ends_with(".internal")
}

fn cache_key(url: &str, width: u32) -> String {
    // Prefix v2 so old cached JPEGs that lost transparency are ignored.
    let digest = Sha256::digest(format!("v2|{width}|{url}").as_bytes());
    digest.iter().map(|b| format!("{b:02x}")).collect()
}

/// Decodes, shrinks to `width` (never enlarges) and re-encodes as PNG if transparent
/// or JPEG if opaque: small, and every phone decodes it quickly.
fn shrink(bytes: &[u8], width: u32) -> Result<Vec<u8>, String> {
    let img = kynthos_apollo::safe_fetch::decode_limited(bytes)?;
    let has_alpha = img.color().has_alpha();
    let img = if img.width() > width {
        let height = (u64::from(img.height()) * u64::from(width) / u64::from(img.width())).max(1);
        img.resize_exact(width, height as u32, FilterType::Triangle)
    } else {
        img
    };
    let mut out = Cursor::new(Vec::new());
    if has_alpha {
        let encoder = image::codecs::png::PngEncoder::new(&mut out);
        img.to_rgba8()
            .write_with_encoder(encoder)
            .map_err(|e| e.to_string())?;
    } else {
        let encoder = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, JPEG_QUALITY);
        img.to_rgb8()
            .write_with_encoder(encoder)
            .map_err(|e| e.to_string())?;
    }
    Ok(out.into_inner())
}

fn image_response(bytes: Vec<u8>) -> Response {
    let is_png = bytes.starts_with(b"\x89PNG\r\n\x1a\n");
    let content_type = if is_png { "image/png" } else { "image/jpeg" };
    (
        [
            (header::CONTENT_TYPE, content_type),
            (header::CACHE_CONTROL, CACHE_CONTROL),
        ],
        Body::from(bytes),
    )
        .into_response()
}

async fn image(Query(q): Query<ImageQuery>) -> Result<Response, ApiError> {
    serve(&q.url, q.w).await
}

/// Fetches `url` (a public https image), shrinks it to `w` pixels wide and
/// caches the result on this PC. Shared with the art routes.
pub async fn serve(url: &str, w: Option<u32>) -> Result<Response, ApiError> {
    let url = reqwest::Url::parse(url)
        .map_err(|_| ApiError(StatusCode::BAD_REQUEST, "Invalid image URL".into()))?;
    if !allowed(&url) {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Image host not allowed".into(),
        ));
    }
    let width = w.unwrap_or(480).clamp(MIN_WIDTH, MAX_WIDTH);
    let path = cache_dir().join(format!("{}.jpg", cache_key(url.as_str(), width)));
    if let Ok(cached) = tokio::fs::read(&path).await {
        return Ok(image_response(cached));
    }

    let source = kynthos_apollo::safe_fetch::download(
        url.as_str(),
        MAX_SOURCE_BYTES,
        FETCH_TIMEOUT,
        BROWSER_USER_AGENT,
    )
    .await
    .map_err(|e| {
        let status = match e {
            kynthos_apollo::safe_fetch::FetchError::Blocked => StatusCode::FORBIDDEN,
            _ => StatusCode::BAD_GATEWAY,
        };
        ApiError(status, e.to_string())
    })?;

    let small = tokio::task::spawn_blocking(move || shrink(&source, width))
        .await
        .map_err(crate::routes::internal)?
        .map_err(|e| {
            tracing::warn!("Image could not be decoded: {e}");
            ApiError(
                StatusCode::BAD_GATEWAY,
                "The picture could not be read".into(),
            )
        })?;

    cache_write(&path, &small).await;
    Ok(image_response(small))
}

/// Best effort: a failed cache write only costs a re-fetch next time.
async fn cache_write(path: &std::path::Path, bytes: &[u8]) {
    if let Some(dir) = path.parent()
        && tokio::fs::create_dir_all(dir).await.is_ok()
    {
        let tmp = path.with_extension("jpg.new");
        if tokio::fs::write(&tmp, bytes).await.is_ok() {
            let _ = tokio::fs::rename(&tmp, path).await;
        }
    }
}

/// Shrinks a picture already on this PC (a rendered crop) to `w` pixels wide
/// and caches that like `serve`. `id` names the picture and changes with it.
pub async fn serve_file(
    file: &std::path::Path,
    id: &str,
    w: Option<u32>,
) -> Result<Response, ApiError> {
    let width = w.unwrap_or(480).clamp(MIN_WIDTH, MAX_WIDTH);
    let path = cache_dir().join(format!("{}.jpg", cache_key(id, width)));
    if let Ok(cached) = tokio::fs::read(&path).await {
        return Ok(image_response(cached));
    }
    let source = tokio::fs::read(file)
        .await
        .map_err(|e| crate::routes::hidden(StatusCode::INTERNAL_SERVER_ERROR, e))?;
    let small = tokio::task::spawn_blocking(move || shrink(&source, width))
        .await
        .map_err(crate::routes::internal)?
        .map_err(|e| {
            tracing::warn!("Image could not be decoded: {e}");
            ApiError(
                StatusCode::BAD_GATEWAY,
                "The picture could not be read".into(),
            )
        })?;
    cache_write(&path, &small).await;
    Ok(image_response(small))
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{DynamicImage, ImageFormat, RgbImage};

    fn u(s: &str) -> reqwest::Url {
        s.parse().unwrap()
    }

    #[test]
    fn only_public_https_hosts_are_fetched() {
        assert!(allowed(&u("https://i1.imageban.ru/out/2025/cover.jpg")));
        assert!(!allowed(&u("http://i1.imageban.ru/cover.jpg")));
        assert!(!allowed(&u("https://127.0.0.1/x.jpg")));
        assert!(!allowed(&u("https://192.168.1.5:47990/x.jpg")));
        assert!(!allowed(&u("https://localhost/x.jpg")));
        assert!(!allowed(&u("https://[::1]/x.jpg")));
    }

    #[test]
    fn images_shrink_to_the_asked_width_and_never_grow() {
        let mut png = Cursor::new(Vec::new());
        DynamicImage::ImageRgb8(RgbImage::new(1200, 1600))
            .write_to(&mut png, ImageFormat::Png)
            .unwrap();
        let png = png.into_inner();

        let small = image::load_from_memory(&shrink(&png, 300).unwrap()).unwrap();
        assert_eq!((small.width(), small.height()), (300, 400));
        let same = image::load_from_memory(&shrink(&png, 4000).unwrap()).unwrap();
        assert_eq!(same.width(), 1200);
    }

    #[test]
    fn cache_keys_differ_by_width() {
        assert_ne!(
            cache_key("https://a/b.jpg", 300),
            cache_key("https://a/b.jpg", 600)
        );
        assert_eq!(cache_key("https://a/b.jpg", 300).len(), 64);
    }

    #[test]
    fn transparent_image_is_saved_as_png() {
        let mut img = image::RgbaImage::new(100, 100);
        img.put_pixel(50, 50, image::Rgba([0, 0, 0, 0]));
        let mut png = Cursor::new(Vec::new());
        DynamicImage::ImageRgba8(img)
            .write_to(&mut png, ImageFormat::Png)
            .unwrap();

        let shrunk = shrink(&png.into_inner(), 50).unwrap();
        assert!(shrunk.starts_with(b"\x89PNG\r\n\x1a\n"));
        let decoded = image::load_from_memory(&shrunk).unwrap();
        assert!(decoded.color().has_alpha());
        assert_eq!(decoded.width(), 50);
    }

    #[test]
    fn opaque_image_is_saved_as_jpeg() {
        let img = image::RgbImage::new(100, 100);
        let mut png = Cursor::new(Vec::new());
        DynamicImage::ImageRgb8(img)
            .write_to(&mut png, ImageFormat::Png)
            .unwrap();

        let shrunk = shrink(&png.into_inner(), 50).unwrap();
        assert!(shrunk.starts_with(b"\xFF\xD8"));
        let decoded = image::load_from_memory(&shrunk).unwrap();
        assert!(!decoded.color().has_alpha());
        assert_eq!(decoded.width(), 50);
    }
}
