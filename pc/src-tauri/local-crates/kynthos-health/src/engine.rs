//! Read-only look at the streaming engine (Vibepollo) and the PC around it: service state,
//! web page, encoder, installed version, firewall rules, device list, LAN switch, network type.
//! Nothing in this file changes anything on the PC.

use crate::report::{EncoderStatus, EngineSnapshot, FirewallSnapshot, ServiceState};
use crate::sys::{CommandRunner, data_dir};
use serde_json::Value;
use std::path::{Path, PathBuf};
use std::time::Duration;

pub const HOST_URL: &str = "https://localhost:47990";
pub const SERVICE_NAME: &str = "ApolloService";

// ---------------------------------------------------------------------------------------------
// Pure parsers
// ---------------------------------------------------------------------------------------------

pub fn parse_sc_query(stdout: &str, exit_code: i32) -> ServiceState {
    if exit_code == 1060 || stdout.contains("1060") || stdout.contains("does not exist") {
        return ServiceState::NotInstalled;
    }
    let state = stdout.lines().find(|l| l.trim_start().starts_with("STATE"));
    match state {
        Some(l) if l.contains("RUNNING") => ServiceState::Running,
        Some(l) if l.contains("STOPPED") => ServiceState::Stopped,
        Some(_) => ServiceState::Other,
        None => ServiceState::NotInstalled,
    }
}

/// `encoder_status` of `/api/metadata`: a word, or an object holding one.
pub fn parse_encoder_status(metadata: &Value) -> EncoderStatus {
    let raw = metadata
        .get("encoder_status")
        .or_else(|| metadata.get("encoderStatus"));
    let word = match raw {
        Some(Value::String(s)) => Some(s.as_str()),
        Some(Value::Object(o)) => o.get("status").and_then(Value::as_str),
        _ => None,
    };
    match word.map(str::to_ascii_lowercase).as_deref() {
        Some("ready") | Some("ok") => EncoderStatus::Ready,
        Some("failed") | Some("error") => EncoderStatus::Failed,
        _ => EncoderStatus::Unknown,
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FirewallRule {
    pub name: String,
    pub enabled: bool,
    pub allow: bool,
    pub program: String,
    /// The `Profiles:` line, e.g. `Domain,Private,Public` (empty when netsh did not print one).
    pub profiles: String,
    /// The `RemoteIP:` line, e.g. `LocalSubnet` or `Any`.
    pub remote_ip: String,
}

impl FirewallRule {
    /// True when the rule covers Private, Domain and Public networks (or says `Any`).
    pub fn covers_all_profiles(&self) -> bool {
        let p = self.profiles.to_ascii_lowercase();
        p == "any"
            || p == "all"
            || ["private", "domain", "public"]
                .iter()
                .all(|n| p.contains(n))
    }

    /// True when only the local subnet may reach the rule (nothing opened to the internet).
    pub fn is_local_subnet_only(&self) -> bool {
        self.remote_ip.trim().eq_ignore_ascii_case("localsubnet")
    }

    /// True when `RemoteIP` includes `LocalSubnet` (possibly alongside specific ranges such as
    /// Tailscale's `100.64.0.0/10`) and is not open to `Any` (`*`, `0.0.0.0/0`).
    pub fn covers_local_subnet(&self) -> bool {
        let tokens: Vec<&str> = self
            .remote_ip
            .split(',')
            .map(str::trim)
            .filter(|t| !t.is_empty())
            .collect();
        tokens.iter().any(|t| t.eq_ignore_ascii_case("localsubnet"))
            && !tokens
                .iter()
                .any(|t| t.eq_ignore_ascii_case("any") || *t == "*" || *t == "0.0.0.0/0")
    }
}

/// Parses `netsh advfirewall firewall show rule name=all dir=in verbose`.
pub fn parse_firewall_rules(text: &str) -> Vec<FirewallRule> {
    let mut rules = Vec::new();
    let mut current: Option<FirewallRule> = None;
    for line in text.lines() {
        let Some((key, value)) = line.split_once(':') else {
            continue;
        };
        let (key, value) = (key.trim(), value.trim());
        match key {
            "Rule Name" => {
                if let Some(rule) = current.take() {
                    rules.push(rule);
                }
                current = Some(FirewallRule {
                    name: value.into(),
                    enabled: false,
                    allow: false,
                    program: String::new(),
                    profiles: String::new(),
                    remote_ip: String::new(),
                });
            }
            "Profiles" => {
                if let Some(r) = current.as_mut() {
                    r.profiles = value.into();
                }
            }
            "RemoteIP" => {
                if let Some(r) = current.as_mut() {
                    r.remote_ip = value.into();
                }
            }
            "Enabled" => {
                if let Some(r) = current.as_mut() {
                    r.enabled = value.eq_ignore_ascii_case("yes");
                }
            }
            "Action" => {
                if let Some(r) = current.as_mut() {
                    r.allow = value.eq_ignore_ascii_case("allow");
                }
            }
            "Program" => {
                if let Some(r) = current.as_mut() {
                    r.program = value.into();
                }
            }
            _ => {}
        }
    }
    if let Some(rule) = current {
        rules.push(rule);
    }
    rules
}

/// A path as compared in firewall rules: lower case, one kind of slash.
fn normal_program(p: &str) -> String {
    p.trim().replace('/', "\\").to_ascii_lowercase()
}

pub fn has_allow_rule_for(rules: &[FirewallRule], program: &Path) -> bool {
    let want = normal_program(&program.to_string_lossy());
    rules
        .iter()
        .any(|r| r.enabled && r.allow && normal_program(&r.program) == want)
}

/// The home-network rule Kynthos adds: allowed, on every network profile, local subnet only. When
/// `program` is given the rule must name that exact program, so a rule left over from an older
/// install folder does not count.
pub fn has_lan_rule(rules: &[FirewallRule], name: &str, program: Option<&Path>) -> bool {
    let want = program.map(|p| normal_program(&p.to_string_lossy()));
    rules.iter().any(|r| {
        r.enabled
            && r.allow
            && r.name.eq_ignore_ascii_case(name)
            && r.covers_all_profiles()
            && r.covers_local_subnet()
            && want
                .as_ref()
                .is_none_or(|w| normal_program(&r.program) == *w)
    })
}

pub fn has_named_allow_rule(rules: &[FirewallRule], name: &str) -> bool {
    rules
        .iter()
        .any(|r| r.enabled && r.allow && r.name.eq_ignore_ascii_case(name))
}

/// Count of paired devices in `devices.json` (`{"devices": [...]}`, a bare array, or an object map).
pub fn count_devices(json: &Value) -> Option<usize> {
    match json {
        Value::Array(a) => Some(a.len()),
        Value::Object(o) => match o.get("devices") {
            Some(Value::Array(a)) => Some(a.len()),
            Some(Value::Object(m)) => Some(m.len()),
            Some(_) => None,
            None => Some(o.len()),
        },
        _ => None,
    }
}

/// Public network connected on a non Tailscale adapter that leads to the home router.
/// Input lines: `alias|category` or `alias|category|has_gateway`. A network with no default
/// gateway (the PC's own hotspot, a cable straight to another PC) is Public by design and
/// never hides this PC from the home network, so it is not reported.
pub fn any_public_network(lines: &str) -> Option<bool> {
    let mut seen = false;
    let mut public = false;
    for line in lines.lines().map(str::trim).filter(|l| !l.is_empty()) {
        let mut parts = line.split('|');
        let (Some(alias), Some(category)) = (parts.next(), parts.next()) else {
            continue;
        };
        seen = true;
        let no_gateway = parts
            .next()
            .is_some_and(|g| g.trim().eq_ignore_ascii_case("false"));
        if category.trim().eq_ignore_ascii_case("Public")
            && !no_gateway
            && !alias.to_ascii_lowercase().contains("tailscale")
        {
            public = true;
        }
    }
    seen.then_some(public)
}

// ---------------------------------------------------------------------------------------------
// Probes against the real PC (read only)
// ---------------------------------------------------------------------------------------------

pub fn service_state_for(runner: &dyn CommandRunner, service_name: &str) -> ServiceState {
    match runner.run("sc.exe", &["query".into(), service_name.into()]) {
        Ok(out) => parse_sc_query(&out.stdout, out.code),
        Err(e) => {
            tracing::warn!("sc query failed: {e}");
            ServiceState::Other
        }
    }
}

pub fn service_state(runner: &dyn CommandRunner) -> ServiceState {
    service_state_for(runner, SERVICE_NAME)
}

fn host_client(timeout: Duration) -> Option<reqwest::blocking::Client> {
    // The host serves a self-signed certificate and this only talks to localhost: the first
    // certificate is pinned (shared with the Apollo client) and a different one is refused.
    let tls = match kynthos_apollo::host_pin::pinned_tls_config() {
        Ok(tls) => tls,
        Err(e) => {
            tracing::warn!("host TLS setup failed: {e}");
            return None;
        }
    };
    reqwest::blocking::Client::builder()
        .use_preconfigured_tls(tls)
        .timeout(timeout)
        .build()
        .ok()
}

/// What asking the host's web page found.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WebProbe {
    Reachable,
    /// The host answered with a certificate Kynthos does not trust (or the pin file is damaged).
    PinMismatch,
    Down,
}

/// Asks the host's web page once, pinned.
pub fn web_probe() -> WebProbe {
    let Some(client) = host_client(Duration::from_secs(4)) else {
        return WebProbe::Down;
    };
    match client.get(format!("{HOST_URL}/api/auth/status")).send() {
        Ok(_) => WebProbe::Reachable,
        Err(e) => {
            let why = kynthos_apollo::host_pin::explain(&e);
            if kynthos_apollo::host_pin::is_mismatch(&why) {
                tracing::warn!("{why}");
                WebProbe::PinMismatch
            } else {
                WebProbe::Down
            }
        }
    }
}

/// True when the host's web page answers at all.
pub fn web_reachable() -> bool {
    web_probe() == WebProbe::Reachable
}

/// Encoder state from `/api/metadata` using the saved host login. Unknown when there is no login
/// or the host does not answer (never an error).
pub fn encoder_status() -> EncoderStatus {
    let Ok((user, pass)) = kynthos_apollo::credentials::apollo_login() else {
        return EncoderStatus::Unknown;
    };
    let Some(client) = host_client(Duration::from_secs(6)) else {
        return EncoderStatus::Unknown;
    };
    let login = client
        .post(format!("{HOST_URL}/api/auth/login"))
        .json(&serde_json::json!({ "username": user, "password": pass, "remember_me": false }))
        .send();
    let Ok(login) = login else {
        return EncoderStatus::Unknown;
    };
    let cookie = login
        .headers()
        .get_all(reqwest::header::SET_COOKIE)
        .iter()
        .filter_map(|v| v.to_str().ok())
        .find(|c| c.starts_with("__Host-apollo_session="))
        .and_then(|c| c.split(';').next())
        .map(str::to_string);
    let Some(cookie) = cookie else {
        return EncoderStatus::Unknown;
    };
    let meta = client
        .get(format!("{HOST_URL}/api/metadata"))
        .header(reqwest::header::COOKIE, cookie)
        .send()
        .and_then(|r| r.json::<Value>());
    match meta {
        Ok(json) => parse_encoder_status(&json),
        Err(_) => EncoderStatus::Unknown,
    }
}

/// The engine program as the Windows service itself says it (the service's registered path,
/// which only an administrator can change), never from the user-writable override file. This is
/// the only engine path an elevated step may use.
pub fn trusted_engine_exe() -> Option<PathBuf> {
    use kynthos_apollo::host::{HostProbe, SystemProbe};
    let service_dir = SystemProbe.service_dir(SERVICE_NAME)?;
    Some(service_dir.parent()?.join("sunshine.exe"))
}

pub fn host_exe() -> PathBuf {
    kynthos_apollo::host::current()
        .install_dir()
        .join("sunshine.exe")
}

pub fn installed_version(runner: &dyn CommandRunner, exe: &Path) -> Option<String> {
    if !exe.exists() {
        return None;
    }
    let script = format!(
        "(Get-Item -LiteralPath {}).VersionInfo.ProductVersion",
        crate::sys::ps_quote(&exe.to_string_lossy())
    );
    let out = runner
        .run(
            "powershell.exe",
            &[
                "-NoProfile".into(),
                "-NonInteractive".into(),
                "-Command".into(),
                script,
            ],
        )
        .ok()?;
    crate::report::parse_version(&out.stdout).map(|(a, b, c)| format!("{a}.{b}.{c}"))
}

pub fn firewall_rules(runner: &dyn CommandRunner) -> Option<Vec<FirewallRule>> {
    let out = runner
        .run(
            "netsh.exe",
            &[
                "advfirewall".into(),
                "firewall".into(),
                "show".into(),
                "rule".into(),
                "name=all".into(),
                "dir=in".into(),
                "verbose".into(),
            ],
        )
        .ok()?;
    (out.code == 0).then(|| parse_firewall_rules(&out.stdout))
}

pub fn firewall_snapshot(
    runner: &dyn CommandRunner,
    engine_exe: &Path,
    kynthos_exe: Option<&Path>,
) -> FirewallSnapshot {
    match firewall_rules(runner) {
        Some(rules) => FirewallSnapshot {
            engine_rule: Some(has_allow_rule_for(&rules, engine_exe)),
            // The rule Kynthos itself adds (all profiles, local subnet only). A looser rule that
            // Windows made from its own prompt does not count: it would not match what is added.
            kynthos_rule: Some(
                has_lan_rule(&rules, "Kynthos", kynthos_exe)
                    && has_lan_rule(&rules, "Kynthos beacon", kynthos_exe)
                    && has_lan_rule(&rules, "Kynthos discovery", kynthos_exe),
            ),
        },
        None => FirewallSnapshot {
            engine_rule: None,
            kynthos_rule: None,
        },
    }
}

pub fn paired_device_count() -> Option<usize> {
    let text = std::fs::read_to_string(data_dir().join("remote").join("devices.json")).ok();
    match text {
        None => Some(0),
        Some(t) => {
            count_devices(&serde_json::from_str::<Value>(t.trim_start_matches('\u{feff}')).ok()?)
        }
    }
}

pub fn lan_enabled() -> bool {
    std::fs::read_to_string(data_dir().join("remote").join("lan.json"))
        .ok()
        .and_then(|t| serde_json::from_str::<Value>(&t).ok())
        .and_then(|v| v.get("enabled").and_then(Value::as_bool))
        .unwrap_or(false)
}

pub fn network_is_public(runner: &dyn CommandRunner) -> Option<bool> {
    let script = "Get-NetConnectionProfile | ForEach-Object { $gw = (Get-NetIPConfiguration -InterfaceIndex $_.InterfaceIndex).IPv4DefaultGateway; $_.InterfaceAlias + '|' + $_.NetworkCategory + '|' + [bool]$gw }";
    let out = runner
        .run(
            "powershell.exe",
            &[
                "-NoProfile".into(),
                "-NonInteractive".into(),
                "-Command".into(),
                script.into(),
            ],
        )
        .ok()?;
    any_public_network(&out.stdout)
}

/// Everything about the engine in one read-only pass.
pub fn engine_snapshot(runner: &dyn CommandRunner) -> EngineSnapshot {
    let service = service_state(runner);
    let running = service == ServiceState::Running;
    let version = installed_version(runner, &host_exe());
    if !cfg!(test) {
        // A reinstalled or updated engine may bring a new certificate: drop the old pin.
        kynthos_apollo::host_pin::note_engine_version(version.as_deref());
    }
    let probe = if running { web_probe() } else { WebProbe::Down };
    let reachable = probe == WebProbe::Reachable;
    EngineSnapshot {
        service,
        web_reachable: reachable,
        pin_changed: probe == WebProbe::PinMismatch,
        installed_version: version,
        encoder: if reachable {
            encoder_status()
        } else {
            EncoderStatus::Unknown
        },
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::sys::fakes::FakeRunner;

    const SC_RUNNING: &str = "SERVICE_NAME: ApolloService \n        TYPE               : 10  WIN32_OWN_PROCESS  \n        STATE              : 4  RUNNING \n                                (STOPPABLE, NOT_PAUSABLE)\n";

    #[test]
    fn parses_service_states() {
        assert_eq!(parse_sc_query(SC_RUNNING, 0), ServiceState::Running);
        assert_eq!(
            parse_sc_query(&SC_RUNNING.replace("4  RUNNING", "1  STOPPED"), 0),
            ServiceState::Stopped
        );
        assert_eq!(
            parse_sc_query(&SC_RUNNING.replace("4  RUNNING", "2  START_PENDING"), 0),
            ServiceState::Other
        );
        assert_eq!(
            parse_sc_query(
                "[SC] EnumQueryServicesStatus:OpenService FAILED 1060:\n\nThe specified service does not exist as an installed service.",
                1060
            ),
            ServiceState::NotInstalled
        );
        assert_eq!(parse_sc_query("", 0), ServiceState::NotInstalled);
    }

    #[test]
    fn service_state_uses_runner() {
        let runner = FakeRunner::new(vec![FakeRunner::ok(SC_RUNNING), FakeRunner::ok(SC_RUNNING)]);
        assert_eq!(service_state(&runner), ServiceState::Running);
        assert_eq!(
            service_state_for(&runner, "sunshinesvc"),
            ServiceState::Running
        );
        let calls = runner.calls.lock().unwrap();
        assert_eq!(calls[0], "sc.exe query ApolloService");
        assert_eq!(calls[1], "sc.exe query sunshinesvc");
    }

    #[test]
    fn parses_encoder_status_shapes() {
        let j = |s: &str| serde_json::from_str::<Value>(s).unwrap();
        assert_eq!(
            parse_encoder_status(&j(r#"{"encoder_status":"ready"}"#)),
            EncoderStatus::Ready
        );
        assert_eq!(
            parse_encoder_status(&j(r#"{"encoder_status":"failed"}"#)),
            EncoderStatus::Failed
        );
        assert_eq!(
            parse_encoder_status(&j(r#"{"encoder_status":{"status":"Ready","h264":true}}"#)),
            EncoderStatus::Ready
        );
        assert_eq!(
            parse_encoder_status(&j(r#"{"encoder_status":"unknown"}"#)),
            EncoderStatus::Unknown
        );
        assert_eq!(parse_encoder_status(&j("{}")), EncoderStatus::Unknown);
    }

    const NETSH: &str = "\nRule Name:                            Vibepollo\n----------------------------------------------------------------------\nEnabled:                              Yes\nDirection:                            In\nProfiles:                             Domain,Private,Public\nProtocol:                             Any\nProgram:                              C:\\Program Files\\Apollo\\sunshine.exe\nAction:                               Allow\n\nRule Name:                            Kynthos\n----------------------------------------------------------------------\nEnabled:                              Yes\nProfiles:                             Domain,Private,Public\nRemoteIP:                             LocalSubnet\nProgram:                              D:\\Software\\Kynthos\\Kynthos.exe\nAction:                               Allow\n\nRule Name:                            Kynthos beacon\n----------------------------------------------------------------------\nEnabled:                              Yes\nProfiles:                             Domain,Private,Public\nRemoteIP:                             LocalSubnet\nProgram:                              D:\\Software\\Kynthos\\Kynthos.exe\nAction:                               Allow\n\nRule Name:                            Kynthos discovery\n----------------------------------------------------------------------\nEnabled:                              Yes\nProfiles:                             Domain,Private,Public\nRemoteIP:                             LocalSubnet\nProgram:                              D:\\Software\\Kynthos\\Kynthos.exe\nAction:                               Allow\n\nRule Name:                            Blocked thing\nEnabled:                              Yes\nProgram:                              C:\\Program Files\\Apollo\\other.exe\nAction:                               Block\n\nRule Name:                            Off rule\nEnabled:                              No\nProgram:                              C:\\x\\off.exe\nAction:                               Allow\n";

    #[test]
    fn parses_firewall_rules() {
        let rules = parse_firewall_rules(NETSH);
        assert_eq!(rules.len(), 6);
        assert!(has_allow_rule_for(
            &rules,
            Path::new(r"c:\program files\apollo\SUNSHINE.exe")
        ));
        assert!(!has_allow_rule_for(
            &rules,
            Path::new(r"C:\Program Files\Apollo\other.exe")
        ));
        assert!(!has_allow_rule_for(&rules, Path::new(r"C:\x\off.exe")));
        assert!(has_named_allow_rule(&rules, "kynthos"));
        assert!(!has_named_allow_rule(&rules, "Apollo"));
        assert!(has_lan_rule(&rules, "Kynthos", None));
    }

    #[test]
    fn a_private_only_or_open_to_anyone_rule_is_not_the_lan_rule() {
        let rule = |profiles: &str, remote: &str| FirewallRule {
            name: "Kynthos".into(),
            enabled: true,
            allow: true,
            program: String::new(),
            profiles: profiles.into(),
            remote_ip: remote.into(),
        };
        let lan = |r: FirewallRule| has_lan_rule(&[r], "Kynthos", None);
        assert!(lan(rule("Domain,Private,Public", "LocalSubnet")));
        assert!(lan(rule(
            "Domain,Private,Public",
            "LocalSubnet,100.64.0.0/255.192.0.0"
        )));
        assert!(lan(rule(
            "Domain,Private,Public",
            "LocalSubnet,100.64.0.0/10"
        )));
        assert!(!lan(rule("Private", "LocalSubnet")));
        assert!(!lan(rule("Domain,Private,Public", "Any")));
        assert!(!lan(rule("Domain,Private,Public", "LocalSubnet,Any")));
        assert!(!lan(rule("Domain,Private,Public", "100.64.0.0/10")));
        assert!(!lan(rule(
            "Domain,Private,Public",
            "LocalSubnet/255.255.255.0"
        )));
    }

    #[test]
    fn firewall_snapshot_reports_missing_and_unknown() {
        let runner = FakeRunner::new(vec![FakeRunner::ok(NETSH)]);
        let snap = firewall_snapshot(
            &runner,
            Path::new(r"C:\Program Files\Apollo\sunshine.exe"),
            None,
        );
        assert_eq!(
            snap,
            FirewallSnapshot {
                engine_rule: Some(true),
                kynthos_rule: Some(true)
            }
        );
        let none = FakeRunner::new(vec![FakeRunner::ok(
            "No rules match the specified criteria.",
        )]);
        let snap = firewall_snapshot(&none, Path::new(r"C:\x\sunshine.exe"), None);
        assert_eq!(snap.engine_rule, Some(false));
        let failed = FakeRunner::new(vec![FakeRunner::code(1, "")]);
        assert_eq!(
            firewall_snapshot(&failed, Path::new("x"), None).engine_rule,
            None
        );
    }

    #[test]
    fn a_rule_for_an_old_install_folder_does_not_count() {
        let rules = parse_firewall_rules(NETSH);
        let here = Path::new(r"d:\software\kynthos\KYNTHOS.EXE");
        let moved = Path::new(r"E:\Apps\Kynthos\Kynthos.exe");
        assert!(has_lan_rule(&rules, "Kynthos", Some(here)));
        assert!(!has_lan_rule(&rules, "Kynthos", Some(moved)));
        let engine = Path::new(r"C:\x\sunshine.exe");
        let runner = FakeRunner::new(vec![FakeRunner::ok(NETSH)]);
        assert_eq!(
            firewall_snapshot(&runner, engine, Some(moved)).kynthos_rule,
            Some(false)
        );
        let runner = FakeRunner::new(vec![FakeRunner::ok(NETSH)]);
        assert_eq!(
            firewall_snapshot(&runner, engine, Some(here)).kynthos_rule,
            Some(true)
        );
    }

    #[test]
    fn counts_devices_in_each_shape() {
        let j = |s: &str| serde_json::from_str::<Value>(s).unwrap();
        assert_eq!(
            count_devices(&j(r#"{"devices":[{"id":"a"},{"id":"b"}]}"#)),
            Some(2)
        );
        assert_eq!(count_devices(&j(r#"{"devices":[]}"#)), Some(0));
        assert_eq!(count_devices(&j(r#"[{"id":"a"}]"#)), Some(1));
        assert_eq!(count_devices(&j(r#""x""#)), None);
    }

    #[test]
    fn finds_public_networks_ignoring_tailscale() {
        assert_eq!(
            any_public_network("Tailscale|Private\nHome Wi-Fi|Private\n"),
            Some(false)
        );
        assert_eq!(
            any_public_network("Tailscale|Public\nHome|Private\n"),
            Some(false)
        );
        assert_eq!(
            any_public_network("Tailscale|Private\nHome|Public\n"),
            Some(true)
        );
        assert_eq!(any_public_network(""), None);
    }

    #[test]
    fn hotspot_and_direct_cable_are_not_a_public_wifi() {
        // My-PC on 2026-12-11: home Wi-Fi Private, laptop cable and own hotspot Public.
        let pc = "Tailscale|Private|False\nWi-Fi|Private|True\nEthernet|Public|False\n\
                  Local Area Connection* 10|Public|False\n";
        assert_eq!(any_public_network(pc), Some(false));
        assert_eq!(any_public_network("Wi-Fi|Public|True\n"), Some(true));
    }

    #[test]
    fn installed_version_reads_product_version() {
        let exe = std::env::current_exe().unwrap();
        let runner = FakeRunner::new(vec![FakeRunner::ok("2.0.0\r\n")]);
        assert_eq!(installed_version(&runner, &exe).as_deref(), Some("2.0.0"));
        assert_eq!(
            installed_version(&runner, Path::new(r"C:\no\such\file.exe")),
            None
        );
    }
}
