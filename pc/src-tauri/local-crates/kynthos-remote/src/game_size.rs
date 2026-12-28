//! `game_size_on_disk`: how much space an installed game takes, for its page.
//! Summing a big install takes a while, so the answer is kept for ten minutes.

use crate::Shared;
use kynthos_apollo::ApolloService;
use kynthos_apollo::uninstall::{folder_size, game_folder};
use specta::specta;
use std::collections::HashMap;
use std::path::{Component, Path, PathBuf};
use std::sync::{Arc, LazyLock, Mutex};
use std::time::{Duration, Instant};
use tauri::{Manager, State};

const SIZE_LIFE: Duration = Duration::from_secs(10 * 60);

type Entry = (Instant, Option<u64>);

static SIZES: LazyLock<Mutex<HashMap<String, Entry>>> = LazyLock::new(Default::default);

fn cached(entry: Option<&Entry>, now: Instant) -> Option<Option<u64>> {
    entry
        .filter(|(at, _)| now.saturating_duration_since(*at) < SIZE_LIFE)
        .map(|(_, size)| *size)
}

/// A folder that is safe to sum: below a drive root, so a game whose working
/// directory is `C:\` never makes the page add up a whole drive.
fn sumable(dir: &Path) -> bool {
    dir.is_absolute()
        && dir
            .components()
            .filter(|c| matches!(c, Component::Normal(_)))
            .count()
            >= 2
}

/// The folder to sum: the game's own top folder inside a games root when the
/// working directory is in one, else the working directory itself.
fn folder_to_sum(dir: &Path, roots: &[PathBuf]) -> Option<PathBuf> {
    let folder = game_folder(dir, roots).unwrap_or_else(|_| dir.to_path_buf());
    sumable(&folder).then_some(folder)
}

/// The size of the game's install folder in bytes, `None` when it has no
/// folder (not linked, or the folder is gone). Cached for ten minutes.
#[tauri::command]
#[specta]
pub async fn game_size_on_disk(
    state: State<'_, Shared>,
    game_key: String,
) -> Result<Option<u64>, String> {
    if let Some(hit) = cached(
        SIZES
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(&game_key),
        Instant::now(),
    ) {
        return Ok(hit);
    }
    let svc = state
        .app
        .try_state::<Arc<ApolloService>>()
        .map(|s| s.inner().clone())
        .ok_or_else(|| "The streaming host link is still starting".to_string())?;
    let roots = crate::uninstall::install_roots(&state).await;
    let mut all_roots: Vec<PathBuf> = vec![kynthos_config::games_root::games_root()];
    all_roots.extend(roots);
    let dir = svc.game_dir(&game_key).await.map_err(|e| e.to_string())?;
    let size = match dir.and_then(|d| folder_to_sum(&d, &all_roots)) {
        Some(folder) if folder.is_dir() => {
            tokio::task::spawn_blocking(move || folder_size(&folder))
                .await
                .ok()
        }
        _ => None,
    };
    SIZES
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .insert(game_key, (Instant::now(), size));
    Ok(size)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_size_lasts_ten_minutes() {
        let at = Instant::now();
        let entry = (at, Some(5));
        assert_eq!(cached(Some(&entry), at + SIZE_LIFE / 2), Some(Some(5)));
        assert_eq!(cached(Some(&entry), at + SIZE_LIFE), None);
        assert_eq!(cached(None, at), None);
        let missing = (at, None);
        assert_eq!(cached(Some(&missing), at), Some(None));
    }

    #[test]
    fn a_games_root_child_is_summed_whole_and_drive_roots_never() {
        let roots = vec![PathBuf::from(r"D:\Games")];
        assert_eq!(
            folder_to_sum(Path::new(r"D:\Games\Palworld\Pal\Binaries"), &roots),
            Some(PathBuf::from(r"D:\Games\Palworld"))
        );
        assert_eq!(
            folder_to_sum(Path::new(r"E:\Steam\Sekiro"), &roots),
            Some(PathBuf::from(r"E:\Steam\Sekiro"))
        );
        assert_eq!(folder_to_sum(Path::new(r"D:\"), &roots), None);
        assert_eq!(folder_to_sum(Path::new(r"D:\Games"), &roots), None);
        assert_eq!(folder_to_sum(Path::new("relative\\dir"), &roots), None);
    }
}
