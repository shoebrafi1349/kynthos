//! Starts the game catalog, the one-way host sync and the launcher (docs/architecture/game-catalog.md, step 5).
//!
//! The first start of a build with the catalog moves the old data in (backed up, with a report in
//! `<config>\catalog`). If that fails, Kynthos still starts on an empty in-memory catalog and says so in the log; the
//! next start tries again, and the old files are never changed.

use kynthos_apollo::ApolloService;
use kynthos_apollo::catalog_boot;
use kynthos_apollo::games::Games;
use kynthos_catalog::CatalogStore;
use kynthos_launch::apps::WindowsApps;
use kynthos_launch::{LaunchEvent, Launcher, LauncherConfig, Routines, RoutinesConfig};
use serde_json::json;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use tauri::{AppHandle, Emitter, Manager, async_runtime::spawn};
use tracing::{error, info, warn};

fn config_dir() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id())
}

/// Opens the catalog and makes the Apollo service and the launcher, managed as Tauri state.
pub fn start(app: &AppHandle) -> Arc<ApolloService> {
    let config = config_dir();
    let saves_root = config.join("save-backups");
    let host_apps = kynthos_apollo::host::current().config_dir.join("apps.json");
    let games = match catalog_boot::open(&config, Some(&host_apps)) {
        Ok(boot) => {
            if let Some(report) = &boot.migrated {
                info!(
                    "game catalog made: {} games, {} apps, {} plays; report in {}",
                    report.games(),
                    report.apps(),
                    report.plays(),
                    boot.folder.join("migration-report.txt").display()
                );
            }
            Games::new(boot.store, Some(boot.folder), saves_root.clone())
        }
        Err(e) => {
            error!(
                "game catalog could not be opened, running on an empty one until the next start: {e}"
            );
            Games::in_memory()
        }
    };
    let store = games.store();
    let apollo = Arc::new(ApolloService::with_games(games));
    app.manage(apollo.clone());

    let emitter = app.clone();
    let routines = Arc::new(routines(app, store.clone(), &config, saves_root.clone()));
    app.manage(routines.clone());
    let launcher = Arc::new(Launcher::new(
        store,
        LauncherConfig::new(saves_root, &config.join("catalog")),
        move |event| {
            let (kind, id, title, seconds) = match event {
                LaunchEvent::Started { game_id, title } => ("started", game_id, title, None),
                LaunchEvent::Quitting { game_id, title } => ("quitting", game_id, title, None),
                LaunchEvent::Ended {
                    game_id,
                    title,
                    seconds,
                } => ("ended", game_id, title, Some(seconds)),
            };
            let payload =
                json!({ "kind": kind, "game_id": id.as_str(), "title": title, "seconds": seconds });
            if let Err(e) = emitter.emit("game::launch", payload) {
                warn!("could not tell the window about a game launch: {e}");
            }
        },
    ));
    launcher.set_routines(routines.clone());
    let followed = launcher.clone();
    routines.set_launcher_running(move |id| followed.running().iter().any(|g| &g.game_id == id));
    match launcher.resume() {
        Ok(r) if !r.followed.is_empty() || !r.ended.is_empty() || !r.ended_unknown.is_empty() => {
            info!(
                "games from before the restart: still running {:?}, ended {:?}, ended without a time {:?}",
                r.followed, r.ended, r.ended_unknown
            )
        }
        Ok(_) => {}
        Err(e) => warn!("could not check games left running: {e}"),
    }
    app.manage(launcher);
    // Steps an earlier run still owed (a crash or a restart in the middle of a play).
    routines.finish_left_over();

    spawn(apollo.clone().run_host_sync());
    apollo
}

/// The settings swap and the steps around each play; their progress goes to the window.
fn routines(
    app: &AppHandle,
    store: Arc<Mutex<CatalogStore>>,
    config: &std::path::Path,
    saves_root: PathBuf,
) -> Routines {
    let user_roots = directories::UserDirs::new()
        .map(|u| kynthos_launch::finder::user_roots(u.home_dir(), u.document_dir()))
        .unwrap_or_default();
    let emitter = app.clone();
    Routines::new(
        store,
        RoutinesConfig {
            settings_root: config.join("settings-copies"),
            saves_root,
            owed_file: config.join("catalog").join("owed-after-play.json"),
            user_roots,
        },
        Arc::new(WindowsApps),
        move |notice| {
            if let Err(e) = emitter.emit("play::notice", notice) {
                warn!("could not tell the window about a step: {e}");
            }
        },
    )
}
