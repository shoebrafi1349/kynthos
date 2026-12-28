//! Brings a launched game's window to the front.
//!
//! A game started for a stream opens on the virtual display but can stay behind other windows
//! (an elevated VS Code kept the foreground once), so the phone then shows the desktop. After a
//! stream starts, this finds the game's window (by its folder, program name, title or because the
//! program is brand new) and raises it, retrying while the window is still appearing.
//!
//! Windows only lets a program take the foreground under some rules, and a program that is not
//! elevated cannot take it from an elevated one by every trick. Kynthos never elevates itself, so
//! when it cannot win it logs who holds the foreground and why, in plain words.

use std::path::{Path, PathBuf};
use std::time::Duration;

/// How long to keep looking for the game's window after a stream starts.
const SEARCH_FOR: Duration = Duration::from_secs(30);
const SEARCH_EVERY: Duration = Duration::from_secs(1);
/// A window must score at least this much to be called the game's (no guessing).
const MIN_SCORE: i32 = 40;
/// Programs that are never the game.
const NEVER: [&str; 6] = [
    "explorer",
    "applicationframehost",
    "shellexperiencehost",
    "searchhost",
    "textinputhost",
    "startmenuexperiencehost",
];

/// What is known about the game being started.
#[derive(Debug, Clone, Default)]
pub struct Hint {
    /// The folder the host starts the game in (the game's own folder).
    pub dir: Option<PathBuf>,
    /// The program name from the host's command, without `.exe`.
    pub exe_stem: Option<String>,
    pub title: String,
    /// Unix seconds when the stream began; a program started after it is probably the game.
    pub since: i64,
}

/// One visible top-level window.
#[derive(Debug, Clone)]
pub struct WinInfo {
    pub hwnd: isize,
    pub pid: u32,
    pub exe: PathBuf,
    pub title: String,
    pub area: i64,
    pub process_started: Option<i64>,
    pub is_own: bool,
}

fn lower(s: &str) -> String {
    s.to_lowercase()
}

pub fn score(w: &WinInfo, hint: &Hint) -> i32 {
    let stem = w
        .exe
        .file_stem()
        .map(|s| lower(&s.to_string_lossy()))
        .unwrap_or_default();
    if w.is_own || w.area < 100 * 100 || NEVER.contains(&stem.as_str()) {
        return 0;
    }
    let mut s = 0;
    if let Some(dir) = &hint.dir
        && !dir.as_os_str().is_empty()
        && lower(&w.exe.to_string_lossy()).starts_with(&lower(&dir.to_string_lossy()))
    {
        s += 100;
    }
    if hint.exe_stem.as_deref().map(lower).as_deref() == Some(stem.as_str()) && !stem.is_empty() {
        s += 80;
    }
    let (t, name) = (lower(&w.title), lower(&hint.title));
    if name.len() >= 4
        && !t.is_empty()
        && (t.contains(&name) || (t.len() >= 4 && name.contains(&t)))
    {
        s += 40;
    }
    if w.process_started.is_some_and(|p| p >= hint.since - 5) {
        s += 20;
    }
    if s > 0 {
        s += ((w.area / (1 << 20)).min(10)) as i32;
    }
    s
}

/// The window most likely to be the game's, if any is likely enough.
pub fn pick<'a>(windows: &'a [WinInfo], hint: &Hint) -> Option<&'a WinInfo> {
    windows
        .iter()
        .map(|w| (score(w, hint), w))
        .filter(|(s, _)| *s >= MIN_SCORE)
        .max_by_key(|(s, _)| *s)
        .map(|(_, w)| w)
}

/// What happened when a window was raised.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Outcome {
    InFront,
    /// Windows refused: who holds the foreground, whether it is elevated (`None` = could not tell).
    Blocked {
        holder: String,
        holder_elevated: Option<bool>,
        kynthos_elevated: bool,
    },
}

/// The log line for a refused raise, in plain words.
pub fn explain(o: &Outcome, game: &str) -> String {
    match o {
        Outcome::InFront => format!("{game} is in front"),
        Outcome::Blocked {
            holder,
            holder_elevated,
            kynthos_elevated,
        } => {
            let why = match (holder_elevated, kynthos_elevated) {
                (Some(true), false) | (None, false) => {
                    "that program runs as administrator and Kynthos does not, so Windows keeps Kynthos out"
                }
                _ => "Windows did not allow Kynthos to take the front",
            };
            format!("{game} stayed behind \"{holder}\": {why}")
        }
    }
}

/// The program name (lowercase, without `.exe`) of the window in front, when Windows can say.
pub fn front_stem() -> Option<String> {
    let exe = sys::front_exe()?;
    Some(lower(&exe.file_stem()?.to_string_lossy()))
}

/// Spawns the search for the game's window after a stream start. Never blocks the caller.
pub fn spawn_bring_to_front(hint: Hint) {
    tauri::async_runtime::spawn(async move {
        let game = hint.title.clone();
        let deadline = tokio::time::Instant::now() + SEARCH_FOR;
        let mut last_block: Option<Outcome> = None;
        while tokio::time::Instant::now() < deadline {
            let h = hint.clone();
            let found = tokio::task::spawn_blocking(move || {
                let wins = sys::windows();
                pick(&wins, &h).map(|w| (w.hwnd, sys::bring_to_front(w.hwnd)))
            })
            .await
            .ok()
            .flatten();
            if let Some((_, outcome)) = found {
                if outcome == Outcome::InFront {
                    tracing::info!("{}", explain(&outcome, &game));
                    return;
                }
                last_block = Some(outcome);
            }
            tokio::time::sleep(SEARCH_EVERY).await;
        }
        match last_block {
            Some(o) => tracing::warn!("{}", explain(&o, &game)),
            None => tracing::warn!("no window for {game} appeared within 30 seconds"),
        }
    });
}

/// A hint from the host app entry (`cmd`, `working-dir`) and the app name.
pub fn hint_from_app(app: &serde_json::Value, title: &str, since: i64) -> Hint {
    let text = |k: &str| {
        app.get(k)
            .and_then(|v| v.as_str())
            .unwrap_or_default()
            .trim()
            .to_string()
    };
    let dir = text("working-dir");
    let cmd = text("cmd");
    let exe_stem = Path::new(cmd.trim_matches('"'))
        .extension()
        .filter(|e| e.eq_ignore_ascii_case("exe"))
        .and_then(|_| Path::new(cmd.trim_matches('"')).file_stem())
        .map(|s| s.to_string_lossy().into_owned());
    Hint {
        dir: (!dir.is_empty()).then(|| PathBuf::from(dir)),
        exe_stem,
        title: title.to_string(),
        since,
    }
}

#[cfg(windows)]
mod sys {
    use super::{Outcome, WinInfo};
    use std::path::PathBuf;
    use windows::Win32::Foundation::{CloseHandle, FILETIME, HWND, LPARAM, RECT};
    use windows::Win32::Security::{
        GetTokenInformation, TOKEN_ELEVATION, TOKEN_QUERY, TokenElevation,
    };
    use windows::Win32::System::Threading::{
        AttachThreadInput, GetCurrentProcess, GetCurrentProcessId, GetCurrentThreadId,
        GetProcessTimes, OpenProcess, OpenProcessToken, PROCESS_NAME_FORMAT,
        PROCESS_QUERY_LIMITED_INFORMATION, QueryFullProcessImageNameW,
    };
    use windows::Win32::UI::Input::KeyboardAndMouse::{KEYEVENTF_KEYUP, VK_MENU, keybd_event};
    use windows::Win32::UI::WindowsAndMessaging::{
        AllowSetForegroundWindow, BringWindowToTop, EnumWindows, GetForegroundWindow,
        GetWindowRect, GetWindowTextW, GetWindowThreadProcessId, HWND_NOTOPMOST, HWND_TOPMOST,
        IsIconic, IsWindowVisible, SW_RESTORE, SWP_NOMOVE, SWP_NOSIZE, SetForegroundWindow,
        SetWindowPos, ShowWindow, SwitchToThisWindow,
    };
    use windows::core::BOOL;
    use windows::core::PWSTR;

    const ASFW_ANY: u32 = u32::MAX;
    const FILETIME_UNIX_OFFSET_SECS: u64 = 11_644_473_600;

    fn image_path(pid: u32) -> Option<PathBuf> {
        // SAFETY: standard query of a process image name into a local buffer.
        unsafe {
            let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid).ok()?;
            let mut buf = [0u16; 1024];
            let mut len = buf.len() as u32;
            let ok = QueryFullProcessImageNameW(
                h,
                PROCESS_NAME_FORMAT(0),
                PWSTR(buf.as_mut_ptr()),
                &mut len,
            )
            .is_ok();
            let _ = CloseHandle(h);
            ok.then(|| PathBuf::from(String::from_utf16_lossy(&buf[..len as usize])))
        }
    }

    fn process_started(h: windows::Win32::Foundation::HANDLE) -> Option<i64> {
        let (mut c, mut e, mut k, mut u) = (
            FILETIME::default(),
            FILETIME::default(),
            FILETIME::default(),
            FILETIME::default(),
        );
        // SAFETY: valid handle and out pointers.
        unsafe { GetProcessTimes(h, &mut c, &mut e, &mut k, &mut u) }.ok()?;
        let ticks = (u64::from(c.dwHighDateTime) << 32) | u64::from(c.dwLowDateTime);
        (ticks / 10_000_000)
            .checked_sub(FILETIME_UNIX_OFFSET_SECS)
            .map(|s| s as i64)
    }

    fn started_of(pid: u32) -> Option<i64> {
        // SAFETY: opens and closes a query handle.
        unsafe {
            let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid).ok()?;
            let s = process_started(h);
            let _ = CloseHandle(h);
            s
        }
    }

    fn title_of(hwnd: HWND) -> String {
        let mut buf = [0u16; 256];
        // SAFETY: the buffer is valid for its length.
        let n = unsafe { GetWindowTextW(hwnd, &mut buf) };
        String::from_utf16_lossy(&buf[..n.max(0) as usize])
    }

    fn pid_of(hwnd: HWND) -> (u32, u32) {
        let mut pid = 0u32;
        // SAFETY: valid out pointer.
        let tid = unsafe { GetWindowThreadProcessId(hwnd, Some(&mut pid)) };
        (pid, tid)
    }

    pub fn front_exe() -> Option<PathBuf> {
        // SAFETY: plain query.
        let hwnd = unsafe { GetForegroundWindow() };
        (!hwnd.0.is_null())
            .then(|| image_path(pid_of(hwnd).0))
            .flatten()
    }

    pub fn windows() -> Vec<WinInfo> {
        unsafe extern "system" fn each(hwnd: HWND, lparam: LPARAM) -> BOOL {
            // SAFETY: `lparam` is the pointer to the Vec passed to EnumWindows below.
            let out = unsafe { &mut *(lparam.0 as *mut Vec<WinInfo>) };
            // SAFETY: plain window queries.
            unsafe {
                if !IsWindowVisible(hwnd).as_bool() {
                    return BOOL(1);
                }
                let mut r = RECT::default();
                if GetWindowRect(hwnd, &mut r).is_err() {
                    return BOOL(1);
                }
                let (pid, _) = pid_of(hwnd);
                let Some(exe) = image_path(pid) else {
                    return BOOL(1);
                };
                out.push(WinInfo {
                    hwnd: hwnd.0 as isize,
                    pid,
                    exe,
                    title: title_of(hwnd),
                    area: i64::from(r.right - r.left) * i64::from(r.bottom - r.top),
                    process_started: started_of(pid),
                    is_own: pid == GetCurrentProcessId(),
                });
            }
            BOOL(1)
        }
        let mut out: Vec<WinInfo> = Vec::new();
        // SAFETY: the callback only runs during this call and `out` outlives it.
        unsafe {
            let _ = EnumWindows(Some(each), LPARAM(&mut out as *mut _ as isize));
        }
        out
    }

    fn elevated(pid: u32) -> Option<bool> {
        // SAFETY: opens a query handle and its token, reads one struct, closes both.
        unsafe {
            let h = if pid == GetCurrentProcessId() {
                GetCurrentProcess()
            } else {
                OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, pid).ok()?
            };
            let mut token = windows::Win32::Foundation::HANDLE::default();
            let got = OpenProcessToken(h, TOKEN_QUERY, &mut token).is_ok();
            let mut result = None;
            if got {
                let mut e = TOKEN_ELEVATION::default();
                let mut len = 0u32;
                if GetTokenInformation(
                    token,
                    TokenElevation,
                    Some(&mut e as *mut _ as *mut _),
                    std::mem::size_of::<TOKEN_ELEVATION>() as u32,
                    &mut len,
                )
                .is_ok()
                {
                    result = Some(e.TokenIsElevated != 0);
                }
                let _ = CloseHandle(token);
            }
            if pid != GetCurrentProcessId() {
                let _ = CloseHandle(h);
            }
            result
        }
    }

    fn in_front(hwnd: HWND) -> bool {
        // SAFETY: plain query.
        unsafe { GetForegroundWindow() == hwnd }
    }

    pub fn bring_to_front(raw: isize) -> Outcome {
        let hwnd = HWND(raw as *mut _);
        // SAFETY: documented window calls on a handle that may have closed meanwhile (they then
        // just fail).
        unsafe {
            if IsIconic(hwnd).as_bool() {
                let _ = ShowWindow(hwnd, SW_RESTORE);
            }
            let _ = AllowSetForegroundWindow(ASFW_ANY);
            let fg = GetForegroundWindow();
            let (_, fg_tid) = pid_of(fg);
            let my_tid = GetCurrentThreadId();
            let attached = fg_tid != 0
                && fg_tid != my_tid
                && AttachThreadInput(my_tid, fg_tid, true).as_bool();
            let _ = BringWindowToTop(hwnd);
            let _ = SetForegroundWindow(hwnd);
            if attached {
                let _ = AttachThreadInput(my_tid, fg_tid, false);
            }
            if !in_front(hwnd) {
                // A tap on Alt makes Windows treat this program as the one that last had input.
                keybd_event(VK_MENU.0 as u8, 0, Default::default(), 0);
                keybd_event(VK_MENU.0 as u8, 0, KEYEVENTF_KEYUP, 0);
                let _ = SetForegroundWindow(hwnd);
            }
            if !in_front(hwnd) {
                SwitchToThisWindow(hwnd, true);
            }
            if !in_front(hwnd) {
                let flags = SWP_NOMOVE | SWP_NOSIZE;
                let _ = SetWindowPos(hwnd, Some(HWND_TOPMOST), 0, 0, 0, 0, flags);
                let _ = SetWindowPos(hwnd, Some(HWND_NOTOPMOST), 0, 0, 0, 0, flags);
            }
            if in_front(hwnd) {
                return Outcome::InFront;
            }
            let holder_hwnd = GetForegroundWindow();
            let (holder_pid, _) = pid_of(holder_hwnd);
            Outcome::Blocked {
                holder: title_of(holder_hwnd),
                holder_elevated: elevated(holder_pid),
                kynthos_elevated: elevated(GetCurrentProcessId()).unwrap_or(false),
            }
        }
    }
}

#[cfg(not(windows))]
mod sys {
    use super::{Outcome, WinInfo};
    use std::path::PathBuf;
    pub fn front_exe() -> Option<PathBuf> {
        None
    }
    pub fn windows() -> Vec<WinInfo> {
        Vec::new()
    }
    pub fn bring_to_front(_: isize) -> Outcome {
        Outcome::Blocked {
            holder: String::new(),
            holder_elevated: None,
            kynthos_elevated: false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn win(exe: &str, title: &str, area: i64, started: Option<i64>) -> WinInfo {
        WinInfo {
            hwnd: 1,
            pid: 10,
            exe: PathBuf::from(exe),
            title: title.into(),
            area,
            process_started: started,
            is_own: false,
        }
    }

    fn hint() -> Hint {
        Hint {
            dir: Some(PathBuf::from(r"C:\Games\Crimson Desert")),
            exe_stem: Some("CrimsonDesert".into()),
            title: "Crimson Desert".into(),
            since: 1_000,
        }
    }

    #[test]
    fn the_games_window_beats_a_bigger_window_of_another_program() {
        let wins = vec![
            win(
                r"C:\Program Files\Microsoft VS Code\Code.exe",
                "main.rs - Kynthos",
                3_000_000,
                Some(500),
            ),
            win(
                r"C:\Games\Crimson Desert\bin\CrimsonDesert.exe",
                "Crimson Desert",
                900_000,
                Some(1_002),
            ),
        ];
        assert_eq!(pick(&wins, &hint()).unwrap().title, "Crimson Desert");
    }

    #[test]
    fn a_new_program_alone_is_too_weak_a_hint_and_the_desktop_is_never_picked() {
        let wins = vec![
            win(
                r"C:\Windows\explorer.exe",
                "Crimson Desert",
                2_000_000,
                Some(1_001),
            ),
            win(r"C:\Other\thing.exe", "Something", 2_000_000, Some(1_001)),
        ];
        assert!(pick(&wins, &hint()).is_none());
    }

    #[test]
    fn the_stem_alone_is_enough_when_the_game_lives_elsewhere() {
        let mut h = hint();
        h.dir = None;
        let wins = vec![win(
            r"D:\Steam\common\x\CrimsonDesert.exe",
            "",
            800_000,
            None,
        )];
        assert!(pick(&wins, &h).is_some());
    }

    #[test]
    fn kynthos_own_windows_and_tiny_windows_are_skipped() {
        let mut own = win(
            r"C:\Games\Crimson Desert\CrimsonDesert.exe",
            "Crimson Desert",
            900_000,
            None,
        );
        own.is_own = true;
        let tiny = win(
            r"C:\Games\Crimson Desert\CrimsonDesert.exe",
            "Crimson Desert",
            50,
            None,
        );
        assert!(pick(&[own, tiny], &hint()).is_none());
    }

    #[test]
    fn the_hint_comes_from_the_host_app_entry() {
        let app =
            serde_json::json!({"cmd": "\"C:\\Games\\X\\game.exe\"", "working-dir": "C:\\Games\\X"});
        let h = hint_from_app(&app, "X", 5);
        assert_eq!(h.exe_stem.as_deref(), Some("game"));
        assert_eq!(h.dir, Some(PathBuf::from("C:\\Games\\X")));
        let lnk = serde_json::json!({"cmd": "C:\\Games\\S-Games\\X.lnk"});
        assert_eq!(hint_from_app(&lnk, "X", 5).exe_stem, None);
    }

    #[test]
    fn a_refusal_is_explained_in_plain_words() {
        let o = Outcome::Blocked {
            holder: "main.rs - Code".into(),
            holder_elevated: Some(true),
            kynthos_elevated: false,
        };
        let text = explain(&o, "Crimson Desert");
        assert!(text.contains("administrator") && text.contains("main.rs - Code"));
        assert!(explain(&Outcome::InFront, "G").contains("in front"));
    }
}
