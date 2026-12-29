//! Store installed detection and custom user folder scanning.

use std::path::{Path, PathBuf};

use crate::Found;
use crate::common::path_text;

/// Canonical store order and display names for `GamesSettings`.
pub const STORE_ORDER: [(&str, &str); 6] = [
    ("steam", "Steam"),
    ("epic", "Epic Games"),
    ("xbox", "Xbox app"),
    ("ea", "EA app"),
    ("gog", "GOG Galaxy"),
    ("hoyoplay", "HoYoPlay"),
];

/// Whether a store is installed on this PC and where it lives, if known.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StoreStatus {
    pub id: &'static str,
    pub name: &'static str,
    pub installed: bool,
    pub path: Option<String>,
}

/// Scans a user-chosen folder: every direct subfolder holding a game `.exe` becomes a `Found`.
pub fn custom_folder(dir: &Path) -> Vec<Found> {
    let Ok(entries) = std::fs::read_dir(dir) else {
        return Vec::new();
    };
    let mut subfolders: Vec<PathBuf> = entries
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.is_dir())
        .collect();
    subfolders.sort();
    subfolders
        .into_iter()
        .filter_map(|sub| crate::from_path(&sub))
        .filter(|found| found.record.install.program.is_some())
        .filter(|found| !crate::common::is_not_a_game(&found.record.title))
        .collect()
}

/// Raw probe inputs for building `StoreStatus` rows (purely testable).
#[derive(Debug, Clone, Default)]
pub struct StoreProbe {
    pub steam_path: Option<PathBuf>,
    pub epic_path: Option<PathBuf>,
    pub epic_installed: bool,
    pub xbox_path: Option<PathBuf>,
    pub xbox_installed: bool,
    pub ea_path: Option<PathBuf>,
    pub ea_installed: bool,
    pub gog_path: Option<PathBuf>,
    pub gog_installed: bool,
    pub hoyoplay_path: Option<PathBuf>,
}

/// Pure conversion from probed store locations into the six `StoreStatus` rows in contract order.
pub fn build_store_statuses(probe: &StoreProbe) -> Vec<StoreStatus> {
    let dir_path = |p: &Option<PathBuf>| p.as_ref().filter(|d| d.is_dir()).map(|d| path_text(d));

    let steam_dir = dir_path(&probe.steam_path);
    let epic_dir = dir_path(&probe.epic_path);
    let xbox_dir = dir_path(&probe.xbox_path);
    let ea_dir = dir_path(&probe.ea_path);
    let gog_dir = dir_path(&probe.gog_path);
    let hoyo_dir = dir_path(&probe.hoyoplay_path);

    STORE_ORDER
        .iter()
        .map(|&(id, name)| {
            let (installed, path) = match id {
                "steam" => (steam_dir.is_some(), steam_dir.clone()),
                "epic" => (probe.epic_installed || epic_dir.is_some(), epic_dir.clone()),
                "xbox" => (probe.xbox_installed || xbox_dir.is_some(), xbox_dir.clone()),
                "ea" => (probe.ea_installed || ea_dir.is_some(), ea_dir.clone()),
                "gog" => (probe.gog_installed || gog_dir.is_some(), gog_dir.clone()),
                "hoyoplay" => (hoyo_dir.is_some(), hoyo_dir.clone()),
                _ => (false, None),
            };
            StoreStatus {
                id,
                name,
                installed,
                path,
            }
        })
        .collect()
}

/// Detects all six stores on this PC, in contract order.
pub fn detect_stores() -> Vec<StoreStatus> {
    let probe = probe_this_pc();
    build_store_statuses(&probe)
}

pub(crate) fn default_epic_manifests_dir() -> PathBuf {
    let program_data = std::env::var_os("ProgramData")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("C:\\ProgramData"));
    program_data
        .join("Epic")
        .join("EpicGamesLauncher")
        .join("Data")
        .join("Manifests")
}

pub(crate) fn default_hoyoplay_dir() -> Option<PathBuf> {
    #[cfg(windows)]
    if let Some(p) = hoyoplay_path_from_registry().filter(|p| p.is_dir()) {
        return Some(p);
    }
    let program_files = std::env::var_os("ProgramFiles")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("C:\\Program Files"));
    Some(program_files.join("HoYoPlay"))
}

#[cfg(windows)]
fn reg_string(root: winreg::HKEY, subkey: &str, value: &str) -> Option<String> {
    use winreg::RegKey;
    let key = RegKey::predef(root).open_subkey(subkey).ok()?;
    let val: String = key.get_value(value).ok()?;
    let trimmed = val.trim();
    (!trimmed.is_empty()).then(|| trimmed.to_string())
}

#[cfg(windows)]
fn reg_has_subkeys(root: winreg::HKEY, subkey: &str) -> bool {
    use winreg::RegKey;
    RegKey::predef(root)
        .open_subkey(subkey)
        .map(|k| k.enum_keys().next().is_some())
        .unwrap_or(false)
}

#[cfg(windows)]
fn hoyoplay_path_from_registry() -> Option<PathBuf> {
    use winreg::enums::{HKEY_CURRENT_USER, HKEY_LOCAL_MACHINE};
    reg_string(
        HKEY_LOCAL_MACHINE,
        "SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\HoYoPlay",
        "InstallLocation",
    )
    .or_else(|| {
        reg_string(
            HKEY_CURRENT_USER,
            "Software\\Cognosphere\\HYP",
            "InstallPath",
        )
    })
    .map(|s| crate::common::win_path(&s))
}

#[cfg(windows)]
fn probe_this_pc() -> StoreProbe {
    use winreg::RegKey;
    use winreg::enums::{HKEY_CURRENT_USER, HKEY_LOCAL_MACHINE};

    let steam_path = crate::steam_path_from_registry();

    let epic_manifests = default_epic_manifests_dir();
    let epic_reg = reg_string(
        HKEY_LOCAL_MACHINE,
        "SOFTWARE\\WOW6432Node\\Epic Games\\EpicGamesLauncher",
        "AppDataPath",
    )
    .map(|s| crate::common::win_path(&s));
    let epic_path = if epic_manifests.is_dir() {
        Some(epic_manifests)
    } else {
        epic_reg.filter(|p| p.is_dir())
    };
    let epic_installed = epic_path.is_some();

    let xbox_roots = crate::xbox::xbox_game_roots();
    let xbox_path = xbox_roots.into_iter().next();
    let gaming_services = RegKey::predef(HKEY_LOCAL_MACHINE)
        .open_subkey("SYSTEM\\CurrentControlSet\\Services\\GamingServices")
        .is_ok();
    let gaming_app_pkg = std::env::var_os("LocalAppData")
        .map(PathBuf::from)
        .is_some_and(|local| {
            local
                .join("Packages")
                .join("Microsoft.GamingApp_8wekyb3d8bbwe")
                .is_dir()
        });
    let xbox_installed = xbox_path.is_some() || gaming_services || gaming_app_pkg;

    let ea_reg_dir = reg_string(
        HKEY_LOCAL_MACHINE,
        "SOFTWARE\\WOW6432Node\\Electronic Arts\\EA Desktop",
        "InstallLocation",
    )
    .or_else(|| {
        reg_string(
            HKEY_LOCAL_MACHINE,
            "SOFTWARE\\Electronic Arts\\EA Desktop",
            "InstallLocation",
        )
    })
    .map(|s| crate::common::win_path(&s))
    .filter(|p| p.is_dir());
    let ea_default_dir = std::env::var_os("ProgramFiles")
        .map(PathBuf::from)
        .map(|p| p.join("Electronic Arts").join("EA Desktop"))
        .filter(|p| p.is_dir());
    let ea_path = ea_reg_dir.or(ea_default_dir);
    let ea_installed = ea_path.is_some()
        || reg_has_subkeys(HKEY_LOCAL_MACHINE, "SOFTWARE\\WOW6432Node\\Electronic Arts")
        || reg_has_subkeys(HKEY_LOCAL_MACHINE, "SOFTWARE\\WOW6432Node\\EA Games");

    let gog_reg_dir = reg_string(
        HKEY_LOCAL_MACHINE,
        "SOFTWARE\\WOW6432Node\\GOG.com\\GalaxyClient\\paths",
        "client",
    )
    .map(|s| crate::common::win_path(&s))
    .filter(|p| p.is_dir());
    let gog_default_dir = std::env::var_os("ProgramFiles(x86)")
        .map(PathBuf::from)
        .map(|p| p.join("GOG Galaxy"))
        .filter(|p| p.is_dir());
    let gog_path = gog_reg_dir.or(gog_default_dir);
    let gog_installed = gog_path.is_some()
        || reg_has_subkeys(HKEY_LOCAL_MACHINE, "SOFTWARE\\WOW6432Node\\GOG.com\\Games");

    let _ = HKEY_CURRENT_USER;
    let hoyoplay_path = default_hoyoplay_dir().filter(|p| p.is_dir());

    StoreProbe {
        steam_path,
        epic_path,
        epic_installed,
        xbox_path,
        xbox_installed,
        ea_path,
        ea_installed,
        gog_path,
        gog_installed,
        hoyoplay_path,
    }
}

#[cfg(not(windows))]
fn probe_this_pc() -> StoreProbe {
    StoreProbe::default()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::common::testutil::TempDir;

    #[test]
    fn custom_folder_finds_direct_subfolders_with_a_game_exe() {
        let t = TempDir::new();
        t.exe("Games/Celeste/Celeste.exe", 2_000_000);
        t.exe("Games/Hollow_Knight_v1.5/hollow_knight.exe", 3_000_000);
        t.write("Games/_CommonRedist/readme.txt", "skip me");
        t.exe("Games/OnlyInstaller/unins000.exe", 2_000_000);
        t.exe("Games/LooseFile.exe", 2_000_000);
        t.exe("Games/DS4Windows/DS4Windows.exe", 2_000_000);

        let found = custom_folder(&t.path().join("Games"));
        let titles: Vec<&str> = found.iter().map(|f| f.record.title.as_str()).collect();
        assert_eq!(titles, vec!["Celeste", "Hollow Knight"]);
        assert!(found.iter().all(|f| f.store == "Folder"));
        assert!(found.iter().all(|f| f.store_id == "folder"));
    }

    #[test]
    fn missing_custom_folder_gives_nothing() {
        assert!(custom_folder(Path::new("Z:\\missing\\folder")).is_empty());
    }

    #[test]
    fn store_statuses_preserve_contract_order_and_detect_directories() {
        let t = TempDir::new();
        let steam_dir = t.path().join("Steam");
        let xbox_dir = t.path().join("XboxGames");
        std::fs::create_dir_all(&steam_dir).unwrap();
        std::fs::create_dir_all(&xbox_dir).unwrap();

        let statuses = build_store_statuses(&StoreProbe {
            steam_path: Some(steam_dir.clone()),
            xbox_path: Some(xbox_dir.clone()),
            ea_installed: true,
            ..Default::default()
        });
        let ids: Vec<&str> = statuses.iter().map(|s| s.id).collect();
        let names: Vec<&str> = statuses.iter().map(|s| s.name).collect();
        assert_eq!(ids, ["steam", "epic", "xbox", "ea", "gog", "hoyoplay"]);
        assert_eq!(
            names,
            [
                "Steam",
                "Epic Games",
                "Xbox app",
                "EA app",
                "GOG Galaxy",
                "HoYoPlay"
            ]
        );
        assert!(statuses[0].installed);
        assert_eq!(statuses[0].path, Some(path_text(&steam_dir)));
        assert!(!statuses[1].installed);
        assert_eq!(statuses[1].path, None);
        assert!(statuses[2].installed);
        assert_eq!(statuses[2].path, Some(path_text(&xbox_dir)));
        assert!(statuses[3].installed);
        assert_eq!(statuses[3].path, None);
        assert!(!statuses[4].installed);
        assert!(!statuses[5].installed);
    }
}
