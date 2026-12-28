//! S-Games shortcuts (a `.lnk` plus a high-resolution `.ico` per game) and the
//! save-backup template (an Apollo `prep-cmd` that backs up saves before launch).

use crate::error::ApolloError;
use image::{DynamicImage, ImageFormat, RgbaImage, imageops::FilterType};
use serde_json::{Value, json};
use std::io::Cursor;
use std::path::{Path, PathBuf};

/// Folder inside the games folder that holds the game shortcuts.
const SHORTCUT_FOLDER: &str = "S-Games";
const ICON_SIZE: u32 = 256;

/// Backups made within this many hours of the last one are skipped.
const BACKUP_THROTTLE_HOURS: u32 = 3;
/// Backups older than this are pruned.
const BACKUP_RETENTION_DAYS: u32 = 3;

/// Characters Windows does not allow in file names.
pub fn safe_file_name(name: &str) -> String {
    let cleaned: String = name
        .chars()
        .map(|c| {
            if r#"<>:"/\|?*"#.contains(c) || c.is_control() {
                ' '
            } else {
                c
            }
        })
        .collect();
    let trimmed = cleaned.split_whitespace().collect::<Vec<_>>().join(" ");
    trimmed.trim_end_matches(['.', ' ']).to_string()
}

/// Where the game shortcuts and their icons live: `<games folder>\S-Games`.
pub fn shortcut_dir() -> PathBuf {
    kynthos_config::games_root::games_root().join(SHORTCUT_FOLDER)
}

pub fn shortcut_path(name: &str) -> PathBuf {
    shortcut_dir().join(format!("{}.lnk", safe_file_name(name)))
}

pub fn icon_path(name: &str) -> PathBuf {
    shortcut_dir()
        .join("icons")
        .join(format!("{}.ico", safe_file_name(name)))
}

/// A square 256x256 `.ico` from any cover (centred, transparent padding).
pub fn make_icon(image_bytes: &[u8]) -> Result<Vec<u8>, ApolloError> {
    let img =
        image::load_from_memory(image_bytes).map_err(|e| ApolloError::Image(e.to_string()))?;
    let scaled = img.resize(ICON_SIZE, ICON_SIZE, FilterType::Lanczos3);
    let mut canvas = RgbaImage::new(ICON_SIZE, ICON_SIZE);
    let x = (ICON_SIZE - scaled.width()) / 2;
    let y = (ICON_SIZE - scaled.height()) / 2;
    image::imageops::overlay(&mut canvas, &scaled.to_rgba8(), x.into(), y.into());
    let mut out = Cursor::new(Vec::new());
    DynamicImage::ImageRgba8(canvas)
        .write_to(&mut out, ImageFormat::Ico)
        .map_err(|e| ApolloError::Image(e.to_string()))?;
    Ok(out.into_inner())
}

/// PowerShell single-quoted literal (single quotes doubled).
fn ps_quote(s: &str) -> String {
    format!("'{}'", s.replace('\'', "''"))
}

/// Writes the icon and creates (or replaces) the game's shortcut.
pub fn create_shortcut(
    name: &str,
    exe: &Path,
    working_dir: &Path,
    cover: Option<&Path>,
) -> Result<PathBuf, ApolloError> {
    let lnk = shortcut_path(name);
    std::fs::create_dir_all(shortcut_dir().join("icons"))?;

    let icon = match cover.and_then(|c| std::fs::read(c).ok()) {
        Some(bytes) => {
            let ico = icon_path(name);
            std::fs::write(&ico, make_icon(&bytes)?)?;
            ico
        }
        None => exe.to_path_buf(),
    };

    let script = format!(
        "$s = (New-Object -ComObject WScript.Shell).CreateShortcut({lnk}); \
         $s.TargetPath = {exe}; $s.WorkingDirectory = {dir}; $s.IconLocation = {icon}; $s.Save()",
        lnk = ps_quote(&lnk.display().to_string()),
        exe = ps_quote(&exe.display().to_string()),
        dir = ps_quote(&working_dir.display().to_string()),
        icon = ps_quote(&format!("{},0", icon.display())),
    );
    let status = std::process::Command::new("powershell")
        .args(["-NoProfile", "-NonInteractive", "-Command", &script])
        .status()?;
    if !status.success() {
        return Err(ApolloError::Other(format!(
            "Could not create the shortcut ({status})"
        )));
    }
    Ok(lnk)
}

/// Removes the game's shortcut and icon, if present.
pub fn remove_shortcut(name: &str) {
    let _ = std::fs::remove_file(shortcut_path(name));
    let _ = std::fs::remove_file(icon_path(name));
}

// ---------------------------------------------------------------- Save backups

/// Backs up a save file or folder before launch. Mirrors
/// C:\Tools\convergence-save-backup.ps1: skip if the newest backup is under
/// 3 hours old, prune backups older than 3 days but never the newest 10 (as kynthos-launch `saves`). Folders are
/// zipped. With `-After` (the game has ended) it copies whenever a save file is newer than the newest copy.
const BACKUP_SCRIPT: &str = r#"param(
    [Parameter(Mandatory = $true)][string]$Source,
    [Parameter(Mandatory = $true)][string]$Dest,
    [Parameter(Mandatory = $true)][string]$Name,
    [int]$ThrottleHours = 3,
    [int]$RetentionDays = 3,
    [switch]$After
)
# Written by Kynthos. Runs as an Apollo prep-cmd before (and after) the game.
if (-not (Test-Path -LiteralPath $Source)) {
    $warning = "[kynthos-save-backup] $Source not found -- skipping."
    Write-Output $warning
    try {
        $line = "{0} {1}: {2}" -f (Get-Date -Format "yyyy-MM-dd HH:mm:ss"), $Name, $warning
        $log = Join-Path $PSScriptRoot 'kynthos-save-backup.log'
        Add-Content -LiteralPath $log -Value $line
        # Keep the log small: over 256 KB, only the last 200 lines stay.
        if ((Get-Item -LiteralPath $log).Length -gt 262144) {
            $tail = Get-Content -LiteralPath $log -Tail 200
            Set-Content -LiteralPath $log -Value $tail
        }
    } catch { }
    exit 0
}
New-Item -ItemType Directory -Force -Path $Dest | Out-Null
$pattern = "$Name`_*"
$latest = Get-ChildItem -LiteralPath $Dest -Filter $pattern -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
$skip = $latest -and ((Get-Date) - $latest.LastWriteTime).TotalHours -lt $ThrottleHours
$tag = ''
if ($After) {
    # Launchers can still write for a moment after the game closes.
    Start-Sleep -Seconds 5
    $changed = Get-Item -LiteralPath $Source
    if ($changed -is [System.IO.DirectoryInfo]) {
        $changed = @($changed) + @(Get-ChildItem -LiteralPath $Source -Recurse -Force) |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
    }
    $skip = $latest -and $changed.LastWriteTime -le $latest.LastWriteTime
    $tag = '.after'
}
if ($skip) {
    Write-Output "[kynthos-save-backup] The latest backup is recent enough -- skipping."
} else {
    $stamp = Get-Date -Format "yyyy-MM-dd_HHmmss"
    if ((Get-Item -LiteralPath $Source) -is [System.IO.DirectoryInfo]) {
        Compress-Archive -Path (Join-Path $Source '*') -DestinationPath (Join-Path $Dest "$Name`_$stamp$tag.zip") -Force
    } else {
        $ext = [System.IO.Path]::GetExtension($Source)
        Copy-Item -LiteralPath $Source -Destination (Join-Path $Dest "$Name`_$stamp$tag$ext") -Force
    }
    Write-Output "[kynthos-save-backup] Backed up $Source"
}
$cutoff = (Get-Date).AddDays(-$RetentionDays)
Get-ChildItem -LiteralPath $Dest -Filter $pattern -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -Skip 10 |
    Where-Object { $_.LastWriteTime -lt $cutoff } | Remove-Item -Force
"#;

pub fn backup_script_path() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id())
        .join("apollo")
        .join("kynthos-save-backup.ps1")
}

/// Writes the backup script where the prep-cmd expects it.
pub fn install_backup_script() -> Result<PathBuf, ApolloError> {
    let path = backup_script_path();
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    std::fs::write(&path, BACKUP_SCRIPT)?;
    Ok(path)
}

/// Checks a save-backup folder before it goes into a prep-cmd command line:
/// an absolute `X:\...` path below a drive root, with nothing that could end
/// the quoted argument or be expanded (`"`, `%`, control characters). Returns
/// it without a trailing backslash, which would escape the closing quote.
pub fn checked_backup_path(raw: &str) -> Result<String, String> {
    let p = raw.trim().trim_end_matches(['\\', '/']).to_string();
    if p.chars().any(|c| c == '"' || c == '%' || c.is_control()) {
        return Err(format!(
            "{raw} contains a character a folder path cannot use here"
        ));
    }
    let b = p.as_bytes();
    let drive_path = b.len() > 3
        && b[0].is_ascii_alphabetic()
        && b[1] == b':'
        && (b[2] == b'\\' || b[2] == b'/');
    if !drive_path {
        return Err(format!(
            "{raw} must be a full folder path below a drive, like D:\\Backups\\Saves"
        ));
    }
    if p.split(['\\', '/']).any(|part| part == "..") {
        return Err(format!("{raw} must not contain .."));
    }
    Ok(p)
}

/// Deletes this game's backups (`<Name>_<stamp>.*` files the backup script
/// wrote) from `dest`, leaving everything else there alone: one backup folder
/// can hold several games' saves. Returns how many files went.
pub fn delete_backups(dest: &Path, name: &str) -> usize {
    let prefix = format!("{}_", safe_file_name(name)).to_ascii_lowercase();
    let Ok(entries) = std::fs::read_dir(dest) else {
        return 0;
    };
    entries
        .flatten()
        .filter(|e| e.file_type().is_ok_and(|t| t.is_file()))
        .filter(|e| {
            e.file_name()
                .to_string_lossy()
                .to_ascii_lowercase()
                .starts_with(&prefix)
        })
        .filter(|e| std::fs::remove_file(e.path()).is_ok())
        .count()
}

/// The prep-cmd entry for one game's save backup. `source` and `dest` must
/// have passed `checked_backup_path`.
pub fn backup_prep_cmd(script: &Path, source: &str, dest: &str, name: &str) -> Value {
    let cmd = format!(
        "powershell.exe -ExecutionPolicy Bypass -WindowStyle Hidden -File \"{}\" -Source \"{}\" -Dest \"{}\" -Name \"{}\" -ThrottleHours {} -RetentionDays {}",
        script.display(),
        source,
        dest,
        safe_file_name(name),
        BACKUP_THROTTLE_HOURS,
        BACKUP_RETENTION_DAYS
    );
    json!({ "do": cmd, "undo": format!("{cmd} -After"), "elevated": false })
}

/// Returns `app` with Kynthos's backup entry replaced by `entry` (or removed when
/// `None`). Other prep-cmd entries, such as hand-made ones, are kept.
pub fn with_backup_prep_cmd(app: &Value, entry: Option<Value>) -> Value {
    crate::profile::with_prep_cmd(app, "kynthos-save-backup.ps1", entry)
}

// ---------------------------------------------------------------- Display mode

/// Sets Windows scaling and the taskbar for portrait or landscape streams
/// (see scripts/kynthos-display-mode.ps1). Apollo runs it as a prep-cmd.
const DISPLAY_SCRIPT: &str = include_str!("../scripts/kynthos-display-mode.ps1");

pub fn display_script_path() -> PathBuf {
    backup_script_path().with_file_name(crate::profile::DISPLAY_SCRIPT_NAME)
}

/// Writes the display-mode script where its prep-cmd expects it.
pub fn install_display_script() -> Result<PathBuf, ApolloError> {
    let path = display_script_path();
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    std::fs::write(&path, DISPLAY_SCRIPT)?;
    Ok(path)
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::RgbImage;

    /// Runs the real backup script (copied into `dir`) for a source that does not exist.
    #[cfg(windows)]
    fn run_backup_script_for_missing_source(dir: &std::path::Path) -> std::process::ExitStatus {
        let script = dir.join("kynthos-save-backup.ps1");
        std::fs::write(&script, BACKUP_SCRIPT).unwrap();
        std::process::Command::new("powershell.exe")
            .args([
                "-NoProfile",
                "-NonInteractive",
                "-ExecutionPolicy",
                "Bypass",
                "-File",
            ])
            .arg(&script)
            .arg("-Source")
            .arg(dir.join("no-such-save"))
            .arg("-Dest")
            .arg(dir.join("dest"))
            .args(["-Name", "Test"])
            .status()
            .expect("powershell runs")
    }

    #[cfg(windows)]
    #[test]
    fn the_backup_script_logs_a_missing_source_and_keeps_the_log_small() {
        let dir =
            std::env::temp_dir().join(format!("kynthos-backup-script-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let log = dir.join("kynthos-save-backup.log");

        assert!(run_backup_script_for_missing_source(&dir).success());
        let first = std::fs::read_to_string(&log).unwrap();
        assert!(first.contains("Test") && first.contains("not found"));

        let filler: String = (0..8000).map(|i| format!("old line {i:0>40}\n")).collect();
        assert!(filler.len() > 262_144);
        std::fs::write(&log, filler).unwrap();
        assert!(run_backup_script_for_missing_source(&dir).success());
        let trimmed = std::fs::read_to_string(&log).unwrap();
        assert!(
            trimmed.lines().count() <= 201,
            "{} lines",
            trimmed.lines().count()
        );
        assert!(trimmed.contains(&format!("old line {:0>40}", 7999)));
        assert!(!trimmed.contains(&format!("old line {:0>40}", 0)));
        assert!(trimmed.lines().last().unwrap().contains("not found"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn the_backup_script_keeps_three_days_of_backups_by_default() {
        assert!(BACKUP_SCRIPT.contains("[int]$RetentionDays = 3"));
        assert!(BACKUP_SCRIPT.contains("[int]$ThrottleHours = 3"));
    }

    #[test]
    fn backup_paths_cannot_break_the_command_line() {
        assert_eq!(
            checked_backup_path(r" D:\Backups\Saves\ ").unwrap(),
            r"D:\Backups\Saves"
        );
        for bad in [
            r#"D:\x" -Name "y"#,
            r"D:\%USERPROFILE%",
            r"D:\",
            "D:",
            r"Saves\Game",
            r"\\server\share",
            r"D:\Games\..\Projects",
        ] {
            assert!(checked_backup_path(bad).is_err(), "{bad} was accepted");
        }
    }

    #[test]
    fn deleting_backups_leaves_other_games_alone() {
        let dir = std::env::temp_dir().join(format!("kynthos-backups-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("Sekiro_folder")).unwrap();
        for f in [
            "Sekiro_2026-10-01_120000.zip",
            "Sekiro_2026-10-02_120000.zip",
            "Elden Ring_2026-10-01_120000.zip",
            "notes.txt",
        ] {
            std::fs::write(dir.join(f), b"x").unwrap();
        }
        assert_eq!(delete_backups(&dir, "Sekiro"), 2);
        assert!(dir.join("Elden Ring_2026-10-01_120000.zip").exists());
        assert!(dir.join("notes.txt").exists());
        // Folders are never deleted, even with a matching name.
        assert!(dir.join("Sekiro_folder").exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn file_names_lose_forbidden_characters() {
        assert_eq!(safe_file_name("NieR: Automata"), "NieR Automata");
        assert_eq!(safe_file_name("A/B\\C?"), "A B C");
        assert_eq!(safe_file_name("Trailing dot."), "Trailing dot");
    }

    #[test]
    fn icon_is_a_256_square_ico() {
        let mut png = Cursor::new(Vec::new());
        DynamicImage::ImageRgb8(RgbImage::new(528, 704))
            .write_to(&mut png, ImageFormat::Png)
            .unwrap();
        let ico = make_icon(&png.into_inner()).unwrap();
        let back = image::load_from_memory_with_format(&ico, ImageFormat::Ico).unwrap();
        assert_eq!((back.width(), back.height()), (256, 256));
    }

    #[test]
    fn powershell_quotes_are_escaped() {
        assert_eq!(ps_quote("Tom's Game"), "'Tom''s Game'");
    }

    #[test]
    fn backup_entry_replaces_only_fits_own_prep_cmd() {
        let script = Path::new(r"C:\cfg\kynthos-save-backup.ps1");
        let hand_made =
            json!({"do": "C:\\Tools\\convergence-save-backup.ps1", "undo": "x", "elevated": false});
        let app = json!({"name": "ER", "prep-cmd": [hand_made.clone()]});

        let first =
            with_backup_prep_cmd(&app, Some(backup_prep_cmd(script, "C:\\s", "D:\\b", "ER")));
        assert_eq!(first["prep-cmd"].as_array().unwrap().len(), 2);

        let second = with_backup_prep_cmd(
            &first,
            Some(backup_prep_cmd(script, "C:\\s2", "D:\\b", "ER")),
        );
        let cmds = second["prep-cmd"].as_array().unwrap();
        assert_eq!(cmds.len(), 2);
        assert_eq!(cmds[0], hand_made);
        assert!(cmds[1]["do"].as_str().unwrap().contains("C:\\s2"));

        let removed = with_backup_prep_cmd(&second, None);
        assert_eq!(removed["prep-cmd"].as_array().unwrap(), &vec![hand_made]);
    }

    #[test]
    fn removing_the_only_entry_drops_the_key() {
        let script = Path::new(r"C:\cfg\kynthos-save-backup.ps1");
        let app = with_backup_prep_cmd(
            &json!({"name": "x"}),
            Some(backup_prep_cmd(script, "a", "b", "x")),
        );
        assert!(with_backup_prep_cmd(&app, None).get("prep-cmd").is_none());
    }
}
