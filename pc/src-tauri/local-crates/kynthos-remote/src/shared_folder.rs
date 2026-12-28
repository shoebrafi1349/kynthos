//! Which folder the phone's "Send a file" uses. Chosen once, then stored in
//! `remote\shared-folder.json` so it never silently moves when the games folder changes.

use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};

/// An older folder some PCs already use. Adopted only when it holds `MARKER_FILE`, so an
/// unrelated folder of that name is never exposed to the phone.
pub const LEGACY_SHARED_DIR: &str = r"D:\Shared";
/// Dropped into every folder Kynthos creates for sharing (and into one a person marks by hand).
pub const MARKER_FILE: &str = ".kynthos-shared";
const SHARED_FOLDER: &str = "Shared";

#[derive(Debug, Serialize, Deserialize)]
struct Stored {
    path: String,
}

/// The facts the choice depends on, gathered by the caller so the choice itself is testable.
pub struct Facts<'a> {
    /// The stored folder, only when it still exists.
    pub stored: Option<PathBuf>,
    pub legacy: &'a Path,
    /// The legacy folder exists and holds the marker file.
    pub legacy_marked: bool,
    pub games_root: &'a Path,
    pub documents: Option<PathBuf>,
    /// Like `C:`, upper case.
    pub system_drive: &'a str,
}

/// Stored folder; else the marked legacy one; else `Shared` on a games drive that is not the
/// Windows drive; else under Documents; else `Shared` on the games drive.
pub fn pick_shared_dir(f: &Facts<'_>) -> PathBuf {
    if let Some(stored) = &f.stored {
        return stored.clone();
    }
    if f.legacy_marked {
        return f.legacy.to_path_buf();
    }
    let drive_root = drive_root_of(f.games_root);
    let on_system_drive = drive_root.as_ref().is_some_and(|r| {
        r.to_string_lossy()
            .to_ascii_uppercase()
            .starts_with(f.system_drive)
    });
    match (drive_root, f.documents.clone()) {
        (Some(root), _) if !on_system_drive => root.join(SHARED_FOLDER),
        (_, Some(docs)) => docs.join("Kynthos").join(SHARED_FOLDER),
        (Some(root), None) => root.join(SHARED_FOLDER),
        (None, None) => PathBuf::from(LEGACY_SHARED_DIR),
    }
}

/// `D:\` for `D:\Games`; `None` for a path with no drive letter.
fn drive_root_of(path: &Path) -> Option<PathBuf> {
    match path.components().next()? {
        std::path::Component::Prefix(p) => Some(PathBuf::from(format!(
            "{}\\",
            p.as_os_str().to_string_lossy()
        ))),
        _ => None,
    }
}

pub fn store_path() -> PathBuf {
    crate::lan_config::data_dir()
        .join("remote")
        .join("shared-folder.json")
}

/// The stored folder, when the file is readable and the folder still exists.
pub fn load_stored(file: &Path) -> Option<PathBuf> {
    let stored: Stored = serde_json::from_slice(&std::fs::read(file).ok()?).ok()?;
    let path = PathBuf::from(stored.path);
    path.is_dir().then_some(path)
}

/// Atomic write: a `.new` sibling, then rename.
pub fn save_stored(file: &Path, folder: &Path) -> std::io::Result<()> {
    if let Some(dir) = file.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let body = serde_json::to_vec_pretty(&Stored {
        path: folder.to_string_lossy().into_owned(),
    })?;
    let tmp = file.with_extension("json.new");
    std::fs::write(&tmp, body)?;
    std::fs::rename(tmp, file)
}

/// Creates the folder and its marker file.
pub fn create_marked(folder: &Path) -> std::io::Result<()> {
    std::fs::create_dir_all(folder)?;
    let marker = folder.join(MARKER_FILE);
    if !marker.exists() {
        std::fs::write(marker, b"Kynthos shared folder\n")?;
    }
    Ok(())
}

/// Resolves the folder once and remembers it. A folder Kynthos creates gets the marker.
pub fn resolve_and_store(file: &Path, facts: impl FnOnce(Option<PathBuf>) -> PathBuf) -> PathBuf {
    let stored = load_stored(file);
    let had_stored = stored.is_some();
    let folder = facts(stored);
    if had_stored {
        return folder;
    }
    if !folder.join(MARKER_FILE).exists()
        && let Err(e) = create_marked(&folder)
    {
        tracing::warn!("shared files: could not create the folder: {e}");
        return folder;
    }
    if let Err(e) = save_stored(file, &folder) {
        tracing::warn!("shared files: could not remember the folder: {e}");
    }
    folder
}

/// The shared folder on this PC.
pub fn shared_dir() -> PathBuf {
    let legacy = PathBuf::from(LEGACY_SHARED_DIR);
    let system_drive = std::env::var("SystemDrive")
        .unwrap_or_else(|_| "C:".into())
        .to_ascii_uppercase();
    let games_root = kynthos_config::games_root::games_root();
    let documents = directories::UserDirs::new().and_then(|u| u.document_dir().map(PathBuf::from));
    resolve_and_store(&store_path(), |stored| {
        pick_shared_dir(&Facts {
            stored,
            legacy_marked: legacy.join(MARKER_FILE).is_file(),
            legacy: &legacy,
            games_root: &games_root,
            documents,
            system_drive: &system_drive,
        })
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pick(stored: Option<&str>, marked: bool, games: &str, docs: Option<&str>) -> PathBuf {
        pick_shared_dir(&Facts {
            stored: stored.map(PathBuf::from),
            legacy: Path::new(LEGACY_SHARED_DIR),
            legacy_marked: marked,
            games_root: Path::new(games),
            documents: docs.map(PathBuf::from),
            system_drive: "C:",
        })
    }

    fn temp(name: &str) -> PathBuf {
        let dir =
            std::env::temp_dir().join(format!("kynthos-shared-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        dir
    }

    #[test]
    fn the_stored_folder_wins_over_everything() {
        assert_eq!(
            pick(Some(r"F:\Mine"), true, r"E:\Games", None),
            PathBuf::from(r"F:\Mine")
        );
    }

    #[test]
    fn the_legacy_folder_is_used_only_when_it_is_marked() {
        let docs = Some(r"C:\Users\x\Documents");
        assert_eq!(
            pick(None, true, r"C:\Games", docs),
            PathBuf::from(r"D:\Shared")
        );
        assert_eq!(
            pick(None, false, r"C:\Games", docs),
            PathBuf::from(r"C:\Users\x\Documents\Kynthos\Shared")
        );
    }

    #[test]
    fn a_games_drive_other_than_the_windows_drive_holds_the_shared_folder() {
        assert_eq!(
            pick(None, false, r"E:\Games", Some(r"C:\Users\x\Documents")),
            PathBuf::from(r"E:\Shared")
        );
    }

    #[test]
    fn with_games_on_the_windows_drive_documents_is_used() {
        assert_eq!(
            pick(None, false, r"C:\Games", None),
            PathBuf::from(r"C:\Shared")
        );
    }

    #[test]
    fn the_choice_is_stored_with_a_marker_and_never_moves() {
        let root = temp("once");
        let file = root.join("remote").join("shared-folder.json");
        let first_dir = root.join("first").join("Shared");
        let a = resolve_and_store(&file, |s| {
            assert!(s.is_none());
            first_dir.clone()
        });
        assert_eq!(a, first_dir);
        assert!(first_dir.join(MARKER_FILE).is_file());
        let b = resolve_and_store(&file, |s| s.unwrap_or_else(|| root.join("other")));
        assert_eq!(b, first_dir);
        assert!(!root.join("other").exists());
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn a_stored_folder_that_is_gone_is_chosen_again() {
        let root = temp("gone");
        let file = root.join("shared-folder.json");
        save_stored(&file, &root.join("missing")).unwrap();
        assert!(load_stored(&file).is_none());
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn a_corrupt_store_file_is_ignored() {
        let root = temp("corrupt");
        std::fs::create_dir_all(&root).unwrap();
        let file = root.join("shared-folder.json");
        std::fs::write(&file, b"{nope").unwrap();
        assert!(load_stored(&file).is_none());
        let _ = std::fs::remove_dir_all(&root);
    }
}
