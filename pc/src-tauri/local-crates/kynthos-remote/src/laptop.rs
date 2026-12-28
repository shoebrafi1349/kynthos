//! `GET` and `POST /pc/laptop` (round 49): switches for the laptop's own screen and built-in keyboard.
//!
//! The rule: the laptop is never left with no screen and no keyboard. The phone checks the rule and
//! so does this module before it acts. The screen goes through `DisplaySwitch.exe` (the same call as the
//! "Reactivate laptop display" shortcut). The keyboard is the `i8042prt` driver's start type (3 on, 4 off),
//! an admin change: two on-demand tasks set up once by `tools/laptop-setup.ps1` do it without a prompt,
//! and the change takes effect after a restart. Phone only: a TV may not call either route.

use axum::{
    Json, Router,
    http::StatusCode,
    response::{IntoResponse, Response},
    routing::get,
};
use serde::{Deserialize, Serialize};

use crate::Shared;

/// `i8042prt` start types: 3 is "manual" (the keyboard works), 4 is "disabled".
const START_ENABLED: u32 = 3;
const START_DISABLED: u32 = 4;
const TASK_KEYBOARD_ON: &str = "Kynthos_KeyboardOn";
const TASK_KEYBOARD_OFF: &str = "Kynthos_KeyboardOff";
const SETUP_HINT: &str =
    "Run tools\\laptop-setup.ps1 once on the PC (it asks for admin once), then try again.";

/// What the PC reads about itself.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Probe {
    pub internal_displays: u32,
    pub other_displays: u32,
    pub keyboard_start: u32,
    pub bluetooth_keyboards: u32,
    pub boot_unix: i64,
    pub tasks_installed: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub(crate) struct Laptop {
    pub(crate) screen_on: bool,
    pub(crate) keyboard_on: bool,
    pub(crate) bluetooth_keyboard: bool,
    pub(crate) restart_needed: bool,
    pub(crate) setup_needed: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(crate) refused: Option<String>,
}

/// What the phone asks for; a missing field means "leave it".
#[derive(Debug, Default, Deserialize)]
pub(crate) struct Change {
    pub(crate) screen_on: Option<bool>,
    pub(crate) keyboard_on: Option<bool>,
}

pub(crate) fn state_of(probe: &Probe, keyboard_changed_at: Option<i64>) -> Laptop {
    Laptop {
        screen_on: probe.internal_displays > 0,
        keyboard_on: probe.keyboard_start != START_DISABLED,
        bluetooth_keyboard: probe.bluetooth_keyboards > 0,
        restart_needed: keyboard_changed_at.is_some_and(|at| at > probe.boot_unix),
        setup_needed: !probe.tasks_installed,
        refused: None,
    }
}

/// The safety rules. `Err` carries the sentence the phone shows. Nothing is checked for a change that
/// leaves things as they are.
pub(crate) fn check(change: &Change, now: &Laptop, other_displays: u32) -> Result<(), String> {
    let screen = change.screen_on.unwrap_or(now.screen_on);
    let keyboard = change.keyboard_on.unwrap_or(now.keyboard_on);
    if !screen && !keyboard {
        return Err(
            "The laptop would have no screen and no keyboard. Turn one back on first.".into(),
        );
    }
    if change.screen_on == Some(false) && now.screen_on && other_displays == 0 {
        return Err(
            "There is no other screen to show things on, so the laptop screen has to stay on."
                .into(),
        );
    }
    if change.keyboard_on == Some(false) && now.keyboard_on && !now.bluetooth_keyboard {
        return Err(
            "No Bluetooth keyboard is connected, so the built-in one has to stay on.".into(),
        );
    }
    if change.keyboard_on.is_some_and(|k| k != now.keyboard_on) && now.setup_needed {
        return Err(SETUP_HINT.into());
    }
    Ok(())
}

/// Reads the probe's JSON line: `{"internal":1,"other":0,"start":3,"bt":1,"boot":1762300000,"tasks":2}`.
pub(crate) fn parse_probe(text: &str) -> Option<Probe> {
    let v: serde_json::Value = serde_json::from_str(text.trim()).ok()?;
    let num = |k: &str| v.get(k).and_then(serde_json::Value::as_i64);
    Some(Probe {
        internal_displays: u32::try_from(num("internal")?.max(0)).ok()?,
        other_displays: u32::try_from(num("other")?.max(0)).ok()?,
        keyboard_start: u32::try_from(num("start").unwrap_or(i64::from(START_ENABLED)).max(0))
            .ok()?,
        bluetooth_keyboards: u32::try_from(num("bt")?.max(0)).ok()?,
        boot_unix: num("boot")?,
        tasks_installed: num("tasks")? >= 2,
    })
}

#[cfg(windows)]
const PROBE_SCRIPT: &str = r#"$ErrorActionPreference='SilentlyContinue';
Add-Type -AssemblyName System.Windows.Forms;
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public class KynthosDD {
  [StructLayout(LayoutKind.Sequential, CharSet=CharSet.Unicode)]
  public struct DD { public int cb; [MarshalAs(UnmanagedType.ByValTStr, SizeConst=32)] public string Name; [MarshalAs(UnmanagedType.ByValTStr, SizeConst=128)] public string Str; public int Flags; [MarshalAs(UnmanagedType.ByValTStr, SizeConst=128)] public string Id; [MarshalAs(UnmanagedType.ByValTStr, SizeConst=128)] public string Key; }
  [DllImport("user32.dll", CharSet=CharSet.Unicode)] public static extern bool EnumDisplayDevices(string dev, uint n, ref DD d, uint flags);
  public static string MonitorId(string screen) { DD d = new DD(); d.cb = Marshal.SizeOf(typeof(DD)); return EnumDisplayDevices(screen, 0, ref d, 0) ? d.Id : ""; }
}
'@;
$tech=@{};
Get-CimInstance -Namespace root\wmi -ClassName WmiMonitorConnectionParams | ForEach-Object { $tech[($_.InstanceName -split '\\')[1]] = [int64]$_.VideoOutputTechnology };
$internal=0; $other=0;
foreach ($s in [System.Windows.Forms.Screen]::AllScreens) {
  $code = ([KynthosDD]::MonitorId($s.DeviceName) -split '\\')[1];
  $t = $tech[$code];
  if ($t -eq 2147483648 -or $t -eq -2147483648 -or $t -eq 11 -or $t -eq 13) { $internal++ } else { $other++ }
}
$start=(Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Services\i8042prt').Start;
if ($null -eq $start) { $start = 3 };
$bt=@(Get-PnpDevice -Class Keyboard -Status OK | Where-Object { $_.InstanceId -match '^HID\\\{0000(1812|1124)-' }).Count;
$boot=[DateTimeOffset]::new((Get-CimInstance Win32_OperatingSystem).LastBootUpTime).ToUnixTimeSeconds();
$tasks=@(Get-ScheduledTask -TaskName 'Kynthos_KeyboardOn','Kynthos_KeyboardOff').Count;
@{internal=$internal;other=$other;start=$start;bt=$bt;boot=$boot;tasks=$tasks} | ConvertTo-Json -Compress"#;

#[cfg(windows)]
fn hidden(program: impl AsRef<std::ffi::OsStr>) -> std::process::Command {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let mut cmd = std::process::Command::new(program);
    cmd.creation_flags(CREATE_NO_WINDOW);
    cmd
}

#[cfg(windows)]
fn probe() -> Option<Probe> {
    // A file, not -Command: the script holds a here-string with double quotes, which a command line mangles.
    let path = crate::lan_config::data_dir()
        .join("remote")
        .join("laptop-probe.ps1");
    std::fs::create_dir_all(path.parent()?).ok()?;
    std::fs::write(&path, PROBE_SCRIPT).ok()?;
    let out = hidden(kynthos_setup::elevate::powershell_exe())
        .args([
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
        ])
        .arg(&path)
        .output()
        .ok()?;
    parse_probe(&String::from_utf8_lossy(&out.stdout))
}

#[cfg(not(windows))]
fn probe() -> Option<Probe> {
    None
}

#[cfg(windows)]
fn switch_screen(on: bool) -> Result<(), String> {
    // "/extend" brings the laptop panel back (the shortcut's call); "/external" drops it when another screen exists.
    let arg = if on { "/extend" } else { "/external" };
    let status = hidden(r"C:\Windows\System32\DisplaySwitch.exe")
        .arg(arg)
        .status()
        .map_err(|e| e.to_string())?;
    status
        .success()
        .then_some(())
        .ok_or_else(|| "Windows did not switch the screen".to_string())
}

#[cfg(not(windows))]
fn switch_screen(_: bool) -> Result<(), String> {
    Err("Only on Windows".into())
}

#[cfg(windows)]
fn switch_keyboard(on: bool) -> Result<(), String> {
    let task = if on {
        TASK_KEYBOARD_ON
    } else {
        TASK_KEYBOARD_OFF
    };
    let status = hidden("schtasks.exe")
        .args(["/run", "/tn", task])
        .status()
        .map_err(|e| e.to_string())?;
    status
        .success()
        .then_some(())
        .ok_or_else(|| SETUP_HINT.to_string())
}

#[cfg(not(windows))]
fn switch_keyboard(_: bool) -> Result<(), String> {
    Err("Only on Windows".into())
}

fn changed_file() -> std::path::PathBuf {
    crate::lan_config::data_dir()
        .join("remote")
        .join("laptop-keyboard.json")
}

fn load_changed_at() -> Option<i64> {
    let text = std::fs::read_to_string(changed_file()).ok()?;
    serde_json::from_str::<serde_json::Value>(&text)
        .ok()?
        .get("changed_at")?
        .as_i64()
}

fn save_changed_at(at: i64) {
    let path = changed_file();
    if let Some(dir) = path.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    let _ = std::fs::write(path, serde_json::json!({ "changed_at": at }).to_string());
}

pub(crate) fn read_state() -> Option<(Laptop, Probe)> {
    let p = probe()?;
    Some((state_of(&p, load_changed_at()), p))
}

pub(crate) fn apply(change: &Change) -> Option<Laptop> {
    let (now, p) = read_state()?;
    if let Err(why) = check(change, &now, p.other_displays) {
        return Some(Laptop {
            refused: Some(why),
            ..now
        });
    }
    let mut refused = None;
    if let Some(k) = change.keyboard_on.filter(|k| *k != now.keyboard_on) {
        match switch_keyboard(k) {
            Ok(()) => save_changed_at(chrono::Utc::now().timestamp()),
            Err(e) => refused = Some(e),
        }
    }
    if refused.is_none()
        && let Some(s) = change.screen_on.filter(|s| *s != now.screen_on)
        && let Err(e) = switch_screen(s)
    {
        refused = Some(e);
    }
    // A moment for the display and the task to settle, then read the real state back.
    std::thread::sleep(std::time::Duration::from_millis(1500));
    let (after, _) = read_state()?;
    Some(Laptop { refused, ..after })
}

/// The `reason` a desktop answers with (404) on the laptop-only routes.
pub(crate) const NOT_A_LAPTOP: &str = "notALaptop";

/// Whether this PC is a laptop (it has a battery), as `identity` reports it.
pub(crate) fn is_laptop() -> bool {
    crate::identity::pc_kind() == "laptop"
}

/// The 404 answer for a PC that is not a laptop: `{"reason":"notALaptop"}`.
pub(crate) fn not_a_laptop_response() -> Response {
    (
        StatusCode::NOT_FOUND,
        Json(serde_json::json!({ "reason": NOT_A_LAPTOP })),
    )
        .into_response()
}

fn state_response(state: Option<Laptop>) -> Response {
    state.map_or_else(
        || StatusCode::NOT_FOUND.into_response(),
        |s| Json(s).into_response(),
    )
}

async fn get_laptop() -> Response {
    if !is_laptop() {
        return not_a_laptop_response();
    }
    let state = tokio::task::spawn_blocking(|| read_state().map(|(l, _)| l))
        .await
        .ok()
        .flatten();
    state_response(state)
}

async fn post_laptop(Json(change): Json<Change>) -> Response {
    if !is_laptop() {
        return not_a_laptop_response();
    }
    let state = tokio::task::spawn_blocking(move || apply(&change))
        .await
        .ok()
        .flatten();
    state_response(state)
}

pub fn routes() -> Router<Shared> {
    Router::new().route("/pc/laptop", get(get_laptop).post(post_laptop))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn now(screen: bool, kb: bool, bt: bool) -> Laptop {
        Laptop {
            screen_on: screen,
            keyboard_on: kb,
            bluetooth_keyboard: bt,
            restart_needed: false,
            setup_needed: false,
            refused: None,
        }
    }

    fn change(screen: Option<bool>, kb: Option<bool>) -> Change {
        Change {
            screen_on: screen,
            keyboard_on: kb,
        }
    }

    #[tokio::test]
    async fn a_desktop_answers_404_with_not_a_laptop() {
        let res = not_a_laptop_response();
        assert_eq!(res.status(), StatusCode::NOT_FOUND);
        let body = axum::body::to_bytes(res.into_body(), 1024).await.unwrap();
        let json: serde_json::Value = serde_json::from_slice(&body).unwrap();
        assert_eq!(json, serde_json::json!({ "reason": "notALaptop" }));
        assert_eq!(
            state_response(None).status(),
            StatusCode::NOT_FOUND,
            "an unreadable laptop stays a plain 404"
        );
    }

    #[test]
    fn never_leaves_no_screen_and_no_keyboard() {
        // keyboard already off: the screen cannot go off
        assert!(check(&change(Some(false), None), &now(true, false, true), 1).is_err());
        // screen already off: the keyboard cannot go off
        assert!(check(&change(None, Some(false)), &now(false, true, true), 1).is_err());
        // both at once
        assert!(check(&change(Some(false), Some(false)), &now(true, true, true), 1).is_err());
    }

    #[test]
    fn screen_off_needs_another_screen() {
        assert!(check(&change(Some(false), None), &now(true, true, false), 0).is_err());
        assert!(check(&change(Some(false), None), &now(true, true, false), 1).is_ok());
    }

    #[test]
    fn keyboard_off_needs_a_bluetooth_keyboard() {
        assert!(check(&change(None, Some(false)), &now(true, true, false), 1).is_err());
        assert!(check(&change(None, Some(false)), &now(true, true, true), 1).is_ok());
    }

    #[test]
    fn turning_things_on_is_always_allowed() {
        assert!(check(&change(Some(true), None), &now(false, true, false), 0).is_ok());
        assert!(check(&change(None, Some(true)), &now(true, false, false), 0).is_ok());
    }

    #[test]
    fn a_keyboard_change_needs_the_setup_task() {
        let mut n = now(true, true, true);
        n.setup_needed = true;
        let e = check(&change(None, Some(false)), &n, 1).unwrap_err();
        assert!(e.contains("laptop-setup.ps1"));
        // the screen does not need the task
        assert!(check(&change(Some(false), None), &n, 1).is_ok());
    }

    #[test]
    fn state_reads_the_probe() {
        let p = Probe {
            internal_displays: 1,
            other_displays: 0,
            keyboard_start: 4,
            bluetooth_keyboards: 2,
            boot_unix: 1_000,
            tasks_installed: true,
        };
        let s = state_of(&p, None);
        assert!(s.screen_on && !s.keyboard_on && s.bluetooth_keyboard && !s.setup_needed);
        assert!(!s.restart_needed);
        // changed after the last boot: a restart is still due; before it: done
        assert!(state_of(&p, Some(2_000)).restart_needed);
        assert!(!state_of(&p, Some(500)).restart_needed);
    }

    #[test]
    fn probe_json_is_read() {
        let p =
            parse_probe(r#"{"internal":1,"other":1,"start":3,"bt":1,"boot":1762300000,"tasks":2}"#)
                .unwrap();
        assert_eq!(p.internal_displays, 1);
        assert_eq!(p.keyboard_start, 3);
        assert!(p.tasks_installed);
        assert!(parse_probe("not json").is_none());
        assert!(parse_probe(r#"{"internal":1}"#).is_none());
    }
}
