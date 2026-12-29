//! Steam: libraryfolders.vdf lists the library folders, each holds steamapps/appmanifest_*.acf.

use std::path::{Path, PathBuf};

use chrono::{DateTime, Utc};
use kynthos_catalog::Source;

use crate::Found;
use crate::common::{folder_key, is_not_a_game, make_found, win_path};
use crate::vdf;

/// Steamworks Common Redistributables and SteamVR are tools, not games.
const TOOL_APP_IDS: [u32; 2] = [228_980, 250_820];
const TOOL_NAME_PREFIXES: [&str; 4] = [
    "proton",
    "steam linux runtime",
    "steamworks common",
    "steamvr",
];

const FULLY_INSTALLED: u32 = 4;

/// Every library folder: the ones in libraryfolders.vdf plus Steam's own folder.
fn library_paths(steam_root: &Path) -> Vec<PathBuf> {
    let mut libraries: Vec<PathBuf> = vec![steam_root.to_path_buf()];
    let file = steam_root.join("steamapps").join("libraryfolders.vdf");
    if let Ok(text) = std::fs::read_to_string(&file) {
        let parsed = vdf::parse(&text);
        if let Some(root) = parsed.get("libraryfolders") {
            for (_, entry) in root.children() {
                // Old Steam wrote `"1" "D:\\Lib"`; new Steam writes a block with "path".
                let path = entry.text().or_else(|| entry.get_text("path"));
                if let Some(path) = path.filter(|p| p.contains(['\\', '/', ':'])) {
                    libraries.push(win_path(path));
                }
            }
        }
    }
    let mut seen = std::collections::HashSet::new();
    libraries.retain(|p| seen.insert(folder_key(&p.to_string_lossy())));
    libraries
}

fn is_tool(app_id: u32, name: &str) -> bool {
    let lower = name.to_lowercase();
    TOOL_APP_IDS.contains(&app_id)
        || TOOL_NAME_PREFIXES.iter().any(|p| lower.starts_with(p))
        || is_not_a_game(name)
}

fn read_manifest(library: &Path, manifest: &Path, now: DateTime<Utc>) -> Option<Found> {
    let text = std::fs::read_to_string(manifest).ok()?;
    let parsed = vdf::parse(&text);
    let state = parsed.get("AppState")?;
    let app_id: u32 = state.get_text("appid")?.trim().parse().ok()?;
    let name = state.get_text("name")?.trim();
    let install_dir = state.get_text("installdir")?.trim();
    if name.is_empty() || install_dir.is_empty() || is_tool(app_id, name) {
        return None;
    }
    // StateFlags is a bit field: bit 4 means the files are complete (an update may also be pending).
    let flags: u32 = state
        .get_text("StateFlags")
        .and_then(|f| f.trim().parse().ok())
        .unwrap_or(FULLY_INSTALLED);
    if flags & FULLY_INSTALLED == 0 {
        return None;
    }
    let folder = library.join("steamapps").join("common").join(install_dir);
    if !folder.is_dir() {
        // Listed but not on disk (still downloading or moved): nothing to run yet.
        return None;
    }
    let mut found = make_found(name, Source::Steam, "Steam", "steam", &folder, None, now);
    found.record.steam_app_id = Some(app_id);
    found.record.keys.push(format!("steam:{app_id}"));
    Some(found)
}

fn manifests_in(steamapps: &Path) -> Vec<PathBuf> {
    let Ok(entries) = std::fs::read_dir(steamapps) else {
        return Vec::new();
    };
    let mut manifests: Vec<PathBuf> = entries
        .flatten()
        .map(|e| e.path())
        .filter(|p| {
            p.file_name()
                .and_then(|n| n.to_str())
                .is_some_and(|n| n.starts_with("appmanifest_") && n.ends_with(".acf"))
        })
        .collect();
    manifests.sort();
    manifests
}

/// Every installed Steam game under `steam_root` and its other library folders.
pub fn steam(steam_root: &Path) -> Vec<Found> {
    let now = Utc::now();
    library_paths(steam_root)
        .iter()
        .flat_map(|library| {
            manifests_in(&library.join("steamapps"))
                .into_iter()
                .filter_map(move |m| read_manifest(library, &m, now))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::common::testutil::TempDir;

    fn acf(appid: u32, name: &str, dir: &str) -> String {
        format!(
            "\"AppState\"\n{{\n\t\"appid\"\t\t\"{appid}\"\n\t\"name\"\t\t\"{name}\"\n\t\"installdir\"\t\t\"{dir}\"\n}}\n"
        )
    }

    #[test]
    fn finds_games_across_libraries_and_skips_tools() {
        let t = TempDir::new();
        let main = t.path().join("Steam");
        let second = t.path().join("Lib2");
        let vdf = format!(
            "\"libraryfolders\"\n{{\n\"0\"\n{{\n\"path\"\t\"{}\"\n}}\n\"1\"\n{{\n\"path\"\t\"{}\"\n}}\n}}",
            main.to_string_lossy().replace('\\', "\\\\"),
            second.to_string_lossy().replace('\\', "\\\\"),
        );
        t.write("Steam/steamapps/libraryfolders.vdf", &vdf);
        t.write(
            "Steam/steamapps/appmanifest_228980.acf",
            &acf(
                228980,
                "Steamworks Common Redistributables",
                "Steamworks Shared",
            ),
        );
        t.write(
            "Steam/steamapps/appmanifest_1.acf",
            &acf(1, "Proton 9.0", "Proton 9.0"),
        );
        t.exe("Steam/steamapps/common/Proton 9.0/proton.exe", 10);
        t.write(
            "Steam/steamapps/appmanifest_431960.acf",
            &acf(431960, "Wallpaper Engine", "wallpaper_engine"),
        );
        t.exe(
            "Steam/steamapps/common/wallpaper_engine/wallpaper64.exe",
            2_000_000,
        );
        t.write(
            "Steam/steamapps/appmanifest_10.acf",
            &acf(10, "Big Game", "BigGame"),
        );
        t.exe("Steam/steamapps/common/BigGame/Big.exe", 2_000_000);
        t.exe(
            "Steam/steamapps/common/BigGame/UnityCrashHandler64.exe",
            3_000_000,
        );
        t.write(
            "Lib2/steamapps/appmanifest_20.acf",
            &acf(20, "Other Game", "Other"),
        );
        t.exe("Lib2/steamapps/common/Other/other.exe", 1_500_000);
        t.write(
            "Lib2/steamapps/appmanifest_30.acf",
            &acf(30, "Not Installed", "Missing"),
        );

        let found = steam(&main);
        let titles: Vec<&str> = found.iter().map(|f| f.record.title.as_str()).collect();
        assert_eq!(titles, vec!["Big Game", "Other Game"]);
        let big = &found[0];
        assert_eq!(big.store, "Steam");
        assert_eq!(big.record.steam_app_id, Some(10));
        assert_eq!(big.record.keys, vec!["steam:10"]);
        assert!(
            big.record
                .install
                .program
                .as_ref()
                .unwrap()
                .ends_with("Big.exe")
        );
        assert!(big.note.is_none());
    }

    #[test]
    fn game_without_a_program_gets_a_note() {
        let t = TempDir::new();
        t.write("steamapps/appmanifest_5.acf", &acf(5, "Data Only", "Data"));
        t.write("steamapps/common/Data/readme.txt", "x");
        let found = steam(t.path());
        assert_eq!(found.len(), 1);
        assert!(found[0].record.install.program.is_none());
        assert!(found[0].note.is_some());
    }

    #[test]
    fn missing_steam_folder_gives_nothing() {
        assert!(steam(Path::new("Z:\\no\\such\\steam")).is_empty());
    }
}
