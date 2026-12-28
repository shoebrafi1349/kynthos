//! "Away from home" runtime: state of Tailscale on this PC, install, and the sign in flow.
//! Sign in is driven with the Tailscale CLI; Kynthos only opens the sign in page and never sees
//! the account. Everything here runs on plain threads (blocking calls), never on the UI thread.

use crate::autoupdate::{Settings, SettingsStore};
use crate::history::HistoryStore;
use crate::sys::{CommandRunner, SystemRunner, UacElevator, data_dir, hidden_command};
use crate::tailscale::{
    self, HttpNet, InstallOutcome, Net, away_status_from, current_arch, find_auth_url,
    installed_version, is_safe_auth_url, parse_feed, read_status, sign_in_args, tailscale_exe_path,
};
use crate::types::{AwayStatus, HealthError};
use std::process::{Child, Stdio};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};
use tauri::Emitter;

static APP: OnceLock<tauri::AppHandle> = OnceLock::new();
static LATEST: Mutex<Option<String>> = Mutex::new(None);
static RUNTIME: Mutex<Runtime> = Mutex::new(Runtime {
    link_opened: false,
    child: None,
    generation: 0,
});

const SIGN_IN_POLL: Duration = Duration::from_secs(2);
const SIGN_IN_TIMEOUT: Duration = Duration::from_secs(10 * 60);
const LINK_WAIT_ATTEMPTS: u32 = 20;

struct Runtime {
    link_opened: bool,
    child: Option<Child>,
    /// Bumped on cancel and on every new sign in, so an older polling thread stops.
    generation: u64,
}

pub fn set_app(app: tauri::AppHandle) {
    let _ = APP.set(app);
}

fn lock() -> std::sync::MutexGuard<'static, Runtime> {
    RUNTIME.lock().unwrap_or_else(|e| e.into_inner())
}

fn emit_state(status: &AwayStatus) {
    if let Some(app) = APP.get() {
        let payload = serde_json::json!({ "state": status.state, "authUrl": status.auth_url });
        if let Err(e) = app.emit("away::state", payload) {
            tracing::warn!("could not emit away::state: {e}");
        }
    }
}

fn cached_latest() -> Option<String> {
    if let Some(v) = LATEST.lock().unwrap_or_else(|e| e.into_inner()).clone() {
        return Some(v);
    }
    let feed = HttpNet
        .get_text(tailscale::FEED_URL)
        .ok()
        .and_then(|t| parse_feed(&t).ok())?;
    *LATEST.lock().unwrap_or_else(|e| e.into_inner()) = Some(feed.version.clone());
    Some(feed.version)
}

/// Current state (blocking). `latest_version` is filled from the official feed when reachable.
pub fn status() -> AwayStatus {
    status_with(
        &SystemRunner,
        tailscale_exe_path().exists(),
        cached_latest(),
    )
}

pub fn status_with(
    runner: &dyn CommandRunner,
    exe_exists: bool,
    latest: Option<String>,
) -> AwayStatus {
    let installed = installed_version(runner, exe_exists);
    let ts = if installed.is_some() {
        read_status(runner)
    } else {
        None
    };
    let opened = lock().link_opened;
    away_status_from(installed, ts, latest, opened)
}

pub fn install() -> Result<(), HealthError> {
    let dir = data_dir().join("health").join("downloads");
    let installed = installed_version(&SystemRunner, tailscale_exe_path().exists());
    let outcome = tailscale::install_latest(
        &HttpNet,
        &UacElevator,
        &dir,
        current_arch(),
        installed.as_deref(),
    )?;
    let (title, detail) = match &outcome {
        InstallOutcome::Installed { version } => (
            "Installed Away from home".to_string(),
            format!("Tailscale {version}"),
        ),
        InstallOutcome::InstalledRestartNeeded { version } => (
            "Installed Away from home".to_string(),
            format!("Tailscale {version}. Windows asked for a restart."),
        ),
    };
    if let Err(e) = HistoryStore::default_store().add(&title, &detail, chrono::Utc::now()) {
        tracing::warn!("could not save health history: {e}");
    }
    emit_state(&status());
    Ok(())
}

/// Opens an https Tailscale sign in page in the default browser (never anything else).
pub fn open_url(url: &str) -> Result<(), HealthError> {
    if !is_safe_auth_url(url) {
        return Err(HealthError::new(
            "unsafeLink",
            "Kynthos would not open that link.",
        ));
    }
    hidden_command("rundll32.exe")
        .args(["url.dll,FileProtocolHandler", url])
        .spawn()
        .map(|_| ())
        .map_err(|e| {
            HealthError::new("cannotOpen", "Kynthos could not open your browser.")
                .with_details(e.to_string())
        })
}

/// True for a Windows Settings page address such as `ms-settings:network-wifi` (nothing else).
pub fn is_settings_uri(uri: &str) -> bool {
    uri.strip_prefix("ms-settings:").is_some_and(|page| {
        !page.is_empty()
            && page.len() <= 64
            && page
                .chars()
                .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-')
    })
}

/// Opens a Windows Settings page (only `ms-settings:` addresses are allowed).
pub fn open_settings_page(uri: &str) -> Result<(), HealthError> {
    if !is_settings_uri(uri) {
        return Err(HealthError::new(
            "unsafeLink",
            "Kynthos would not open that link.",
        ));
    }
    hidden_command("rundll32.exe")
        .args(["url.dll,FileProtocolHandler", uri])
        .spawn()
        .map(|_| ())
        .map_err(|e| {
            HealthError::new("cannotOpen", "Kynthos could not open Windows settings.")
                .with_details(e.to_string())
        })
}

fn kill_child() {
    if let Some(mut child) = lock().child.take() {
        let _ = child.kill();
        let _ = child.wait();
    }
}

pub fn start_sign_in() -> Result<AwayStatus, HealthError> {
    let exe = tailscale_exe_path();
    if !exe.exists() {
        return Err(HealthError::new(
            "notInstalled",
            "Away from home is not installed yet.",
        ));
    }
    let runner = SystemRunner;
    let current = read_status(&runner);
    if matches!(&current, Some(s) if s.backend == tailscale::Backend::Running) {
        return Ok(status());
    }
    let have_link = current
        .as_ref()
        .and_then(|s| s.auth_url.clone())
        .filter(|u| is_safe_auth_url(u));
    let url = match have_link {
        Some(url) => url,
        None => {
            kill_child();
            let child = hidden_command(&exe.to_string_lossy())
                .args(sign_in_args())
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .map_err(|e| {
                    HealthError::new("cannotStart", "Kynthos could not start Tailscale.")
                        .with_details(e.to_string())
                })?;
            lock().child = Some(child);
            find_auth_url(&runner, LINK_WAIT_ATTEMPTS, &|| {
                std::thread::sleep(Duration::from_secs(1))
            })
            .ok_or_else(|| {
                HealthError::new(
                    "noSignInLink",
                    "Tailscale did not show a sign in page. Try again in a moment.",
                )
            })?
        }
    };
    open_url(&url)?;
    let generation = {
        let mut rt = lock();
        rt.link_opened = true;
        rt.generation += 1;
        rt.generation
    };
    spawn_poller(generation);
    let status = status();
    emit_state(&status);
    Ok(status)
}

fn spawn_poller(generation: u64) {
    std::thread::spawn(move || {
        let started = Instant::now();
        let mut last = String::new();
        while started.elapsed() < SIGN_IN_TIMEOUT {
            std::thread::sleep(SIGN_IN_POLL);
            if lock().generation != generation {
                return;
            }
            let now = status();
            if now.state != last {
                last = now.state.clone();
                emit_state(&now);
            }
            if now.state == "running" {
                finish_sign_in(generation);
                return;
            }
        }
        let mut rt = lock();
        if rt.generation == generation {
            rt.link_opened = false;
        }
    });
}

fn finish_sign_in(generation: u64) {
    {
        let mut rt = lock();
        if rt.generation != generation {
            return;
        }
        rt.link_opened = false;
    }
    kill_child();
    if let Err(e) = HistoryStore::default_store().add(
        "Connected Away from home",
        "Signed in to Tailscale",
        chrono::Utc::now(),
    ) {
        tracing::warn!("could not save health history: {e}");
    }
}

pub fn open_sign_in_again() -> Result<(), HealthError> {
    let status = read_status(&SystemRunner);
    match status.and_then(|s| s.auth_url) {
        Some(url) => open_url(&url),
        None => Err(HealthError::new(
            "noSignInLink",
            "There is no sign in page waiting. Start again.",
        )),
    }
}

pub fn cancel() {
    {
        let mut rt = lock();
        rt.generation += 1;
        rt.link_opened = false;
    }
    kill_child();
    emit_state(&status());
}

pub fn skip() -> Result<(), HealthError> {
    SettingsStore::default_store()
        .update(|s| Settings {
            away_skipped: true,
            ..s
        })
        .map_err(HealthError::internal)?;
    cancel();
    Ok(())
}

pub fn skipped() -> bool {
    SettingsStore::default_store().load().away_skipped
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::sys::fakes::FakeRunner;

    #[test]
    fn status_of_a_pc_without_tailscale() {
        let runner = FakeRunner::new(vec![]);
        let s = status_with(&runner, false, Some("1.104.1".into()));
        assert_eq!(s.state, "notInstalled");
        assert_eq!(s.latest_version.as_deref(), Some("1.104.1"));
        assert!(
            runner.calls.lock().unwrap().is_empty(),
            "nothing is run when it is not installed"
        );
    }

    #[test]
    fn status_of_a_running_tailscale() {
        let json = std::fs::read_to_string(format!(
            "{}/tests/fixtures/running.json",
            env!("CARGO_MANIFEST_DIR")
        ))
        .unwrap();
        let runner = FakeRunner::new(vec![FakeRunner::ok("1.102.2\n"), FakeRunner::ok(&json)]);
        let s = status_with(&runner, true, None);
        assert_eq!(s.state, "running");
        assert_eq!(s.installed_version.as_deref(), Some("1.102.2"));
        assert_eq!(s.ips.unwrap().len(), 2);
    }

    #[test]
    fn only_settings_page_addresses_are_allowed() {
        assert!(is_settings_uri("ms-settings:network-wifi"));
        assert!(!is_settings_uri("ms-settings:"));
        assert!(!is_settings_uri("https://example.com"));
        assert!(!is_settings_uri("ms-settings:network-wifi&calc.exe"));
        assert!(!is_settings_uri("file:///C:/Windows/notepad.exe"));
        assert!(open_settings_page("calc.exe").is_err());
    }

    #[test]
    fn open_url_refuses_other_links() {
        assert_eq!(
            open_url("https://evil.example.com/a").unwrap_err().code,
            "unsafeLink"
        );
        assert_eq!(open_url("calc.exe").unwrap_err().code, "unsafeLink");
    }
}
