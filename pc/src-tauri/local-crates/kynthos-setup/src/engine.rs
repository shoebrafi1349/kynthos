//! The setup engine: owns the persisted state, runs the check and the install
//! pipeline against a `SetupBackend`, and reports through `Events`.

use crate::backend::SetupBackend;
use crate::check::{self, needs_attention};
use crate::commands::{CheckReport, SetupError, SetupFailure, SetupStatus, SetupStep};
use crate::dirs::Dirs;
use crate::download::{self, DownloadError};
use crate::elevate::ExitOutcome;
use crate::errors::{FailCode, Failure};
use crate::persist::{PersistStore, Persisted, now_ist};
use crate::pins::ENGINE_RELEASE_PAGE;
use crate::redact::redact;
use crate::state::{ROWS, SetupState, Trigger, active_row, row_index, rows_done, transition};
use crate::{defaults, first_login};
use kynthos_apollo::client::ApolloClient;
use serde::Serialize;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

mod reinstall;
pub use reinstall::ReinstallError;

const SUPPORT_LOG_LINES: usize = 80;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ProgressEvent {
    /// Stable: `download`, `install`, `login`, `configure`.
    pub step_id: String,
    /// Plain-words name of the step.
    pub label: String,
    pub status: String,
    pub percent: Option<f64>,
    pub bytes_done: Option<u64>,
    pub bytes_total: Option<u64>,
    pub eta_seconds: Option<u64>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct StateEvent {
    pub state: String,
    pub step: u32,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FailedEvent {
    pub step: String,
    pub code: String,
    pub message: String,
    pub can_retry: bool,
}

/// Where progress goes: the Tauri window in the app, a collector in tests.
pub trait Events: Send + Sync {
    fn progress(&self, ev: ProgressEvent);
    fn state(&self, ev: StateEvent);
    fn failed(&self, ev: FailedEvent);
}

pub struct NullEvents;

impl Events for NullEvents {
    fn progress(&self, _: ProgressEvent) {}
    fn state(&self, _: StateEvent) {}
    fn failed(&self, _: FailedEvent) {}
}

pub struct TauriEvents(pub tauri::AppHandle);

impl Events for TauriEvents {
    fn progress(&self, ev: ProgressEvent) {
        use tauri::Emitter;
        if let Err(e) = self.0.emit("setup::progress", ev) {
            tracing::warn!("could not send setup::progress: {e}");
        }
    }
    fn state(&self, ev: StateEvent) {
        use tauri::Emitter;
        if let Err(e) = self.0.emit("setup::state", ev) {
            tracing::warn!("could not send setup::state: {e}");
        }
    }
    fn failed(&self, ev: FailedEvent) {
        use tauri::Emitter;
        if let Err(e) = self.0.emit("setup::failed", ev) {
            tracing::warn!("could not send setup::failed: {e}");
        }
    }
}

#[derive(Debug, Clone, Copy)]
pub struct EngineConfig {
    /// How long to wait for the host to answer after the install.
    pub host_wait: Duration,
    pub host_poll: Duration,
    /// The whole PC check gives up after this long (a hung system query).
    pub probe_timeout: Duration,
    /// Looking for an existing install again when only one of its two signs was seen.
    pub detect_tries: u32,
    pub detect_retry: Duration,
}

impl EngineConfig {
    pub fn real() -> Self {
        Self {
            host_wait: Duration::from_secs(120),
            host_poll: Duration::from_secs(1),
            probe_timeout: Duration::from_secs(20),
            detect_tries: 4,
            detect_retry: Duration::from_secs(3),
        }
    }

    pub fn fast() -> Self {
        Self {
            host_wait: Duration::from_secs(5),
            host_poll: Duration::from_millis(20),
            probe_timeout: Duration::from_secs(2),
            detect_tries: 3,
            detect_retry: Duration::from_millis(10),
        }
    }
}

struct Inner {
    p: Persisted,
    percent: Option<f64>,
}

pub struct SetupEngine<B: SetupBackend> {
    backend: B,
    store: PersistStore,
    events: Arc<dyn Events>,
    inner: Mutex<Inner>,
    cancel: AtomicBool,
    running: AtomicBool,
    use_own_engine: AtomicBool,
    cfg: EngineConfig,
    /// Set once the look for an existing install is over (found or not).
    detected: tokio::sync::OnceCell<bool>,
}

struct RunGuard<'a>(&'a AtomicBool);

impl Drop for RunGuard<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::SeqCst);
    }
}

fn dl_failure(e: DownloadError) -> Failure {
    match e {
        DownloadError::Cancelled => Failure::new("download", FailCode::Cancelled),
        DownloadError::Mismatch => Failure::new("download", FailCode::HashMismatch),
        other => Failure::with("download", FailCode::DownloadFailed, other),
    }
}

fn row_label(id: &str) -> String {
    ROWS.iter()
        .find(|r| r.id == id)
        .map(|r| r.label.to_string())
        .unwrap_or_default()
}

fn valid_drive(drive: &str) -> bool {
    let b = drive.as_bytes();
    b.len() == 2 && b[0].is_ascii_alphabetic() && b[1] == b':'
}

impl<B: SetupBackend> SetupEngine<B> {
    pub fn new(backend: B, dirs: &Dirs, events: Arc<dyn Events>, cfg: EngineConfig) -> Self {
        let store = PersistStore::new(dirs.state_file());
        let mut p = store.load();
        let resumed = p.state.resume();
        if resumed != p.state {
            p.state = resumed;
            if let Some(step) = resumed.step_index() {
                p.step = step;
            }
            p.updated_at = now_ist();
            if let Err(e) = store.save(&p) {
                tracing::warn!("could not save the resumed setup state: {e}");
            }
        }
        Self {
            backend,
            store,
            events,
            inner: Mutex::new(Inner { p, percent: None }),
            cancel: AtomicBool::new(false),
            running: AtomicBool::new(false),
            use_own_engine: AtomicBool::new(false),
            cfg,
            detected: tokio::sync::OnceCell::new(),
        }
    }

    pub fn backend(&self) -> &B {
        &self.backend
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, Inner> {
        self.inner.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn state(&self) -> SetupState {
        self.lock().p.state
    }

    pub fn persisted(&self) -> Persisted {
        self.lock().p.clone()
    }

    pub fn is_running(&self) -> bool {
        self.running.load(Ordering::SeqCst)
    }

    /// Records that the person chose Kynthos's own streaming engine for this setup run.
    pub fn use_own_engine(&self) {
        self.use_own_engine.store(true, Ordering::SeqCst);
        self.log("info", "user chose to use Kynthos streaming engine");
    }

    /// True when the person has chosen to replace another streaming app for this setup run.
    pub fn has_chosen_own_engine(&self) -> bool {
        self.use_own_engine.load(Ordering::SeqCst)
    }

    /// Refuses to start installing when another streaming app is installed without the user
    /// choosing Kynthos's own engine.
    pub async fn ensure_ready_to_start(&self) -> Result<(), SetupError> {
        if !self.backend.engine_installed().await
            && self.backend.other_host_installed().await
            && !self.use_own_engine.load(Ordering::SeqCst)
        {
            return Err(SetupError::from_code(FailCode::OtherHostNeedsChoice, None));
        }
        Ok(())
    }

    /// One line in `setup.log`, redacted. Never gets a secret.
    fn log(&self, level: &str, msg: &str) {
        let clean = redact(msg, &[]);
        match level {
            "warn" => tracing::warn!("setup: {clean}"),
            _ => tracing::info!("setup: {clean}"),
        }
        let path = self.backend.dirs().log_file();
        if let Some(dir) = path.parent() {
            let _ = std::fs::create_dir_all(dir);
        }
        use std::io::Write;
        if let Ok(mut f) = std::fs::OpenOptions::new()
            .create(true)
            .append(true)
            .open(&path)
        {
            let _ = writeln!(f, "{} {level} {clean}", now_ist());
        }
    }

    fn save(&self, p: &Persisted) {
        if let Err(e) = self.store.save(p) {
            self.log("warn", &format!("could not save the setup state: {e}"));
        }
    }

    /// Applies a trigger, persists the new state and tells the window.
    pub fn fire(&self, t: Trigger) -> Result<SetupState, SetupError> {
        let (next, step) = {
            let mut inner = self.lock();
            let next = transition(inner.p.state, t).map_err(|e| {
                self.log("warn", &format!("refused: {e}"));
                SetupError::not_ready()
            })?;
            inner.p.state = next;
            if let Some(s) = next.step_index() {
                inner.p.step = s;
            }
            if inner.p.started_at.is_none() && next != SetupState::NotStarted {
                inner.p.started_at = Some(now_ist());
            }
            if next != SetupState::Failed {
                inner.p.last_failure = None;
            }
            inner.p.updated_at = now_ist();
            self.save(&inner.p);
            (next, inner.p.step)
        };
        self.log("info", &format!("state {}", next.as_str()));
        self.events.state(StateEvent {
            state: next.as_str().to_string(),
            step,
        });
        Ok(next)
    }

    fn advance(&self, t: Trigger, step: &'static str) -> Result<(), Failure> {
        self.fire(t)
            .map(|_| ())
            .map_err(|e| Failure::with(step, FailCode::NotReady, e.details.unwrap_or_default()))
    }

    fn edit(&self, f: impl FnOnce(&mut Persisted)) {
        let mut inner = self.lock();
        f(&mut inner.p);
        inner.p.updated_at = now_ist();
        self.save(&inner.p);
    }

    fn row(&self, id: &str, status: &str, percent: Option<f64>) {
        self.events.progress(ProgressEvent {
            step_id: id.into(),
            label: row_label(id),
            status: status.into(),
            percent,
            bytes_done: None,
            bytes_total: None,
            eta_seconds: None,
        });
    }

    // ----- status -----

    pub fn status(&self) -> SetupStatus {
        let inner = self.lock();
        let p = &inner.p;
        let state = p.state;
        let failed_idx = (state == SetupState::Failed)
            .then(|| p.last_failure.as_ref().and_then(|f| row_index(&f.step)))
            .flatten();
        let steps = ROWS
            .iter()
            .enumerate()
            .map(|(i, row)| {
                let mut status = if state == SetupState::Failed {
                    match failed_idx {
                        Some(f) if i < f => "done",
                        Some(f) if i == f => "failed",
                        _ => "todo",
                    }
                } else if let Some(a) = active_row(state) {
                    match i.cmp(&a) {
                        std::cmp::Ordering::Less => "done",
                        std::cmp::Ordering::Equal => "active",
                        std::cmp::Ordering::Greater => "todo",
                    }
                } else if i < rows_done(state) {
                    "done"
                } else {
                    "todo"
                };
                if p.install_skipped && i < 2 && (status == "done" || status == "active") {
                    status = "skipped";
                }
                let percent = (status == "active" && i == 0)
                    .then_some(inner.percent)
                    .flatten();
                SetupStep {
                    id: row.id.to_string(),
                    label: row.label.to_string(),
                    status: status.to_string(),
                    percent,
                }
            })
            .collect();
        let failure = p
            .last_failure
            .as_ref()
            .filter(|_| state == SetupState::Failed)
            .map(|f| {
                let code = FailCode::from_code(&f.code);
                SetupFailure {
                    code: f.code.clone(),
                    message: f.message.clone(),
                    can_retry: code.is_none_or(FailCode::can_retry),
                    help_action: code.and_then(FailCode::help_action).map(str::to_string),
                }
            });
        SetupStatus {
            state: state.as_str().to_string(),
            step: p.step,
            steps,
            failure,
            existing_install: p.reason.as_deref() == Some("existing"),
            mode: self.backend.mode().as_str().to_string(),
        }
    }

    // ----- check -----

    pub async fn run_check(&self, drive: Option<String>) -> Result<CheckReport, SetupError> {
        if self.state() == SetupState::NotStarted {
            self.fire(Trigger::Begin)?;
        }
        let drive = match drive {
            Some(d) if !valid_drive(&d) => {
                return Err(SetupError {
                    code: "invalidDrive".into(),
                    message: "That is not a drive letter. Choose a drive such as D:.".into(),
                    details: None,
                });
            }
            Some(d) => {
                let d = d.to_ascii_uppercase();
                // The chosen drive must reach the real install: games go to <drive>\Games.
                self.backend.set_games_drive(&d).map_err(|e| {
                    SetupError::from_code(FailCode::Internal, Some(format!("games folder: {e}")))
                })?;
                self.edit(|p| p.drive = Some(d.clone()));
                d
            }
            None => self
                .lock()
                .p
                .drive
                .clone()
                .unwrap_or_else(crate::sys::system_drive),
        };
        self.fire(Trigger::RunCheck)?;
        let Ok(mut inputs) =
            tokio::time::timeout(self.cfg.probe_timeout, self.backend.probe(&drive)).await
        else {
            // A system query hung: back to the start screen instead of a check that never ends.
            self.log("warn", "the PC check took too long and was stopped");
            self.fire(Trigger::CheckAborted)?;
            return Err(SetupError::from_code(
                FailCode::Internal,
                Some("The check of this PC took too long. Try again.".into()),
            ));
        };
        inputs.use_own_engine = self.use_own_engine.load(Ordering::SeqCst);
        let report = check::build_report(&inputs);
        self.edit(|p| {
            p.tailscale.installed = inputs.tailscale_installed;
            if p.tailscale.state.is_empty() {
                p.tailscale.state = if inputs.tailscale_installed {
                    "installed".into()
                } else {
                    "notInstalled".into()
                };
            }
        });
        self.fire(Trigger::CheckFinished)?;
        self.fire(Trigger::Classified {
            needs_attention: needs_attention(&report),
        })?;
        Ok(report)
    }

    // ----- pipeline -----

    pub fn request_cancel(&self) {
        self.cancel.store(true, Ordering::SeqCst);
    }

    fn check_cancel(&self, step: &'static str) -> Result<(), Failure> {
        if self.cancel.load(Ordering::SeqCst) {
            Err(Failure::new(step, FailCode::Cancelled))
        } else {
            Ok(())
        }
    }

    /// Runs the install pipeline from where the state is. Failures end in the
    /// `failed` state (or back at `readyToInstall` after a cancel); the return
    /// value is an error only when the pipeline could not start.
    pub async fn run_pipeline(&self) -> Result<(), SetupError> {
        if self.running.swap(true, Ordering::SeqCst) {
            return Err(SetupError::not_ready());
        }
        let _guard = RunGuard(&self.running);
        self.cancel.store(false, Ordering::SeqCst);
        if !matches!(
            self.state(),
            SetupState::ReadyToInstall
                | SetupState::NeedsAttention
                | SetupState::RestartNeeded
                | SetupState::WaitingForHost
        ) {
            return Err(SetupError::not_ready());
        }
        if self.state() != SetupState::WaitingForHost {
            self.ensure_ready_to_start().await?;
        }
        if let Err(f) = self.run_stages().await {
            self.finish_with(f);
        }
        Ok(())
    }

    fn finish_with(&self, f: Failure) {
        if f.code == FailCode::Cancelled {
            self.log("info", "setup stopped by the user");
            if self.fire(Trigger::Cancel).is_err() {
                self.log("warn", "stop requested but nothing was running");
            }
            return;
        }
        self.log(
            "warn",
            &format!(
                "failed at {}: {} {}",
                f.step,
                f.code.code(),
                f.details.clone().unwrap_or_default()
            ),
        );
        let step = {
            let mut inner = self.lock();
            if transition(inner.p.state, Trigger::Fail).is_err() {
                return;
            }
            inner.p.state = SetupState::Failed;
            inner.p.last_failure = Some(f.record());
            inner.p.updated_at = now_ist();
            self.save(&inner.p);
            inner.p.step
        };
        self.events.state(StateEvent {
            state: SetupState::Failed.as_str().into(),
            step,
        });
        self.row(f.step, "failed", None);
        self.events.failed(FailedEvent {
            step: f.step.to_string(),
            code: f.code.code().to_string(),
            message: f.code.message().to_string(),
            can_retry: f.code.can_retry(),
        });
    }

    async fn run_stages(&self) -> Result<(), Failure> {
        let mut state = self.state();
        if matches!(
            state,
            SetupState::ReadyToInstall | SetupState::NeedsAttention | SetupState::RestartNeeded
        ) {
            self.advance(Trigger::Start, "download")?;
            state = self.state();
        }
        if state == SetupState::Downloading {
            if self.backend.engine_installed().await {
                self.edit(|p| p.install_skipped = true);
                self.row("download", "skipped", None);
                self.row("install", "skipped", None);
                self.advance(Trigger::EngineAlreadyThere, "download")?;
            } else {
                self.stage_download_and_install().await?;
                if self.state() == SetupState::RestartNeeded {
                    return Ok(());
                }
            }
            state = self.state();
        }
        self.check_cancel("login")?;
        if state == SetupState::WaitingForHost {
            self.row("login", "active", None);
            // Skipped installs (engine already there, or installed by hand) still get the
            // firewall rule, the service start type and the service rights.
            self.apply_extras_if_skipped().await;
            self.stage_wait_for_host().await?;
            self.advance(Trigger::HostUp, "login")?;
            state = self.state();
        }
        if state == SetupState::CreatingLogin {
            first_login::ensure_login(&self.backend).await?;
            self.edit(|p| p.host_login_saved = true);
            self.row("login", "done", None);
            self.advance(Trigger::LoginReady, "login")?;
            state = self.state();
        }
        self.check_cancel("configure")?;
        if state == SetupState::Configuring {
            self.row("configure", "active", None);
            self.stage_defaults().await;
            self.advance(Trigger::Configured, "configure")?;
            state = self.state();
        }
        if state == SetupState::VerifyingHost {
            self.stage_verify_host().await;
            self.row("configure", "done", None);
            self.advance(Trigger::HostVerified, "configure")?;
        }
        Ok(())
    }

    async fn stage_download_and_install(&self) -> Result<(), Failure> {
        let spec = self.backend.spec();
        let dir = self.backend.dirs().engine_dir(&spec.version);
        self.row("download", "active", Some(0.0));
        let started = Instant::now();
        let mut last_pct = -1.0f64;
        let path = download::download_verified(&spec, &dir, &self.cancel, |done, total| {
            let pct = if total == 0 {
                0.0
            } else {
                (done as f64 / total as f64 * 100.0).floor()
            };
            self.lock().percent = Some(pct);
            if pct <= last_pct && done != total {
                return;
            }
            last_pct = pct;
            let secs = started.elapsed().as_secs_f64().max(0.001);
            let rate = done as f64 / secs;
            let eta = (rate > 0.0).then(|| ((total - done) as f64 / rate) as u64);
            self.events.progress(ProgressEvent {
                step_id: "download".into(),
                label: row_label("download"),
                status: "active".into(),
                percent: Some(pct),
                bytes_done: Some(done),
                bytes_total: Some(total),
                eta_seconds: eta,
            });
        })
        .await
        .map_err(dl_failure)?;
        self.edit(|p| {
            p.engine.version = spec.version.clone();
            p.engine.sha256 = spec.sha256.clone();
        });
        self.advance(Trigger::Downloaded, "download")?;
        download::verify_file(&path, &spec.sha256, spec.size).map_err(dl_failure)?;
        self.row("download", "done", Some(100.0));
        self.check_cancel("install")?;
        self.advance(Trigger::Verified, "install")?;
        self.row("install", "active", None);

        let other_present = self.backend.other_host_installed().await;
        let use_own = self.use_own_engine.load(Ordering::SeqCst);
        if other_present && !use_own {
            return Err(Failure::new("install", FailCode::OtherHostNeedsChoice));
        }
        let stop_other_host = other_present && use_own;
        let outcome = self
            .backend
            .install_engine(&path, &spec, stop_other_host)
            .await
            .map_err(|e| Failure::with("install", FailCode::InstallFailed, e))?;
        let restart = match outcome {
            ExitOutcome::Success => false,
            ExitOutcome::RestartNeeded => true,
            ExitOutcome::UserCancelled => {
                return Err(Failure::new("install", FailCode::UacCancelled));
            }
            ExitOutcome::HashChanged => {
                return Err(Failure::new("install", FailCode::HashMismatch));
            }
            ExitOutcome::BadSignature => {
                return Err(Failure::with(
                    "install",
                    FailCode::HashMismatch,
                    "the installer is not signed by the expected publisher",
                ));
            }
            ExitOutcome::StopOtherHostFailed => {
                return Err(Failure::new("install", FailCode::OtherHostStopFailed));
            }
            ExitOutcome::Failed(code) => {
                return Err(Failure::with(
                    "install",
                    FailCode::InstallFailed,
                    format!("installer exit code {code}"),
                ));
            }
        };
        let install_dir = self.backend.engine_install_dir();
        self.edit(|p| {
            p.engine.install_path = install_dir;
            p.engine.installed_at = Some(now_ist());
            p.extras_done = true;
        });
        self.row("install", "done", None);
        self.advance(Trigger::Installed { restart }, "install")
    }

    /// When the install was skipped, runs the elevated extras on their own (one permission
    /// question). Never fails the setup: a "No" or an error is logged and the health page shows
    /// what is still missing.
    async fn apply_extras_if_skipped(&self) {
        let p = self.persisted();
        if !p.install_skipped || p.extras_done {
            return;
        }
        match self.backend.install_extras().await {
            Ok(ExitOutcome::Success | ExitOutcome::RestartNeeded) => {
                self.edit(|p| p.extras_done = true);
                self.log("info", "firewall and service rights applied");
            }
            Ok(ExitOutcome::UserCancelled) => {
                self.log(
                    "warn",
                    "firewall step skipped: the permission question was answered No",
                );
            }
            Ok(other) => self.log("warn", &format!("firewall step did not finish: {other:?}")),
            Err(e) => self.log("warn", &format!("firewall step could not start: {e}")),
        }
    }

    async fn stage_wait_for_host(&self) -> Result<(), Failure> {
        let client = ApolloClient::with_options(
            self.backend.host_base(),
            String::new(),
            String::new(),
            None,
        )
        .map_err(|e| Failure::with("login", FailCode::Internal, e))?;
        let deadline = Instant::now() + self.cfg.host_wait;
        loop {
            match client.auth_status().await {
                Ok(_) => return Ok(()),
                Err(e) if Instant::now() >= deadline => {
                    return Err(Failure::with("login", FailCode::HostNotStarting, e));
                }
                Err(_) => {}
            }
            self.check_cancel("login")?;
            tokio::time::sleep(self.cfg.host_poll).await;
        }
    }

    fn signed_in_client(&self) -> Option<ApolloClient> {
        let (user, pass) = self.backend.load_login()?;
        ApolloClient::with_options(self.backend.host_base(), user, pass, None).ok()
    }

    /// Starting settings. Not worth stopping setup for: the host works with its
    /// own defaults, so a problem here is logged and setup goes on.
    async fn stage_defaults(&self) {
        let Some(client) = self.signed_in_client() else {
            self.log("warn", "starting settings skipped: no saved host login");
            return;
        };
        match defaults::apply(&client).await {
            Ok(true) => self.log("info", "starting settings applied"),
            Ok(false) => self.log("info", "starting settings already fine"),
            Err(e) => self.log("warn", &format!("starting settings not applied: {e}")),
        }
    }

    /// A quick health read. Logged only: a weak encoder is explained later.
    async fn stage_verify_host(&self) {
        let Some(client) = self.signed_in_client() else {
            return;
        };
        match client.metadata().await {
            Ok(m) => {
                let enc = m
                    .get("encoder_status")
                    .and_then(|v| v.as_str())
                    .unwrap_or("unknown");
                self.log("info", &format!("host encoder status: {enc}"));
            }
            Err(e) => self.log("warn", &format!("host facts not read: {e}")),
        }
    }

    // ----- other commands -----

    /// `failed` goes back to the start of the install.
    pub fn prepare_retry(&self) -> Result<(), SetupError> {
        match self.state() {
            SetupState::Failed => self.fire(Trigger::Retry).map(|_| ()),
            SetupState::ReadyToInstall | SetupState::NeedsAttention | SetupState::RestartNeeded => {
                Ok(())
            }
            _ => Err(SetupError::not_ready()),
        }
    }

    pub async fn mark_installed_manually(&self) -> Result<SetupStatus, SetupError> {
        if !self.backend.engine_installed().await {
            return Err(SetupError::from_code(FailCode::EngineNotFound, None));
        }
        self.fire(Trigger::InstalledManually)?;
        self.edit(|p| p.install_skipped = true);
        Ok(self.status())
    }

    pub fn open_download_page(&self) -> Result<(), SetupError> {
        self.backend
            .open_url(ENGINE_RELEASE_PAGE)
            .map_err(|e| SetupError::from_code(FailCode::Internal, Some(e)))
    }

    /// Only after the person pressed "Restart now". The state is written to
    /// disk first, so the wizard resumes after the restart. Fake mode only
    /// records the request.
    pub fn restart_pc(&self) -> Result<(), SetupError> {
        {
            let mut inner = self.lock();
            inner.p.updated_at = now_ist();
            self.store
                .save(&inner.p)
                .map_err(|e| SetupError::from_code(FailCode::Internal, Some(e.to_string())))?;
        }
        self.log("info", "restart requested by the user");
        self.backend
            .restart_pc()
            .map_err(|e| SetupError::from_code(FailCode::Internal, Some(e)))
    }

    /// `ready` to `done` ("Open Kynthos").
    pub fn finish(&self) -> Result<(), SetupError> {
        if self.state() != SetupState::Ready {
            return Err(SetupError::not_ready());
        }
        self.fire(Trigger::Continue).map(|_| ())
    }

    pub fn scan_steam(&self) -> Vec<crate::steam_scan::SteamGame> {
        self.backend.scan_steam()
    }

    pub fn list_drives(&self) -> Vec<crate::sys::DriveRaw> {
        self.backend.list_drives()
    }

    pub fn continue_setup(&self) -> Result<SetupStatus, SetupError> {
        self.fire(Trigger::Continue)?;
        Ok(self.status())
    }

    /// True when a working engine and a saved login are already on this PC.
    pub async fn existing_install_present(&self) -> bool {
        self.backend.engine_installed().await && self.backend.load_login().is_some()
    }

    fn mark_existing(&self) -> Result<(), SetupError> {
        self.fire(Trigger::Skip)?;
        self.edit(|p| {
            p.reason = Some("existing".into());
            p.host_login_saved = true;
            p.install_skipped = true;
        });
        Ok(())
    }

    /// The two signs of an install that works: the engine's service and a saved host login.
    async fn existing_signs(&self) -> (bool, bool) {
        let engine = self.backend.engine_installed().await;
        let login = self.backend.load_login().is_some();
        (engine, login)
    }

    /// Setup has not really begun: nothing downloaded, installed or failed yet. Only such a
    /// state may be switched to "done" because of an install that was already there.
    fn is_bare_or_welcome_only(&self) -> bool {
        // `skipForExisting` from the frontend: same rule as the automatic look.
        self.is_bare() || self.state() == SetupState::Done
    }

    fn is_bare(&self) -> bool {
        let p = self.persisted();
        matches!(p.state, SetupState::NotStarted | SetupState::Welcome)
            && p.engine.installed_at.is_none()
            && p.last_failure.is_none()
            && !p.install_skipped
    }

    /// Looks for an install that already works (engine and host login). Both signs: done, setup
    /// is skipped and nothing else is touched. Neither: a fresh PC, no delay. Only one: probably
    /// a slow Credential Manager or service lookup right after logon, so look again a few
    /// times. Runs once; every caller gets the same answer.
    pub async fn detect_existing(&self) -> bool {
        *self
            .detected
            .get_or_init(|| self.detect_with_retries())
            .await
    }

    async fn detect_with_retries(&self) -> bool {
        if !self.is_bare() {
            return false;
        }
        for attempt in 0..self.cfg.detect_tries.max(1) {
            match self.existing_signs().await {
                (true, true) => return self.mark_existing().is_ok(),
                (false, false) => return false,
                _ => {}
            }
            if attempt + 1 < self.cfg.detect_tries {
                tokio::time::sleep(self.cfg.detect_retry).await;
            }
        }
        false
    }

    /// What the first screen asks for: wait for the look for an existing install, then start the
    /// wizard only when there is none. A PC with a working install is already `done` here.
    pub async fn status_for_screen(&self) -> Result<SetupStatus, SetupError> {
        self.detect_existing().await;
        if self.state() == SetupState::NotStarted {
            self.fire(Trigger::Begin)?;
        }
        Ok(self.status())
    }

    /// Runs the pipeline in its own task so a panic cannot leave the state in an in-flight step
    /// with nothing running: it becomes a failure the person can retry.
    pub async fn run_pipeline_supervised(self: Arc<Self>) {
        let worker = self.clone();
        let task = tokio::spawn(async move { worker.run_pipeline().await });
        match task.await {
            Ok(Ok(())) => {}
            Ok(Err(e)) => {
                tracing::warn!("setup pipeline did not start: {} {:?}", e.code, e.details)
            }
            Err(join) => self.pipeline_crashed(&join.to_string()),
        }
    }

    fn pipeline_crashed(&self, why: &str) {
        let step = active_row(self.state())
            .and_then(|i| ROWS.get(i))
            .map_or("install", |r| r.id);
        self.log(
            "warn",
            &format!("the setup pipeline stopped unexpectedly: {why}"),
        );
        self.finish_with(Failure::with(step, FailCode::Internal, why));
    }

    pub async fn skip_for_existing(&self) -> Result<(), SetupError> {
        if !self.is_bare_or_welcome_only() {
            return Err(SetupError::not_ready());
        }
        if !self.existing_install_present().await {
            return Err(SetupError {
                code: "noExistingInstall".into(),
                message: "Kynthos cannot find a finished install on this PC to keep.".into(),
                details: None,
            });
        }
        self.mark_existing()
    }

    /// Text for "Copy details": state, last failure and the end of the log,
    /// with every private value removed.
    pub fn support_details(&self) -> String {
        let p = self.persisted();
        let mut out = String::new();
        out.push_str(&format!("Kynthos setup details ({})\n", now_ist()));
        out.push_str(&format!(
            "mode: {}\nstate: {}\nstep: {}\nengine: {} {}\nlogin saved: {}\naway tool: {} (installed: {})\n",
            self.backend.mode().as_str(),
            p.state.as_str(),
            p.step,
            p.engine.version,
            if p.engine.installed_at.is_some() { "installed" } else { "not installed" },
            p.host_login_saved,
            p.tailscale.state,
            p.tailscale.installed
        ));
        if let Some(f) = &p.last_failure {
            out.push_str(&format!(
                "last problem: {} at {}\n{}\n{}\n",
                f.code,
                f.step,
                f.message,
                f.details.clone().unwrap_or_default()
            ));
        }
        out.push_str("\nlog:\n");
        if let Ok(text) = std::fs::read_to_string(self.backend.dirs().log_file()) {
            let lines: Vec<&str> = text.lines().collect();
            let from = lines.len().saturating_sub(SUPPORT_LOG_LINES);
            out.push_str(&lines[from..].join("\n"));
        }
        let login = self.backend.load_login();
        let extras: Vec<&str> = login
            .iter()
            .flat_map(|(u, p)| [u.as_str(), p.as_str()])
            .collect();
        redact(&out, &extras)
    }
}
