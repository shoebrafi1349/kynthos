//! HoYoPlay: games live in `<root>\games\<Game Name> Game` folders (Genshin Impact Game,
//! Star Rail Games, ZenlessZoneZero Game ...). Each holds the game's own program.

use std::path::Path;

use chrono::Utc;
use kynthos_catalog::Source;

use crate::Found;
use crate::common::make_found;

/// Known main programs and the title to show for them (lowercase file name first).
const KNOWN_GAMES: [(&str, &str); 5] = [
    ("genshinimpact.exe", "Genshin Impact"),
    ("yuanshen.exe", "Genshin Impact"),
    ("starrail.exe", "Honkai: Star Rail"),
    ("zenlesszonezero.exe", "Zenless Zone Zero"),
    ("bh3.exe", "Honkai Impact 3rd"),
];

fn known_program(folder: &Path) -> Option<(std::path::PathBuf, &'static str)> {
    let entries = std::fs::read_dir(folder).ok()?;
    entries.flatten().find_map(|e| {
        let name = e.file_name().to_string_lossy().to_lowercase();
        KNOWN_GAMES
            .iter()
            .find(|(exe, _)| *exe == name)
            .map(|(_, title)| (e.path(), *title))
    })
}

/// A folder name such as "Star Rail Games" without the trailing "Game(s)".
fn folder_title(name: &str) -> String {
    let trimmed = name.trim();
    let lower = trimmed.to_lowercase();
    for suffix in [" games", " game"] {
        if lower.ends_with(suffix) {
            return trimmed[..trimmed.len() - suffix.len()].trim().to_string();
        }
    }
    trimmed.to_string()
}

/// Every game folder under `<root>\games` that holds a known or ranked program.
pub fn hoyoplay(root: &Path) -> Vec<Found> {
    let now = Utc::now();
    let Ok(entries) = std::fs::read_dir(root.join("games")) else {
        return Vec::new();
    };
    let mut folders: Vec<_> = entries
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.is_dir())
        .collect();
    folders.sort();
    folders
        .iter()
        .filter_map(|folder| {
            let name = folder.file_name()?.to_string_lossy().into_owned();
            let (program, title) = match known_program(folder) {
                Some((program, title)) => (Some(program), title.to_string()),
                None => (None, folder_title(&name)),
            };
            let mut found = make_found(
                &title,
                Source::HoYoPlay,
                "HoYoPlay",
                "hoyoplay",
                folder,
                program,
                now,
            );
            // A folder with nothing runnable is not an installed game.
            found.record.install.program.as_ref()?;
            found
                .record
                .keys
                .push(format!("hoyoplay:{}", name.to_lowercase()));
            Some(found)
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::common::testutil::TempDir;

    #[test]
    fn finds_known_games_and_names_others_by_folder() {
        let t = TempDir::new();
        t.exe("games/Genshin Impact Game/GenshinImpact.exe", 2_000_000);
        t.exe("games/Genshin Impact Game/UnityPlayer.exe", 3_000_000);
        t.exe("games/Star Rail Games/StarRail.exe", 2_000_000);
        t.exe("games/Mystery Game/mystery.exe", 2_000_000);
        t.write("games/Empty Game/readme.txt", "x");

        let found = hoyoplay(t.path());
        let titles: Vec<&str> = found.iter().map(|f| f.record.title.as_str()).collect();
        assert_eq!(
            titles,
            vec!["Genshin Impact", "Mystery", "Honkai: Star Rail"]
        );
        assert!(
            found[0]
                .record
                .install
                .program
                .as_ref()
                .unwrap()
                .ends_with("GenshinImpact.exe")
        );
        assert_eq!(found[0].store, "HoYoPlay");
    }

    #[test]
    fn missing_root_gives_nothing() {
        assert!(hoyoplay(Path::new("Z:\\none")).is_empty());
    }
}
