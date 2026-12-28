//! Serving the Kynthos app's own updates from a builds folder: `/kynthos/latest` and `/kynthos/apk`.
//! Builds are published by `tools/publish-kynthos.ps1`, which writes one APK per CPU type plus
//! `kynthos-latest.json` into the builds folder. The PC app and the hub each pass their folder.

use crate::error::{ApiError, ApiResult};
use axum::{
    Json,
    body::Body,
    http::{StatusCode, header},
    response::{IntoResponse, Response},
};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::path::Path;

/// Which app a request is for. Parsed from a closed set, never used as a path.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Variant {
    Phone,
    Tv,
}

impl Variant {
    /// Missing means phone (old clients); anything but `phone` or `tv` is rejected.
    pub fn parse(raw: Option<&str>) -> Option<Self> {
        match raw {
            None | Some("phone") => Some(Self::Phone),
            Some("tv") => Some(Self::Tv),
            Some(_) => None,
        }
    }

    fn key(self) -> &'static str {
        match self {
            Self::Phone => "phone",
            Self::Tv => "tv",
        }
    }
}

/// One variant's published build.
#[derive(Debug, Clone, Default, Deserialize)]
pub struct Build {
    #[serde(default)]
    pub version_code: u64,
    #[serde(default)]
    pub version_name: String,
    #[serde(default)]
    pub notes: String,
    #[serde(default)]
    pub files: HashMap<String, ManifestFile>,
}

/// `kynthos-latest.json`. The top-level fields are the old flat (phone) shape.
#[derive(Debug, Deserialize)]
pub struct Manifest {
    #[serde(flatten)]
    pub flat: Build,
    #[serde(default)]
    pub variants: HashMap<String, Build>,
}

impl Manifest {
    /// The build for `variant`. Phone falls back to the flat shape; notes fall back to the
    /// top-level notes (the publish script writes them once).
    pub fn build(&self, variant: Variant) -> Option<Build> {
        let mut b = match self.variants.get(variant.key()) {
            Some(b) => b.clone(),
            None if variant == Variant::Phone && !self.flat.files.is_empty() => self.flat.clone(),
            None => return None,
        };
        if b.notes.is_empty() {
            b.notes.clone_from(&self.flat.notes);
        }
        Some(b)
    }
}

#[derive(Debug, Clone, Deserialize)]
pub struct ManifestFile {
    pub file: String,
    pub size_bytes: u64,
    /// SHA-256 of the file (lowercase hex), when the publish script wrote one.
    #[serde(default)]
    pub sha256: Option<String>,
}
fn manifest(dir: &Path) -> Result<Manifest, ApiError> {
    let path = dir.join("kynthos-latest.json");
    let bytes = std::fs::read(&path).map_err(|_| {
        ApiError(
            StatusCode::NOT_FOUND,
            "No Kynthos build has been published".into(),
        )
    })?;
    serde_json::from_slice(&bytes).map_err(|e| {
        tracing::warn!("kynthos-latest.json is not readable: {e}");
        ApiError(
            StatusCode::INTERNAL_SERVER_ERROR,
            "The published build list is not readable".into(),
        )
    })
}

/// The build for `abi`; 64-bit ARM phones can also run the 32-bit build.
pub fn pick<'a>(b: &'a Build, abi: &str) -> Option<&'a ManifestFile> {
    b.files.get(abi).or_else(|| {
        (abi == "arm64-v8a")
            .then(|| b.files.get("armeabi-v7a"))
            .flatten()
    })
}

#[derive(Deserialize)]
pub struct AbiQuery {
    pub abi: String,
    pub variant: Option<String>,
}

#[derive(Serialize)]
pub struct Latest {
    version_code: u64,
    version_name: String,
    size_bytes: u64,
    /// SHA-256 of the APK (lowercase hex); the app checks the download against it.
    #[serde(skip_serializing_if = "Option::is_none")]
    sha256: Option<String>,
    notes: String,
}

/// A manifest file name is one plain name, never a path.
fn plain_name(name: &str) -> bool {
    !name.is_empty()
        && !name.contains(['/', '\\', ':'])
        && !name.contains("..")
        && !name.starts_with('.')
}

type HashKey = (std::path::PathBuf, u64, u128);

/// Hashes already worked out, by file, size and modification time, so a build is read once.
static HASHES: std::sync::LazyLock<std::sync::Mutex<HashMap<HashKey, String>>> =
    std::sync::LazyLock::new(|| std::sync::Mutex::new(HashMap::new()));

/// SHA-256 of `path` in lowercase hex (read in pieces), or `None` when it cannot be read.
pub fn file_sha256(path: &Path) -> Option<String> {
    use sha2::{Digest, Sha256};
    use std::io::Read;
    let meta = std::fs::metadata(path).ok()?;
    let stamp = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map_or(0, |d| d.as_nanos());
    let key = (path.to_path_buf(), meta.len(), stamp);
    if let Some(found) = HASHES.lock().ok()?.get(&key) {
        return Some(found.clone());
    }
    let mut file = std::fs::File::open(path).ok()?;
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; 64 * 1024];
    loop {
        let n = file.read(&mut buf).ok()?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    let hex: String = hasher
        .finalize()
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect();
    HASHES.lock().ok()?.insert(key, hex.clone());
    Some(hex)
}

/// The SHA-256 to give for `file`: the one the manifest carries, else the file's own.
fn sha_for(dir: &Path, file: &ManifestFile) -> Option<String> {
    let listed = file
        .sha256
        .as_deref()
        .map(str::to_ascii_lowercase)
        .filter(|h| h.len() == 64 && h.bytes().all(|b| b.is_ascii_hexdigit()));
    if listed.is_some() {
        return listed;
    }
    plain_name(&file.file)
        .then(|| file_sha256(&dir.join(&file.file)))
        .flatten()
}

/// Resolve the requested variant and ABI to a build and its file.
fn resolve(dir: &Path, q: &AbiQuery) -> Result<(Build, ManifestFile), ApiError> {
    let variant = Variant::parse(q.variant.as_deref()).ok_or_else(|| {
        ApiError(
            StatusCode::BAD_REQUEST,
            "variant must be phone or tv".into(),
        )
    })?;
    let not_found = || {
        ApiError(
            StatusCode::NOT_FOUND,
            format!("No Kynthos {} build for {}", variant.key(), q.abi),
        )
    };
    let build = manifest(dir)?.build(variant).ok_or_else(not_found)?;
    let file = pick(&build, &q.abi).cloned().ok_or_else(not_found)?;
    Ok((build, file))
}

pub fn latest(dir: &Path, q: &AbiQuery) -> ApiResult<Latest> {
    let (b, file) = resolve(dir, q)?;
    Ok(Json(Latest {
        version_code: b.version_code,
        version_name: b.version_name,
        size_bytes: file.size_bytes,
        sha256: sha_for(dir, &file),
        notes: b.notes,
    }))
}

pub async fn apk(dir: &Path, q: &AbiQuery) -> Result<Response, ApiError> {
    let (_, file) = resolve(dir, q)?; // Only a plain file name from the manifest, never a path.
    if !plain_name(&file.file) {
        return Err(ApiError(
            StatusCode::BAD_REQUEST,
            "Bad file name in manifest".into(),
        ));
    }
    let not_there = |e: std::io::Error| {
        tracing::warn!("Build file {} is not readable: {e}", file.file);
        ApiError(StatusCode::NOT_FOUND, "That build is not available".into())
    };
    let opened = tokio::fs::File::open(dir.join(&file.file))
        .await
        .map_err(not_there)?;
    let length = opened.metadata().await.map_err(not_there)?.len();
    let sha = sha_for(dir, &file);
    let mut res = (
        [
            (
                header::CONTENT_TYPE,
                "application/vnd.android.package-archive",
            ),
            (
                header::CONTENT_DISPOSITION,
                "attachment; filename=\"Kynthos.apk\"",
            ),
            (header::CONTENT_LENGTH, length.to_string().as_str()),
        ],
        Body::from_stream(tokio_util::io::ReaderStream::new(opened)),
    )
        .into_response();
    if let Some(Ok(v)) = sha.map(|h| header::HeaderValue::from_str(&h)) {
        res.headers_mut().insert("x-kynthos-sha256", v);
    }
    Ok(res)
}

#[cfg(test)]
mod tests {
    use super::*;

    const NEW_SHAPE: &str = r#"{"version_code":2,"version_name":"p","notes":"n","files":{"arm64-v8a":{"file":"Kynthos-arm64-v8a.apk","size_bytes":1}},
      "variants":{"phone":{"version_code":2,"version_name":"p","files":{"arm64-v8a":{"file":"Kynthos-phone-arm64-v8a.apk","size_bytes":1}}},
                  "tv":{"version_code":3,"version_name":"t","notes":"tvn","files":{"armeabi-v7a":{"file":"Kynthos-tv-armeabi-v7a.apk","size_bytes":9}}}}}"#;

    const OLD_FLAT: &str = r#"{"version_code":5700628,"version_name":"20.2.6-kynthos.261001.1558","notes":"x","published":"2026-10-01 15:59","files":{"arm64-v8a":{"size_bytes":41482724,"file":"Kynthos-arm64-v8a.apk"}}}"#;

    fn parse(json: &str) -> Manifest {
        serde_json::from_str(json).unwrap()
    }

    #[test]
    fn a_manifest_sha256_is_read_and_is_optional() {
        let hash = "a".repeat(64);
        let json = format!(
            r#"{{"files":{{"arm64-v8a":{{"file":"x.apk","size_bytes":1,"sha256":"{hash}"}}}}}}"#
        );
        let b = parse(&json).build(Variant::Phone).unwrap();
        assert_eq!(
            pick(&b, "arm64-v8a").unwrap().sha256.as_deref(),
            Some(hash.as_str())
        );
        let none = parse(NEW_SHAPE).build(Variant::Phone).unwrap();
        assert!(pick(&none, "arm64-v8a").unwrap().sha256.is_none());
    }

    #[test]
    fn only_plain_file_names_are_served() {
        for ok in ["Kynthos-phone-arm64-v8a.apk", "a.apk"] {
            assert!(plain_name(ok), "{ok}");
        }
        for bad in [
            "", "..", "../x.apk", "a/b.apk", "a\\b.apk", "C:x.apk", ".hidden", "a..b",
        ] {
            assert!(!plain_name(bad), "{bad}");
        }
    }

    fn temp_dir(name: &str) -> std::path::PathBuf {
        let d = std::env::temp_dir().join(format!("kynthos-updates-{name}-{}", std::process::id()));
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn a_file_is_hashed_and_a_changed_file_gets_a_new_hash() {
        let dir = temp_dir("hash");
        let f = dir.join("a.apk");
        std::fs::write(&f, b"abc").unwrap();
        assert_eq!(
            file_sha256(&f).as_deref(),
            Some("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        );
        std::fs::write(&f, b"abcd").unwrap();
        assert_ne!(
            file_sha256(&f).as_deref(),
            Some("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        );
        assert_eq!(file_sha256(&dir.join("missing.apk")), None);
    }

    #[tokio::test]
    async fn the_apk_is_streamed_with_its_hash_and_a_missing_one_gives_a_plain_error() {
        use http_body_util::BodyExt;
        let dir = temp_dir("serve");
        std::fs::write(dir.join("Kynthos-arm64-v8a.apk"), b"abc").unwrap();
        std::fs::write(
            dir.join("kynthos-latest.json"),
            r#"{"files":{"arm64-v8a":{"file":"Kynthos-arm64-v8a.apk","size_bytes":3},"x86_64":{"file":"gone.apk","size_bytes":3}}}"#,
        )
        .unwrap();
        let q = AbiQuery {
            abi: "arm64-v8a".into(),
            variant: None,
        };
        let res = apk(&dir, &q).await.unwrap();
        let sent = res.headers().get("x-kynthos-sha256").unwrap();
        assert_eq!(
            sent.to_str().unwrap(),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        assert_eq!(res.headers().get(header::CONTENT_LENGTH).unwrap(), "3");
        let body = res.into_body().collect().await.unwrap().to_bytes();
        assert_eq!(&body[..], b"abc");

        let missing = AbiQuery {
            abi: "x86_64".into(),
            variant: None,
        };
        let err = apk(&dir, &missing).await.unwrap_err();
        assert_eq!(err.0, StatusCode::NOT_FOUND);
        assert!(!err.1.contains(&dir.display().to_string()), "{}", err.1);
        let Json(info) = latest(&dir, &q).unwrap();
        assert_eq!(info.sha256.as_deref().map(str::len), Some(64));
    }

    #[test]
    fn phone_variant_reads_its_own_files() {
        let b = parse(NEW_SHAPE).build(Variant::Phone).unwrap();
        assert_eq!(
            pick(&b, "arm64-v8a").unwrap().file,
            "Kynthos-phone-arm64-v8a.apk"
        );
        assert_eq!(b.notes, "n");
    }

    #[test]
    fn tv_variant_reads_its_own_files() {
        let b = parse(NEW_SHAPE).build(Variant::Tv).unwrap();
        assert_eq!(b.version_code, 3);
        assert_eq!(b.notes, "tvn");
        assert_eq!(
            pick(&b, "armeabi-v7a").unwrap().file,
            "Kynthos-tv-armeabi-v7a.apk"
        );
        assert!(pick(&b, "x86_64").is_none());
    }

    #[test]
    fn missing_variant_means_phone() {
        assert_eq!(Variant::parse(None), Some(Variant::Phone));
        assert_eq!(Variant::parse(Some("phone")), Some(Variant::Phone));
        assert_eq!(Variant::parse(Some("tv")), Some(Variant::Tv));
    }

    #[test]
    fn bad_variant_is_rejected() {
        for bad in ["", "TV", "../phone", "tv/", "watch", "phone "] {
            assert_eq!(Variant::parse(Some(bad)), None, "{bad:?}");
        }
    }

    #[test]
    fn old_flat_file_still_serves_phone_only() {
        let m = parse(OLD_FLAT);
        let b = m.build(Variant::Phone).unwrap();
        assert_eq!(b.version_code, 5_700_628);
        assert_eq!(pick(&b, "arm64-v8a").unwrap().size_bytes, 41_482_724);
        assert!(m.build(Variant::Tv).is_none());
    }

    #[test]
    fn a_64_bit_phone_falls_back_to_the_32_bit_build() {
        let b = parse(NEW_SHAPE).build(Variant::Tv).unwrap();
        assert_eq!(
            pick(&b, "arm64-v8a").unwrap().file,
            "Kynthos-tv-armeabi-v7a.apk"
        );
    }
}
