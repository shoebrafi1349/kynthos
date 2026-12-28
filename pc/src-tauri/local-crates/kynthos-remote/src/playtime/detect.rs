//! Detects known library games running on this PC using the existing hidden `tasklist` helper.

use kynthos_apollo::views::game_key;
use kynthos_catalog::{GameRecord, Kind, command::unquote};
use std::collections::{HashMap, HashSet};
use std::path::Path;

/// Executable stems that belong to store clients, shells, or generic launchers rather than one game.
const IGNORED_STEMS: &[&str] = &[
    "steam",
    "steamwebhelper",
    "steamservice",
    "steamerrorreporter",
    "epicgameslauncher",
    "epicwebhelper",
    "galaxyclient",
    "galaxyclient helper",
    "goggalaxy",
    "hyp",
    "hoyoplay",
    "upc",
    "ubisoftconnect",
    "uplaywebcore",
    "eadesktop",
    "eabackgroundservice",
    "battle.net",
    "explorer",
    "cmd",
    "powershell",
    "pwsh",
    "rundll32",
    "conhost",
    "wscript",
    "cscript",
    "launcher",
    "game",
    "setup",
    "unins000",
    "crashhandler",
    "unitycrashhandler64",
    "ue4prereqsetup_x64",
    "me3",
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct KnownGameExe {
    pub game_key: String,
    pub name: String,
    pub exe_stem: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DetectedGame {
    pub game_key: String,
    pub name: String,
}

fn exe_stem_from_path(raw: &str) -> Option<String> {
    let cleaned = unquote(raw.trim());
    if cleaned.is_empty() {
        return None;
    }
    let path = Path::new(&cleaned);
    let ext = path.extension()?.to_string_lossy();
    if !ext.eq_ignore_ascii_case("exe") {
        return None;
    }
    let stem = path.file_stem()?.to_string_lossy().trim().to_lowercase();
    if stem.is_empty() || IGNORED_STEMS.contains(&stem.as_str()) {
        return None;
    }
    Some(stem)
}

/// Extracts the game's process stem (lowercase, without `.exe`) from its launch program and arguments.
pub fn extract_exe_stem(program: &str, arguments: &str) -> Option<String> {
    if let Some(stem) = exe_stem_from_path(program) {
        return Some(stem);
    }
    // Wrapper launchers (e.g. `me3.exe launch --exe "D:\Games\...\eldenring.exe"`) name the real exe in args.
    for part in arguments.split('"') {
        if let Some(stem) = exe_stem_from_path(part) {
            return Some(stem);
        }
        for token in part.split_whitespace() {
            if let Some(stem) = exe_stem_from_path(token) {
                return Some(stem);
            }
        }
    }
    None
}

/// Builds the list of uniquely-identifiable game executables from catalog records.
pub fn build_known_games<'a>(
    records: impl IntoIterator<Item = &'a GameRecord>,
) -> Vec<KnownGameExe> {
    let mut candidates: Vec<KnownGameExe> = Vec::new();
    let mut counts: HashMap<String, usize> = HashMap::new();

    for rec in records {
        if rec.kind != Kind::Game || rec.hidden || rec.install.emulator.is_some() {
            continue;
        }
        let Some(program) = rec.install.program.as_deref() else {
            continue;
        };
        let Some(stem) = extract_exe_stem(program, &rec.install.arguments) else {
            continue;
        };
        *counts.entry(stem.clone()).or_insert(0) += 1;
        candidates.push(KnownGameExe {
            game_key: game_key(rec),
            name: rec.title.clone(),
            exe_stem: stem,
        });
    }

    // Never guess when two games share the exact same executable name.
    candidates
        .into_iter()
        .filter(|c| counts.get(&c.exe_stem).copied().unwrap_or(0) == 1)
        .collect()
}

/// Matches running process stems (without `.exe`, case-insensitive) against known library games.
pub fn match_running_games(known: &[KnownGameExe], running_stems: &[String]) -> Vec<DetectedGame> {
    let mut seen_keys = HashSet::new();
    let mut matched = Vec::new();
    for game in known {
        if running_stems
            .iter()
            .any(|p| p.eq_ignore_ascii_case(&game.exe_stem))
            && seen_keys.insert(game.game_key.clone())
        {
            matched.push(DetectedGame {
                game_key: game.game_key.clone(),
                name: game.name.clone(),
            });
        }
    }
    matched
}

/// Reads running process stems via the existing hidden `tasklist.exe` helper (`CREATE_NO_WINDOW`).
#[cfg(windows)]
pub fn running_process_stems() -> Vec<String> {
    let tasklist = kynthos_setup::elevate::system32_dir().join("tasklist.exe");
    crate::pc_live::run_hidden(&tasklist.to_string_lossy(), &["/FO", "CSV", "/NH"])
        .map(|csv| crate::hw_lights::process_names(&csv))
        .unwrap_or_default()
}

#[cfg(not(windows))]
pub fn running_process_stems() -> Vec<String> {
    Vec::new()
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::Utc;
    use kynthos_catalog::{Emulator, Source};

    fn game_rec(title: &str, key: &str, program: &str, args: &str) -> GameRecord {
        let mut r = GameRecord::draft(title, Kind::Game, Source::Repack, Utc::now());
        r.keys = vec![key.into()];
        r.install.program = Some(program.into());
        r.install.arguments = args.into();
        r
    }

    #[test]
    fn extract_exe_stem_handles_quotes_launchers_and_ignores_store_clients() {
        assert_eq!(
            extract_exe_stem(r#""D:\Games\Witcher 3\bin\x64\witcher3.exe""#, ""),
            Some("witcher3".to_string())
        );
        assert_eq!(
            extract_exe_stem(
                r"C:\Tools\me3.exe",
                r#"launch --exe "D:\Games\Elden Ring\Game\eldenring.exe""#
            ),
            Some("eldenring".to_string())
        );
        assert_eq!(
            extract_exe_stem(r"C:\Program Files (x86)\Steam\steam.exe", "-applaunch 123"),
            None
        );
        assert_eq!(extract_exe_stem(r"D:\Games\Foo\readme.txt", ""), None);
    }

    #[test]
    fn build_known_games_skips_apps_hidden_emulators_and_duplicate_stems() {
        let mut app = game_rec("Desktop", "apollo:desk", r"C:\Windows\explorer.exe", "");
        app.kind = Kind::App;

        let mut hidden = game_rec("Hidden", "k-hidden", r"D:\Games\H\h.exe", "");
        hidden.hidden = true;

        let mut emu = game_rec("Zelda", "k-emu", r"C:\Emulators\cemu.exe", "");
        emu.install.emulator = Some(Emulator {
            program: r"C:\Emulators\cemu.exe".into(),
            game_file: r"D:\Roms\zelda.wux".into(),
            arguments: String::new(),
        });

        let dup1 = game_rec("Game A", "k-a", r"D:\Games\A\Shipping.exe", "");
        let dup2 = game_rec("Game B", "k-b", r"D:\Games\B\shipping.exe", "");
        let ok = game_rec("Elden Ring", "k-er", r"D:\Games\ER\eldenring.exe", "");

        let known = build_known_games([&app, &hidden, &emu, &dup1, &dup2, &ok]);
        assert_eq!(
            known,
            vec![KnownGameExe {
                game_key: "k-er".into(),
                name: "Elden Ring".into(),
                exe_stem: "eldenring".into(),
            }]
        );
    }

    #[test]
    fn match_running_games_matches_case_insensitively_without_duplicates() {
        let known = vec![
            KnownGameExe {
                game_key: "k-er".into(),
                name: "Elden Ring".into(),
                exe_stem: "eldenring".into(),
            },
            KnownGameExe {
                game_key: "k-w3".into(),
                name: "Witcher 3".into(),
                exe_stem: "witcher3".into(),
            },
        ];
        let running = vec![
            "svchost".to_string(),
            "EldenRing".to_string(),
            "ELDENRING".to_string(),
        ];
        assert_eq!(
            match_running_games(&known, &running),
            vec![DetectedGame {
                game_key: "k-er".into(),
                name: "Elden Ring".into(),
            }]
        );
    }
}
