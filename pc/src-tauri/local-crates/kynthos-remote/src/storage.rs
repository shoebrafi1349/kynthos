//! The storage planner (round-3-phone.html, "Storage"): every installed game
//! with its size and when it was last played, least recently played first,
//! and picks made on each drive below the free-space floor until removing
//! them would bring it back above. The phone shows the plan and uninstalls
//! the picks one by one through `/library/uninstall` (save backups are kept).

use crate::Shared;
use crate::routes::{ApiError, ApiResult, internal};
use axum::{Json, Router, extract::State, http::StatusCode, routing::get};
use chrono::{DateTime, Utc};
use kynthos_apollo::ApolloService;
use kynthos_config::space;
use serde::Serialize;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};
use tauri::Manager;

/// Folder sizes are slow to add up; they are kept this long.
const SIZE_TTL: Duration = Duration::from_secs(60 * 60);

#[derive(Debug, Clone, Serialize)]
pub struct PlanGame {
    pub game_key: String,
    pub title: String,
    pub folder: Option<String>,
    pub drive: String,
    pub size_bytes: u64,
    pub last_played: Option<DateTime<Utc>>,
    /// Why it cannot be removed from the phone, when it cannot.
    pub refused: Option<String>,
    /// Pre-selected to bring its drive back above the floor.
    pub picked: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct PlanDrive {
    pub root: String,
    pub free_bytes: u64,
    pub total_bytes: u64,
    pub floor_bytes: u64,
    /// What removing the picks on this drive frees.
    pub picked_bytes: u64,
}

#[derive(Debug, Clone, Serialize)]
pub struct StoragePlan {
    pub drives: Vec<PlanDrive>,
    pub games: Vec<PlanGame>,
}

pub fn routes() -> Router<Shared> {
    Router::new().route("/library/storage-plan", get(plan))
}

fn apollo(state: &Shared) -> Result<Arc<ApolloService>, ApiError> {
    state
        .app
        .try_state::<Arc<ApolloService>>()
        .map(|s| s.inner().clone())
        .ok_or_else(|| {
            ApiError(
                StatusCode::SERVICE_UNAVAILABLE,
                "The streaming host link is still starting".into(),
            )
        })
}

fn size_cache() -> &'static Mutex<HashMap<String, (u64, Instant)>> {
    static CACHE: OnceLock<Mutex<HashMap<String, (u64, Instant)>>> = OnceLock::new();
    CACHE.get_or_init(Mutex::default)
}

async fn folder_size(folder: &str) -> u64 {
    if let Ok(c) = size_cache().lock()
        && let Some((size, at)) = c.get(folder)
        && at.elapsed() < SIZE_TTL
    {
        return *size;
    }
    let path = PathBuf::from(folder);
    let size = tokio::task::spawn_blocking(move || kynthos_apollo::uninstall::folder_size(&path))
        .await
        .unwrap_or(0);
    if let Ok(mut c) = size_cache().lock() {
        c.insert(folder.to_string(), (size, Instant::now()));
    }
    size
}

/// The drive letter and colon of a folder path, upper-cased ("D:" from "d:\x\y").
fn drive_of(folder: &str) -> String {
    folder
        .chars()
        .take(2)
        .collect::<String>()
        .to_ascii_uppercase()
}

async fn plan(State(state): State<Shared>) -> ApiResult<StoragePlan> {
    Ok(Json(build_plan(&state).await?))
}

/// The plan the phone route and the This PC page both show.
pub(crate) async fn build_plan(state: &Shared) -> Result<StoragePlan, ApiError> {
    let apollo = apollo(state)?;
    let roots = crate::uninstall::install_roots(state).await;
    let played: HashMap<String, DateTime<Utc>> = apollo
        .stats()
        .await
        .into_iter()
        .map(|s| (s.app_uuid, s.last_played))
        .collect();
    let linked = apollo.linked_games().await.map_err(internal)?;
    let mut games = Vec::new();
    for g in linked {
        if !g.link.game_key.starts_with("http") {
            continue; // Apollo-only apps are not games Kynthos installed
        }
        let p = apollo
            .uninstall_plan(&g.link.game_key, &roots)
            .await
            .map_err(internal)?;
        let size = match &p.folder {
            Some(f) => folder_size(f).await,
            None => 0,
        };
        games.push(PlanGame {
            drive: p.folder.as_deref().map(drive_of).unwrap_or_default(),
            game_key: p.game_key,
            title: p.title,
            folder: p.folder,
            size_bytes: size,
            last_played: played.get(&g.link.apollo_uuid).copied(),
            refused: p.refused,
            picked: false,
        });
    }
    let drives = order_and_pick(
        &mut games,
        |root| {
            let path = Path::new(root);
            Some((
                fs2::available_space(path).ok()?,
                fs2::total_space(path).ok()?,
            ))
        },
        space::floor_for_total,
    );
    Ok(StoragePlan { drives, games })
}

/// Least recently played first; never played last, and never picked: likely
/// just installed to play soon. On each drive below the floor, picks are
/// made in that order until the drive would be back above it.
fn order_and_pick(
    games: &mut [PlanGame],
    space_of: impl Fn(&str) -> Option<(u64, u64)>,
    floor_of: impl Fn(u64) -> u64,
) -> Vec<PlanDrive> {
    games.sort_by(|a, b| match (a.last_played, b.last_played) {
        (Some(x), Some(y)) => x.cmp(&y),
        (Some(_), None) => std::cmp::Ordering::Less,
        (None, Some(_)) => std::cmp::Ordering::Greater,
        (None, None) => b.size_bytes.cmp(&a.size_bytes),
    });
    let mut roots: Vec<String> = games
        .iter()
        .map(|g| g.drive.clone())
        .filter(|d| !d.is_empty())
        .collect();
    roots.sort();
    roots.dedup();
    let mut drives = Vec::new();
    for root in roots {
        let Some((free, total)) = space_of(&format!("{root}\\")) else {
            continue;
        };
        let floor = floor_of(total);
        let mut picked_bytes = 0;
        for g in games.iter_mut().filter(|g| g.drive == root) {
            if free + picked_bytes >= floor {
                break;
            }
            if g.last_played.is_some()
                && g.refused.is_none()
                && g.folder.is_some()
                && g.size_bytes > 0
            {
                g.picked = true;
                picked_bytes += g.size_bytes;
            }
        }
        drives.push(PlanDrive {
            root,
            free_bytes: free,
            total_bytes: total,
            floor_bytes: floor,
            picked_bytes,
        });
    }
    drives
}

#[cfg(test)]
mod tests {
    use super::*;

    const GB: u64 = 1024 * 1024 * 1024;

    fn game(title: &str, days_ago: Option<i64>, gb: u64) -> PlanGame {
        PlanGame {
            game_key: format!("https://repacks.example/{title}/"),
            title: title.into(),
            folder: Some(format!("D:\\Games\\{title}")),
            drive: "D:".into(),
            size_bytes: gb * GB,
            last_played: days_ago.map(|d| Utc::now() - chrono::Duration::days(d)),
            refused: None,
            picked: false,
        }
    }

    #[test]
    fn picks_least_played_until_above_the_floor_and_never_the_unplayed() {
        let mut games = vec![
            game("recent", Some(2), 40),
            game("unplayed", None, 90),
            game("old", Some(90), 51),
            game("older", Some(120), 20),
        ];
        // 20 GB free: 30 GB short of the 50 GB floor.
        let drives = order_and_pick(&mut games, |_| Some((20 * GB, 931 * GB)), |_| 50 * GB);
        let order: Vec<&str> = games.iter().map(|g| g.title.as_str()).collect();
        assert_eq!(order, ["older", "old", "recent", "unplayed"]);
        let picked: Vec<&str> = games
            .iter()
            .filter(|g| g.picked)
            .map(|g| g.title.as_str())
            .collect();
        assert_eq!(picked, ["older", "old"]);
        assert_eq!(drives[0].picked_bytes, 71 * GB);
    }

    #[test]
    fn nothing_is_picked_above_the_floor() {
        let mut games = vec![game("old", Some(90), 51)];
        let drives = order_and_pick(&mut games, |_| Some((200 * GB, 931 * GB)), |_| 50 * GB);
        assert!(!games[0].picked);
        assert_eq!(drives[0].picked_bytes, 0);
    }
}
