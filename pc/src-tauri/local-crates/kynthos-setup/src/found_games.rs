//! The Ready screen's "Your games" step: games Kynthos found on this PC that the streaming host does
//! not run yet. They come from Steam's library (the installed games) and from the folders under the
//! games root that hold one obvious game exe. Only directory listings and file sizes are read
//! here (plus the Steam manifests the existing Steam scan already reads); no file contents.

use crate::SetupError;
use crate::errors::FailCode;
use crate::steam_scan::{self, SteamGame};
use kynthos_apollo::ApolloService;
use kynthos_apollo::exe::{self, ExeChoice};
use kynthos_apollo::host_match::{GameIdentity, rank_matches};
use kynthos_library::commands::rank_game_executables;
use serde::Serialize;
use serde_json::Value;
use specta::{Type, specta};
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use tauri::Manager;
use tracing::warn;

/// The Ready screen shows at most this many games.
pub const MAX_FOUND_GAMES: usize = 24;
/// Never look at more than this many folders under the games root.
const MAX_ROOT_FOLDERS: usize = 400;

/// One game the person can add: its name, its main exe and the folder it lives in.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct FoundGame {
    pub title: String,
    pub exe: String,
    pub folder: String,
}

/// The game in `folder`, when it holds one obvious game exe (never a guess between several).
pub fn candidate_for(title: &str, folder: &Path) -> Option<FoundGame> {
    let ranked = rank_game_executables(folder);
    match exe::choose(title, &ranked) {
        ExeChoice::Clear(exe) => Some(FoundGame {
            title: title.trim().to_string(),
            exe,
            folder: folder.display().to_string(),
        }),
        ExeChoice::Ambiguous(_) | ExeChoice::NotFound => None,
    }
}

/// The folders directly under the games root that hold one obvious game exe.
pub fn root_candidates(root: &Path) -> Vec<FoundGame> {
    let Ok(entries) = std::fs::read_dir(root) else {
        return Vec::new();
    };
    let mut folders: Vec<PathBuf> = entries
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.is_dir())
        .collect();
    folders.sort();
    folders
        .iter()
        .take(MAX_ROOT_FOLDERS)
        .filter_map(|p| candidate_for(&p.file_name()?.to_string_lossy(), p))
        .collect()
}

/// Installed Steam games whose folder holds one obvious game exe.
pub fn steam_candidates(installed: &[(SteamGame, PathBuf)]) -> Vec<FoundGame> {
    installed
        .iter()
        .filter_map(|(game, folder)| candidate_for(&game.name, folder))
        .collect()
}

/// True when some host app already runs this game (same program, same folder or same name).
fn is_on_host(game: &FoundGame, apps: &[Value]) -> bool {
    let identity = GameIdentity {
        title: game.title.clone(),
        exe: Some(game.exe.clone()),
        folder: Some(game.folder.clone()),
    };
    !rank_matches(&identity, apps, &HashSet::new()).is_empty()
}

/// Drops games the host already runs and repeats of one exe, sorts by title and keeps the first 24.
pub fn assemble(candidates: Vec<FoundGame>, host_apps: &[Value]) -> Vec<FoundGame> {
    let mut seen: HashSet<String> = HashSet::new();
    let mut found: Vec<FoundGame> = candidates
        .into_iter()
        .filter(|g| seen.insert(g.exe.to_lowercase()))
        .filter(|g| !is_on_host(g, host_apps))
        .collect();
    found.sort_by_key(|g| g.title.to_lowercase());
    found.truncate(MAX_FOUND_GAMES);
    found
}

/// Steam games first, then the games root folders (blocking: reads directories).
fn gather_candidates() -> Vec<FoundGame> {
    let mut all = steam_candidates(&steam_scan::scan_with_folders());
    all.extend(root_candidates(&kynthos_config::games_root::games_root()));
    all
}

/// Games found on this PC that are not on the streaming host yet, for the Ready screen.
/// Empty when the host cannot be asked (nothing can be added then anyway).
#[tauri::command]
#[specta]
pub async fn setup_found_games(app: tauri::AppHandle) -> Result<Vec<FoundGame>, SetupError> {
    let Some(apollo) = app
        .try_state::<Arc<ApolloService>>()
        .map(|s| s.inner().clone())
    else {
        return Ok(Vec::new());
    };
    let apps = match apollo.host_apps_raw().await {
        Ok(apps) => apps,
        Err(e) => {
            warn!("found games: the host's app list could not be read: {e}");
            return Ok(Vec::new());
        }
    };
    let candidates = tokio::task::spawn_blocking(gather_candidates)
        .await
        .map_err(|e| SetupError::from_code(FailCode::Internal, Some(e.to_string())))?;
    Ok(assemble(candidates, &apps))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const MB: u64 = 1_000_000;

    fn exe_file(dir: &Path, name: &str, size: u64) -> PathBuf {
        std::fs::create_dir_all(dir).unwrap();
        let path = dir.join(name);
        std::fs::File::create(&path).unwrap().set_len(size).unwrap();
        path
    }

    fn game(title: &str, exe: &str) -> FoundGame {
        FoundGame {
            title: title.into(),
            exe: exe.into(),
            folder: Path::new(exe).parent().unwrap().display().to_string(),
        }
    }

    fn host_app(name: &str, exe: &str) -> Value {
        let dir = Path::new(exe).parent().unwrap().display().to_string();
        json!({ "uuid": name, "name": name, "cmd": format!("\"{exe}\""), "working-dir": format!("\"{dir}\"") })
    }

    #[test]
    fn a_folder_with_one_obvious_exe_is_found_and_the_rest_are_skipped() {
        let root = tempfile::tempdir().unwrap();
        let hades = exe_file(&root.path().join("Hades"), "Hades.exe", 50 * MB);
        exe_file(&root.path().join("Mixed"), "One.exe", 100 * MB);
        exe_file(&root.path().join("Mixed"), "Two.exe", 90 * MB);
        std::fs::create_dir_all(root.path().join("Empty")).unwrap();
        exe_file(root.path(), "loose.exe", 60 * MB);
        let found = root_candidates(root.path());
        assert_eq!(found.len(), 1);
        assert_eq!(found[0].title, "Hades");
        assert_eq!(found[0].exe, hades.display().to_string());
        assert_eq!(
            found[0].folder,
            root.path().join("Hades").display().to_string()
        );
    }

    #[test]
    fn a_missing_games_root_gives_nothing() {
        let root = tempfile::tempdir().unwrap();
        assert!(root_candidates(&root.path().join("nope")).is_empty());
    }

    #[test]
    fn steam_games_use_their_own_folder() {
        let lib = tempfile::tempdir().unwrap();
        let folder = lib
            .path()
            .join("steamapps")
            .join("common")
            .join("ELDEN RING");
        let exe = exe_file(&folder.join("Game"), "eldenring.exe", 80 * MB);
        let installed = vec![
            (
                SteamGame {
                    name: "Elden Ring".into(),
                    steam_id: "1245620".into(),
                },
                folder,
            ),
            (
                SteamGame {
                    name: "Not installed".into(),
                    steam_id: "1".into(),
                },
                lib.path().join("steamapps").join("common").join("Gone"),
            ),
        ];
        let found = steam_candidates(&installed);
        assert_eq!(found.len(), 1);
        assert_eq!(found[0].title, "Elden Ring");
        assert_eq!(found[0].exe, exe.display().to_string());
    }

    #[test]
    fn games_the_host_already_runs_are_left_out() {
        let candidates = vec![
            game("Palworld", r"D:\Games\Palworld\Palworld.exe"),
            game("Sekiro", r"D:\Games\Sekiro\sekiro.exe"),
        ];
        let apps = vec![
            host_app("Sekiro", r"D:\Games\Sekiro\sekiro.exe"),
            json!({ "uuid": "d", "name": "Desktop" }),
        ];
        let found = assemble(candidates, &apps);
        assert_eq!(found.len(), 1);
        assert_eq!(found[0].title, "Palworld");
    }

    #[test]
    fn a_game_listed_twice_by_exe_shows_once_and_the_list_is_sorted() {
        let candidates = vec![
            game("Zed", r"D:\Games\Zed\zed.exe"),
            game("Alpha", r"D:\Games\Alpha\alpha.exe"),
            game("Alpha again", r"d:\games\alpha\ALPHA.EXE"),
        ];
        let titles: Vec<String> = assemble(candidates, &[])
            .into_iter()
            .map(|g| g.title)
            .collect();
        assert_eq!(titles, ["Alpha", "Zed"]);
    }

    #[test]
    fn at_most_24_games_are_returned() {
        let candidates: Vec<FoundGame> = (0..40)
            .map(|i| game(&format!("Game {i:02}"), &format!(r"D:\Games\G{i}\g{i}.exe")))
            .collect();
        let found = assemble(candidates, &[]);
        assert_eq!(found.len(), MAX_FOUND_GAMES);
        assert_eq!(found[0].title, "Game 00");
    }

    #[test]
    fn the_command_shape_is_title_exe_folder() {
        let json = serde_json::to_value(game("Hades", r"D:\G\Hades\Hades.exe")).unwrap();
        assert_eq!(
            json,
            json!({ "title": "Hades", "exe": r"D:\G\Hades\Hades.exe", "folder": r"D:\G\Hades" })
        );
    }
}
