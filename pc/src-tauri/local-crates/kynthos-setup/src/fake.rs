//! `KYNTHOS_SETUP_MODE=fake`: a pretend PC for testing the whole wizard.
//! A fake host web API and a fake installer download run on a random local
//! port; nothing is installed, no permission question is shown, and no real
//! file or setting is touched. All state is in memory or under the scratch
//! data folder.

use crate::backend::SetupBackend;
use crate::check::{CheckInputs, GIB, GpuRaw, VENDOR_INTEL, VENDOR_NVIDIA};
use crate::commands::WindowsInfo;
use crate::dirs::{Dirs, Mode};
use crate::download::{DownloadSpec, sha256_bytes, verify_file};
use crate::elevate::{ElevateError, ExitOutcome, map_exit_code};
use crate::first_login::random_string;
use axum::Router;
use axum::body::{Body, Bytes};
use axum::extract::State;
use axum::http::{HeaderMap, Method, StatusCode, Uri, header};
use axum::response::Response;
use serde_json::{Value, json};
use std::net::SocketAddr;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};

const FIXTURE_FILE: &str = "setup-fake.exe";
const SESSION_COOKIE: &str = "__Host-apollo_session";

/// What the pretend PC looks like and how the pretend installer behaves.
#[derive(Debug, Clone)]
pub struct FakeConfig {
    /// Exit code of the pretend installer: 0, 3010, 1223, 1603 ...
    pub install_exit: u32,
    /// "nvidia" | "intel" | "none"
    pub gpu: String,
    pub free_bytes: u64,
    pub system_free_bytes: u64,
    pub internet: bool,
    /// How many `/api/*` calls get a 503 after the install, before the host answers.
    pub warmup: u32,
    /// The host already has a login that Kynthos does not hold.
    pub preexisting_login: bool,
    /// The download is served with different bytes (fails the hash check).
    pub corrupt_download: bool,
    /// The download server answers 503.
    pub download_fail: bool,
    pub engine_preinstalled: bool,
    pub other_host_installed: bool,
    pub fail_stop_other_host: bool,
    pub tailscale_installed: bool,
    pub fixture_size: usize,
    /// The host stores the first login but the reply to the caller is lost (one time).
    pub lose_first_login_reply: bool,
    /// The PC check never answers (a hung system query).
    pub probe_hangs: bool,
    /// The pretend installer panics.
    pub panic_in_install: bool,
}

impl Default for FakeConfig {
    fn default() -> Self {
        Self {
            install_exit: 0,
            gpu: "nvidia".into(),
            free_bytes: 39 * GIB,
            system_free_bytes: 60 * GIB,
            internet: true,
            warmup: 2,
            preexisting_login: false,
            corrupt_download: false,
            download_fail: false,
            engine_preinstalled: false,
            other_host_installed: false,
            fail_stop_other_host: false,
            tailscale_installed: false,
            fixture_size: 300_000,
            lose_first_login_reply: false,
            probe_hangs: false,
            panic_in_install: false,
        }
    }
}

impl FakeConfig {
    /// Defaults, adjusted by `KYNTHOS_FAKE_*` variables for hand testing.
    pub fn from_env() -> Self {
        let mut c = Self::default();
        let get = |k: &str| std::env::var(k).ok();
        if let Some(v) = get("KYNTHOS_FAKE_INSTALL_EXIT").and_then(|v| v.parse().ok()) {
            c.install_exit = v;
        }
        if let Some(v) = get("KYNTHOS_FAKE_GPU") {
            c.gpu = v;
        }
        if let Some(v) = get("KYNTHOS_FAKE_FREE_GB").and_then(|v| v.parse::<u64>().ok()) {
            c.free_bytes = v * GIB;
        }
        if get("KYNTHOS_FAKE_INTERNET").as_deref() == Some("0") {
            c.internet = false;
        }
        match get("KYNTHOS_FAKE_DOWNLOAD").as_deref() {
            Some("fail") => c.download_fail = true,
            Some("corrupt") => c.corrupt_download = true,
            _ => {}
        }
        if get("KYNTHOS_FAKE_HOST_LOGIN").as_deref() == Some("unknown") {
            c.preexisting_login = true;
        }
        if get("KYNTHOS_FAKE_OTHER_HOST").as_deref() == Some("1") {
            c.other_host_installed = true;
        }
        c
    }
}

#[derive(Default)]
struct HostState {
    warmup_left: u32,
    user: Option<String>,
    pass: Option<String>,
    sessions: Vec<String>,
    tokens: Vec<String>,
    config: Value,
    requests: Vec<String>,
    config_posts: Vec<Value>,
    otp_calls: Vec<Value>,
    pin_calls: Vec<Value>,
    client_updates: Vec<Value>,
    clients: Vec<Value>,
    lose_next_password_reply: bool,
}

/// The fake host's shared state.
pub struct HostShared {
    installed: AtomicBool,
    state: Mutex<HostState>,
    fixture: Vec<u8>,
    corrupt: bool,
    download_fail: bool,
}

fn fixture_bytes(size: usize) -> Vec<u8> {
    (0..size).map(|i| ((i * 31 + 7) % 251) as u8).collect()
}

fn reply(status: u16, extra: &[(&str, String)], body: impl Into<String>) -> Response {
    let mut b = Response::builder()
        .status(StatusCode::from_u16(status).unwrap_or(StatusCode::INTERNAL_SERVER_ERROR))
        .header(header::CONTENT_TYPE, "application/json");
    for (k, v) in extra {
        b = b.header(*k, v.as_str());
    }
    b.body(Body::from(body.into()))
        .unwrap_or_else(|_| Response::new(Body::empty()))
}

fn json_reply(status: u16, v: Value) -> Response {
    reply(status, &[], v.to_string())
}

fn serve_fixture(s: &HostShared, headers: &HeaderMap) -> Response {
    if s.download_fail {
        return reply(503, &[], "down");
    }
    let mut bytes = s.fixture.clone();
    if s.corrupt
        && let Some(first) = bytes.first_mut()
    {
        *first ^= 0xFF;
    }
    let start = headers
        .get(header::RANGE)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.strip_prefix("bytes="))
        .and_then(|v| v.strip_suffix('-'))
        .and_then(|v| v.parse::<usize>().ok());
    match start {
        Some(from) if from < bytes.len() => {
            let total = bytes.len();
            let part = bytes[from..].to_vec();
            Response::builder()
                .status(StatusCode::PARTIAL_CONTENT)
                .header(
                    header::CONTENT_RANGE,
                    format!("bytes {from}-{}/{total}", total - 1),
                )
                .body(Body::from(part))
                .unwrap_or_else(|_| Response::new(Body::empty()))
        }
        _ => Response::builder()
            .status(StatusCode::OK)
            .body(Body::from(bytes))
            .unwrap_or_else(|_| Response::new(Body::empty())),
    }
}

fn is_authed(st: &HostState, headers: &HeaderMap) -> bool {
    let cookie = headers
        .get(header::COOKIE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    if st
        .sessions
        .iter()
        .any(|s| cookie.contains(&format!("{SESSION_COOKIE}={s}")))
    {
        return true;
    }
    let bearer = headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.strip_prefix("Bearer "))
        .unwrap_or("");
    !bearer.is_empty() && st.tokens.iter().any(|t| t == bearer)
}

fn field(v: &Value, k: &str) -> String {
    v.get(k).and_then(Value::as_str).unwrap_or("").to_string()
}

fn handle_password(st: &mut HostState, body: &Value) -> Response {
    if let Some(user) = &st.user
        && (field(body, "currentUsername") != *user
            || Some(field(body, "currentPassword")) != st.pass)
    {
        return json_reply(401, json!({ "error": "Unauthorized" }));
    }
    let new_user = field(body, "newUsername");
    let new_pass = field(body, "newPassword");
    if new_user.is_empty() {
        return json_reply(400, json!({ "error": "Invalid Username" }));
    }
    if new_pass != field(body, "confirmNewPassword") || new_pass.is_empty() {
        return json_reply(400, json!({ "error": "Password Mismatch" }));
    }
    st.user = Some(new_user);
    st.pass = Some(new_pass);
    if std::mem::take(&mut st.lose_next_password_reply) {
        // The host stored the login but its answer never reaches the caller.
        return json_reply(500, json!({ "error": "reply lost" }));
    }
    json_reply(200, json!({ "status": true }))
}

fn handle_login(st: &mut HostState, body: &Value) -> Response {
    let ok = st.user.as_deref() == Some(field(body, "username").as_str())
        && st.pass.as_deref() == Some(field(body, "password").as_str());
    if !ok {
        return json_reply(401, json!({ "error": "Invalid credentials" }));
    }
    let session = random_string(24);
    st.sessions.push(session.clone());
    reply(
        200,
        &[(
            "set-cookie",
            format!("{SESSION_COOKIE}={session}; Path=/; Secure; HttpOnly"),
        )],
        json!({ "status": true }).to_string(),
    )
}

fn handle_api(
    st: &mut HostState,
    method: &Method,
    path: &str,
    headers: &HeaderMap,
    body: &Value,
) -> Response {
    match (method.as_str(), path) {
        ("GET", "/api/auth/status") => json_reply(
            200,
            json!({
                "credentials_configured": st.user.is_some(),
                "authenticated": is_authed(st, headers),
                "login_required": true,
            }),
        ),
        ("POST", "/api/password") => handle_password(st, body),
        ("POST", "/api/auth/login") => handle_login(st, body),
        _ if !is_authed(st, headers) => json_reply(401, json!({ "error": "Unauthorized" })),
        ("POST", "/api/token") => {
            let token = format!("fake-{}", random_string(16));
            st.tokens.push(token.clone());
            json_reply(200, json!({ "token": token }))
        }
        ("GET", "/api/config") => json_reply(200, st.config.clone()),
        ("POST", "/api/config") => {
            st.config_posts.push(body.clone());
            st.config = body.clone();
            json_reply(200, json!({ "status": true }))
        }
        ("GET", "/api/metadata") => json_reply(
            200,
            json!({ "encoder_status": "ready", "platform": "windows" }),
        ),
        ("POST", "/api/pin") => {
            st.pin_calls.push(body.clone());
            json_reply(200, json!({ "status": true }))
        }
        ("POST", "/api/otp") => {
            st.otp_calls.push(body.clone());
            json_reply(
                200,
                json!({ "otp": "4821", "ip": "127.0.0.1",
                        "name": field(body, "deviceName"), "status": true }),
            )
        }
        ("GET", "/api/clients/list") => {
            json_reply(200, json!({ "named_certs": st.clients.clone() }))
        }
        ("POST", "/api/clients/update") => {
            st.client_updates.push(body.clone());
            json_reply(200, json!({ "status": true }))
        }
        _ => json_reply(404, json!({ "error": "Not found" })),
    }
}

async fn handle(
    State(s): State<Arc<HostShared>>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    let path = uri.path().to_string();
    if path == format!("/engine/{FIXTURE_FILE}") {
        return serve_fixture(&s, &headers);
    }
    let parsed: Value = serde_json::from_slice(&body).unwrap_or(Value::Null);
    let Ok(mut st) = s.state.lock() else {
        return reply(500, &[], "poisoned");
    };
    st.requests.push(format!("{method} {path}"));
    if !path.starts_with("/api/") {
        return json_reply(404, json!({ "error": "Not found" }));
    }
    if !s.installed.load(Ordering::SeqCst) {
        return reply(503, &[], "not installed");
    }
    if st.warmup_left > 0 {
        st.warmup_left -= 1;
        return reply(503, &[], "starting");
    }
    handle_api(&mut st, &method, &path, &headers, &parsed)
}

pub struct FakeBackend {
    cfg: FakeConfig,
    dirs: Dirs,
    shared: Arc<HostShared>,
    addr: SocketAddr,
    task: tokio::task::JoinHandle<()>,
    spec: DownloadSpec,
    login: Mutex<Option<(String, String)>>,
    opened: Mutex<Vec<String>>,
    install_calls: AtomicU32,
    install_exit: AtomicU32,
    restarted: AtomicBool,
    extras_calls: AtomicU32,
    games_drive: Mutex<Option<String>>,
    other_host_installed: AtomicBool,
    stop_other_host_calls: AtomicU32,
    other_host_stopped: AtomicBool,
    other_host_restored: AtomicBool,
}

impl Drop for FakeBackend {
    fn drop(&mut self) {
        self.task.abort();
    }
}

impl FakeBackend {
    pub async fn start(dirs: Dirs, cfg: FakeConfig) -> Result<Self, String> {
        let fixture = fixture_bytes(cfg.fixture_size);
        let sha = sha256_bytes(&fixture);
        let mut state = HostState {
            warmup_left: cfg.warmup,
            config: json!({
                "gamepad": "ds4", "fps": [30], "resolutions": ["1280x720"],
                "port": 47989, "platform": "windows", "version": "fake"
            }),
            ..HostState::default()
        };
        state.lose_next_password_reply = cfg.lose_first_login_reply;
        if cfg.preexisting_login {
            state.user = Some("someone-else".into());
            state.pass = Some(random_string(20));
        }
        let shared = Arc::new(HostShared {
            installed: AtomicBool::new(cfg.engine_preinstalled),
            state: Mutex::new(state),
            fixture,
            corrupt: cfg.corrupt_download,
            download_fail: cfg.download_fail,
        });
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
            .await
            .map_err(|e| e.to_string())?;
        let addr = listener.local_addr().map_err(|e| e.to_string())?;
        let app = Router::new().fallback(handle).with_state(shared.clone());
        let task = tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });
        let spec = DownloadSpec {
            name: "Fake engine".into(),
            version: "0.0.0-fake".into(),
            file: FIXTURE_FILE.into(),
            sha256: sha,
            size: cfg.fixture_size as u64,
            url: format!("http://{addr}/engine/{FIXTURE_FILE}"),
        };
        Ok(Self {
            install_exit: AtomicU32::new(cfg.install_exit),
            other_host_installed: AtomicBool::new(cfg.other_host_installed),
            cfg,
            dirs,
            shared,
            addr,
            task,
            spec,
            login: Mutex::new(None),
            opened: Mutex::new(Vec::new()),
            install_calls: AtomicU32::new(0),
            restarted: AtomicBool::new(false),
            extras_calls: AtomicU32::new(0),
            games_drive: Mutex::new(None),
            stop_other_host_calls: AtomicU32::new(0),
            other_host_stopped: AtomicBool::new(false),
            other_host_restored: AtomicBool::new(false),
        })
    }

    /// How many times the firewall and service-rights step ran without an install.
    pub fn extras_calls(&self) -> u32 {
        self.extras_calls.load(Ordering::SeqCst)
    }

    /// The drive saved for games.
    pub fn games_drive(&self) -> Option<String> {
        self.games_drive.lock().ok().and_then(|d| d.clone())
    }

    fn host(&self) -> std::sync::MutexGuard<'_, HostState> {
        self.shared.state.lock().expect("fake host state")
    }

    /// "METHOD /path" for every call the fake host received.
    pub fn requests(&self) -> Vec<String> {
        self.host().requests.clone()
    }

    pub fn config_posts(&self) -> Vec<Value> {
        self.host().config_posts.clone()
    }

    pub fn otp_calls(&self) -> Vec<Value> {
        self.host().otp_calls.clone()
    }

    pub fn pin_calls(&self) -> Vec<Value> {
        self.host().pin_calls.clone()
    }

    pub fn host_has_login(&self) -> bool {
        self.host().user.is_some()
    }

    /// Makes the pretend engine appear (as if the person installed it by hand).
    pub fn install_by_hand(&self) {
        self.shared.installed.store(true, Ordering::SeqCst);
    }

    /// Changes what the pretend installer exits with (for retry tests).
    pub fn set_install_exit(&self, code: u32) {
        self.install_exit.store(code, Ordering::SeqCst);
    }

    pub fn install_calls(&self) -> u32 {
        self.install_calls.load(Ordering::SeqCst)
    }

    pub fn stop_other_host_calls(&self) -> u32 {
        self.stop_other_host_calls.load(Ordering::SeqCst)
    }

    pub fn other_host_stopped(&self) -> bool {
        self.other_host_stopped.load(Ordering::SeqCst)
    }

    pub fn other_host_restored(&self) -> bool {
        self.other_host_restored.load(Ordering::SeqCst)
    }

    /// Simulates another streaming app appearing on the PC (tests only).
    pub fn set_other_host_installed(&self, present: bool) {
        self.other_host_installed.store(present, Ordering::SeqCst);
    }

    pub fn opened_urls(&self) -> Vec<String> {
        self.opened.lock().map(|o| o.clone()).unwrap_or_default()
    }

    pub fn restart_requested(&self) -> bool {
        self.restarted.load(Ordering::SeqCst)
    }

    pub fn addr(&self) -> SocketAddr {
        self.addr
    }

    /// The login Kynthos saved (tests only; the real backend never exposes it).
    pub fn saved_login(&self) -> Option<(String, String)> {
        self.login.lock().ok().and_then(|l| l.clone())
    }
}

impl SetupBackend for FakeBackend {
    fn mode(&self) -> Mode {
        Mode::Fake
    }

    fn dirs(&self) -> &Dirs {
        &self.dirs
    }

    fn spec(&self) -> DownloadSpec {
        self.spec.clone()
    }

    fn host_base(&self) -> String {
        format!("http://{}", self.addr)
    }

    fn engine_install_dir(&self) -> String {
        self.dirs
            .data
            .join("fake-engine")
            .to_string_lossy()
            .into_owned()
    }

    async fn probe(&self, drive: &str) -> CheckInputs {
        if self.cfg.probe_hangs {
            tokio::time::sleep(std::time::Duration::from_secs(3600)).await;
        }
        let gpus = match self.cfg.gpu.as_str() {
            "none" => Vec::new(),
            "intel" => vec![GpuRaw {
                name: "Intel UHD Graphics".into(),
                vendor_id: VENDOR_INTEL,
                vram_bytes: 128 * 1024 * 1024,
                driver_version: "31.0".into(),
                is_software: false,
            }],
            _ => vec![GpuRaw {
                name: "NVIDIA GeForce RTX 3050 Laptop".into(),
                vendor_id: VENDOR_NVIDIA,
                vram_bytes: 4 * GIB,
                driver_version: "560.1".into(),
                is_software: false,
            }],
        };
        CheckInputs {
            windows: WindowsInfo {
                version: "11".into(),
                build: 26100,
                is64bit: true,
                edition: "Home".into(),
            },
            gpus,
            drive: drive.to_string(),
            free_bytes: self.cfg.free_bytes,
            system_free_bytes: self.cfg.system_free_bytes,
            internet: self.cfg.internet,
            engine_installed: self.shared.installed.load(Ordering::SeqCst),
            other_host_installed: self.other_host_installed.load(Ordering::SeqCst)
                && !self.shared.installed.load(Ordering::SeqCst),
            use_own_engine: false,
            tailscale_installed: self.cfg.tailscale_installed,
            firewall_rule: Some(false),
        }
    }

    async fn engine_installed(&self) -> bool {
        self.shared.installed.load(Ordering::SeqCst)
    }

    async fn other_host_installed(&self) -> bool {
        self.other_host_installed.load(Ordering::SeqCst)
            && !self.shared.installed.load(Ordering::SeqCst)
    }

    async fn install_engine(
        &self,
        installer: &Path,
        spec: &DownloadSpec,
        stop_other_host: bool,
    ) -> Result<ExitOutcome, ElevateError> {
        self.install_calls.fetch_add(1, Ordering::SeqCst);
        assert!(!self.cfg.panic_in_install, "the pretend installer crashed");
        if stop_other_host {
            self.stop_other_host_calls.fetch_add(1, Ordering::SeqCst);
            if self.cfg.fail_stop_other_host {
                return Ok(ExitOutcome::StopOtherHostFailed);
            }
            self.other_host_stopped.store(true, Ordering::SeqCst);
            self.other_host_restored.store(false, Ordering::SeqCst);
        }
        // Like the real elevated script: re-check the file right before "running" it.
        if verify_file(installer, &spec.sha256, spec.size).is_err() {
            if stop_other_host {
                self.other_host_stopped.store(false, Ordering::SeqCst);
                self.other_host_restored.store(true, Ordering::SeqCst);
            }
            return Ok(ExitOutcome::HashChanged);
        }
        let outcome = map_exit_code(self.install_exit.load(Ordering::SeqCst));
        if matches!(outcome, ExitOutcome::Success | ExitOutcome::RestartNeeded) {
            self.shared.installed.store(true, Ordering::SeqCst);
            let marker = self.dirs.data.join("fake-installed.marker");
            if let Some(dir) = marker.parent() {
                let _ = std::fs::create_dir_all(dir);
            }
            std::fs::write(&marker, b"fake install")
                .map_err(|e| ElevateError::Start(e.to_string()))?;
        } else if stop_other_host {
            self.other_host_stopped.store(false, Ordering::SeqCst);
            self.other_host_restored.store(true, Ordering::SeqCst);
        }
        Ok(outcome)
    }

    async fn install_extras(&self) -> Result<ExitOutcome, ElevateError> {
        self.extras_calls.fetch_add(1, Ordering::SeqCst);
        Ok(ExitOutcome::Success)
    }

    fn set_games_drive(&self, drive: &str) -> Result<(), String> {
        *self.games_drive.lock().map_err(|e| e.to_string())? = Some(drive.to_string());
        Ok(())
    }

    fn load_login(&self) -> Option<(String, String)> {
        self.login.lock().ok().and_then(|l| l.clone())
    }

    fn save_login(&self, username: &str, password: &str) -> Result<(), String> {
        let mut l = self.login.lock().map_err(|e| e.to_string())?;
        *l = Some((username.to_string(), password.to_string()));
        Ok(())
    }

    fn clear_login(&self) {
        if let Ok(mut l) = self.login.lock() {
            *l = None;
        }
    }

    fn open_url(&self, url: &str) -> Result<(), String> {
        self.opened
            .lock()
            .map_err(|e| e.to_string())?
            .push(url.to_string());
        Ok(())
    }

    fn restart_pc(&self) -> Result<(), String> {
        self.restarted.store(true, Ordering::SeqCst);
        Ok(())
    }

    fn list_drives(&self) -> Vec<crate::sys::DriveRaw> {
        vec![
            crate::sys::DriveRaw {
                letter: "C:".into(),
                free_bytes: self.cfg.system_free_bytes,
                label: "Windows".into(),
            },
            crate::sys::DriveRaw {
                letter: "D:".into(),
                free_bytes: self.cfg.free_bytes,
                label: "Games".into(),
            },
        ]
    }

    fn scan_steam(&self) -> Vec<crate::steam_scan::SteamGame> {
        ["Elden Ring:1245620", "Palworld:1623730", "Sekiro:814380"]
            .iter()
            .filter_map(|s| s.split_once(':'))
            .map(|(n, id)| crate::steam_scan::SteamGame {
                name: n.into(),
                steam_id: id.into(),
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use kynthos_apollo::client::ApolloClient;

    async fn backend(cfg: FakeConfig) -> (FakeBackend, tempfile::TempDir) {
        let dir = tempfile::tempdir().unwrap();
        let b = FakeBackend::start(Dirs::for_root(dir.path()), cfg)
            .await
            .unwrap();
        (b, dir)
    }

    fn anon(b: &FakeBackend) -> ApolloClient {
        ApolloClient::with_options(b.host_base(), String::new(), String::new(), None).unwrap()
    }

    #[tokio::test]
    async fn the_fake_host_refuses_until_the_engine_is_installed_and_warmed_up() {
        let (b, _d) = backend(FakeConfig {
            warmup: 1,
            ..FakeConfig::default()
        })
        .await;
        assert!(anon(&b).auth_status().await.is_err());
        b.install_by_hand();
        assert!(anon(&b).auth_status().await.is_err());
        assert!(!anon(&b).auth_status().await.unwrap().credentials_configured);
    }

    #[tokio::test]
    async fn first_login_works_once_then_needs_the_current_login() {
        let (b, _d) = backend(FakeConfig {
            engine_preinstalled: true,
            warmup: 0,
            ..FakeConfig::default()
        })
        .await;
        let c = anon(&b);
        c.create_first_login("kynthos-aaaaaa", "pw-one-12345")
            .await
            .unwrap();
        assert!(c.auth_status().await.unwrap().credentials_configured);
        assert!(
            c.create_first_login("kynthos-bbbbbb", "pw-two-12345")
                .await
                .is_err()
        );
        let signed = ApolloClient::with_options(
            b.host_base(),
            "kynthos-aaaaaa".into(),
            "pw-one-12345".into(),
            None,
        )
        .unwrap();
        signed.sign_in().await.unwrap();
        assert!(signed.metadata().await.unwrap()["encoder_status"] == "ready");
        let wrong =
            ApolloClient::with_options(b.host_base(), "x".into(), "y".into(), None).unwrap();
        assert!(wrong.sign_in().await.is_err());
    }

    #[tokio::test]
    async fn the_fixture_download_supports_ranges() {
        let (b, _d) = backend(FakeConfig::default()).await;
        let spec = b.spec();
        let client = reqwest::Client::new();
        let full = client
            .get(&spec.url)
            .send()
            .await
            .unwrap()
            .bytes()
            .await
            .unwrap();
        assert_eq!(full.len() as u64, spec.size);
        assert_eq!(sha256_bytes(&full), spec.sha256);
        let part = client
            .get(&spec.url)
            .header("Range", "bytes=100-")
            .send()
            .await
            .unwrap();
        assert_eq!(part.status().as_u16(), 206);
        assert_eq!(part.bytes().await.unwrap().len(), full.len() - 100);
    }
}
