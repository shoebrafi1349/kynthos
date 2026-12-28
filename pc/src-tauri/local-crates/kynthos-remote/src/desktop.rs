//! Tauri commands for Kynthos's own PC pages (Home, Library), reusing what the
//! phone API already knows: temperatures and free space, the patch tracker,
//! uninstalling, and a QR code that starts a stream from the phone or TV.

use crate::Shared;
use crate::pc::drive_roots;
use crate::pc_live::read_sensors;
use kynthos_apollo::ApolloService;
use kynthos_apollo::uninstall::UninstallPlan;
use kynthos_config::space;
use serde::Serialize;
use specta::{Type, specta};
use std::path::Path;
use std::sync::Arc;
use tauri::{Emitter, Manager, State};

#[derive(Debug, Clone, Serialize, Type)]
pub struct PcDrive {
    pub root: String,
    pub free_bytes: u64,
    pub total_bytes: u64,
    /// Under the 50 GB floor downloads keep free.
    pub below_floor: bool,
}

/// Home's "This PC" card.
#[derive(Debug, Clone, Serialize, Type)]
pub struct PcStatus {
    pub cpu_celsius: Option<f32>,
    pub gpu_celsius: Option<f32>,
    pub battery_percent: Option<u8>,
    pub plugged_in: Option<bool>,
    pub drives: Vec<PcDrive>,
}

fn drives() -> Vec<PcDrive> {
    drive_roots()
        .iter()
        .filter_map(|root| {
            let path = Path::new(root);
            let free = fs2::available_space(path).ok()?;
            let total = fs2::total_space(path).ok()?;
            Some(PcDrive {
                root: root.trim_end_matches('\\').to_string(),
                free_bytes: free,
                total_bytes: total,
                below_floor: free < space::floor_for_total(total),
            })
        })
        .collect()
}

/// Temperatures (cached for a few seconds), battery and free space.
#[tauri::command]
#[specta]
pub async fn kynthos_pc_status() -> Result<PcStatus, String> {
    tokio::task::spawn_blocking(|| {
        let s = read_sensors();
        PcStatus {
            cpu_celsius: s.cpu_celsius,
            gpu_celsius: s.gpu_celsius,
            battery_percent: s.battery_percent,
            plugged_in: s.plugged_in,
            drives: drives(),
        }
    })
    .await
    .map_err(|e| e.to_string())
}

/// The link Kynthos on a phone or TV opens to stream a library game.
pub fn play_link(apollo_uuid: &str) -> String {
    let safe: String = apollo_uuid
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-')
        .collect();
    format!("kynthos://play?uuid={safe}")
}

/// A QR code (SVG) of the game's play link, for "Stream to...".
#[tauri::command]
#[specta]
pub async fn kynthos_play_qr(apollo_uuid: String) -> Result<String, String> {
    let link = play_link(&apollo_uuid);
    let code = qrcode::QrCode::new(link.as_bytes()).map_err(|e| e.to_string())?;
    Ok(code
        .render::<qrcode::render::svg::Color>()
        .min_dimensions(220, 220)
        .dark_color(qrcode::render::svg::Color("#0b090d"))
        .light_color(qrcode::render::svg::Color("#ffffff"))
        .build())
}

fn apollo(state: &Shared) -> Result<Arc<ApolloService>, String> {
    state
        .app
        .try_state::<Arc<ApolloService>>()
        .map(|s| s.inner().clone())
        .ok_or_else(|| "The streaming host link is still starting".to_string())
}

/// What uninstalling a game would delete, with its size.
#[tauri::command]
#[specta]
pub async fn kynthos_uninstall_plan(
    state: State<'_, Shared>,
    game_key: String,
) -> Result<UninstallPlan, String> {
    let roots = crate::uninstall::install_roots(&state).await;
    let plan = apollo(&state)?
        .uninstall_plan(&game_key, &roots)
        .await
        .map_err(|e| e.to_string())?;
    Ok(crate::uninstall::with_sizes(plan).await)
}

/// Uninstalls a game: only the folder the plan showed (`folder`). Refused
/// while anything runs, since removing it from Apollo saves Apollo's app
/// list, which would end that stream.
#[tauri::command]
#[specta]
pub async fn kynthos_uninstall(
    state: State<'_, Shared>,
    game_key: String,
    folder: String,
    delete_saves: bool,
) -> Result<UninstallPlan, String> {
    let svc = apollo(&state)?;
    if let Some(now) = svc.session_now().await {
        return Err(format!(
            "{} is running. Quit it first: uninstalling also edits the host's app list.",
            now.session.app_name
        ));
    }
    let roots = crate::uninstall::install_roots(&state).await;
    let done = svc
        .uninstall(&game_key, &folder, delete_saves, &roots)
        .await
        .map_err(|e| e.to_string())?;
    // By href (the game key): the list stores full repack titles, not the link title.
    if !kynthos_library::commands::remove_downloaded_game_by_href(&game_key).await {
        tracing::info!("{game_key} was not in the library list after uninstall");
    }
    let _ = state.app.emit("library::uninstalled", &done.title);
    Ok(done)
}

/// Brings a running program's window to the front ("Open on this PC" while
/// it streams). The path goes to PowerShell in an environment variable.
#[tauri::command]
#[specta]
pub async fn kynthos_focus_program(exe: String) -> Result<bool, String> {
    let path = std::path::PathBuf::from(exe.trim().trim_matches('"'));
    if !path.is_file() {
        return Err(format!("{} does not exist", path.display()));
    }
    tokio::task::spawn_blocking(move || focus_program(&path))
        .await
        .map_err(|e| e.to_string())?
}

#[cfg(windows)]
fn focus_program(path: &Path) -> Result<bool, String> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let script = "$p = Get-Process | Where-Object { $_.Path -eq $env:KYNTHOS_EXE -and $_.MainWindowHandle -ne 0 } | Select-Object -First 1;         if ($p) { (New-Object -ComObject WScript.Shell).AppActivate($p.Id) | Out-Null; 'yes' } else { 'no' }";
    let out = std::process::Command::new(kynthos_setup::elevate::powershell_exe())
        .args(["-NoProfile", "-NonInteractive", "-Command", script])
        .env("KYNTHOS_EXE", path)
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .map_err(|e| e.to_string())?;
    Ok(String::from_utf8_lossy(&out.stdout).trim() == "yes")
}

#[cfg(not(windows))]
fn focus_program(_: &Path) -> Result<bool, String> {
    Ok(false)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn play_links_carry_only_the_uuid() {
        assert_eq!(play_link("1F2E-aa99"), "kynthos://play?uuid=1F2E-aa99");
        assert_eq!(play_link("x&y=../z"), "kynthos://play?uuid=xyz");
    }
}
