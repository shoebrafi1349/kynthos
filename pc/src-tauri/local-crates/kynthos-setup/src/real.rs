//! The real machine: real downloads, one real permission question, the real
//! host and Windows Credential Manager.

use crate::backend::SetupBackend;
use crate::check::CheckInputs;
use crate::dirs::{Dirs, Mode};
use crate::download::DownloadSpec;
use crate::elevate::{self, ElevateError, ExitOutcome};
use crate::install_engine::{self, Extras, InstallPlan};
use crate::pins::{ENGINE_PIN, ENGINE_SIGNERS};
use crate::sys;
use kynthos_apollo::host::{HostProbe, SystemProbe};
use kynthos_apollo::{client, credentials};
use std::path::Path;
use std::time::Duration;

const INTERNET_PROBE_URL: &str = "https://github.com";
const INTERNET_TIMEOUT: Duration = Duration::from_secs(5);

pub struct RealBackend {
    dirs: Dirs,
}

impl RealBackend {
    pub fn new(dirs: Dirs) -> Self {
        Self { dirs }
    }
}

async fn internet_reachable() -> bool {
    let Ok(http) = reqwest::Client::builder().timeout(INTERNET_TIMEOUT).build() else {
        return false;
    };
    http.head(INTERNET_PROBE_URL).send().await.is_ok()
}

/// True when our own engine (`ApolloService`) is installed. Plain Sunshine (`sunshinesvc`)
/// alone never counts as our engine.
pub fn own_engine_present(probe: &dyn HostProbe) -> bool {
    probe
        .service_dir(crate::install_engine::SERVICE_NAME)
        .is_some()
}

/// True when plain Sunshine (`SunshineService` or `sunshinesvc`) is installed and our own engine
/// (`ApolloService`) is not.
pub fn other_host_present(probe: &dyn HostProbe) -> bool {
    !own_engine_present(probe)
        && crate::install_engine::OTHER_SERVICE_NAMES
            .iter()
            .any(|name| probe.service_dir(name).is_some())
}

fn engine_service_present() -> bool {
    own_engine_present(&SystemProbe)
}

fn other_host_service_present() -> bool {
    other_host_present(&SystemProbe)
}

impl SetupBackend for RealBackend {
    fn mode(&self) -> Mode {
        Mode::Real
    }

    fn dirs(&self) -> &Dirs {
        &self.dirs
    }

    fn spec(&self) -> DownloadSpec {
        ENGINE_PIN.into()
    }

    fn host_base(&self) -> String {
        client::APOLLO_BASE_URL.to_string()
    }

    fn engine_install_dir(&self) -> String {
        kynthos_apollo::host::refresh()
            .install_dir()
            .to_string_lossy()
            .into_owned()
    }

    async fn probe(&self, drive: &str) -> CheckInputs {
        let drive = drive.to_string();
        let local = tokio::task::spawn_blocking(move || {
            let system = sys::system_drive();
            (
                sys::windows_info(),
                sys::gpus(),
                sys::free_bytes(&drive).unwrap_or(0),
                sys::free_bytes(&system).unwrap_or(0),
                engine_service_present(),
                other_host_service_present(),
                sys::tailscale_installed(),
                sys::firewall_rule_exists("Kynthos"),
                drive,
            )
        });
        let internet = internet_reachable();
        let (local, internet) = tokio::join!(local, internet);
        let (windows, gpus, free, system_free, engine, other_host, tailscale, firewall, drive) =
            local.unwrap_or_else(|_| {
                (
                    sys::windows_info(),
                    Vec::new(),
                    0,
                    0,
                    false,
                    false,
                    false,
                    None,
                    sys::system_drive(),
                )
            });
        CheckInputs {
            windows,
            gpus,
            drive,
            free_bytes: free,
            system_free_bytes: system_free,
            internet,
            engine_installed: engine,
            other_host_installed: other_host,
            use_own_engine: false,
            tailscale_installed: tailscale,
            firewall_rule: firewall,
        }
    }

    async fn engine_installed(&self) -> bool {
        tokio::task::spawn_blocking(engine_service_present)
            .await
            .unwrap_or(false)
    }

    async fn other_host_installed(&self) -> bool {
        tokio::task::spawn_blocking(other_host_service_present)
            .await
            .unwrap_or(false)
    }

    async fn install_engine(
        &self,
        installer: &Path,
        spec: &DownloadSpec,
        stop_other_host: bool,
    ) -> Result<ExitOutcome, ElevateError> {
        let sid = tokio::task::spawn_blocking(install_engine::current_user_sid)
            .await
            .ok()
            .flatten();
        let kynthos_exe = std::env::current_exe().ok();
        install_engine::run(InstallPlan {
            installer,
            sha256: &spec.sha256,
            signers: ENGINE_SIGNERS,
            extras: Extras {
                user_sid: sid.as_deref(),
                kynthos_exe: kynthos_exe.as_deref(),
            },
            stop_other_host,
        })
        .await
    }

    async fn install_extras(&self) -> Result<ExitOutcome, ElevateError> {
        let sid = tokio::task::spawn_blocking(install_engine::current_user_sid)
            .await
            .ok()
            .flatten();
        let kynthos_exe = std::env::current_exe().ok();
        install_engine::run_extras(Extras {
            user_sid: sid.as_deref(),
            kynthos_exe: kynthos_exe.as_deref(),
        })
        .await
    }

    fn set_games_drive(&self, drive: &str) -> Result<(), String> {
        kynthos_config::games_root::set_games_drive(drive).map_err(|e| e.to_string())
    }

    fn load_login(&self) -> Option<(String, String)> {
        credentials::apollo_login().ok()
    }

    fn save_login(&self, username: &str, password: &str) -> Result<(), String> {
        credentials::set_apollo_login(username, password).map_err(|e| e.to_string())
    }

    fn clear_login(&self) {
        if let Err(e) = credentials::set_apollo_login("", "") {
            tracing::warn!("could not clear the saved host login: {e}");
        }
    }

    fn open_url(&self, url: &str) -> Result<(), String> {
        elevate::open_url(url).map_err(|e| e.to_string())
    }

    fn list_drives(&self) -> Vec<sys::DriveRaw> {
        sys::fixed_drives()
    }

    fn scan_steam(&self) -> Vec<crate::steam_scan::SteamGame> {
        crate::steam_scan::scan()
    }

    fn restart_pc(&self) -> Result<(), String> {
        sys::run_hidden("shutdown", &["/r", "/t", "10"])
            .map(|_| ())
            .ok_or_else(|| "could not start the restart".to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;
    use std::path::PathBuf;

    struct FakeProbe {
        services: HashMap<String, PathBuf>,
    }

    impl FakeProbe {
        fn with(names: &[&str]) -> Self {
            let mut services = HashMap::new();
            for name in names {
                services.insert((*name).to_string(), PathBuf::from(format!(r"C:\{name}")));
            }
            Self { services }
        }
    }

    impl HostProbe for FakeProbe {
        fn service_dir(&self, service_name: &str) -> Option<PathBuf> {
            self.services.get(service_name).cloned()
        }
        fn exists(&self, _path: &Path) -> bool {
            false
        }
        fn read_override(&self) -> Option<String> {
            None
        }
    }

    #[test]
    fn apollo_service_counts_as_own_engine_and_sunshine_names_count_as_other_host() {
        let none = FakeProbe::with(&[]);
        assert!(!own_engine_present(&none));
        assert!(!other_host_present(&none));

        for name in crate::install_engine::OTHER_SERVICE_NAMES {
            let one = FakeProbe::with(&[name]);
            assert!(!own_engine_present(&one), "{name}");
            assert!(other_host_present(&one), "{name}");
        }

        let both_sunshine = FakeProbe::with(&["SunshineService", "sunshinesvc"]);
        assert!(!own_engine_present(&both_sunshine));
        assert!(other_host_present(&both_sunshine));

        let only_apollo = FakeProbe::with(&["ApolloService"]);
        assert!(own_engine_present(&only_apollo));
        assert!(!other_host_present(&only_apollo));

        for name in crate::install_engine::OTHER_SERVICE_NAMES {
            let with_apollo = FakeProbe::with(&["ApolloService", name]);
            assert!(own_engine_present(&with_apollo), "{name}");
            assert!(!other_host_present(&with_apollo), "{name}");
        }

        let all_three = FakeProbe::with(&["ApolloService", "SunshineService", "sunshinesvc"]);
        assert!(own_engine_present(&all_three));
        assert!(!other_host_present(&all_three));
    }
}
