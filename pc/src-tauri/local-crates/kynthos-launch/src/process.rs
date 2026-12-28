//! Starting a game's program on Windows and knowing when it has really ended.
//!
//! The program starts suspended inside its own job object, so every process it starts is tracked too (launchers
//! such as me3 or Crystal Launcher start the game as a child and exit). The job does not kill on close, and the
//! program breaks away from Kynthos's own job when Windows allows it, so a game keeps running if Kynthos closes.
//! When the job empties, the game's folders are searched for programs that started after the launch, which
//! follows a game that restarts itself through Steam or another launcher. Store clients (Steam, Epic and the
//! like) and processes another running game owns are never taken. A program that needs administrator rights is
//! refused for now (docs/architecture/admin-games.md).

use crate::LaunchError;
use crate::plan::{LaunchPlan, inside};
use chrono::{DateTime, Utc};
use std::path::{Path, PathBuf};
use windows::Win32::Foundation::{
    CloseHandle, ERROR_ACCESS_DENIED, ERROR_ELEVATION_REQUIRED, FILETIME, HANDLE, HWND, LPARAM,
    WAIT_TIMEOUT, WPARAM,
};
use windows::Win32::System::Diagnostics::ToolHelp::{
    CreateToolhelp32Snapshot, PROCESSENTRY32W, Process32FirstW, Process32NextW, TH32CS_SNAPPROCESS,
};
use windows::Win32::System::JobObjects::{
    AssignProcessToJobObject, CreateJobObjectW, JOBOBJECT_BASIC_ACCOUNTING_INFORMATION,
    JOBOBJECT_BASIC_PROCESS_ID_LIST, JobObjectBasicAccountingInformation,
    JobObjectBasicProcessIdList, QueryInformationJobObject, TerminateJobObject,
};
use windows::Win32::System::SystemInformation::GetSystemTimeAsFileTime;
use windows::Win32::System::Threading::{
    CREATE_BREAKAWAY_FROM_JOB, CREATE_SUSPENDED, CreateProcessW, GetCurrentProcessId,
    GetProcessTimes, OpenProcess, PROCESS_CREATION_FLAGS, PROCESS_INFORMATION, PROCESS_NAME_WIN32,
    PROCESS_QUERY_LIMITED_INFORMATION, PROCESS_SYNCHRONIZE, PROCESS_TERMINATE,
    QueryFullProcessImageNameW, ResumeThread, STARTUPINFOW, TerminateProcess, WaitForSingleObject,
};
use windows::Win32::UI::WindowsAndMessaging::{
    EnumWindows, GetWindowThreadProcessId, IsWindowVisible, PostMessageW, WM_CLOSE,
};
use windows::core::{BOOL, PCWSTR, PWSTR};

/// The most process ids read from a job at once; a game never comes close.
const MAX_JOB_PIDS: usize = 512;
/// Programs that start a moment before the launch time still count (clock steps, a slow start).
const START_SLACK_100NS: u64 = 5 * 10_000_000;
/// Store clients and their helpers stay running after a game ends; they are never taken for the game.
const STORE_CLIENTS: &[&str] = &[
    "steam.exe",
    "steamwebhelper.exe",
    "steamservice.exe",
    "steamerrorreporter.exe",
    "epicgameslauncher.exe",
    "epicwebhelper.exe",
    "galaxyclient.exe",
    "galaxyclient helper.exe",
    "goggalaxy.exe",
    "hyp.exe",
    "hoyoplay.exe",
    "upc.exe",
    "ubisoftconnect.exe",
    "uplaywebcore.exe",
    "eadesktop.exe",
    "eabackgroundservice.exe",
    "battle.net.exe",
];

/// A kernel handle closed when dropped.
struct Owned(HANDLE);

// SAFETY: a kernel handle is a process-wide value that any thread may use; this type only closes it once.
unsafe impl Send for Owned {}
// SAFETY: as above; the APIs used on it are thread-safe.
unsafe impl Sync for Owned {}

impl Drop for Owned {
    fn drop(&mut self) {
        if !self.0.is_invalid() {
            // SAFETY: the handle is owned by this value and not used after drop.
            let _ = unsafe { CloseHandle(self.0) };
        }
    }
}

/// The processes of one running game.
pub struct Tracked {
    job: Option<Owned>,
    /// Processes followed by handle: one outside the job, and programs found in the watch folders.
    followed: Vec<(u32, Owned)>,
    watch: Vec<PathBuf>,
    /// Only programs started after this (Windows file time) are taken from the watch folders.
    since: u64,
}

impl Tracked {
    /// Starts the plan's program. Returns once it runs.
    pub fn start(plan: &LaunchPlan) -> Result<Self, LaunchError> {
        if !plan.program.is_file() {
            return Err(LaunchError::ProgramMissing(plan.program.clone()));
        }
        let mut tracked = Self {
            job: Some(new_job()?),
            followed: Vec::new(),
            watch: long_paths(&plan.watch_folders),
            since: now_filetime().saturating_sub(START_SLACK_100NS),
        };
        let ext = plan
            .program
            .extension()
            .map(|e| e.to_string_lossy().to_ascii_lowercase())
            .unwrap_or_default();
        let program = plan.program.to_string_lossy().to_string();
        let (exe, line) = match ext.as_str() {
            "exe" | "com" => (program, plan.command_line.clone()),
            // Scripts run through cmd inside the job, so they are tracked like any program.
            "bat" | "cmd" => {
                let cmd = system32("cmd.exe");
                let line = format!("\"{cmd}\" /d /c \"{}\"", plan.command_line);
                (cmd, line)
            }
            // Shortcuts open through Explorer, outside Kynthos; the folder search follows the game.
            _ => {
                let explorer = windows_dir("explorer.exe");
                let line = format!("\"{explorer}\" \"{program}\"");
                (explorer, line)
            }
        };
        // Administrator games are parked (docs/architecture/admin-games.md): refused, never a prompt.
        if plan.run_as_admin {
            return Err(LaunchError::NeedsAdmin(plan.title.clone()));
        }
        match tracked.create_in_job(&exe, &line, &plan.working_folder) {
            Ok(()) => Ok(tracked),
            Err(e) if e.code() == ERROR_ELEVATION_REQUIRED.to_hresult() => {
                Err(LaunchError::NeedsAdmin(plan.title.clone()))
            }
            Err(e) => Err(LaunchError::Start(e.message())),
        }
    }

    /// Follows a game that is already running (Kynthos restarted while it played): programs in its watch folders
    /// that started after `since` and that no game in `taken` owns. `None` when none is running.
    pub fn find_running(watch: &[PathBuf], since: DateTime<Utc>, taken: &[u32]) -> Option<Self> {
        let mut t = Self {
            job: None,
            followed: Vec::new(),
            watch: long_paths(watch),
            since: to_filetime(since).saturating_sub(START_SLACK_100NS),
        };
        t.follow_folder_processes(taken);
        (!t.followed.is_empty()).then_some(t)
    }

    fn create_in_job(&mut self, exe: &str, line: &str, folder: &Path) -> windows::core::Result<()> {
        let exe_w = wide(exe);
        let folder_w = wide(&folder.to_string_lossy());
        let si = STARTUPINFOW {
            cb: std::mem::size_of::<STARTUPINFOW>() as u32,
            ..Default::default()
        };
        let mut pi = PROCESS_INFORMATION::default();
        let mut attempt = |flags: PROCESS_CREATION_FLAGS| {
            // CreateProcessW may write into the command line, so each try gets a fresh copy.
            let mut line_w = wide(line);
            // SAFETY: every pointer is to a live, null-terminated buffer owned here; `pi` receives the handles.
            unsafe {
                CreateProcessW(
                    PCWSTR(exe_w.as_ptr()),
                    Some(PWSTR(line_w.as_mut_ptr())),
                    None,
                    None,
                    false,
                    flags,
                    None,
                    PCWSTR(folder_w.as_ptr()),
                    &si,
                    &mut pi,
                )
            }
        };
        // Leave Kynthos's own job (the scheduled task's) so stopping Kynthos never stops the game; when that job does
        // not allow it, start inside it.
        match attempt(CREATE_SUSPENDED | CREATE_BREAKAWAY_FROM_JOB) {
            Err(e) if e.code() == ERROR_ACCESS_DENIED.to_hresult() => attempt(CREATE_SUSPENDED)?,
            other => other?,
        }
        let process = Owned(pi.hProcess);
        let thread = Owned(pi.hThread);
        let job = self.job.as_ref().map(|j| j.0).unwrap_or_default();
        // SAFETY: both handles are valid and owned above; the process is still suspended.
        if let Err(e) = unsafe { AssignProcessToJobObject(job, process.0) } {
            tracing::warn!("{exe} runs outside its job: {e}");
            self.followed
                .push((pi.dwProcessId, Owned(duplicate(&process)?)));
        }
        // SAFETY: the thread handle is valid; resuming starts the program.
        if unsafe { ResumeThread(thread.0) } == u32::MAX {
            let err = windows::core::Error::from_thread();
            // SAFETY: valid handle; the program never ran, so ending it loses nothing.
            let _ = unsafe { TerminateProcess(process.0, 1) };
            self.followed.clear();
            return Err(err);
        }
        Ok(())
    }

    /// Whether any of the game's processes runs. Drops ended ones and, when nothing tracked is left, looks in the
    /// watch folders for the game a launcher handed over to, leaving alone processes in `taken` (other games').
    pub fn is_running(&mut self, taken: &[u32]) -> bool {
        self.followed.retain(|(_, h)| alive(h));
        if self.job_active() > 0 || !self.followed.is_empty() {
            return true;
        }
        self.follow_folder_processes(taken);
        !self.followed.is_empty()
    }

    /// Every process id of the game right now.
    pub fn pids(&self) -> Vec<u32> {
        let mut ids = self.job_pids();
        for (pid, h) in &self.followed {
            if alive(h) && !ids.contains(pid) {
                ids.push(*pid);
            }
        }
        ids
    }

    /// Asks the game's windows to close, as the window's close button would. Returns how many were asked.
    pub fn close_windows(&self) -> usize {
        let mut found = Windows {
            pids: self.pids(),
            hwnds: Vec::new(),
            hidden_too: false,
        };
        // SAFETY: the callback only uses `found` through the pointer for the duration of EnumWindows.
        let _ =
            unsafe { EnumWindows(Some(collect_windows), LPARAM(&mut found as *mut _ as isize)) };
        found
            .hwnds
            .iter()
            // SAFETY: posting to a window that may have closed meanwhile is harmless.
            .filter(|h| unsafe { PostMessageW(Some(**h), WM_CLOSE, WPARAM(0), LPARAM(0)) }.is_ok())
            .count()
    }

    /// Ends every process of the game at once.
    pub fn terminate(&mut self) {
        if let Some(job) = &self.job {
            // SAFETY: valid job handle.
            if let Err(e) = unsafe { TerminateJobObject(job.0, 1) } {
                tracing::warn!("could not end the game's job: {e}");
            }
        }
        for (pid, h) in &self.followed {
            if alive(h) {
                // SAFETY: valid handle; fails harmlessly without terminate rights (an elevated game).
                if let Err(e) = unsafe { TerminateProcess(h.0, 1) } {
                    tracing::warn!("could not end process {pid}: {e}");
                }
            }
        }
    }

    fn job_active(&self) -> u32 {
        let Some(job) = &self.job else { return 0 };
        let mut info = JOBOBJECT_BASIC_ACCOUNTING_INFORMATION::default();
        // SAFETY: `info` is the right size for this information class.
        let ok = unsafe {
            QueryInformationJobObject(
                Some(job.0),
                JobObjectBasicAccountingInformation,
                &mut info as *mut _ as *mut _,
                std::mem::size_of_val(&info) as u32,
                None,
            )
        };
        if ok.is_ok() { info.ActiveProcesses } else { 0 }
    }

    fn job_pids(&self) -> Vec<u32> {
        let Some(job) = &self.job else {
            return Vec::new();
        };
        // Header (two u32) then the ids; u64 cells keep the buffer aligned for both.
        let mut buf = vec![0u64; 1 + MAX_JOB_PIDS];
        // SAFETY: the buffer is large and aligned enough for the header plus MAX_JOB_PIDS ids.
        let ok = unsafe {
            QueryInformationJobObject(
                Some(job.0),
                JobObjectBasicProcessIdList,
                buf.as_mut_ptr() as *mut _,
                (buf.len() * 8) as u32,
                None,
            )
        };
        if ok.is_err() {
            return Vec::new();
        }
        let list = buf.as_ptr() as *const JOBOBJECT_BASIC_PROCESS_ID_LIST;
        // SAFETY: the call filled the header and `NumberOfProcessIdsInList` ids after it, within the buffer.
        unsafe {
            let n = ((*list).NumberOfProcessIdsInList as usize).min(MAX_JOB_PIDS);
            std::slice::from_raw_parts((*list).ProcessIdList.as_ptr(), n)
                .iter()
                .map(|p| *p as u32)
                .collect()
        }
    }

    fn follow_folder_processes(&mut self, taken: &[u32]) {
        if self.watch.is_empty() {
            return;
        }
        for (pid, image) in running_programs() {
            if taken.contains(&pid)
                || self.followed.iter().any(|(p, _)| *p == pid)
                || is_store_client(&image)
                || !self.watch.iter().any(|w| inside(&image, w))
            {
                continue;
            }
            let Some(h) = open_for_following(pid) else {
                continue;
            };
            if started_at(&h).is_none_or(|t| t < self.since) {
                continue;
            }
            tracing::info!("following {} (pid {pid})", image.display());
            self.followed.push((pid, h));
        }
    }
}

pub(crate) fn is_store_client(image: &Path) -> bool {
    image
        .file_name()
        .map(|n| n.to_string_lossy().to_ascii_lowercase())
        .is_some_and(|n| STORE_CLIENTS.contains(&n.as_str()))
}

fn open_for_following(pid: u32) -> Option<Owned> {
    let base = PROCESS_SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION;
    // SAFETY: plain OpenProcess calls; without terminate rights (an elevated game) Quit only asks it to close.
    unsafe {
        OpenProcess(base | PROCESS_TERMINATE, false, pid).or_else(|_| OpenProcess(base, false, pid))
    }
    .ok()
    .map(Owned)
}

/// When a process started, as a Windows file time.
fn started_at(h: &Owned) -> Option<u64> {
    let (mut created, mut exited, mut kernel, mut user) = (
        FILETIME::default(),
        FILETIME::default(),
        FILETIME::default(),
        FILETIME::default(),
    );
    // SAFETY: valid handle with query rights; all four outputs are live.
    unsafe { GetProcessTimes(h.0, &mut created, &mut exited, &mut kernel, &mut user) }.ok()?;
    Some(filetime_u64(created))
}

fn duplicate(h: &Owned) -> windows::core::Result<HANDLE> {
    use windows::Win32::Foundation::{DUPLICATE_SAME_ACCESS, DuplicateHandle};
    use windows::Win32::System::Threading::GetCurrentProcess;
    let mut out = HANDLE::default();
    // SAFETY: duplicating a valid handle within this process.
    unsafe {
        DuplicateHandle(
            GetCurrentProcess(),
            h.0,
            GetCurrentProcess(),
            &mut out,
            0,
            false,
            DUPLICATE_SAME_ACCESS,
        )
    }?;
    Ok(out)
}

fn new_job() -> Result<Owned, LaunchError> {
    // SAFETY: no attributes, no name; the handle is owned by the returned value.
    unsafe { CreateJobObjectW(None, PCWSTR::null()) }
        .map(Owned)
        .map_err(|e| LaunchError::Start(format!("could not make a job object: {}", e.message())))
}

fn alive(h: &Owned) -> bool {
    // SAFETY: a zero wait on a valid process handle only reads its state.
    unsafe { WaitForSingleObject(h.0, 0) == WAIT_TIMEOUT }
}

/// Every running program with its full path (programs that cannot be opened are skipped).
pub(crate) fn running_programs() -> Vec<(u32, PathBuf)> {
    // SAFETY: a process snapshot; the handle is owned and closed by `Owned`.
    let Ok(snap) = (unsafe { CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0) }).map(Owned) else {
        return Vec::new();
    };
    // SAFETY: no requirements.
    let me = unsafe { GetCurrentProcessId() };
    let mut entry = PROCESSENTRY32W {
        dwSize: std::mem::size_of::<PROCESSENTRY32W>() as u32,
        ..Default::default()
    };
    let mut out = Vec::new();
    // SAFETY: `entry` has its size set; the snapshot handle is valid.
    let mut more = unsafe { Process32FirstW(snap.0, &mut entry) }.is_ok();
    while more {
        let pid = entry.th32ProcessID;
        if pid != 0
            && pid != me
            && let Some(path) = image_path(pid)
        {
            out.push((pid, path));
        }
        // SAFETY: as above.
        more = unsafe { Process32NextW(snap.0, &mut entry) }.is_ok();
    }
    out
}

fn image_path(pid: u32) -> Option<PathBuf> {
    // SAFETY: limited query rights work across users and elevation; the handle is owned.
    let h = Owned(unsafe { OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid) }.ok()?);
    let mut buf = vec![0u16; 1024];
    let mut len = buf.len() as u32;
    // SAFETY: `buf` holds `len` u16s; the call writes at most that many and updates `len`.
    unsafe {
        QueryFullProcessImageNameW(h.0, PROCESS_NAME_WIN32, PWSTR(buf.as_mut_ptr()), &mut len)
    }
    .ok()?;
    Some(long_path(&PathBuf::from(String::from_utf16_lossy(
        &buf[..len as usize],
    ))))
}

/// A path with every short (8.3) folder name written out, so `C:\Users\EXAMPLE~1\x` and `C:\Users\Example\x`
/// compare equal. A program keeps the form it was started with; folders come from the catalog in either form.
/// Unchanged when the path does not exist.
fn long_path(p: &Path) -> PathBuf {
    use windows::Win32::Storage::FileSystem::GetLongPathNameW;
    let input = wide(&p.to_string_lossy());
    let mut buf = vec![0u16; 2048];
    // SAFETY: `input` is null-terminated; `buf` holds its full length, which the call never exceeds.
    let n = unsafe { GetLongPathNameW(PCWSTR(input.as_ptr()), Some(&mut buf)) } as usize;
    if n == 0 || n >= buf.len() {
        return p.to_path_buf();
    }
    PathBuf::from(String::from_utf16_lossy(&buf[..n]))
}

fn long_paths(paths: &[PathBuf]) -> Vec<PathBuf> {
    paths.iter().map(|p| long_path(p)).collect()
}

struct Windows {
    pids: Vec<u32>,
    hwnds: Vec<HWND>,
    hidden_too: bool,
}

unsafe extern "system" fn collect_windows(hwnd: HWND, lparam: LPARAM) -> BOOL {
    // SAFETY: `lparam` is the `Windows` passed by `close_windows`, alive for the whole EnumWindows call.
    let found = unsafe { &mut *(lparam.0 as *mut Windows) };
    let mut pid = 0u32;
    // SAFETY: valid window handle from EnumWindows; `pid` is a live u32.
    unsafe { GetWindowThreadProcessId(hwnd, Some(&mut pid)) };
    // SAFETY: as above.
    if found.pids.contains(&pid) && (found.hidden_too || unsafe { IsWindowVisible(hwnd) }.as_bool())
    {
        found.hwnds.push(hwnd);
    }
    BOOL(1)
}

/// The visible windows of these processes, as `(process id, window)`.
pub(crate) fn windows_of(pids: &[u32]) -> Vec<(u32, HWND)> {
    list_windows(pids, false)
}

/// The same with the hidden ones, which an app near the clock still listens through.
pub(crate) fn every_window_of(pids: &[u32]) -> Vec<(u32, HWND)> {
    list_windows(pids, true)
}

fn list_windows(pids: &[u32], hidden_too: bool) -> Vec<(u32, HWND)> {
    let mut found = Windows {
        pids: pids.to_vec(),
        hwnds: Vec::new(),
        hidden_too,
    };
    // SAFETY: `found` outlives the call, which runs `collect_windows` on this thread only.
    let result = unsafe {
        EnumWindows(
            Some(collect_windows),
            LPARAM(&mut found as *mut Windows as isize),
        )
    };
    if let Err(e) = result {
        tracing::warn!("could not list the windows: {e}");
    }
    found
        .hwnds
        .into_iter()
        .map(|h| {
            let mut pid = 0u32;
            // SAFETY: a window handle just listed; `pid` is a live u32.
            unsafe { GetWindowThreadProcessId(h, Some(&mut pid)) };
            (pid, h)
        })
        .collect()
}

pub(crate) fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

fn windows_dir(file: &str) -> String {
    let root = std::env::var("SystemRoot").unwrap_or_else(|_| r"C:\Windows".into());
    format!(r"{root}\{file}")
}

fn system32(file: &str) -> String {
    windows_dir(&format!(r"System32\{file}"))
}

fn filetime_u64(t: FILETIME) -> u64 {
    (u64::from(t.dwHighDateTime) << 32) | u64::from(t.dwLowDateTime)
}

fn now_filetime() -> u64 {
    // SAFETY: no requirements.
    filetime_u64(unsafe { GetSystemTimeAsFileTime() })
}

/// 100 ns steps since 1601-01-01, Windows' clock, from a UTC time.
fn to_filetime(t: DateTime<Utc>) -> u64 {
    const UNIX_EPOCH_AS_FILETIME: i64 = 116_444_736_000_000_000;
    let steps = t.timestamp_millis().saturating_mul(10_000) + UNIX_EPOCH_AS_FILETIME;
    u64::try_from(steps).unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn store_clients_are_recognised_by_name() {
        assert!(is_store_client(Path::new(
            r"C:\Program Files (x86)\Steam\steamwebhelper.exe"
        )));
        assert!(is_store_client(Path::new(r"D:\Steam\STEAM.EXE")));
        assert!(!is_store_client(Path::new(
            r"D:\Games\Palworld\Palworld.exe"
        )));
    }

    #[test]
    fn utc_times_and_windows_times_agree() {
        let now = Utc::now();
        let diff = to_filetime(now).abs_diff(now_filetime());
        assert!(diff < 20_000_000, "within two seconds: {diff}");
    }
}
