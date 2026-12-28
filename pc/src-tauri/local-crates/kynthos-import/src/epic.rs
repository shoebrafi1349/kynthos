//! Epic Games Launcher: one JSON `.item` manifest per installed app.

use std::path::Path;

use chrono::{DateTime, Utc};
use kynthos_catalog::Source;
use serde_json::Value;

use crate::Found;
use crate::common::{make_found, win_path};

fn text<'a>(item: &'a Value, key: &str) -> Option<&'a str> {
    item.get(key)
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
}

fn flag(item: &Value, key: &str, default: bool) -> bool {
    item.get(key).and_then(Value::as_bool).unwrap_or(default)
}

fn read_item(path: &Path, now: DateTime<Utc>) -> Option<Found> {
    let raw = std::fs::read_to_string(path).ok()?;
    let item: Value = serde_json::from_str(raw.trim_start_matches('\u{feff}')).ok()?;
    let name = text(&item, "DisplayName")?;
    let app_name = text(&item, "AppName")?;
    let location = text(&item, "InstallLocation")?;
    // Add-ons (DLC) name another app as their main game; unfinished installs have nothing to run.
    let is_dlc = text(&item, "MainGameAppName").is_some_and(|main| main != app_name);
    if !flag(&item, "bIsApplication", true) || flag(&item, "bIsIncompleteInstall", false) || is_dlc
    {
        return None;
    }
    let folder = win_path(location);
    if !folder.is_dir() {
        return None;
    }
    let program = text(&item, "LaunchExecutable").map(|exe| folder.join(win_path(exe)));
    let mut found = make_found(name, Source::Epic, "Epic", "epic", &folder, program, now);
    found.record.install.arguments = text(&item, "LaunchCommand").unwrap_or("").to_string();
    found.record.keys.push(format!("epic:{app_name}"));
    Some(found)
}

/// Every installed Epic game described in `manifest_dir`.
pub fn epic(manifest_dir: &Path) -> Vec<Found> {
    let now = Utc::now();
    let Ok(entries) = std::fs::read_dir(manifest_dir) else {
        return Vec::new();
    };
    let mut files: Vec<_> = entries
        .flatten()
        .map(|e| e.path())
        .filter(|p| {
            p.extension()
                .is_some_and(|e| e.eq_ignore_ascii_case("item"))
        })
        .collect();
    files.sort();
    files.iter().filter_map(|f| read_item(f, now)).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::common::testutil::TempDir;

    fn item(name: &str, app: &str, main: &str, location: &Path, exe: &str, extra: &str) -> String {
        format!(
            "{{\"DisplayName\":\"{name}\",\"AppName\":\"{app}\",\"MainGameAppName\":\"{main}\",\
             \"CatalogItemId\":\"cat\",\"InstallLocation\":\"{}\",\"LaunchExecutable\":\"{exe}\",\
             \"LaunchCommand\":\"-fast\"{extra}}}",
            location.to_string_lossy().replace('\\', "/")
        )
    }

    #[test]
    fn reads_games_and_skips_dlc_and_unfinished() {
        let t = TempDir::new();
        let game = t.path().join("Games/Hogwarts");
        t.exe("Games/Hogwarts/HogwartsLegacy.exe", 5_000_000);
        t.exe("Games/Hogwarts/Other.exe", 9_000_000);
        let a = item(
            "Hogwarts Legacy",
            "aaa",
            "aaa",
            &game,
            "HogwartsLegacy.exe",
            "",
        );
        t.write("m/a.item", &a);
        t.write(
            "m/b.item",
            &item("Some DLC", "bbb", "aaa", &game, "x.exe", ""),
        );
        let c = item(
            "Half",
            "ccc",
            "ccc",
            &game,
            "x.exe",
            ",\"bIsIncompleteInstall\":true",
        );
        t.write("m/c.item", &c);
        let d = item(
            "Tool",
            "ddd",
            "ddd",
            &game,
            "x.exe",
            ",\"bIsApplication\":false",
        );
        t.write("m/d.item", &d);
        t.write("m/e.item", "not json");
        t.write("m/readme.txt", "ignore");

        let found = epic(&t.path().join("m"));
        assert_eq!(found.len(), 1);
        let f = &found[0];
        assert_eq!(f.record.title, "Hogwarts Legacy");
        assert_eq!(f.store, "Epic");
        assert_eq!(f.record.keys, vec!["epic:aaa"]);
        assert_eq!(f.record.install.arguments, "-fast");
        assert!(
            f.record
                .install
                .program
                .as_ref()
                .unwrap()
                .ends_with("HogwartsLegacy.exe")
        );
    }

    #[test]
    fn falls_back_to_ranking_when_launch_exe_is_missing() {
        let t = TempDir::new();
        let game = t.path().join("G");
        t.exe("G/real.exe", 3_000_000);
        t.write("m/a.item", &item("G", "a", "a", &game, "gone.exe", ""));
        let found = epic(&t.path().join("m"));
        assert!(
            found[0]
                .record
                .install
                .program
                .as_ref()
                .unwrap()
                .ends_with("real.exe")
        );
    }

    #[test]
    fn missing_manifest_folder_gives_nothing() {
        assert!(epic(Path::new("Z:\\none")).is_empty());
    }
}
