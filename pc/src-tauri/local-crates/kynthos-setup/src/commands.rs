//! Setup, check and engine commands. Names and JSON shapes are final (see
//! docs/family-edition-tech.md section (b)); the bodies call the setup engine.

use crate::state::SetupState;
use serde::{Deserialize, Serialize};
use specta::{Type, specta};
use std::sync::Arc;

/// Error returned by every setup command; `message` is plain words for the UI.
#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct SetupError {
    pub code: String,
    pub message: String,
    pub details: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct SetupStep {
    pub id: String,
    pub label: String,
    /// "todo" | "active" | "done" | "failed" | "skipped"
    pub status: String,
    pub percent: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct SetupFailure {
    pub code: String,
    pub message: String,
    pub can_retry: bool,
    /// "openDownloadPage" | "checkAntivirus" | "tryAgain"
    pub help_action: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct SetupStatus {
    pub state: String,
    pub step: u32,
    pub steps: Vec<SetupStep>,
    pub failure: Option<SetupFailure>,
    pub existing_install: bool,
    /// "real" | "fake"
    pub mode: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct CheckItem {
    /// "windows" | "gpu" | "disk" | "internet" | "engine" | "otherHost" | "away" | "firewall"
    pub id: String,
    /// "ok" | "warn" | "bad" | "todo" | "later"
    pub status: String,
    pub title: String,
    pub detail: String,
    pub result: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct WindowsInfo {
    pub version: String,
    pub build: u32,
    pub is64bit: bool,
    pub edition: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct GpuInfo {
    pub name: String,
    /// "nvidia" | "amd" | "intel" | "unknown"
    pub vendor: String,
    pub vram_mb: u32,
    pub driver_version: String,
    /// "good" | "limited" | "none"
    pub encoder: String,
    /// The video encoder this card uses: "NVENC", "AMD AMF", "Intel Quick Sync" or "".
    #[serde(default)]
    pub encoder_name: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct DiskInfo {
    pub drive: String,
    pub free_bytes: f64,
    pub required_bytes: f64,
    /// The Windows drive cannot hold the engine. Another drive does not help: the engine goes there.
    #[serde(default)]
    pub system_short: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct CheckReport {
    pub items: Vec<CheckItem>,
    pub windows: WindowsInfo,
    pub gpu: GpuInfo,
    pub disk: DiskInfo,
    pub can_continue: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct SteamGameInfo {
    pub name: String,
    pub steam_id: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct SteamScan {
    pub count: u32,
    pub games: Vec<SteamGameInfo>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct DriveInfo {
    /// "C:"
    pub letter: String,
    pub free_bytes: f64,
    /// Volume name, may be empty.
    pub label: String,
}

fn runtime() -> Result<Arc<crate::Runtime>, SetupError> {
    crate::runtime().ok_or_else(SetupError::not_initialised)
}

/// Runs the install pipeline in the background; progress comes as events.
fn spawn_pipeline(rt: Arc<crate::Runtime>) {
    // A panic inside the pipeline becomes a failure the person can retry (see the engine).
    tauri::async_runtime::spawn(async move { rt.run_pipeline_supervised().await });
}

/// The first call of the wizard waits until Kynthos has looked for an install that already works
/// (a few seconds at most). A PC that has one is `done` here and never sees the wizard.
#[tauri::command]
#[specta]
pub async fn setup_status() -> Result<SetupStatus, SetupError> {
    runtime()?.status_for_screen().await
}

#[tauri::command]
#[specta]
pub async fn setup_run_check() -> Result<CheckReport, SetupError> {
    runtime()?.run_check(None).await
}

#[tauri::command]
#[specta]
pub async fn setup_choose_drive(drive: String) -> Result<CheckReport, SetupError> {
    runtime()?.run_check(Some(drive)).await
}

#[tauri::command]
#[specta]
pub async fn setup_use_own_engine() -> Result<(), SetupError> {
    runtime()?.use_own_engine();
    Ok(())
}

#[tauri::command]
#[specta]
pub async fn setup_start() -> Result<(), SetupError> {
    let rt = runtime()?;
    if rt.is_running()
        || !matches!(
            rt.state(),
            SetupState::ReadyToInstall | SetupState::NeedsAttention | SetupState::RestartNeeded
        )
    {
        return Err(SetupError::not_ready());
    }
    rt.ensure_ready_to_start().await?;
    spawn_pipeline(rt);
    Ok(())
}

#[tauri::command]
#[specta]
pub async fn setup_cancel() -> Result<(), SetupError> {
    runtime()?.request_cancel();
    Ok(())
}

#[tauri::command]
#[specta]
pub async fn setup_retry() -> Result<(), SetupError> {
    let rt = runtime()?;
    if rt.is_running() {
        return Err(SetupError::not_ready());
    }
    rt.prepare_retry()?;
    spawn_pipeline(rt);
    Ok(())
}

#[tauri::command]
#[specta]
pub async fn setup_mark_installed_manually() -> Result<SetupStatus, SetupError> {
    let rt = runtime()?;
    if rt.is_running() {
        return Err(SetupError::not_ready());
    }
    let status = rt.mark_installed_manually().await?;
    spawn_pipeline(rt);
    Ok(status)
}

#[tauri::command]
#[specta]
pub async fn setup_open_download_page() -> Result<(), SetupError> {
    runtime()?.open_download_page()
}

#[tauri::command]
#[specta]
pub async fn setup_support_details() -> Result<String, SetupError> {
    Ok(runtime()?.support_details())
}

#[tauri::command]
#[specta]
pub async fn setup_skip_for_existing() -> Result<(), SetupError> {
    runtime()?.skip_for_existing().await
}

/// Added for the wizard buttons the section (b) list has no command for:
/// "Continue" on Connect a device, and "Open Kynthos" on Ready.
#[tauri::command]
#[specta]
pub async fn setup_continue() -> Result<SetupStatus, SetupError> {
    runtime()?.continue_setup()
}

/// `ready` to `done`: "Open Kynthos" on the last screen.
#[tauri::command]
#[specta]
pub async fn setup_finish() -> Result<(), SetupError> {
    runtime()?.finish()
}

/// Read-only scan of installed Steam games ("We found N installed games").
#[tauri::command]
#[specta]
pub async fn setup_scan_steam() -> Result<SteamScan, SetupError> {
    let rt = runtime()?;
    let games: Vec<SteamGameInfo> = tokio::task::spawn_blocking(move || rt.scan_steam())
        .await
        .map_err(|e| SetupError::from_code(crate::errors::FailCode::Internal, Some(e.to_string())))?
        .into_iter()
        .map(|g| SteamGameInfo {
            name: g.name,
            steam_id: g.steam_id,
        })
        .collect();
    Ok(SteamScan {
        count: games.len() as u32,
        games,
    })
}

/// Fixed drives for "Choose another drive".
#[tauri::command]
#[specta]
pub async fn setup_list_drives() -> Result<Vec<DriveInfo>, SetupError> {
    let rt = runtime()?;
    let drives = tokio::task::spawn_blocking(move || rt.list_drives())
        .await
        .map_err(|e| {
            SetupError::from_code(crate::errors::FailCode::Internal, Some(e.to_string()))
        })?;
    Ok(drives
        .into_iter()
        .map(|d| DriveInfo {
            letter: d.letter,
            free_bytes: d.free_bytes as f64,
            label: d.label,
        })
        .collect())
}

/// "Restart now" after the installer asked for a restart (Windows restarts in 10 seconds).
#[tauri::command]
#[specta]
pub async fn setup_restart_pc() -> Result<(), SetupError> {
    runtime()?.restart_pc()
}
