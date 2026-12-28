//! Starting with Windows: a Task Scheduler entry runs Kynthos at sign-in in
//! `--supervise` mode, which starts the real app hidden (`--hidden`, tray only)
//! and starts it again if it ever exits abnormally. Quitting from the tray
//! exits cleanly, so the supervisor stops too.
//!
//! A supervisor is used because Task Scheduler's own "restart on failure" only
//! covers a task that fails to start, not a program that crashes later.

use std::path::Path;
use std::process::Command;
use std::time::{Duration, Instant};
use tracing::{info, warn};

pub const HIDDEN_ARG: &str = "--hidden";
pub const SUPERVISE_ARG: &str = "--supervise";
const TASK_NAME: &str = "Kynthos";
/// The task the app registered while it was called Kynthos. Removed on start
/// so the old copy and Kynthos never both start at sign-in.
const OLD_TASK_NAME: &str = "FittGirl";

/// Pause before restarting a crashed app.
const RESTART_DELAY: Duration = Duration::from_secs(5);
/// A run shorter than this counts as a quick crash...
const QUICK_CRASH: Duration = Duration::from_secs(60);
/// ...and after this many in a row the supervisor gives up, so a broken
/// build cannot restart forever.
const MAX_QUICK_CRASHES: u32 = 5;

pub fn has_arg(arg: &str) -> bool {
    std::env::args().skip(1).any(|a| a == arg)
}

/// Runs the app as a child, restarting it after abnormal exits. Never starts
/// Tauri itself, so it does not count as an instance of the app.
pub fn supervise() {
    let Ok(exe) = std::env::current_exe() else {
        return;
    };
    let mut quick_crashes = 0;
    loop {
        let started = Instant::now();
        let status = Command::new(&exe).arg(HIDDEN_ARG).status();
        match status {
            Ok(s) if s.success() => {
                info!("Kynthos exited normally; supervisor stopping");
                return;
            }
            Ok(s) => warn!("Kynthos exited with {s}; restarting"),
            Err(e) => warn!("Could not start Kynthos: {e}"),
        }
        if started.elapsed() < QUICK_CRASH {
            quick_crashes += 1;
            if quick_crashes >= MAX_QUICK_CRASHES {
                warn!("Kynthos crashed {quick_crashes} times in a row; supervisor giving up");
                return;
            }
        } else {
            quick_crashes = 0;
        }
        std::thread::sleep(RESTART_DELAY);
    }
}

fn xml_escape(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
}

/// The sign-in task definition, for the current user, without elevation.
pub fn task_xml(exe: &Path, user: &str) -> String {
    let exe = xml_escape(&exe.display().to_string());
    let user = xml_escape(user);
    format!(
        r#"<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.4" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
  <RegistrationInfo>
    <Description>Starts Kynthos in the tray at sign-in and restarts it if it crashes.</Description>
  </RegistrationInfo>
  <Triggers>
    <LogonTrigger>
      <Enabled>true</Enabled>
      <UserId>{user}</UserId>
      <Delay>PT10S</Delay>
    </LogonTrigger>
  </Triggers>
  <Principals>
    <Principal id="Author">
      <UserId>{user}</UserId>
      <LogonType>InteractiveToken</LogonType>
      <RunLevel>LeastPrivilege</RunLevel>
    </Principal>
  </Principals>
  <Settings>
    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>
    <StartWhenAvailable>true</StartWhenAvailable>
    <Enabled>true</Enabled>
  </Settings>
  <Actions Context="Author">
    <Exec>
      <Command>"{exe}"</Command>
      <Arguments>{SUPERVISE_ARG}</Arguments>
    </Exec>
  </Actions>
</Task>
"#
    )
}

/// Development and test builds run from Cargo's `target` folder; only an
/// installed copy registers itself.
pub fn is_installed_copy(exe: &Path) -> bool {
    !exe.components()
        .any(|c| c.as_os_str().eq_ignore_ascii_case("target"))
}

/// Creates or refreshes the sign-in task so it points at this exe.
#[cfg(windows)]
pub fn ensure_logon_task() {
    let Ok(exe) = std::env::current_exe() else {
        return;
    };
    if !is_installed_copy(&exe) {
        info!(
            "Start-with-Windows skipped for a build-folder copy: {}",
            exe.display()
        );
        return;
    }
    let user = match (std::env::var("USERDOMAIN"), std::env::var("USERNAME")) {
        (Ok(d), Ok(u)) => format!("{d}\\{u}"),
        (_, Ok(u)) => u,
        _ => return,
    };
    // schtasks reads task XML as UTF-16 with a byte-order mark.
    let xml = task_xml(&exe, &user);
    let mut bytes = vec![0xFF, 0xFE];
    for unit in xml.encode_utf16() {
        bytes.extend_from_slice(&unit.to_le_bytes());
    }
    let file = std::env::temp_dir().join("kynthos-logon-task.xml");
    if let Err(e) = std::fs::write(&file, bytes) {
        warn!("Could not write the sign-in task: {e}");
        return;
    }
    let result = schtasks(&[
        "/Create",
        "/TN",
        TASK_NAME,
        "/XML",
        &file.display().to_string(),
        "/F",
    ]);
    let _ = std::fs::remove_file(&file);
    match result {
        Ok(out) if out.status.success() => info!("Start-with-Windows task is up to date"),
        Ok(out) => warn!(
            "Could not register the sign-in task: {}",
            String::from_utf8_lossy(&out.stderr).trim()
        ),
        Err(e) => warn!("Could not run schtasks: {e}"),
    }
    remove_old_task();
}

#[cfg(windows)]
fn schtasks(args: &[&str]) -> std::io::Result<std::process::Output> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    Command::new("schtasks")
        .args(args)
        .creation_flags(CREATE_NO_WINDOW)
        .output()
}

/// Deletes the "Kynthos" sign-in task left by the app's old name, if there is
/// one. Only that task: the old program itself is left alone.
#[cfg(windows)]
fn remove_old_task() {
    let exists = schtasks(&["/Query", "/TN", OLD_TASK_NAME]).is_ok_and(|o| o.status.success());
    if !exists {
        return;
    }
    match schtasks(&["/Delete", "/TN", OLD_TASK_NAME, "/F"]) {
        Ok(out) if out.status.success() => {
            info!("Removed the old {OLD_TASK_NAME} sign-in task; {TASK_NAME} starts instead")
        }
        Ok(out) => warn!(
            "Could not remove the old {OLD_TASK_NAME} task: {}",
            String::from_utf8_lossy(&out.stderr).trim()
        ),
        Err(e) => warn!("Could not run schtasks: {e}"),
    }
}

/// Whether the sign-in task exists and starts this exe, for Settings.
#[derive(Debug, Clone, serde::Serialize, specta::Type)]
pub struct StartupStatus {
    pub task_name: String,
    pub registered: bool,
    /// False for development builds, which never register the task.
    pub installed_copy: bool,
    pub old_task_present: bool,
}

#[cfg(windows)]
pub fn startup_status() -> StartupStatus {
    let exe = std::env::current_exe().unwrap_or_default();
    let present = |name: &str| schtasks(&["/Query", "/TN", name]).is_ok_and(|o| o.status.success());
    StartupStatus {
        task_name: TASK_NAME.into(),
        registered: present(TASK_NAME),
        installed_copy: is_installed_copy(&exe),
        old_task_present: present(OLD_TASK_NAME),
    }
}

#[cfg(not(windows))]
pub fn startup_status() -> StartupStatus {
    startup_status_unknown()
}

/// What Settings shows when the task could not be checked.
pub fn startup_status_unknown() -> StartupStatus {
    StartupStatus {
        task_name: TASK_NAME.into(),
        registered: false,
        installed_copy: false,
        old_task_present: false,
    }
}

#[cfg(not(windows))]
pub fn ensure_logon_task() {}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    #[test]
    fn only_installed_copies_register() {
        assert!(is_installed_copy(&PathBuf::from(
            r"D:\Software\Kynthos\Kynthos.exe"
        )));
        assert!(!is_installed_copy(&PathBuf::from(
            r"D:\Projects\Kynthos\pc\src-tauri\target\release\Kynthos.exe"
        )));
    }

    #[test]
    fn task_runs_the_supervisor_for_this_user() {
        let xml = task_xml(
            &PathBuf::from(r"D:\Software\Games & Apps\Kynthos.exe"),
            r"LAP\me",
        );
        assert!(xml.contains(r#"<Command>"D:\Software\Games &amp; Apps\Kynthos.exe"</Command>"#));
        assert!(xml.contains("<Arguments>--supervise</Arguments>"));
        assert!(xml.contains(r"<UserId>LAP\me</UserId>"));
        assert!(xml.contains("<RunLevel>LeastPrivilege</RunLevel>"));
        assert!(xml.contains("Starts Kynthos in the tray"));
    }

    #[test]
    fn the_new_task_replaces_only_the_old_name() {
        assert_eq!(TASK_NAME, "Kynthos");
        assert_eq!(OLD_TASK_NAME, "FittGirl");
    }
}
