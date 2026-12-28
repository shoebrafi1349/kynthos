//! Finds the file where a game keeps its picture and control choices ("Settings for each screen").
//!
//! Cautious on purpose: it only looks in the usual places, only offers a file when one stands out, never offers
//! anything that looks like a saved game, and never follows links. The person can always choose the file.

use std::path::{Path, PathBuf};

/// Folders looked at per scan, and files and folders counted in total.
const MAX_ENTRIES: usize = 6000;
const MAX_DEPTH: usize = 5;
/// Settings files are small; anything bigger is data.
const MAX_SIZE: u64 = 1024 * 1024;
/// What a person may pick by hand.
pub const MAX_CHOSEN_SIZE: u64 = 8 * 1024 * 1024;
/// The least score offered without asking, and how far ahead of the next one it must be.
const CLEAR_SCORE: i32 = 70;
const CLEAR_MARGIN: i32 = 10;

const EXTENSIONS: &[&str] = &[
    "ini", "cfg", "json", "xml", "settings", "conf", "config", "yaml", "yml", "toml", "txt",
    "prefs",
];
/// Folders never entered: saved games, logs and caches.
const SKIPPED_FOLDERS: &[&str] = &[
    "save",
    "saves",
    "savegame",
    "savegames",
    "save games",
    "save_games",
    "gamesaves",
    "savedata",
    "savedgames",
    "logs",
    "log",
    "cache",
    "caches",
    "shadercache",
    "webcache",
    "crash",
    "crashes",
    "crashreportclient",
    "screenshots",
    "mods",
    "temp",
    "tmp",
    "backup",
    "backups",
];
const NOT_SETTINGS: &[&str] = &[
    "save",
    "slot",
    "backup",
    "cache",
    "crash",
    "manifest",
    "readme",
    "license",
    "eula",
    "checksum",
    "achievement",
    "stats",
    "history",
];

/// Where to look.
#[derive(Debug, Clone, Default)]
pub struct Roots {
    /// The game's own folder.
    pub game: Option<PathBuf>,
    /// Documents, Saved Games, AppData Local, LocalLow and Roaming: only folders named after the game are read.
    pub user: Vec<PathBuf>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Candidate {
    pub path: PathBuf,
    pub size: u64,
    /// Found in a folder named after the game under the person's own folders.
    pub in_user_folder: bool,
}

/// Letters and digits only, lower case: how folder names are compared with the game's name.
fn plain(s: &str) -> String {
    s.chars()
        .filter(|c| c.is_alphanumeric())
        .flat_map(char::to_lowercase)
        .collect()
}

/// The names a game's folder may have: its title, the part before a colon or dash, its install folder and its
/// program (without Unreal's `-Win64-Shipping`).
pub fn game_names(
    title: &str,
    install_folder: Option<&Path>,
    program: Option<&Path>,
) -> Vec<String> {
    let mut names = Vec::new();
    let mut add = |s: &str| {
        let p = plain(s);
        if p.len() >= 2 && !names.contains(&p) {
            names.push(p);
        }
    };
    add(title);
    let short = title.split([':', '-']).next().unwrap_or(title);
    if short.trim().len() >= 4 {
        add(short);
    }
    for t in [title, short] {
        if let Some(rest) = t.to_lowercase().strip_prefix("the ") {
            add(rest);
        }
    }
    if let Some(n) = install_folder.and_then(Path::file_name) {
        add(&n.to_string_lossy());
    }
    if let Some(stem) = program.and_then(Path::file_stem) {
        let lower = stem.to_string_lossy().to_lowercase();
        let stem = lower
            .split("-win64")
            .next()
            .unwrap_or_default()
            .split("-wingdk")
            .next()
            .unwrap_or_default();
        const GENERIC: &[&str] = &["game", "launcher", "start", "play", "steam", "app"];
        if !GENERIC.contains(&stem) {
            add(stem);
        }
    }
    names
}

fn names_this_game(folder: &str, names: &[String]) -> bool {
    let f = plain(folder);
    if f.is_empty() {
        return false;
    }
    names.iter().any(|n| {
        f == *n || (n.len() >= 6 && f.contains(n.as_str())) || (f.len() >= 8 && n.starts_with(&f))
    })
}

/// How much a file looks like the game's settings. `None` when it never is one.
pub fn score(c: &Candidate) -> Option<i32> {
    let file = c.path.file_name()?.to_string_lossy().to_lowercase();
    let ext = c.path.extension()?.to_string_lossy().to_lowercase();
    let stem = c.path.file_stem()?.to_string_lossy().to_lowercase();
    if c.size == 0 || c.size > MAX_SIZE || !EXTENSIONS.contains(&ext.as_str()) {
        return None;
    }
    if NOT_SETTINGS.iter().any(|w| stem.contains(w)) || stem.ends_with("log") {
        return None;
    }
    let exact = |list: &[&str]| list.contains(&stem.as_str());
    let has = |list: &[&str]| list.iter().any(|w| stem.contains(w));
    let mut score = if stem == "gameusersettings" {
        100
    } else if file == "user.settings" {
        95
    } else if exact(&[
        "settings",
        "config",
        "options",
        "preferences",
        "prefs",
        "videoconfig",
        "videosettings",
        "graphicsconfig",
        "graphicssettings",
    ]) {
        80
    } else if exact(&["graphics", "video"]) {
        75
    } else if has(&[
        "setting",
        "config",
        "option",
        "preference",
        "graphic",
        "video",
    ]) {
        50
    } else if has(&["display", "input", "control", "binding", "user", "engine"]) {
        40
    } else {
        return None;
    };
    if matches!(ext.as_str(), "ini" | "cfg" | "settings") {
        score += 5;
    }
    if ext == "txt" {
        score -= 15;
    }
    if stem.contains("default") || stem.contains("template") {
        score -= 40;
    }
    if c.in_user_folder {
        score += 10;
    }
    Some(score)
}

/// The one file that clearly is the settings file, or `None` (then the person chooses).
pub fn clear_pick(candidates: &[Candidate]) -> Option<PathBuf> {
    let mut scored: Vec<(i32, &Candidate)> = candidates
        .iter()
        .filter_map(|c| score(c).map(|s| (s, c)))
        .collect();
    scored.sort_by_key(|(score, _)| std::cmp::Reverse(*score));
    let (best, top) = scored.first()?;
    if *best < CLEAR_SCORE {
        return None;
    }
    match scored.get(1) {
        Some((next, _)) if best - next < CLEAR_MARGIN => None,
        _ => Some(top.path.clone()),
    }
}

struct Scan<'a> {
    names: &'a [String],
    seen: usize,
    out: Vec<Candidate>,
}

impl Scan<'_> {
    /// The entries of `dir`, links left out, counted against the limit.
    fn entries(&mut self, dir: &Path) -> Vec<(String, PathBuf, bool, u64)> {
        let Ok(read) = std::fs::read_dir(dir) else {
            return Vec::new();
        };
        let mut out = Vec::new();
        for entry in read.flatten() {
            if self.seen >= MAX_ENTRIES {
                break;
            }
            self.seen += 1;
            let Ok(kind) = entry.file_type() else {
                continue;
            };
            if kind.is_symlink() {
                continue;
            }
            let size = if kind.is_dir() {
                0
            } else {
                entry.metadata().map(|m| m.len()).unwrap_or(0)
            };
            out.push((
                entry.file_name().to_string_lossy().to_string(),
                entry.path(),
                kind.is_dir(),
                size,
            ));
        }
        out.sort_by(|a, b| a.0.cmp(&b.0));
        out
    }

    fn walk(&mut self, dir: &Path, depth: usize, in_user_folder: bool) {
        let mut below = Vec::new();
        for (name, path, is_dir, size) in self.entries(dir) {
            if is_dir {
                let lower = name.to_lowercase();
                let engine = !in_user_folder && lower == "engine";
                if depth < MAX_DEPTH && !engine && !SKIPPED_FOLDERS.contains(&lower.as_str()) {
                    below.push(path);
                }
                continue;
            }
            let c = Candidate {
                path,
                size,
                in_user_folder,
            };
            if score(&c).is_some() && !self.out.iter().any(|o| o.path == c.path) {
                self.out.push(c);
            }
        }
        for d in below {
            self.walk(&d, depth + 1, in_user_folder);
        }
    }
}

/// Looks for likely settings files: the game's own folder, and folders named after the game one or two levels
/// into each of the person's folders (`Documents\My Games\<game>`, `LocalLow\<maker>\<game>`).
pub fn scan(roots: &Roots, names: &[String]) -> Vec<Candidate> {
    let mut s = Scan {
        names,
        seen: 0,
        out: Vec::new(),
    };
    // The person's folders first: they are small once narrowed to this game, and the game folder may be huge.
    for root in &roots.user {
        for (name, path, is_dir, _) in s.entries(root) {
            if !is_dir {
                continue;
            }
            if names_this_game(&name, s.names) {
                s.walk(&path, 1, true);
                continue;
            }
            for (inner, deeper, is_dir, _) in s.entries(&path) {
                if is_dir && names_this_game(&inner, s.names) {
                    s.walk(&deeper, 1, true);
                }
            }
        }
    }
    if let Some(game) = &roots.game {
        s.seen = s.seen.min(MAX_ENTRIES / 2);
        s.walk(game, 1, false);
    }
    s.out
}

/// The person's folders on this PC.
pub fn user_roots(home: &Path, documents: Option<&Path>) -> Vec<PathBuf> {
    let documents = documents.map_or_else(|| home.join("Documents"), Path::to_path_buf);
    vec![
        documents,
        home.join("Saved Games"),
        home.join("AppData").join("Local"),
        home.join("AppData").join("LocalLow"),
        home.join("AppData").join("Roaming"),
    ]
}

/// Whether a file the person picked can be a settings file.
pub fn check_chosen(path: &Path) -> Result<(), String> {
    let meta = std::fs::symlink_metadata(path)
        .map_err(|e| format!("Kynthos cannot read that file: {e}"))?;
    if !meta.is_file() {
        return Err("Choose a file, not a folder or a shortcut.".into());
    }
    let ext = path
        .extension()
        .map(|e| e.to_string_lossy().to_lowercase())
        .unwrap_or_default();
    if matches!(
        ext.as_str(),
        "exe" | "dll" | "sav" | "sl2" | "lnk" | "bat" | "cmd"
    ) {
        return Err("That is not a settings file. Saved games and programs cannot be used.".into());
    }
    if meta.len() > MAX_CHOSEN_SIZE {
        return Err("That file is too big to be a settings file.".into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::TempDir;

    fn c(path: &str, user: bool) -> Candidate {
        Candidate {
            path: path.into(),
            size: 100,
            in_user_folder: user,
        }
    }

    #[test]
    fn saved_games_logs_and_programs_are_never_candidates() {
        for p in [
            r"C:\g\savesettings.ini",
            r"C:\g\slot1.json",
            r"C:\g\game.sav",
            r"C:\g\settings.dat",
            r"C:\g\engine.log",
            r"C:\g\notes.txt",
        ] {
            assert_eq!(score(&c(p, true)), None, "{p}");
        }
    }

    #[test]
    fn a_file_that_stands_out_is_offered() {
        let list = [
            c(r"C:\d\The Witcher 3\user.settings", true),
            c(r"C:\d\The Witcher 3\input.settings", true),
            c(r"C:\d\The Witcher 3\user.dx12.settings", true),
        ];
        assert_eq!(clear_pick(&list), Some(list[0].path.clone()));
    }

    #[test]
    fn two_equal_files_or_only_weak_ones_leave_it_to_the_person() {
        let twins = [
            c(r"C:\a\GameUserSettings.ini", true),
            c(r"C:\b\GameUserSettings.ini", true),
        ];
        assert_eq!(clear_pick(&twins), None);
        assert_eq!(clear_pick(&[c(r"C:\a\input.ini", true)]), None);
        assert_eq!(clear_pick(&[]), None);
    }

    #[test]
    fn names_come_from_the_title_folder_and_program() {
        let names = game_names(
            "Black Myth: Wukong",
            Some(Path::new(r"D:\Games\Black Myth Wukong")),
            Some(Path::new(r"D:\Games\x\b1-Win64-Shipping.exe")),
        );
        assert!(names.contains(&"blackmythwukong".to_string()));
        assert!(names.contains(&"b1".to_string()));
        assert!(game_names("The Witcher 3: Wild Hunt", None, None).contains(&"witcher3".into()));
    }

    #[test]
    fn the_scan_reads_only_folders_named_after_the_game_and_skips_saves() {
        let t = TempDir::new("finder");
        let docs = t.path().join("Documents");
        t.file("Documents/My Games/Some Game/settings.ini", "a=1");
        t.file("Documents/My Games/Some Game/saves/settings.ini", "a=1");
        t.file("Documents/Other Thing/settings.ini", "a=1");
        t.file("game/Engine/Config/settings.ini", "a=1");
        let found = scan(
            &Roots {
                game: Some(t.path().join("game")),
                user: vec![docs],
            },
            &game_names("Some Game", None, None),
        );
        assert_eq!(found.len(), 1, "{found:?}");
        assert!(
            found[0].path.ends_with("My Games/Some Game/settings.ini")
                || found[0].path.ends_with(r"Some Game\settings.ini")
        );
    }

    #[test]
    fn a_saved_game_cannot_be_chosen_by_hand() {
        let t = TempDir::new("chosen");
        t.file("a.sav", "x");
        t.file("a.ini", "x");
        assert!(check_chosen(&t.path().join("a.sav")).is_err());
        assert!(check_chosen(t.path()).is_err());
        assert!(check_chosen(&t.path().join("a.ini")).is_ok());
    }
}
