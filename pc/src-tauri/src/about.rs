//! `about_info`: everything Settings > About shows, gathered in one call.
//! Every field except `version` may be null: a part that cannot be read
//! leaves its line out instead of failing the page.

use chrono::{DateTime, Duration, Utc};
use kynthos_apollo::ApolloService;
use kynthos_apollo::host;
use kynthos_apollo::ist;
use kynthos_apollo::uninstall::folder_size;
use kynthos_remote::Shared;
use kynthos_remote::auth::{DeviceRole, PairedDevice};
use kynthos_remote::network;
use serde::Serialize;
use specta::{Type, specta};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration as StdDuration;
use tauri::{AppHandle, State};

/// A developer's folder of app-data backups: the `KYNTHOS_BACKUPS_DIR` variable, or the first line of
/// this file in the app's `remote` data folder. Nothing is assumed when neither is set.
const BACKUPS_DIR_FILE: &str = "backups-dir.txt";
/// Backup folders of the app's data start like this.
const APPDATA_BACKUP_PREFIX: &str = "kynthos-appdata";
/// The host's web UI, as the host serves it.
const HOST_WEB_URL: &str = "https://localhost:47990";
/// A device not seen for this long is left out of the list.
const DEVICE_MAX_AGE_DAYS: i64 = 30;
/// How long asking the host program for its version may take.
const HOST_VERSION_TIMEOUT: StdDuration = StdDuration::from_secs(4);

#[derive(Debug, Clone, Serialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct AboutHost {
    pub label: Option<String>,
    pub version: Option<String>,
    pub online: Option<bool>,
    pub service_running: Option<bool>,
    pub web_url: Option<String>,
    pub paired_devices: Option<u32>,
}

#[derive(Debug, Clone, Serialize, PartialEq, Type)]
#[serde(rename_all = "camelCase")]
pub struct AboutDevice {
    pub name: Option<String>,
    /// "phone" or "tv".
    pub kind: Option<String>,
    pub app_version: Option<String>,
    /// IST, ISO-like, with its +05:30 offset.
    pub last_seen: Option<String>,
}

#[derive(Debug, Clone, Serialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct AboutApproval {
    pub enabled: Option<bool>,
    pub stale: Option<bool>,
}

#[derive(Debug, Clone, Serialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct AboutInfo {
    pub version: String,
    /// yymmdd.hhmm in IST, stamped by build.rs.
    pub build_id: Option<String>,
    pub built_at: Option<String>,
    pub commit: Option<String>,
    pub tauri_version: Option<String>,
    pub host: Option<AboutHost>,
    pub tailscale_ip: Option<String>,
    pub remote_api_port: Option<u16>,
    pub lan_ip: Option<String>,
    pub devices: Option<Vec<AboutDevice>>,
    /// The newest Android build published for self-update.
    pub published_build: Option<String>,
    pub install_approval: Option<AboutApproval>,
    /// When the newest app-data backup was made (IST).
    pub last_backup: Option<String>,
    pub free_bytes_games: Option<u64>,
    pub data_dir: Option<String>,
    pub logs_dir: Option<String>,
    pub cache_bytes: Option<u64>,
    pub backups_dir: Option<String>,
    pub cache_dir: Option<String>,
}

/// A stamp from build.rs, `None` when it is empty or "unknown".
fn stamp(value: &'static str) -> Option<String> {
    let v = value.trim();
    (!v.is_empty() && v != "unknown").then(|| v.to_string())
}

/// Emulators and test pairings are not real devices.
fn is_test_device(name: &str) -> bool {
    let n = name.trim().to_lowercase();
    n.starts_with("test") || n.starts_with("sdk_gphone") || n.starts_with("emulator")
}

fn kind_of(role: DeviceRole) -> &'static str {
    match role {
        DeviceRole::Phone => "phone",
        DeviceRole::Tv => "tv",
    }
}

/// Real devices seen in the last 30 days, newest first.
fn listed_devices(devices: &[PairedDevice], now: DateTime<Utc>) -> Vec<AboutDevice> {
    let cutoff = now - Duration::days(DEVICE_MAX_AGE_DAYS);
    let mut seen: Vec<(&PairedDevice, DateTime<Utc>)> = devices
        .iter()
        .filter(|d| !is_test_device(&d.name))
        .filter_map(|d| d.last_seen.map(|at| (d, at)))
        .filter(|(_, at)| *at >= cutoff)
        .collect();
    seen.sort_by_key(|(_, at)| std::cmp::Reverse(*at));
    seen.into_iter()
        .map(|(d, at)| AboutDevice {
            name: Some(d.name.clone()),
            kind: Some(kind_of(d.role).to_string()),
            app_version: d.app_version.clone(),
            last_seen: Some(ist::iso_string(at)),
        })
        .collect()
}

/// "Vibepollo version: 2.0.0 commit: ..." gives "2.0.0".
fn parse_host_version(stdout: &str) -> Option<String> {
    let rest = stdout.split("version:").nth(1)?;
    let token = rest.split_whitespace().next()?;
    token
        .chars()
        .next()
        .is_some_and(|c| c.is_ascii_digit())
        .then(|| token.to_string())
}

/// `sc query` output has a "STATE ... RUNNING" line while the service runs.
fn parse_service_running(stdout: &str) -> bool {
    stdout
        .lines()
        .any(|l| l.contains("STATE") && l.contains("RUNNING"))
}

#[cfg(windows)]
fn quiet(program: impl AsRef<std::ffi::OsStr>) -> std::process::Command {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let mut cmd = std::process::Command::new(program);
    cmd.creation_flags(CREATE_NO_WINDOW);
    cmd
}

#[cfg(not(windows))]
fn quiet(program: impl AsRef<std::ffi::OsStr>) -> std::process::Command {
    std::process::Command::new(program)
}

fn service_running(service: &str) -> Option<bool> {
    let out = quiet("sc").args(["query", service]).output().ok()?;
    Some(parse_service_running(&String::from_utf8_lossy(&out.stdout)))
}

/// Asks the host program for its version (`--version` prints it and exits).
async fn host_version(install_dir: PathBuf) -> Option<String> {
    let task = tokio::task::spawn_blocking(move || {
        ["sunshine.exe", "apollo.exe"]
            .iter()
            .map(|exe| install_dir.join(exe))
            .find(|p| p.is_file())
            .and_then(|exe| quiet(exe).arg("--version").output().ok())
            .and_then(|o| parse_host_version(&String::from_utf8_lossy(&o.stdout)))
    });
    tokio::time::timeout(HOST_VERSION_TIMEOUT, task)
        .await
        .ok()?
        .ok()?
}

async fn host_info(svc: &ApolloService) -> AboutHost {
    let info = host::refresh();
    let service = info.service_name.clone();
    let install_dir = info.install_dir();
    let (status, version, running, clients) = tokio::join!(
        svc.status(),
        host_version(install_dir),
        async {
            tokio::task::spawn_blocking(move || service_running(&service))
                .await
                .ok()
                .flatten()
        },
        svc.clients(),
    );
    let paired = clients.ok().and_then(|list| {
        let certs = list.get("named_certs")?.as_array()?;
        u32::try_from(certs.len()).ok()
    });
    AboutHost {
        label: Some(info.display_name().to_string()),
        version,
        online: Some(status.reachable),
        service_running: running,
        web_url: Some(HOST_WEB_URL.to_string()),
        paired_devices: paired,
    }
}

fn newest_published_build() -> Option<String> {
    let dir = kynthos_remote::kynthos::builds_dir();
    let text = std::fs::read_to_string(dir.join("kynthos-latest.json")).ok()?;
    let json: serde_json::Value = serde_json::from_str(&text).ok()?;
    json.get("version_name")?.as_str().map(str::to_string)
}

/// The newest app-data backup folder in `dir`, by name prefix and modified time.
fn newest_backup(dir: &Path) -> Option<DateTime<Utc>> {
    std::fs::read_dir(dir)
        .ok()?
        .flatten()
        .filter(|e| {
            e.file_name()
                .to_string_lossy()
                .to_lowercase()
                .starts_with(APPDATA_BACKUP_PREFIX)
        })
        .filter_map(|e| e.metadata().ok()?.modified().ok())
        .max()
        .map(DateTime::<Utc>::from)
}

/// The deepest part of `path` that exists, so free space can be asked of it.
fn existing_ancestor(path: &Path) -> Option<PathBuf> {
    path.ancestors().find(|p| p.exists()).map(Path::to_path_buf)
}

/// The system drive's root (`C:\` normally), the last place free space is asked of.
fn system_drive_root() -> PathBuf {
    let drive = std::env::var("SystemDrive").unwrap_or_default();
    let drive = drive.trim().trim_end_matches(['\\', '/']);
    PathBuf::from(if drive.is_empty() {
        "C:\\".to_string()
    } else {
        format!("{drive}\\")
    })
}

/// Free space where games go: the games folder Kynthos would use (the setting, an old folder, or the
/// roomiest drive), else the system drive.
fn games_free_bytes() -> Option<u64> {
    let target = kynthos_config::games_root::games_root();
    let place = existing_ancestor(&target).unwrap_or_else(system_drive_root);
    fs2::available_space(place).ok()
}

/// The developer's backups folder, when one is configured (see `BACKUPS_DIR_FILE`).
fn backups_dir() -> Option<PathBuf> {
    let file = config_dir()
        .map(|d| d.join("remote").join(BACKUPS_DIR_FILE))
        .and_then(|p| std::fs::read_to_string(p).ok());
    let dir = kynthos_remote::kynthos::pick_builds_dir(
        std::env::var("KYNTHOS_BACKUPS_DIR").ok().as_deref(),
        file.as_deref(),
        PathBuf::new(),
    );
    (!dir.as_os_str().is_empty()).then_some(dir)
}

fn config_dir() -> Option<PathBuf> {
    Some(
        directories::BaseDirs::new()?
            .config_dir()
            .join(kynthos_paths::app_id()),
    )
}

fn cache_dir() -> Option<PathBuf> {
    Some(
        directories::BaseDirs::new()?
            .data_local_dir()
            .join(kynthos_paths::app_id()),
    )
}

/// Disk facts that need a walk of the file system.
fn disk_facts() -> (Option<String>, Option<u64>, Option<u64>) {
    let backup = backups_dir()
        .and_then(|d| newest_backup(&d))
        .map(ist::minute_string);
    let cache = cache_dir().filter(|d| d.is_dir()).map(|d| folder_size(&d));
    (backup, games_free_bytes(), cache)
}

/// Settings > About: versions, host, devices, folders and sizes.
#[tauri::command]
#[specta]
pub async fn about_info(
    app: AppHandle,
    svc: State<'_, Arc<ApolloService>>,
    remote: State<'_, Shared>,
) -> Result<AboutInfo, String> {
    let now = Utc::now();
    let paired = remote.devices.lock().await.devices();
    let (host, facts, published) = tokio::join!(
        host_info(&svc),
        async { tokio::task::spawn_blocking(disk_facts).await.ok() },
        async {
            tokio::task::spawn_blocking(newest_published_build)
                .await
                .ok()
                .flatten()
        },
    );
    let (last_backup, free_bytes_games, cache_bytes) = facts.unwrap_or_default();
    let config = config_dir();
    Ok(AboutInfo {
        version: app.package_info().version.to_string(),
        build_id: stamp(env!("KYNTHOS_BUILD_ID")),
        built_at: stamp(env!("KYNTHOS_BUILT_AT")),
        commit: Some(env!("KYNTHOS_COMMIT").to_string()).filter(|c| !c.is_empty()),
        tauri_version: Some(tauri::VERSION.to_string()),
        host: Some(host),
        tailscale_ip: network::tailscale_ipv4().map(|ip| ip.to_string()),
        remote_api_port: Some(kynthos_remote::REMOTE_PORT),
        lan_ip: network::lan_ipv4().first().map(|ip| ip.to_string()),
        devices: Some(listed_devices(&paired, now)),
        published_build: published,
        // The installer service is gone with the downloads; the field stays for the settings page.
        install_approval: None,
        last_backup,
        free_bytes_games,
        data_dir: config.as_ref().map(|d| d.display().to_string()),
        logs_dir: config.map(|d| d.join("logs").display().to_string()),
        cache_bytes,
        backups_dir: backups_dir()
            .filter(|d| d.is_dir())
            .map(|d| d.display().to_string()),
        cache_dir: cache_dir().map(|d| d.display().to_string()),
    })
}

/// The folders `open_folder` may open; the frontend names one, never a path.
fn folder_for(kind: &str) -> Option<PathBuf> {
    match kind {
        "data" => config_dir(),
        "logs" => config_dir().map(|d| d.join("logs")),
        "cache" => cache_dir(),
        "backups" => backups_dir(),
        _ => None,
    }
}

/// Opens one of Kynthos's own folders in Explorer: "data", "logs", "cache" or "backups".
#[tauri::command]
#[specta]
pub fn open_folder(kind: String) -> Result<(), String> {
    let folder = folder_for(kind.trim())
        .ok_or_else(|| "That folder is not one Kynthos can open.".to_string())?;
    if !folder.is_dir() {
        return Err(format!("{} does not exist yet.", folder.display()));
    }
    // Explorer reports success with a non-zero exit code, so only a failure to start counts.
    quiet("explorer.exe")
        .arg(&folder)
        .spawn()
        .map(|_| ())
        .map_err(|e| format!("Could not open {}: {e}", folder.display()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::TimeZone;

    fn device(
        name: &str,
        role: DeviceRole,
        seen_days_ago: Option<i64>,
        now: DateTime<Utc>,
    ) -> PairedDevice {
        PairedDevice {
            id: name.into(),
            name: name.into(),
            role,
            paired_at: now - Duration::days(60),
            last_seen: seen_days_ago.map(|d| now - Duration::days(d)),
            app_version: Some("20.2.6".into()),
            created_via: None,
            last_ip: None,
            token_hash: String::new(),
            host_client_name: None,
            host_pair_tries: 0,
            guest: false,
            expires_at: None,
            access: Default::default(),
            relay: Default::default(),
        }
    }

    #[test]
    fn only_real_devices_seen_in_the_last_30_days_are_listed_newest_first() {
        let now = Utc.with_ymd_and_hms(2026, 10, 9, 6, 0, 0).unwrap();
        let all = vec![
            device("Test phone", DeviceRole::Phone, Some(1), now),
            device("sdk_gphone64_x86_64", DeviceRole::Phone, Some(3), now),
            device("SM-S928B", DeviceRole::Phone, Some(0), now),
            device("SWTV-24AE-4K NF", DeviceRole::Tv, Some(2), now),
            device("Old tablet", DeviceRole::Phone, Some(45), now),
            device("Never seen", DeviceRole::Phone, None, now),
        ];
        let listed = listed_devices(&all, now);
        let names: Vec<_> = listed.iter().map(|d| d.name.as_deref().unwrap()).collect();
        assert_eq!(names, ["SM-S928B", "SWTV-24AE-4K NF"]);
        assert_eq!(listed[1].kind.as_deref(), Some("tv"));
        assert_eq!(listed[0].app_version.as_deref(), Some("20.2.6"));
        assert_eq!(
            listed[0].last_seen.as_deref(),
            Some("2026-10-09T11:30:00+05:30")
        );
    }

    #[test]
    fn the_host_version_is_read_from_its_version_line() {
        assert_eq!(
            parse_host_version("Vibepollo version: 2.0.0 commit: 8a8c4b03\n").as_deref(),
            Some("2.0.0")
        );
        assert_eq!(
            parse_host_version("Apollo version: 0.4.6"),
            Some("0.4.6".into())
        );
        assert_eq!(parse_host_version("no version here"), None);
        assert_eq!(parse_host_version("version: unknown"), None);
    }

    #[test]
    fn a_running_service_is_recognised_in_sc_output() {
        let running = "SERVICE_NAME: ApolloService\n        TYPE               : 10  WIN32_OWN_PROCESS\n        STATE              : 4  RUNNING\n";
        let stopped = "        STATE              : 1  STOPPED\n";
        assert!(parse_service_running(running));
        assert!(!parse_service_running(stopped));
        assert!(!parse_service_running(""));
    }

    #[test]
    fn only_the_four_named_folders_can_be_opened() {
        for kind in ["data", "logs", "cache"] {
            assert!(folder_for(kind).is_some(), "{kind}");
        }
        // The backups folder exists only where a developer configured one.
        assert_eq!(folder_for("backups"), backups_dir());
        for bad in ["", r"C:\Windows", "..", "data/..", "Logs", "all"] {
            assert!(folder_for(bad).is_none(), "{bad}");
            assert!(open_folder(bad.to_string()).is_err());
        }
        assert!(folder_for("logs").unwrap().ends_with("logs"));
    }

    #[test]
    fn build_stamps_hide_unknown_values() {
        assert_eq!(stamp("261009.1216").as_deref(), Some("261009.1216"));
        assert_eq!(stamp("unknown"), None);
        assert_eq!(stamp(" "), None);
    }

    #[test]
    fn this_build_was_stamped() {
        let id = env!("KYNTHOS_BUILD_ID");
        assert_eq!(id.len(), 11, "yymmdd.hhmm, got {id}");
        assert_eq!(id.as_bytes()[6], b'.');
        assert!(env!("KYNTHOS_BUILT_AT").ends_with("+05:30"));
        assert!(!env!("KYNTHOS_COMMIT").is_empty());
    }

    #[test]
    fn free_space_is_asked_of_the_deepest_existing_folder() {
        let temp = std::env::temp_dir();
        let missing = temp.join("kynthos-about-missing").join("deeper");
        assert_eq!(existing_ancestor(&missing), Some(temp));
    }

    #[test]
    fn backups_are_found_by_their_app_data_prefix() {
        let dir = std::env::temp_dir().join(format!("kynthos-about-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("Kynthos-appdata-2026-10-06")).unwrap();
        std::fs::create_dir_all(dir.join("Vibepollo-2.0.0")).unwrap();
        assert!(newest_backup(&dir).is_some());
        std::fs::remove_dir_all(dir.join("Kynthos-appdata-2026-10-06")).unwrap();
        assert!(newest_backup(&dir).is_none());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
