use std::{
    fs::{self},
    path::{Path, PathBuf},
};

use directories::BaseDirs;
use specta::specta;
use tracing::{error, info};

use crate::{
    core_commands::{
        get_collection_list_path, get_downloaded_games_path, get_games_to_download_path,
    },
    legacy::{LegacyDownloadedGame, convert_legacy_downloads},
    structs::{DownloadedGame, ExecutableInfo, Game, GameCollection},
};

/// Common executable names to exclude (installers, uninstallers, tools, etc.)
const EXCLUDED_EXE_NAMES: &[&str] = &[
    "unins",
    "uninst",
    "setup",
    "install",
    "update",
    "patch",
    "config",
    "launcher",
    "crash",
    "report",
    "vc_redist",
    "dxsetup",
    "dotnet",
    "redis",
    "7z",
    "winrar",
    "rar",
    "zip",
    "directx",
    "physx",
    "vcredist",
    "oalinst",
    "dxwebsetup",
    "unitycrash",
    "ue4prereq",
];

#[tauri::command]
#[specta]
pub async fn get_games_to_download() -> Vec<Game> {
    let path = get_games_to_download_path();

    let file_content = fs::read_to_string(&path)
        .map_err(|err| {
            error!("Error reading the file at {:?}: {:#?}", path, err);
        })
        .unwrap_or("{}".to_string());

    serde_json::from_str::<Vec<Game>>(&file_content).unwrap_or_default()
}

#[tauri::command]
#[specta]
pub async fn get_downloaded_games() -> Vec<DownloadedGame> {
    let path = get_downloaded_games_path();

    let file_content = match fs::read_to_string(&path) {
        Ok(content) => content,
        Err(err) => {
            error!("Error reading the file at {:?}: {:#?}", path, err);
            return vec![];
        }
    };

    // Try modern format first
    if let Ok(games) = serde_json::from_str::<Vec<DownloadedGame>>(&file_content) {
        return games;
    }

    // Fallback to legacy
    if let Ok(legacy_games) = serde_json::from_str::<Vec<LegacyDownloadedGame>>(&file_content) {
        return convert_legacy_downloads(legacy_games);
    }

    error!("Failed to parse downloaded games in any known format");
    vec![]
}

#[tauri::command]
#[specta]
pub async fn get_collection_list() -> Vec<GameCollection> {
    let path = get_collection_list_path();

    let mut collections = Vec::new();

    let entries = match fs::read_dir(&path) {
        Ok(entries) => entries,
        Err(err) => {
            error!("Error reading collection folder: {:?}", err);
            return vec![];
        }
    };

    for entry in entries.flatten() {
        let path: PathBuf = entry.path();
        if path.extension().and_then(|e| e.to_str()) == Some("json") {
            let file_name = path
                .file_stem()
                .and_then(|n| n.to_str())
                .unwrap_or("Unnamed")
                .to_string();

            match fs::read_to_string(&path) {
                Ok(content) => match serde_json::from_str::<Vec<Game>>(&content) {
                    Ok(games_list) => collections.push(GameCollection {
                        name: file_name,
                        games_list,
                    }),
                    Err(err) => {
                        error!("Failed to parse {}: {:?}", file_name, err);
                        _ = std::fs::write(&path, "[]");
                    }
                },
                Err(err) => {
                    error!("Failed to read file {}: {:?}", file_name, err);
                }
            }
        }
    }

    collections
}

/// Reject entries that would show up as empty cards in the Library: a title is
/// required, and so is something to identify the game by (page link or executable).
fn validate_new_game(game: &DownloadedGame) -> Result<(), String> {
    if game.title.trim().is_empty() {
        return Err("The game has no title, so it was not added to the Library".into());
    }
    if game.href.trim().is_empty() && game.executable_info.executable_path.trim().is_empty() {
        return Err(
            "The game has neither a page link nor an executable, so it was not added".into(),
        );
    }
    Ok(())
}

/// The list with `game` added, or an error when a game with that title is already in it.
fn append_unique_game(
    mut games: Vec<DownloadedGame>,
    game: DownloadedGame,
) -> Result<Vec<DownloadedGame>, String> {
    if games.iter().any(|g| g.title == game.title) {
        return Err("Game already exists in downloaded list".into());
    }
    games.push(game);
    Ok(games)
}

#[tauri::command]
#[specta]
pub async fn add_downloaded_game(game: DownloadedGame) -> Result<(), String> {
    validate_new_game(&game)?;

    let path = get_downloaded_games_path();

    let games = append_unique_game(get_downloaded_games().await, game)?;

    std::fs::write(&path, serde_json::to_string_pretty(&games).unwrap())
        .map_err(|e| e.to_string())?;

    Ok(())
}

/// One downloaded game by its page link (used by the update checks).
pub async fn get_downloaded_game(game_href: String) -> Result<Option<DownloadedGame>, String> {
    let games = get_downloaded_games().await;

    let res_game = games.iter().find(|g| g.href == game_href);
    if let Some(game) = res_game {
        Ok(Some(game.clone()))
    } else {
        Ok(None)
    }
}

/// Title of a raw library entry, current or legacy format. Missing means "".
fn raw_entry_title(entry: &serde_json::Value) -> &str {
    entry
        .get("title")
        .or_else(|| entry.get("torrentExternInfo").and_then(|t| t.get("title")))
        .and_then(|t| t.as_str())
        .unwrap_or("")
}

/// Drop the entries called `title` from the raw library JSON. Works on the raw
/// values so legacy or half-broken entries do not stop the removal. An empty
/// title removes the blank entries (they have no other name to address them by).
/// Returns the new JSON, or `None` when nothing matched.
fn remove_entries_by_title(raw: &str, title: &str) -> Result<Option<String>, String> {
    let wanted = title.trim();
    remove_entries_where(raw, |e| raw_entry_title(e).trim() == wanted)
}

/// Drop the entries whose `href` is `href` (the game key). A blank `href`
/// never matches, so entries without a link are not swept away.
fn remove_entries_by_href(raw: &str, href: &str) -> Result<Option<String>, String> {
    let wanted = normalise_href(href);
    remove_entries_where(raw, |e| {
        !wanted.is_empty()
            && e.get("href")
                .and_then(|h| h.as_str())
                .is_some_and(|h| normalise_href(h) == wanted)
    })
}

/// A link as compared between library entries: no surrounding spaces, no `http://` or
/// `https://` (either case), no trailing slash.
fn normalise_href(href: &str) -> String {
    let h = href.trim();
    let rest = ["https://", "http://"]
        .iter()
        .find(|s| h.len() >= s.len() && h[..s.len()].eq_ignore_ascii_case(s))
        .map_or(h, |s| &h[s.len()..]);
    rest.trim_end_matches('/').to_string()
}

/// Writes `content` to a `.new` sibling, then renames it over `path`, so a failed write never
/// leaves a half-written library list.
fn write_replacing(path: &std::path::Path, content: &str) -> std::io::Result<()> {
    let tmp = path.with_extension("json.new");
    fs::write(&tmp, content)?;
    fs::rename(&tmp, path).inspect_err(|_| {
        let _ = fs::remove_file(&tmp);
    })
}

fn remove_entries_where(
    raw: &str,
    should_remove: impl Fn(&serde_json::Value) -> bool,
) -> Result<Option<String>, String> {
    let mut entries: Vec<serde_json::Value> =
        serde_json::from_str(raw).map_err(|e| format!("The Library file is unreadable: {e}"))?;
    let original_len = entries.len();
    entries.retain(|e| !should_remove(e));
    if entries.len() == original_len {
        return Ok(None);
    }
    serde_json::to_string_pretty(&entries)
        .map(Some)
        .map_err(|e| e.to_string())
}

/// Removes a game from Kynthos's downloaded list by its href (the game key), the
/// one name library entries are reliably stored under (titles there are the
/// full repack titles, not the cleaned link title). Logs a warning when
/// nothing was removed; never fails the caller's uninstall.
pub async fn remove_downloaded_game_by_href(href: &str) -> bool {
    let path = get_downloaded_games_path();
    let raw = match fs::read_to_string(&path) {
        Ok(raw) => raw,
        Err(e) => {
            tracing::warn!("Library list not read, {href} stays in it: {e}");
            return false;
        }
    };
    match remove_entries_by_href(&raw, href) {
        Ok(Some(updated)) => match write_replacing(&path, &updated) {
            Ok(()) => true,
            Err(e) => {
                tracing::warn!("Library list not written, {href} stays in it: {e}");
                false
            }
        },
        Ok(None) => {
            tracing::warn!("No library entry with href {href} to remove after uninstall");
            false
        }
        Err(e) => {
            tracing::warn!("Library list unreadable, {href} stays in it: {e}");
            false
        }
    }
}

#[tauri::command]
#[specta]
pub async fn remove_downloaded_game(game_title: String) -> Result<(), String> {
    let path = get_downloaded_games_path();

    let file_content = fs::read_to_string(&path).map_err(|e| e.to_string())?;
    let Some(updated) = remove_entries_by_title(&file_content, &game_title)? else {
        return Err("Game not found in downloaded list".into());
    };

    fs::write(&path, updated).map_err(|e| e.to_string())?;

    Ok(())
}

#[tauri::command]
#[specta]
pub async fn remove_game_to_download(game_title: String) -> Result<(), String> {
    let path = get_games_to_download_path();

    let file_content = fs::read_to_string(&path).map_err(|e| e.to_string())?;
    let mut games: Vec<Game> = serde_json::from_str(&file_content)
        .inspect_err(|_| {
            _ = std::fs::write(&path, "[]");
        })
        .unwrap_or_default();
    let original_len = games.len();
    games.retain(|game| game.title != game_title);

    if games.len() == original_len {
        return Err("Game not found in games_to_download".into());
    }

    fs::write(&path, serde_json::to_string_pretty(&games).unwrap()).map_err(|e| e.to_string())?;

    Ok(())
}

#[tauri::command]
#[specta]
pub async fn remove_game_from_collection(
    game_title: String,
    collection_name: String,
) -> Result<(), String> {
    let path = get_collection_list_path().join(format!("{collection_name}.json"));

    let file_content = fs::read_to_string(&path).map_err(|e| e.to_string())?;
    let mut games: Vec<Game> = serde_json::from_str(&file_content).unwrap_or_default();
    let original_len = games.len();
    games.retain(|game| game.title != game_title);

    if games.len() == original_len {
        return Err("Game not found in collection".into());
    }

    fs::write(&path, serde_json::to_string_pretty(&games).unwrap()).map_err(|e| e.to_string())?;

    Ok(())
}

#[tauri::command]
#[specta]
pub async fn remove_collection(collection_name: String) -> Result<(), String> {
    let path = get_collection_list_path().join(format!("{collection_name}.json"));

    if !path.exists() {
        return Err(format!("Collection '{collection_name}' does not exist"));
    }

    fs::remove_file(&path)
        .map_err(|err| format!("Failed to remove collection '{collection_name}': {err}"))?;

    Ok(())
}

#[tauri::command]
#[specta]
pub async fn update_downloaded_game_executable_info(
    game_title: String,
    executable_info: ExecutableInfo,
) -> Result<(), String> {
    let mut games = get_downloaded_games().await;
    let path = get_downloaded_games_path();

    tracing::debug!(
        "Looking for {game_title} among {} downloaded games",
        games.len()
    );

    let Some(target_game) = games
        .iter_mut()
        .find(|game| game.title.to_lowercase() == game_title.to_lowercase())
    else {
        return Err(format!("Game '{game_title}' not found"));
    };

    target_game.executable_info = executable_info;

    fs::write(&path, serde_json::to_string_pretty(&games).unwrap()).map_err(|e| e.to_string())?;

    Ok(())
}

#[tauri::command]
#[specta]
pub async fn add_game_to_collection(collection_name: String, game: Game) -> Result<(), String> {
    let path = get_collection_list_path().join(format!("{collection_name}.json"));
    tracing::debug!("Adding game to collection at {}", path.display());
    // Ensure directory exists
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("Failed to create directories: {e}"))?;
    }

    let mut games: Vec<Game> = if path.exists() {
        let file_content = fs::read_to_string(&path).map_err(|e| e.to_string())?;
        serde_json::from_str(&file_content).unwrap_or_default()
    } else {
        vec![]
    };

    let is_duplicate = games.iter().any(|g| g.title == game.title);

    if is_duplicate {
        return Err(format!(
            "Game '{}' already exists in collection '{}'",
            game.title, collection_name
        ));
    }

    games.push(game);
    tracing::debug!("Added game to collection '{collection_name}'");

    fs::write(&path, serde_json::to_string_pretty(&games).unwrap())
        .map_err(|e| format!("Failed to write collection file: {e}"))?;

    Ok(())
}

#[tauri::command]
#[specta]
pub async fn create_collection(
    collection_name: String,
    games: Option<Vec<Game>>,
) -> Result<(), String> {
    let base_dirs = BaseDirs::new().ok_or("Failed to get base directories")?;

    let path = base_dirs
        .config_dir()
        .join(kynthos_paths::app_id())
        .join("library")
        .join("collections")
        .join(format!("{collection_name}.json"));

    if path.exists() {
        return Err(format!("Collection '{collection_name}' already exists"));
    }

    // Ensure parent directory exists
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("Failed to create directories: {e}"))?;
    }

    let game_list = games.unwrap_or_default();

    fs::write(&path, serde_json::to_string_pretty(&game_list).unwrap())
        .map_err(|e| format!("Failed to write collection file: {e}"))?;

    Ok(())
}

/// Every plausible game executable under `folder` (max depth 2), largest first.
/// Installers, uninstallers, redistributables and similar tools are excluded.
pub fn rank_game_executables(folder: &Path) -> Vec<(PathBuf, u64)> {
    fn collect_exes(dir: &Path, candidates: &mut Vec<(PathBuf, u64)>, depth: u32) {
        if depth > 2 {
            return;
        }
        let Ok(entries) = fs::read_dir(dir) else {
            return;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            if path.is_dir() {
                collect_exes(&path, candidates, depth + 1);
            } else if path.extension().map(|e| e == "exe").unwrap_or(false)
                && let Ok(meta) = fs::metadata(&path)
            {
                candidates.push((path, meta.len()));
            }
        }
    }

    let mut candidates: Vec<(PathBuf, u64)> = Vec::new();
    if folder.is_dir() {
        collect_exes(folder, &mut candidates, 0);
    }

    candidates.retain(|(path, _)| {
        let name = path
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("")
            .to_lowercase();
        !EXCLUDED_EXE_NAMES
            .iter()
            .any(|excluded| name.contains(excluded))
    });

    // Larger files are more likely to be the main game exe
    candidates.sort_by_key(|c| std::cmp::Reverse(c.1));
    candidates
}

/// Finds the most likely game executable in a folder.
/// Excludes common non-game executables like installers, uninstallers, and tools.
/// Returns the path to the best candidate executable, or None if not found.
#[tauri::command]
#[specta]
pub fn find_game_executable(folder_path: String) -> Option<String> {
    let candidates = rank_game_executables(Path::new(&folder_path));

    // Return the largest exe that's not suspiciously small (< 1MB might be a launcher stub)
    for (path, size) in &candidates {
        if *size > 1_000_000 {
            info!("Found game executable: {:?} ({} bytes)", path, size);
            return path.to_str().map(|s| s.to_string());
        }
    }

    // If all are small, just return the largest one
    candidates
        .first()
        .and_then(|(path, _)| path.to_str().map(|s| s.to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn game(title: &str, href: &str, exe: &str) -> DownloadedGame {
        let mut g = DownloadedGame {
            title: title.into(),
            href: href.into(),
            ..Default::default()
        };
        g.executable_info.executable_path = exe.into();
        g
    }

    #[test]
    fn add_rejects_blank_title() {
        assert!(validate_new_game(&game("", "https://x/y", "")).is_err());
        assert!(validate_new_game(&game("   ", "", "C:/g.exe")).is_err());
    }

    #[test]
    fn add_rejects_entry_with_no_link_and_no_executable() {
        assert!(validate_new_game(&game("Palworld", "", " ")).is_err());
    }

    #[test]
    fn add_accepts_link_only_or_executable_only() {
        assert!(validate_new_game(&game("Palworld", "https://x/y", "")).is_ok());
        assert!(validate_new_game(&game("Palworld", "", "D:/Games/P/p.exe")).is_ok());
    }

    #[test]
    fn remove_by_title_drops_only_that_entry() {
        let raw = r#"[{"title":"A"},{"title":"B"}]"#;
        let out = remove_entries_by_title(raw, "A").unwrap().unwrap();
        let left: Vec<serde_json::Value> = serde_json::from_str(&out).unwrap();
        assert_eq!(left.len(), 1);
        assert_eq!(raw_entry_title(&left[0]), "B");
    }

    #[test]
    fn remove_with_empty_title_drops_blank_and_titleless_entries() {
        let raw = r#"[{"title":""},{"href":"x"},{"title":"  "},{"title":"Keep"}]"#;
        let out = remove_entries_by_title(raw, "").unwrap().unwrap();
        let left: Vec<serde_json::Value> = serde_json::from_str(&out).unwrap();
        assert_eq!(left.len(), 1);
        assert_eq!(raw_entry_title(&left[0]), "Keep");
    }

    #[test]
    fn remove_works_on_legacy_and_malformed_entries() {
        let raw = r#"[{"torrentExternInfo":{"title":"Old"},"torrentIdx":1},
            {"title":"Bad","executable_info":{"executable_play_time":true}},{"title":"Keep"}]"#;
        let out = remove_entries_by_title(raw, "Old").unwrap().unwrap();
        let out = remove_entries_by_title(&out, "Bad").unwrap().unwrap();
        let left: Vec<serde_json::Value> = serde_json::from_str(&out).unwrap();
        assert_eq!(left.len(), 1);
        assert_eq!(raw_entry_title(&left[0]), "Keep");
    }

    #[test]
    fn remove_by_href_matches_the_full_title_entry_the_link_title_cannot() {
        let raw = r#"[{"title":"Elden Ring - v1.16 + 5 DLCs","href":"https://x/er/"},
            {"title":"Sekiro","href":"https://x/sek/"},{"title":"NoLink"}]"#;
        let out = remove_entries_by_href(raw, "https://x/er/")
            .unwrap()
            .unwrap();
        let left: Vec<serde_json::Value> = serde_json::from_str(&out).unwrap();
        assert_eq!(left.len(), 2);
        assert_eq!(raw_entry_title(&left[0]), "Sekiro");
    }

    #[test]
    fn remove_by_href_ignores_spaces_trailing_slash_and_scheme() {
        let raw = r#"[{"title":"A","href":"http://x/er"},{"title":"B","href":"https://x/sek/"}]"#;
        let out = remove_entries_by_href(raw, "  HTTPS://x/er/ ")
            .unwrap()
            .unwrap();
        let left: Vec<serde_json::Value> = serde_json::from_str(&out).unwrap();
        assert_eq!(left.len(), 1);
        assert_eq!(raw_entry_title(&left[0]), "B");
        assert_eq!(normalise_href("https://x/a/"), normalise_href("http://x/a"));
        assert_ne!(normalise_href("https://x/a"), normalise_href("https://x/b"));
    }

    #[test]
    fn the_library_list_is_replaced_through_a_new_sibling() {
        let dir = std::env::temp_dir().join(format!("kynthos-lib-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let file = dir.join("downloaded_games.json");
        std::fs::write(&file, "old").unwrap();
        write_replacing(&file, "new").unwrap();
        assert_eq!(std::fs::read_to_string(&file).unwrap(), "new");
        assert!(!dir.join("downloaded_games.json.new").exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn remove_by_href_ignores_blank_and_unknown_hrefs() {
        let raw = r#"[{"title":"A","href":""},{"title":"B"}]"#;
        assert_eq!(remove_entries_by_href(raw, ""), Ok(None));
        assert_eq!(remove_entries_by_href(raw, "apollo:u1"), Ok(None));
        assert!(remove_entries_by_href("not json", "x").is_err());
    }

    #[test]
    fn adding_the_same_title_twice_keeps_one_entry_and_leaves_the_list_alone() {
        let list = append_unique_game(vec![], game("Sekiro", "https://x/sek", "")).unwrap();
        let err = append_unique_game(list.clone(), game("Sekiro", "https://x/other", ""));
        assert!(err.is_err());
        assert_eq!(list.len(), 1);
        let more = append_unique_game(list, game("Elden Ring", "https://x/er", "")).unwrap();
        assert_eq!(more.len(), 2);
    }

    #[test]
    fn add_remove_add_round_trips_through_the_file_without_duplicates() {
        let dir = std::env::temp_dir().join(format!("kynthos-lib-rt-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let file = dir.join("downloaded_games.json");

        let list = append_unique_game(vec![], game("Sekiro", "https://x/sek", "")).unwrap();
        let list = append_unique_game(list, game("Elden Ring", "https://x/er", "")).unwrap();
        write_replacing(&file, &serde_json::to_string_pretty(&list).unwrap()).unwrap();

        let raw = std::fs::read_to_string(&file).unwrap();
        let after = remove_entries_by_title(&raw, "Sekiro").unwrap().unwrap();
        write_replacing(&file, &after).unwrap();

        let reread: Vec<DownloadedGame> =
            serde_json::from_str(&std::fs::read_to_string(&file).unwrap()).unwrap();
        assert_eq!(reread.len(), 1);
        assert_eq!(reread[0].title, "Elden Ring");
        let again = append_unique_game(reread, game("Sekiro", "https://x/sek", "")).unwrap();
        let titles: Vec<&str> = again.iter().map(|g| g.title.as_str()).collect();
        assert_eq!(titles, ["Elden Ring", "Sekiro"]);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn remove_reports_no_match_and_unreadable_files() {
        assert_eq!(remove_entries_by_title(r#"[{"title":"A"}]"#, "Z"), Ok(None));
        assert!(remove_entries_by_title("not json", "A").is_err());
    }
}
