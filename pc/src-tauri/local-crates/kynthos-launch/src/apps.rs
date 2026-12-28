//! The real [`Apps`]: the programs open on this PC.

use crate::installed::{current, file_name, same_program};
use crate::process::{every_window_of, is_store_client, running_programs, windows_of};
use crate::steps::{Apps, is_protected, protected_here};
use std::os::windows::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};
use windows::Win32::Foundation::{CloseHandle, LPARAM, WPARAM};
use windows::Win32::System::Threading::{OpenProcess, PROCESS_TERMINATE, TerminateProcess};
use windows::Win32::UI::WindowsAndMessaging::{
    ENDSESSION_CLOSEAPP, PostMessageW, SMTO_ABORTIFHUNG, SendMessageTimeoutW, WM_CLOSE,
    WM_ENDSESSION, WM_QUERYENDSESSION,
};

/// No console window for a step's program.
const CREATE_NO_WINDOW: u32 = 0x0800_0000;
/// How long an app has to close its windows after being asked.
const CLOSE_WAIT: Duration = Duration::from_secs(10);
/// How long an app without windows may take to finish by itself, such as saving its settings.
const SETTLE_WAIT: Duration = Duration::from_secs(5);
/// How long it then has after being told to end, as Windows does at sign-out.
const END_WAIT: Duration = Duration::from_secs(8);
/// How long one window has to answer.
const ANSWER_MS: u32 = 2000;
/// Steam also closes its helpers and saves to its cloud: 25 s on 2026-12-23.
const STEAM_WAIT: Duration = Duration::from_secs(60);

pub struct WindowsApps;

fn pids_of(path: &Path) -> Vec<u32> {
    running_programs()
        .into_iter()
        .filter(|(_, p)| same_program(p, path))
        .map(|(pid, _)| pid)
        .collect()
}

/// Waits until the program is gone. `false` when it still runs at the end, or once `stop` says so.
fn gone_within(path: &Path, limit: Duration, stop: impl Fn(&[u32]) -> bool) -> bool {
    let until = Instant::now() + limit;
    loop {
        let pids = pids_of(path);
        if pids.is_empty() {
            return true;
        }
        if Instant::now() >= until || stop(&pids) {
            return false;
        }
        std::thread::sleep(Duration::from_millis(300));
    }
}

/// Tells an app that has no window left to end, the way Windows does at sign-out, so it can save first.
/// `false` when it answers that it cannot end now.
fn ask_to_end(pids: &[u32]) -> bool {
    let windows = every_window_of(pids);
    let close_app = LPARAM(ENDSESSION_CLOSEAPP as isize);
    for (_, hwnd) in &windows {
        let mut answer = 1usize;
        // SAFETY: `answer` outlives the call, which returns after `ANSWER_MS` at the latest; a stale handle only
        // makes it fail.
        let answered = unsafe {
            SendMessageTimeoutW(
                *hwnd,
                WM_QUERYENDSESSION,
                WPARAM(0),
                close_app,
                SMTO_ABORTIFHUNG,
                ANSWER_MS,
                Some(&mut answer),
            )
        };
        if answered.0 != 0 && answer == 0 {
            return false;
        }
    }
    for (_, hwnd) in &windows {
        // SAFETY: as above, without an answer to read.
        unsafe {
            SendMessageTimeoutW(
                *hwnd,
                WM_ENDSESSION,
                WPARAM(1),
                close_app,
                SMTO_ABORTIFHUNG,
                ANSWER_MS,
                None,
            )
        };
    }
    true
}

fn end_now(pid: u32) {
    // SAFETY: the handle is used and closed here only; without the right to end it the call fails harmlessly.
    unsafe {
        match OpenProcess(PROCESS_TERMINATE, false, pid) {
            Ok(h) => {
                if let Err(e) = TerminateProcess(h, 1) {
                    tracing::warn!("could not end process {pid}: {e}");
                }
                let _ = CloseHandle(h);
            }
            Err(e) => tracing::warn!("could not open process {pid} to end it: {e}"),
        }
    }
}

/// Closes an app fully, also one that stays near the clock. An app that still shows a window after being asked
/// (an unsaved file, a question) is left alone.
fn close_fully(path: &Path, name: &str) -> Result<(), String> {
    let waiting = || format!("{name} did not close. It may be waiting for an answer.");
    let pids = pids_of(path);
    for (_, hwnd) in windows_of(&pids) {
        // SAFETY: posting WM_CLOSE asks a window to close; a stale handle only makes the call fail.
        if let Err(e) = unsafe { PostMessageW(Some(hwnd), WM_CLOSE, WPARAM(0), LPARAM(0)) } {
            tracing::warn!("could not ask {name} to close: {e}");
        }
    }
    if gone_within(path, CLOSE_WAIT, |pids| windows_of(pids).is_empty()) {
        return Ok(());
    }
    let has_window = |pids: &[u32]| !windows_of(pids).is_empty();
    if has_window(&pids_of(path)) {
        return Err(waiting());
    }
    if gone_within(path, SETTLE_WAIT, has_window) {
        return Ok(());
    }
    let left = pids_of(path);
    if has_window(&left) || !ask_to_end(&left) {
        return Err(waiting());
    }
    // Without any window there was nobody to tell, so there is nothing to wait for.
    let told = !every_window_of(&left).is_empty();
    if told && gone_within(path, END_WAIT, has_window) {
        return Ok(());
    }
    let left = pids_of(path);
    if has_window(&left) {
        return Err(waiting());
    }
    tracing::info!("{name} did not end when told to, so it is ended");
    left.into_iter().for_each(end_now);
    if gone_within(path, Duration::from_secs(3), |_| false) {
        return Ok(());
    }
    Err(format!(
        "{name} is still running near the clock. It may run as administrator."
    ))
}

impl Apps for WindowsApps {
    fn is_running(&self, path: &Path) -> bool {
        !pids_of(&current(path)).is_empty()
    }

    fn close(&self, path: &Path, name: &str) -> Result<(), String> {
        let path = &current(path);
        if is_protected(path, &protected_here()) {
            return Err(format!("{name} cannot be closed."));
        }
        if pids_of(path).is_empty() {
            return Ok(());
        }
        if file_name(path) != "steam.exe" {
            return close_fully(path, name);
        }
        // Steam has its own way to shut down, which also ends its helpers.
        self.run(path, &["-shutdown".to_string()], None)?;
        if gone_within(path, STEAM_WAIT, |_| false) {
            return Ok(());
        }
        Err(format!(
            "{name} did not shut down. It may be waiting for an answer."
        ))
    }

    fn open(&self, path: &Path) -> Result<(), String> {
        self.run(&current(path), &[], None)
    }

    fn run(&self, program: &Path, args: &[String], wait: Option<Duration>) -> Result<(), String> {
        let name = program
            .file_name()
            .map(|n| n.to_string_lossy().to_string())
            .unwrap_or_default();
        if !program.is_file() {
            return Err(format!("{name} is not there any more. Choose it again."));
        }
        let mut command = Command::new(program);
        command
            .args(args)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .creation_flags(CREATE_NO_WINDOW);
        if let Some(folder) = program.parent() {
            command.current_dir(folder);
        }
        let mut child = command
            .spawn()
            .map_err(|e| format!("Windows could not start {name}: {e}"))?;
        let Some(limit) = wait else {
            return Ok(());
        };
        let until = Instant::now() + limit;
        loop {
            match child.try_wait() {
                Ok(Some(status)) if status.success() => return Ok(()),
                Ok(Some(status)) => {
                    return Err(format!(
                        "{name} ended with an error ({}).",
                        status.code().unwrap_or(-1)
                    ));
                }
                Ok(None) if Instant::now() >= until => {
                    return Err(format!(
                        "{name} did not finish in {} s, so Kynthos carried on.",
                        limit.as_secs()
                    ));
                }
                Ok(None) => std::thread::sleep(Duration::from_millis(100)),
                Err(e) => return Err(format!("Kynthos lost track of {name}: {e}")),
            }
        }
    }

    fn any_running_in(&self, folders: &[PathBuf]) -> bool {
        running_programs().iter().any(|(_, image)| {
            !is_store_client(image) && folders.iter().any(|f| crate::plan::inside(image, f))
        })
    }
}
