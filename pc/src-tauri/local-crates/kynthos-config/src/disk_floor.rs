//! The disk floor setting: how much space must stay free on a drive after a
//! download. Read from `disk-floor.json` beside `installation.json`
//! (`{ "floor_gb": 50 }`). It lives in its own small file so the typed
//! installation settings (and the generated bindings) stay as they are.
//! A missing, unreadable or nonsensical file means the default, 50 GB, which is never more than
//! 20 percent of the drive's total size (so a small drive is not blocked outright). A floor the
//! person set is used as set.

use serde::Serialize;
use specta::{Type, specta};
use std::path::{Path, PathBuf};

const GIB: u64 = 1024 * 1024 * 1024;
/// The default: keep at least 50 GB free.
pub const DEFAULT_FLOOR_GB: u64 = 50;
/// The default floor never exceeds this share of a drive (1 in 5).
const DEFAULT_MAX_SHARE: u64 = 5;
/// Anything above this is a typo, not a floor.
const MAX_FLOOR_GB: u64 = 4096;

/// Where the setting file lives.
pub fn disk_floor_path() -> PathBuf {
    super::settings::commands::get_installation_settings_path().with_file_name("disk-floor.json")
}

/// The floor in GB the person set, from the file's text; `None` for anything unusable. A hand
/// edited value below what Settings accepts (0 to 9) reads as the smallest, 10, so the screen and
/// the downloads agree.
pub fn floor_setting_gb(raw: &str) -> Option<u64> {
    serde_json::from_str::<serde_json::Value>(raw)
        .ok()
        .and_then(|v| v.get("floor_gb").and_then(serde_json::Value::as_u64))
        .filter(|gb| *gb <= MAX_FLOOR_GB)
        .map(|gb| gb.max(MIN_SET_FLOOR_GB))
}

/// The floor in GB from the file's text; the default for anything unusable.
pub fn parse_floor_gb(raw: &str) -> u64 {
    floor_setting_gb(raw).unwrap_or(DEFAULT_FLOOR_GB)
}

/// A floor never exceeds this share of a drive (4 in 5), so a hand set or too large floor can
/// never block every download.
const MAX_SET_SHARE_PERCENT: u64 = 80;

/// The floor for a drive of `total_bytes`: a set floor, at most 80 percent of the drive, else the
/// default capped at 20 percent of the drive (pure, so it is testable).
pub fn floor_for_total(setting_gb: Option<u64>, total_bytes: u64) -> u64 {
    match setting_gb {
        Some(gb) => (gb * GIB).min(total_bytes / 100 * MAX_SET_SHARE_PERCENT),
        None => (DEFAULT_FLOOR_GB * GIB).min(total_bytes / DEFAULT_MAX_SHARE),
    }
}

/// The floor for a drive of `total_bytes`, read fresh from the setting file.
pub fn disk_floor_bytes_for(total_bytes: u64) -> u64 {
    let setting = std::fs::read_to_string(disk_floor_path())
        .ok()
        .and_then(|raw| floor_setting_gb(&raw));
    floor_for_total(setting, total_bytes)
}

/// The floor in bytes, read fresh so a change applies to the next download.
pub fn disk_floor_bytes() -> u64 {
    let gb = std::fs::read_to_string(disk_floor_path())
        .map(|raw| parse_floor_gb(&raw))
        .unwrap_or(DEFAULT_FLOOR_GB);
    gb * GIB
}

/// The smallest floor the Settings control accepts.
pub const MIN_SET_FLOOR_GB: u64 = 10;
/// The largest floor the Settings control accepts.
pub const MAX_SET_FLOOR_GB: u64 = 500;

/// What Settings > Downloads shows (`disk_floor_get`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct DiskFloorInfo {
    /// The floor in use: the saved value, or the default when nothing is saved.
    pub floor_gb: u64,
    /// The default floor.
    pub default_gb: u64,
    /// True when the person saved a value; false means "(automatic)".
    pub is_set: bool,
}

/// Reads the floor setting from `path` (a missing or unusable file means "not set").
pub fn read_info_at(path: &Path) -> DiskFloorInfo {
    let saved = std::fs::read_to_string(path)
        .ok()
        .and_then(|raw| floor_setting_gb(&raw));
    DiskFloorInfo {
        floor_gb: saved.unwrap_or(DEFAULT_FLOOR_GB),
        default_gb: DEFAULT_FLOOR_GB,
        is_set: saved.is_some(),
    }
}

/// Checks a floor chosen in Settings; the error is plain words for the screen.
pub fn validate_floor_gb(gb: u64) -> Result<u64, String> {
    if (MIN_SET_FLOOR_GB..=MAX_SET_FLOOR_GB).contains(&gb) {
        Ok(gb)
    } else {
        Err(format!(
            "Choose between {MIN_SET_FLOOR_GB} and {MAX_SET_FLOOR_GB} GB."
        ))
    }
}

/// Writes `{ "floor_gb": n }` to a `.new` sibling and swaps it in, so a crash never leaves half a file.
pub fn write_floor_at(path: &Path, gb: u64) -> Result<(), String> {
    let gb = validate_floor_gb(gb)?;
    let tmp = path.with_extension("json.new");
    let text = serde_json::json!({ "floor_gb": gb }).to_string();
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir).map_err(|e| format!("Could not save the setting: {e}"))?;
    }
    std::fs::write(&tmp, text).map_err(|e| format!("Could not save the setting: {e}"))?;
    std::fs::rename(&tmp, path).map_err(|e| {
        let _ = std::fs::remove_file(&tmp);
        format!("Could not save the setting: {e}")
    })
}

/// The "Keep free space on the drive" value for Settings > Downloads.
#[tauri::command]
#[specta]
pub fn disk_floor_get() -> DiskFloorInfo {
    read_info_at(&disk_floor_path())
}

/// Saves the floor (10 to 500 GB). The next download reads it fresh.
#[tauri::command]
#[specta]
pub fn disk_floor_set(floor_gb: u64) -> Result<(), String> {
    write_floor_at(&disk_floor_path(), floor_gb)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validation_accepts_10_to_500_and_nothing_else() {
        assert_eq!(validate_floor_gb(10), Ok(10));
        assert_eq!(validate_floor_gb(500), Ok(500));
        assert_eq!(validate_floor_gb(50), Ok(50));
        assert!(validate_floor_gb(9).is_err());
        assert!(validate_floor_gb(0).is_err());
        assert!(validate_floor_gb(501).is_err());
        assert!(validate_floor_gb(u64::MAX).is_err());
    }

    #[test]
    fn a_missing_file_reads_as_automatic_with_the_default() {
        let dir = tempfile::tempdir().unwrap();
        let info = read_info_at(&dir.path().join("disk-floor.json"));
        assert_eq!(
            info,
            DiskFloorInfo {
                floor_gb: 50,
                default_gb: 50,
                is_set: false
            }
        );
    }

    #[test]
    fn a_saved_floor_round_trips_through_the_file_the_backend_reads() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("disk-floor.json");
        write_floor_at(&path, 120).unwrap();
        let info = read_info_at(&path);
        assert_eq!((info.floor_gb, info.is_set), (120, true));
        let raw = std::fs::read_to_string(&path).unwrap();
        assert_eq!(floor_setting_gb(&raw), Some(120));
        assert_eq!(parse_floor_gb(&raw), 120);
        assert!(!path.with_extension("json.new").exists());
    }

    #[test]
    fn saving_replaces_the_old_value_and_a_bad_value_changes_nothing() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("disk-floor.json");
        write_floor_at(&path, 30).unwrap();
        write_floor_at(&path, 75).unwrap();
        assert_eq!(read_info_at(&path).floor_gb, 75);
        assert!(write_floor_at(&path, 5).is_err());
        assert!(write_floor_at(&path, 900).is_err());
        assert_eq!(read_info_at(&path).floor_gb, 75);
    }

    #[test]
    fn the_info_serialises_in_camel_case() {
        let json = serde_json::to_value(read_info_at(Path::new("no-such-dir/none.json"))).unwrap();
        assert_eq!(
            json,
            serde_json::json!({ "floorGb": 50, "defaultGb": 50, "isSet": false })
        );
    }

    #[test]
    fn the_floor_defaults_to_50_gb() {
        assert_eq!(parse_floor_gb(""), 50);
        assert_eq!(parse_floor_gb("{}"), 50);
        assert_eq!(parse_floor_gb("not json"), 50);
        assert_eq!(parse_floor_gb(r#"{"floor_gb":"lots"}"#), 50);
        assert_eq!(parse_floor_gb(r#"{"floor_gb":-5}"#), 50);
    }

    #[test]
    fn the_default_floor_is_capped_at_a_fifth_of_a_small_drive() {
        assert_eq!(floor_for_total(None, 1000 * GIB), 50 * GIB);
        assert_eq!(floor_for_total(None, 128 * GIB), 128 * GIB / 5);
        assert_eq!(floor_for_total(None, 250 * GIB), 50 * GIB);
        assert_eq!(floor_for_total(None, 0), 0);
    }

    #[test]
    fn a_floor_the_person_set_is_used_up_to_80_percent_of_the_drive() {
        assert_eq!(floor_for_total(Some(100), 500 * GIB), 100 * GIB);
        assert_eq!(floor_for_total(Some(100), 128 * GIB), 100 * GIB);
        assert_eq!(floor_for_total(Some(500), 100 * GIB), 80 * GIB);
        assert_eq!(floor_for_total(Some(200), 0), 0);
        assert_eq!(floor_setting_gb(r#"{"floor_gb":20}"#), Some(20));
        assert_eq!(floor_setting_gb("{}"), None);
    }

    #[test]
    fn a_set_floor_is_used_and_a_silly_one_is_not() {
        assert_eq!(parse_floor_gb(r#"{"floor_gb":20}"#), 20);
        assert_eq!(parse_floor_gb(r#"{"floor_gb":999999}"#), 50);
    }

    #[test]
    fn a_hand_edited_floor_below_10_reads_as_10_everywhere() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("disk-floor.json");
        for raw in [0u64, 5, 9] {
            std::fs::write(&path, format!(r#"{{"floor_gb":{raw}}}"#)).unwrap();
            let info = read_info_at(&path);
            assert_eq!((info.floor_gb, info.is_set), (10, true), "{raw}");
            let text = std::fs::read_to_string(&path).unwrap();
            assert_eq!(parse_floor_gb(&text), 10);
            assert_eq!(
                floor_for_total(floor_setting_gb(&text), 1000 * GIB),
                10 * GIB
            );
        }
    }
}
