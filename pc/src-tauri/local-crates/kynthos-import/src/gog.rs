//! GOG Galaxy: each installed game has a key under HKLM\SOFTWARE\WOW6432Node\GOG.com\Games.

use chrono::{DateTime, Utc};
use kynthos_catalog::Source;

use crate::Found;
use crate::common::{make_found, win_path};

/// The registry values of one game key that matter here.
#[derive(Debug, Default, Clone)]
pub struct GogEntry {
    pub id: String,
    pub game_name: String,
    pub path: String,
    pub exe: String,
    pub launch_param: String,
    pub working_dir: String,
    /// Set on add-ons: the id of the game they belong to.
    pub depends_on: String,
}

/// Turns one registry entry into a draft; pure so it can be tested without a registry.
pub fn from_entry(entry: &GogEntry, now: DateTime<Utc>) -> Option<Found> {
    if entry.game_name.trim().is_empty()
        || entry.path.trim().is_empty()
        || !entry.depends_on.trim().is_empty()
    {
        return None;
    }
    let folder = win_path(&entry.path);
    if !folder.is_dir() {
        return None;
    }
    let program = (!entry.exe.trim().is_empty()).then(|| win_path(&entry.exe));
    let mut found = make_found(
        entry.game_name.trim(),
        Source::Gog,
        "GOG",
        "gog",
        &folder,
        program,
        now,
    );
    found.record.install.arguments = entry.launch_param.trim().to_string();
    if !entry.working_dir.trim().is_empty() {
        found.record.install.working_folder = Some(entry.working_dir.trim().to_string());
    }
    found.record.keys.push(format!("gog:{}", entry.id));
    Some(found)
}

/// Every GOG game registered on this PC. Empty when GOG is not installed or off Windows.
#[cfg(windows)]
pub fn gog() -> Vec<Found> {
    use winreg::RegKey;
    use winreg::enums::HKEY_LOCAL_MACHINE;

    let now = Utc::now();
    let Ok(games) =
        RegKey::predef(HKEY_LOCAL_MACHINE).open_subkey("SOFTWARE\\WOW6432Node\\GOG.com\\Games")
    else {
        return Vec::new();
    };
    let mut ids: Vec<String> = games.enum_keys().flatten().collect();
    ids.sort();
    ids.into_iter()
        .filter_map(|id| {
            let key = games.open_subkey(&id).ok()?;
            let value = |name: &str| key.get_value::<String, _>(name).unwrap_or_default();
            let entry = GogEntry {
                game_name: value("gameName"),
                path: value("path"),
                exe: value("exe"),
                launch_param: value("launchParam"),
                working_dir: value("workingDir"),
                depends_on: value("dependsOn"),
                id,
            };
            from_entry(&entry, now)
        })
        .collect()
}

#[cfg(not(windows))]
pub fn gog() -> Vec<Found> {
    Vec::new()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::common::testutil::TempDir;

    #[test]
    fn makes_a_draft_from_a_registry_entry() {
        let t = TempDir::new();
        let exe = t.exe("W3/bin/witcher3.exe", 4_000_000);
        let entry = GogEntry {
            id: "1495134320".into(),
            game_name: "The Witcher 3".into(),
            path: t.path().join("W3").to_string_lossy().into_owned(),
            exe: exe.to_string_lossy().into_owned(),
            launch_param: "-nolaunch".into(),
            working_dir: t.path().join("W3/bin").to_string_lossy().into_owned(),
            depends_on: String::new(),
        };
        let found = from_entry(&entry, Utc::now()).unwrap();
        assert_eq!(found.store, "GOG");
        assert_eq!(found.record.keys, vec!["gog:1495134320"]);
        assert_eq!(found.record.install.arguments, "-nolaunch");
        let expected = exe.to_string_lossy().replace('/', "\\");
        assert_eq!(
            found.record.install.program.as_deref(),
            Some(expected.as_str())
        );
        assert!(found.record.install.working_folder.is_some());
    }

    #[test]
    fn skips_add_ons_and_missing_folders() {
        let t = TempDir::new();
        let mut entry = GogEntry {
            id: "1".into(),
            game_name: "DLC".into(),
            path: t.path().to_string_lossy().into_owned(),
            depends_on: "2".into(),
            ..Default::default()
        };
        assert!(from_entry(&entry, Utc::now()).is_none());
        entry.depends_on.clear();
        entry.path = "Z:\\gone".into();
        assert!(from_entry(&entry, Utc::now()).is_none());
    }
}
