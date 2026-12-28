//! Health and "away from home" (Tailscale) Tauri commands. Names and JSON shapes are final
//! (docs/family-edition-tech.md section (b)). Every call that touches the PC runs on a blocking
//! thread, never on the UI thread.

use crate::types::{AwayStatus, FixRun, HealthError, HealthReport, RecentFix};
use crate::{away, history::HistoryStore, service};
use specta::specta;

async fn blocking<T, F>(work: F) -> Result<T, HealthError>
where
    T: Send + 'static,
    F: FnOnce() -> T + Send + 'static,
{
    tauri::async_runtime::spawn_blocking(work)
        .await
        .map_err(HealthError::internal)
}

async fn blocking_result<T, F>(work: F) -> Result<T, HealthError>
where
    T: Send + 'static,
    F: FnOnce() -> Result<T, HealthError> + Send + 'static,
{
    blocking(work).await?
}

#[tauri::command]
#[specta]
pub async fn health_status() -> Result<HealthReport, HealthError> {
    blocking(service::status).await
}

#[tauri::command]
#[specta]
pub async fn health_check_now() -> Result<HealthReport, HealthError> {
    blocking(service::check_now).await
}

#[tauri::command]
#[specta]
pub async fn health_fix_it_for_me() -> Result<FixRun, HealthError> {
    blocking(service::start_fix).await
}

#[tauri::command]
#[specta]
pub async fn health_reinstall_engine() -> Result<(), HealthError> {
    blocking_result(service::reinstall_engine).await
}

#[tauri::command]
#[specta]
pub async fn health_set_auto_update(enabled: bool) -> Result<(), HealthError> {
    blocking_result(move || service::set_auto_update(enabled)).await
}

#[tauri::command]
#[specta]
pub async fn health_recent_fixes() -> Result<Vec<RecentFix>, HealthError> {
    blocking(|| HistoryStore::default_store().recent()).await
}

#[tauri::command]
#[specta]
pub async fn health_support_details() -> Result<String, HealthError> {
    blocking(service::support_details).await
}

/// Opens the Windows Settings page of a health item's help button. Only `ms-settings:` is allowed.
#[tauri::command]
#[specta]
pub async fn health_open_help_link(uri: String) -> Result<(), HealthError> {
    blocking_result(move || away::open_settings_page(&uri)).await
}

#[tauri::command]
#[specta]
pub async fn away_status() -> Result<AwayStatus, HealthError> {
    blocking(away::status).await
}

#[tauri::command]
#[specta]
pub async fn away_install() -> Result<(), HealthError> {
    blocking_result(away::install).await
}

#[tauri::command]
#[specta]
pub async fn away_start_sign_in() -> Result<AwayStatus, HealthError> {
    blocking_result(away::start_sign_in).await
}

#[tauri::command]
#[specta]
pub async fn away_open_sign_in_again() -> Result<(), HealthError> {
    blocking_result(away::open_sign_in_again).await
}

#[tauri::command]
#[specta]
pub async fn away_skip() -> Result<(), HealthError> {
    blocking_result(away::skip).await
}

#[tauri::command]
#[specta]
pub async fn away_cancel() -> Result<(), HealthError> {
    blocking(away::cancel).await
}
