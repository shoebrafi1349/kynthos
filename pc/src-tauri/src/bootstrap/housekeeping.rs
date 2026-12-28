//! Daily upkeep: a zip of Kynthos's own data (settings, Apollo links, paired
//! devices, library, download queue), kept for a week.
//!
//! The backups go next to the install folder (D:\Software\Kynthos-backups),
//! i.e. on a different drive from the data on C:, so one failed drive does
//! not take the backups with it. Build-folder copies keep theirs in local app
//! data instead.

use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::Duration;
use tracing::{info, warn};

const KEEP_DAYS: usize = 7;
const CHECK_EVERY: Duration = Duration::from_secs(60 * 60);
const PREFIX: &str = "kynthos-";

/// Folders and files under the config dir worth keeping. Logs and sitemaps
/// are left out: they are large and rebuilt on their own.
const INCLUDE: &[&str] = &[
    "apollo",
    "settings",
    "library",
    "remote",
    "themes",
    "torrentConfig",
    "config.json",
    "manager.json",
];

fn config_dir() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id())
}

/// Outside the program folder (only administrators may write there) and outside the
/// app-id folders, so removing the app's data does not take the backups with it.
pub fn backup_dir() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .data_local_dir()
        .join("Kynthos-backups")
}

fn name_for(date: chrono::NaiveDate) -> String {
    format!("{PREFIX}{}.zip", date.format("%Y-%m-%d"))
}

fn add_dir(
    zip: &mut zip::ZipWriter<std::fs::File>,
    root: &Path,
    dir: &Path,
) -> std::io::Result<()> {
    let options = zip::write::SimpleFileOptions::default()
        .compression_method(zip::CompressionMethod::Deflated);
    for entry in std::fs::read_dir(dir)?.flatten() {
        let path = entry.path();
        let rel = path
            .strip_prefix(root)
            .unwrap_or(&path)
            .to_string_lossy()
            .replace('\\', "/");
        if path.is_dir() {
            add_dir(zip, root, &path)?;
        } else if let Ok(bytes) = std::fs::read(&path) {
            zip.start_file(rel, options)
                .map_err(std::io::Error::other)?;
            zip.write_all(&bytes)?;
        }
    }
    Ok(())
}

/// Writes today's backup (if missing) and prunes old ones. Returns its path.
pub fn back_up(
    source: &Path,
    dest_dir: &Path,
    today: chrono::NaiveDate,
) -> std::io::Result<Option<PathBuf>> {
    std::fs::create_dir_all(dest_dir)?;
    let dest = dest_dir.join(name_for(today));
    if dest.exists() {
        return Ok(None);
    }
    let tmp = dest.with_extension("zip.new");
    {
        let file = std::fs::File::create(&tmp)?;
        let mut zip = zip::ZipWriter::new(file);
        let options = zip::write::SimpleFileOptions::default()
            .compression_method(zip::CompressionMethod::Deflated);
        for name in INCLUDE {
            let path = source.join(name);
            if path.is_dir() {
                add_dir(&mut zip, source, &path)?;
            } else if let Ok(bytes) = std::fs::read(&path) {
                zip.start_file(*name, options)
                    .map_err(std::io::Error::other)?;
                zip.write_all(&bytes)?;
            }
        }
        zip.finish().map_err(std::io::Error::other)?;
    }
    std::fs::rename(&tmp, &dest)?;
    prune(dest_dir, KEEP_DAYS);
    Ok(Some(dest))
}

/// Keeps the newest `keep` backups (names sort by date).
pub fn prune(dir: &Path, keep: usize) {
    let mut backups: Vec<PathBuf> = std::fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.path())
        .filter(|p| {
            p.file_name()
                .and_then(|n| n.to_str())
                .is_some_and(|n| n.starts_with(PREFIX) && n.ends_with(".zip"))
        })
        .collect();
    backups.sort();
    let excess = backups.len().saturating_sub(keep);
    for old in backups.into_iter().take(excess) {
        if let Err(e) = std::fs::remove_file(&old) {
            warn!("Could not remove old backup {old:?}: {e}");
        }
    }
}

/// Backs up once a day, checking hourly so a sleeping laptop catches up.
pub fn spawn() {
    std::thread::spawn(|| {
        loop {
            let today = chrono::Local::now().date_naive();
            match back_up(&config_dir(), &backup_dir(), today) {
                Ok(Some(path)) => info!("Kynthos data backed up to {}", path.display()),
                Ok(None) => {}
                Err(e) => warn!("Kynthos backup failed: {e}"),
            }
            std::thread::sleep(CHECK_EVERY);
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Read;

    fn temp(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("kynthos-test-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn backup_holds_the_settings_but_not_logs_and_runs_once_a_day() {
        let src = temp("src");
        std::fs::create_dir_all(src.join("remote")).unwrap();
        std::fs::write(src.join("remote/devices.json"), b"{\"devices\":[]}").unwrap();
        std::fs::write(src.join("manager.json"), b"[]").unwrap();
        std::fs::create_dir_all(src.join("logs")).unwrap();
        std::fs::write(src.join("logs/app.log"), b"noise").unwrap();
        let dest = temp("dest");
        let day = chrono::NaiveDate::from_ymd_opt(2026, 10, 1).unwrap();

        let zip_path = back_up(&src, &dest, day).unwrap().unwrap();
        assert_eq!(zip_path.file_name().unwrap(), "kynthos-2026-10-01.zip");
        let mut archive = zip::ZipArchive::new(std::fs::File::open(&zip_path).unwrap()).unwrap();
        let names: Vec<String> = archive.file_names().map(String::from).collect();
        assert!(
            names.contains(&"remote/devices.json".to_string()),
            "{names:?}"
        );
        assert!(names.contains(&"manager.json".to_string()));
        assert!(!names.iter().any(|n| n.starts_with("logs")));
        let mut body = String::new();
        archive
            .by_name("manager.json")
            .unwrap()
            .read_to_string(&mut body)
            .unwrap();
        assert_eq!(body, "[]");

        assert!(
            back_up(&src, &dest, day).unwrap().is_none(),
            "second run the same day is skipped"
        );
    }

    #[test]
    fn only_the_newest_week_is_kept() {
        let dir = temp("prune");
        for d in 1..=10 {
            std::fs::write(dir.join(format!("kynthos-2026-09-{d:02}.zip")), b"x").unwrap();
        }
        std::fs::write(dir.join("unrelated.zip"), b"x").unwrap();
        prune(&dir, KEEP_DAYS);
        let mut left: Vec<String> = std::fs::read_dir(&dir)
            .unwrap()
            .flatten()
            .map(|e| e.file_name().to_string_lossy().into_owned())
            .collect();
        left.sort();
        assert_eq!(left.len(), KEEP_DAYS + 1);
        assert_eq!(left.first().unwrap(), "kynthos-2026-09-04.zip");
        assert!(left.contains(&"unrelated.zip".to_string()));
    }
}
