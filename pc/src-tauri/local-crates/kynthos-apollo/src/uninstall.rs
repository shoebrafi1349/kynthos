//! Uninstalling a game from the phone: which folder goes, and whether it is
//! safe to delete at all.
//!
//! Only a game that lives in its own folder directly inside a games root
//! (the games folder, or Kynthos's install folder) can be removed. Launchers that
//! hold several games (HoYoPlay), Steam, and anything under AppData or Program
//! Files are refused: deleting the wrong level would remove far more than one
//! game. Files are deleted directly rather than through the game's own
//! uninstaller, because repack's uninstallers ask for admin rights (a UAC
//! prompt nobody can answer while away from the PC).

use serde::Serialize;
use specta::Type;
use std::path::{Component, Path, PathBuf};

/// Folders that hold several games or the system; never deleted as a game.
const LAUNCHER_DIRS: &[&str] = &[
    "hoyoplay",
    "steam",
    "steamapps",
    "epic games",
    "gog galaxy",
    "ubisoft",
];

/// What the phone shows before asking for the hold-to-confirm.
#[derive(Debug, Clone, PartialEq, Serialize, Type)]
pub struct UninstallPlan {
    pub game_key: String,
    pub title: String,
    /// The folder that will be deleted, when it can be.
    pub folder: Option<String>,
    pub size_bytes: u64,
    pub drive: String,
    pub free_after_bytes: u64,
    /// Why it cannot be uninstalled from the phone, when it cannot.
    pub refused: Option<String>,
    /// Save backups Kynthos made for it, offered as "delete saves too".
    pub save_backup_folder: Option<String>,
}

fn lower(p: &Path) -> String {
    p.to_string_lossy()
        .replace('/', "\\")
        .trim_end_matches('\\')
        .to_ascii_lowercase()
}

/// The folder to delete for a game whose working directory is `dir`: the
/// child of a games root that contains it. `Err` explains a refusal.
pub fn game_folder(dir: &Path, roots: &[PathBuf]) -> Result<PathBuf, String> {
    let dir_l = lower(dir);
    for root in roots {
        let root_l = lower(root);
        let Some(rest) = dir_l.strip_prefix(&(root_l.clone() + "\\")) else {
            continue;
        };
        let first = rest.split('\\').next().unwrap_or_default();
        if first.is_empty() {
            break;
        }
        if dir_l.split('\\').any(|part| part == ".." || part == ".") {
            return Err("The host's folder for this game has a relative part (..), so it was not uninstalled.".into());
        }
        if LAUNCHER_DIRS.contains(&first) {
            return Err(format!(
                "This game is inside the {first} launcher's folder; uninstall it from that launcher."
            ));
        }
        // Keep the original casing of the folder name.
        let original = dir
            .components()
            .filter_map(|c| match c {
                Component::Normal(s) => Some(s.to_string_lossy().into_owned()),
                _ => None,
            })
            .find(|c| c.eq_ignore_ascii_case(first))
            .unwrap_or_else(|| first.to_string());
        return Ok(root.join(original));
    }
    Err("This game is not in your games folder or Kynthos's install folder, so it was not installed by Kynthos. Uninstall it with its own launcher or from Windows' Apps list.".into())
}

/// A repack install has Inno Setup's uninstaller pair (`unins000.exe` with
/// its `unins000.dat`) in its top folder. Required for folders outside
/// the games folder, such as a download folder that also holds personal files.
pub fn has_repack_uninstaller(folder: &Path) -> bool {
    let names: Vec<String> = std::fs::read_dir(folder)
        .into_iter()
        .flatten()
        .flatten()
        .map(|e| e.file_name().to_string_lossy().to_ascii_lowercase())
        .collect();
    names.iter().any(|n| {
        n.starts_with("unins") && n.ends_with(".exe") && names.contains(&n.replace(".exe", ".dat"))
    })
}

/// A folder may serve as a games root only below a drive root: with `D:\`
/// as a root, every top folder on the drive would count as a game.
pub fn usable_root(root: &Path) -> bool {
    root.is_absolute()
        && root
            .components()
            .filter(|c| matches!(c, Component::Normal(_)))
            .count()
            >= 1
        && !is_protected_location(root)
}

fn env_dir(name: &str) -> Option<PathBuf> {
    std::env::var_os(name)
        .map(PathBuf::from)
        .filter(|p| p.is_absolute())
}

/// Folders that must never serve as the games folder (a games root makes every folder directly in
/// it deletable): Windows, Program Files, ProgramData, the user's profile folder, Documents,
/// Desktop, Downloads, the Users folder, and any folder that holds one of those.
pub fn is_protected_location(root: &Path) -> bool {
    let profile = env_dir("USERPROFILE");
    let mut exact: Vec<PathBuf> = Vec::new();
    let mut inside_denied: Vec<PathBuf> = Vec::new();
    for var in [
        "SystemRoot",
        "windir",
        "ProgramFiles",
        "ProgramFiles(x86)",
        "ProgramW6432",
        "ProgramData",
    ] {
        if let Some(p) = env_dir(var) {
            inside_denied.push(p);
        }
    }
    if let Some(p) = &profile {
        exact.push(p.clone());
        for sub in ["Documents", "Desktop", "Downloads"] {
            exact.push(p.join(sub));
        }
        if let Some(users) = p.parent() {
            exact.push(users.to_path_buf());
        }
    }
    let r = lower(root);
    let under = |base: &str, p: &str| p == base || p.starts_with(&format!("{base}\\"));
    exact.iter().chain(inside_denied.iter()).any(|p| {
        let p = lower(p);
        // The folder itself, or a folder that contains it.
        under(&r, &p)
    }) || inside_denied.iter().any(|p| under(&lower(p), &r))
}

/// Renames the game's folder aside, then deletes it. A running game holds
/// its files open, so the rename fails and nothing is deleted, rather than
/// half the game going.
pub fn remove_game_folder(folder: &Path) -> Result<(), String> {
    if is_reparse_point(folder) {
        return Err(format!(
            "{} is a link to another folder, so it was not removed.",
            folder.display()
        ));
    }
    let name = folder
        .file_name()
        .ok_or_else(|| format!("{} has no folder name", folder.display()))?;
    let aside = folder.with_file_name(format!("{}.kynthos-removing", name.to_string_lossy()));
    std::fs::rename(folder, &aside).map_err(|e| {
        format!(
            "Could not remove {} ({e}). If the game or its launcher is open on the PC, close it and try again.",
            folder.display()
        )
    })?;
    std::fs::remove_dir_all(&aside).map_err(|e| {
        format!(
            "Deleted part of the game; the rest is in {} ({e}).",
            aside.display()
        )
    })
}

/// True when `folder` is directly inside one of `roots` (the games folder).
pub fn in_game_roots(folder: &Path, roots: &[PathBuf]) -> bool {
    roots
        .iter()
        .any(|r| folder.parent().is_some_and(|p| lower(p) == lower(r)))
}

/// True for a symlink or junction (any reparse point): deleting through one
/// could remove files somewhere else entirely.
pub fn is_reparse_point(path: &Path) -> bool {
    use std::os::windows::fs::MetadataExt;
    const FILE_ATTRIBUTE_REPARSE_POINT: u32 = 0x400;
    std::fs::symlink_metadata(path).is_ok_and(|m| {
        m.file_type().is_symlink() || m.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT != 0
    })
}

/// Total size of every file under `path`.
pub fn folder_size(path: &Path) -> u64 {
    let Ok(entries) = std::fs::read_dir(path) else {
        return 0;
    };
    entries
        .flatten()
        .map(|e| {
            let p = e.path();
            match e.file_type() {
                Ok(t) if t.is_dir() => folder_size(&p),
                Ok(t) if t.is_file() => e.metadata().map(|m| m.len()).unwrap_or(0),
                _ => 0,
            }
        })
        .sum()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn roots() -> Vec<PathBuf> {
        vec![PathBuf::from(r"D:\Games"), PathBuf::from(r"D:\Downloads")]
    }

    #[test]
    fn a_game_in_its_own_folder_is_removed_whole() {
        assert_eq!(
            game_folder(Path::new(r"D:\Games\Sekiro - Shadows Die Twice"), &roots()).unwrap(),
            PathBuf::from(r"D:\Games\Sekiro - Shadows Die Twice")
        );
        // Working dir deep inside the game: still the game's top folder.
        assert_eq!(
            game_folder(
                Path::new(r"D:\Games\It Takes Two\Nuts\Binaries\Win64"),
                &roots()
            )
            .unwrap(),
            PathBuf::from(r"D:\Games\It Takes Two")
        );
        assert_eq!(
            game_folder(Path::new("D:/Downloads/hollow-knight"), &roots()).unwrap(),
            PathBuf::from(r"D:\Downloads\hollow-knight")
        );
    }

    #[test]
    fn launchers_and_other_places_are_refused() {
        let hoyo = game_folder(
            Path::new(r"D:\Games\HoYoPlay\games\Genshin Impact game"),
            &roots(),
        );
        assert!(hoyo.unwrap_err().contains("hoyoplay"));
        assert!(
            game_folder(
                Path::new(r"C:\Program Files (x86)\Steam\steamapps\common\X"),
                &roots()
            )
            .is_err()
        );
        assert!(
            game_folder(
                Path::new(r"C:\Users\Example\AppData\Local\Programs\me3\bin"),
                &roots()
            )
            .is_err()
        );
        // The root itself is never "the game".
        assert!(game_folder(Path::new(r"D:\Games"), &roots()).is_err());
        // Climbing out of the root is refused.
        assert!(game_folder(Path::new(r"D:\Games\..\Projects"), &roots()).is_err());
        // A look-alike prefix is not inside the root.
        assert!(game_folder(Path::new(r"D:\GamesOld\X"), &roots()).is_err());
    }

    #[test]
    fn download_folder_entries_need_a_repack_uninstaller() {
        let dir = std::env::temp_dir().join(format!("kynthos-unins-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        assert!(!has_repack_uninstaller(&dir));
        std::fs::write(dir.join("unins000.exe"), b"x").unwrap();
        // The exe alone is any Inno installer's; the pair is required.
        assert!(!has_repack_uninstaller(&dir));
        std::fs::write(dir.join("unins000.dat"), b"x").unwrap();
        assert!(has_repack_uninstaller(&dir));
        let _ = std::fs::remove_dir_all(&dir);
        let games = [PathBuf::from(r"D:\Games")];
        assert!(in_game_roots(Path::new(r"D:\Games\Sekiro"), &games));
        assert!(!in_game_roots(
            Path::new(r"D:\Downloads\hollow-knight"),
            &games
        ));
    }

    fn other_roots() -> Vec<PathBuf> {
        vec![PathBuf::from(r"G:\Spiele"), PathBuf::from(r"E:\Games")]
    }

    #[test]
    fn any_configured_root_works_not_only_drive_d() {
        assert_eq!(
            game_folder(Path::new(r"G:\Spiele\Hades\Binaries"), &other_roots()).unwrap(),
            PathBuf::from(r"G:\Spiele\Hades")
        );
        assert_eq!(
            game_folder(Path::new("e:/games/Celeste"), &other_roots()).unwrap(),
            PathBuf::from(r"E:\Games\Celeste")
        );
        assert!(in_game_roots(Path::new(r"G:\Spiele\Hades"), &other_roots()));
    }

    #[test]
    fn the_safety_checks_hold_for_a_non_d_root() {
        let roots = other_roots();
        // Never the root itself, never a launcher folder, never outside it.
        assert!(game_folder(Path::new(r"G:\Spiele"), &roots).is_err());
        assert!(game_folder(Path::new(r"G:\Spiele\"), &roots).is_err());
        assert!(game_folder(Path::new(r"E:\Games\Steam\steamapps\common\X"), &roots).is_err());
        assert!(game_folder(Path::new(r"G:\Spiele\..\Windows"), &roots).is_err());
        assert!(game_folder(Path::new(r"G:\SpieleOld\X"), &roots).is_err());
        // D: is only a games root when it is configured.
        assert!(game_folder(Path::new(r"D:\Games\Sekiro"), &roots).is_err());
        assert!(!in_game_roots(Path::new(r"D:\Games\Sekiro"), &roots));
        assert!(!in_game_roots(Path::new(r"G:\Spiele"), &roots));
    }

    #[test]
    fn a_link_is_never_deleted_through() {
        let dir = std::env::temp_dir().join(format!("kynthos-link-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("real")).unwrap();
        std::fs::write(dir.join("real/keep.bin"), b"x").unwrap();
        // A junction needs no special rights, unlike a symlink.
        let made = std::process::Command::new("cmd")
            .args(["/C", "mklink", "/J"])
            .arg(dir.join("Game"))
            .arg(dir.join("real"))
            .output()
            .map(|o| o.status.success())
            .unwrap_or(false);
        if made {
            assert!(is_reparse_point(&dir.join("Game")));
            assert!(remove_game_folder(&dir.join("Game")).is_err());
            assert!(dir.join("real/keep.bin").exists());
        }
        assert!(!is_reparse_point(&dir.join("real")));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn drive_roots_are_never_games_roots() {
        assert!(!usable_root(Path::new(r"D:\")));
        assert!(!usable_root(Path::new("relative")));
        assert!(usable_root(Path::new(r"D:\Downloads")));
        assert!(usable_root(Path::new(r"D:\Games")));
    }

    #[test]
    fn system_and_personal_folders_are_never_a_games_root() {
        let profile = std::env::var("USERPROFILE").unwrap_or_else(|_| r"C:\Users\Someone".into());
        let users = Path::new(&profile).parent().unwrap().to_path_buf();
        for bad in [
            r"C:\Windows".to_string(),
            r"C:\Windows\System32".to_string(),
            r"C:\Program Files".to_string(),
            r"C:\Program Files\Apollo".to_string(),
            r"C:\ProgramData".to_string(),
            users.to_string_lossy().into_owned(),
            profile.clone(),
            format!(r"{profile}\Documents"),
            format!(r"{profile}\Desktop"),
            format!(r"{profile}\Downloads"),
        ] {
            assert!(!usable_root(Path::new(&bad)), "{bad}");
        }
        // A games folder inside the profile is fine.
        assert!(usable_root(Path::new(&format!(r"{profile}\Games"))));
    }

    #[test]
    fn removing_a_folder_takes_all_of_it() {
        let dir = std::env::temp_dir().join(format!("kynthos-rm-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("Game/sub")).unwrap();
        std::fs::write(dir.join("Game/sub/a.bin"), b"x").unwrap();
        remove_game_folder(&dir.join("Game")).unwrap();
        assert!(!dir.join("Game").exists());
        assert!(!dir.join("Game.kynthos-removing").exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn folder_sizes_add_up() {
        let dir = std::env::temp_dir().join(format!("kynthos-size-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("sub")).unwrap();
        std::fs::write(dir.join("a.bin"), vec![0u8; 1000]).unwrap();
        std::fs::write(dir.join("sub/b.bin"), vec![0u8; 500]).unwrap();
        assert_eq!(folder_size(&dir), 1500);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
