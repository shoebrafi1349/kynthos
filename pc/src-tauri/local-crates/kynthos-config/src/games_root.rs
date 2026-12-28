//! The one place that decides which folder holds the installed games.
//!
//! Order: the app setting (`install_path`) when it is set; else, on a PC that
//! already keeps its games in a `Games` folder on a drive other than the system
//! drive (an existing install), that folder; else a `Games` folder on the fixed drive with the most free
//! space. The folder is created on first use (`ensure_games_root`).

use std::path::{Path, PathBuf};

use super::settings::commands::get_installation_settings;

/// Name of the games folder Kynthos creates on a drive.
pub const GAMES_FOLDER: &str = "Games";
/// Drive used when no fixed drive can be listed.
const LAST_RESORT_DRIVE: &str = "C:\\";

/// A fixed drive and its free space.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Drive {
    pub root: PathBuf,
    pub free_bytes: u64,
}

/// Why a folder was chosen.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Source {
    /// The `install_path` setting.
    Configured,
    /// The old `Games` folder on drive D of an install from before the setting.
    Legacy,
    /// A `Games` folder that already exists on some fixed drive.
    Existing,
    /// The drive with the most free space (nothing exists yet).
    FreeSpace,
}

/// The games folder and why, from already-gathered facts (pure, so it is testable).
/// `exists` says whether a folder is there.
pub fn pick_games_root_with(
    configured: Option<&str>,
    legacy_root: &Path,
    drives: &[Drive],
    exists: &dyn Fn(&Path) -> bool,
) -> (PathBuf, Source) {
    if let Some(c) = configured.map(str::trim).filter(|c| !c.is_empty()) {
        return (PathBuf::from(c), Source::Configured);
    }
    if exists(legacy_root) {
        return (legacy_root.to_path_buf(), Source::Legacy);
    }
    // A games folder that is already there wins over free space, so the folder never moves to
    // another drive just because a different drive has more room later.
    if let Some(d) = drives.iter().find(|d| exists(&d.root.join(GAMES_FOLDER))) {
        return (d.root.join(GAMES_FOLDER), Source::Existing);
    }
    // First of equals wins, so the choice does not flip between runs.
    let best = drives.iter().fold(None::<&Drive>, |best, d| match best {
        Some(b) if b.free_bytes >= d.free_bytes => Some(b),
        _ => Some(d),
    });
    let root = best
        .map(|d| d.root.join(GAMES_FOLDER))
        .unwrap_or_else(|| Path::new(LAST_RESORT_DRIVE).join(GAMES_FOLDER));
    (root, Source::FreeSpace)
}

/// `pick_games_root_with` where only the old folder can already exist (`legacy_exists`).
pub fn pick_games_root(
    configured: Option<&str>,
    legacy_root: &Path,
    legacy_exists: bool,
    drives: &[Drive],
) -> PathBuf {
    pick_games_root_with(configured, legacy_root, drives, &|p| {
        legacy_exists && p == legacy_root
    })
    .0
}

/// Saves `<drive>\Games` as the games folder (the setting `install_path`), so the drive chosen
/// in setup is the one games really go to and the folder never moves afterwards.
pub fn set_games_drive(drive: &str) -> std::io::Result<()> {
    let drive = drive.trim().trim_end_matches(['\\', '/']);
    let valid = drive.len() == 2
        && drive.as_bytes()[0].is_ascii_alphabetic()
        && drive.as_bytes()[1] == b':';
    if !valid {
        return Err(std::io::Error::new(
            std::io::ErrorKind::InvalidInput,
            "not a drive letter",
        ));
    }
    set_install_path(&Path::new(&format!("{}\\", drive.to_ascii_uppercase())).join(GAMES_FOLDER))
}

/// Writes `install_path` into the installation settings (the rest is kept).
pub fn set_install_path(path: &Path) -> std::io::Result<()> {
    let file = super::settings::commands::get_installation_settings_path();
    let mut settings = get_installation_settings();
    settings.install_path = Some(path.to_string_lossy().into_owned());
    if let Some(dir) = file.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let tmp = file.with_extension("json.new");
    std::fs::write(&tmp, serde_json::to_vec_pretty(&settings)?)?;
    std::fs::rename(&tmp, &file)
}

/// Fixed drives (not removable, not network) with their free space, C: first.
#[cfg(windows)]
pub fn fixed_drives() -> Vec<Drive> {
    use windows::Win32::Storage::FileSystem::{GetDriveTypeW, GetLogicalDrives};
    use windows::core::PCWSTR;
    const DRIVE_FIXED: u32 = 3;
    // SAFETY: a plain Win32 query with no arguments.
    let mask = unsafe { GetLogicalDrives() };
    (0..26u8)
        .filter(|i| mask & (1 << i) != 0)
        .filter_map(|i| {
            let root = format!("{}:\\", (b'A' + i) as char);
            let wide: Vec<u16> = root.encode_utf16().chain(std::iter::once(0)).collect();
            // SAFETY: `wide` is NUL terminated and outlives the call.
            let kind = unsafe { GetDriveTypeW(PCWSTR(wide.as_ptr())) };
            (kind == DRIVE_FIXED).then(|| Drive {
                free_bytes: fs2::available_space(&root).unwrap_or(0),
                root: PathBuf::from(root),
            })
        })
        .collect()
}

#[cfg(not(windows))]
pub fn fixed_drives() -> Vec<Drive> {
    Vec::new()
}

/// The system drive's root (`C:\` normally), from the environment.
fn system_drive_root() -> PathBuf {
    let drive = std::env::var("SystemDrive").unwrap_or_default();
    let drive = drive.trim().trim_end_matches(['\\', '/']);
    if drive.is_empty() {
        PathBuf::from(LAST_RESORT_DRIVE)
    } else {
        PathBuf::from(format!("{drive}\\"))
    }
}

/// The `Games` folder an install from before the setting kept: the first one found on a drive
/// other than the system drive (games were never on C: then), else the system drive's.
pub fn legacy_games_root(
    drives: &[Drive],
    system_root: &Path,
    exists: &dyn Fn(&Path) -> bool,
) -> PathBuf {
    drives
        .iter()
        .filter(|d| d.root != system_root)
        .map(|d| d.root.join(GAMES_FOLDER))
        .find(|p| exists(p))
        .unwrap_or_else(|| system_root.join(GAMES_FOLDER))
}

fn decide() -> (PathBuf, Source) {
    let drives = fixed_drives();
    let legacy = legacy_games_root(&drives, &system_drive_root(), &|p| p.is_dir());
    pick_games_root_with(
        get_installation_settings().install_path.as_deref(),
        &legacy,
        &drives,
        &|p| p.is_dir(),
    )
}

/// The folder games are installed into. Does not create it.
pub fn games_root() -> PathBuf {
    decide().0
}

/// `games_root()`, created when missing (first use). A folder picked only because its drive had
/// the most free space is remembered in the settings, so it stays put afterwards.
pub fn ensure_games_root() -> std::io::Result<PathBuf> {
    let (root, source) = decide();
    std::fs::create_dir_all(&root)?;
    if source == Source::FreeSpace
        && let Err(e) = set_install_path(&root)
    {
        tracing::warn!(
            "could not remember the games folder {}: {e}",
            root.display()
        );
    }
    Ok(root)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn drive(root: &str, free: u64) -> Drive {
        Drive {
            root: PathBuf::from(root),
            free_bytes: free,
        }
    }

    #[test]
    fn an_existing_games_folder_beats_free_space_so_the_folder_never_moves() {
        let drives = [drive("C:\\", 5), drive("E:\\", 50), drive("G:\\", 900)];
        let exists = |p: &Path| p == Path::new("E:\\Games");
        let (root, source) = pick_games_root_with(None, Path::new("D:\\Games"), &drives, &exists);
        assert_eq!(root, PathBuf::from("E:\\Games"));
        assert_eq!(source, Source::Existing);
        // Even after another drive got far more room, the answer is the same.
        let roomier = [drive("C:\\", 5), drive("E:\\", 1), drive("G:\\", 9_000)];
        assert_eq!(
            pick_games_root_with(None, Path::new("D:\\Games"), &roomier, &exists).0,
            PathBuf::from("E:\\Games")
        );
    }

    #[test]
    fn only_the_free_space_choice_is_flagged_for_remembering() {
        let drives = [drive("C:\\", 5), drive("G:\\", 900)];
        let none = |_: &Path| false;
        let (root, source) = pick_games_root_with(None, Path::new("D:\\Games"), &drives, &none);
        assert_eq!(
            (root, source),
            (PathBuf::from("G:\\Games"), Source::FreeSpace)
        );
        let legacy = |p: &Path| p == Path::new("D:\\Games");
        assert_eq!(
            pick_games_root_with(None, Path::new("D:\\Games"), &drives, &legacy).1,
            Source::Legacy
        );
        assert_eq!(
            pick_games_root_with(Some("F:\\X"), Path::new("D:\\Games"), &drives, &none).1,
            Source::Configured
        );
    }

    #[test]
    fn the_old_games_folder_is_found_on_any_non_system_drive() {
        let drives = [drive("C:\\", 5), drive("E:\\", 50), drive("G:\\", 9)];
        let on_g = |p: &Path| p == Path::new("G:\\Games");
        let c = Path::new("C:\\");
        assert_eq!(
            legacy_games_root(&drives, c, &on_g),
            PathBuf::from("G:\\Games")
        );
        // Nothing found: the system drive's folder, so a desktop with only C: still works.
        let none = |_: &Path| false;
        assert_eq!(
            legacy_games_root(&drives, c, &none),
            PathBuf::from("C:\\Games")
        );
        assert_eq!(
            legacy_games_root(&[drive("C:\\", 5)], c, &|p| p == Path::new("C:\\Games")),
            PathBuf::from("C:\\Games")
        );
    }

    #[test]
    fn a_chosen_drive_must_be_a_drive_letter() {
        assert!(set_games_drive("not a drive").is_err());
        assert!(set_games_drive("C:\\Windows").is_err());
    }

    #[test]
    fn the_setting_wins_over_everything() {
        let legacy = Path::new("D:\\Games");
        let drives = [drive("E:\\", 900)];
        assert_eq!(
            pick_games_root(Some("F:\\Spiele"), legacy, true, &drives),
            PathBuf::from("F:\\Spiele")
        );
    }

    #[test]
    fn a_blank_setting_counts_as_unset() {
        let drives = [drive("C:\\", 5), drive("E:\\", 50)];
        assert_eq!(
            pick_games_root(Some("   "), Path::new("D:\\Games"), false, &drives),
            PathBuf::from("E:\\Games")
        );
    }

    #[test]
    fn an_existing_games_folder_on_the_old_drive_is_kept() {
        let drives = [drive("C:\\", 5), drive("E:\\", 50)];
        assert_eq!(
            pick_games_root(None, Path::new("D:\\Games"), true, &drives),
            PathBuf::from("D:\\Games")
        );
    }

    #[test]
    fn otherwise_the_drive_with_most_free_space_gets_a_games_folder() {
        let drives = [drive("C:\\", 10), drive("G:\\", 300), drive("E:\\", 200)];
        assert_eq!(
            pick_games_root(None, Path::new("D:\\Games"), false, &drives),
            PathBuf::from("G:\\Games")
        );
    }

    #[test]
    fn equal_free_space_picks_the_first_drive_every_time() {
        let drives = [drive("C:\\", 100), drive("E:\\", 100)];
        assert_eq!(
            pick_games_root(None, Path::new("D:\\Games"), false, &drives),
            PathBuf::from("C:\\Games")
        );
    }

    #[test]
    fn no_drives_at_all_falls_back_to_the_system_drive() {
        assert_eq!(
            pick_games_root(None, Path::new("D:\\Games"), false, &[]),
            PathBuf::from("C:\\Games")
        );
    }
}
