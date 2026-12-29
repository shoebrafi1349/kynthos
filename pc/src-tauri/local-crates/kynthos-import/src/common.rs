//! Helpers shared by every store reader.

use std::path::{Path, PathBuf};

use chrono::{DateTime, Utc};
use kynthos_catalog::{GameRecord, Kind, Source};

use crate::Found;

/// Programs under this size are probably launcher stubs; a bigger one is preferred when there is one.
const STUB_SIZE_BYTES: u64 = 1_000_000;

/// Words that introduce a number which is a version, not part of the title ("Build 123").
const VERSION_WORDS: [&str; 4] = ["build", "update", "version", "ver"];

/// Programs people keep next to their games, in Steam or a games folder, that are not games.
const NOT_GAMES: [&str; 8] = [
    "blender",
    "ds4windows",
    "lossless scaling",
    "msi afterburner",
    "obs studio",
    "reshade",
    "rivatuner statistics server",
    "wallpaper engine",
];

/// True for a well known program that is not a game, so "Find my games" does not offer it.
pub fn is_not_a_game(title: &str) -> bool {
    let title = title.trim().to_lowercase();
    NOT_GAMES.contains(&title.as_str())
}

/// Store files write paths with either slash; make them Windows style.
pub fn win_path(raw: &str) -> PathBuf {
    PathBuf::from(raw.trim().replace('/', "\\"))
}

/// The most likely game program in a folder, if any.
pub fn best_program(folder: &Path) -> Option<PathBuf> {
    let mut ranked = kynthos_library::commands::rank_game_executables(folder);
    // Tools and helpers sit in sub-folders: a program in the game's own folder beats a bigger one
    // deeper down. The sort is stable, so size order is kept within a depth.
    let depth = |p: &Path| p.strip_prefix(folder).map_or(0, |r| r.components().count());
    ranked.sort_by_key(|(path, _)| depth(path));
    let shallowest = ranked.first().map(|(p, _)| depth(p))?;
    ranked
        .iter()
        .filter(|(p, _)| depth(p) == shallowest)
        .find(|(_, size)| *size > STUB_SIZE_BYTES)
        .or_else(|| ranked.first())
        .map(|(path, _)| path.clone())
}

/// The path as the catalog stores it.
pub fn path_text(path: &Path) -> String {
    path.to_string_lossy().into_owned()
}

/// A key that treats `C:\Games\A\` and `c:/games/a` as the same folder.
pub fn folder_key(path: &str) -> String {
    path.replace('/', "\\")
        .trim_end_matches('\\')
        .to_lowercase()
}

/// Builds a draft record for a game that lives in `folder`. `program` is used when it is a real
/// file, otherwise the best program in the folder is picked.
pub fn make_found(
    title: &str,
    source: Source,
    store: &'static str,
    store_id: &'static str,
    folder: &Path,
    program: Option<PathBuf>,
    now: DateTime<Utc>,
) -> Found {
    let mut record = GameRecord::draft(title, Kind::Game, source, now);
    record.install.folder = Some(path_text(folder));
    let program = program
        .filter(|p| p.is_file())
        .or_else(|| best_program(folder));
    let note = program
        .is_none()
        .then(|| "No program found in the folder, pick one.".to_string());
    if let Some(program) = program {
        record.install.program = Some(path_text(&program));
    }
    Found {
        record,
        store,
        store_id,
        note,
    }
}

fn is_version_word(token: &str) -> bool {
    VERSION_WORDS.contains(&token.to_lowercase().as_str())
}

/// Tidies a folder or file name into a title: no version or build suffix, no tags in brackets,
/// underscores and dotted words turned into spaces.
pub fn tidy_title(raw: &str) -> String {
    let mut text = raw.replace('_', " ");
    // A name like "The.Witcher.3" has no spaces: its dots are word breaks.
    if !text.contains(' ') && text.matches('.').count() >= 2 {
        text = text.replace('.', " ");
    }
    let text = strip_brackets(&text);
    let mut tokens: Vec<String> = Vec::new();
    for token in text.split_whitespace() {
        if let Some(head) = dash_version_head(token) {
            if !head.is_empty() {
                tokens.push(head.to_string());
            }
            break;
        }
        tokens.push(token.to_string());
    }
    while let Some(last) = tokens.last() {
        let after_version_word = tokens
            .len()
            .checked_sub(2)
            .is_some_and(|i| is_version_word(&tokens[i]));
        let plain_number = last.chars().all(|c| c.is_ascii_digit());
        if is_version_token(last) || (after_version_word && plain_number) {
            tokens.pop();
            if tokens.last().is_some_and(|t| is_version_word(t)) {
                tokens.pop();
            }
        } else if is_version_word(last) || last == "-" {
            tokens.pop();
        } else {
            break;
        }
    }
    let title = tokens.join(" ");
    if title.trim().is_empty() {
        raw.replace('_', " ").trim().to_string()
    } else {
        title.trim().to_string()
    }
}

fn strip_brackets(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut depth = 0u32;
    for c in text.chars() {
        match c {
            '[' | '(' => depth += 1,
            ']' | ')' => depth = depth.saturating_sub(1),
            _ if depth == 0 => out.push(c),
            _ => {}
        }
    }
    out
}

/// For `Game-v1.2` gives `Game`: the part before a dash that is followed by a version.
fn dash_version_head(token: &str) -> Option<&str> {
    token.match_indices('-').find_map(|(i, _)| {
        let rest = &token[i + 1..];
        (rest.to_lowercase().starts_with('v') && is_version_token(rest)).then(|| &token[..i])
    })
}

/// `v1.2.3`, `1.0.5b`, `v12`, `b12345`, `Build.9876`.
fn is_version_token(token: &str) -> bool {
    let lower = token
        .trim_matches(|c: char| c == '-' || c == ',')
        .to_lowercase();
    let t = lower.trim_start_matches("build.");
    if t.is_empty() {
        return false;
    }
    if let Some(rest) = t.strip_prefix('v') {
        return rest.chars().next().is_some_and(|c| c.is_ascii_digit())
            && rest.chars().all(|c| c.is_ascii_alphanumeric() || c == '.');
    }
    if let Some(rest) = t.strip_prefix('b') {
        return rest.len() >= 3 && rest.chars().all(|c| c.is_ascii_digit());
    }
    // A lone number such as "3" or "2077" is part of a title; a dotted one is a version.
    let core = t.trim_end_matches(|c: char| c.is_ascii_alphabetic());
    core.contains('.') && core.chars().all(|c| c.is_ascii_digit() || c == '.')
}

#[cfg(test)]
pub mod testutil {
    use std::path::{Path, PathBuf};
    use std::sync::atomic::{AtomicU32, Ordering};

    static COUNTER: AtomicU32 = AtomicU32::new(0);

    /// A fresh empty folder under the system temp folder, removed on drop.
    pub struct TempDir(PathBuf);

    impl TempDir {
        pub fn new() -> Self {
            let n = COUNTER.fetch_add(1, Ordering::SeqCst);
            let dir = std::env::temp_dir()
                .join(format!("kynthos-import-test-{}-{n}", std::process::id()));
            let _ = std::fs::remove_dir_all(&dir);
            std::fs::create_dir_all(&dir).unwrap();
            Self(dir)
        }

        pub fn path(&self) -> &Path {
            &self.0
        }

        /// Writes a text file, making its folders.
        pub fn write(&self, rel: &str, text: &str) -> PathBuf {
            let path = self.0.join(rel);
            std::fs::create_dir_all(path.parent().unwrap()).unwrap();
            std::fs::write(&path, text).unwrap();
            path
        }

        /// Writes a file of `size` filler bytes (a stand-in program).
        pub fn exe(&self, rel: &str, size: usize) -> PathBuf {
            let path = self.0.join(rel);
            std::fs::create_dir_all(path.parent().unwrap()).unwrap();
            std::fs::write(&path, vec![0u8; size]).unwrap();
            path
        }
    }

    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tidies_titles() {
        assert_eq!(tidy_title("Cool_Game_v1.2.3"), "Cool Game");
        assert_eq!(
            tidy_title("The.Witcher.3.Wild.Hunt"),
            "The Witcher 3 Wild Hunt"
        );
        assert_eq!(tidy_title("Game Name [repack Repack]"), "Game Name");
        assert_eq!(tidy_title("Game-v1.0.5"), "Game");
        assert_eq!(tidy_title("Game Build 12345"), "Game");
        assert_eq!(tidy_title("Game Update 5"), "Game");
        assert_eq!(tidy_title("Cyberpunk 2077"), "Cyberpunk 2077");
        assert_eq!(tidy_title("Elden Ring"), "Elden Ring");
        assert_eq!(tidy_title("v1.0"), "v1.0");
    }

    #[test]
    fn prefers_a_program_in_the_game_folder_over_a_bigger_tool() {
        let t = testutil::TempDir::new();
        t.exe("G/game.exe", 2_000_000);
        t.exe("G/tools/Big/BigTool.exe", 9_000_000);
        let best = best_program(&t.path().join("G")).unwrap();
        assert!(best.ends_with("game.exe"));
    }

    #[test]
    fn folder_keys_ignore_slash_case_and_trailing() {
        assert_eq!(folder_key("D:\\Games/A\\"), folder_key("d:/games/a"));
    }
}
