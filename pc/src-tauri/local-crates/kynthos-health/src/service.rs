//! Glue between the pure parts and the real PC: collects a report, runs "Fix it for me",
//! reinstalls, and the background auto update check. All blocking; callers use threads.

use crate::autoupdate::{Decision, Settings, SettingsStore, UpdateResult, decide, run_update};
use crate::away;
use crate::engine::{self, firewall_snapshot};
use crate::history::HistoryStore;
use crate::repair::{
    EngineInstaller, FixEnv, PinRecovery, SetupInstaller, StepResult, history_title, new_run,
    phone_reach_result, recover_pin, reinstall_result, repair_firewall_rules, restart_service,
    run_fix,
};
use crate::report::{ReportInputs, build_report, has_fixable_problem};
use crate::sys::{CommandRunner, Elevator, SystemRunner, UacElevator};
use crate::types::{FixRun, HealthError, HealthReport};
use kynthos_setup::pins::ENGINE_PIN;
use std::sync::Mutex;
use std::time::{Duration, Instant};
use tauri::Emitter;

const REPORT_CACHE: Duration = Duration::from_secs(20);
const SERVICE_POLL_ATTEMPTS: u32 = 20;
const AUTO_UPDATE_FIRST_DELAY: Duration = Duration::from_secs(5 * 60);
const AUTO_UPDATE_EVERY: Duration = Duration::from_secs(6 * 60 * 60);
const PHONE_API_ADDR: &str = "127.0.0.1:47110";

static APP: std::sync::OnceLock<tauri::AppHandle> = std::sync::OnceLock::new();
static LAST: Mutex<Option<(Instant, HealthReport)>> = Mutex::new(None);

pub fn set_app(app: tauri::AppHandle) {
    let _ = APP.set(app);
}

fn emit(event: &str, payload: serde_json::Value) {
    if let Some(app) = APP.get()
        && let Err(e) = app.emit(event, payload)
    {
        tracing::warn!("could not emit {event}: {e}");
    }
}

fn installer() -> Box<dyn EngineInstaller> {
    Box::new(SetupInstaller)
}

/// True when the setup record says Kynthos installed the streaming engine itself.
fn engine_installed_by_kynthos() -> bool {
    kynthos_setup::runtime().is_some_and(|rt| rt.persisted().engine.installed_at.is_some())
}

/// The health settings as they apply to this PC (automatic updates are off for an engine Kynthos
/// did not install, unless somebody turned them on).
fn effective_settings() -> Settings {
    SettingsStore::default_store().load_effective(engine_installed_by_kynthos())
}

/// Whether streaming host automatic updates are currently on for this PC.
pub fn auto_update_enabled() -> bool {
    effective_settings().auto_update
}

pub fn collect_inputs(
    runner: &dyn CommandRunner,
    away_status: &crate::types::AwayStatus,
) -> ReportInputs {
    let engine_exe = engine::host_exe();
    let kynthos_exe = std::env::current_exe().ok();
    let lan = engine::lan_enabled();
    let settings = effective_settings();
    ReportInputs {
        engine: engine::engine_snapshot(runner),
        paired_devices: engine::paired_device_count(),
        away_state: away_status.state.clone(),
        away_skipped: settings.away_skipped,
        firewall: firewall_snapshot(runner, &engine_exe, kynthos_exe.as_deref()),
        lan_enabled: lan,
        network_is_public: engine::network_is_public(runner),
        tested_latest: ENGINE_PIN.version.to_string(),
        auto_update: settings.auto_update,
        now: chrono::Utc::now(),
    }
}

/// A fresh report (blocking, a few seconds). Emits `health::changed` when the overall state moves.
pub fn check_now() -> HealthReport {
    let runner = SystemRunner;
    let away_status = away::status();
    let report = build_report(&collect_inputs(&runner, &away_status));
    let previous = LAST
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .replace((Instant::now(), report.clone()));
    if previous.map(|(_, r)| r.overall) != Some(report.overall.clone()) {
        emit(
            "health::changed",
            serde_json::json!({ "overall": report.overall }),
        );
    }
    report
}

/// The last report if it is only seconds old, else a fresh one.
pub fn status() -> HealthReport {
    if let Some((at, report)) = LAST.lock().unwrap_or_else(|e| e.into_inner()).as_ref()
        && at.elapsed() < REPORT_CACHE
    {
        return report.clone();
    }
    check_now()
}

/// The "Copy details" text, with every private value (sign-in links, tailnet names, e-mail
/// addresses, other devices' addresses, tokens) removed.
pub fn support_details() -> String {
    let report = check_now();
    let fixes = HistoryStore::default_store().recent();
    render_support_details(&report, &fixes)
}

fn render_support_details(report: &HealthReport, fixes: &[crate::types::RecentFix]) -> String {
    kynthos_setup::redact::redact(&plain_support_details(report, fixes), &[])
}

fn plain_support_details(report: &HealthReport, fixes: &[crate::types::RecentFix]) -> String {
    let mut out = String::from("Kynthos health details\n");
    out.push_str(&format!("Checked: {}\n", report.last_checked_at));
    out.push_str(&format!("Overall: {}\n", report.overall));
    out.push_str(&format!(
        "Engine version: {} (tested: {})\n",
        report.engine_version.as_deref().unwrap_or("not found"),
        report.tested_latest.as_deref().unwrap_or("unknown")
    ));
    out.push_str(&format!(
        "Automatic updates: {}\n\n",
        if report.auto_update { "on" } else { "off" }
    ));
    for item in &report.items {
        out.push_str(&format!(
            "[{}] {}: {} - {}\n",
            item.status, item.id, item.title, item.detail
        ));
    }
    if !fixes.is_empty() {
        out.push_str("\nRecent fixes\n");
        for f in fixes.iter().take(10) {
            out.push_str(&format!("{} - {} ({})\n", f.at, f.title, f.detail));
        }
    }
    out
}

fn record(title: &str, detail: &str) {
    if let Err(e) = HistoryStore::default_store().add(title, detail, chrono::Utc::now()) {
        tracing::warn!("could not save health history: {e}");
    }
}

pub fn set_auto_update(enabled: bool) -> Result<(), HealthError> {
    SettingsStore::default_store()
        .update(|s| Settings {
            auto_update: enabled,
            ..s
        })
        .map_err(HealthError::internal)?;
    Ok(())
}

pub fn reinstall_engine() -> Result<(), HealthError> {
    installer().install(ENGINE_PIN.version)?;
    record(
        "Reinstalled the streaming engine",
        &format!("Version {}", ENGINE_PIN.version),
    );
    check_now();
    Ok(())
}

struct RealFixEnv {
    runner: SystemRunner,
    elevator: UacElevator,
    installer: Box<dyn EngineInstaller>,
}

/// The real pin and web probe for `recover_pin`.
struct RealPinRecovery;

impl PinRecovery for RealPinRecovery {
    fn pin_mismatch(&self) -> bool {
        engine::web_probe() == engine::WebProbe::PinMismatch
    }

    fn clear_pin(&self) {
        kynthos_apollo::host_pin::clear_pin();
    }
}

impl FixEnv for RealFixEnv {
    fn restart_engine(&self) -> StepResult {
        // A changed certificate is cheaper to fix than a restart or a reinstall: trust the new one first.
        if let Some(done) = recover_pin(&RealPinRecovery) {
            return done;
        }
        restart_service(
            &self.runner,
            &self.elevator as &dyn Elevator,
            SERVICE_POLL_ATTEMPTS,
            &|| std::thread::sleep(Duration::from_secs(1)),
        )
    }

    fn check_firewall(&self) -> StepResult {
        // Elevated steps use the path the Windows service is registered with, not the override file.
        let Some(exe) = engine::trusted_engine_exe() else {
            return StepResult::failed(
                "Kynthos could not find where the streaming engine is installed.",
            );
        };
        // The Kynthos rules (phone and TV API) are repaired too when LAN mode is on and they are bad.
        let kynthos_exe = std::env::current_exe().ok();
        let kynthos_rules_bad = engine::lan_enabled()
            && firewall_snapshot(&self.runner, &exe, kynthos_exe.as_deref()).kynthos_rule
                == Some(false);
        let kynthos = kynthos_exe.filter(|_| kynthos_rules_bad);
        repair_firewall_rules(&self.runner, &self.elevator, &exe, kynthos.as_deref())
    }

    fn check_phone_reach(&self) -> StepResult {
        let reachable = PHONE_API_ADDR
            .parse()
            .map(|addr| std::net::TcpStream::connect_timeout(&addr, Duration::from_secs(2)).is_ok())
            .unwrap_or(false);
        phone_reach_result(reachable)
    }

    fn reinstall_engine(&self) -> StepResult {
        reinstall_result(self.installer.as_ref(), ENGINE_PIN.version)
    }

    fn needs_fix(&self) -> bool {
        has_fixable_problem(&check_now().items)
    }
}

/// Starts a repair run in the background; progress arrives as `health::fixProgress`.
pub fn start_fix() -> FixRun {
    let run = new_run(uuid::Uuid::new_v4().to_string());
    let initial = run.clone();
    std::thread::spawn(move || {
        let mut run = run;
        let env = RealFixEnv {
            runner: SystemRunner,
            elevator: UacElevator,
            installer: installer(),
        };
        let run_id = run.id.clone();
        let outcome = run_fix(&env, &mut run, &mut |step| {
            emit(
                "health::fixProgress",
                serde_json::json!({ "runId": run_id, "stepId": step.id, "status": step.status, "message": step.message }),
            );
        });
        if let Some(step) = outcome.fixed_by {
            let detail = run
                .steps
                .iter()
                .find(|s| s.id == step)
                .map(|s| s.message.clone())
                .unwrap_or_default();
            record(history_title(&step), &detail);
        }
        check_now();
    });
    initial
}

// ---------------------------------------------------------------------------------------------
// Auto update loop
// ---------------------------------------------------------------------------------------------

async fn someone_is_playing() -> bool {
    let Ok((user, pass)) = kynthos_apollo::credentials::apollo_login() else {
        return true;
    };
    let Ok(client) = kynthos_apollo::client::ApolloClient::new(user, pass) else {
        return true;
    };
    // If we cannot tell, assume someone is playing and try again later.
    client
        .connected_clients()
        .await
        .map(|c| !c.is_empty())
        .unwrap_or(true)
}

async fn auto_update_once() {
    // Never on its own for an engine Kynthos did not install (no installer to go back to).
    if !engine_installed_by_kynthos() {
        return;
    }
    let settings = effective_settings();
    let installed = tauri::async_runtime::spawn_blocking(|| {
        engine::installed_version(&SystemRunner, &engine::host_exe())
    })
    .await
    .ok()
    .flatten();
    let probe = decide(
        installed.as_deref(),
        ENGINE_PIN.version,
        settings.auto_update,
        false,
        settings.update_failed_for.as_deref(),
    );
    let Decision::Update { from, to } = probe else {
        return;
    };
    let busy = someone_is_playing().await;
    let decision = decide(
        Some(&from),
        &to,
        settings.auto_update,
        busy,
        settings.update_failed_for.as_deref(),
    );
    let Decision::Update { from, to } = decision else {
        tracing::info!("engine update postponed: someone is playing");
        return;
    };
    // Going back is only possible to a version Kynthos is allowed to install (its own pin list).
    let can_roll_back = kynthos_setup::runtime().is_some_and(|rt| rt.can_install_version(&from));
    let result = tauri::async_runtime::spawn_blocking(move || {
        let result = run_update(installer().as_ref(), &from, &to, can_roll_back, &|| {
            check_now().overall != "broken"
        });
        (from, to, result)
    })
    .await;
    let Ok((from, to, result)) = result else {
        return;
    };
    match result {
        UpdateResult::Updated => record("Updated the streaming engine", &format!("{from} to {to}")),
        UpdateResult::RolledBack { reason } => {
            record(
                "Update failed, kept the old engine",
                &format!("{to} did not work ({reason}). Back on {from}."),
            );
            remember_failure(&to);
        }
        UpdateResult::Failed { reason } => {
            record("Engine update failed", &reason);
            remember_failure(&to);
        }
        UpdateResult::Unavailable => {
            tracing::info!("engine update skipped: installer not available in this build")
        }
    }
}

fn remember_failure(version: &str) {
    let version = version.to_string();
    if let Err(e) = SettingsStore::default_store().update(|s| Settings {
        update_failed_for: Some(version),
        ..s
    }) {
        tracing::warn!("could not remember the failed update: {e}");
    }
}

/// Where the setup keeps the installer of an engine version (so a failed update can go back).
pub fn engine_installer_dir(version: &str) -> std::path::PathBuf {
    use kynthos_setup::dirs::{Dirs, Mode};
    Dirs::from_env(Mode::from_env()).engine_dir(version)
}

pub fn start_background(app: tauri::AppHandle) {
    set_app(app.clone());
    away::set_app(app);
    tauri::async_runtime::spawn(async {
        tokio_sleep(AUTO_UPDATE_FIRST_DELAY).await;
        loop {
            auto_update_once().await;
            tokio_sleep(AUTO_UPDATE_EVERY).await;
        }
    });
}

async fn tokio_sleep(d: Duration) {
    tokio::time::sleep(d).await;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn support_details_hide_signin_links_names_emails_and_addresses() {
        use crate::types::{HealthItem, RecentFix};
        let report = HealthReport {
            overall: "attention".into(),
            items: vec![HealthItem {
                id: "away".into(),
                status: "warn".into(),
                title: "Away".into(),
                detail: "Sign in at https://login.tailscale.com/a/abc123def as me@example.com \
                         (pc.tailnet.ts.net, fd7a:115c:a1e0::1234, 192.168.1.44)"
                    .into(),
                fixable: false,
                help_action: None,
            }],
            engine_version: Some("2.0.0".into()),
            tested_latest: None,
            last_checked_at: "2026-10-14 10:00 IST".into(),
            auto_update: true,
        };
        let fixes = vec![RecentFix {
            id: "x".into(),
            title: "Restarted".into(),
            detail: "token: deadbeef01".into(),
            at: "t".into(),
        }];
        let text = render_support_details(&report, &fixes);
        for secret in [
            "abc123def",
            "me@example.com",
            "ts.net",
            "fd7a",
            "192.168.1.44",
            "deadbeef01",
        ] {
            assert!(!text.contains(secret), "{secret} leaked in {text}");
        }
        assert!(text.contains("Engine version: 2.0.0"));
    }

    #[test]
    fn the_installer_folder_is_per_version() {
        let dir = engine_installer_dir("2.0.0");
        assert!(dir.ends_with(std::path::Path::new("engine").join("2.0.0")));
        assert_ne!(dir, engine_installer_dir("1.9.0"));
    }
}
