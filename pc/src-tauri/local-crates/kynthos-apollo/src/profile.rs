//! Builds Apollo app entries. Pure JSON in, JSON out, so it is unit-tested.
//!
//! Field names are Apollo's `apps.json` keys. Paths are stored quoted, the way
//! Apollo's own web UI writes them.

use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};
use specta::Type;
use std::path::Path;

/// Apollo resolution multiplier that earlier Fit versions used to mark a
/// portrait setup. Only read now, to recognise apps left in that state.
pub const LEGACY_PORTRAIT_SCALE_FACTOR: u64 = 150;

/// Kynthos's display-mode script (Windows scaling and taskbar); its prep-cmd
/// entries are recognised by this name.
pub const DISPLAY_SCRIPT_NAME: &str = "kynthos-display-mode.ps1";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum Orientation {
    Landscape,
    Portrait,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum Profile {
    /// The tuned streaming setup: gamepad, auto-detach, client commands.
    Full,
    /// Name, command, folder and cover only.
    Basic,
}

/// What Fit knows about a game when it adds it to Apollo.
#[derive(Debug, Clone)]
pub struct GameEntry<'a> {
    pub name: &'a str,
    pub exe: &'a Path,
    pub working_dir: &'a Path,
    pub cover_path: Option<&'a Path>,
    pub uuid: &'a str,
}

fn quoted(p: &Path) -> String {
    format!("\"{}\"", p.display())
}

/// Strips the quotes Apollo stores around paths.
pub fn unquote(s: &str) -> &str {
    s.trim().trim_matches('"')
}

/// A new app entry for `game`, following the chosen profile.
pub fn new_app(game: &GameEntry, profile: Profile) -> Value {
    let mut app = Map::new();
    app.insert("name".into(), json!(game.name));
    app.insert("uuid".into(), json!(game.uuid));
    app.insert("cmd".into(), json!(quoted(game.exe)));
    app.insert("working-dir".into(), json!(quoted(game.working_dir)));
    app.insert("elevated".into(), json!(true));
    if let Some(cover) = game.cover_path {
        app.insert("image-path".into(), json!(cover.display().to_string()));
    }

    if profile == Profile::Full {
        for (k, v) in [
            ("allow-client-commands", json!(true)),
            ("auto-detach", json!(true)),
            ("exclude-global-prep-cmd", json!(false)),
            ("exclude-global-state-cmd", json!(false)),
            ("exit-timeout", json!(5)),
            ("gamepad", json!("x360")),
            ("output", json!("")),
            ("per-client-app-identity", json!(false)),
            ("scale-factor", json!(100)),
            ("state-cmd", json!([])),
            ("terminate-on-pause", json!(false)),
            ("use-app-identity", json!(false)),
            ("virtual-display", json!(false)),
            ("wait-all", json!(true)),
        ] {
            app.insert(k.into(), v);
        }
    }
    Value::Object(app)
}

/// The app's display settings in landscape, remembered so a portrait launch
/// can be undone exactly.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
pub struct LandscapeSettings {
    pub virtual_display: bool,
    pub scale_factor: u64,
}

impl LandscapeSettings {
    pub fn read(app: &Value) -> Self {
        Self {
            virtual_display: app
                .get("virtual-display")
                .and_then(Value::as_bool)
                .unwrap_or(false),
            scale_factor: app
                .get("scale-factor")
                .and_then(Value::as_u64)
                .unwrap_or(100),
        }
    }
}

fn prep_cmds(app: &Value) -> Vec<Value> {
    app.get("prep-cmd")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default()
}

fn prep_do(entry: &Value) -> &str {
    entry.get("do").and_then(Value::as_str).unwrap_or("")
}

/// Returns `app` with the prep-cmd entries whose command mentions `marker`
/// replaced by `entry` (or removed when `None`). Other entries, such as
/// hand-made ones, are kept in order.
pub fn with_prep_cmd(app: &Value, marker: &str, entry: Option<Value>) -> Value {
    let mut app = app.clone();
    let mut cmds: Vec<Value> = prep_cmds(&app)
        .into_iter()
        .filter(|c| !names_script(prep_do(c), marker))
        .collect();
    if let Some(e) = entry {
        cmds.push(e);
    }
    if let Some(obj) = app.as_object_mut() {
        if cmds.is_empty() {
            obj.remove("prep-cmd");
        } else {
            obj.insert("prep-cmd".into(), Value::Array(cmds));
        }
    }
    app
}

/// True when a step's command runs the script `marker`, under its name today or the one
/// older versions wrote into host entries.
pub fn names_script(cmd: &str, marker: &str) -> bool {
    let renamed = match marker {
        "kynthos-display-mode.ps1" => Some("fit-display-mode.ps1"),
        "kynthos-save-backup.ps1" => Some("fit-save-backup.ps1"),
        _ => None,
    };
    cmd.contains(marker) || renamed.is_some_and(|old| cmd.contains(old))
}

/// True when `app` is set up for portrait by Kynthos, now or by an older version.
pub fn is_portrait_setup(app: &Value) -> bool {
    let current = LandscapeSettings::read(app);
    let legacy = current.virtual_display && current.scale_factor >= LEGACY_PORTRAIT_SCALE_FACTOR;
    let marked = prep_cmds(app).iter().any(|c| {
        let cmd = prep_do(c);
        names_script(cmd, DISPLAY_SCRIPT_NAME) && cmd.contains("-Mode portrait")
    });
    legacy || marked
}

/// Landscape settings for an app Fit has no record of. An app already in Fit's
/// portrait setup was put there by an earlier portrait launch, so its
/// landscape shape is Apollo's default (the old setup also raised the
/// resolution multiplier, which is undone too).
pub fn landscape_guess(app: &Value) -> LandscapeSettings {
    let current = LandscapeSettings::read(app);
    if !is_portrait_setup(app) {
        return current;
    }
    LandscapeSettings {
        virtual_display: false,
        scale_factor: if current.scale_factor >= LEGACY_PORTRAIT_SCALE_FACTOR {
            100
        } else {
            current.scale_factor
        },
    }
}

/// Apollo backups kept; older ones are deleted.
pub const APOLLO_BACKUPS_KEPT: usize = 5;
const APOLLO_TIDY_MARKER: &str = "apps.json.bak_";

/// An elevated prep-cmd that deletes all but the newest Apollo backups. Only
/// Apollo may write its folder, so Apollo runs it (elevated) when the app
/// starts. The command is inline: no file a normal user can edit ever runs
/// elevated.
pub fn apollo_tidy_prep_cmd(config_dir: &Path) -> Value {
    let cmd = format!(
        "powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -Command \"Get-ChildItem -LiteralPath '{}' -Filter '{APOLLO_TIDY_MARKER}*' | Sort-Object LastWriteTime -Descending | Select-Object -Skip {APOLLO_BACKUPS_KEPT} | Remove-Item -Force\"",
        // A quote in the path must not end the PowerShell string early.
        config_dir.display().to_string().replace("'", "''")
    );
    json!({ "do": cmd, "undo": "", "elevated": true })
}

/// The prep-cmd entry that sets Windows scaling and the taskbar for a stream
/// in `orientation`. Portrait undoes itself when the app ends.
pub fn display_prep_cmd(script: &Path, orientation: Orientation) -> Value {
    let run = |mode: &str| {
        format!(
            "powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File \"{}\" -Mode {mode}",
            script.display()
        )
    };
    let start = match orientation {
        Orientation::Portrait => run("portrait"),
        Orientation::Landscape => run("landscape"),
    };
    json!({ "do": start, "undo": run("landscape"), "elevated": false })
}

/// Returns `app` set up for `orientation`. Portrait needs Apollo's virtual
/// display, because only a virtual display takes the phone's portrait shape;
/// the physical monitor stays landscape. The resolution multiplier stays as
/// in landscape. With `display_script`, the app also runs Kynthos's display-mode
/// step (Windows scaling 175% and a visible taskbar in portrait, 125% and the
/// usual taskbar otherwise).
pub fn with_orientation(
    app: &Value,
    orientation: Orientation,
    landscape: &LandscapeSettings,
    display_script: Option<&Path>,
) -> Value {
    let mut app = app.clone();
    let vd = match orientation {
        Orientation::Portrait => true,
        Orientation::Landscape => landscape.virtual_display,
    };
    if let Some(obj) = app.as_object_mut() {
        obj.insert("virtual-display".into(), json!(vd));
        obj.insert("scale-factor".into(), json!(landscape.scale_factor));
    }
    match display_script {
        Some(script) => {
            let app = with_prep_cmd(
                &app,
                DISPLAY_SCRIPT_NAME,
                Some(display_prep_cmd(script, orientation)),
            );
            with_prep_cmd(
                &app,
                APOLLO_TIDY_MARKER,
                Some(apollo_tidy_prep_cmd(&crate::host::current().config_dir)),
            )
        }
        None => app,
    }
}

/// Script hosts and shells: an app launched through one is a utility
/// (restart, close-all), not a game.
const SCRIPT_HOSTS: &[&str] = &[
    "powershell.exe",
    "pwsh.exe",
    "cmd.exe",
    "wscript.exe",
    "cscript.exe",
];

/// True when the app runs a program directly rather than through a script host.
pub fn launches_program(app: &Value) -> bool {
    cmd_exe(app).is_some_and(|exe| {
        let name = exe
            .rsplit(['\\', '/'])
            .next()
            .unwrap_or(&exe)
            .to_lowercase();
        !SCRIPT_HOSTS.contains(&name.as_str())
    })
}

/// The program at the start of an app's `cmd`, quoted or bare. For launcher
/// commands such as `me3.exe launch ...` this is the launcher, not the game.
/// `None` for command-less apps like Desktop.
pub fn cmd_exe(app: &Value) -> Option<String> {
    let cmd = app.get("cmd")?.as_str()?.trim();
    if let Some(rest) = cmd.strip_prefix('"') {
        return rest.split('"').next().map(str::to_string);
    }
    cmd.split_whitespace().next().map(str::to_string)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    fn entry<'a>(exe: &'a Path, dir: &'a Path, cover: Option<&'a Path>) -> GameEntry<'a> {
        GameEntry {
            name: "Elden Ring",
            exe,
            working_dir: dir,
            cover_path: cover,
            uuid: "AAAA-BBBB",
        }
    }

    #[test]
    fn full_profile_matches_the_streaming_template() {
        let exe = PathBuf::from(r"D:\Games\ER\eldenring.exe");
        let dir = PathBuf::from(r"D:\Games\ER");
        let app = new_app(&entry(&exe, &dir, None), Profile::Full);
        assert_eq!(app["cmd"], json!(r#""D:\Games\ER\eldenring.exe""#));
        assert_eq!(app["working-dir"], json!(r#""D:\Games\ER""#));
        assert_eq!(app["gamepad"], json!("x360"));
        assert_eq!(app["virtual-display"], json!(false));
        assert_eq!(app["scale-factor"], json!(100));
        assert_eq!(app["uuid"], json!("AAAA-BBBB"));
        assert!(app.get("image-path").is_none());
    }

    #[test]
    fn basic_profile_has_only_the_essentials() {
        let exe = PathBuf::from(r"C:\g\a.exe");
        let dir = PathBuf::from(r"C:\g");
        let cover = PathBuf::from(r"C:\covers\a.png");
        let app = new_app(&entry(&exe, &dir, Some(&cover)), Profile::Basic);
        let keys: Vec<&String> = app.as_object().unwrap().keys().collect();
        assert_eq!(keys.len(), 6);
        assert_eq!(app["image-path"], json!(r"C:\covers\a.png"));
        assert!(app.get("gamepad").is_none());
    }

    #[test]
    fn the_profile_does_not_depend_on_the_games_drive() {
        let exe = PathBuf::from(r"G:\Spiele\ER\eldenring.exe");
        let dir = PathBuf::from(r"G:\Spiele\ER");
        let app = new_app(&entry(&exe, &dir, None), Profile::Full);
        assert_eq!(app["cmd"], json!(r#""G:\Spiele\ER\eldenring.exe""#));
        assert_eq!(app["working-dir"], json!(r#""G:\Spiele\ER""#));
        assert_eq!(
            cmd_exe(&app).as_deref(),
            Some(r"G:\Spiele\ER\eldenring.exe")
        );
    }

    const SCRIPT: &str = r"C:\cfg\kynthos-display-mode.ps1";

    #[test]
    fn portrait_uses_a_virtual_display_and_the_display_mode_step() {
        let app = json!({"name": "x", "virtual-display": false, "scale-factor": 100});
        let land = LandscapeSettings::read(&app);
        let p = with_orientation(&app, Orientation::Portrait, &land, Some(Path::new(SCRIPT)));
        assert_eq!(p["virtual-display"], json!(true));
        assert_eq!(
            p["scale-factor"],
            json!(100),
            "resolution is not multiplied any more"
        );
        assert_eq!(p["name"], json!("x"));
        let cmds = p["prep-cmd"].as_array().unwrap();
        assert_eq!(cmds.len(), 2, "display step and Apollo tidy");
        assert!(cmds[0]["do"].as_str().unwrap().ends_with("-Mode portrait"));
        assert!(
            cmds[0]["undo"]
                .as_str()
                .unwrap()
                .ends_with("-Mode landscape")
        );
        assert!(is_portrait_setup(&p));
    }

    #[test]
    fn landscape_restores_the_remembered_settings() {
        let app = json!({"virtual-display": false, "scale-factor": 125});
        let land = LandscapeSettings::read(&app);
        let p = with_orientation(&app, Orientation::Portrait, &land, None);
        let back = with_orientation(&p, Orientation::Landscape, &land, None);
        assert_eq!(back, app);
    }

    #[test]
    fn apollo_tidy_step_is_elevated_inline_and_added_once() {
        let app = json!({"name": "Desktop"});
        let land = LandscapeSettings::read(&app);
        let script = Some(Path::new(SCRIPT));
        let p = with_orientation(&app, Orientation::Portrait, &land, script);
        let p = with_orientation(&p, Orientation::Portrait, &land, script);
        let tidy: Vec<&Value> = p["prep-cmd"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|c| c["do"].as_str().unwrap().contains("apps.json.bak_"))
            .collect();
        assert_eq!(tidy.len(), 1);
        assert_eq!(tidy[0]["elevated"], json!(true));

        let explicit = apollo_tidy_prep_cmd(Path::new(r"C:\Program Files\Apollo\config"));
        let cmd = explicit["do"].as_str().unwrap();
        assert!(cmd.contains("-Command"), "inline, not a script file: {cmd}");
        assert!(cmd.contains("-Skip 5"));
        assert!(!cmd.contains(".ps1"));
        assert!(cmd.contains(r"C:\Program Files\Apollo\config"));
    }

    #[test]
    fn switching_orientation_replaces_only_fits_display_step() {
        let hand_made =
            json!({"do": r"C:\Tools\clear-vdd-phantoms.ps1", "undo": "", "elevated": true});
        let app = json!({"name": "Desktop", "prep-cmd": [hand_made.clone()]});
        let land = LandscapeSettings::read(&app);
        let script = Some(Path::new(SCRIPT));
        let p = with_orientation(&app, Orientation::Portrait, &land, script);
        let l = with_orientation(&p, Orientation::Landscape, &land, script);
        let cmds = l["prep-cmd"].as_array().unwrap();
        assert_eq!(cmds.len(), 3, "hand-made, display step, Apollo tidy");
        assert_eq!(cmds[0], hand_made);
        assert!(cmds[1]["do"].as_str().unwrap().ends_with("-Mode landscape"));
        assert!(!is_portrait_setup(&l));
    }

    #[test]
    fn missing_display_fields_default_to_physical_display_at_100() {
        let land = LandscapeSettings::read(&json!({"name": "basic"}));
        assert_eq!(
            land,
            LandscapeSettings {
                virtual_display: false,
                scale_factor: 100
            }
        );
    }

    #[test]
    fn cmd_exe_reads_quoted_and_bare_commands() {
        assert_eq!(
            cmd_exe(&json!({"cmd": r#""D:\A B\g.exe" -x"#})).as_deref(),
            Some(r"D:\A B\g.exe")
        );
        assert_eq!(
            cmd_exe(&json!({"cmd": r"C:\g.exe launch"})).as_deref(),
            Some(r"C:\g.exe")
        );
        assert_eq!(cmd_exe(&json!({"name": "Desktop"})), None);
    }

    #[test]
    fn script_host_apps_are_not_programs() {
        assert!(!launches_program(
            &json!({"cmd": r#"powershell.exe -File "C:\Tools\x.ps1""#})
        ));
        assert!(!launches_program(
            &json!({"cmd": r"C:\Windows\System32\cmd.exe /c x"})
        ));
        assert!(launches_program(
            &json!({"cmd": r#""D:\Games\ER\eldenring.exe""#})
        ));
        assert!(!launches_program(&json!({"name": "Desktop"})));
    }

    #[test]
    fn unquote_strips_surrounding_quotes() {
        assert_eq!(unquote(r#" "D:\Games" "#), r"D:\Games");
        assert_eq!(unquote("plain"), "plain");
    }

    #[test]
    fn landscape_guess_undoes_an_earlier_portrait_launch() {
        let untouched = json!({"name": "Desktop"});
        assert_eq!(
            landscape_guess(&untouched),
            LandscapeSettings {
                virtual_display: false,
                scale_factor: 100
            }
        );
        let left_in_portrait =
            json!({"name": "Desktop", "virtual-display": true, "scale-factor": 150});
        assert_eq!(
            landscape_guess(&left_in_portrait),
            LandscapeSettings {
                virtual_display: false,
                scale_factor: 100
            }
        );
        let own_setup = json!({"name": "Desktop", "virtual-display": true, "scale-factor": 120});
        assert_eq!(
            landscape_guess(&own_setup),
            LandscapeSettings {
                virtual_display: true,
                scale_factor: 120
            }
        );
    }
}
