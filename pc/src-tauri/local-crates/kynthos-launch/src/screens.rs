//! "Settings for each screen": one saved copy of a game's settings file for the TV, the phone and the desk, put
//! back before a launch.
//!
//! The rules that keep the person's file safe:
//! - the live file is only ever replaced by writing a temporary file beside it and renaming it over;
//! - what was there is kept as a safety copy first;
//! - anything that fails leaves the live file as it was;
//! - a file that changed while the game was not being played (or a new game build) is never replaced until the
//!   person says so.

use chrono::{DateTime, Local, Utc};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::io::Write;
use std::path::{Path, PathBuf};

/// Safety copies kept per game.
const SAFETY_KEPT: usize = 20;

#[derive(
    Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord, Serialize, Deserialize, specta::Type,
)]
#[serde(rename_all = "lowercase")]
pub enum Screen {
    Tv,
    Phone,
    Desk,
}

impl Screen {
    pub const ALL: [Screen; 3] = [Screen::Tv, Screen::Phone, Screen::Desk];

    pub fn label(self) -> &'static str {
        match self {
            Screen::Tv => "TV",
            Screen::Phone => "Phone",
            Screen::Desk => "Desk",
        }
    }

    fn file_name(self, ext: &str) -> String {
        format!("{}.{ext}", self.label().to_ascii_lowercase())
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SavedCopy {
    pub saved_at: DateTime<Utc>,
    pub size: u64,
    pub hash: String,
    /// Saved before a game update the person has seen: kept, never put back by itself.
    #[serde(default)]
    pub old: bool,
}

/// The copy put back before the current play.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Applied {
    pub screen: Screen,
    pub hash: String,
}

/// "Keep your changes?" still waiting for an answer; the changed file is kept aside.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Ask {
    pub screen: Screen,
    pub hash: String,
}

fn yes() -> bool {
    true
}

/// Everything remembered about one game's settings.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Screens {
    #[serde(default)]
    pub file: Option<PathBuf>,
    /// Picked by the person, not found automatically.
    #[serde(default)]
    pub chosen: bool,
    #[serde(default = "yes")]
    pub put_back: bool,
    #[serde(default)]
    pub copies: BTreeMap<Screen, SavedCopy>,
    /// The live file as Kynthos last saw it at rest; anything else means it changed while not being played.
    #[serde(default)]
    pub resting: Option<String>,
    /// The game build the copies belong to.
    #[serde(default)]
    pub build: Option<String>,
    #[serde(default)]
    pub applied: Option<Applied>,
    #[serde(default)]
    pub ask: Option<Ask>,
}

impl Default for Screens {
    fn default() -> Self {
        Self {
            file: None,
            chosen: false,
            put_back: true,
            copies: BTreeMap::new(),
            resting: None,
            build: None,
            applied: None,
            ask: None,
        }
    }
}

/// What Replace and Forget undo.
#[derive(Debug, Clone)]
pub struct Undo {
    screen: Screen,
    previous: Option<SavedCopy>,
    build: Option<String>,
    resting: Option<String>,
    applied: Option<Applied>,
}

fn io_words(what: &str, path: &Path, e: std::io::Error) -> String {
    format!(
        "{what} {} did not work: {e}. Check that the file is not read-only or open in another program.",
        path.display()
    )
}

pub fn hash(bytes: &[u8]) -> String {
    Sha256::digest(bytes)
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect()
}

fn read(path: &Path) -> Result<Vec<u8>, String> {
    let meta = std::fs::symlink_metadata(path).map_err(|e| io_words("Reading", path, e))?;
    if !meta.is_file() || meta.len() > crate::finder::MAX_CHOSEN_SIZE {
        return Err(format!(
            "{} is not a settings file any more.",
            path.display()
        ));
    }
    std::fs::read(path).map_err(|e| io_words("Reading", path, e))
}

/// Writes beside the target and renames over it, so the target is either the old file or the new one.
pub fn write_atomic(target: &Path, bytes: &[u8]) -> std::io::Result<()> {
    let mut name = target.file_name().unwrap_or_default().to_os_string();
    name.push(".kynthos-new");
    let tmp = target.with_file_name(name);
    let written = (|| {
        let mut f = std::fs::File::create(&tmp)?;
        f.write_all(bytes)?;
        f.sync_all()?;
        drop(f);
        std::fs::rename(&tmp, target)
    })();
    if written.is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
    written
}

fn store(dir: &Path, name: &str, bytes: &[u8]) -> Result<(), String> {
    let target = dir.join(name);
    std::fs::create_dir_all(dir)
        .and_then(|_| write_atomic(&target, bytes))
        .map_err(|e| io_words("Saving a copy to", &target, e))
}

/// Keeps what the live file held before Kynthos replaces it.
fn safety_copy(dir: &Path, screen: Screen, bytes: &[u8]) -> Result<(), String> {
    let dir = dir.join("safety");
    let stamp = Local::now().format("%Y-%m-%d_%H%M%S%.3f");
    store(&dir, &format!("{stamp}_{}", screen.file_name("bak")), bytes)?;
    let mut all: Vec<PathBuf> = std::fs::read_dir(&dir)
        .map(|r| r.flatten().map(|e| e.path()).collect())
        .unwrap_or_default();
    all.sort();
    for old in all.iter().take(all.len().saturating_sub(SAFETY_KEPT)) {
        if let Err(e) = std::fs::remove_file(old) {
            tracing::warn!("could not remove an old safety copy {}: {e}", old.display());
        }
    }
    Ok(())
}

impl Screens {
    fn live_path(&self) -> Result<&Path, String> {
        self.file
            .as_deref()
            .ok_or_else(|| "Choose the settings file first.".into())
    }

    fn live(&self) -> Result<Vec<u8>, String> {
        read(self.live_path()?)
    }

    pub fn live_hash(&self) -> Option<String> {
        self.live().ok().map(|b| hash(&b))
    }

    /// A game update (or an edit while not playing) that the person has not decided about.
    pub fn changed_by_update(&self, live_hash: Option<&str>, build: &str) -> bool {
        let Some(live) = live_hash else {
            return false;
        };
        if !self.copies.values().any(|c| !c.old) {
            return false;
        }
        self.resting.as_deref().is_some_and(|r| r != live)
            || self.build.as_deref().is_some_and(|b| b != build)
    }

    /// Saves the live file as `screen`'s copy (also "Replace").
    pub fn save(
        &mut self,
        dir: &Path,
        screen: Screen,
        build: &str,
        now: DateTime<Utc>,
    ) -> Result<Undo, String> {
        let bytes = self.live()?;
        let undo = self.undo_point(dir, screen)?;
        store(dir, &screen.file_name("copy"), &bytes)?;
        let hash = hash(&bytes);
        self.copies.insert(
            screen,
            SavedCopy {
                saved_at: now,
                size: bytes.len() as u64,
                hash: hash.clone(),
                old: false,
            },
        );
        self.resting = Some(hash);
        // A new build makes every other copy an old one.
        if self.build.as_deref().is_some_and(|b| b != build) {
            for (s, c) in &mut self.copies {
                c.old = *s != screen;
            }
        }
        self.build = Some(build.to_string());
        self.applied = None;
        if self.ask.as_ref().is_some_and(|a| a.screen == screen) {
            self.ask = None;
        }
        Ok(undo)
    }

    /// Removes `screen`'s copy. The game's own file is not touched.
    pub fn forget(&mut self, dir: &Path, screen: Screen) -> Result<Undo, String> {
        if !self.copies.contains_key(&screen) {
            return Err(format!("There is no {} copy.", screen.label()));
        }
        let undo = self.undo_point(dir, screen)?;
        let file = dir.join(screen.file_name("copy"));
        if let Err(e) = std::fs::remove_file(&file)
            && e.kind() != std::io::ErrorKind::NotFound
        {
            return Err(io_words("Removing", &file, e));
        }
        self.copies.remove(&screen);
        Ok(undo)
    }

    fn undo_point(&self, dir: &Path, screen: Screen) -> Result<Undo, String> {
        let previous = self.copies.get(&screen).cloned();
        if previous.is_some() {
            let bytes = read(&dir.join(screen.file_name("copy")))?;
            store(dir, &screen.file_name("undo"), &bytes)?;
        }
        Ok(Undo {
            screen,
            previous,
            build: self.build.clone(),
            resting: self.resting.clone(),
            applied: self.applied.clone(),
        })
    }

    /// Puts back what Replace or Forget changed.
    pub fn undo(&mut self, dir: &Path, undo: Undo) -> Result<(), String> {
        let file = dir.join(undo.screen.file_name("copy"));
        match undo.previous {
            Some(copy) => {
                let bytes = read(&dir.join(undo.screen.file_name("undo")))?;
                store(dir, &undo.screen.file_name("copy"), &bytes)?;
                self.copies.insert(undo.screen, copy);
            }
            None => {
                if let Err(e) = std::fs::remove_file(&file)
                    && e.kind() != std::io::ErrorKind::NotFound
                {
                    return Err(io_words("Removing", &file, e));
                }
                self.copies.remove(&undo.screen);
            }
        }
        self.build = undo.build;
        self.resting = undo.resting;
        self.applied = undo.applied;
        Ok(())
    }

    /// Writes `screen`'s copy over the live file, keeping a safety copy of what was there.
    pub fn apply(&mut self, dir: &Path, screen: Screen) -> Result<(), String> {
        let saved = self
            .copies
            .get(&screen)
            .ok_or_else(|| format!("There is no {} copy yet.", screen.label()))?
            .clone();
        let copy = read(&dir.join(screen.file_name("copy")))?;
        if hash(&copy) != saved.hash {
            return Err(format!(
                "Kynthos's {} copy is damaged, so the game's file was left alone. Save it again.",
                screen.label()
            ));
        }
        let live = self.live()?;
        if hash(&live) != saved.hash {
            safety_copy(dir, screen, &live)?;
            let path = self.live_path()?;
            write_atomic(path, &copy).map_err(|e| io_words("Changing", path, e))?;
        }
        self.resting = Some(saved.hash);
        Ok(())
    }

    /// Before a launch on `screen`. Returns whether the file now holds that screen's copy and whether Kynthos
    /// trusts what it sees (no update waiting), which `after_play` needs.
    pub fn before_launch(
        &mut self,
        dir: &Path,
        screen: Option<Screen>,
        build: &str,
    ) -> (Result<bool, String>, bool) {
        self.applied = None;
        let live = self.live_hash();
        let trusted = !self.changed_by_update(live.as_deref(), build);
        let Some(screen) = screen else {
            return (Ok(false), trusted);
        };
        // An unanswered question for this screen: the person's file stays.
        let asking = self.ask.as_ref().is_some_and(|a| a.screen == screen);
        let usable = self.copies.get(&screen).is_some_and(|c| !c.old);
        if !self.put_back || !trusted || asking || !usable || live.is_none() {
            return (Ok(false), trusted);
        }
        let done = self.apply(dir, screen).map(|()| {
            self.applied = self.copies.get(&screen).map(|c| Applied {
                screen,
                hash: c.hash.clone(),
            });
            true
        });
        (done, trusted)
    }

    /// After a play: when the file differs from the copy put back, keeps the changed file aside and asks.
    /// Returns true when a new question was made.
    pub fn after_play(&mut self, dir: &Path, trusted: bool) -> Result<bool, String> {
        let applied = self.applied.take();
        if self.file.is_none() {
            return Ok(false);
        }
        let bytes = self.live()?;
        let now = hash(&bytes);
        if trusted {
            self.resting = Some(now.clone());
        }
        match applied {
            Some(a) if a.hash != now && self.copies.contains_key(&a.screen) => {
                store(dir, "pending.copy", &bytes)?;
                self.ask = Some(Ask {
                    screen: a.screen,
                    hash: now,
                });
                Ok(true)
            }
            _ => Ok(false),
        }
    }

    /// Keep: the changed file becomes the screen's copy.
    pub fn keep(&mut self, dir: &Path, now: DateTime<Utc>) -> Result<(), String> {
        let Some(ask) = self.ask.clone() else {
            return Ok(());
        };
        let bytes = read(&dir.join("pending.copy"))?;
        store(dir, &ask.screen.file_name("copy"), &bytes)?;
        self.copies.insert(
            ask.screen,
            SavedCopy {
                saved_at: now,
                size: bytes.len() as u64,
                hash: hash(&bytes),
                old: false,
            },
        );
        self.ask = None;
        Ok(())
    }

    /// Undo: the game goes back to the screen's saved copy. When the live file no longer holds the changes (another
    /// screen's copy is in), only the question is dropped.
    pub fn discard(&mut self, dir: &Path) -> Result<(), String> {
        let Some(ask) = self.ask.clone() else {
            return Ok(());
        };
        if self.live_hash().as_deref() == Some(ask.hash.as_str()) {
            self.apply(dir, ask.screen)?;
        }
        self.ask = None;
        Ok(())
    }

    /// "Use the new one": the updated file stays, old copies are kept and nothing is swapped until a new save.
    pub fn use_new(&mut self, build: &str) {
        for c in self.copies.values_mut() {
            c.old = true;
        }
        self.resting = self.live_hash();
        self.build = Some(build.to_string());
        self.ask = None;
    }

    /// "Put mine back": the last used screen's copy (else the desk's, else any) replaces the changed file.
    pub fn put_mine(&mut self, dir: &Path, build: &str) -> Result<Screen, String> {
        let current = |s: &Screen| self.copies.get(s).is_some_and(|c| !c.old);
        let screen = self
            .copies
            .iter()
            .filter(|(_, c)| !c.old)
            .find(|(_, c)| Some(&c.hash) == self.resting.as_ref())
            .map(|(s, _)| *s)
            .or_else(|| current(&Screen::Desk).then_some(Screen::Desk))
            .or_else(|| Screen::ALL.into_iter().find(current))
            .ok_or("There is no saved copy to put back.")?;
        self.apply(dir, screen)?;
        self.build = Some(build.to_string());
        Ok(screen)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::TempDir;

    struct Game {
        t: TempDir,
        live: PathBuf,
        dir: PathBuf,
        s: Screens,
    }

    fn game() -> Game {
        let t = TempDir::new("screens");
        let live = t.file("game/settings.ini", "desk");
        let dir = t.path().join("copies");
        let s = Screens {
            file: Some(live.clone()),
            ..Screens::default()
        };
        Game { t, live, dir, s }
    }

    impl Game {
        fn set(&self, text: &str) {
            std::fs::write(&self.live, text).unwrap();
        }
        fn text(&self) -> String {
            std::fs::read_to_string(&self.live).unwrap()
        }
        fn save(&mut self, screen: Screen, text: &str) {
            self.set(text);
            self.s.save(&self.dir, screen, "b1", Utc::now()).unwrap();
        }
    }

    #[test]
    fn the_copy_for_the_screen_is_put_back_and_the_old_file_kept() {
        let mut g = game();
        g.save(Screen::Desk, "desk");
        g.save(Screen::Tv, "tv");
        let (done, trusted) = g.s.before_launch(&g.dir, Some(Screen::Desk), "b1");
        assert!(done.unwrap() && trusted);
        assert_eq!(g.text(), "desk");
        assert_eq!(std::fs::read_dir(g.dir.join("safety")).unwrap().count(), 1);
        // No leftover temporary file beside the game's file.
        assert_eq!(
            std::fs::read_dir(g.t.path().join("game")).unwrap().count(),
            1
        );
    }

    #[test]
    fn an_unknown_screen_or_the_switch_off_changes_nothing() {
        let mut g = game();
        g.save(Screen::Desk, "desk");
        g.save(Screen::Tv, "tv");
        assert!(!g.s.before_launch(&g.dir, None, "b1").0.unwrap());
        assert!(
            !g.s.before_launch(&g.dir, Some(Screen::Phone), "b1")
                .0
                .unwrap()
        );
        g.s.put_back = false;
        assert!(
            !g.s.before_launch(&g.dir, Some(Screen::Desk), "b1")
                .0
                .unwrap()
        );
        assert_eq!(g.text(), "tv");
    }

    #[test]
    fn a_file_changed_outside_a_play_or_a_new_build_is_not_replaced() {
        for (text, build) in [("patched", "b1"), ("tv", "b2")] {
            let mut g = game();
            g.save(Screen::Desk, "desk");
            g.save(Screen::Tv, "tv");
            g.set(text);
            let (done, trusted) = g.s.before_launch(&g.dir, Some(Screen::Desk), build);
            assert!(!done.unwrap() && !trusted);
            assert_eq!(g.text(), text);
            // Playing anyway does not hide the warning.
            g.s.after_play(&g.dir, trusted).unwrap();
            let live = g.s.live_hash();
            assert!(g.s.changed_by_update(live.as_deref(), build));
        }
    }

    #[test]
    fn use_the_new_one_keeps_it_and_stops_swapping_until_a_save() {
        let mut g = game();
        g.save(Screen::Desk, "desk");
        g.set("patched");
        g.s.use_new("b2");
        assert!(!g.s.changed_by_update(g.s.live_hash().as_deref(), "b2"));
        assert!(
            !g.s.before_launch(&g.dir, Some(Screen::Desk), "b2")
                .0
                .unwrap()
        );
        assert!(g.s.copies[&Screen::Desk].old);
        g.s.save(&g.dir, Screen::Desk, "b2", Utc::now()).unwrap();
        assert!(!g.s.copies[&Screen::Desk].old);
    }

    #[test]
    fn put_mine_back_restores_the_copy_and_keeps_the_new_file_aside() {
        let mut g = game();
        g.save(Screen::Desk, "desk");
        g.set("patched");
        assert_eq!(g.s.put_mine(&g.dir, "b2").unwrap(), Screen::Desk);
        assert_eq!(g.text(), "desk");
        assert!(!g.s.changed_by_update(g.s.live_hash().as_deref(), "b2"));
        assert_eq!(std::fs::read_dir(g.dir.join("safety")).unwrap().count(), 1);
    }

    #[test]
    fn a_change_while_playing_asks_and_keep_or_undo_answers() {
        for keep in [true, false] {
            let mut g = game();
            g.save(Screen::Tv, "tv");
            g.s.before_launch(&g.dir, Some(Screen::Tv), "b1").0.unwrap();
            g.set("tv louder");
            assert!(g.s.after_play(&g.dir, true).unwrap());
            // Unanswered: the next TV launch leaves the person's file.
            assert!(!g.s.before_launch(&g.dir, Some(Screen::Tv), "b1").0.unwrap());
            assert_eq!(g.text(), "tv louder");
            if keep {
                g.s.keep(&g.dir, Utc::now()).unwrap();
                assert_eq!(g.s.copies[&Screen::Tv].hash, hash(b"tv louder"));
                assert_eq!(g.text(), "tv louder");
            } else {
                g.s.discard(&g.dir).unwrap();
                assert_eq!(g.text(), "tv");
            }
            assert!(g.s.ask.is_none());
        }
    }

    #[test]
    fn keep_still_works_after_another_screen_was_put_in() {
        let mut g = game();
        g.save(Screen::Desk, "desk");
        g.save(Screen::Tv, "tv");
        g.s.before_launch(&g.dir, Some(Screen::Tv), "b1").0.unwrap();
        g.set("tv louder");
        g.s.after_play(&g.dir, true).unwrap();
        g.s.before_launch(&g.dir, Some(Screen::Desk), "b1")
            .0
            .unwrap();
        assert_eq!(g.text(), "desk");
        g.s.keep(&g.dir, Utc::now()).unwrap();
        assert_eq!(g.s.copies[&Screen::Tv].hash, hash(b"tv louder"));
        assert_eq!(g.text(), "desk");
    }

    #[test]
    fn replace_and_forget_can_be_undone() {
        let mut g = game();
        g.save(Screen::Tv, "first");
        let before = g.s.clone();
        g.set("second");
        let undo = g.s.save(&g.dir, Screen::Tv, "b1", Utc::now()).unwrap();
        g.s.undo(&g.dir, undo).unwrap();
        assert_eq!(g.s, before);
        assert_eq!(
            std::fs::read_to_string(g.dir.join("tv.copy")).unwrap(),
            "first"
        );
        let undo = g.s.forget(&g.dir, Screen::Tv).unwrap();
        assert!(g.s.copies.is_empty());
        g.s.undo(&g.dir, undo).unwrap();
        assert_eq!(g.s, before);
    }

    #[test]
    fn a_damaged_or_missing_copy_leaves_the_live_file_alone() {
        let mut g = game();
        g.save(Screen::Tv, "tv");
        g.set("mine");
        g.s.resting = Some(hash(b"mine"));
        std::fs::write(g.dir.join("tv.copy"), "broken").unwrap();
        assert!(g.s.before_launch(&g.dir, Some(Screen::Tv), "b1").0.is_err());
        assert_eq!(g.text(), "mine");
        std::fs::remove_file(g.dir.join("tv.copy")).unwrap();
        assert!(g.s.apply(&g.dir, Screen::Tv).is_err());
        assert_eq!(g.text(), "mine");
    }
}
