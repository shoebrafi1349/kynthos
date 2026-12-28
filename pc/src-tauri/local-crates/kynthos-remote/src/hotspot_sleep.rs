//! Sleep and the Windows Mobile Hotspot.
//!
//! While the Mobile Hotspot is on, `svchost.exe (icssvc)` holds SYSTEM and AWAYMODE power requests,
//! so `SetSuspendState` only enters Away Mode (screen off, not asleep) and Wake on LAN is useless.
//! So before sleeping Kynthos turns the hotspot off (only if it was on), waits for the request to go,
//! and after the PC resumes turns it on again (only if Kynthos turned it off).

use std::sync::atomic::{AtomicBool, Ordering};

/// Set when Kynthos switched the hotspot off for a sleep and owes it back after resume.
static TURNED_OFF_BY_US: AtomicBool = AtomicBool::new(false);

/// Longest wait for the hotspot's power request to disappear.
const REQUEST_WAIT_SECONDS: u64 = 10;
/// Extra settle time once the hotspot reports Off (powercfg needs admin and may not be readable).
const SETTLE_SECONDS: u64 = 2;

/// True when `powercfg /requests` output shows the Mobile Hotspot service holding a request.
pub fn hotspot_holds_request(powercfg_output: &str) -> bool {
    powercfg_output.to_ascii_lowercase().contains("icssvc")
}

/// What to do about the hotspot before suspending, given what the PC reports.
#[derive(Debug, PartialEq, Eq, Clone, Copy)]
pub enum BeforeSleep {
    /// The hotspot is off already: suspend now, restore nothing later.
    Nothing,
    /// The hotspot is on: stop it first and start it again on resume.
    StopAndRestore,
}

pub fn plan_before_sleep(hotspot_on: Option<bool>) -> BeforeSleep {
    match hotspot_on {
        Some(true) => BeforeSleep::StopAndRestore,
        // Off, or the state could not be read: do not touch it.
        Some(false) | None => BeforeSleep::Nothing,
    }
}

/// Whether to start the hotspot after resume: only when Kynthos stopped it.
pub fn should_restore(turned_off_by_us: bool, hotspot_on_now: Option<bool>) -> bool {
    turned_off_by_us && hotspot_on_now != Some(true)
}

#[cfg(windows)]
mod ps {
    use std::os::windows::process::CommandExt;
    use std::process::Command;

    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    const SCRIPT: &str = r#"
$ErrorActionPreference = 'Stop'
try {
  Add-Type -AssemblyName System.Runtime.WindowsRuntime
  $null = [Windows.Networking.Connectivity.NetworkInformation, Windows.Networking.Connectivity, ContentType = WindowsRuntime]
  $null = [Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager, Windows.Networking.NetworkOperators, ContentType = WindowsRuntime]
  $asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
  $p = [Windows.Networking.Connectivity.NetworkInformation]::GetInternetConnectionProfile()
  if (-not $p) { 'error:no connection profile'; exit 0 }
  $m = [Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager]::CreateFromConnectionProfile($p)
  $rt = [Windows.Networking.NetworkOperators.NetworkOperatorTetheringOperationResult]
  switch ($env:KYNTHOS_HOTSPOT) {
    'state' { "state:$($m.TetheringOperationalState)" }
    'off' { $t = $asTask.MakeGenericMethod($rt).Invoke($null, @($m.StopTetheringAsync())); $t.Wait(30000) | Out-Null; "state:$($m.TetheringOperationalState)" }
    'on' { $t = $asTask.MakeGenericMethod($rt).Invoke($null, @($m.StartTetheringAsync())); $t.Wait(30000) | Out-Null; "state:$($m.TetheringOperationalState)" }
  }
} catch { "error:$($_.Exception.Message)" }
"#;

    /// Runs the hotspot script; `Some(true)` = hotspot On, `Some(false)` = Off, `None` = unreadable.
    pub fn run(action: &str) -> Option<bool> {
        let out = Command::new("powershell.exe")
            .args(["-NoProfile", "-NonInteractive", "-Command", SCRIPT])
            .env("KYNTHOS_HOTSPOT", action)
            .creation_flags(CREATE_NO_WINDOW)
            .output()
            .map_err(|e| tracing::warn!("hotspot: cannot run PowerShell: {e}"))
            .ok()?;
        let text = String::from_utf8_lossy(&out.stdout);
        let line = text.lines().rev().find(|l| !l.trim().is_empty())?.trim();
        match line {
            "state:On" => Some(true),
            "state:Off" => Some(false),
            other => {
                tracing::warn!("hotspot {action}: {other}");
                None
            }
        }
    }

    /// Text of `powercfg /requests` (empty when it cannot run; it needs admin rights).
    pub fn requests() -> String {
        Command::new("powercfg.exe")
            .arg("/requests")
            .creation_flags(CREATE_NO_WINDOW)
            .output()
            .map(|o| String::from_utf8_lossy(&o.stdout).into_owned())
            .unwrap_or_default()
    }
}

/// Call on the sleep thread right before `SetSuspendState`. Never fails: any problem is logged
/// and the PC sleeps anyway.
#[cfg(windows)]
pub fn prepare_for_sleep() {
    let state = ps::run("state");
    if plan_before_sleep(state) == BeforeSleep::Nothing {
        tracing::info!("sleep: hotspot is not on ({state:?}), suspending directly");
        return;
    }
    tracing::info!("sleep: hotspot is on, turning it off first so the PC can really sleep");
    TURNED_OFF_BY_US.store(true, Ordering::SeqCst);
    let after = ps::run("off");
    if after != Some(false) {
        tracing::warn!("sleep: could not stop the hotspot ({after:?}); sleeping anyway");
        if after == Some(true) {
            TURNED_OFF_BY_US.store(false, Ordering::SeqCst);
        }
        return;
    }
    tracing::info!("sleep: hotspot is off, waiting for its power request to clear");
    std::thread::sleep(std::time::Duration::from_secs(SETTLE_SECONDS));
    for _ in 0..REQUEST_WAIT_SECONDS {
        if !hotspot_holds_request(&ps::requests()) {
            tracing::info!("sleep: hotspot power request is gone");
            return;
        }
        std::thread::sleep(std::time::Duration::from_secs(1));
    }
    tracing::warn!("sleep: hotspot power request still there after the wait; sleeping anyway");
}

/// Call when Windows reports a resume. Starts the hotspot again if Kynthos stopped it.
#[cfg(windows)]
pub fn restore_after_resume() {
    if !TURNED_OFF_BY_US.swap(false, Ordering::SeqCst) {
        return;
    }
    // Resume callbacks must return fast and the network needs a moment: do it on a thread.
    let spawned = std::thread::Builder::new()
        .name("kynthos-hotspot-restore".into())
        .spawn(|| {
            std::thread::sleep(std::time::Duration::from_secs(5));
            let now = ps::run("state");
            if !should_restore(true, now) {
                tracing::info!("resume: hotspot is already on, nothing to restore");
                return;
            }
            let after = ps::run("on");
            tracing::info!("resume: turned the hotspot back on ({after:?})");
        });
    if let Err(e) = spawned {
        tracing::warn!("resume: could not start the hotspot restore thread: {e}");
    }
}

#[cfg(not(windows))]
pub fn prepare_for_sleep() {}

#[cfg(not(windows))]
pub fn restore_after_resume() {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn spots_the_hotspot_service_in_powercfg_output() {
        let out = "SYSTEM:\n[PROCESS] \\Device\\HarddiskVolume3\\Windows\\System32\\svchost.exe (icssvc)\n";
        assert!(hotspot_holds_request(out));
        assert!(!hotspot_holds_request(
            "SYSTEM:\nNone.\n\nAWAYMODE:\nNone.\n"
        ));
        assert!(!hotspot_holds_request(""));
    }

    #[test]
    fn only_an_on_hotspot_is_stopped() {
        assert_eq!(plan_before_sleep(Some(true)), BeforeSleep::StopAndRestore);
        assert_eq!(plan_before_sleep(Some(false)), BeforeSleep::Nothing);
        assert_eq!(plan_before_sleep(None), BeforeSleep::Nothing);
    }

    #[test]
    fn restores_only_what_kynthos_turned_off() {
        assert!(should_restore(true, Some(false)));
        assert!(should_restore(true, None));
        assert!(!should_restore(true, Some(true)));
        assert!(!should_restore(false, Some(false)));
    }
}
