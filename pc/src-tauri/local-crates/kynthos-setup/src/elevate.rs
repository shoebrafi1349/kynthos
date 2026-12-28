//! Running something once with administrator rights (one Windows permission
//! question) and turning its exit code into an outcome. Shared with the
//! health crate.

use windows::Win32::Foundation::{CloseHandle, HANDLE};
use windows::Win32::System::Threading::{GetExitCodeProcess, INFINITE, WaitForSingleObject};
use windows::Win32::UI::Shell::{
    SEE_MASK_NOASYNC, SEE_MASK_NOCLOSEPROCESS, SHELLEXECUTEINFOW, ShellExecuteExW,
};
use windows::core::{HRESULT, PCWSTR};

/// Windows exit code when the user answers No on the permission question.
pub const EXIT_USER_CANCELLED: u32 = 1223;
/// Windows exit code: installed, a restart is needed.
pub const EXIT_RESTART_NEEDED: u32 = 3010;
/// Our own code from the elevated script: the installer file changed after it
/// was checked.
pub const EXIT_HASH_CHANGED: u32 = 9001;
/// Our own code from the elevated script: the staged installer is not signed by who it must be.
pub const EXIT_BAD_SIGNATURE: u32 = 9002;
/// Our own code from the elevated script: stopping another streaming app's service failed.
pub const EXIT_STOP_OTHER_HOST: u32 = 9003;

/// The same codes as `i32`, for callers that get Windows exit codes as signed numbers.
pub const EXIT_HASH_CHANGED_I32: i32 = EXIT_HASH_CHANGED as i32;
pub const EXIT_BAD_SIGNATURE_I32: i32 = EXIT_BAD_SIGNATURE as i32;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ExitOutcome {
    Success,
    RestartNeeded,
    UserCancelled,
    HashChanged,
    /// The installer's signature is missing, invalid or from someone else.
    BadSignature,
    /// Another streaming app's service could not be stopped before installing.
    StopOtherHostFailed,
    Failed(u32),
}

pub fn map_exit_code(code: u32) -> ExitOutcome {
    match code {
        0 => ExitOutcome::Success,
        EXIT_RESTART_NEEDED => ExitOutcome::RestartNeeded,
        EXIT_USER_CANCELLED => ExitOutcome::UserCancelled,
        EXIT_HASH_CHANGED => ExitOutcome::HashChanged,
        EXIT_BAD_SIGNATURE => ExitOutcome::BadSignature,
        EXIT_STOP_OTHER_HOST => ExitOutcome::StopOtherHostFailed,
        other => ExitOutcome::Failed(other),
    }
}

/// A PowerShell single-quoted string literal. PowerShell treats the curly quotes U+2018 to U+201B
/// like the plain one, so all of them are doubled; control characters and line separators are
/// refused (a path never has them). Nothing in the text can end the literal early.
pub fn ps_quote(s: &str) -> Result<String, String> {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('\'');
    for c in s.chars() {
        match c {
            '\'' | '\u{2018}' | '\u{2019}' | '\u{201A}' | '\u{201B}' => {
                out.push(c);
                out.push(c);
            }
            c if c.is_control() || matches!(c, '\u{2028}' | '\u{2029}') => {
                return Err("a path or value with control characters was refused".into());
            }
            c => out.push(c),
        }
    }
    out.push('\'');
    Ok(out)
}

/// `%SystemRoot%\System32` (absolute, so a planted program next to Kynthos or in the current folder
/// is never picked).
pub fn system32_dir() -> std::path::PathBuf {
    let root = std::env::var_os("SystemRoot")
        .or_else(|| std::env::var_os("windir"))
        .map(std::path::PathBuf::from)
        .unwrap_or_else(|| std::path::PathBuf::from(r"C:\Windows"));
    root.join("System32")
}

/// Full path of Windows PowerShell 5.1.
pub fn powershell_exe() -> String {
    system32_dir()
        .join("WindowsPowerShell")
        .join("v1.0")
        .join("powershell.exe")
        .to_string_lossy()
        .into_owned()
}

/// Full path of `msiexec.exe`.
pub fn msiexec_exe() -> String {
    system32_dir()
        .join("msiexec.exe")
        .to_string_lossy()
        .into_owned()
}

#[derive(Debug, Clone, thiserror::Error)]
pub enum ElevateError {
    #[error("could not start the program: {0}")]
    Start(String),
    #[error("waiting for the program failed: {0}")]
    Wait(String),
}

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

/// Starts `file` with `parameters` as administrator, waits for it and returns
/// its exit code. A "No" on the permission question comes back as
/// `EXIT_USER_CANCELLED`. Blocking: call it from `spawn_blocking`.
pub fn run_elevated_and_wait(file: &str, parameters: &str) -> Result<u32, ElevateError> {
    let verb = wide("runas");
    let file_w = wide(file);
    let params_w = wide(parameters);
    // Start in System32, never in the current or the application folder.
    let dir_w = wide(&system32_dir().to_string_lossy());
    let mut info = SHELLEXECUTEINFOW {
        cbSize: std::mem::size_of::<SHELLEXECUTEINFOW>() as u32,
        fMask: SEE_MASK_NOCLOSEPROCESS | SEE_MASK_NOASYNC,
        lpVerb: PCWSTR(verb.as_ptr()),
        lpFile: PCWSTR(file_w.as_ptr()),
        lpParameters: PCWSTR(params_w.as_ptr()),
        lpDirectory: PCWSTR(dir_w.as_ptr()),
        nShow: 0, // SW_HIDE
        ..Default::default()
    };
    // SAFETY: `info` is fully initialised, and the wide strings it points to
    // outlive the call.
    if let Err(e) = unsafe { ShellExecuteExW(&mut info) } {
        if e.code() == HRESULT::from_win32(EXIT_USER_CANCELLED) {
            return Ok(EXIT_USER_CANCELLED);
        }
        return Err(ElevateError::Start(e.message()));
    }
    let process: HANDLE = info.hProcess;
    if process.is_invalid() {
        return Err(ElevateError::Wait("no process handle".into()));
    }
    // SAFETY: `process` is a valid handle owned by us until CloseHandle below.
    let result = unsafe {
        WaitForSingleObject(process, INFINITE);
        let mut code = 0u32;
        let r = GetExitCodeProcess(process, &mut code);
        let _ = CloseHandle(process);
        r.map(|_| code)
    };
    result.map_err(|e| ElevateError::Wait(e.message()))
}

/// Opens a web page in the default browser.
pub fn open_url(url: &str) -> Result<(), ElevateError> {
    let verb = wide("open");
    let file_w = wide(url);
    let mut info = SHELLEXECUTEINFOW {
        cbSize: std::mem::size_of::<SHELLEXECUTEINFOW>() as u32,
        lpVerb: PCWSTR(verb.as_ptr()),
        lpFile: PCWSTR(file_w.as_ptr()),
        nShow: 1, // SW_SHOWNORMAL
        ..Default::default()
    };
    // SAFETY: as above.
    unsafe { ShellExecuteExW(&mut info) }.map_err(|e| ElevateError::Start(e.message()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exit_codes_map_to_outcomes() {
        assert_eq!(map_exit_code(0), ExitOutcome::Success);
        assert_eq!(map_exit_code(3010), ExitOutcome::RestartNeeded);
        assert_eq!(map_exit_code(1223), ExitOutcome::UserCancelled);
        assert_eq!(map_exit_code(9001), ExitOutcome::HashChanged);
        assert_eq!(map_exit_code(1603), ExitOutcome::Failed(1603));
        assert_eq!(map_exit_code(1), ExitOutcome::Failed(1));
    }

    #[test]
    fn a_bad_signature_has_its_own_outcome() {
        assert_eq!(map_exit_code(9002), ExitOutcome::BadSignature);
    }

    #[test]
    fn a_stop_other_host_failure_has_its_own_outcome() {
        assert_eq!(map_exit_code(9003), ExitOutcome::StopOtherHostFailed);
    }

    #[test]
    fn ps_quote_doubles_every_kind_of_single_quote() {
        assert_eq!(ps_quote("it's").unwrap(), "'it''s'");
        for q in ['\u{2018}', '\u{2019}', '\u{201A}', '\u{201B}'] {
            let text = format!("C:\\a{q};Start-Process cmd;{q}b");
            let quoted = ps_quote(&text).unwrap();
            assert_eq!(quoted, format!("'C:\\a{q}{q};Start-Process cmd;{q}{q}b'"));
        }
    }

    #[test]
    fn ps_quote_refuses_control_characters() {
        assert!(ps_quote("a\nb").is_err());
        assert!(ps_quote("a\u{0}b").is_err());
        assert!(ps_quote("a\u{2028}b").is_err());
        assert!(ps_quote("C:\\Program Files\\x").is_ok());
    }

    #[test]
    fn programs_are_started_by_full_path() {
        assert!(powershell_exe().to_lowercase().ends_with("powershell.exe"));
        assert!(std::path::Path::new(&powershell_exe()).is_absolute());
        assert!(std::path::Path::new(&msiexec_exe()).is_absolute());
    }

    #[test]
    fn wide_strings_are_nul_terminated() {
        assert_eq!(wide("ab"), vec![97, 98, 0]);
    }
}
