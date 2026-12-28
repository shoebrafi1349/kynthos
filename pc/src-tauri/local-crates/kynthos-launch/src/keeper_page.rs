//! What the game page and the phone do with a game's save copies: see them, copy now, bring one back.

use crate::keeper::{self, AfterPlay, Reason};
use crate::routines::{Routines, lock};
use crate::saves::{BackupOutcome, BackupPolicy, KEEP, back_up};
use chrono::Local;
use kynthos_catalog::{GameId, GameRecord, Source};
use serde::Serialize;
use std::path::PathBuf;
use std::sync::{Arc, MutexGuard};
use std::time::Duration;

/// Launchers and games can still write for a moment after the window closes.
const SETTLE: Duration = Duration::from_secs(5);

#[derive(Debug, Clone, Serialize, specta::Type)]
pub struct SaveCopyView {
    /// What `bring_back_save` takes.
    pub file: String,
    /// This PC's time, `yyyy-MM-ddTHH:mm:ss`.
    pub at: String,
    pub bytes: f64,
    pub reason: Reason,
    pub on_pc: bool,
    pub on_server: bool,
    /// Not on the home server yet.
    pub waiting: bool,
}

#[derive(Debug, Clone, Serialize, specta::Type)]
pub struct SavesView {
    /// Copies are made before the game starts and after it closes.
    pub on: bool,
    pub folder: Option<String>,
    /// False when no folder is chosen, or the chosen one is not there.
    pub folder_found: bool,
    pub running: bool,
    /// The shop keeps cloud saves too.
    pub cloud: bool,
    /// Newest first, at most `KEEP`.
    pub copies: Vec<SaveCopyView>,
    /// Only right after bringing a copy back: the copy that undoes it.
    pub undo: Option<String>,
    /// The home server that holds copies too: `ok`, `offline`, or none set up.
    pub server: Option<String>,
}

fn save_folder(rec: &GameRecord) -> Option<PathBuf> {
    rec.install
        .save_folder
        .as_deref()
        .map(|s| s.trim().trim_matches('"'))
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
}

fn sentence(e: impl std::fmt::Display) -> String {
    let e = e.to_string();
    let mut c = e.chars();
    c.next()
        .map(|f| format!("{}{}.", f.to_uppercase(), c.as_str()))
        .unwrap_or_default()
}

impl Routines {
    /// No save is copied or swapped while this is held.
    pub(crate) fn hold_saves(&self) -> MutexGuard<'_, ()> {
        lock(&self.saves)
    }

    pub fn saves(&self, id: &GameId) -> Result<SavesView, String> {
        self.saves_of(&self.record(id)?)
    }

    fn saves_of(&self, rec: &GameRecord) -> Result<SavesView, String> {
        let folder = save_folder(rec);
        let copies = keeper::copies(self.saves_root(), &rec.title)
            .map_err(|e| format!("The save copies could not be read: {e}"))?;
        Ok(SavesView {
            on: rec.install.backup_saves_first && folder.is_some(),
            folder_found: folder.as_deref().is_some_and(|f| f.exists()),
            folder: folder.map(|f| f.display().to_string()),
            running: self.game_running(rec),
            cloud: rec.source == Source::Steam,
            copies: copies
                .into_iter()
                .take(KEEP)
                .map(|c| SaveCopyView {
                    file: c.file,
                    at: c.at.format("%Y-%m-%dT%H:%M:%S").to_string(),
                    bytes: c.bytes as f64,
                    reason: c.reason,
                    on_pc: true,
                    on_server: false,
                    waiting: false,
                })
                .collect(),
            undo: None,
            server: None,
        })
    }

    /// Copies the save now, also when copies around playing are switched off.
    pub fn copy_save_now(&self, id: &GameId) -> Result<SavesView, String> {
        let rec = self.record(id)?;
        let source = save_folder(&rec).ok_or("Choose the save folder first.")?;
        let _saves = self.hold_saves();
        if self.game_running(&rec) {
            return Err("The game is running. Quit it first, then copy its save.".into());
        }
        let done = back_up(
            &source,
            self.saves_root(),
            &rec.title,
            Local::now(),
            BackupPolicy::unthrottled(),
        )
        .map_err(|e| format!("The save was not copied: {e}"))?;
        if done == BackupOutcome::SourceMissing {
            return Err("The save folder is not there.".into());
        }
        self.saves_of(&rec)
    }

    /// Puts a copy back as the game's save. The present save is copied first; the answer names that copy.
    pub fn bring_back_save(&self, id: &GameId, file: &str) -> Result<SavesView, String> {
        let rec = self.record(id)?;
        let source = save_folder(&rec).ok_or("Choose the save folder first.")?;
        let _saves = self.hold_saves();
        if self.game_running(&rec) {
            return Err("The game is running. Quit it first, then bring the save back.".into());
        }
        let done = keeper::bring_back(&source, self.saves_root(), &rec.title, file, Local::now())
            .map_err(sentence)?;
        tracing::info!("{}: save copy {file} brought back", rec.title);
        Ok(SavesView {
            undo: done.undo,
            ..self.saves_of(&rec)?
        })
    }

    /// A copy once the game has closed, a moment later and on its own thread.
    pub(crate) fn keep_save_after_play(self: &Arc<Self>, id: &GameId) {
        let (me, id) = (self.clone(), id.clone());
        std::thread::spawn(move || {
            std::thread::sleep(SETTLE);
            me.copy_after_play(&id);
        });
    }

    fn copy_after_play(&self, id: &GameId) {
        let Ok(rec) = self.record(id) else { return };
        let Some(source) = save_folder(&rec).filter(|_| rec.install.backup_saves_first) else {
            return;
        };
        let _saves = self.hold_saves();
        // Started again already: its own launch made a copy, and the next close makes another.
        if self.game_running(&rec) {
            return;
        }
        match keeper::copy_after_play(&source, self.saves_root(), &rec.title, Local::now()) {
            Ok(AfterPlay::Saved(file)) => tracing::info!("{}: save copied to {file}", rec.title),
            Ok(AfterPlay::Unchanged) => {}
            Ok(AfterPlay::SourceMissing) => {
                tracing::warn!("{}: the save folder is not there", rec.title)
            }
            Err(e) => tracing::error!("{}: the save was not copied: {e}", rec.title),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::routines::RoutinesConfig;
    use crate::steps::Apps;
    use crate::testing::TempDir;
    use chrono::Utc;
    use kynthos_catalog::{CatalogStore, Kind};
    use std::path::Path;
    use std::sync::Mutex;
    use std::sync::atomic::{AtomicBool, Ordering};

    struct NoApps;

    impl Apps for NoApps {
        fn is_running(&self, _: &Path) -> bool {
            false
        }
        fn close(&self, _: &Path, _: &str) -> Result<(), String> {
            Ok(())
        }
        fn open(&self, _: &Path) -> Result<(), String> {
            Ok(())
        }
        fn run(&self, _: &Path, _: &[String], _: Option<Duration>) -> Result<(), String> {
            Ok(())
        }
        fn any_running_in(&self, _: &[PathBuf]) -> bool {
            false
        }
    }

    struct World {
        t: TempDir,
        play: Arc<Routines>,
        id: GameId,
        running: Arc<AtomicBool>,
    }

    fn world(on: bool) -> World {
        let t = TempDir::new("keeper-page");
        let save = t.path().join("save");
        std::fs::create_dir_all(&save).unwrap();
        std::fs::write(save.join("slot1"), b"first").unwrap();
        let mut store = CatalogStore::open_in_memory().unwrap();
        let mut rec = GameRecord::draft("Some Game", Kind::Game, Source::Manual, Utc::now());
        rec.install.save_folder = Some(save.display().to_string());
        rec.install.backup_saves_first = on;
        let id = store.insert(&rec, Utc::now()).unwrap().id;
        let play = Arc::new(Routines::new(
            Arc::new(Mutex::new(store)),
            RoutinesConfig {
                settings_root: t.path().join("settings"),
                saves_root: t.path().join("copies"),
                owed_file: t.path().join("owed.json"),
                user_roots: Vec::new(),
            },
            Arc::new(NoApps),
            |_| {},
        ));
        let running = Arc::new(AtomicBool::new(false));
        let r = running.clone();
        play.set_launcher_running(move |_| r.load(Ordering::SeqCst));
        World {
            t,
            play,
            id,
            running,
        }
    }

    impl World {
        fn slot(&self) -> PathBuf {
            self.t.path().join("save").join("slot1")
        }
    }

    #[test]
    fn copy_play_bring_back_and_undo() {
        let w = world(true);
        let first = w.play.copy_save_now(&w.id).unwrap().copies[0].file.clone();
        // Names carry whole seconds.
        std::thread::sleep(Duration::from_millis(1100));
        std::fs::write(w.slot(), b"second").unwrap();
        w.play.copy_after_play(&w.id);
        let v = w.play.saves(&w.id).unwrap();
        assert!(v.on && v.folder_found && !v.running);
        assert_eq!(v.copies.len(), 2);
        assert_eq!(v.copies[0].reason, Reason::AfterPlay);

        std::thread::sleep(Duration::from_millis(1100));
        let back = w.play.bring_back_save(&w.id, &first).unwrap();
        assert_eq!(std::fs::read(w.slot()).unwrap(), b"first");
        let undo = back.undo.expect("the save before it is kept");
        w.play.bring_back_save(&w.id, &undo).unwrap();
        assert_eq!(std::fs::read(w.slot()).unwrap(), b"second");
    }

    #[test]
    fn nothing_is_copied_or_swapped_while_the_game_runs() {
        let w = world(true);
        let file = w.play.copy_save_now(&w.id).unwrap().copies[0].file.clone();
        std::fs::write(w.slot(), b"live").unwrap();
        w.running.store(true, Ordering::SeqCst);
        assert!(w.play.copy_save_now(&w.id).is_err());
        let said = w.play.bring_back_save(&w.id, &file).unwrap_err();
        assert!(said.contains("Quit it first"), "{said}");
        w.play.copy_after_play(&w.id);
        assert_eq!(std::fs::read(w.slot()).unwrap(), b"live");
        assert_eq!(w.play.saves(&w.id).unwrap().copies.len(), 1);
    }

    #[test]
    fn switched_off_copies_nothing_after_play_but_still_by_hand() {
        let w = world(false);
        w.play.copy_after_play(&w.id);
        assert!(w.play.saves(&w.id).unwrap().copies.is_empty());
        assert_eq!(w.play.copy_save_now(&w.id).unwrap().copies.len(), 1);
    }

    #[test]
    fn a_file_outside_the_list_is_refused_in_plain_words() {
        let w = world(true);
        let said = w.play.bring_back_save(&w.id, r"..\..\x.zip").unwrap_err();
        assert_eq!(said, "That copy is not there any more.");
    }
}
