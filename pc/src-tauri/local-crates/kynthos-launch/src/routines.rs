//! What happens around a play: the settings for the screen are put back and the person's steps run before the
//! game, then the "after" half once it has ended. One service for plays started on this PC (the launcher) and for
//! streams (the host's own pre-launch command calls Kynthos, which calls this).
//!
//! What is still owed after a play is written to disk before anything runs, so a crash or a restart in the middle
//! never loses it: it is finished at the next start. A failure never stops the game.

use crate::finder;
use crate::plan::plan;
use crate::screens::{Screen, Screens, Undo};
use crate::steps::{Action, Apps, Phase, Step, Steps, check_command, split_args};
use chrono::{DateTime, Local, Utc};
use kynthos_catalog::{CatalogStore, GameId, GameRecord, Source};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock};
use std::time::{Duration, Instant};

const RECOVERY_POLL: Duration = Duration::from_secs(5);

#[derive(Debug, Clone)]
pub struct RoutinesConfig {
    /// Saved settings copies, one folder per game.
    pub settings_root: PathBuf,
    /// Where save backups go (the launcher's own).
    pub saves_root: PathBuf,
    /// What is still owed after the current plays.
    pub owed_file: PathBuf,
    /// The person's own folders, searched for settings files.
    pub user_roots: Vec<PathBuf>,
}

/// Which way the game was started. Only that way's end finishes it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum By {
    Pc,
    Stream,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct Owed {
    game: GameId,
    title: String,
    by: By,
    started: DateTime<Utc>,
    /// No game update was waiting at launch (see `Screens::after_play`).
    trusted: bool,
    /// Close steps (by pair) whose app Kynthos asked to close: only those are opened again.
    #[serde(default)]
    closed: Vec<u32>,
    #[serde(default)]
    done: Vec<u32>,
    /// The settings file was looked at after the play.
    #[serde(default)]
    settled: bool,
}

/// Progress and results, for the window (and nothing here can change a step).
#[derive(Debug, Clone, Serialize)]
#[serde(tag = "kind", rename_all = "lowercase")]
pub enum Notice {
    Step {
        game_id: GameId,
        title: String,
        phase: Phase,
        /// `None` for putting the settings back.
        step: Option<u32>,
        state: &'static str,
        label: String,
        message: Option<String>,
    },
    Done {
        game_id: GameId,
        title: String,
        phase: Phase,
        failed: Vec<String>,
    },
    /// "Keep your changes for <screen>?"
    Ask {
        game_id: GameId,
        title: String,
        screen: Screen,
    },
}

#[derive(Debug, Clone, Serialize, specta::Type)]
pub struct CopyView {
    pub screen: Screen,
    /// `yyyy-MM-dd`, or empty when nothing is saved.
    pub saved: Option<String>,
    pub old: bool,
}

#[derive(Debug, Clone, Serialize, specta::Type)]
pub struct StepView {
    pub id: u32,
    pub on: bool,
    pub paired: bool,
    pub name: String,
    pub detail: String,
    pub failed: bool,
    /// The app's picture as a data address, for a step about an app.
    pub icon: Option<String>,
}

/// Everything the game page's two cards show.
#[derive(Debug, Clone, Serialize, specta::Type)]
pub struct PlayView {
    pub game_id: String,
    pub file: Option<String>,
    pub chosen: bool,
    /// The settings file is set but not there, or none was found.
    pub missing: bool,
    pub copies: Vec<CopyView>,
    pub put_back: bool,
    pub running: bool,
    pub changed_by_update: bool,
    pub cloud: bool,
    pub ask: Option<Screen>,
    /// The "Back up saves first" switch.
    pub backup_first: bool,
    pub has_save_folder: bool,
    pub before: Vec<StepView>,
    pub after: Vec<StepView>,
}

#[derive(Debug, Clone, Serialize)]
pub struct Question {
    pub game_id: GameId,
    pub title: String,
    pub screen: Screen,
}

type Notify = Box<dyn Fn(Notice) + Send + Sync>;
type Running = Box<dyn Fn(&GameId) -> bool + Send + Sync>;

pub struct Routines {
    store: Arc<Mutex<CatalogStore>>,
    config: RoutinesConfig,
    apps: Arc<dyn Apps>,
    notify: Notify,
    /// Whether the launcher itself follows the game.
    launcher_running: OnceLock<Running>,
    owed: Mutex<HashMap<GameId, Owed>>,
    /// Held while reading, changing and saving a game's extras.
    data: Mutex<()>,
    /// One play-around flow at a time.
    flow: Mutex<()>,
    undo: Mutex<HashMap<GameId, Undo>>,
    /// Held while saves are copied or swapped, and while a game starts.
    pub(crate) saves: Mutex<()>,
}

pub(crate) fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn words(e: impl std::fmt::Display) -> String {
    format!("Kynthos could not read or save this game's details: {e}")
}

/// What marks the installed build of a game: its version and its program's size and time. A store client's own
/// updates do not count.
fn build_of(rec: &GameRecord) -> String {
    let install = &rec.install;
    let program = install
        .emulator
        .as_ref()
        .map(|e| e.game_file.clone())
        .or_else(|| install.program.clone())
        .map(|p| PathBuf::from(p.trim().trim_matches('"')))
        .filter(|p| !crate::process::is_store_client(p));
    let file = program
        .and_then(|p| std::fs::metadata(p).ok())
        .map(|m| {
            let time = m
                .modified()
                .ok()
                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                .map_or(0, |d| d.as_secs());
            format!("{}-{time}", m.len())
        })
        .unwrap_or_default();
    format!(
        "{}|{file}",
        rec.installed_version.as_deref().unwrap_or_default()
    )
}

fn watch_folders(rec: &GameRecord) -> Vec<PathBuf> {
    plan(rec).map(|p| p.watch_folders).unwrap_or_default()
}

impl Routines {
    pub fn new(
        store: Arc<Mutex<CatalogStore>>,
        config: RoutinesConfig,
        apps: Arc<dyn Apps>,
        notify: impl Fn(Notice) + Send + Sync + 'static,
    ) -> Self {
        let owed = read_owed(&config.owed_file);
        Self {
            store,
            config,
            apps,
            notify: Box::new(notify),
            launcher_running: OnceLock::new(),
            owed: Mutex::new(owed),
            data: Mutex::new(()),
            flow: Mutex::new(()),
            undo: Mutex::new(HashMap::new()),
            saves: Mutex::new(()),
        }
    }

    pub fn set_launcher_running(&self, running: impl Fn(&GameId) -> bool + Send + Sync + 'static) {
        let _ = self.launcher_running.set(Box::new(running));
    }

    pub(crate) fn saves_root(&self) -> &Path {
        &self.config.saves_root
    }

    pub(crate) fn record(&self, id: &GameId) -> Result<GameRecord, String> {
        lock(&self.store)
            .get(id)
            .map_err(words)?
            .ok_or_else(|| "That game is no longer in the library.".into())
    }

    fn load(&self, id: &GameId) -> Result<(Screens, Steps), String> {
        let (screens, steps) = lock(&self.store).extras(id).map_err(words)?;
        Ok((parse(&screens)?, parse(&steps)?))
    }

    fn change_screens<T>(
        &self,
        id: &GameId,
        f: impl FnOnce(&mut Screens, &Path) -> Result<T, String>,
    ) -> Result<T, String> {
        let _data = lock(&self.data);
        let (mut screens, _) = self.load(id)?;
        let out = f(&mut screens, &self.config.settings_root.join(id.as_str()));
        // Saved even on an error: a step that half worked must still be remembered truthfully.
        let json = serde_json::to_string(&screens).map_err(words)?;
        lock(&self.store)
            .set_screens_json(id, &json)
            .map_err(words)?;
        out
    }

    fn change_steps<T>(
        &self,
        id: &GameId,
        f: impl FnOnce(&mut Steps) -> Result<T, String>,
    ) -> Result<T, String> {
        let _data = lock(&self.data);
        let (_, mut steps) = self.load(id)?;
        let out = f(&mut steps)?;
        let json = serde_json::to_string(&steps).map_err(words)?;
        lock(&self.store).set_steps_json(id, &json).map_err(words)?;
        Ok(out)
    }

    pub fn game_running(&self, rec: &GameRecord) -> bool {
        self.launcher_running.get().is_some_and(|f| f(&rec.id))
            || self.apps.any_running_in(&watch_folders(rec))
    }

    fn not_while_running(&self, id: &GameId) -> Result<GameRecord, String> {
        let rec = self.record(id)?;
        if self.game_running(&rec) {
            return Err(
                "The game is running, so settings cannot be swapped now. Quit it first.".into(),
            );
        }
        Ok(rec)
    }

    // ----- The page -----

    pub fn view(&self, id: &GameId) -> Result<PlayView, String> {
        let rec = self.record(id)?;
        let running = self.game_running(&rec);
        let (mut screens, steps) = self.load(id)?;
        if screens.file.is_none()
            && let Some(found) = self.find_file(&rec)
        {
            screens = self.change_screens(id, |s, _| {
                s.file.get_or_insert(found);
                Ok(s.clone())
            })?;
        }
        let live = screens.live_hash();
        let step_view = |phase: Phase| {
            steps
                .list(phase)
                .iter()
                .map(|s| StepView {
                    id: s.id,
                    on: s.on,
                    paired: s.pair.is_some(),
                    name: s.name(),
                    detail: s.detail(phase),
                    failed: s.on && steps.failed.contains(&s.id),
                    icon: s
                        .app()
                        .and_then(|a| crate::installed::step_icon(Path::new(&a.path))),
                })
                .collect()
        };
        Ok(PlayView {
            game_id: id.0.clone(),
            file: screens.file.as_ref().map(|p| p.display().to_string()),
            chosen: screens.chosen,
            missing: live.is_none(),
            copies: Screen::ALL
                .into_iter()
                .map(|screen| {
                    let c = screens.copies.get(&screen);
                    CopyView {
                        screen,
                        saved: c.map(|c| {
                            c.saved_at
                                .with_timezone(&Local)
                                .format("%Y-%m-%d")
                                .to_string()
                        }),
                        old: c.is_some_and(|c| c.old),
                    }
                })
                .collect(),
            put_back: screens.put_back,
            running,
            changed_by_update: !running
                && screens.changed_by_update(live.as_deref(), &build_of(&rec)),
            cloud: rec.source == Source::Steam,
            ask: screens.ask.as_ref().map(|a| a.screen),
            backup_first: rec.install.backup_saves_first,
            has_save_folder: rec
                .install
                .save_folder
                .as_deref()
                .is_some_and(|s| !s.is_empty()),
            before: step_view(Phase::Before),
            after: step_view(Phase::After),
        })
    }

    fn find_file(&self, rec: &GameRecord) -> Option<PathBuf> {
        let p = plan(rec).ok();
        let folder = rec
            .install
            .folder
            .as_deref()
            .map(|f| PathBuf::from(f.trim().trim_matches('"')))
            .or_else(|| p.as_ref().and_then(|p| p.watch_folders.first().cloned()));
        let program = p.as_ref().map(|p| p.program.clone());
        let names = finder::game_names(&rec.title, folder.as_deref(), program.as_deref());
        finder::clear_pick(&finder::scan(
            &finder::Roots {
                game: folder,
                user: self.config.user_roots.clone(),
            },
            &names,
        ))
    }

    pub fn choose_file(&self, id: &GameId, path: &Path) -> Result<(), String> {
        finder::check_chosen(path)?;
        self.record(id)?;
        self.change_screens(id, |s, _| {
            if s.file.as_deref() != Some(path) {
                // The copies belong to the old file: kept, but never written over the new one by themselves.
                for c in s.copies.values_mut() {
                    c.old = true;
                }
                s.resting = None;
                s.build = None;
                s.ask = None;
                s.applied = None;
            }
            s.file = Some(path.to_path_buf());
            s.chosen = true;
            Ok(())
        })
    }

    pub fn save_copy(&self, id: &GameId, screen: Screen) -> Result<(), String> {
        let build = build_of(&self.record(id)?);
        let undo = self.change_screens(id, |s, dir| s.save(dir, screen, &build, Utc::now()))?;
        lock(&self.undo).insert(id.clone(), undo);
        Ok(())
    }

    pub fn forget_copy(&self, id: &GameId, screen: Screen) -> Result<(), String> {
        let undo = self.change_screens(id, |s, dir| s.forget(dir, screen))?;
        lock(&self.undo).insert(id.clone(), undo);
        Ok(())
    }

    /// Undoes the last Replace or Forget.
    pub fn undo_copy(&self, id: &GameId) -> Result<(), String> {
        let undo = lock(&self.undo)
            .remove(id)
            .ok_or("There is nothing to undo any more.")?;
        self.change_screens(id, |s, dir| s.undo(dir, undo))
    }

    pub fn use_copy(&self, id: &GameId, screen: Screen) -> Result<(), String> {
        self.not_while_running(id)?;
        self.change_screens(id, |s, dir| {
            s.apply(dir, screen)?;
            s.applied = None;
            Ok(())
        })
    }

    pub fn set_put_back(&self, id: &GameId, on: bool) -> Result<(), String> {
        self.change_screens(id, |s, _| {
            s.put_back = on;
            Ok(())
        })
    }

    pub fn use_new(&self, id: &GameId) -> Result<(), String> {
        let build = build_of(&self.record(id)?);
        self.change_screens(id, |s, _| {
            s.use_new(&build);
            Ok(())
        })
    }

    pub fn put_mine(&self, id: &GameId) -> Result<Screen, String> {
        let build = build_of(&self.not_while_running(id)?);
        self.change_screens(id, |s, dir| s.put_mine(dir, &build))
    }

    /// Keep or Undo, from the PC or the phone.
    pub fn answer(&self, id: &GameId, keep: bool) -> Result<(), String> {
        if keep {
            self.change_screens(id, |s, dir| s.keep(dir, Utc::now()))
        } else {
            self.not_while_running(id)?;
            self.change_screens(id, |s, dir| s.discard(dir))
        }
    }

    pub fn questions(&self) -> Result<Vec<Question>, String> {
        let all = lock(&self.store).all_extras().map_err(words)?;
        let mut out = Vec::new();
        for (game_id, screens, _) in all {
            let Some(ask) = parse::<Screens>(&screens)?.ask else {
                continue;
            };
            let Some(rec) = lock(&self.store).get(&game_id).map_err(words)? else {
                continue;
            };
            out.push(Question {
                game_id,
                title: rec.title,
                screen: ask.screen,
            });
        }
        Ok(out)
    }

    /// Games whose streams need Kynthos before and after: they get the host's pre-launch step.
    pub fn hooked_games(store: &CatalogStore) -> HashSet<GameId> {
        let all = store.all_extras().unwrap_or_else(|e| {
            tracing::warn!("cannot read the game extras: {e}");
            Vec::new()
        });
        all.into_iter()
            .filter(|(_, screens, steps)| {
                parse::<Steps>(steps).is_ok_and(|s| s.any_on())
                    || parse::<Screens>(screens)
                        .is_ok_and(|s| s.put_back && s.copies.values().any(|c| !c.old))
            })
            .map(|(id, _, _)| id)
            .collect()
    }

    // ----- Steps (PC only) -----

    pub fn add_step(
        &self,
        id: &GameId,
        phase: Phase,
        action: Action,
        reopen: bool,
    ) -> Result<(), String> {
        self.record(id)?;
        self.change_steps(id, |s| s.add(phase, action, reopen))
    }

    pub fn remove_step(&self, id: &GameId, step: u32) -> Result<(), String> {
        self.change_steps(id, |s| {
            s.remove(step);
            Ok(())
        })
    }

    pub fn set_step_on(&self, id: &GameId, step: u32, on: bool) -> Result<(), String> {
        self.change_steps(id, |s| {
            s.set_on(step, on);
            Ok(())
        })
    }

    pub fn move_step(&self, id: &GameId, step: u32, up: bool) -> Result<(), String> {
        self.change_steps(id, |s| {
            s.move_step(step, up);
            Ok(())
        })
    }

    /// The Test button: runs the command now and says how it went.
    pub fn test_command(&self, program: &str, args: &str, limit_s: u32) -> Result<String, String> {
        let program = program.trim().trim_matches('"');
        check_command(program, args)?;
        let started = Instant::now();
        let limit = Duration::from_secs(u64::from(limit_s.clamp(1, crate::steps::MAX_LIMIT_S)));
        self.apps
            .run(Path::new(program), &split_args(args), Some(limit))?;
        Ok(format!(
            "Worked. It finished in {} seconds.",
            started.elapsed().as_secs()
        ))
    }

    // ----- Around a play -----

    /// Before a game starts on `screen` (`None` when Kynthos cannot tell: the settings are then left alone).
    /// Returns once the steps have run. Never fails: what goes wrong is reported and the game starts.
    pub fn before(&self, id: &GameId, screen: Option<Screen>, by: By) {
        let _flow = lock(&self.flow);
        let (rec, screens, steps) = match self.record(id).and_then(|r| {
            let (screens, steps) = self.load(id)?;
            Ok((r, screens, steps))
        }) {
            Ok(v) => v,
            Err(e) => {
                tracing::error!("nothing runs before the game: {e}");
                return;
            }
        };
        if screens.file.is_none() && !steps.any_on() {
            return;
        }
        // The game is up already (a stream of a game started on this PC, say): nothing is swapped or closed.
        if self.game_running(&rec) {
            return;
        }
        let missed = lock(&self.owed).get(id).cloned();
        if let Some(owed) = missed {
            self.finish(owed);
        }
        let mut owed = Owed {
            game: id.clone(),
            title: rec.title.clone(),
            by,
            started: Utc::now(),
            trusted: false,
            closed: Vec::new(),
            done: Vec::new(),
            settled: false,
        };
        self.remember(&owed);
        let mut failed_ids = Vec::new();
        let mut failed = Vec::new();

        let build = build_of(&rec);
        let swapped = self.change_screens(id, |s, dir| {
            let (done, trusted) = s.before_launch(dir, screen, &build);
            Ok((done, trusted))
        });
        let label = screen.map(|s| format!("Putting {} settings back", s.label()));
        match swapped {
            Ok((done, trusted)) => {
                owed.trusted = trusted;
                self.remember(&owed);
                match (done, label) {
                    (Ok(true), Some(label)) => {
                        self.progress(&owed, Phase::Before, None, label, None, "done")
                    }
                    (Err(e), Some(label)) => {
                        failed.push("Putting the settings back".to_string());
                        self.progress(&owed, Phase::Before, None, label, Some(e), "bad");
                    }
                    _ => {}
                }
            }
            Err(e) => {
                tracing::error!("settings of {} left alone: {e}", rec.title);
                failed.push("Putting the settings back".to_string());
            }
        }

        for step in steps.before.iter().filter(|s| s.on) {
            self.progress(
                &owed,
                Phase::Before,
                Some(step.id),
                step.name(),
                None,
                "now",
            );
            match self.run_step(&rec, step, &mut owed) {
                Ok(()) => {
                    self.progress(
                        &owed,
                        Phase::Before,
                        Some(step.id),
                        step.name(),
                        None,
                        "done",
                    );
                }
                Err(e) => {
                    failed_ids.push(step.id);
                    failed.push(step.name());
                    self.progress(
                        &owed,
                        Phase::Before,
                        Some(step.id),
                        step.name(),
                        Some(e),
                        "bad",
                    );
                }
            }
        }
        self.note_failed(id, failed_ids, true);
        self.done(&owed, Phase::Before, failed);
    }

    /// After a game started `by` has ended.
    pub fn after(&self, id: &GameId, by: By) {
        let _flow = lock(&self.flow);
        let owed = lock(&self.owed).get(id).cloned();
        if let Some(owed) = owed.filter(|o| o.by == by) {
            self.finish(owed);
        }
    }

    /// The after half of one play. The caller holds the flow lock.
    fn finish(&self, mut owed: Owed) {
        let id = owed.game.clone();
        let mut failed_ids = Vec::new();
        let mut failed = Vec::new();
        let loaded = self.record(&id).and_then(|r| {
            let (_, steps) = self.load(&id)?;
            Ok((r, steps))
        });
        let (rec, steps) = match loaded {
            Ok(v) => v,
            Err(e) => {
                // Kept on disk: tried again at the next start.
                tracing::error!("nothing runs after {}: {e}", owed.title);
                return;
            }
        };
        if !owed.settled {
            let trusted = owed.trusted;
            match self.change_screens(&id, |s, dir| {
                if s.after_play(dir, trusted)? {
                    Ok(s.ask.as_ref().map(|a| a.screen))
                } else {
                    Ok(None)
                }
            }) {
                Ok(Some(screen)) => (self.notify)(Notice::Ask {
                    game_id: id.clone(),
                    title: owed.title.clone(),
                    screen,
                }),
                Ok(None) => {}
                Err(e) => tracing::warn!("settings of {} not checked: {e}", owed.title),
            }
            owed.settled = true;
            self.remember(&owed);
        }
        for step in steps.after.iter().filter(|s| s.on) {
            let skipped = matches!(step.action, Action::Reopen { .. })
                && !step.pair.is_some_and(|p| owed.closed.contains(&p));
            if skipped || owed.done.contains(&step.id) {
                continue;
            }
            self.progress(&owed, Phase::After, Some(step.id), step.name(), None, "now");
            let result = self.run_step(&rec, step, &mut owed);
            owed.done.push(step.id);
            self.remember(&owed);
            match result {
                Ok(()) => {
                    self.progress(
                        &owed,
                        Phase::After,
                        Some(step.id),
                        step.name(),
                        None,
                        "done",
                    );
                }
                Err(e) => {
                    failed_ids.push(step.id);
                    failed.push(step.name());
                    self.progress(
                        &owed,
                        Phase::After,
                        Some(step.id),
                        step.name(),
                        Some(e),
                        "bad",
                    );
                }
            }
        }
        {
            let mut all = lock(&self.owed);
            all.remove(&id);
            write_owed(&self.config.owed_file, &all);
        }
        self.note_failed(&id, failed_ids, false);
        self.done(&owed, Phase::After, failed);
    }

    fn run_step(&self, rec: &GameRecord, step: &Step, owed: &mut Owed) -> Result<(), String> {
        match &step.action {
            Action::Close { app } => {
                let path = Path::new(&app.path);
                if !self.apps.is_running(path) {
                    return Ok(());
                }
                // Written down before asking, so a crash right after still opens it again.
                if let Some(pair) = step.pair {
                    owed.closed.push(pair);
                    self.remember(owed);
                }
                let closed = self.apps.close(path, &app.name);
                if closed.is_err() {
                    owed.closed.retain(|p| Some(*p) != step.pair);
                    self.remember(owed);
                }
                closed
            }
            Action::Open { app } | Action::Reopen { app } => self.apps.open(Path::new(&app.path)),
            Action::Backup => {
                use crate::saves::{BackupOutcome, BackupPolicy, back_up};
                let source = rec
                    .install
                    .save_folder
                    .as_deref()
                    .map(|s| s.trim().trim_matches('"'))
                    .filter(|s| !s.is_empty())
                    .ok_or("No save folder is set. Choose one under On this PC.")?;
                match back_up(
                    Path::new(source),
                    &self.config.saves_root,
                    &rec.title,
                    Local::now(),
                    BackupPolicy::unthrottled(),
                ) {
                    Ok(BackupOutcome::SourceMissing) => Err("The save folder is not there.".into()),
                    Ok(_) => Ok(()),
                    Err(e) => Err(format!("The saves were not backed up: {e}")),
                }
            }
            Action::Command {
                program,
                args,
                wait,
                limit_s,
            } => {
                check_command(program, args)?;
                let limit = wait.then(|| Duration::from_secs(u64::from(*limit_s)));
                self.apps.run(Path::new(program), &split_args(args), limit)
            }
        }
    }

    fn progress(
        &self,
        owed: &Owed,
        phase: Phase,
        step: Option<u32>,
        label: String,
        message: Option<String>,
        state: &'static str,
    ) {
        if let Some(m) = &message {
            tracing::warn!("{}: {label} did not work: {m}", owed.title);
        }
        (self.notify)(Notice::Step {
            game_id: owed.game.clone(),
            title: owed.title.clone(),
            phase,
            step,
            state,
            label,
            message,
        });
    }

    fn done(&self, owed: &Owed, phase: Phase, failed: Vec<String>) {
        (self.notify)(Notice::Done {
            game_id: owed.game.clone(),
            title: owed.title.clone(),
            phase,
            failed,
        });
    }

    fn note_failed(&self, id: &GameId, failed: Vec<u32>, fresh: bool) {
        let noted = self.change_steps(id, |s| {
            if fresh {
                s.failed.clear();
            }
            s.failed.extend(failed);
            Ok(())
        });
        if let Err(e) = noted {
            tracing::warn!("could not note which steps failed: {e}");
        }
    }

    fn remember(&self, owed: &Owed) {
        let mut all = lock(&self.owed);
        all.insert(owed.game.clone(), owed.clone());
        write_owed(&self.config.owed_file, &all);
    }

    /// At start: finishes what an earlier Kynthos still owed, each once its game has ended.
    pub fn finish_left_over(self: &Arc<Self>) {
        let mut waiting: Vec<(GameId, DateTime<Utc>)> = lock(&self.owed)
            .values()
            .map(|o| (o.game.clone(), o.started))
            .collect();
        if waiting.is_empty() {
            return;
        }
        let me = self.clone();
        let spawned = std::thread::Builder::new()
            .name("after-play recovery".into())
            .spawn(move || {
                loop {
                    waiting.retain(|(id, started)| !me.try_finish(id, *started));
                    if waiting.is_empty() {
                        break;
                    }
                    std::thread::sleep(RECOVERY_POLL);
                }
            });
        if let Err(e) = spawned {
            tracing::error!("steps left over from last time were not run: {e}");
        }
    }

    /// True once there is nothing more to wait for.
    fn try_finish(&self, id: &GameId, started: DateTime<Utc>) -> bool {
        let _flow = lock(&self.flow);
        let owed = lock(&self.owed).get(id).cloned();
        let Some(owed) = owed.filter(|o| o.started == started) else {
            return true;
        };
        match self.record(id) {
            Ok(rec) if self.game_running(&rec) => false,
            _ => {
                self.finish(owed);
                true
            }
        }
    }
}

fn parse<T: serde::de::DeserializeOwned + Default>(json: &str) -> Result<T, String> {
    if json.is_empty() {
        return Ok(T::default());
    }
    serde_json::from_str(json).map_err(words)
}

fn read_owed(path: &Path) -> HashMap<GameId, Owed> {
    let Ok(bytes) = std::fs::read(path) else {
        return HashMap::new();
    };
    match serde_json::from_slice::<Vec<Owed>>(&bytes) {
        Ok(list) => list.into_iter().map(|o| (o.game.clone(), o)).collect(),
        Err(e) => {
            tracing::error!("{} is unreadable: {e}", path.display());
            HashMap::new()
        }
    }
}

fn write_owed(path: &Path, owed: &HashMap<GameId, Owed>) {
    let list: Vec<&Owed> = owed.values().collect();
    let result = (|| {
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        crate::screens::write_atomic(path, &serde_json::to_vec(&list)?)
    })();
    if let Err(e) = result {
        tracing::error!("could not write down what is owed after this play: {e}");
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::steps::App;
    use crate::testing::TempDir;
    use kynthos_catalog::Kind;

    #[derive(Default)]
    struct FakeApps {
        open: Mutex<HashSet<PathBuf>>,
        log: Mutex<Vec<String>>,
        stubborn: bool,
        game_up: std::sync::atomic::AtomicBool,
    }

    impl Apps for FakeApps {
        fn is_running(&self, path: &Path) -> bool {
            lock(&self.open).contains(path)
        }
        fn close(&self, path: &Path, name: &str) -> Result<(), String> {
            lock(&self.log).push(format!("close {name}"));
            if self.stubborn {
                return Err("did not close".into());
            }
            lock(&self.open).remove(path);
            Ok(())
        }
        fn open(&self, path: &Path) -> Result<(), String> {
            lock(&self.log).push("open".into());
            lock(&self.open).insert(path.into());
            Ok(())
        }
        fn run(&self, _: &Path, args: &[String], _: Option<Duration>) -> Result<(), String> {
            lock(&self.log).push(format!("run {}", args.join("+")));
            Err("broken".into())
        }
        fn any_running_in(&self, _: &[PathBuf]) -> bool {
            self.game_up.load(std::sync::atomic::Ordering::SeqCst)
        }
    }

    const CHAT: &str = r"C:\Users\Example\Chat\Chat.exe";

    struct World {
        t: TempDir,
        apps: Arc<FakeApps>,
        store: Arc<Mutex<CatalogStore>>,
        id: GameId,
    }

    fn world(stubborn: bool) -> World {
        let t = TempDir::new("routines");
        let mut store = CatalogStore::open_in_memory().unwrap();
        let mut rec = GameRecord::draft("Some Game", Kind::Game, Source::Manual, Utc::now());
        rec.install.program = Some(r"D:\Games\Some Game\game.exe".into());
        let id = store.insert(&rec, Utc::now()).unwrap().id;
        let apps = Arc::new(FakeApps {
            stubborn,
            ..FakeApps::default()
        });
        lock(&apps.open).insert(CHAT.into());
        World {
            t,
            apps,
            store: Arc::new(Mutex::new(store)),
            id,
        }
    }

    impl World {
        fn routines(&self) -> Arc<Routines> {
            Arc::new(Routines::new(
                self.store.clone(),
                RoutinesConfig {
                    settings_root: self.t.path().join("copies"),
                    saves_root: self.t.path().join("saves"),
                    owed_file: self.t.path().join("owed.json"),
                    user_roots: Vec::new(),
                },
                self.apps.clone(),
                |_| {},
            ))
        }

        fn add_steps(&self, r: &Routines) {
            let chat = App {
                name: "Chat".into(),
                path: CHAT.into(),
            };
            r.add_step(&self.id, Phase::Before, Action::Close { app: chat }, true)
                .unwrap();
            r.add_step(
                &self.id,
                Phase::Before,
                Action::Command {
                    program: r"C:\t\fan.exe".into(),
                    args: "a b".into(),
                    wait: true,
                    limit_s: 5,
                },
                false,
            )
            .unwrap();
        }

        fn log(&self) -> Vec<String> {
            lock(&self.apps.log).clone()
        }
    }

    #[test]
    fn a_failed_step_is_noted_and_the_rest_still_run() {
        let w = world(false);
        let r = w.routines();
        w.add_steps(&r);
        r.before(&w.id, None, By::Pc);
        r.after(&w.id, By::Stream); // the wrong way's end does nothing
        r.after(&w.id, By::Pc);
        assert_eq!(w.log(), ["close Chat", "run a+b", "open"]);
        let view = r.view(&w.id).unwrap();
        assert!(view.before[1].failed && !view.before[0].failed);
        assert!(
            !w.t.path().join("owed.json").exists()
                || read_owed(&w.t.path().join("owed.json")).is_empty()
        );
    }

    #[test]
    fn an_app_kynthos_did_not_close_is_not_opened() {
        for stubborn in [true, false] {
            let w = world(stubborn);
            if !stubborn {
                lock(&w.apps.open).clear(); // it was not running
            }
            let r = w.routines();
            w.add_steps(&r);
            r.before(&w.id, None, By::Pc);
            r.after(&w.id, By::Pc);
            assert!(!w.log().contains(&"open".to_string()), "{stubborn}");
        }
    }

    #[test]
    fn what_was_owed_survives_a_restart_and_waits_for_the_game_to_end() {
        let w = world(false);
        let first = w.routines();
        w.add_steps(&first);
        first.before(&w.id, None, By::Stream);
        drop(first);
        let second = w.routines();
        let started = lock(&second.owed)[&w.id].started;
        w.apps
            .game_up
            .store(true, std::sync::atomic::Ordering::SeqCst);
        assert!(!second.try_finish(&w.id, started));
        w.apps
            .game_up
            .store(false, std::sync::atomic::Ordering::SeqCst);
        assert!(second.try_finish(&w.id, started));
        assert_eq!(w.log().last().unwrap(), "open");
        // Once only: the host's own end call afterwards finds nothing.
        second.after(&w.id, By::Stream);
        assert_eq!(w.log().iter().filter(|l| *l == "open").count(), 1);
    }

    #[test]
    fn a_running_game_is_neither_prepared_nor_swapped() {
        let w = world(false);
        let r = w.routines();
        w.add_steps(&r);
        let live = w.t.file("game/settings.ini", "desk");
        r.choose_file(&w.id, &live).unwrap();
        r.save_copy(&w.id, Screen::Desk).unwrap();
        w.apps
            .game_up
            .store(true, std::sync::atomic::Ordering::SeqCst);
        r.before(&w.id, Some(Screen::Desk), By::Stream);
        assert!(w.log().is_empty());
        assert!(r.use_copy(&w.id, Screen::Desk).is_err());
    }

    #[test]
    fn a_stream_swaps_asks_and_the_answer_is_kept() {
        let w = world(false);
        let r = w.routines();
        let live = w.t.file("game/settings.ini", "tv");
        r.choose_file(&w.id, &live).unwrap();
        r.save_copy(&w.id, Screen::Tv).unwrap();
        assert!(Routines::hooked_games(&lock(&w.store)).contains(&w.id));
        std::fs::write(&live, "tv").unwrap();
        r.before(&w.id, Some(Screen::Tv), By::Stream);
        std::fs::write(&live, "tv changed").unwrap();
        r.after(&w.id, By::Stream);
        assert_eq!(r.questions().unwrap()[0].screen, Screen::Tv);
        r.answer(&w.id, false).unwrap();
        assert_eq!(std::fs::read_to_string(&live).unwrap(), "tv");
        assert!(r.questions().unwrap().is_empty());
    }
}
