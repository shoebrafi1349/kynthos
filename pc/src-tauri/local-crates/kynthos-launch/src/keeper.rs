//! Save keeper: the list of a game's save copies, a copy after the game closes, and "Bring back".
//!
//! Works on the same folder and file names as `saves`, so copies made before this module show in the list too.
//! A copy's reason sits between the time and the extension (`Hades_2026-11-10_090000.after.zip`).
//! Bring back never touches the live save until the chosen copy is fully unpacked and checked and the current save
//! has its own copy. The caller makes sure the game is not running.

use crate::saves::{BackupPolicy, backups_in, prune, safe_file_name, write_backup};
use chrono::{DateTime, Local, NaiveDateTime};
use serde::Serialize;
use std::fs::File;
use std::io::{self, BufReader, BufWriter, Write};
use std::path::{Path, PathBuf};
use std::time::SystemTime;

/// Why a copy was made. Untagged copies are the ones made before a launch.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, specta::Type)]
#[serde(rename_all = "snake_case")]
pub enum Reason {
    BeforePlay,
    AfterPlay,
    /// The save as it was just before another copy was brought back.
    BeforeBringBack,
}

impl Reason {
    fn tag(self) -> &'static str {
        match self {
            Self::BeforePlay => "",
            Self::AfterPlay => ".after",
            Self::BeforeBringBack => ".undo",
        }
    }

    fn of(file: &str) -> Self {
        // `<game>_<stamp><tag>.<ext>`: a game title may hold dots, so only the end of the name counts.
        let stem = file.rsplit_once('.').map_or(file, |(stem, _)| stem);
        for reason in [Self::AfterPlay, Self::BeforeBringBack] {
            if stem.ends_with(reason.tag()) || file.ends_with(reason.tag()) {
                return reason;
            }
        }
        Self::BeforePlay
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SaveCopy {
    /// File name inside the game's folder; what `bring_back` takes.
    pub file: String,
    pub at: NaiveDateTime,
    pub bytes: u64,
    pub reason: Reason,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AfterPlay {
    Saved(String),
    /// Nothing in the save changed since the newest copy.
    Unchanged,
    SourceMissing,
}

#[derive(Debug, thiserror::Error)]
pub enum KeeperError {
    #[error("that copy is not there any more")]
    CopyMissing,
    #[error("that copy is damaged, so nothing was changed")]
    CopyDamaged,
    #[error("the save folder is a link to another place, so nothing was changed")]
    SourceIsLink,
    #[error("the current save could not be copied first, so nothing was changed: {0}")]
    SafetyCopy(io::Error),
    #[error("the save is in use, so nothing was changed. Close the game and try again")]
    InUse,
    #[error(
        "the save could not be put in place. The old one is safe in {}", .0.display()
    )]
    HalfDone(PathBuf),
    #[error(transparent)]
    Io(#[from] io::Error),
}

/// What `bring_back` did. `undo` is the copy that puts the previous save back; `None` when there was no save.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BroughtBack {
    pub undo: Option<String>,
}

/// This game's copies, newest first.
pub fn copies(root: &Path, game: &str) -> io::Result<Vec<SaveCopy>> {
    let name = safe_file_name(game);
    let dir = root.join(&name);
    if !dir.is_dir() {
        return Ok(Vec::new());
    }
    let mut out = Vec::new();
    for (at, path) in backups_in(&dir, &name)? {
        let file = path
            .file_name()
            .unwrap_or_default()
            .to_string_lossy()
            .to_string();
        out.push(SaveCopy {
            at,
            bytes: std::fs::metadata(&path)?.len(),
            reason: Reason::of(&file),
            file,
        });
    }
    out.sort_by(|a, b| b.at.cmp(&a.at).then_with(|| b.file.cmp(&a.file)));
    Ok(out)
}

/// A copy once the game has closed. Skipped when no save file is newer than the newest copy.
pub fn copy_after_play(
    source: &Path,
    root: &Path,
    game: &str,
    now: DateTime<Local>,
) -> io::Result<AfterPlay> {
    if !source.exists() {
        return Ok(AfterPlay::SourceMissing);
    }
    let name = safe_file_name(game);
    let dest = root.join(&name);
    std::fs::create_dir_all(&dest)?;
    let newest = backups_in(&dest, &name)?
        .into_iter()
        .max_by_key(|(at, _)| *at);
    if let Some((_, path)) = newest
        && let (Some(saved), copied) = (
            newest_change(source)?,
            std::fs::metadata(&path)?.modified()?,
        )
        && saved <= copied
    {
        return Ok(AfterPlay::Unchanged);
    }
    let path = write_backup(source, &dest, &name, now, Reason::AfterPlay.tag())?;
    prune(&dest, &name, now, BackupPolicy::default().retention);
    Ok(AfterPlay::Saved(file_name(&path)))
}

/// Puts `file` (from `copies`) back as the live save. The current save is copied first, so it can be undone by
/// bringing back the copy named in the answer.
pub fn bring_back(
    source: &Path,
    root: &Path,
    game: &str,
    file: &str,
    now: DateTime<Local>,
) -> Result<BroughtBack, KeeperError> {
    let name = safe_file_name(game);
    let dir = root.join(&name);
    // Only a name from this game's own list is taken, so a caller cannot point at another file.
    let chosen = copies(root, game)?
        .into_iter()
        .find(|c| c.file == file)
        .map(|c| dir.join(c.file))
        .ok_or(KeeperError::CopyMissing)?;

    let live = match std::fs::symlink_metadata(source) {
        Ok(m) if is_link(&m) => return Err(KeeperError::SourceIsLink),
        Ok(m) => Some(m),
        Err(e) if e.kind() == io::ErrorKind::NotFound => None,
        Err(e) => return Err(e.into()),
    };
    let folder = match &live {
        Some(m) => m.is_dir(),
        // No live save to go by: a copied file keeps the save's own extension, a folder is always a zip.
        None => {
            source.extension().map(|e| e.to_ascii_lowercase())
                != chosen.extension().map(|e| e.to_ascii_lowercase())
        }
    };

    let fresh = beside(source, "kynthos-new")?;
    let old = beside(source, "kynthos-old")?;
    if let Some(parent) = source.parent() {
        std::fs::create_dir_all(parent)?;
    }
    clear(&fresh)?;
    // Left by a run that was cut off between the two renames: it is the live save, so it is never deleted here.
    if old.exists() {
        return Err(KeeperError::HalfDone(old));
    }

    let unpacked = if folder {
        unzip(&chosen, &fresh)
    } else {
        std::fs::copy(&chosen, &fresh)
            .map(|_| ())
            .map_err(KeeperError::from)
    };
    if let Err(e) = unpacked {
        let _ = clear(&fresh);
        return Err(e);
    }

    let undo = if live.is_some() {
        match write_backup(source, &dir, &name, now, Reason::BeforeBringBack.tag()) {
            Ok(p) => Some(file_name(&p)),
            Err(e) => {
                let _ = clear(&fresh);
                return Err(KeeperError::SafetyCopy(e));
            }
        }
    } else {
        None
    };

    if live.is_some() && std::fs::rename(source, &old).is_err() {
        let _ = clear(&fresh);
        return Err(KeeperError::InUse);
    }
    if std::fs::rename(&fresh, source).is_err() {
        if live.is_some() && std::fs::rename(&old, source).is_err() {
            return Err(KeeperError::HalfDone(old));
        }
        let _ = clear(&fresh);
        return Err(KeeperError::InUse);
    }
    // The old save has its copy by now, so a leftover here only takes space.
    if let Err(e) = clear(&old) {
        tracing::warn!("could not remove {}: {e}", old.display());
    }
    Ok(BroughtBack { undo })
}

fn file_name(p: &Path) -> String {
    p.file_name()
        .unwrap_or_default()
        .to_string_lossy()
        .to_string()
}

/// A folder link (symlink or junction): renaming it would move the link, not the save.
fn is_link(m: &std::fs::Metadata) -> bool {
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        const REPARSE_POINT: u32 = 0x400;
        // OneDrive files are reparse points too, but only links report as symlinks to Rust.
        m.file_type().is_symlink() || (m.is_dir() && m.file_attributes() & REPARSE_POINT != 0)
    }
    #[cfg(not(windows))]
    m.file_type().is_symlink()
}

/// `<save>.<tag>` next to the save, so the final rename stays on one drive.
fn beside(source: &Path, tag: &str) -> io::Result<PathBuf> {
    let name = source
        .file_name()
        .ok_or_else(|| io::Error::other("the save folder is a whole drive"))?;
    Ok(source.with_file_name(format!("{}.{tag}", name.to_string_lossy())))
}

fn clear(p: &Path) -> io::Result<()> {
    match std::fs::symlink_metadata(p) {
        Ok(m) if m.is_dir() => std::fs::remove_dir_all(p),
        Ok(_) => std::fs::remove_file(p),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(e),
    }
}

/// The latest change of any file in the save; `None` for an empty folder.
fn newest_change(source: &Path) -> io::Result<Option<SystemTime>> {
    let m = std::fs::metadata(source)?;
    if m.is_file() {
        return m.modified().map(Some);
    }
    let mut newest = None;
    let mut stack = vec![source.to_path_buf()];
    while let Some(dir) = stack.pop() {
        // The folder's own time covers deleted and renamed files.
        newest = newest.max(Some(std::fs::metadata(&dir)?.modified()?));
        for entry in std::fs::read_dir(&dir)? {
            let entry = entry?;
            if entry.file_type()?.is_dir() {
                stack.push(entry.path());
            } else {
                newest = newest.max(Some(entry.metadata()?.modified()?));
            }
        }
    }
    Ok(newest)
}

/// Unpacks a copy into `target`. Reading every entry to its end also checks its checksum.
fn unzip(zip: &Path, target: &Path) -> Result<(), KeeperError> {
    let mut zip = zip::ZipArchive::new(BufReader::new(File::open(zip)?))
        .map_err(|_| KeeperError::CopyDamaged)?;
    std::fs::create_dir_all(target)?;
    for i in 0..zip.len() {
        let mut entry = zip.by_index(i).map_err(|_| KeeperError::CopyDamaged)?;
        // `enclosed_name` refuses names that would land outside the folder.
        let relative = entry.enclosed_name().ok_or(KeeperError::CopyDamaged)?;
        let path = target.join(relative);
        if entry.is_dir() {
            std::fs::create_dir_all(&path)?;
            continue;
        }
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let mut out = BufWriter::new(File::create(&path)?);
        io::copy(&mut entry, &mut out).map_err(|e| match e.kind() {
            io::ErrorKind::InvalidData
            | io::ErrorKind::InvalidInput
            | io::ErrorKind::UnexpectedEof => KeeperError::CopyDamaged,
            _ if e.raw_os_error().is_none() => KeeperError::CopyDamaged,
            _ => KeeperError::Io(e),
        })?;
        out.flush()?;
        out.get_ref().sync_all()?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::saves::{BackupPolicy, back_up, local};
    use std::time::Duration;

    struct Temp(PathBuf);
    impl Temp {
        fn new(name: &str) -> Self {
            let p =
                std::env::temp_dir().join(format!("kynthos-keeper-{name}-{}", std::process::id()));
            let _ = std::fs::remove_dir_all(&p);
            std::fs::create_dir_all(&p).unwrap();
            Self(p)
        }
        fn root(&self) -> PathBuf {
            self.0.join("copies")
        }
        fn save(&self, text: &str) -> PathBuf {
            let s = self.0.join("save");
            std::fs::create_dir_all(s.join("slot1")).unwrap();
            std::fs::write(s.join("slot1").join("data.bin"), text).unwrap();
            s
        }
    }
    impl Drop for Temp {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    fn at(day: u32, hour: u32) -> DateTime<Local> {
        local(
            chrono::NaiveDate::from_ymd_opt(2026, 11, day)
                .unwrap()
                .and_hms_opt(hour, 0, 0)
                .unwrap(),
        )
    }
    fn read(s: &Path) -> String {
        std::fs::read_to_string(s.join("slot1").join("data.bin")).unwrap()
    }
    fn first_copy(t: &Temp, source: &Path, day: u32) -> String {
        back_up(
            source,
            &t.root(),
            "Hades 1.5",
            at(day, 9),
            BackupPolicy::unthrottled(),
        )
        .unwrap();
        copies(&t.root(), "Hades 1.5").unwrap()[0].file.clone()
    }
    /// Nothing half-made is left next to the save.
    fn tidy(t: &Temp) -> bool {
        std::fs::read_dir(&t.0).unwrap().all(|e| {
            !e.unwrap()
                .file_name()
                .to_string_lossy()
                .contains(".kynthos-")
        })
    }

    #[test]
    fn copies_are_listed_newest_first_with_their_reason() {
        let t = Temp::new("list");
        let s = t.save("one");
        assert!(copies(&t.root(), "Hades 1.5").unwrap().is_empty());
        first_copy(&t, &s, 9);
        std::thread::sleep(Duration::from_millis(30));
        t.save("two");
        let after = copy_after_play(&s, &t.root(), "Hades 1.5", at(10, 9)).unwrap();
        assert_eq!(
            after,
            AfterPlay::Saved("Hades 1.5_2026-11-10_090000.after.zip".into())
        );
        let all = copies(&t.root(), "Hades 1.5").unwrap();
        let reasons: Vec<Reason> = all.iter().map(|c| c.reason).collect();
        assert_eq!(reasons, [Reason::AfterPlay, Reason::BeforePlay]);
        assert!(all.iter().all(|c| c.bytes > 0));
    }

    #[test]
    fn an_unchanged_save_is_not_copied_again() {
        let t = Temp::new("same");
        let s = t.save("one");
        std::thread::sleep(Duration::from_millis(30));
        first_copy(&t, &s, 9);
        let again = copy_after_play(&s, &t.root(), "Hades 1.5", at(9, 10)).unwrap();
        assert_eq!(again, AfterPlay::Unchanged);
        std::thread::sleep(Duration::from_millis(30));
        std::fs::remove_file(s.join("slot1").join("data.bin")).unwrap();
        let gone = copy_after_play(&s, &t.root(), "Hades 1.5", at(9, 11)).unwrap();
        assert!(
            matches!(gone, AfterPlay::Saved(_)),
            "a deleted file is a change"
        );
        let missing = copy_after_play(&t.0.join("no"), &t.root(), "Hades 1.5", at(9, 12)).unwrap();
        assert_eq!(missing, AfterPlay::SourceMissing);
    }

    #[test]
    fn bringing_back_swaps_the_save_and_can_be_undone() {
        let t = Temp::new("swap");
        let s = t.save("old");
        let old = first_copy(&t, &s, 1);
        t.save("new");
        std::fs::write(s.join("extra.txt"), "added later").unwrap();

        let done = bring_back(&s, &t.root(), "Hades 1.5", &old, at(10, 9)).unwrap();
        assert_eq!(read(&s), "old");
        assert!(
            !s.join("extra.txt").exists(),
            "the save is exactly the old one"
        );
        assert!(tidy(&t));
        // The chosen copy is nine days old, past the normal three: it must still be there.
        assert!(
            copies(&t.root(), "Hades 1.5")
                .unwrap()
                .iter()
                .any(|c| c.file == old)
        );

        let undo = done.undo.unwrap();
        bring_back(&s, &t.root(), "Hades 1.5", &undo, at(10, 10)).unwrap();
        assert_eq!(read(&s), "new");
        assert!(s.join("extra.txt").exists());
    }

    #[test]
    fn a_single_file_save_comes_back_too_and_so_does_a_lost_one() {
        let t = Temp::new("file");
        let s = t.0.join("game.sav");
        std::fs::write(&s, "old").unwrap();
        let old = first_copy(&t, &s, 1);
        std::fs::write(&s, "new").unwrap();
        bring_back(&s, &t.root(), "Hades 1.5", &old, at(2, 9)).unwrap();
        assert_eq!(std::fs::read_to_string(&s).unwrap(), "old");

        std::fs::remove_file(&s).unwrap();
        let done = bring_back(&s, &t.root(), "Hades 1.5", &old, at(3, 9)).unwrap();
        assert_eq!(done.undo, None);
        assert_eq!(std::fs::read_to_string(&s).unwrap(), "old");
    }

    #[test]
    fn a_lost_save_folder_comes_back() {
        let t = Temp::new("lost");
        let s = t.save("old");
        let old = first_copy(&t, &s, 1);
        std::fs::remove_dir_all(&s).unwrap();
        bring_back(&s, &t.root(), "Hades 1.5", &old, at(2, 9)).unwrap();
        assert_eq!(read(&s), "old");
    }

    #[test]
    fn a_damaged_copy_changes_nothing() {
        let t = Temp::new("damaged");
        let s = t.save("live");
        let file = first_copy(&t, &s, 1);
        let path = t.root().join("Hades 1.5").join(&file);
        let whole = std::fs::read(&path).unwrap();

        std::fs::write(&path, &whole[..whole.len() / 2]).unwrap();
        let cut = bring_back(&s, &t.root(), "Hades 1.5", &file, at(2, 9));
        assert!(matches!(cut, Err(KeeperError::CopyDamaged)), "{cut:?}");

        // One wrong byte inside the packed data: only the checksum tells.
        let mut wrong = whole.clone();
        let data = {
            let mut z = zip::ZipArchive::new(File::open(&path).unwrap());
            assert!(z.is_err(), "still the cut-off file");
            std::fs::write(&path, &whole).unwrap();
            z = zip::ZipArchive::new(File::open(&path).unwrap());
            z.unwrap().by_name("slot1/data.bin").unwrap().data_start()
        };
        wrong[usize::try_from(data).unwrap() + 1] ^= 0x04;
        std::fs::write(&path, &wrong).unwrap();
        let bad = bring_back(&s, &t.root(), "Hades 1.5", &file, at(2, 9));
        assert!(matches!(bad, Err(KeeperError::CopyDamaged)), "{bad:?}");
        assert_eq!(read(&s), "live");
        assert!(tidy(&t));
    }

    #[test]
    fn a_copy_cannot_write_outside_the_save_folder() {
        let t = Temp::new("outside");
        let s = t.save("live");
        let dir = t.root().join("Hades 1.5");
        std::fs::create_dir_all(&dir).unwrap();
        let file = "Hades 1.5_2026-11-01_090000.zip";
        let mut z = zip::ZipWriter::new(File::create(dir.join(file)).unwrap());
        z.start_file(
            "../../escaped.txt",
            zip::write::SimpleFileOptions::default(),
        )
        .unwrap();
        z.write_all(b"x").unwrap();
        z.finish().unwrap();
        let r = bring_back(&s, &t.root(), "Hades 1.5", file, at(2, 9));
        assert!(matches!(r, Err(KeeperError::CopyDamaged)), "{r:?}");
        assert!(!t.0.join("escaped.txt").exists());
        assert_eq!(read(&s), "live");
    }

    #[test]
    fn only_a_name_from_the_list_is_taken() {
        let t = Temp::new("names");
        let s = t.save("live");
        first_copy(&t, &s, 1);
        std::fs::write(t.0.join("other.zip"), "x").unwrap();
        for name in ["..\\..\\other.zip", "../../other.zip", "", "notes.txt"] {
            let r = bring_back(&s, &t.root(), "Hades 1.5", name, at(2, 9));
            assert!(matches!(r, Err(KeeperError::CopyMissing)), "{name}: {r:?}");
        }
    }

    #[cfg(windows)]
    #[test]
    fn a_save_that_is_in_use_stays_as_it_is() {
        use std::os::windows::fs::OpenOptionsExt;
        let t = Temp::new("busy");
        let s = t.save("old");
        let old = first_copy(&t, &s, 1);
        t.save("live");
        // Open for reading, sharing reads only: the copy works, moving the folder does not.
        let held = std::fs::OpenOptions::new()
            .read(true)
            .share_mode(1)
            .open(s.join("slot1").join("data.bin"))
            .unwrap();
        let r = bring_back(&s, &t.root(), "Hades 1.5", &old, at(2, 9));
        assert!(matches!(r, Err(KeeperError::InUse)), "{r:?}");
        drop(held);
        assert_eq!(read(&s), "live");
        assert!(tidy(&t));
    }

    #[test]
    fn a_save_left_aside_by_a_cut_off_run_is_never_deleted() {
        let t = Temp::new("cut");
        let s = t.save("old");
        let old = first_copy(&t, &s, 1);
        std::fs::rename(&s, t.0.join("save.kynthos-old")).unwrap();
        let r = bring_back(&s, &t.root(), "Hades 1.5", &old, at(2, 9));
        assert!(matches!(r, Err(KeeperError::HalfDone(_))), "{r:?}");
        assert!(t.0.join("save.kynthos-old").exists());
    }
}
