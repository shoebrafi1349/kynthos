//! The disk floor: a download may not leave its drive with less than
//! `FLOOR_BYTES` free at its peak, counting space already promised to other
//! unfinished downloads on the same drive.
//!
//! The peak comes from the game page's sizes. A direct download is extracted
//! in place first (repack twice over), then the repack files are deleted and
//! setup installs next to the extracted data (repack + installed size). A
//! torrent installs straight from the repack (repack + installed size).

use crate::games_root::Drive;
use std::path::{Path, PathBuf};

/// The default floor: keep at least 50 GB free. The live value is `floor_bytes()` or
/// `floor_for_total` (a setting, capped for small drives); this is only the uncapped default.
pub const FLOOR_BYTES: u64 = 50 * GIB;
const GIB: u64 = 1024 * 1024 * 1024;

/// The floor now in force: the `disk-floor.json` setting, 50 GB when unset.
pub fn floor_bytes() -> u64 {
    crate::disk_floor::disk_floor_bytes()
}

/// The floor for a drive of `total_bytes`: the setting, else 50 GB but never over 20 percent of
/// the drive.
pub fn floor_for_total(total_bytes: u64) -> u64 {
    crate::disk_floor::disk_floor_bytes_for(total_bytes)
}

/// `floor_for_total` for the drive holding `path`; the plain floor when the size is unknown.
pub fn floor_for(path: &Path) -> u64 {
    path.ancestors()
        .find(|p| p.exists())
        .and_then(|p| fs2::total_space(p).ok())
        .map_or_else(floor_bytes, floor_for_total)
}

/// "from 39.1 GB [Selective Download]" -> bytes. `None` if there is no size.
pub fn parse_size(text: &str) -> Option<u64> {
    let mut number = String::new();
    let mut chars = text.chars().peekable();
    while let Some(c) = chars.next() {
        if c.is_ascii_digit() || (c == '.' && !number.is_empty()) {
            number.push(c);
        } else if c == ',' && !number.is_empty() && !number.contains('.') {
            number.push('.'); // "39,1 GB"
        } else if !number.is_empty() {
            let rest: String = std::iter::once(c).chain(chars).collect();
            let unit = rest.trim_start().to_ascii_uppercase();
            let factor = if unit.starts_with("TB") {
                1024 * GIB
            } else if unit.starts_with("GB") {
                GIB
            } else if unit.starts_with("MB") {
                1024 * 1024
            } else if unit.starts_with("KB") {
                1024
            } else {
                return None;
            };
            let value: f64 = number.parse().ok()?;
            return Some((value * factor as f64) as u64);
        }
    }
    None
}

/// `Label: value` from a game's `details` text.
fn detail(details: &str, label: &str) -> Option<String> {
    let label = label.to_ascii_lowercase();
    details.lines().find_map(|line| {
        let (key, value) = line.split_once(':')?;
        key.trim()
            .to_ascii_lowercase()
            .ends_with(&label)
            .then(|| value.trim().to_string())
    })
}

/// Bytes the download will occupy at its largest, or `None` without sizes.
pub fn peak_bytes(details: &str, direct_download: bool) -> Option<u64> {
    let repack = detail(details, "Repack Size").and_then(|s| parse_size(&s))?;
    let installed = detail(details, "Original Size")
        .and_then(|s| parse_size(&s))
        .unwrap_or(repack);
    Some(if direct_download {
        (2 * repack).max(repack + installed)
    } else {
        repack + installed
    })
}

/// Bytes the finished install occupies (the page's original size, else the repack size).
pub fn installed_bytes(details: &str) -> Option<u64> {
    let repack = detail(details, "Repack Size").and_then(|s| parse_size(&s));
    detail(details, "Original Size")
        .and_then(|s| parse_size(&s))
        .or(repack)
}

/// The fixed drive other than `current` with the most free space that can
/// hold `needed`, for the "download to ..." hint.
pub fn other_drive(drives: &[Drive], current: &Path, needed: u64) -> Option<(PathBuf, u64)> {
    let current = drive_root(current).display().to_string();
    drives
        .iter()
        .filter(|d| !d.root.display().to_string().eq_ignore_ascii_case(&current))
        .filter(|d| d.free_bytes >= needed)
        .max_by_key(|d| d.free_bytes)
        .map(|d| (d.root.clone(), d.free_bytes))
}

/// The drive root a path lives on, e.g. `D:\`.
pub fn drive_root(path: &Path) -> PathBuf {
    path.ancestors()
        .last()
        .map(Path::to_path_buf)
        .unwrap_or_else(|| path.to_path_buf())
}

/// Whether two paths are on the same drive (drive letters compare without regard to case).
pub fn same_drive(a: &Path, b: &Path) -> bool {
    drive_root(a)
        .to_string_lossy()
        .eq_ignore_ascii_case(&drive_root(b).to_string_lossy())
}

/// Free bytes on the drive holding `path` (the path itself may not exist yet).
pub fn free_bytes(path: &Path) -> Option<u64> {
    let existing = path.ancestors().find(|p| p.exists())?;
    fs2::available_space(existing).ok()
}

fn gb(bytes: u64) -> String {
    format!("{:.0} GB", bytes as f64 / GIB as f64)
}

/// Checks the floor (`floor` bytes must stay free). `reserved` is what other
/// unfinished downloads on the same drive still need. `alternative` is
/// another drive's root and free space.
pub fn check(
    drive: &Path,
    free: u64,
    peak: u64,
    reserved: u64,
    floor: u64,
    alternative: Option<(PathBuf, u64)>,
) -> Result<(), String> {
    let needed = peak + reserved + floor;
    if free >= needed {
        return Ok(());
    }
    let name = drive
        .display()
        .to_string()
        .trim_end_matches('\\')
        .to_string();
    let mut message = format!(
        "Not enough space on {name}: this download needs about {} while installing",
        gb(peak)
    );
    if reserved > 0 {
        message += &format!(", other queued downloads need {}", gb(reserved));
    }
    message += &format!(
        ", and {name} has {} free. {} must stay free on every drive, so free up {} first",
        gb(free),
        gb(floor),
        gb(needed - free)
    );
    if let Some((alt, alt_free)) = alternative
        && alt_free >= peak + floor
    {
        let alt = alt.display().to_string().trim_end_matches('\\').to_string();
        message += &format!(" or download to {alt} ({} free)", gb(alt_free));
    }
    message.push('.');
    Err(message)
}

#[cfg(test)]
mod tests {
    use super::*;

    const ONIMUSHA: &str = "Genres/Tags: Action\nOriginal Size: 55.9 GB\nRepack Size: from 39.1 GB [Selective Download]";

    #[test]
    fn sizes_are_parsed_from_page_text() {
        assert_eq!(
            parse_size("from 39.1 GB [Selective Download]"),
            Some((39.1 * GIB as f64) as u64)
        );
        assert_eq!(parse_size("2.3 GB"), Some((2.3 * GIB as f64) as u64));
        assert_eq!(parse_size("850 MB"), Some(850 * 1024 * 1024));
        assert_eq!(parse_size("39,1 GB"), Some((39.1 * GIB as f64) as u64));
        assert_eq!(parse_size("N/A"), None);
    }

    #[test]
    fn direct_downloads_peak_at_extract_or_install() {
        let ddl = peak_bytes(ONIMUSHA, true).unwrap();
        let torrent = peak_bytes(ONIMUSHA, false).unwrap();
        // 39.1 + 55.9 = 95 GB either way here (installed > repack).
        assert_eq!(ddl, torrent);
        assert!((ddl as f64 / GIB as f64 - 95.0).abs() < 0.1);
        // A game that installs smaller than its repack peaks at extraction.
        let small = "Original Size: 10 GB\nRepack Size: 30 GB";
        assert_eq!(peak_bytes(small, true), Some(60 * GIB));
        assert_eq!(peak_bytes(small, false), Some(40 * GIB));
        assert_eq!(peak_bytes("no sizes", true), None);
    }

    #[test]
    fn onimusha_with_96_gb_free_is_refused_with_a_way_out() {
        let peak = peak_bytes(ONIMUSHA, true).unwrap();
        let err = check(
            Path::new("D:\\"),
            96 * GIB,
            peak,
            0,
            FLOOR_BYTES,
            Some((PathBuf::from("C:\\"), 160 * GIB)),
        )
        .unwrap_err();
        assert!(err.starts_with("Not enough space on D:"), "{err}");
        assert!(err.contains("50 GB must stay free"), "{err}");
        assert!(err.contains("or download to C: (160 GB free)"), "{err}");
    }

    #[test]
    fn small_downloads_pass_and_queued_ones_count() {
        let small = "Original Size: 5 GB\nRepack Size: 2.3 GB";
        let peak = peak_bytes(small, true).unwrap();
        let floor = FLOOR_BYTES;
        assert!(check(Path::new("D:\\"), 96 * GIB, peak, 0, floor, None).is_ok());
        // Another queued download already promised 40 GB of the 96.
        assert!(check(Path::new("D:\\"), 96 * GIB, peak, 40 * GIB, floor, None).is_err());
    }

    #[test]
    fn a_smaller_floor_lets_the_same_download_through_and_is_named_in_the_message() {
        let peak = 40 * GIB;
        assert!(check(Path::new("D:\\"), 70 * GIB, peak, 0, 50 * GIB, None).is_err());
        assert!(check(Path::new("D:\\"), 70 * GIB, peak, 0, 20 * GIB, None).is_ok());
        let err = check(Path::new("D:\\"), 50 * GIB, peak, 0, 20 * GIB, None).unwrap_err();
        assert!(err.contains("20 GB must stay free"), "{err}");
    }

    fn drive(root: &str, free_gb: u64) -> Drive {
        Drive {
            root: PathBuf::from(root),
            free_bytes: free_gb * GIB,
        }
    }

    #[test]
    fn the_other_drive_hint_uses_real_fixed_drives_with_room() {
        let drives = [drive("C:\\", 10), drive("E:\\", 300), drive("G:\\", 200)];
        // Download is on E: so the hint is the roomiest other drive that fits.
        let hint = other_drive(&drives, Path::new(r"E:\Downloads\x"), 90 * GIB).unwrap();
        assert_eq!(hint, (PathBuf::from("G:\\"), 200 * GIB));
        // Nothing fits: no hint (C: is too small, E: is the current drive).
        assert_eq!(other_drive(&drives, Path::new(r"G:\x"), 400 * GIB), None);
        // Drive letters compare without regard to case.
        let hint = other_drive(&drives, Path::new(r"e:\x"), 1).unwrap();
        assert_ne!(hint.0, PathBuf::from("E:\\"));
        // A PC with no D: never gets one named.
        assert!(other_drive(&[drive("C:\\", 500)], Path::new(r"C:\x"), 1).is_none());
    }

    #[test]
    fn installed_size_falls_back_to_the_repack_size() {
        assert_eq!(installed_bytes(ONIMUSHA), Some((55.9 * GIB as f64) as u64));
        assert_eq!(installed_bytes("Repack Size: 2 GB"), Some(2 * GIB));
        assert_eq!(installed_bytes("no sizes"), None);
    }

    #[test]
    fn drive_letters_compare_without_regard_to_case() {
        assert!(same_drive(Path::new(r"d:\Games\a"), Path::new(r"D:\Other")));
        assert!(!same_drive(Path::new(r"D:\Games"), Path::new(r"E:\Games")));
    }

    #[test]
    fn drive_roots() {
        assert_eq!(
            drive_root(Path::new(r"D:\Downloads\abc")),
            PathBuf::from(r"D:\")
        );
    }
}
