//! Setup and health checks for "host", "firewall" and "tailscale" (see `super`).
//! Every check is read only; only `fix` changes anything.

use super::{FixResult, Item, Status};
use crate::firewall::RuleState;
use kynthos_apollo::client::{APOLLO_BASE_URL, ApolloClient};
use kynthos_apollo::credentials;
use kynthos_apollo::error::ApolloError;
use kynthos_apollo::perms::{self, AutoGrantSettings, RESTRICTED_MASK};
use kynthos_health::report::ServiceState;
use serde_json::Value;
use std::net::{IpAddr, SocketAddr};
use std::path::{Path, PathBuf};
use std::time::Duration;

pub(super) const HOST_TITLE: &str = "Streaming host";
const HOST_PURPOSE: &str = "Sends this PC's games and screen to your phone and TV with low delay.";

pub(super) const FIREWALL_TITLE: &str = "Firewall";
const FIREWALL_PURPOSE: &str =
    "Lets your phone and TV reach this PC cleanly at home and while away.";
const FIREWALL_HELP_URL: &str = "https://support.microsoft.com/windows/firewall-and-network-protection-in-the-windows-security-app-ec0844f7-aebd-0583-67fe-601ecf5d774f";

pub(super) const TAILSCALE_TITLE: &str = "Play away from home";
const TAILSCALE_PURPOSE: &str =
    "Lets you stream games from this PC over mobile data or away from home.";
const TAILSCALE_DOWNLOAD_URL: &str = "https://tailscale.com/download/windows";

const SERVICE_POLL_ATTEMPTS: u32 = 20;
const TAILSCALE_CONNECT_TIMEOUT: Duration = Duration::from_secs(1);

/// Checks one item. Unknown ids answer a placeholder.
pub async fn check(id: &str) -> Item {
    match id {
        "host" => check_host().await,
        "firewall" => check_firewall().await,
        "tailscale" => check_tailscale().await,
        _ => Item::new(id, id, "", true).status(Status::Optional, "Unknown check."),
    }
}

/// True when a streaming host is installed, its service is running, and its web UI answers.
pub async fn host_ready() -> bool {
    tokio::task::spawn_blocking(|| {
        let probe = probe_host_blocking(false);
        probe.installed && probe.service_state == ServiceState::Running && probe.web_reachable
    })
    .await
    .unwrap_or(false)
}

/// Runs one item's Fix.
pub async fn fix(id: &str) -> FixResult {
    match id {
        "host" => fix_host().await,
        "firewall" => fix_firewall().await,
        "tailscale" => fix_tailscale().await,
        _ => FixResult::Failed(format!("There is no setup item called \"{id}\".")),
    }
}

// ------------------------------------------------------------------ host

/// Local and web probe results for the streaming host check.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HostProbe {
    pub installed: bool,
    pub host_name: String,
    pub version: Option<String>,
    pub service_state: ServiceState,
    pub web_reachable: bool,
    /// Number of paired host clients still on `RESTRICTED_MASK`, or `None` when not checked.
    pub restricted_clients: Option<usize>,
    /// Plain note when paired host clients could not be read (for example host login failed).
    pub clients_note: Option<String>,
    pub auto_grant: bool,
    pub restart_rights_granted: bool,
}

/// Counts paired host clients still on `RESTRICTED_MASK` (no launch permission).
pub fn count_restricted_clients(list: &Value) -> usize {
    list.get("named_certs")
        .and_then(Value::as_array)
        .map_or(0, |certs| {
            certs
                .iter()
                .filter(|c| {
                    c.get("perm").and_then(Value::as_u64) == Some(RESTRICTED_MASK)
                        && c.get("uuid").and_then(Value::as_str).is_some()
                })
                .count()
        })
}

/// Pure decision for the `"host"` item from probe inputs.
pub fn decide_host(probe: &HostProbe) -> Item {
    let mut item = Item::new("host", HOST_TITLE, HOST_PURPOSE, false);
    if !probe.installed {
        return item
            .status(Status::Needs, "No streaming host is installed on this PC.")
            .step("Install Vibepollo (recommended), Apollo, or Sunshine on this PC.")
            .step("Open Kynthos again; Kynthos finds it by itself.")
            .link("Vibepollo", "https://github.com/Nonary/Vibepollo")
            .link("Apollo", "https://github.com/ClassicOldSong/Apollo")
            .link("Sunshine", "https://github.com/LizardByte/Sunshine");
    }

    item = item.detail("host", &probe.host_name);
    if let Some(version) = &probe.version {
        item = item.detail("version", version);
    }
    let label = match &probe.version {
        Some(v) => format!("{} {v}", probe.host_name),
        None => probe.host_name.clone(),
    };

    if probe.service_state != ServiceState::Running || !probe.web_reachable {
        let summary = match probe.service_state {
            ServiceState::Stopped => format!("{label} is not running."),
            ServiceState::Other => format!("{label} is starting or stopping."),
            ServiceState::NotInstalled => format!("{label} service is not installed."),
            ServiceState::Running => {
                format!("{label} is running, but its control page is not answering.")
            }
        };
        return item
            .status(Status::Problem, summary)
            .step("Press Restart the streaming host to start it again.")
            .fix("Restart the streaming host", !probe.restart_rights_granted);
    }

    match probe.restricted_clients {
        Some(n) if n > 0 => {
            let devices = if n == 1 {
                "1 paired device cannot start games yet.".to_string()
            } else {
                format!("{n} paired devices cannot start games yet.")
            };
            item.status(
                Status::Problem,
                format!("{label} is running, but {devices}"),
            )
            .step("Press Let phones start games so paired phones and TVs can launch games.")
            .fix("Let phones start games", false)
        }
        Some(_) => {
            let summary = if probe.auto_grant {
                format!("{label} is running. Phones can start games.")
            } else {
                format!(
                    "{label} is running. Phones can start games, and automatic permission for new devices is off."
                )
            };
            item.status(Status::Ready, summary)
        }
        None => {
            let note = probe.clients_note.as_deref().unwrap_or(
                "Could not check whether phones can start games because the host login failed.",
            );
            item.status(Status::Ready, format!("{label} is running. {note}"))
        }
    }
}

fn host_exe_in(dir: &Path) -> Option<PathBuf> {
    let sunshine = dir.join("sunshine.exe");
    if sunshine.is_file() {
        return Some(sunshine);
    }
    let apollo = dir.join("apollo.exe");
    if apollo.is_file() {
        return Some(apollo);
    }
    None
}

struct HostLocalProbe {
    installed: bool,
    host_name: String,
    service_name: String,
    version: Option<String>,
    service_state: ServiceState,
    web_reachable: bool,
    auto_grant: bool,
    restart_rights_granted: bool,
    client: Option<Result<ApolloClient, ApolloError>>,
}

fn build_client_blocking(prefer_cookie_for_write: bool) -> Result<ApolloClient, ApolloError> {
    let token = credentials::vibepollo_token().ok().flatten();
    let login = credentials::apollo_login();
    let read_token = credentials::read_token().ok().flatten();

    let (user, pass, use_token) = match login {
        Ok((u, p)) => (u, p, if prefer_cookie_for_write { None } else { token }),
        Err(_) if token.is_some() || (!prefer_cookie_for_write && read_token.is_some()) => {
            (String::new(), String::new(), token)
        }
        Err(e) => return Err(e),
    };

    Ok(
        ApolloClient::with_options(APOLLO_BASE_URL.into(), user, pass, use_token)?
            .with_read_token(read_token),
    )
}

fn probe_host_blocking(prefer_cookie_for_write: bool) -> HostLocalProbe {
    let host_info = kynthos_apollo::host::refresh();
    let host_name = host_info.display_name().to_string();
    let service_name = host_info.service_name.clone();
    let exe = host_exe_in(&host_info.install_dir());
    let runner = kynthos_health::sys::SystemRunner;
    let version = exe
        .as_deref()
        .and_then(|p| kynthos_health::engine::installed_version(&runner, p));
    let service_state = kynthos_health::engine::service_state_for(&runner, &service_name);
    let installed = service_state != ServiceState::NotInstalled || version.is_some();

    if !installed {
        return HostLocalProbe {
            installed: false,
            host_name,
            service_name,
            version: None,
            service_state,
            web_reachable: false,
            auto_grant: true,
            restart_rights_granted: false,
            client: None,
        };
    }

    let web_reachable = if service_state == ServiceState::Running {
        kynthos_health::engine::web_reachable()
    } else {
        false
    };
    let restart_rights_granted =
        kynthos_health::repair::has_restart_rights_for(&runner, &service_name);
    let auto_grant = AutoGrantSettings::load().auto_grant_permissions;
    let client = if service_state == ServiceState::Running && web_reachable {
        Some(build_client_blocking(prefer_cookie_for_write))
    } else {
        None
    };

    HostLocalProbe {
        installed,
        host_name,
        service_name,
        version,
        service_state,
        web_reachable,
        auto_grant,
        restart_rights_granted,
        client,
    }
}

async fn check_host() -> Item {
    let Ok(local) = tokio::task::spawn_blocking(|| probe_host_blocking(false)).await else {
        return Item::new("host", HOST_TITLE, HOST_PURPOSE, false)
            .status(Status::Problem, "Could not check the streaming host.");
    };

    let (restricted_clients, clients_note) = match local.client {
        Some(Ok(client)) => match client.clients().await {
            Ok(list) => (Some(count_restricted_clients(&list)), None),
            Err(ApolloError::MissingCredential(_)) => (
                None,
                Some("Host login is not saved, so device permissions could not be checked.".into()),
            ),
            Err(ApolloError::Auth(_)) | Err(ApolloError::Http(401 | 403, _)) => (
                None,
                Some(
                    "Could not check whether phones can start games because the host login failed."
                        .into(),
                ),
            ),
            Err(_) => (
                None,
                Some("Could not check whether phones can start games right now.".into()),
            ),
        },
        Some(Err(ApolloError::MissingCredential(_))) => (
            None,
            Some("Host login is not saved, so device permissions could not be checked.".into()),
        ),
        Some(Err(_)) => (
            None,
            Some(
                "Could not check whether phones can start games because the host login failed."
                    .into(),
            ),
        ),
        None => (None, None),
    };

    decide_host(&HostProbe {
        installed: local.installed,
        host_name: local.host_name,
        version: local.version,
        service_state: local.service_state,
        web_reachable: local.web_reachable,
        restricted_clients,
        clients_note,
        auto_grant: local.auto_grant,
        restart_rights_granted: local.restart_rights_granted,
    })
}

async fn fix_host() -> FixResult {
    let Ok(local) = tokio::task::spawn_blocking(|| probe_host_blocking(true)).await else {
        return FixResult::Failed("Could not inspect the streaming host.".into());
    };
    if !local.installed {
        return FixResult::Failed("No streaming host is installed on this PC.".into());
    }

    if local.service_state != ServiceState::Running || !local.web_reachable {
        let service_name = local.service_name;
        let step = tokio::task::spawn_blocking(move || {
            kynthos_health::repair::restart_service_named(
                &kynthos_health::sys::SystemRunner,
                &kynthos_health::sys::UacElevator,
                &service_name,
                SERVICE_POLL_ATTEMPTS,
                &|| std::thread::sleep(Duration::from_secs(1)),
            )
        })
        .await;
        return match step {
            Ok(res) if res.ok => FixResult::Done,
            Ok(res) => plain_restart_error(&res.message),
            Err(e) => {
                tracing::warn!("setup_health/net: restart streaming host: {e}");
                FixResult::Failed(
                    "The streaming host could not be restarted. Restart the PC and try again."
                        .into(),
                )
            }
        };
    }

    let client = match local.client {
        Some(Ok(c)) => c,
        Some(Err(e)) => return plain_apollo_error("connect to the streaming host", &e),
        None => {
            return FixResult::Failed("The streaming host is not answering right now.".into());
        }
    };

    let list = match client.clients().await {
        Ok(list) => list,
        Err(e) => return plain_apollo_error("read paired devices", &e),
    };

    let Ok((ref_name, mut settings)) =
        tokio::task::spawn_blocking(|| (perms::reference_name(), AutoGrantSettings::load())).await
    else {
        return FixResult::Failed("Could not read Kynthos permission settings.".into());
    };

    let grants = perms::grants_for_with(&list, ref_name.as_deref(), &perms::known_clients());
    for grant in grants {
        if let Err(e) = client.update_client(&grant.update).await {
            return plain_apollo_error("update device permission", &e);
        }
        settings.record(
            &grant.name,
            kynthos_apollo::ist::minute_string(chrono::Utc::now()),
        );
    }
    settings.auto_grant_permissions = true;

    match tokio::task::spawn_blocking(move || settings.save()).await {
        Ok(Ok(())) => FixResult::Done,
        Ok(Err(e)) => {
            tracing::warn!("setup_health/net: save permission settings: {e}");
            FixResult::Failed(
                "Could not save the permission setting. Check free space on the PC and try again."
                    .into(),
            )
        }
        Err(e) => {
            tracing::warn!("setup_health/net: save permission settings: {e}");
            FixResult::Failed(
                "Could not save the permission setting. Check free space on the PC and try again."
                    .into(),
            )
        }
    }
}

fn plain_restart_error(message: &str) -> FixResult {
    if message.contains("chose not to allow") || message.contains("answered No") {
        return FixResult::Failed(message.to_string());
    }
    tracing::warn!("setup_health/net: restart streaming host: {message}");
    FixResult::Failed(
        "The streaming host could not be restarted. Restart the PC and try again.".into(),
    )
}

fn plain_apollo_error(what: &str, e: &ApolloError) -> FixResult {
    tracing::warn!("setup_health/net: {what}: {e}");
    let text = match e {
        ApolloError::MissingCredential(_) => {
            "Host login is not saved on this PC. Add it in Settings and try again."
        }
        ApolloError::Auth(_) | ApolloError::Http(401 | 403, _) => {
            "The streaming host refused the saved login. Check the host login in Settings and try again."
        }
        _ => {
            "Could not update permissions on the streaming host. Check that it is running and try again."
        }
    };
    FixResult::Failed(text.to_string())
}

// ------------------------------------------------------------------ firewall

/// Pure decision for the `"firewall"` item from the netsh rule state.
pub fn decide_firewall(state: Option<RuleState>) -> Item {
    let item = Item::new("firewall", FIREWALL_TITLE, FIREWALL_PURPOSE, false)
        .step("Open Windows Security, then Firewall & network protection.")
        .step("Choose Advanced settings, then Inbound Rules.")
        .step("Open the Kynthos rule (or add an inbound Allow rule for Kynthos on TCP port 47110).")
        .step("Under Scope (Remote IP addresses), allow both Local subnet and 100.64.0.0/10 on Domain, Private, and Public.")
        .link("Windows Firewall help", FIREWALL_HELP_URL);

    match state {
        Some(RuleState::Ok) => item.status(
            Status::Ready,
            "Phones and TVs can reach this PC at home and through the away connection.",
        ),
        Some(RuleState::Missing) => item
            .status(Status::Needs, "No Kynthos firewall rule was found.")
            .fix("Fix the firewall rule", true),
        Some(RuleState::NeedsUpdate) => item
            .status(
                Status::Problem,
                "The Kynthos firewall rule does not allow both your home network and Tailscale.",
            )
            .fix("Fix the firewall rule", true),
        None => item
            .status(Status::Problem, "Windows Firewall could not be checked.")
            .fix("Fix the firewall rule", true),
    }
}

async fn check_firewall() -> Item {
    let state = tokio::task::spawn_blocking(crate::firewall::check_state_blocking)
        .await
        .ok()
        .flatten();
    decide_firewall(state)
}

async fn fix_firewall() -> FixResult {
    use kynthos_setup::elevate::ExitOutcome;
    let exe = match std::env::current_exe() {
        Ok(p) => p,
        Err(e) => {
            tracing::warn!("setup_health/net: find Kynthos executable: {e}");
            return FixResult::Failed(
                "Kynthos could not find its own program on this PC. Restart Kynthos and try again."
                    .into(),
            );
        }
    };
    match kynthos_setup::install_engine::run_firewall(&exe).await {
        Ok(ExitOutcome::Success | ExitOutcome::RestartNeeded) => FixResult::Done,
        Ok(ExitOutcome::UserCancelled) => FixResult::Failed(
            "The Windows permission question was answered No. Press Fix again and choose Yes."
                .into(),
        ),
        Ok(ExitOutcome::Failed(code)) => FixResult::Failed(format!(
            "Windows could not update the firewall rule (code {code})."
        )),
        Ok(_) => FixResult::Failed("Windows could not update the firewall rule.".into()),
        Err(e) => {
            tracing::warn!("setup_health/net: run firewall update: {e}");
            FixResult::Failed(
                "The firewall rule could not be updated. Open Windows Security and allow Kynthos manually."
                    .into(),
            )
        }
    }
}

// ------------------------------------------------------------------ tailscale

/// Probe inputs for the `"tailscale"` item.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TailscaleProbe {
    pub state: String,
    pub dns_name: Option<String>,
    pub listening: bool,
}

/// Pure decision for the `"tailscale"` item from probe inputs.
pub fn decide_tailscale(probe: &TailscaleProbe) -> Item {
    let mut item = Item::new("tailscale", TAILSCALE_TITLE, TAILSCALE_PURPOSE, true);
    if let Some(dns) = probe.dns_name.as_deref().filter(|s| !s.is_empty()) {
        item = item.detail("dns_name", dns);
    }

    match probe.state.as_str() {
        "running" if probe.listening => item.status(
            Status::Ready,
            "The away connection is on. Phones can play away from home.",
        ),
        "running" => item
            .status(
                Status::Problem,
                "Tailscale is running, but Kynthos is not listening on it. Restart Kynthos and check again.",
            )
            .step("Close Kynthos from the system tray and open it again.")
            .step("Press Check to confirm Kynthos is listening on Tailscale."),
        "notInstalled" => item
            .status(
                Status::Optional,
                "Tailscale is not installed. Only needed to play away from home.",
            )
            .step("Press Install Tailscale, or download and install Tailscale for Windows.")
            .step("Sign in to the same Tailscale account on this PC and your phone.")
            .link("Download Tailscale", TAILSCALE_DOWNLOAD_URL)
            .fix("Install Tailscale", true),
        "needsLogin" | "waiting" => item
            .status(
                Status::Needs,
                "Tailscale is installed, but it is not signed in yet.",
            )
            .step("Press Sign in to Tailscale and finish signing in on this PC.")
            .step("Sign in to the same Tailscale account on your phone.")
            .fix("Sign in to Tailscale", false),
        "stopped" => item
            .status(Status::Needs, "Tailscale is installed, but it is stopped.")
            .step("Press Sign in to Tailscale to start Tailscale and sign in on this PC.")
            .step("Sign in to the same Tailscale account on your phone.")
            .fix("Sign in to Tailscale", false),
        "installed" => item
            .status(
                Status::Needs,
                "Tailscale is installed, but it is not running yet.",
            )
            .step("Press Sign in to Tailscale to connect this PC.")
            .step("Sign in to the same Tailscale account on your phone.")
            .fix("Sign in to Tailscale", false),
        _ => item
            .status(
                Status::Problem,
                "Tailscale is not in a ready state. Open Tailscale on this PC to check it.",
            )
            .step("Open Tailscale on this PC and make sure it is signed in and connected."),
    }
}

async fn check_tailscale() -> Item {
    let Ok(away) = tokio::task::spawn_blocking(kynthos_health::away::status).await else {
        return decide_tailscale(&TailscaleProbe {
            state: "error".into(),
            dns_name: None,
            listening: false,
        });
    };

    let listening = if away.state == "running" {
        let ip = tokio::task::spawn_blocking(|| {
            crate::network::tailscale_ipv4_checked()
                .ok()
                .flatten()
                .or_else(crate::network::tailscale_ipv4)
        })
        .await
        .ok()
        .flatten();
        match ip {
            Some(ip) => {
                let addr = SocketAddr::new(IpAddr::V4(ip), crate::REMOTE_PORT);
                tokio::time::timeout(
                    TAILSCALE_CONNECT_TIMEOUT,
                    tokio::net::TcpStream::connect(addr),
                )
                .await
                .is_ok_and(|res| res.is_ok())
            }
            None => false,
        }
    } else {
        false
    };

    decide_tailscale(&TailscaleProbe {
        state: away.state,
        dns_name: away.dns_name,
        listening,
    })
}

async fn fix_tailscale() -> FixResult {
    let Ok(away) = tokio::task::spawn_blocking(kynthos_health::away::status).await else {
        return FixResult::Failed("Could not check Tailscale.".into());
    };
    match away.state.as_str() {
        "notInstalled" => match tokio::task::spawn_blocking(kynthos_health::away::install).await {
            Ok(Ok(())) => FixResult::Done,
            Ok(Err(e)) if e.code == "cancelled" => FixResult::Failed(
                "The Windows permission question was answered No. Press Fix again and choose Yes."
                    .into(),
            ),
            Ok(Err(e)) => {
                if let Some(d) = &e.details {
                    tracing::warn!("setup_health/net: install Tailscale: {d}");
                }
                FixResult::Failed(e.message)
            }
            Err(e) => {
                tracing::warn!("setup_health/net: install Tailscale: {e}");
                FixResult::Failed(
                    "Tailscale could not be installed. Download it from tailscale.com and try again."
                        .into(),
                )
            }
        },
        "needsLogin" | "waiting" | "stopped" | "installed" => {
            match tokio::task::spawn_blocking(kynthos_health::away::start_sign_in).await {
                Ok(Ok(status)) if status.state == "running" => FixResult::Done,
                Ok(Ok(_)) => FixResult::WaitingOnPc(
                    "Finish signing in to Tailscale in the browser on the PC.".into(),
                ),
                Ok(Err(e)) => {
                    if let Some(d) = &e.details {
                        tracing::warn!("setup_health/net: start Tailscale sign in: {d}");
                    }
                    FixResult::Failed(e.message)
                }
                Err(e) => {
                    tracing::warn!("setup_health/net: start Tailscale sign in: {e}");
                    FixResult::Failed(
                        "Tailscale sign in could not be started. Open Tailscale on this PC and sign in."
                            .into(),
                    )
                }
            }
        }
        "running" => FixResult::Failed(
            "Tailscale is already running. Restart Kynthos so it listens on Tailscale.".into(),
        ),
        _ => FixResult::Failed("Tailscale could not be fixed automatically right now.".into()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use kynthos_apollo::perms::{DEFAULT_MASK, REFERENCE_MASK};
    use serde_json::json;

    fn host_probe() -> HostProbe {
        HostProbe {
            installed: true,
            host_name: "Vibepollo".into(),
            version: Some("2.18.9".into()),
            service_state: ServiceState::Running,
            web_reachable: true,
            restricted_clients: Some(0),
            clients_note: None,
            auto_grant: true,
            restart_rights_granted: true,
        }
    }

    #[test]
    fn host_not_installed_is_needs_with_download_links_and_no_fix() {
        let mut p = host_probe();
        p.installed = false;
        p.version = None;
        p.service_state = ServiceState::NotInstalled;
        p.web_reachable = false;
        let item = decide_host(&p);
        assert_eq!(item.status, Status::Needs);
        assert!(!item.optional);
        assert!(item.fix.is_none());
        assert_eq!(item.links.len(), 3);
        assert_eq!(item.links[0].url, "https://github.com/Nonary/Vibepollo");
        assert_eq!(
            item.links[1].url,
            "https://github.com/ClassicOldSong/Apollo"
        );
        assert_eq!(item.links[2].url, "https://github.com/LizardByte/Sunshine");
        assert!(item.detail.is_empty());
        assert!(!item.steps.is_empty());
    }

    #[test]
    fn host_ready_has_version_detail_and_no_fix() {
        let item = decide_host(&host_probe());
        assert_eq!(item.status, Status::Ready);
        assert!(item.fix.is_none());
        assert_eq!(
            item.summary,
            "Vibepollo 2.18.9 is running. Phones can start games."
        );
        assert_eq!(
            item.detail.get("host").map(String::as_str),
            Some("Vibepollo")
        );
        assert_eq!(
            item.detail.get("version").map(String::as_str),
            Some("2.18.9")
        );
    }

    #[test]
    fn host_stopped_or_unresponsive_offers_restart_fix_with_right_admin_flag() {
        let mut stopped = host_probe();
        stopped.service_state = ServiceState::Stopped;
        stopped.web_reachable = false;
        stopped.restart_rights_granted = false;
        let item = decide_host(&stopped);
        assert_eq!(item.status, Status::Problem);
        let fix = item.fix.unwrap();
        assert_eq!(fix.label, "Restart the streaming host");
        assert!(fix.admin);

        let mut granted = host_probe();
        granted.web_reachable = false;
        granted.restart_rights_granted = true;
        let item = decide_host(&granted);
        assert_eq!(item.status, Status::Problem);
        let fix = item.fix.unwrap();
        assert_eq!(fix.label, "Restart the streaming host");
        assert!(!fix.admin);
    }

    #[test]
    fn host_with_restricted_clients_is_problem_with_non_admin_fix() {
        let mut p = host_probe();
        p.restricted_clients = Some(2);
        let item = decide_host(&p);
        assert_eq!(item.status, Status::Problem);
        assert!(item.summary.contains("2 paired devices"));
        let fix = item.fix.unwrap();
        assert_eq!(fix.label, "Let phones start games");
        assert!(!fix.admin);
    }

    #[test]
    fn host_login_failure_does_not_mark_problem() {
        let mut p = host_probe();
        p.restricted_clients = None;
        p.clients_note = Some(
            "Could not check whether phones can start games because the host login failed.".into(),
        );
        let item = decide_host(&p);
        assert_eq!(item.status, Status::Ready);
        assert!(item.fix.is_none());
        assert!(item.summary.contains("host login failed"));
    }

    #[test]
    fn counts_only_clients_with_restricted_mask() {
        let list = json!({
            "named_certs": [
                { "uuid": "a", "name": "Phone", "perm": REFERENCE_MASK },
                { "uuid": "b", "name": "TV", "perm": RESTRICTED_MASK },
                { "uuid": "c", "name": "Tablet", "perm": DEFAULT_MASK },
                { "uuid": "d", "name": "Phone 2", "perm": RESTRICTED_MASK },
            ]
        });
        assert_eq!(count_restricted_clients(&list), 2);
        assert_eq!(count_restricted_clients(&json!({})), 0);
    }

    #[test]
    fn firewall_states_decide_status_and_fix() {
        let ok = decide_firewall(Some(RuleState::Ok));
        assert_eq!(ok.status, Status::Ready);
        assert!(!ok.optional);
        assert!(ok.fix.is_none());
        assert_eq!(
            ok.summary,
            "Phones and TVs can reach this PC at home and through the away connection."
        );
        assert_eq!(ok.links[0].url, FIREWALL_HELP_URL);

        let missing = decide_firewall(Some(RuleState::Missing));
        assert_eq!(missing.status, Status::Needs);
        let fix = missing.fix.unwrap();
        assert_eq!(fix.label, "Fix the firewall rule");
        assert!(fix.admin);

        let outdated = decide_firewall(Some(RuleState::NeedsUpdate));
        assert_eq!(outdated.status, Status::Problem);
        assert!(outdated.fix.unwrap().admin);

        let unknown = decide_firewall(None);
        assert_eq!(unknown.status, Status::Problem);
        assert!(unknown.fix.unwrap().admin);
    }

    #[test]
    fn tailscale_states_decide_status_and_fix() {
        let ready = decide_tailscale(&TailscaleProbe {
            state: "running".into(),
            dns_name: Some("pc.tailnet.ts.net".into()),
            listening: true,
        });
        assert_eq!(ready.status, Status::Ready);
        assert!(ready.optional);
        assert!(ready.fix.is_none());
        assert_eq!(
            ready.summary,
            "The away connection is on. Phones can play away from home."
        );
        assert_eq!(
            ready.detail.get("dns_name").map(String::as_str),
            Some("pc.tailnet.ts.net")
        );

        let not_listening = decide_tailscale(&TailscaleProbe {
            state: "running".into(),
            dns_name: Some("pc.tailnet.ts.net".into()),
            listening: false,
        });
        assert_eq!(not_listening.status, Status::Problem);
        assert!(not_listening.fix.is_none());
        assert!(
            not_listening
                .summary
                .to_lowercase()
                .contains("restart kynthos")
        );

        let not_installed = decide_tailscale(&TailscaleProbe {
            state: "notInstalled".into(),
            dns_name: None,
            listening: false,
        });
        assert_eq!(not_installed.status, Status::Optional);
        assert_eq!(not_installed.links[0].url, TAILSCALE_DOWNLOAD_URL);
        let fix = not_installed.fix.unwrap();
        assert_eq!(fix.label, "Install Tailscale");
        assert!(fix.admin);

        for state in ["needsLogin", "waiting", "stopped", "installed"] {
            let needs = decide_tailscale(&TailscaleProbe {
                state: state.into(),
                dns_name: None,
                listening: false,
            });
            assert_eq!(needs.status, Status::Needs, "{state}");
            let fix = needs.fix.unwrap();
            assert_eq!(fix.label, "Sign in to Tailscale");
            assert!(!fix.admin);
        }

        let err = decide_tailscale(&TailscaleProbe {
            state: "error".into(),
            dns_name: None,
            listening: false,
        });
        assert_eq!(err.status, Status::Problem);
        assert!(err.fix.is_none());
    }

    #[tokio::test]
    async fn unknown_id_answers_placeholder_and_failed_fix() {
        let item = check("other").await;
        assert_eq!(item.id, "other");
        assert_eq!(item.status, Status::Optional);
        assert!(matches!(fix("other").await, FixResult::Failed(_)));
    }

    #[test]
    fn plain_apollo_and_restart_errors_hide_internal_details() {
        let FixResult::Failed(cred) =
            plain_apollo_error("connect", &ApolloError::MissingCredential("Apollo"))
        else {
            panic!("expected Failed");
        };
        assert!(cred.contains("Settings"));

        let FixResult::Failed(http) = plain_apollo_error(
            "read",
            &ApolloError::Http(500, "stack trace C:\\secret\\path".into()),
        ) else {
            panic!("expected Failed");
        };
        assert!(!http.contains("stack trace"));
        assert!(!http.contains("secret"));

        let FixResult::Failed(cancelled) =
            plain_restart_error("You chose not to allow it. No changes were made.")
        else {
            panic!("expected Failed");
        };
        assert!(cancelled.contains("chose not to allow"));

        let FixResult::Failed(os_err) =
            plain_restart_error("Could not talk to Windows services: os error 5")
        else {
            panic!("expected Failed");
        };
        assert!(!os_err.contains("os error"));
        assert!(os_err.contains("Restart the PC"));
    }
}
