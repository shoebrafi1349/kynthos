//! `/kynthos/latest` and `/kynthos/apk`: Kynthos updates itself from this PC. The serving code lives in
//! `kynthos-hub-core` (the hub shares it); this file only says which folder holds the builds.

use crate::Shared;
use crate::routes::{ApiError, ApiResult};
use axum::{Router, extract::Query, response::Response, routing::get};
use std::path::PathBuf;

pub use kynthos_hub_core::updates::{
    AbiQuery, Build, Latest, Manifest, ManifestFile, Variant, pick,
};

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/kynthos/latest", get(latest))
        .route("/kynthos/apk", get(apk))
}

/// Where builds are read from, first match wins: the `KYNTHOS_BUILDS_DIR` environment variable, the
/// first line of `remoteuilds-dir.txt` in the app data folder (a developer's publish folder), or
/// the app's own `kynthos-builds` folder. No folder name is built into the program.
pub fn builds_dir() -> PathBuf {
    let base = directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id());
    let from_file = std::fs::read_to_string(base.join("remote").join("builds-dir.txt")).ok();
    pick_builds_dir(
        std::env::var("KYNTHOS_BUILDS_DIR").ok().as_deref(),
        from_file.as_deref(),
        base.join("kynthos-builds"),
    )
}

/// The folder to use: a non-empty `env` value, else the first non-empty line of `file`, else
/// `default`.
pub fn pick_builds_dir(env: Option<&str>, file: Option<&str>, default: PathBuf) -> PathBuf {
    let chosen = env
        .map(str::trim)
        .filter(|v| !v.is_empty())
        .or_else(|| file.and_then(|f| f.lines().map(str::trim).find(|l| !l.is_empty())));
    chosen.map_or(default, PathBuf::from)
}

async fn latest(Query(q): Query<AbiQuery>) -> ApiResult<Latest> {
    kynthos_hub_core::updates::latest(&builds_dir(), &q)
}

async fn apk(Query(q): Query<AbiQuery>) -> Result<Response, ApiError> {
    kynthos_hub_core::updates::apk(&builds_dir(), &q).await
}

#[cfg(test)]
mod tests {
    use super::*;

    fn default() -> PathBuf {
        PathBuf::from("app-data")
    }

    #[test]
    fn with_nothing_set_the_apps_own_folder_is_used() {
        assert_eq!(pick_builds_dir(None, None, default()), default());
        assert_eq!(
            pick_builds_dir(
                Some("  "),
                Some(
                    "

"
                ),
                default()
            ),
            default()
        );
    }

    #[test]
    fn the_environment_beats_the_config_file_and_the_file_beats_the_default() {
        let file = Some(
            "
  E:/builds 
ignored",
        );
        assert_eq!(
            pick_builds_dir(Some("F:/x"), file, default()),
            PathBuf::from("F:/x")
        );
        assert_eq!(
            pick_builds_dir(None, file, default()),
            PathBuf::from("E:/builds")
        );
    }
}
