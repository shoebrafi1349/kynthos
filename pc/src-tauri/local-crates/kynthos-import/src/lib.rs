//! "Find my games": looks for games already on this PC (Steam, Epic, GOG, HoYoPlay, Xbox, EA) or in a
//! folder the user picks, and makes draft catalog records. Nothing is saved here; the user confirms each draft.

mod common;
mod ea;
mod epic;
mod gog;
mod hoyo;
mod steam;
mod stores;
mod vdf;
mod xbox;

use std::collections::HashSet;
use std::path::{Path, PathBuf};

use kynthos_catalog::{GameRecord, Kind, Source};

use crate::common::{best_program, make_found, path_text, tidy_title};

pub use common::folder_key;
pub use ea::ea;
pub use epic::epic;
pub use gog::gog;
pub use hoyo::hoyoplay;
pub use steam::steam;
pub use stores::{STORE_ORDER, StoreStatus, custom_folder, detect_stores};
pub use xbox::{xbox, xbox_in};

/// A game that was found, as a draft the user can confirm.
#[derive(Debug, Clone)]
pub struct Found {
    pub record: GameRecord,
    /// Display name: "Steam", "Epic", "GOG", "HoYoPlay", "Xbox", "EA" or "Folder".
    pub store: &'static str,
    /// Stable store identifier matching the contract: "steam", "epic", "gog", "hoyoplay", "xbox", "ea", "folder".
    pub store_id: &'static str,
    /// Something the user should look at (for example no program was found).
    pub note: Option<String>,
}

/// Where to look. Any part can be left out.
#[derive(Debug, Clone, Default)]
pub struct Roots {
    pub steam: Option<PathBuf>,
    pub epic_manifests: Option<PathBuf>,
    pub hoyoplay: Option<PathBuf>,
    /// Read GOG Galaxy's registry entries.
    pub gog: bool,
    /// Scan fixed drives (`<drive>:\XboxGames`) for Xbox app games.
    pub xbox: bool,
    /// Read EA app registry entries.
    pub ea: bool,
    /// Explicit `XboxGames` folders to scan (tests or overrides).
    pub xbox_roots: Vec<PathBuf>,
    /// User-added folders; each direct subfolder with a game executable becomes a `Found`.
    pub custom_folders: Vec<PathBuf>,
}

impl Roots {
    /// The usual places on this PC. Steam's folder comes from the registry.
    pub fn default_for_this_pc() -> Self {
        Self {
            steam: steam_path_from_registry(),
            epic_manifests: Some(stores::default_epic_manifests_dir()),
            hoyoplay: stores::default_hoyoplay_dir(),
            gog: cfg!(windows),
            xbox: cfg!(windows),
            ea: cfg!(windows),
            xbox_roots: Vec::new(),
            custom_folders: Vec::new(),
        }
    }

    /// Roots restricted to the listed store ids (`"steam"`, `"epic"`, `"xbox"`, `"ea"`, `"gog"`,
    /// `"hoyoplay"`) plus the given custom folders.
    pub fn for_enabled(enabled_stores: &[&str], custom_folders: Vec<PathBuf>) -> Self {
        let has = |id: &str| enabled_stores.contains(&id);
        let mut roots = Self::default_for_this_pc();
        if !has("steam") {
            roots.steam = None;
        }
        if !has("epic") {
            roots.epic_manifests = None;
        }
        if !has("gog") {
            roots.gog = false;
        }
        if !has("hoyoplay") {
            roots.hoyoplay = None;
        }
        if !has("xbox") {
            roots.xbox = false;
            roots.xbox_roots.clear();
        }
        if !has("ea") {
            roots.ea = false;
        }
        roots.custom_folders = custom_folders;
        roots
    }
}

#[cfg(windows)]
pub(crate) fn steam_path_from_registry() -> Option<PathBuf> {
    use winreg::RegKey;
    use winreg::enums::HKEY_CURRENT_USER;

    let key = RegKey::predef(HKEY_CURRENT_USER)
        .open_subkey("Software\\Valve\\Steam")
        .ok()?;
    let path: String = key.get_value("SteamPath").ok()?;
    Some(common::win_path(&path))
}

#[cfg(not(windows))]
pub(crate) fn steam_path_from_registry() -> Option<PathBuf> {
    None
}

/// A draft for a folder or a program file the user chose. `None` when the path does not exist.
pub fn from_path(path: &Path) -> Option<Found> {
    let now = chrono::Utc::now();
    if path.is_dir() {
        let name = path.file_name()?.to_string_lossy().into_owned();
        let title = tidy_title(&name);
        return Some(make_found(
            &title,
            Source::Manual,
            "Folder",
            "folder",
            path,
            best_program(path),
            now,
        ));
    }
    if path.is_file() {
        let stem = path.file_stem()?.to_string_lossy().into_owned();
        let mut record = GameRecord::draft(tidy_title(&stem), Kind::Game, Source::Manual, now);
        record.install.program = Some(path_text(path));
        record.install.folder = path.parent().map(path_text);
        return Some(Found {
            record,
            store: "Folder",
            store_id: "folder",
            note: None,
        });
    }
    None
}

/// Everything found in `roots`, one entry per game folder. Earlier stores win:
/// Steam, Epic, GOG, HoYoPlay, Xbox, EA, then custom folders.
pub fn find_all(roots: &Roots) -> Vec<Found> {
    let mut all: Vec<Found> = Vec::new();
    if let Some(root) = &roots.steam {
        all.extend(steam(root));
    }
    if let Some(dir) = &roots.epic_manifests {
        all.extend(epic(dir));
    }
    if roots.gog {
        all.extend(gog());
    }
    if let Some(root) = &roots.hoyoplay {
        all.extend(hoyoplay(root));
    }
    if roots.xbox {
        all.extend(xbox());
    }
    for dir in &roots.xbox_roots {
        all.extend(xbox_in(dir));
    }
    if roots.ea {
        all.extend(ea());
    }
    for dir in &roots.custom_folders {
        all.extend(custom_folder(dir));
    }
    let mut seen: HashSet<String> = HashSet::new();
    all.retain(|f| match &f.record.install.folder {
        Some(folder) => seen.insert(folder_key(folder)),
        None => true,
    });
    tracing::info!("found {} games on this PC", all.len());
    all
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::common::testutil::TempDir;

    #[test]
    fn folder_gets_a_tidy_title_and_the_biggest_program() {
        let t = TempDir::new();
        t.exe("My_Cool_Game_v1.2/game.exe", 3_000_000);
        t.exe("My_Cool_Game_v1.2/unins000.exe", 9_000_000);
        let found = from_path(&t.path().join("My_Cool_Game_v1.2")).unwrap();
        assert_eq!(found.record.title, "My Cool Game");
        assert_eq!(found.record.source, Source::Manual);
        assert!(
            found
                .record
                .install
                .program
                .as_ref()
                .unwrap()
                .ends_with("game.exe")
        );
    }

    #[test]
    fn program_file_uses_its_own_folder() {
        let t = TempDir::new();
        let exe = t.exe("Tools/Emu_Thing.exe", 10);
        let found = from_path(&exe).unwrap();
        assert_eq!(found.record.title, "Emu Thing");
        assert_eq!(found.record.install.program.as_deref(), exe.to_str());
        assert_eq!(
            found.record.install.folder.as_deref(),
            exe.parent().unwrap().to_str()
        );
    }

    #[test]
    fn missing_path_gives_none() {
        assert!(from_path(Path::new("Z:\\none\\here")).is_none());
    }

    #[test]
    fn find_all_drops_duplicate_folders() {
        let t = TempDir::new();
        let game = t.path().join("Shared/Game");
        t.exe("Shared/Game/g.exe", 2_000_000);
        let steam_root = t.path().join("Steam");
        t.write(
            "Steam/steamapps/appmanifest_9.acf",
            "\"AppState\" { \"appid\" \"9\" \"name\" \"G\" \"installdir\" \"G\" }",
        );
        t.exe("Steam/steamapps/common/G/g.exe", 2_000_000);
        let epic_json = format!(
            "{{\"DisplayName\":\"G Epic\",\"AppName\":\"a\",\"MainGameAppName\":\"a\",\
             \"InstallLocation\":\"{}\",\"LaunchExecutable\":\"g.exe\"}}",
            game.to_string_lossy().replace('\\', "/")
        );
        t.write("Epic/a.item", &epic_json);
        let epic_dup = epic_json
            .replace("G Epic", "G Dup")
            .replace(
                &game.to_string_lossy().replace('\\', "/"),
                &t.path()
                    .join("Steam/steamapps/common/G")
                    .to_string_lossy()
                    .replace('\\', "/"),
            )
            .replace("\"a\"", "\"b\"");
        t.write("Epic/b.item", &epic_dup);

        let roots = Roots {
            steam: Some(steam_root),
            epic_manifests: Some(t.path().join("Epic")),
            ..Roots::default()
        };
        let found = find_all(&roots);
        let titles: Vec<&str> = found.iter().map(|f| f.record.title.as_str()).collect();
        assert_eq!(titles, vec!["G", "G Epic"]);
        assert_eq!(found[0].store_id, "steam");
        assert_eq!(found[1].store_id, "epic");
    }

    #[test]
    fn find_all_scans_custom_folders_and_prefers_store_entries() {
        let t = TempDir::new();
        t.write(
            "Steam/steamapps/appmanifest_9.acf",
            "\"AppState\" { \"appid\" \"9\" \"name\" \"G\" \"installdir\" \"G\" }",
        );
        t.exe("Steam/steamapps/common/G/g.exe", 2_000_000);
        t.exe("Custom/Standalone/game.exe", 2_000_000);

        let roots = Roots {
            steam: Some(t.path().join("Steam")),
            custom_folders: vec![
                t.path().join("Steam/steamapps/common"),
                t.path().join("Custom"),
            ],
            ..Roots::default()
        };
        let found = find_all(&roots);
        let summary: Vec<(&str, &str)> = found
            .iter()
            .map(|f| (f.store_id, f.record.title.as_str()))
            .collect();
        assert_eq!(summary, vec![("steam", "G"), ("folder", "Standalone")]);
    }

    /// Read-only: prints what is installed on this real PC.
    #[test]
    #[ignore]
    fn find_my_games_on_this_pc() {
        let roots = Roots::default_for_this_pc();
        println!("roots: {roots:?}");
        let found = find_all(&roots);
        for f in &found {
            println!(
                "[{}] {} | program: {:?} | folder: {:?} | args: {:?} | keys: {:?} | steam: {:?} | note: {:?}",
                f.store,
                f.record.title,
                f.record.install.program,
                f.record.install.folder,
                f.record.install.arguments,
                f.record.keys,
                f.record.steam_app_id,
                f.note
            );
        }
        println!("total: {}", found.len());
    }
}
