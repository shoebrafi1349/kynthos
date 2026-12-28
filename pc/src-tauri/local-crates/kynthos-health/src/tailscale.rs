//! Tailscale ("Away from home"): official stable feed, MSI choice, SHA-256 check, CLI status
//! parsing and the sign in flow. Everything that touches the network or the PC goes through
//! traits so it is tested with fakes; nothing here installs or changes anything by itself.

use crate::sys::{CommandRunner, EXIT_UAC_CANCELLED, Elevator, quote_arg};
use crate::types::{AwayStatus, HealthError};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::io;
use std::path::{Path, PathBuf};

pub const FEED_URL: &str = "https://pkgs.tailscale.com/stable/?mode=json";
pub const PKG_BASE: &str = "https://pkgs.tailscale.com/stable/";
/// Exit code of msiexec for "success, restart needed".
pub const EXIT_RESTART_NEEDED: i32 = 3010;

pub fn tailscale_exe_path() -> PathBuf {
    let base = std::env::var("ProgramFiles").unwrap_or_else(|_| r"C:\Program Files".into());
    PathBuf::from(base).join("Tailscale").join("tailscale.exe")
}

// ---------------------------------------------------------------------------------------------
// Feed and checksum
// ---------------------------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Feed {
    pub version: String,
    /// arch ("amd64", "arm64", "x86") to MSI file name.
    pub msis: BTreeMap<String, String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MsiChoice {
    pub version: String,
    pub file: String,
    pub url: String,
    pub sha256_url: String,
}

pub fn parse_feed(text: &str) -> Result<Feed, String> {
    let json: Value = serde_json::from_str(text.trim_start_matches('\u{feff}'))
        .map_err(|e| format!("feed is not JSON: {e}"))?;
    let version = json
        .get("MSIsVersion")
        .and_then(Value::as_str)
        .ok_or("feed has no MSIsVersion")?
        .to_string();
    let msis = json
        .get("MSIs")
        .and_then(Value::as_object)
        .ok_or("feed has no MSIs")?
        .iter()
        .filter_map(|(arch, file)| file.as_str().map(|f| (arch.clone(), f.to_string())))
        .collect();
    Ok(Feed { version, msis })
}

/// Only plain Tailscale MSI file names are accepted (they end up in a URL and a command line).
pub fn is_safe_msi_name(name: &str) -> bool {
    name.starts_with("tailscale-setup-")
        && name.ends_with(".msi")
        && name
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_'))
}

pub fn pick_msi(feed: &Feed, arch: &str) -> Option<MsiChoice> {
    let file = feed.msis.get(arch)?;
    if !is_safe_msi_name(file) {
        return None;
    }
    let url = format!("{PKG_BASE}{file}");
    Some(MsiChoice {
        version: feed.version.clone(),
        file: file.clone(),
        sha256_url: format!("{url}.sha256"),
        url,
    })
}

pub fn current_arch() -> &'static str {
    if cfg!(target_arch = "aarch64") {
        "arm64"
    } else if cfg!(target_arch = "x86") {
        "x86"
    } else {
        "amd64"
    }
}

/// First 64 hex characters in the text (the `.sha256` file is the bare hash, some tools add a name).
pub fn parse_sha256(text: &str) -> Option<String> {
    text.split_whitespace()
        .map(|t| t.trim_start_matches('\u{feff}'))
        .find(|t| t.len() == 64 && t.chars().all(|c| c.is_ascii_hexdigit()))
        .map(|t| t.to_ascii_lowercase())
}

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn sha256_file(path: &Path) -> io::Result<String> {
    let mut file = std::fs::File::open(path)?;
    let mut hasher = Sha256::new();
    io::copy(&mut file, &mut hasher)?;
    Ok(hex(&hasher.finalize()))
}

// ---------------------------------------------------------------------------------------------
// `tailscale status --json`
// ---------------------------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Backend {
    NoState,
    NeedsLogin,
    NeedsMachineAuth,
    Stopped,
    Starting,
    Running,
    Unknown(String),
}

impl Backend {
    pub fn parse(text: &str) -> Backend {
        match text {
            "NoState" => Backend::NoState,
            "NeedsLogin" => Backend::NeedsLogin,
            "NeedsMachineAuth" => Backend::NeedsMachineAuth,
            "Stopped" => Backend::Stopped,
            "Starting" => Backend::Starting,
            "Running" => Backend::Running,
            other => Backend::Unknown(other.to_string()),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TsStatus {
    pub version: Option<String>,
    pub backend: Backend,
    pub auth_url: Option<String>,
    pub ips: Vec<String>,
    pub dns_name: Option<String>,
}

pub fn parse_status(text: &str) -> Result<TsStatus, String> {
    let json: Value = serde_json::from_str(text.trim_start_matches('\u{feff}'))
        .map_err(|e| format!("status is not JSON: {e}"))?;
    let backend = Backend::parse(
        json.get("BackendState")
            .and_then(Value::as_str)
            .ok_or("status has no BackendState")?,
    );
    let auth_url = json
        .get("AuthURL")
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    let ips_of = |v: Option<&Value>| -> Vec<String> {
        v.and_then(Value::as_array)
            .map(|a| {
                a.iter()
                    .filter_map(|i| i.as_str().map(str::to_string))
                    .collect()
            })
            .unwrap_or_default()
    };
    let me = json.get("Self").filter(|s| s.is_object());
    let mut ips = ips_of(json.get("TailscaleIPs"));
    if ips.is_empty() {
        ips = ips_of(me.and_then(|s| s.get("TailscaleIPs")));
    }
    let dns_name = me
        .and_then(|s| s.get("DNSName"))
        .and_then(Value::as_str)
        .map(|d| d.trim_end_matches('.').to_string())
        .filter(|d| !d.is_empty());
    Ok(TsStatus {
        version: json
            .get("Version")
            .and_then(Value::as_str)
            .map(str::to_string),
        backend,
        auth_url,
        ips,
        dns_name,
    })
}

/// Only a Tailscale sign in page over https is ever opened in the browser.
pub fn is_safe_auth_url(url: &str) -> bool {
    let Some(rest) = url.strip_prefix("https://") else {
        return false;
    };
    let host = rest.split(['/', '?', '#']).next().unwrap_or("");
    // A backslash is read as a slash by browsers and `user@` hides the real host.
    (host == "login.tailscale.com" || host.ends_with(".tailscale.com"))
        && !host.contains(['\\', '@', ':'])
        && url.chars().all(|c| c.is_ascii_graphic())
        && !url.contains(['"', '\'', '<', '>', '`', '^', '&', '|', '\\'])
}

/// "1.102.2" from "1.102.2\n  tailscale commit: ...".
pub fn parse_version_output(text: &str) -> Option<String> {
    text.lines()
        .next()
        .map(str::trim)
        .filter(|l| !l.is_empty())
        .map(str::to_string)
}

fn exe_arg() -> String {
    tailscale_exe_path().to_string_lossy().into_owned()
}

/// None when the CLI is not there or the service does not answer.
pub fn read_status(runner: &dyn CommandRunner) -> Option<TsStatus> {
    let out = runner
        .run(&exe_arg(), &["status".into(), "--json".into()])
        .ok()?;
    let text = out.stdout.trim_start_matches('\u{feff}').trim();
    if !text.starts_with('{') {
        return None;
    }
    parse_status(text).ok()
}

/// None when Tailscale is not installed.
pub fn installed_version(runner: &dyn CommandRunner, exe_exists: bool) -> Option<String> {
    if !exe_exists {
        return None;
    }
    let out = runner.run(&exe_arg(), &["version".into()]).ok();
    out.and_then(|o| parse_version_output(&o.stdout))
        .or(Some("unknown".into()))
}

/// Maps what we know to the `AwayStatus` the UI shows. `link_opened` is true once the sign in
/// page was opened and we are waiting for the person to finish.
pub fn away_status_from(
    installed: Option<String>,
    status: Option<TsStatus>,
    latest: Option<String>,
    link_opened: bool,
) -> AwayStatus {
    let base = |state: &str| AwayStatus {
        state: state.into(),
        installed_version: installed.clone(),
        latest_version: latest.clone(),
        auth_url: None,
        ips: None,
        dns_name: None,
    };
    if installed.is_none() {
        return base("notInstalled");
    }
    let Some(status) = status else {
        return base("installed");
    };
    match status.backend {
        Backend::Running => AwayStatus {
            ips: Some(status.ips),
            dns_name: status.dns_name,
            ..base("running")
        },
        Backend::NeedsLogin => AwayStatus {
            auth_url: status.auth_url,
            ..base(if link_opened { "waiting" } else { "needsLogin" })
        },
        Backend::NeedsMachineAuth | Backend::Starting => base("waiting"),
        Backend::Stopped => base("stopped"),
        Backend::NoState => base("installed"),
        Backend::Unknown(_) => base("error"),
    }
}

/// Polls `status --json` until a sign in link appears (or the node is already running).
pub fn find_auth_url(
    runner: &dyn CommandRunner,
    attempts: u32,
    sleep: &dyn Fn(),
) -> Option<String> {
    for attempt in 0..attempts {
        if let Some(status) = read_status(runner) {
            if status.backend == Backend::Running {
                return None;
            }
            if let Some(url) = status.auth_url
                && is_safe_auth_url(&url)
            {
                return Some(url);
            }
        }
        if attempt + 1 < attempts {
            sleep();
        }
    }
    None
}

// ---------------------------------------------------------------------------------------------
// Install
// ---------------------------------------------------------------------------------------------

pub trait Net: Send + Sync {
    fn get_text(&self, url: &str) -> Result<String, String>;
    fn download(&self, url: &str, dest: &Path) -> Result<(), String>;
}

pub struct HttpNet;

/// Follow redirects only inside Tailscale's package site (and only a few).
fn tailscale_redirects() -> reqwest::redirect::Policy {
    reqwest::redirect::Policy::custom(|attempt| {
        let ok = attempt.url().scheme() == "https"
            && attempt.url().host_str() == Some("pkgs.tailscale.com")
            && attempt.previous().len() < 3;
        if ok { attempt.follow() } else { attempt.stop() }
    })
}

impl Net for HttpNet {
    fn get_text(&self, url: &str) -> Result<String, String> {
        let client = reqwest::blocking::Client::builder()
            .timeout(std::time::Duration::from_secs(20))
            .redirect(tailscale_redirects())
            .build()
            .map_err(|e| e.to_string())?;
        let resp = client.get(url).send().map_err(|e| e.to_string())?;
        if !resp.status().is_success() {
            return Err(format!("{url} answered {}", resp.status()));
        }
        resp.text().map_err(|e| e.to_string())
    }

    fn download(&self, url: &str, dest: &Path) -> Result<(), String> {
        use std::io::Read;
        let client = reqwest::blocking::Client::builder()
            .timeout(std::time::Duration::from_secs(600))
            .redirect(tailscale_redirects())
            .build()
            .map_err(|e| e.to_string())?;
        let resp = client.get(url).send().map_err(|e| e.to_string())?;
        if !resp.status().is_success() {
            return Err(format!("{url} answered {}", resp.status()));
        }
        if let Some(parent) = dest.parent() {
            std::fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        let mut file = std::fs::File::create(dest).map_err(|e| e.to_string())?;
        // Never more than the cap, so a wrong answer cannot fill the disk.
        let copied = std::io::copy(&mut resp.take(MAX_DOWNLOAD_BYTES + 1), &mut file)
            .map_err(|e| e.to_string())?;
        if copied > MAX_DOWNLOAD_BYTES {
            drop(file);
            let _ = std::fs::remove_file(dest);
            return Err("the download is bigger than the installer can be".into());
        }
        Ok(())
    }
}

/// The msiexec properties after `/i <file>` of a quiet install (no window, no forced restart, no
/// auto launch, keep running when nobody is signed in to Windows).
pub const MSI_ARGS: [&str; 4] = [
    "/qn",
    "/norestart",
    "TS_NOLAUNCH=1",
    "TS_UNATTENDEDMODE=always",
];

/// The publisher the installer must be signed by (the organisation or common name of the
/// certificate), checked inside the elevated step on the staged copy.
pub const MSI_SIGNERS: &[&str] = &["Tailscale Inc."];

/// Most bytes the installer download may have (the real one is about 40 MB).
pub const MAX_DOWNLOAD_BYTES: u64 = 150 * 1024 * 1024;

/// True when `feed` is a version older than what is installed (a feed that points back to an
/// older release must never downgrade a working install).
pub fn is_downgrade(installed: Option<&str>, feed_version: &str) -> bool {
    let (Some(have), Some(want)) = (
        installed.and_then(crate::report::parse_version),
        crate::report::parse_version(feed_version),
    ) else {
        return false;
    };
    want < have
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum InstallOutcome {
    Installed { version: String },
    InstalledRestartNeeded { version: String },
}

fn err(code: &str, message: &str, details: impl Into<String>) -> HealthError {
    HealthError::new(code, message).with_details(details)
}

/// Download, then install with one UAC prompt. The checks that matter happen AFTER that prompt,
/// inside the elevated step, on a copy in a folder only administrators can write: SHA-256 from
/// the official `.sha256`, then the Tailscale signature, then the copy is the one that runs.
/// (A check done earlier in this process is only a fast "no".) `work_dir` is where the MSI is
/// saved first; `installed` is the version already on this PC, which is never replaced by an
/// older one.
pub fn install_latest(
    net: &dyn Net,
    elevator: &dyn Elevator,
    work_dir: &Path,
    arch: &str,
    installed: Option<&str>,
) -> Result<InstallOutcome, HealthError> {
    let feed_text = net.get_text(FEED_URL).map_err(|e| {
        err(
            "noInternet",
            "Kynthos could not reach Tailscale. Check your internet and try again.",
            e,
        )
    })?;
    let feed = parse_feed(&feed_text).map_err(|e| {
        err(
            "feedUnreadable",
            "Tailscale's download list looked wrong.",
            e,
        )
    })?;
    if is_downgrade(installed, &feed.version) {
        return Err(err(
            "olderVersion",
            "Tailscale's download list offers an older version than the one you have, so nothing was changed.",
            format!(
                "installed {}, offered {}",
                installed.unwrap_or("?"),
                feed.version
            ),
        ));
    }
    let choice = pick_msi(&feed, arch).ok_or_else(|| {
        err(
            "noInstaller",
            "Tailscale has no installer for this PC.",
            arch,
        )
    })?;
    let sha_text = net.get_text(&choice.sha256_url).map_err(|e| {
        err(
            "noInternet",
            "Kynthos could not reach Tailscale. Check your internet and try again.",
            e,
        )
    })?;
    let expected = parse_sha256(&sha_text).ok_or_else(|| {
        err(
            "checksumUnreadable",
            "Tailscale's checksum looked wrong.",
            choice.sha256_url.clone(),
        )
    })?;

    let dest = work_dir.join(&choice.file);
    net.download(&choice.url, &dest).map_err(|e| {
        err(
            "downloadFailed",
            "The Tailscale download did not finish. Try again.",
            e,
        )
    })?;
    // A fast "no" before asking the person anything; the real check is inside the elevated step.
    verify_file(&dest, &expected)?;

    let script = kynthos_setup::staged::build_script(&kynthos_setup::staged::StagedRun {
        source: &dest,
        sha256: &expected,
        signers: MSI_SIGNERS,
        kind: kynthos_setup::staged::Kind::Msi,
        args: &MSI_ARGS,
        after_success: "",
        stage_id: &kynthos_setup::staged::new_stage_id(),
    })
    .map_err(|e| {
        err(
            "cannotStart",
            "Kynthos could not prepare the Tailscale installer.",
            e,
        )
    })?;
    let args = vec![
        "-NoProfile".to_string(),
        "-NonInteractive".into(),
        "-ExecutionPolicy".into(),
        "Bypass".into(),
        "-EncodedCommand".into(),
        kynthos_setup::install_engine::encode_command(&script),
    ];
    let code = elevator
        .run_elevated(&kynthos_setup::elevate::powershell_exe(), &args)
        .map_err(|e| {
            err(
                "cannotStart",
                "Windows would not start the Tailscale installer.",
                e.to_string(),
            )
        })?;
    match code {
        0 => Ok(InstallOutcome::Installed {
            version: choice.version,
        }),
        EXIT_RESTART_NEEDED => Ok(InstallOutcome::InstalledRestartNeeded {
            version: choice.version,
        }),
        kynthos_setup::elevate::EXIT_HASH_CHANGED_I32 => {
            let _ = std::fs::remove_file(&dest);
            Err(err(
                "checksumMismatch",
                "The downloaded file did not match Tailscale's checksum, so Kynthos did not run it.",
                "the staged copy failed the SHA-256 check",
            ))
        }
        kynthos_setup::elevate::EXIT_BAD_SIGNATURE_I32 => {
            let _ = std::fs::remove_file(&dest);
            Err(err(
                "signatureBad",
                "The installer is not signed by Tailscale, so Kynthos did not run it.",
                "the staged copy failed the signature check",
            ))
        }
        EXIT_UAC_CANCELLED => Err(err(
            "cancelled",
            "You chose not to allow it. No changes were made.",
            "UAC cancelled",
        )),
        other => Err(err(
            "installFailed",
            "The Tailscale installer did not finish.",
            format!("exit code {other}"),
        )),
    }
}

fn verify_file(path: &Path, expected: &str) -> Result<(), HealthError> {
    let actual = sha256_file(path).map_err(|e| {
        err(
            "downloadFailed",
            "Kynthos could not read the downloaded file.",
            e.to_string(),
        )
    })?;
    if actual != expected {
        let _ = std::fs::remove_file(path);
        return Err(err(
            "checksumMismatch",
            "The downloaded file did not match Tailscale's checksum, so Kynthos did not run it.",
            format!("expected {expected}, got {actual}"),
        ));
    }
    Ok(())
}

/// Arguments to ask the Tailscale service to connect and show a sign in link.
pub fn sign_in_args() -> Vec<String> {
    vec!["up".into(), "--unattended".into()]
}

pub fn command_line_for_log(program: &str, args: &[String]) -> String {
    std::iter::once(program.to_string())
        .chain(args.iter().map(|a| quote_arg(a)))
        .collect::<Vec<_>>()
        .join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::sys::fakes::{FakeElevator, FakeRunner};
    use std::cell::Cell;
    use std::sync::Mutex;

    const FEED: &str = r#"{"Tarballs":{"x":"t.tgz"},"MSIsVersion":"1.104.1","MSIs":{"x86":"tailscale-setup-1.104.1-x86.msi","amd64":"tailscale-setup-1.104.1-amd64.msi","arm64":"tailscale-setup-1.104.1-arm64.msi"},"ExesVersion":"1.104.1"}"#;
    const HASH_OF_ABC: &str = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    fn fixture(name: &str) -> String {
        std::fs::read_to_string(format!(
            "{}/tests/fixtures/{name}",
            env!("CARGO_MANIFEST_DIR")
        ))
        .unwrap()
    }

    #[test]
    fn picks_msi_per_architecture() {
        let feed = parse_feed(FEED).unwrap();
        assert_eq!(feed.version, "1.104.1");
        for (arch, file) in [
            ("amd64", "tailscale-setup-1.104.1-amd64.msi"),
            ("arm64", "tailscale-setup-1.104.1-arm64.msi"),
            ("x86", "tailscale-setup-1.104.1-x86.msi"),
        ] {
            let c = pick_msi(&feed, arch).unwrap();
            assert_eq!(c.file, file);
            assert_eq!(c.url, format!("https://pkgs.tailscale.com/stable/{file}"));
            assert_eq!(c.sha256_url, format!("{}.sha256", c.url));
        }
        assert!(pick_msi(&feed, "riscv").is_none());
    }

    #[test]
    fn rejects_unsafe_msi_names_and_bad_feeds() {
        let evil = FEED.replace("tailscale-setup-1.104.1-amd64.msi", "x.msi\\\" & calc");
        assert!(pick_msi(&parse_feed(&evil).unwrap(), "amd64").is_none());
        assert!(parse_feed("not json").is_err());
        assert!(parse_feed("{}").is_err());
        assert!(!is_safe_msi_name("../tailscale-setup-1.msi"));
        assert!(!is_safe_msi_name("tailscale-setup-1.exe"));
    }

    #[test]
    fn parses_sha256_files() {
        let h = "6da8bcdb0d45a214cae0e8a88c2987ad48dec134bf04dffb9c05f1354c02b0b4";
        assert_eq!(parse_sha256(h).as_deref(), Some(h));
        assert_eq!(parse_sha256(&format!("{h}\n")).as_deref(), Some(h));
        assert_eq!(
            parse_sha256(&format!("{}  file.msi", h.to_uppercase())).as_deref(),
            Some(h)
        );
        assert_eq!(parse_sha256("<html>404</html>"), None);
        assert_eq!(parse_sha256(&h[..63]), None);
    }

    #[test]
    fn hashes_a_file() {
        let dir = std::env::temp_dir().join(format!("kynthos-ts-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let f = dir.join("abc.bin");
        std::fs::write(&f, b"abc").unwrap();
        assert_eq!(sha256_file(&f).unwrap(), HASH_OF_ABC);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn parses_every_backend_state_fixture() {
        let cases = [
            ("running.json", Backend::Running),
            ("needs_login.json", Backend::NeedsLogin),
            ("needs_machine_auth.json", Backend::NeedsMachineAuth),
            ("stopped.json", Backend::Stopped),
            ("starting.json", Backend::Starting),
            ("no_state.json", Backend::NoState),
        ];
        for (file, want) in cases {
            let s = parse_status(&fixture(file)).unwrap_or_else(|e| panic!("{file}: {e}"));
            assert_eq!(s.backend, want, "{file}");
        }
        let unknown = parse_status(r#"{"BackendState":"Weird"}"#).unwrap();
        assert_eq!(unknown.backend, Backend::Unknown("Weird".into()));
    }

    #[test]
    fn running_fixture_has_ips_and_dns_name() {
        let s = parse_status(&fixture("running.json")).unwrap();
        assert_eq!(s.ips, vec!["100.64.0.10", "fd7a:115c:a1e0::10"]);
        assert_eq!(
            s.dns_name.as_deref(),
            Some("example-pc.tailnet-example.ts.net")
        );
        assert!(s.auth_url.is_none());
        assert_eq!(s.version.as_deref(), Some("1.102.2-tabcdef123"));
    }

    #[test]
    fn needs_login_fixture_has_auth_url() {
        let s = parse_status(&fixture("needs_login.json")).unwrap();
        assert_eq!(
            s.auth_url.as_deref(),
            Some("https://login.tailscale.com/a/EXAMPLECODE")
        );
        assert!(s.ips.is_empty());
    }

    #[test]
    fn auth_url_safety() {
        assert!(is_safe_auth_url("https://login.tailscale.com/a/abc123"));
        assert!(!is_safe_auth_url("http://login.tailscale.com/a/abc"));
        assert!(!is_safe_auth_url(
            "https://login.tailscale.com.evil.com/a/abc"
        ));
        assert!(!is_safe_auth_url("https://evil.com/login.tailscale.com"));
        assert!(!is_safe_auth_url("https://login.tailscale.com/a/x&calc"));
        assert!(!is_safe_auth_url("file:///c:/x"));
        assert!(!is_safe_auth_url(r"https://evil.com\login.tailscale.com"));
        assert!(!is_safe_auth_url(
            "https://login.tailscale.com@evil.com/a/x"
        ));
    }

    #[test]
    fn maps_states_to_away_status() {
        let st = |f: &str| Some(parse_status(&fixture(f)).unwrap());
        let inst = Some("1.102.2".to_string());
        let latest = Some("1.104.1".to_string());
        let map = |i: Option<String>, s: Option<TsStatus>, opened: bool| {
            away_status_from(i, s, latest.clone(), opened).state
        };
        assert_eq!(map(None, None, false), "notInstalled");
        assert_eq!(map(inst.clone(), None, false), "installed");
        assert_eq!(map(inst.clone(), st("running.json"), false), "running");
        assert_eq!(
            map(inst.clone(), st("needs_login.json"), false),
            "needsLogin"
        );
        assert_eq!(map(inst.clone(), st("needs_login.json"), true), "waiting");
        assert_eq!(
            map(inst.clone(), st("needs_machine_auth.json"), false),
            "waiting"
        );
        assert_eq!(map(inst.clone(), st("starting.json"), false), "waiting");
        assert_eq!(map(inst.clone(), st("stopped.json"), false), "stopped");
        assert_eq!(map(inst.clone(), st("no_state.json"), false), "installed");
        let weird = Some(parse_status(r#"{"BackendState":"Weird"}"#).unwrap());
        assert_eq!(map(inst.clone(), weird, false), "error");
        let running = away_status_from(inst.clone(), st("running.json"), latest.clone(), false);
        assert_eq!(running.installed_version.as_deref(), Some("1.102.2"));
        assert_eq!(running.latest_version.as_deref(), Some("1.104.1"));
        assert!(running.ips.is_some() && running.dns_name.is_some());
        let login = away_status_from(inst, st("needs_login.json"), latest, false);
        assert!(login.auth_url.is_some());
    }

    #[test]
    fn finds_auth_url_after_a_few_polls() {
        let runner = FakeRunner::new(vec![
            FakeRunner::ok(&fixture("starting.json")),
            FakeRunner::ok(&fixture("no_state.json")),
            FakeRunner::ok(&fixture("needs_login.json")),
        ]);
        let sleeps = Cell::new(0);
        let url = find_auth_url(&runner, 10, &|| sleeps.set(sleeps.get() + 1));
        assert_eq!(
            url.as_deref(),
            Some("https://login.tailscale.com/a/EXAMPLECODE")
        );
        assert_eq!(sleeps.get(), 2);
    }

    #[test]
    fn auth_url_search_gives_up_and_stops_when_running() {
        let runner = FakeRunner::new(vec![]);
        assert_eq!(find_auth_url(&runner, 3, &|| {}), None);
        let running = FakeRunner::new(vec![FakeRunner::ok(&fixture("running.json"))]);
        assert_eq!(find_auth_url(&running, 5, &|| {}), None);
        assert_eq!(running.calls.lock().unwrap().len(), 1);
    }

    #[test]
    fn install_args_are_quiet_and_unattended() {
        assert!(MSI_ARGS.contains(&"/qn"));
        assert!(MSI_ARGS.contains(&"/norestart"));
        assert!(MSI_ARGS.contains(&"TS_UNATTENDEDMODE=always"));
        assert_eq!(MSI_SIGNERS, ["Tailscale Inc."]);
    }

    #[test]
    fn an_older_feed_never_replaces_a_newer_install() {
        assert!(is_downgrade(Some("1.104.1"), "1.100.0"));
        assert!(!is_downgrade(Some("1.102.2"), "1.104.1"));
        assert!(!is_downgrade(Some("1.104.1"), "1.104.1"));
        assert!(!is_downgrade(None, "1.100.0"));
        assert!(!is_downgrade(Some("unknown"), "1.100.0"));
    }

    fn decode_script(call: &str) -> String {
        use base64::Engine as _;
        let b64 = call.split("-EncodedCommand ").nth(1).unwrap().trim();
        let raw = base64::engine::general_purpose::STANDARD
            .decode(b64)
            .unwrap();
        let units: Vec<u16> = raw
            .chunks(2)
            .map(|c| u16::from_le_bytes([c[0], c[1]]))
            .collect();
        String::from_utf16(&units).unwrap()
    }

    struct FakeNet {
        sha_text: String,
        payload: Vec<u8>,
        feed_ok: bool,
        downloads: Mutex<u32>,
    }

    impl FakeNet {
        fn new(payload: &[u8], sha: &str) -> Self {
            Self {
                sha_text: sha.into(),
                payload: payload.to_vec(),
                feed_ok: true,
                downloads: Mutex::new(0),
            }
        }
    }

    impl Net for FakeNet {
        fn get_text(&self, url: &str) -> Result<String, String> {
            if !self.feed_ok {
                return Err("offline".into());
            }
            if url == FEED_URL {
                Ok(FEED.into())
            } else {
                Ok(self.sha_text.clone())
            }
        }
        fn download(&self, _url: &str, dest: &Path) -> Result<(), String> {
            *self.downloads.lock().unwrap() += 1;
            std::fs::create_dir_all(dest.parent().unwrap()).unwrap();
            std::fs::write(dest, &self.payload).map_err(|e| e.to_string())
        }
    }

    fn work_dir() -> PathBuf {
        std::env::temp_dir().join(format!("kynthos-tsi-{}", uuid::Uuid::new_v4()))
    }

    #[test]
    fn installs_through_the_staged_elevated_script() {
        let dir = work_dir();
        let net = FakeNet::new(b"abc", HASH_OF_ABC);
        let elevator = FakeElevator::new(0);
        let out = install_latest(&net, &elevator, &dir, "amd64", Some("1.102.2")).unwrap();
        assert_eq!(
            out,
            InstallOutcome::Installed {
                version: "1.104.1".into()
            }
        );
        let calls = elevator.calls.lock().unwrap();
        assert_eq!(calls.len(), 1);
        assert!(calls[0].to_lowercase().contains("powershell.exe"));
        let script = decode_script(&calls[0]);
        // The check and the run both happen on the staged copy, after the prompt.
        assert!(script.contains(HASH_OF_ABC));
        assert!(script.contains("'Tailscale Inc.'"));
        assert!(script.contains("Get-FileHash -Algorithm SHA256 -LiteralPath $file"));
        assert!(script.contains("Get-AuthenticodeSignature -LiteralPath $file"));
        assert!(script.contains("msiexec.exe"));
        assert!(script.contains("'/i', ('\"' + $file + '\"')"));
        assert!(script.contains("TS_UNATTENDEDMODE=always"));
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn hash_mismatch_never_runs_the_installer_and_removes_the_file() {
        let dir = work_dir();
        let net = FakeNet::new(b"tampered", HASH_OF_ABC);
        let elevator = FakeElevator::new(0);
        let e = install_latest(&net, &elevator, &dir, "amd64", None).unwrap_err();
        assert_eq!(e.code, "checksumMismatch");
        assert!(elevator.calls.lock().unwrap().is_empty());
        assert!(!dir.join("tailscale-setup-1.104.1-amd64.msi").exists());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn a_file_swapped_while_the_prompt_was_open_is_caught_inside_the_elevated_step() {
        let dir = work_dir();
        let net = FakeNet::new(b"abc", HASH_OF_ABC);
        // The elevated script answers 9001: the staged copy did not match.
        let elevator = FakeElevator::new(9001);
        let e = install_latest(&net, &elevator, &dir, "amd64", None).unwrap_err();
        assert_eq!(e.code, "checksumMismatch");
        assert!(!dir.join("tailscale-setup-1.104.1-amd64.msi").exists());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn a_wrong_signer_is_reported_by_the_elevated_step() {
        let dir = work_dir();
        let net = FakeNet::new(b"abc", HASH_OF_ABC);
        let elevator = FakeElevator::new(9002);
        let e = install_latest(&net, &elevator, &dir, "amd64", None).unwrap_err();
        assert_eq!(e.code, "signatureBad");
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn an_older_feed_is_refused_before_anything_is_downloaded() {
        let dir = work_dir();
        let net = FakeNet::new(b"abc", HASH_OF_ABC);
        let elevator = FakeElevator::new(0);
        let e = install_latest(&net, &elevator, &dir, "amd64", Some("1.200.0")).unwrap_err();
        assert_eq!(e.code, "olderVersion");
        assert_eq!(*net.downloads.lock().unwrap(), 0);
        assert!(elevator.calls.lock().unwrap().is_empty());
    }

    #[test]
    fn exit_codes_map_to_outcomes() {
        for (code, want) in [
            (3010, "restart"),
            (1223, "cancelled"),
            (1603, "installFailed"),
        ] {
            let dir = work_dir();
            let net = FakeNet::new(b"abc", HASH_OF_ABC);
            let elevator = FakeElevator::new(code);
            let res = install_latest(&net, &elevator, &dir, "amd64", None);
            match want {
                "restart" => assert!(matches!(
                    res,
                    Ok(InstallOutcome::InstalledRestartNeeded { .. })
                )),
                other => assert_eq!(res.unwrap_err().code, other),
            }
            let _ = std::fs::remove_dir_all(dir);
        }
    }

    #[test]
    fn offline_is_a_plain_message() {
        let dir = work_dir();
        let mut net = FakeNet::new(b"abc", HASH_OF_ABC);
        net.feed_ok = false;
        let e = install_latest(&net, &FakeElevator::new(0), &dir, "amd64", None).unwrap_err();
        assert_eq!(e.code, "noInternet");
        assert_eq!(*net.downloads.lock().unwrap(), 0);
    }

    #[test]
    fn reads_status_through_the_cli_runner() {
        let runner = FakeRunner::new(vec![FakeRunner::ok(&fixture("running.json"))]);
        assert_eq!(read_status(&runner).unwrap().backend, Backend::Running);
        let down = FakeRunner::new(vec![FakeRunner::code(
            1,
            "failed to connect to local tailscaled",
        )]);
        assert!(read_status(&down).is_none());
        let v = FakeRunner::new(vec![FakeRunner::ok("1.102.2\n  tailscale commit: abc\n")]);
        assert_eq!(installed_version(&v, true).as_deref(), Some("1.102.2"));
        assert_eq!(installed_version(&v, false), None);
    }
}
