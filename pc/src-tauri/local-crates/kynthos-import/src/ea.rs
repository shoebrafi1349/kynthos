//! EA app: installed games have keys under
//! `HKLM\SOFTWARE\WOW6432Node\Electronic Arts\<game>` and
//! `HKLM\SOFTWARE\WOW6432Node\EA Games\<game>` with an `"Install Dir"` value.

use chrono::{DateTime, Utc};
use kynthos_catalog::Source;

use crate::Found;
use crate::common::{make_found, tidy_title, win_path};

/// Launcher or helper subkeys under Electronic Arts that are not games.
const LAUNCHER_SUBKEYS: [&str; 5] = ["ea desktop", "ea app", "origin", "ea services", "link2ea"];

/// The registry values of one EA game key that matter here.
#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct EaEntry {
    pub subkey: String,
    pub display_name: String,
    pub install_dir: String,
}

/// True when the registry subkey names the EA launcher or helper itself rather than a game.
pub fn is_launcher_entry(subkey: &str) -> bool {
    let lower = subkey.trim().to_lowercase();
    LAUNCHER_SUBKEYS.iter().any(|k| *k == lower)
}

/// Turns one EA registry entry into a draft; pure so it can be tested without a registry.
pub fn from_entry(entry: &EaEntry, now: DateTime<Utc>) -> Option<Found> {
    let subkey = entry.subkey.trim();
    if subkey.is_empty() || entry.install_dir.trim().is_empty() || is_launcher_entry(subkey) {
        return None;
    }
    let folder = win_path(&entry.install_dir);
    if !folder.is_dir() {
        return None;
    }
    let title = {
        let display = entry.display_name.trim();
        if display.is_empty() {
            tidy_title(subkey)
        } else {
            display.to_string()
        }
    };
    let mut found = make_found(&title, Source::Manual, "EA", "ea", &folder, None, now);
    // A folder with nothing runnable is not an installed game.
    found.record.install.program.as_ref()?;
    found
        .record
        .keys
        .push(format!("ea:{}", subkey.to_lowercase()));
    Some(found)
}

#[cfg(windows)]
fn read_ea_subkey(root_path: &str, now: DateTime<Utc>) -> Vec<Found> {
    use winreg::RegKey;
    use winreg::enums::HKEY_LOCAL_MACHINE;

    let Ok(root) = RegKey::predef(HKEY_LOCAL_MACHINE).open_subkey(root_path) else {
        return Vec::new();
    };
    let mut names: Vec<String> = root.enum_keys().flatten().collect();
    names.sort();
    names
        .into_iter()
        .filter_map(|subkey| {
            let key = root.open_subkey(&subkey).ok()?;
            let install_dir: String = key.get_value("Install Dir").unwrap_or_default();
            let display_name: String = key.get_value("DisplayName").unwrap_or_default();
            from_entry(
                &EaEntry {
                    subkey,
                    display_name,
                    install_dir,
                },
                now,
            )
        })
        .collect()
}

/// Every EA app game registered on this PC. Empty when EA app is not installed or off Windows.
#[cfg(windows)]
pub fn ea() -> Vec<Found> {
    let now = Utc::now();
    let mut out = read_ea_subkey("SOFTWARE\\WOW6432Node\\Electronic Arts", now);
    out.extend(read_ea_subkey("SOFTWARE\\WOW6432Node\\EA Games", now));
    out
}

#[cfg(not(windows))]
pub fn ea() -> Vec<Found> {
    Vec::new()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::common::testutil::TempDir;

    #[test]
    fn makes_a_draft_from_ea_entry_and_picks_main_exe() {
        let t = TempDir::new();
        t.exe("Dead Space/Dead Space.exe", 5_000_000);
        t.exe("Dead Space/Cleanup.exe", 500_000);
        let entry = EaEntry {
            subkey: "Dead Space".into(),
            display_name: String::new(),
            install_dir: t.path().join("Dead Space").to_string_lossy().into_owned(),
        };
        let found = from_entry(&entry, Utc::now()).unwrap();
        assert_eq!(found.record.title, "Dead Space");
        assert_eq!(found.store, "EA");
        assert_eq!(found.store_id, "ea");
        assert_eq!(found.record.keys, vec!["ea:dead space"]);
        assert!(
            found
                .record
                .install
                .program
                .as_deref()
                .unwrap()
                .ends_with("Dead Space.exe")
        );
    }

    #[test]
    fn display_name_wins_over_subkey_when_present() {
        let t = TempDir::new();
        t.exe("FC24/FC24.exe", 4_000_000);
        let entry = EaEntry {
            subkey: "EA SPORTS FC 24".into(),
            display_name: "EA SPORTS FC 24 Edition".into(),
            install_dir: t.path().join("FC24").to_string_lossy().into_owned(),
        };
        let found = from_entry(&entry, Utc::now()).unwrap();
        assert_eq!(found.record.title, "EA SPORTS FC 24 Edition");
    }

    #[test]
    fn skips_launchers_missing_folders_and_empty_folders() {
        let t = TempDir::new();
        t.exe("EA Desktop/EADesktop.exe", 2_000_000);
        t.write("EmptyGame/readme.txt", "hi");

        assert!(is_launcher_entry("EA Desktop"));
        assert!(is_launcher_entry("Origin"));
        assert!(!is_launcher_entry("It Takes Two"));

        let launcher = EaEntry {
            subkey: "EA Desktop".into(),
            display_name: String::new(),
            install_dir: t.path().join("EA Desktop").to_string_lossy().into_owned(),
        };
        assert!(from_entry(&launcher, Utc::now()).is_none());

        let missing = EaEntry {
            subkey: "Missing".into(),
            display_name: String::new(),
            install_dir: "Z:\\gone\\ea".into(),
        };
        assert!(from_entry(&missing, Utc::now()).is_none());

        let empty = EaEntry {
            subkey: "EmptyGame".into(),
            display_name: String::new(),
            install_dir: t.path().join("EmptyGame").to_string_lossy().into_owned(),
        };
        assert!(from_entry(&empty, Utc::now()).is_none());
    }
}
