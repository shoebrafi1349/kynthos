//! Save backups before a launch. Same rules as the old host prep-cmd script (`kynthos-save-backup.ps1`): a folder is
//! zipped, a single file copied; nothing new when the newest backup is under 3 hours old; backups over 3 days old
//! are removed, but the newest 10 always stay. Files are named `<game>_<yyyy-mm-dd_HHMMSS>` in local time (IST), one folder per game.

use chrono::{DateTime, Local, NaiveDateTime, TimeZone};
use std::fs::File;
use std::io::{self, BufReader, BufWriter, Write};
use std::path::{Path, PathBuf};

/// The newest copies that stay however old they are.
pub const KEEP: usize = 10;

const STAMP: &str = "%Y-%m-%d_%H%M%S";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BackupPolicy {
    /// No new backup while the newest one is younger than this.
    pub throttle: chrono::Duration,
    /// Backups older than this are deleted.
    pub retention: chrono::Duration,
}

impl Default for BackupPolicy {
    fn default() -> Self {
        Self {
            throttle: chrono::Duration::hours(3),
            retention: chrono::Duration::days(3),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum BackupOutcome {
    Saved(PathBuf),
    /// The newest backup is recent enough.
    Recent(PathBuf),
    /// The save folder or file is not there (never played yet, or moved). Not an error: the game still starts.
    SourceMissing,
}

/// A game title as a file name: characters Windows refuses become `_`.
pub fn safe_file_name(name: &str) -> String {
    let s: String = name
        .trim()
        .chars()
        .map(|c| match c {
            '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*' => '_',
            c if c.is_control() => '_',
            c => c,
        })
        .collect();
    // Runs of spaces become one, as the host's backup script names them, so both write to the same folder.
    let s = s.split_whitespace().collect::<Vec<_>>().join(" ");
    let s = s.trim_end_matches(['.', ' ']).to_string();
    if s.is_empty() { "game".into() } else { s }
}

/// Backs up `source` into `root\<game>\` under the policy. `now` is passed in so tests can move time.
pub fn back_up(
    source: &Path,
    root: &Path,
    game: &str,
    now: DateTime<Local>,
    policy: BackupPolicy,
) -> io::Result<BackupOutcome> {
    if !source.exists() {
        return Ok(BackupOutcome::SourceMissing);
    }
    let name = safe_file_name(game);
    let dest = root.join(&name);
    std::fs::create_dir_all(&dest)?;
    let existing = backups_in(&dest, &name)?;

    let outcome = match existing.iter().max_by_key(|(at, _)| *at) {
        Some((at, path)) if now.naive_local() - *at < policy.throttle => {
            BackupOutcome::Recent(path.clone())
        }
        _ => BackupOutcome::Saved(write_backup(source, &dest, &name, now, "")?),
    };

    prune(&dest, &name, now, policy.retention);
    Ok(outcome)
}

/// Removes copies that are both past the newest `KEEP` and older than `retention`. Never fails the caller: a copy
/// that stays only takes space.
pub(crate) fn prune(dest: &Path, name: &str, now: DateTime<Local>, retention: chrono::Duration) {
    let cutoff = now.naive_local() - retention;
    let mut all = match backups_in(dest, name) {
        Ok(all) => all,
        Err(e) => {
            tracing::warn!("could not list {}: {e}", dest.display());
            return;
        }
    };
    all.sort_by_key(|(at, _)| std::cmp::Reverse(*at));
    for (at, path) in all.into_iter().skip(KEEP) {
        if at < cutoff
            && let Err(e) = std::fs::remove_file(&path)
        {
            tracing::warn!("could not remove old save backup {}: {e}", path.display());
        }
    }
}

/// This game's backups in `dest`, with the time in each name. Other files are left alone (and never deleted).
pub(crate) fn backups_in(dest: &Path, name: &str) -> io::Result<Vec<(NaiveDateTime, PathBuf)>> {
    let prefix = format!("{}_", name.to_lowercase());
    let mut out = Vec::new();
    for entry in std::fs::read_dir(dest)? {
        let entry = entry?;
        if !entry.file_type()?.is_file() {
            continue;
        }
        let file = entry.file_name().to_string_lossy().to_string();
        let lower = file.to_lowercase();
        let Some(rest) = lower.strip_prefix(&prefix) else {
            continue;
        };
        if rest.ends_with(".new") {
            continue;
        }
        let stamp = rest.split('.').next().unwrap_or_default();
        if let Ok(at) = NaiveDateTime::parse_from_str(stamp, STAMP) {
            out.push((at, entry.path()));
        }
    }
    Ok(out)
}

/// `tag` goes between the time and the extension (see `keeper::Reason`); empty for a copy before a launch.
pub(crate) fn write_backup(
    source: &Path,
    dest: &Path,
    name: &str,
    now: DateTime<Local>,
    tag: &str,
) -> io::Result<PathBuf> {
    let stamp = now.format(STAMP);
    let target = if source.is_dir() {
        dest.join(format!("{name}_{stamp}{tag}.zip"))
    } else {
        let ext = source
            .extension()
            .map(|e| format!(".{}", e.to_string_lossy()))
            .unwrap_or_default();
        dest.join(format!("{name}_{stamp}{tag}{ext}"))
    };
    let tmp = PathBuf::from(format!("{}.new", target.display()));
    let written = if source.is_dir() {
        zip_folder(source, &tmp)
    } else {
        std::fs::copy(source, &tmp).map(|_| ())
    };
    if let Err(e) = written.and_then(|_| std::fs::rename(&tmp, &target)) {
        let _ = std::fs::remove_file(&tmp);
        return Err(e);
    }
    Ok(target)
}

fn zip_folder(source: &Path, target: &Path) -> io::Result<()> {
    let file = File::create(target)?;
    let mut zip = zip::ZipWriter::new(BufWriter::new(file));
    let options = zip::write::SimpleFileOptions::default()
        .compression_method(zip::CompressionMethod::Deflated)
        .large_file(true);
    let mut stack = vec![source.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let mut entries: Vec<_> = std::fs::read_dir(&dir)?.collect::<io::Result<_>>()?;
        entries.sort_by_key(|e| e.file_name());
        for entry in entries {
            let path = entry.path();
            let relative = path
                .strip_prefix(source)
                .map_err(io::Error::other)?
                .to_string_lossy()
                .replace('\\', "/");
            if entry.file_type()?.is_dir() {
                zip.add_directory(format!("{relative}/"), options)
                    .map_err(io::Error::other)?;
                stack.push(path);
            } else {
                zip.start_file(relative, options)
                    .map_err(io::Error::other)?;
                io::copy(&mut BufReader::new(File::open(&path)?), &mut zip)?;
            }
        }
    }
    let mut inner = zip.finish().map_err(io::Error::other)?;
    inner.flush()?;
    inner.get_ref().sync_all()
}

/// When this game's newest backup under `root` was made (local time), if there is one.
pub fn latest_backup(root: &Path, game: &str) -> Option<NaiveDateTime> {
    let name = safe_file_name(game);
    backups_in(&root.join(&name), &name)
        .ok()?
        .into_iter()
        .map(|(at, _)| at)
        .max()
}

impl BackupPolicy {
    /// The default policy without the throttle: a backup asked for by hand is always made.
    pub fn unthrottled() -> Self {
        Self {
            throttle: chrono::Duration::zero(),
            ..Self::default()
        }
    }
}

/// Local midnight-safe constructor for tests and callers holding a naive time.
pub fn local(at: NaiveDateTime) -> DateTime<Local> {
    Local
        .from_local_datetime(&at)
        .earliest()
        .unwrap_or_else(|| Local.from_utc_datetime(&at))
}

#[cfg(test)]
mod tests {
    use super::*;

    struct TempDir(PathBuf);
    impl TempDir {
        fn new() -> Self {
            let p = std::env::temp_dir().join(format!(
                "kynthos-saves-{}-{}",
                std::process::id(),
                std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .unwrap()
                    .as_nanos()
            ));
            std::fs::create_dir_all(&p).unwrap();
            Self(p)
        }
    }
    impl Drop for TempDir {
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

    fn save_folder(dir: &Path) -> PathBuf {
        let s = dir.join("save");
        std::fs::create_dir_all(s.join("slot1")).unwrap();
        std::fs::write(s.join("profile.sl2"), b"profile").unwrap();
        std::fs::write(s.join("slot1").join("data.bin"), b"slot one").unwrap();
        s
    }

    #[test]
    fn a_folder_is_zipped_with_everything_inside() {
        let t = TempDir::new();
        let src = save_folder(&t.0);
        let out = back_up(
            &src,
            &t.0.join("backups"),
            "Elden Ring",
            at(10, 9),
            BackupPolicy::default(),
        )
        .unwrap();
        let BackupOutcome::Saved(path) = out else {
            panic!("{out:?}")
        };
        assert_eq!(
            path.file_name().unwrap(),
            "Elden Ring_2026-11-10_090000.zip"
        );
        let mut zip = zip::ZipArchive::new(File::open(&path).unwrap()).unwrap();
        let mut names: Vec<String> = (0..zip.len())
            .map(|i| zip.by_index(i).unwrap().name().to_string())
            .collect();
        names.sort();
        assert_eq!(names, ["profile.sl2", "slot1/", "slot1/data.bin"]);
        let mut s = String::new();
        io::Read::read_to_string(&mut zip.by_name("slot1/data.bin").unwrap(), &mut s).unwrap();
        assert_eq!(s, "slot one");
    }

    #[test]
    fn a_single_save_file_is_copied_with_its_extension() {
        let t = TempDir::new();
        let src = t.0.join("game.sav");
        std::fs::write(&src, b"x").unwrap();
        let out = back_up(&src, &t.0, "Hades: II", at(10, 9), BackupPolicy::default()).unwrap();
        let BackupOutcome::Saved(path) = out else {
            panic!("{out:?}")
        };
        assert_eq!(path.file_name().unwrap(), "Hades_ II_2026-11-10_090000.sav");
        assert_eq!(path.parent().unwrap().file_name().unwrap(), "Hades_ II");
    }

    #[test]
    fn a_recent_backup_is_not_repeated() {
        let t = TempDir::new();
        let src = save_folder(&t.0);
        let root = t.0.join("b");
        let p = BackupPolicy::default();
        back_up(&src, &root, "Sekiro", at(10, 9), p).unwrap();
        assert!(matches!(
            back_up(&src, &root, "Sekiro", at(10, 11), p).unwrap(),
            BackupOutcome::Recent(_)
        ));
        assert!(matches!(
            back_up(&src, &root, "Sekiro", at(10, 12), p).unwrap(),
            BackupOutcome::Saved(_)
        ));
    }

    #[test]
    fn old_backups_go_but_other_files_and_the_newest_ten_stay() {
        let t = TempDir::new();
        let src = save_folder(&t.0);
        let root = t.0.join("b");
        let p = BackupPolicy::default();
        for day in 1..=11 {
            back_up(&src, &root, "Sekiro", at(day, 9), p).unwrap();
        }
        std::fs::write(root.join("Sekiro").join("notes.txt"), b"mine").unwrap();
        std::fs::write(root.join("Sekiro").join("Sekiro_old-name.zip"), b"mine").unwrap();
        back_up(&src, &root, "Sekiro", at(12, 9), p).unwrap();
        // Twelve made, the two oldest gone.
        let mut left: Vec<String> = std::fs::read_dir(root.join("Sekiro"))
            .unwrap()
            .map(|e| e.unwrap().file_name().to_string_lossy().to_string())
            .collect();
        left.sort();
        assert_eq!(left.len(), KEEP + 2, "{left:?}");
        assert_eq!(left[0], "Sekiro_2026-11-03_090000.zip");
        assert_eq!(left[KEEP..], ["Sekiro_old-name.zip", "notes.txt"]);
    }

    #[test]
    fn a_missing_save_is_not_an_error_and_deletes_nothing() {
        let t = TempDir::new();
        let src = save_folder(&t.0);
        let root = t.0.join("b");
        back_up(&src, &root, "Sekiro", at(1, 9), BackupPolicy::default()).unwrap();
        let out = back_up(
            &t.0.join("nope"),
            &root,
            "Sekiro",
            at(9, 9),
            BackupPolicy::default(),
        )
        .unwrap();
        assert_eq!(out, BackupOutcome::SourceMissing);
        assert_eq!(std::fs::read_dir(root.join("Sekiro")).unwrap().count(), 1);
    }

    #[test]
    fn a_failed_backup_leaves_no_half_file() {
        let t = TempDir::new();
        let src = save_folder(&t.0);
        let root = t.0.join("b");
        // A folder where the zip should go makes the final rename fail.
        std::fs::create_dir_all(root.join("Sekiro").join("Sekiro_2026-11-10_090000.zip")).unwrap();
        assert!(back_up(&src, &root, "Sekiro", at(10, 9), BackupPolicy::default()).is_err());
        let names: Vec<String> = std::fs::read_dir(root.join("Sekiro"))
            .unwrap()
            .map(|e| e.unwrap().file_name().to_string_lossy().to_string())
            .collect();
        assert!(names.iter().all(|n| !n.ends_with(".new")), "{names:?}");
    }

    #[test]
    fn titles_become_safe_file_names() {
        assert_eq!(safe_file_name("NieR: Automata"), "NieR_ Automata");
        assert_eq!(safe_file_name("What? "), "What_");
        assert_eq!(safe_file_name("..."), "game");
    }

    #[test]
    fn latest_backup_finds_the_newest_and_an_unthrottled_backup_ignores_the_wait() {
        let tmp = TempDir::new();
        let save = tmp.0.join("save.dat");
        std::fs::write(&save, b"x").unwrap();
        let root = tmp.0.join("backups");
        assert_eq!(latest_backup(&root, "Hades"), None);
        let t1 = local(NaiveDateTime::parse_from_str("2026-11-12_100000", STAMP).unwrap());
        back_up(&save, &root, "Hades", t1, BackupPolicy::default()).unwrap();
        let t2 = t1 + chrono::Duration::minutes(5);
        let throttled = back_up(&save, &root, "Hades", t2, BackupPolicy::default()).unwrap();
        assert!(matches!(throttled, BackupOutcome::Recent(_)));
        let forced = back_up(&save, &root, "Hades", t2, BackupPolicy::unthrottled()).unwrap();
        assert!(matches!(forced, BackupOutcome::Saved(_)));
        assert_eq!(latest_backup(&root, "Hades"), Some(t2.naive_local()));
    }
}
