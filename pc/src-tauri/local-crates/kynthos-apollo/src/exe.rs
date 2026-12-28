//! Deciding whether the game's exe is obvious enough to add to Apollo unattended.

use serde::Serialize;
use specta::Type;
use std::path::{Path, PathBuf};

/// Below this an exe is likely a launcher stub or tool.
const MIN_GAME_EXE_BYTES: u64 = 1_000_000;
/// The largest exe wins outright when the next one is under 40% of its size.
const CLEAR_SIZE_RATIO_PERCENT: u64 = 40;
const MAX_CHOICES: usize = 6;

#[derive(Debug, Clone, PartialEq, Serialize, Type)]
#[serde(tag = "kind", content = "value", rename_all = "snake_case")]
pub enum ExeChoice {
    Clear(String),
    /// Hold the game and ask the user to pick one of these.
    Ambiguous(Vec<String>),
    NotFound,
}

fn normalize(s: &str) -> String {
    s.chars()
        .filter(|c| c.is_alphanumeric())
        .flat_map(char::to_lowercase)
        .collect()
}

fn matches_title(path: &Path, title: &str) -> bool {
    let stem = normalize(&path.file_stem().unwrap_or_default().to_string_lossy());
    let title = normalize(title);
    stem.len() >= 3 && (title.contains(&stem) || stem.contains(&title))
}

fn display(p: &Path) -> String {
    p.display().to_string()
}

/// `ranked` is largest first (see `kynthos_library::commands::rank_game_executables`).
pub fn choose(title: &str, ranked: &[(PathBuf, u64)]) -> ExeChoice {
    let big: Vec<&(PathBuf, u64)> = ranked
        .iter()
        .filter(|(_, size)| *size > MIN_GAME_EXE_BYTES)
        .collect();
    let pool: Vec<&(PathBuf, u64)> = if big.is_empty() {
        ranked.iter().collect()
    } else {
        big
    };

    let Some((top, top_size)) = pool.first().map(|(p, s)| (p, *s)) else {
        return ExeChoice::NotFound;
    };
    if pool.len() == 1 || matches_title(top, title) {
        return ExeChoice::Clear(display(top));
    }

    let named: Vec<&&(PathBuf, u64)> = pool
        .iter()
        .filter(|(p, _)| matches_title(p, title))
        .collect();
    if let [(only, _)] = named.as_slice() {
        return ExeChoice::Clear(display(only));
    }

    let second_size = pool[1].1;
    if second_size.saturating_mul(100) < top_size.saturating_mul(CLEAR_SIZE_RATIO_PERCENT) {
        return ExeChoice::Clear(display(top));
    }

    ExeChoice::Ambiguous(
        pool.iter()
            .take(MAX_CHOICES)
            .map(|(p, _)| display(p))
            .collect(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    fn r(entries: &[(&str, u64)]) -> Vec<(PathBuf, u64)> {
        entries
            .iter()
            .map(|(p, s)| (PathBuf::from(p), *s))
            .collect()
    }

    const MB: u64 = 1_000_000;

    #[test]
    fn single_exe_is_clear() {
        let c = choose("Hades", &r(&[(r"D:\g\Hades.exe", 50 * MB)]));
        assert_eq!(c, ExeChoice::Clear(r"D:\g\Hades.exe".into()));
    }

    #[test]
    fn nothing_found() {
        assert_eq!(choose("Hades", &[]), ExeChoice::NotFound);
    }

    #[test]
    fn exe_named_after_game_wins_even_if_smaller() {
        let c = choose(
            "Elden Ring - v1.12",
            &r(&[
                (r"D:\g\start_protected_game.exe", 90 * MB),
                (r"D:\g\eldenring.exe", 80 * MB),
            ]),
        );
        assert_eq!(c, ExeChoice::Clear(r"D:\g\eldenring.exe".into()));
    }

    #[test]
    fn much_larger_exe_wins() {
        let c = choose(
            "Foo",
            &r(&[
                (r"D:\g\Game-Win64.exe", 200 * MB),
                (r"D:\g\Tool.exe", 20 * MB),
            ]),
        );
        assert_eq!(c, ExeChoice::Clear(r"D:\g\Game-Win64.exe".into()));
    }

    #[test]
    fn similar_sizes_with_no_name_match_are_ambiguous() {
        let c = choose(
            "Foo",
            &r(&[(r"D:\g\Bar.exe", 100 * MB), (r"D:\g\Baz.exe", 90 * MB)]),
        );
        assert_eq!(
            c,
            ExeChoice::Ambiguous(vec![r"D:\g\Bar.exe".into(), r"D:\g\Baz.exe".into()])
        );
    }

    #[test]
    fn small_stubs_are_ignored_when_a_real_exe_exists() {
        let c = choose(
            "Foo",
            &r(&[(r"D:\g\Real.exe", 100 * MB), (r"D:\g\stub.exe", 200_000)]),
        );
        assert_eq!(c, ExeChoice::Clear(r"D:\g\Real.exe".into()));
    }

    #[test]
    fn largest_exe_matching_the_title_wins_over_a_similar_variant() {
        let c = choose(
            "Witcher 3",
            &r(&[
                (r"D:\g\witcher3.exe", 60 * MB),
                (r"D:\g\witcher3_dx11.exe", 58 * MB),
            ]),
        );
        assert_eq!(c, ExeChoice::Clear(r"D:\g\witcher3.exe".into()));
    }
}
