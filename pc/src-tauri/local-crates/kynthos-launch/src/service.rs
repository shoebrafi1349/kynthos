//! The `Launcher` service: starts catalog games on this PC, follows them until they end, quits them on request,
//! and writes every play to the catalog history. Shared by the PC app and the remote API (step 5).
//!
//! Locks are always taken in this order, and never the other way round: the running map, then one game's
//! process tracker, then the catalog store.

use crate::LaunchError;
use crate::plan::{LaunchPlan, plan};
use crate::process::Tracked;
use crate::routines::{By, Routines};
use crate::saves::{BackupOutcome, BackupPolicy, back_up};
use crate::screens::Screen;
use chrono::{DateTime, Local, Utc};
use kynthos_catalog::{CatalogStore, GameId, Place};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock};
use std::time::{Duration, Instant};

#[derive(Debug, Clone)]
pub struct LauncherConfig {
    /// Where save backups go, one folder per game.
    pub saves_root: PathBuf,
    /// Where the launcher notes when each running game was last seen, so a play left open by a crash or a
    /// shut-down PC ends at that time, not when Kynthos next starts.
    pub seen_file: PathBuf,
    pub backup: BackupPolicy,
    /// How often a running game is checked.
    pub poll: Duration,
    /// How often "still running" is written down.
    pub heartbeat: Duration,
    /// How long nothing of the game may run before it counts as ended.
    pub ended_after: Duration,
    /// The same, during the first minute: a launcher handing over (Steam restarting a game) leaves a gap.
    pub handover_wait: Duration,
    pub handover_window: Duration,
    /// How long a game gets to close its windows after Quit before it is ended.
    pub quit_grace: Duration,
}

impl LauncherConfig {
    /// Save backups under `saves_root`; the launcher's own small files in `state_dir`.
    pub fn new(saves_root: PathBuf, state_dir: &Path) -> Self {
        Self {
            saves_root,
            seen_file: state_dir.join("launcher-seen.json"),
            backup: BackupPolicy::default(),
            poll: Duration::from_secs(2),
            heartbeat: Duration::from_secs(30),
            ended_after: Duration::from_secs(6),
            handover_wait: Duration::from_secs(20),
            handover_window: Duration::from_secs(60),
            quit_grace: Duration::from_secs(15),
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub enum LaunchEvent {
    Started {
        game_id: GameId,
        title: String,
    },
    /// Quit was asked; the game's windows were asked to close.
    Quitting {
        game_id: GameId,
        title: String,
    },
    Ended {
        game_id: GameId,
        title: String,
        seconds: i64,
    },
}

#[derive(Debug, Clone, Copy, Default)]
pub struct LaunchOptions {
    /// Start even though the save backup failed (after the person saw why).
    pub skip_backup: bool,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Launched {
    pub play_id: i64,
    /// It was running already; nothing new was started.
    pub already_running: bool,
    pub backup: Option<BackupOutcome>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct RunningGame {
    pub game_id: GameId,
    pub title: String,
    pub play_id: i64,
    pub started_at: DateTime<Utc>,
    pub quitting: bool,
}

/// What `resume` did at startup with plays left open.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct ResumeReport {
    /// Still running: followed again.
    pub followed: Vec<String>,
    /// Not running any more: ended when last seen.
    pub ended: Vec<String>,
    /// Not running and never seen running (Kynthos stopped right after starting it): ended with no time.
    pub ended_unknown: Vec<String>,
}

type Notify = Arc<dyn Fn(LaunchEvent) + Send + Sync>;

#[derive(Clone)]
pub struct Launcher {
    inner: Arc<Inner>,
}

struct Inner {
    store: Arc<Mutex<CatalogStore>>,
    config: LauncherConfig,
    games: Mutex<HashMap<GameId, Slot>>,
    /// Play id to when it was last seen running (UTC millis), mirrored in `config.seen_file`.
    seen: Mutex<HashMap<i64, i64>>,
    notify: Notify,
    /// The settings swap and the person's steps around each play, once Kynthos sets them up.
    routines: OnceLock<Arc<Routines>>,
}

enum Slot {
    /// Reserved while a launch backs up and starts, so a second launch cannot start it twice.
    Starting,
    Running(Arc<Running>),
}

struct Running {
    game_id: GameId,
    title: String,
    play_id: i64,
    started_at: DateTime<Utc>,
    started: Instant,
    tracked: Mutex<Tracked>,
    quit: AtomicBool,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// Frees a `Starting` reservation when a launch fails part way.
struct Reservation<'a> {
    inner: &'a Inner,
    id: GameId,
    armed: bool,
}

impl Drop for Reservation<'_> {
    fn drop(&mut self) {
        if self.armed {
            let mut games = lock(&self.inner.games);
            if matches!(games.get(&self.id), Some(Slot::Starting)) {
                games.remove(&self.id);
            }
        }
    }
}

impl Launcher {
    pub fn new(
        store: Arc<Mutex<CatalogStore>>,
        config: LauncherConfig,
        notify: impl Fn(LaunchEvent) + Send + Sync + 'static,
    ) -> Self {
        let seen = read_seen(&config.seen_file);
        Self {
            inner: Arc::new(Inner {
                store,
                config,
                games: Mutex::new(HashMap::new()),
                seen: Mutex::new(seen),
                notify: Arc::new(notify),
                routines: OnceLock::new(),
            }),
        }
    }

    /// Runs `routines` around every play started here.
    pub fn set_routines(&self, routines: Arc<Routines>) {
        let _ = self.inner.routines.set(routines);
    }

    /// Starts a game on this PC. Starting one that runs already does nothing and says so.
    pub fn launch(&self, id: &GameId, options: LaunchOptions) -> Result<Launched, LaunchError> {
        {
            let mut games = lock(&self.inner.games);
            match games.get(id) {
                Some(Slot::Running(r)) => {
                    return Ok(Launched {
                        play_id: r.play_id,
                        already_running: true,
                        backup: None,
                    });
                }
                Some(Slot::Starting) => return Err(LaunchError::AlreadyStarting),
                None => {
                    games.insert(id.clone(), Slot::Starting);
                }
            }
        }
        let mut reservation = Reservation {
            inner: &self.inner,
            id: id.clone(),
            armed: true,
        };
        let record = lock(&self.inner.store)
            .get(id)?
            .ok_or(LaunchError::NotFound)?;
        let plan = plan(&record)?;
        // Held until the game counts as running, so a save is never swapped while the game starts.
        let _saves = self.inner.routines.get().map(|r| r.hold_saves());
        let backup = match (&plan.save_backup, options.skip_backup) {
            (Some(source), false) => Some(
                back_up(
                    source,
                    &self.inner.config.saves_root,
                    &plan.title,
                    Local::now(),
                    self.inner.config.backup,
                )
                .map_err(LaunchError::Backup)?,
            ),
            _ => None,
        };
        // Before-play steps and the desk's settings. They never stop the game; a failed start undoes them.
        if let Some(r) = self.inner.routines.get() {
            r.before(id, Some(Screen::Desk), By::Pc);
        }
        let tracked = Tracked::start(&plan).inspect_err(|_| {
            if let Some(r) = self.inner.routines.get() {
                r.after(id, By::Pc);
            }
        })?;
        let now = Utc::now();
        let play_id = lock(&self.inner.store).start_play(id, &Place::Pc, None, now)?;
        tracing::info!("started {} on this PC (play {play_id})", plan.title);
        self.follow(&plan, play_id, now, tracked)?;
        reservation.armed = false;
        (self.inner.notify)(LaunchEvent::Started {
            game_id: id.clone(),
            title: plan.title.clone(),
        });
        Ok(Launched {
            play_id,
            already_running: false,
            backup,
        })
    }

    /// Asks a running game to close; it is ended if it is still there after the grace time.
    pub fn quit(&self, id: &GameId) -> Result<(), LaunchError> {
        match lock(&self.inner.games).get(id) {
            Some(Slot::Running(r)) => {
                r.quit.store(true, Ordering::SeqCst);
                Ok(())
            }
            _ => Err(LaunchError::NotRunning),
        }
    }

    pub fn running(&self) -> Vec<RunningGame> {
        let mut list: Vec<RunningGame> = lock(&self.inner.games)
            .values()
            .filter_map(|slot| match slot {
                Slot::Running(r) => Some(RunningGame {
                    game_id: r.game_id.clone(),
                    title: r.title.clone(),
                    play_id: r.play_id,
                    started_at: r.started_at,
                    quitting: r.quit.load(Ordering::SeqCst),
                }),
                Slot::Starting => None,
            })
            .collect();
        list.sort_by_key(|r| r.started_at);
        list
    }

    /// At startup: plays on this PC left open by an earlier Kynthos are followed again when the game still runs,
    /// else ended at the last time they were seen running.
    pub fn resume(&self) -> Result<ResumeReport, LaunchError> {
        let open = lock(&self.inner.store).open_plays()?;
        let mut report = ResumeReport::default();
        for play in open.into_iter().filter(|p| p.place == Place::Pc) {
            let record = lock(&self.inner.store).get(&play.game_id)?;
            let title = record.as_ref().map(|r| r.title.clone()).unwrap_or_default();
            let taken = taken_by_others(&self.inner, None);
            let found = record.as_ref().and_then(|r| plan(r).ok()).and_then(|p| {
                Tracked::find_running(&p.watch_folders, play.started_at, &taken).map(|t| (p, t))
            });
            if let Some((p, tracked)) = found {
                match self.follow(&p, play.id, play.started_at, tracked) {
                    Ok(()) => report.followed.push(title),
                    Err(e) => tracing::error!("could not follow {title} again: {e}"),
                }
                continue;
            }
            let seen = lock(&self.inner.seen).get(&play.id).copied();
            let at = seen
                .and_then(DateTime::from_timestamp_millis)
                .filter(|t| *t <= Utc::now());
            lock(&self.inner.store).end_play(play.id, at.unwrap_or(play.started_at))?;
            forget_seen(&self.inner, play.id);
            if at.is_some() {
                report.ended.push(title);
            } else {
                report.ended_unknown.push(title);
            }
        }
        Ok(report)
    }

    fn follow(
        &self,
        plan: &LaunchPlan,
        play_id: i64,
        started_at: DateTime<Utc>,
        tracked: Tracked,
    ) -> Result<(), LaunchError> {
        let running = Arc::new(Running {
            game_id: plan.game_id.clone(),
            title: plan.title.clone(),
            play_id,
            started_at,
            started: Instant::now(),
            tracked: Mutex::new(tracked),
            quit: AtomicBool::new(false),
        });
        lock(&self.inner.games).insert(plan.game_id.clone(), Slot::Running(running.clone()));
        note_seen(&self.inner, play_id, Utc::now());
        let inner = self.inner.clone();
        let watched = running.clone();
        let spawned = std::thread::Builder::new()
            .name(format!("game {}", plan.title))
            .spawn(move || watch(&inner, &watched));
        if let Err(e) = spawned {
            // Without a watcher the play would never end: close it now and leave the game alone.
            end(&self.inner, &running, Utc::now());
            return Err(LaunchError::Start(format!(
                "it started, but Kynthos cannot follow it: {e}"
            )));
        }
        Ok(())
    }
}

/// Process ids that other running games own (`except` is the game asking).
fn taken_by_others(inner: &Inner, except: Option<&GameId>) -> Vec<u32> {
    let games = lock(&inner.games);
    games
        .iter()
        .filter(|(id, _)| Some(*id) != except)
        .filter_map(|(_, slot)| match slot {
            Slot::Running(r) => Some(lock(&r.tracked).pids()),
            Slot::Starting => None,
        })
        .flatten()
        .collect()
}

/// Follows one game until it ends, then closes its play.
fn watch(inner: &Inner, game: &Arc<Running>) {
    let config = &inner.config;
    let mut quiet_since: Option<(Instant, DateTime<Utc>)> = None;
    let mut quit_deadline: Option<Instant> = None;
    let mut last_note = Instant::now();
    loop {
        std::thread::sleep(config.poll);
        if game.quit.load(Ordering::SeqCst) && quit_deadline.is_none() {
            let asked = lock(&game.tracked).close_windows();
            tracing::info!("quitting {}: asked {asked} windows to close", game.title);
            quit_deadline = Some(Instant::now() + config.quit_grace);
            (inner.notify)(LaunchEvent::Quitting {
                game_id: game.game_id.clone(),
                title: game.title.clone(),
            });
        }
        if quit_deadline.is_some_and(|d| Instant::now() >= d) {
            lock(&game.tracked).terminate();
        }
        let taken = taken_by_others(inner, Some(&game.game_id));
        if lock(&game.tracked).is_running(&taken) {
            quiet_since = None;
            if last_note.elapsed() >= config.heartbeat {
                note_seen(inner, game.play_id, Utc::now());
                last_note = Instant::now();
            }
            continue;
        }
        let (since, at) = *quiet_since.get_or_insert_with(|| (Instant::now(), Utc::now()));
        let wait = if quit_deadline.is_some() {
            Duration::ZERO
        } else if game.started.elapsed() < config.handover_window {
            config.handover_wait
        } else {
            config.ended_after
        };
        if since.elapsed() >= wait {
            end(inner, game, at);
            return;
        }
    }
}

/// Closes the play and frees the game's slot, both under the map lock so a new launch never sees a half-ended
/// game. Only the watcher's own entry is removed.
fn end(inner: &Inner, game: &Arc<Running>, at: DateTime<Utc>) {
    {
        let mut games = lock(&inner.games);
        if let Err(e) = lock(&inner.store).end_play(game.play_id, at) {
            tracing::error!("could not end the play of {}: {e}", game.title);
        }
        if matches!(games.get(&game.game_id), Some(Slot::Running(r)) if Arc::ptr_eq(r, game)) {
            games.remove(&game.game_id);
        }
    }
    forget_seen(inner, game.play_id);
    let seconds = (at - game.started_at).num_seconds().max(0);
    tracing::info!("{} ended after {seconds} s", game.title);
    (inner.notify)(LaunchEvent::Ended {
        game_id: game.game_id.clone(),
        title: game.title.clone(),
        seconds,
    });
    if let Some(r) = inner.routines.get() {
        r.after(&game.game_id, By::Pc);
        r.keep_save_after_play(&game.game_id);
    }
}

fn note_seen(inner: &Inner, play_id: i64, at: DateTime<Utc>) {
    let mut seen = lock(&inner.seen);
    seen.insert(play_id, at.timestamp_millis());
    write_seen(&inner.config.seen_file, &seen);
}

fn forget_seen(inner: &Inner, play_id: i64) {
    let mut seen = lock(&inner.seen);
    if seen.remove(&play_id).is_some() {
        write_seen(&inner.config.seen_file, &seen);
    }
}

fn read_seen(path: &Path) -> HashMap<i64, i64> {
    let Ok(bytes) = std::fs::read(path) else {
        return HashMap::new();
    };
    match serde_json::from_slice::<HashMap<String, i64>>(&bytes) {
        Ok(m) => m
            .into_iter()
            .filter_map(|(k, v)| k.parse().ok().map(|k| (k, v)))
            .collect(),
        Err(e) => {
            tracing::warn!("{} is unreadable, starting without it: {e}", path.display());
            HashMap::new()
        }
    }
}

/// Writes a `.new` sibling, then swaps it in, so a crash never leaves half a file.
fn write_seen(path: &Path, seen: &HashMap<i64, i64>) {
    let map: HashMap<String, i64> = seen.iter().map(|(k, v)| (k.to_string(), *v)).collect();
    let result = (|| {
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let tmp = path.with_extension("json.new");
        std::fs::write(&tmp, serde_json::to_vec(&map)?)?;
        std::fs::rename(&tmp, path)
    })();
    if let Err(e) = result {
        tracing::warn!("could not note running games in {}: {e}", path.display());
    }
}
