//! Read-only scan of the Steam games installed on this PC, for the "We found N
//! installed games" line on the Ready screen. Reads Steam's own library files;
//! writes nothing and never starts Steam.

use std::path::{Path, PathBuf};

/// Steam's own helper packages, not games.
const NON_GAME_APP_IDS: [&str; 3] = ["228980", "1070560", "1391110"];
/// `StateFlags` bit 4 means fully installed.
const STATE_FULLY_INSTALLED: u64 = 4;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SteamGame {
    pub name: String,
    pub steam_id: String,
}

/// The value of `"key"   "value"` on one line of a Valve text file.
pub fn vdf_value(line: &str, key: &str) -> Option<String> {
    let mut parts = line.trim().split('"').filter(|s| !s.trim().is_empty());
    let k = parts.next()?;
    if !k.eq_ignore_ascii_case(key) {
        return None;
    }
    parts.next().map(|v| v.replace("\\\\", "\\"))
}

/// Library folders listed in `libraryfolders.vdf`.
pub fn parse_library_paths(vdf: &str) -> Vec<PathBuf> {
    vdf.lines()
        .filter_map(|l| vdf_value(l, "path"))
        .map(PathBuf::from)
        .collect()
}

/// One `appmanifest_*.acf`: the game, if it is fully installed and is a game.
pub fn parse_manifest(acf: &str) -> Option<SteamGame> {
    let mut id = None;
    let mut name = None;
    let mut flags = None;
    for line in acf.lines() {
        id = id.or_else(|| vdf_value(line, "appid"));
        name = name.or_else(|| vdf_value(line, "name"));
        flags = flags.or_else(|| vdf_value(line, "StateFlags").and_then(|v| v.parse::<u64>().ok()));
    }
    let (id, name, flags) = (id?, name?, flags?);
    if flags & STATE_FULLY_INSTALLED == 0 || NON_GAME_APP_IDS.contains(&id.as_str()) {
        return None;
    }
    Some(SteamGame { name, steam_id: id })
}

/// The folder name under `steamapps\common` that one `appmanifest_*.acf` names (`installdir`).
/// Only a plain folder name counts: anything with a path separator or `..` is refused.
pub fn parse_install_dir(acf: &str) -> Option<String> {
    let dir = acf.lines().find_map(|l| vdf_value(l, "installdir"))?;
    let plain = !dir.trim().is_empty() && !dir.contains(['\\', '/']) && dir != ".." && dir != ".";
    plain.then_some(dir)
}

fn steam_path() -> Option<PathBuf> {
    let out = crate::sys::run_hidden(
        "reg",
        &["query", r"HKCU\Software\Valve\Steam", "/v", "SteamPath"],
    )?;
    let value = crate::sys::parse_reg_value(&out, "SteamPath")?;
    let value = value
        .strip_prefix("REG_SZ")
        .unwrap_or(&value)
        .trim()
        .to_string();
    (!value.is_empty()).then(|| PathBuf::from(value.replace('/', "\\")))
}

fn games_in_library(library: &Path) -> Vec<SteamGame> {
    let Ok(entries) = std::fs::read_dir(library.join("steamapps")) else {
        return Vec::new();
    };
    entries
        .flatten()
        .filter(|e| {
            let n = e.file_name().to_string_lossy().to_string();
            n.starts_with("appmanifest_") && n.ends_with(".acf")
        })
        .filter_map(|e| std::fs::read_to_string(e.path()).ok())
        .filter_map(|t| parse_manifest(&t))
        .collect()
}

/// Steam's library folders: its own folder first, then the ones `libraryfolders.vdf` lists.
fn library_folders() -> Vec<PathBuf> {
    let Some(root) = steam_path() else {
        return Vec::new();
    };
    let mut libraries = vec![root.clone()];
    if let Ok(vdf) = std::fs::read_to_string(root.join("steamapps").join("libraryfolders.vdf")) {
        for p in parse_library_paths(&vdf) {
            if !libraries.contains(&p) {
                libraries.push(p);
            }
        }
    }
    libraries
}

/// Installed games with the folder each one lives in (`steamapps\common\<installdir>`), sorted by name.
pub fn scan_with_folders() -> Vec<(SteamGame, PathBuf)> {
    let mut found: Vec<(SteamGame, PathBuf)> = library_folders()
        .iter()
        .flat_map(|l| games_with_folders(l))
        .collect();
    found.sort_by_key(|(g, _)| g.name.to_lowercase());
    found.dedup_by(|a, b| a.0.steam_id == b.0.steam_id);
    found
}

fn games_with_folders(library: &Path) -> Vec<(SteamGame, PathBuf)> {
    let steamapps = library.join("steamapps");
    let Ok(entries) = std::fs::read_dir(&steamapps) else {
        return Vec::new();
    };
    entries
        .flatten()
        .filter(|e| {
            let n = e.file_name().to_string_lossy().to_string();
            n.starts_with("appmanifest_") && n.ends_with(".acf")
        })
        .filter_map(|e| std::fs::read_to_string(e.path()).ok())
        .filter_map(|t| Some((parse_manifest(&t)?, parse_install_dir(&t)?)))
        .map(|(game, dir)| (game, steamapps.join("common").join(dir)))
        .collect()
}

/// All installed games across Steam's library folders, sorted by name.
pub fn scan() -> Vec<SteamGame> {
    let mut games: Vec<SteamGame> = library_folders()
        .iter()
        .flat_map(|l| games_in_library(l))
        .collect();
    games.sort_by_key(|g| g.name.to_lowercase());
    games.dedup_by(|a, b| a.steam_id == b.steam_id);
    games
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vdf_lines_give_their_values() {
        assert_eq!(
            vdf_value("\t\"appid\"\t\t\"1245620\"", "appid").as_deref(),
            Some("1245620")
        );
        assert_eq!(
            vdf_value("\"path\"  \"D:\\\\SteamLibrary\"", "path").as_deref(),
            Some("D:\\SteamLibrary")
        );
        assert_eq!(vdf_value("\"name\" \"X\"", "appid"), None);
    }

    #[test]
    fn the_install_folder_is_a_plain_name_under_common() {
        let acf = "\"AppState\"\n{\n\t\"appid\"\t\"1245620\"\n\t\"installdir\"\t\"ELDEN RING\"\n}";
        assert_eq!(parse_install_dir(acf).as_deref(), Some("ELDEN RING"));
        assert_eq!(parse_install_dir("\"installdir\" \"..\""), None);
        assert_eq!(parse_install_dir("\"installdir\" \"a\\\\b\""), None);
        assert_eq!(parse_install_dir("\"installdir\" \"a/b\""), None);
        assert_eq!(parse_install_dir("\"installdir\" \"\""), None);
        assert_eq!(parse_install_dir("\"name\" \"X\""), None);
    }

    #[test]
    fn a_library_gives_each_game_its_folder() {
        let lib = tempfile::tempdir().unwrap();
        let steamapps = lib.path().join("steamapps");
        std::fs::create_dir_all(&steamapps).unwrap();
        let acf = "\"AppState\"\n{\n\t\"appid\"\t\"1245620\"\n\t\"name\"\t\"Elden Ring\"\n\t\"StateFlags\"\t\"4\"\n\t\"installdir\"\t\"ELDEN RING\"\n}";
        std::fs::write(steamapps.join("appmanifest_1245620.acf"), acf).unwrap();
        std::fs::write(steamapps.join("notes.txt"), "x").unwrap();
        let games = games_with_folders(lib.path());
        assert_eq!(games.len(), 1);
        assert_eq!(games[0].0.name, "Elden Ring");
        assert_eq!(games[0].1, steamapps.join("common").join("ELDEN RING"));
    }

    #[test]
    fn library_folders_are_listed() {
        let vdf = "\"libraryfolders\"\n{\n\t\"0\"\n\t{\n\t\t\"path\"\t\t\"C:\\\\Program Files (x86)\\\\Steam\"\n\t}\n\t\"1\"\n\t{\n\t\t\"path\"\t\t\"D:\\\\Games\\\\Lib\"\n\t}\n}";
        let paths = parse_library_paths(vdf);
        assert_eq!(paths.len(), 2);
        assert_eq!(paths[1], PathBuf::from("D:\\Games\\Lib"));
    }

    #[test]
    fn only_fully_installed_games_count() {
        let ok = "\"AppState\"\n{\n\t\"appid\"\t\"1245620\"\n\t\"name\"\t\"Elden Ring\"\n\t\"StateFlags\"\t\"4\"\n}";
        assert_eq!(
            parse_manifest(ok),
            Some(SteamGame {
                name: "Elden Ring".into(),
                steam_id: "1245620".into()
            })
        );
        let updating = ok.replace("\"4\"", "\"1026\"");
        assert_eq!(parse_manifest(&updating), None);
        let helper = ok.replace("1245620", "228980");
        assert_eq!(parse_manifest(&helper), None);
        assert_eq!(parse_manifest("garbage"), None);
    }
}
