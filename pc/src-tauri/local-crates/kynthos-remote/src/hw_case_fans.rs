//! PC hardware helper (`fan-helper`, LibreHardwareMonitor, runs elevated as the scheduled task
//! "Kynthos fan helper"). Fan control was removed 2026-12-16; the helper reports desktop CPU
//! temperature (`status`) and restarts the USB lighting chip (`lights-reset`).

use serde::Deserialize;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

pub const PIPE: &str = r"\\.\pipe\kynthos-fan-helper";
pub const TASK_NAME: &str = "Kynthos fan helper";
pub const HELPER_EXE: &str = "KynthosFanHelper.exe";
const PIPE_BUSY: i32 = 231;

/// Requests Kynthos sends to the helper.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Request {
    Status,
    LightsReset,
}

impl Request {
    /// The line sent to the helper: `<secret> status` or `<secret> lights-reset`.
    pub fn encode(&self, secret: &str) -> String {
        match self {
            Request::Status => format!("{secret} status\n"),
            Request::LightsReset => format!("{secret} lights-reset\n"),
        }
    }
}

#[derive(Debug, Clone, Default, Deserialize, PartialEq)]
#[serde(default)]
pub struct HelperStatus {
    pub ok: bool,
    pub error: Option<String>,
    pub cpu_celsius: Option<f64>,
    pub reset: Option<u32>,
}

/// Why the helper could not be asked, in words for the phone.
#[derive(Debug, Clone, PartialEq)]
pub enum HelperError {
    NotRunning,
    HelperTooOld,
    Failed(String),
}

impl HelperError {
    pub fn message(&self) -> String {
        match self {
            HelperError::NotRunning => "The fan helper is not running on this PC.".to_string(),
            HelperError::HelperTooOld => {
                "The Kynthos helper on this PC is older than Kynthos. Set it up again from Setup and health."
                    .to_string()
            }
            HelperError::Failed(m) => m.clone(),
        }
    }
}

pub fn parse_status(text: &str) -> Result<HelperStatus, HelperError> {
    let s: HelperStatus = serde_json::from_str(text.trim()).map_err(|_| {
        HelperError::Failed("The fan helper gave an answer Kynthos did not understand.".into())
    })?;
    if !s.ok {
        let why = s.error.clone().unwrap_or_else(|| "refused".into());
        if why.trim().eq_ignore_ascii_case("unknown request") {
            return Err(HelperError::HelperTooOld);
        }
        return Err(HelperError::Failed(format!(
            "The fan helper said no ({why})."
        )));
    }
    Ok(s)
}

// ------------------------------------------------------------------ secret

pub fn secret_path() -> PathBuf {
    crate::lan_config::data_dir()
        .join("remote")
        .join("fan-helper.secret")
}

fn new_secret() -> String {
    let bytes: [u8; 32] = rand::random();
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// Reads the per-install secret, making it the first time. It never leaves this PC.
pub fn ensure_secret() -> Result<String, String> {
    let path = secret_path();
    if let Ok(text) = std::fs::read_to_string(&path) {
        let t = text.trim().to_string();
        if t.len() >= 32 {
            return Ok(t);
        }
    }
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir).map_err(|e| format!("could not save the helper key: {e}"))?;
    }
    let secret = new_secret();
    let tmp = path.with_extension("secret.new");
    std::fs::write(&tmp, &secret).map_err(|e| format!("could not save the helper key: {e}"))?;
    std::fs::rename(&tmp, &path).map_err(|e| format!("could not save the helper key: {e}"))?;
    Ok(secret)
}

// ------------------------------------------------------------------ talking to the helper

/// Sends one request (blocking). Reading the secret does not create it: no secret means no helper yet.
pub fn call(req: Request) -> Result<HelperStatus, HelperError> {
    let secret = std::fs::read_to_string(secret_path())
        .map(|t| t.trim().to_string())
        .map_err(|_| HelperError::NotRunning)?;
    let mut pipe = open_pipe()?;
    pipe.write_all(req.encode(&secret).as_bytes())
        .map_err(|e| HelperError::Failed(format!("Could not talk to the fan helper: {e}")))?;
    let mut text = String::new();
    pipe.read_to_string(&mut text)
        .map_err(|e| HelperError::Failed(format!("Could not read the fan helper's answer: {e}")))?;
    parse_status(&text)
}

fn open_pipe() -> Result<std::fs::File, HelperError> {
    for _ in 0..10 {
        match std::fs::OpenOptions::new()
            .read(true)
            .write(true)
            .open(PIPE)
        {
            Ok(f) => return Ok(f),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                return Err(HelperError::NotRunning);
            }
            Err(e) if e.raw_os_error() == Some(PIPE_BUSY) => {
                std::thread::sleep(std::time::Duration::from_millis(100));
            }
            Err(e) => {
                return Err(HelperError::Failed(format!(
                    "Could not reach the fan helper: {e}"
                )));
            }
        }
    }
    Err(HelperError::Failed(
        "The fan helper is busy, try again.".into(),
    ))
}

/// The helper's sensor reading, or `None` when it is not running (never an error for GET).
pub fn status() -> Option<HelperStatus> {
    call(Request::Status).ok()
}

/// Like `status`, but says why when the helper cannot be asked.
pub fn call_status() -> Result<HelperStatus, HelperError> {
    call(Request::Status)
}

/// Asks the elevated helper to restart the USB lighting chip (blocking, up to 40 s).
/// Async callers should run this inside `tokio::task::spawn_blocking`.
pub fn reset_lights() -> Result<u32, HelperError> {
    let s = call(Request::LightsReset)?;
    Ok(s.reset.unwrap_or(0))
}

// ------------------------------------------------------------------ install

fn ps_quote(s: &str) -> String {
    format!("'{}'", s.replace('\'', "''"))
}

/// Where the shipped helper files sit next to the app (`bundle.resources` puts them in `fan-helper-files`).
pub fn bundled_dir() -> Option<PathBuf> {
    let dir = std::env::current_exe()
        .ok()?
        .parent()?
        .join("fan-helper-files");
    dir.join(HELPER_EXE).exists().then_some(dir)
}

/// The elevated PowerShell that sets the helper up: copies it to Program Files (a folder only an
/// administrator can change, since the task runs it with full rights) and registers the logon task.
pub fn install_script(src_dir: &Path, secret: &Path, user: &str) -> String {
    let args = format!("--run --secret-file \"{}\"", secret.display());
    [
        "$ErrorActionPreference = 'Stop'".to_string(),
        "$dst = Join-Path $env:ProgramFiles 'Kynthos\\fan-helper'".to_string(),
        "New-Item -ItemType Directory -Force $dst | Out-Null".to_string(),
        format!(
            "Copy-Item -Path (Join-Path {} '*') -Destination $dst -Recurse -Force",
            ps_quote(&src_dir.display().to_string())
        ),
        format!(
            "$a = New-ScheduledTaskAction -Execute (Join-Path $dst '{HELPER_EXE}') -Argument {}",
            ps_quote(&args)
        ),
        format!("$t = New-ScheduledTaskTrigger -AtLogOn -User {}", ps_quote(user)),
        format!(
            "$p = New-ScheduledTaskPrincipal -UserId {} -LogonType Interactive -RunLevel Highest",
            ps_quote(user)
        ),
        "$s = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries \
         -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1) \
         -MultipleInstances IgnoreNew"
            .to_string(),
        format!(
            "Register-ScheduledTask -TaskName {} -Action $a -Trigger $t -Principal $p -Settings $s -Force | Out-Null",
            ps_quote(TASK_NAME)
        ),
        format!("Start-ScheduledTask -TaskName {}", ps_quote(TASK_NAME)),
    ]
    .join("\n")
}

/// Asks Windows for permission (one prompt on the PC) and sets the helper up. Does not wait.
///
/// The coming Setup and health page will call this ("Temperatures and power" row).
pub fn start_install() -> Result<(), String> {
    let src = bundled_dir().ok_or(
        "The fan helper is not part of this Kynthos build, so desktop CPU temperature cannot be read yet.",
    )?;
    ensure_secret()?;
    let user =
        std::env::var("USERNAME").map_err(|_| "Could not tell which Windows user this is.")?;
    let script = install_script(&src, &secret_path(), &user);
    crate::hw_lights::run_elevated(&script)
}

#[cfg(test)]
mod tests {
    use super::*;

    const SECRET: &str = "0123456789abcdef0123456789abcdef";

    #[test]
    fn requests_are_one_line_in_the_form_the_helper_whitelists() {
        assert_eq!(Request::Status.encode(SECRET), format!("{SECRET} status\n"));
        assert_eq!(Request::Status.encode(SECRET).matches('\n').count(), 1);
        assert_eq!(
            Request::LightsReset.encode(SECRET),
            format!("{SECRET} lights-reset\n")
        );
        assert_eq!(Request::LightsReset.encode(SECRET).matches('\n').count(), 1);
    }

    #[test]
    fn a_new_secret_is_long_hex_without_spaces() {
        let s = new_secret();
        assert_eq!(s.len(), 64);
        assert!(s.chars().all(|c| c.is_ascii_hexdigit()));
        assert_ne!(s, new_secret());
    }

    #[test]
    fn status_reads_cpu_celsius_and_ignores_extra_fields() {
        let s = parse_status(r#"{"ok":true,"cpu_celsius":48.5,"board":"B850M"}"#).unwrap();
        assert!(s.ok);
        assert_eq!(s.cpu_celsius, Some(48.5));
        let missing = parse_status(r#"{"ok":true}"#).unwrap();
        assert_eq!(missing.cpu_celsius, None);
        let reset = parse_status(r#"{"ok":true,"reset":2}"#).unwrap();
        assert_eq!(reset.reset, Some(2));
    }

    #[test]
    fn a_refusal_or_garbage_from_the_helper_is_an_error_in_plain_words() {
        let e = parse_status(r#"{"ok":false,"error":"not allowed"}"#).unwrap_err();
        assert!(e.message().contains("not allowed"));
        assert!(matches!(parse_status("nope"), Err(HelperError::Failed(_))));
    }

    #[test]
    fn unknown_request_maps_to_helper_too_old() {
        let e = parse_status(r#"{"ok":false,"error":"unknown request"}"#).unwrap_err();
        assert_eq!(e, HelperError::HelperTooOld);
        assert_eq!(
            e.message(),
            "The Kynthos helper on this PC is older than Kynthos. Set it up again from Setup and health."
        );
    }

    #[test]
    fn the_install_script_is_elevated_safe_and_names_the_task() {
        let s = install_script(
            Path::new(r"C:\Software\Kynthos\fan-helper"),
            Path::new(r"C:\Users\A B\secret"),
            "O'Neil",
        );
        assert!(
            s.contains("ProgramFiles"),
            "copied somewhere only admins can write"
        );
        assert!(s.contains("-RunLevel Highest") && s.contains("-AtLogOn"));
        assert!(s.contains("'Kynthos fan helper'"));
        assert!(
            s.contains("'O''Neil'"),
            "quotes in the user name are escaped"
        );
        assert!(s.contains("--run --secret-file"));
        assert!(!s.contains("--allow-file"));
        assert!(!s.contains("duty") && !s.contains("pwm"));
    }
}
