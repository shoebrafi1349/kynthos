//! The Apps page: every Apollo app (games, Desktop, tools), launched, quit,
//! edited, added or deleted from Kynthos, so Apollo's web page is never needed.
//!
//! Apollo ends the running app whenever its app list is saved. So while
//! anything runs or a device is connected, an edit is queued and written
//! when the stream ends: the same wait the one-off launch restore uses.

use crate::profile::{self, LandscapeSettings, Orientation};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use specta::Type;
use std::path::Path;

/// What an app is, for the list's labels and which settings apply.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum AppKind {
    /// Runs a program directly.
    Game,
    /// No command: Apollo streams the desktop.
    Desktop,
    /// Runs through a script host (Close All Games, Restart Apollo).
    Tool,
}

/// One Apollo app as the Apps page lists it.
#[derive(Debug, Clone, Serialize, Type)]
pub struct AppRow {
    pub uuid: String,
    pub name: String,
    /// Apollo's command as stored (paths may be quoted).
    pub cmd: String,
    pub working_dir: String,
    pub kind: AppKind,
    pub shape: Orientation,
    pub resolution_boost: u64,
    pub elevated: bool,
    pub quit_on_disconnect: bool,
    /// Where saves are backed up before launch, when that is on.
    pub save_backup_folder: Option<String>,
    /// The picture Apollo shows, as a file that exists.
    pub image_file: Option<String>,
    /// Running on the PC right now.
    pub running: bool,
    /// The library game linked to it, if any.
    pub game_key: Option<String>,
    /// Edits wait for the stream to end.
    pub pending: bool,
    /// The catalog's view of a desktop entry ("Desktop", "Windows Desktop"): its Kynthos name, SteamGridDB
    /// game id and picture key. `None` for every other app.
    pub desktop: Option<crate::links::AppLink>,
}

/// Turns a save backup on: back up `source` into `dest` before each launch.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
pub struct BackupTarget {
    pub source: String,
    pub dest: String,
}

/// An edit to one app. Fields left out stay as they are.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize, Type)]
pub struct AppPatch {
    pub name: Option<String>,
    /// The command as typed: `"C:\path\game.exe" --args` or a bare path.
    pub cmd: Option<String>,
    pub working_dir: Option<String>,
    pub shape: Option<Orientation>,
    pub resolution_boost: Option<u64>,
    pub elevated: Option<bool>,
    pub quit_on_disconnect: Option<bool>,
    /// Turns the save backup on (or moves it).
    pub backup: Option<BackupTarget>,
    /// Turns the save backup off.
    #[serde(default)]
    pub backup_off: bool,
    /// A SteamGridDB picture to upload as Apollo's cover (done straight
    /// away: uploading a picture does not touch the app list).
    pub cover_url: Option<String>,
    /// Set by the service from `cover_url` once uploaded.
    #[serde(skip)]
    #[specta(skip)]
    pub image_path: Option<String>,
    /// The name shown in Kynthos only; empty goes back to the host's name. Saved at once, never sent to the host.
    #[serde(default)]
    pub display_name: Option<String>,
    /// The SteamGridDB game to take art from; 0 goes back to matching by name. Saved at once.
    #[serde(default)]
    pub sgdb_game_id: Option<u64>,
}

impl AppPatch {
    /// `newer` on top of `self`: each field the newer edit sets wins.
    pub fn merged(self, newer: AppPatch) -> AppPatch {
        let (backup, backup_off) = if newer.backup.is_some() || newer.backup_off {
            (newer.backup, newer.backup_off)
        } else {
            (self.backup, self.backup_off)
        };
        AppPatch {
            name: newer.name.or(self.name),
            cmd: newer.cmd.or(self.cmd),
            working_dir: newer.working_dir.or(self.working_dir),
            shape: newer.shape.or(self.shape),
            resolution_boost: newer.resolution_boost.or(self.resolution_boost),
            elevated: newer.elevated.or(self.elevated),
            quit_on_disconnect: newer.quit_on_disconnect.or(self.quit_on_disconnect),
            backup,
            backup_off,
            cover_url: newer.cover_url.or(self.cover_url),
            image_path: newer.image_path.or(self.image_path),
            display_name: newer.display_name.or(self.display_name),
            sgdb_game_id: newer.sgdb_game_id.or(self.sgdb_game_id),
        }
    }
}

/// Whether a save went to Apollo now or waits for the stream to end.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum SaveOutcome {
    Saved,
    Queued,
}

/// One change to Apollo's app list that waits for the stream to end.
#[derive(Debug, Clone, PartialEq)]
pub enum QueuedEdit {
    Edit(String, AppPatch),
    Create(AppPatch),
    Delete(String),
}

/// The queue of waiting changes, oldest first.
#[derive(Debug, Default)]
pub struct PendingEdits {
    pub edits: Vec<QueuedEdit>,
    /// A task is already waiting for the stream to end.
    pub waiting: bool,
}

impl PendingEdits {
    /// Adds a change: a second edit of the same app merges into the first,
    /// a delete drops that app's waiting edits, an edit of an app waiting to
    /// be deleted is dropped.
    pub fn add(&mut self, edit: QueuedEdit) {
        match edit {
            QueuedEdit::Edit(uuid, patch) => {
                if self
                    .edits
                    .iter()
                    .any(|e| matches!(e, QueuedEdit::Delete(u) if *u == uuid))
                {
                    return;
                }
                if let Some(QueuedEdit::Edit(_, old)) = self
                    .edits
                    .iter_mut()
                    .find(|e| matches!(e, QueuedEdit::Edit(u, _) if *u == uuid))
                {
                    *old = std::mem::take(old).merged(patch);
                    return;
                }
                self.edits.push(QueuedEdit::Edit(uuid, patch));
            }
            QueuedEdit::Delete(uuid) => {
                self.edits
                    .retain(|e| !matches!(e, QueuedEdit::Edit(u, _) if *u == uuid));
                if !self.edits.contains(&QueuedEdit::Delete(uuid.clone())) {
                    self.edits.push(QueuedEdit::Delete(uuid));
                }
            }
            create => self.edits.push(create),
        }
    }

    /// Apps with a waiting edit or delete.
    pub fn uuids(&self) -> Vec<String> {
        self.edits
            .iter()
            .filter_map(|e| match e {
                QueuedEdit::Edit(u, _) | QueuedEdit::Delete(u) => Some(u.clone()),
                QueuedEdit::Create(_) => None,
            })
            .collect()
    }

    /// Names of apps waiting to be added.
    pub fn new_names(&self) -> Vec<String> {
        self.edits
            .iter()
            .filter_map(|e| match e {
                QueuedEdit::Create(p) => p.name.clone(),
                _ => None,
            })
            .collect()
    }
}

/// What is waiting, for the Apps page's banner.
#[derive(Debug, Clone, Default, Serialize, Type)]
pub struct PendingSummary {
    pub uuids: Vec<String>,
    pub new_apps: Vec<String>,
}

/// A .lnk shortcut's target, for "From a shortcut".
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
pub struct ShortcutTarget {
    pub target: String,
    pub arguments: String,
    pub working_dir: String,
    /// `target` and `arguments` as one Apollo command.
    pub cmd: String,
}

/// What an app is. With a command: a program is a Game, a script host a Tool.
/// Without one, three cases (no variant exists for them, so they map onto the
/// three we have):
/// - a remote-session entry (image path under `remote-session/`, or the names
///   Remote Input and Remote Monitor) is a Tool;
/// - a non-empty `detached` list means Apollo starts the game itself: a Game
///   (Zelda is stored this way);
/// - anything else is the real Desktop entry (command-less, nothing detached),
///   which is also what a brand new app without a command is until it gets one.
pub fn kind(app: &Value) -> AppKind {
    // "Windows Desktop" runs a harmless command to keep the session open, but it is the desktop,
    // not a game (round 49 migration: it replaces Remote Input and Remote Monitor).
    if is_windows_desktop(app) {
        return AppKind::Desktop;
    }
    match profile::cmd_exe(app) {
        Some(_) if profile::launches_program(app) => AppKind::Game,
        Some(_) => AppKind::Tool,
        None if is_remote_session(app) => AppKind::Tool,
        None if has_detached(app) => AppKind::Game,
        None => AppKind::Desktop,
    }
}

/// Whether the display-orientation prep commands apply: not to the real
/// Desktop (it streams whatever is on screen) and not to the remote-session
/// entries (they never start a game window).
pub fn takes_orientation(app: &Value) -> bool {
    kind(app) != AppKind::Desktop && !is_remote_session(app)
}

fn is_windows_desktop(app: &Value) -> bool {
    app.get("name")
        .and_then(Value::as_str)
        .is_some_and(|n| n.trim().eq_ignore_ascii_case("windows desktop"))
}

fn is_remote_session(app: &Value) -> bool {
    let image = app
        .get("image-path")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .replace('\\', "/")
        .to_lowercase();
    let name = app
        .get("name")
        .and_then(Value::as_str)
        .unwrap_or_default()
        .trim()
        .to_lowercase();
    image.starts_with("remote-session/") || name == "remote input" || name == "remote monitor"
}

fn has_detached(app: &Value) -> bool {
    app.get("detached")
        .and_then(Value::as_array)
        .is_some_and(|d| !d.is_empty())
}

/// `true` when the program a command starts exists (Desktop has none).
pub fn command_exists(cmd: &str) -> bool {
    profile::cmd_exe(&json!({ "cmd": cmd })).is_some_and(|exe| Path::new(&exe).is_file())
}

/// A command as Apollo stores it: an unquoted path with spaces that is a file
/// gets quotes; anything else (already quoted, or with arguments) is kept.
pub fn normalize_cmd(raw: &str) -> String {
    let t = raw.trim();
    if t.is_empty() || t.starts_with('"') {
        return t.to_string();
    }
    if t.contains(' ') && Path::new(t).is_file() {
        return format!("\"{t}\"");
    }
    t.to_string()
}

/// A folder as Apollo stores it: quoted, or empty.
pub fn quote_dir(raw: &str) -> String {
    let t = profile::unquote(raw);
    if t.is_empty() {
        String::new()
    } else {
        format!("\"{t}\"")
    }
}

/// The command for a shortcut's target and arguments.
pub fn shortcut_cmd(target: &str, arguments: &str) -> String {
    let target = target.trim();
    let quoted = if target.contains(' ') {
        format!("\"{target}\"")
    } else {
        target.to_string()
    };
    match arguments.trim() {
        "" => quoted,
        args => format!("{quoted} {args}"),
    }
}

/// Everything in `patch` except shape, picture and save backup, written
/// onto `app`. Those three need files or uploads and are applied by the
/// service around this.
pub fn with_fields(app: &Value, patch: &AppPatch) -> Value {
    let mut app = app.clone();
    if let Some(obj) = app.as_object_mut() {
        if let Some(name) = &patch.name {
            obj.insert("name".into(), json!(name.trim()));
        }
        if let Some(cmd) = &patch.cmd {
            obj.insert("cmd".into(), json!(normalize_cmd(cmd)));
        }
        if let Some(dir) = &patch.working_dir {
            obj.insert("working-dir".into(), json!(quote_dir(dir)));
        }
        if let Some(e) = patch.elevated {
            obj.insert("elevated".into(), json!(e));
        }
        if let Some(q) = patch.quit_on_disconnect {
            obj.insert("terminate-on-pause".into(), json!(q));
        }
        if let Some(b) = patch.resolution_boost {
            obj.insert("scale-factor".into(), json!(b));
        }
        if let Some(path) = &patch.image_path {
            obj.insert("image-path".into(), json!(path));
        }
    }
    app
}

/// The host cannot rename its desktop app, and phones on older builds find it by name: an edit of a desktop
/// entry never carries a new name to it.
pub fn keeping_desktop_name(app: &Value, patch: &AppPatch) -> AppPatch {
    let mut patch = patch.clone();
    let name = app.get("name").and_then(Value::as_str).unwrap_or_default();
    if crate::screen_guard::is_desktop(name) {
        patch.name = None;
    }
    patch
}

/// The landscape settings an edit should keep: the remembered ones with the
/// new resolution boost, if any.
pub fn landscape_after(remembered: &LandscapeSettings, patch: &AppPatch) -> LandscapeSettings {
    LandscapeSettings {
        virtual_display: remembered.virtual_display,
        scale_factor: patch.resolution_boost.unwrap_or(remembered.scale_factor),
    }
}

/// The shape an app is set up for now.
pub fn current_shape(app: &Value) -> Orientation {
    if profile::is_portrait_setup(app) {
        Orientation::Portrait
    } else {
        Orientation::Landscape
    }
}

/// The save backup destination in an app's prep-cmd, if any.
pub fn save_backup_dest(app: &Value) -> Option<String> {
    app.get("prep-cmd")?.as_array()?.iter().find_map(|c| {
        let cmd = c.get("do")?.as_str()?;
        if !crate::profile::names_script(cmd, "kynthos-save-backup.ps1") {
            return None;
        }
        let rest = cmd.split("-Dest \"").nth(1)?;
        Some(rest.split('"').next()?.to_string())
    })
}

/// Checks an edit before anything is saved or queued.
pub fn validate(patch: &AppPatch, creating: bool) -> Result<(), String> {
    if let Some(name) = &patch.name
        && name.trim().is_empty()
    {
        return Err("The app needs a name".into());
    }
    if creating && patch.name.as_deref().is_none_or(|n| n.trim().is_empty()) {
        return Err("The app needs a name".into());
    }
    if let Some(b) = patch.resolution_boost
        && !crate::service::RESOLUTION_BOOSTS.contains(&b)
    {
        return Err(format!(
            "Resolution boost must be one of {:?}",
            crate::service::RESOLUTION_BOOSTS
        ));
    }
    for text in [&patch.name, &patch.cmd, &patch.working_dir]
        .into_iter()
        .flatten()
    {
        if text.chars().any(char::is_control) {
            return Err("A field contains a line break or control character".into());
        }
    }
    Ok(())
}

/// Reads a .lnk shortcut through Windows' own shortcut object. The path is
/// handed over in an environment variable, never inside the script text.
#[cfg(windows)]
pub fn read_shortcut(path: &Path) -> Result<ShortcutTarget, String> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let is_lnk = path
        .extension()
        .is_some_and(|e| e.eq_ignore_ascii_case("lnk"));
    if !is_lnk || !path.is_file() {
        return Err(format!("{} is not a shortcut (.lnk)", path.display()));
    }
    let script = "$s = (New-Object -ComObject WScript.Shell).CreateShortcut($env:KYNTHOS_LNK); \
        [pscustomobject]@{ target = $s.TargetPath; arguments = $s.Arguments; working_dir = $s.WorkingDirectory } | ConvertTo-Json -Compress";
    let out = std::process::Command::new("powershell.exe")
        .args(["-NoProfile", "-NonInteractive", "-Command", script])
        .env("KYNTHOS_LNK", path)
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .map_err(|e| format!("Could not run PowerShell: {e}"))?;
    if !out.status.success() {
        return Err(String::from_utf8_lossy(&out.stderr).trim().to_string());
    }
    #[derive(Deserialize)]
    struct Raw {
        target: Option<String>,
        arguments: Option<String>,
        working_dir: Option<String>,
    }
    let raw: Raw = serde_json::from_slice(&out.stdout)
        .map_err(|e| format!("Unreadable shortcut answer: {e}"))?;
    let target = raw.target.unwrap_or_default();
    if target.is_empty() {
        return Err("The shortcut has no target (a Store app or a link to a web page?)".into());
    }
    let arguments = raw.arguments.unwrap_or_default();
    let working_dir = raw
        .working_dir
        .filter(|d| !d.is_empty())
        .or_else(|| Path::new(&target).parent().map(|p| p.display().to_string()))
        .unwrap_or_default();
    Ok(ShortcutTarget {
        cmd: shortcut_cmd(&target, &arguments),
        target,
        arguments,
        working_dir,
    })
}

#[cfg(not(windows))]
pub fn read_shortcut(path: &Path) -> Result<ShortcutTarget, String> {
    Err(format!(
        "{}: shortcuts are read on Windows only",
        path.display()
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn quoting_and_kinds_ignore_which_drive_holds_the_games() {
        assert_eq!(quote_dir(r"G:\Spiele\GoW"), "\"G:\\Spiele\\GoW\"");
        assert_eq!(
            kind(&json!({ "cmd": "\"G:\\Spiele\\ELDEN RING\\Game\\eldenring.exe\"" })),
            AppKind::Game
        );
    }

    #[test]
    fn kinds_follow_the_command() {
        assert_eq!(kind(&json!({ "name": "Desktop" })), AppKind::Desktop);
        assert_eq!(
            kind(&json!({ "cmd": "\"D:\\Games\\ELDEN RING\\Game\\eldenring.exe\"" })),
            AppKind::Game
        );
        assert_eq!(
            kind(&json!({ "cmd": "powershell.exe -File C:\\Tools\\close-all.ps1" })),
            AppKind::Tool
        );
    }

    #[test]
    fn command_less_apps_are_told_apart() {
        assert_eq!(
            kind(&json!({ "name": "Zelda", "detached": ["\"D:\\Games\\z.exe\""] })),
            AppKind::Game
        );
        assert_eq!(
            kind(&json!({ "name": "Zelda", "detached": [] })),
            AppKind::Desktop
        );
        assert_eq!(kind(&json!({ "name": "Remote Input" })), AppKind::Tool);
        assert_eq!(
            kind(
                &json!({ "name": "Windows Desktop", "cmd": r"C:\Windows\System32\PING.EXE -t 127.0.0.1" })
            ),
            AppKind::Desktop
        );
        assert!(!takes_orientation(&json!({ "name": "Windows Desktop" })));
        assert_eq!(kind(&json!({ "name": "Remote Monitor" })), AppKind::Tool);
        assert_eq!(
            kind(&json!({ "name": "X", "image-path": "remote-session/input.png" })),
            AppKind::Tool
        );
        assert_eq!(
            kind(&json!({ "name": "Desktop", "image-path": "desktop.png" })),
            AppKind::Desktop
        );
    }

    #[test]
    fn orientation_applies_to_games_not_desktop_or_remote_entries() {
        assert!(!takes_orientation(&json!({ "name": "Desktop" })));
        assert!(!takes_orientation(&json!({ "name": "Remote Input" })));
        assert!(takes_orientation(
            &json!({ "name": "Zelda", "detached": ["z.exe"] })
        ));
        assert!(takes_orientation(&json!({ "cmd": "\"D:\\g\\a.exe\"" })));
    }

    #[test]
    fn shortcut_commands_quote_paths_with_spaces() {
        assert_eq!(
            shortcut_cmd(
                r"D:\Games\ERRv2.2.9.6\internals\launcher\ReforgedLauncher.exe",
                "--alt-save-profile-1"
            ),
            r"D:\Games\ERRv2.2.9.6\internals\launcher\ReforgedLauncher.exe --alt-save-profile-1"
        );
        assert_eq!(
            shortcut_cmd(r"D:\Games\God of War\GoW.exe", ""),
            "\"D:\\Games\\God of War\\GoW.exe\""
        );
        assert_eq!(
            shortcut_cmd(r"D:\My Games\x.exe", " -w "),
            "\"D:\\My Games\\x.exe\" -w"
        );
    }

    #[test]
    fn typed_commands_keep_quotes_and_arguments() {
        assert_eq!(
            normalize_cmd("  \"C:\\a b\\x.exe\" -y "),
            "\"C:\\a b\\x.exe\" -y"
        );
        // Not a file on this machine: left as typed.
        assert_eq!(
            normalize_cmd(r"C:\does not exist\x.exe"),
            r"C:\does not exist\x.exe"
        );
        assert_eq!(normalize_cmd(""), "");
        assert_eq!(quote_dir(r"D:\Games\GoW"), "\"D:\\Games\\GoW\"");
        assert_eq!(quote_dir("\"D:\\Games\\GoW\""), "\"D:\\Games\\GoW\"");
        assert_eq!(quote_dir("  "), "");
    }

    #[test]
    fn fields_are_written_with_apollo_names() {
        let app = json!({ "name": "Old", "cmd": "a.exe", "uuid": "u1", "prep-cmd": [] });
        let patch = AppPatch {
            name: Some(" New ".into()),
            working_dir: Some(r"D:\Games\New".into()),
            elevated: Some(true),
            quit_on_disconnect: Some(true),
            resolution_boost: Some(130),
            ..Default::default()
        };
        let out = with_fields(&app, &patch);
        assert_eq!(out["name"], "New");
        assert_eq!(out["cmd"], "a.exe");
        assert_eq!(out["working-dir"], "\"D:\\Games\\New\"");
        assert_eq!(out["elevated"], true);
        assert_eq!(out["terminate-on-pause"], true);
        assert_eq!(out["scale-factor"], 130);
        assert_eq!(out["uuid"], "u1");
        assert_eq!(out["prep-cmd"], json!([]));
    }

    #[test]
    fn newer_edits_win_field_by_field() {
        let a = AppPatch {
            name: Some("A".into()),
            resolution_boost: Some(130),
            backup: Some(BackupTarget {
                source: "C:\\s".into(),
                dest: "D:\\b".into(),
            }),
            ..Default::default()
        };
        let b = AppPatch {
            resolution_boost: Some(150),
            backup_off: true,
            ..Default::default()
        };
        let m = a.merged(b);
        assert_eq!(m.name.as_deref(), Some("A"));
        assert_eq!(m.resolution_boost, Some(150));
        assert!(m.backup.is_none());
        assert!(m.backup_off);
    }

    #[test]
    fn edits_are_checked_first() {
        assert!(validate(&AppPatch::default(), true).is_err());
        assert!(
            validate(
                &AppPatch {
                    name: Some("X".into()),
                    ..Default::default()
                },
                true
            )
            .is_ok()
        );
        assert!(
            validate(
                &AppPatch {
                    resolution_boost: Some(120),
                    ..Default::default()
                },
                false
            )
            .is_err()
        );
        assert!(
            validate(
                &AppPatch {
                    cmd: Some("a.exe\n-x".into()),
                    ..Default::default()
                },
                false
            )
            .is_err()
        );
    }

    #[test]
    fn the_boost_rides_along_with_the_landscape_settings() {
        let remembered = LandscapeSettings {
            virtual_display: true,
            scale_factor: 100,
        };
        let patch = AppPatch {
            resolution_boost: Some(150),
            ..Default::default()
        };
        let l = landscape_after(&remembered, &patch);
        assert!(l.virtual_display);
        assert_eq!(l.scale_factor, 150);
        assert_eq!(
            landscape_after(&remembered, &AppPatch::default()).scale_factor,
            100
        );
    }

    #[test]
    fn waiting_edits_merge_and_deletes_win() {
        let mut q = PendingEdits::default();
        q.add(QueuedEdit::Edit(
            "a".into(),
            AppPatch {
                name: Some("A".into()),
                ..Default::default()
            },
        ));
        q.add(QueuedEdit::Edit(
            "a".into(),
            AppPatch {
                elevated: Some(true),
                ..Default::default()
            },
        ));
        assert_eq!(q.edits.len(), 1);
        let QueuedEdit::Edit(_, p) = &q.edits[0] else {
            panic!("edit expected")
        };
        assert_eq!(p.name.as_deref(), Some("A"));
        assert_eq!(p.elevated, Some(true));

        q.add(QueuedEdit::Create(AppPatch {
            name: Some("New".into()),
            ..Default::default()
        }));
        q.add(QueuedEdit::Delete("a".into()));
        q.add(QueuedEdit::Edit("a".into(), AppPatch::default()));
        q.add(QueuedEdit::Delete("a".into()));
        assert_eq!(q.uuids(), vec!["a".to_string()]);
        assert_eq!(q.new_names(), vec!["New".to_string()]);
        assert_eq!(q.edits.len(), 2);
    }

    #[test]
    fn backup_folder_is_read_from_the_prep_cmd() {
        let app = json!({ "prep-cmd": [
            { "do": "powershell.exe -File \"C:\\x\\kynthos-save-backup.ps1\" -Source \"C:\\s\" -Dest \"D:\\Saves\" -Name \"G\"" }
        ]});
        assert_eq!(save_backup_dest(&app).as_deref(), Some("D:\\Saves"));
        assert_eq!(save_backup_dest(&json!({})), None);
    }
}
