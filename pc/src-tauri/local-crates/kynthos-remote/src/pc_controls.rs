//! Tauri commands for the This PC page: memory and boot time, volume, display
//! scaling, the laptop screen and keyboard, and the storage plan. They call the
//! same functions the phone routes use, so the safety rules stay in one place.

use crate::Shared;
use crate::laptop::{self, Change, Laptop};
use crate::pc::{self, SCALES, Volume};
use crate::storage::{self, StoragePlan};
use serde::{Deserialize, Serialize};
use specta::{Type, specta};
use tauri::State;

#[derive(Debug, Clone, Serialize, Type)]
pub struct PcExtra {
    pub memory_used_bytes: u64,
    pub memory_total_bytes: u64,
    /// When Windows last started, in seconds since 1970.
    pub boot_unix: u64,
}

#[derive(Debug, Clone, Serialize, Type)]
pub struct VolumeState {
    pub level: u32,
    pub muted: bool,
}

impl From<Volume> for VolumeState {
    fn from(v: Volume) -> Self {
        Self {
            level: v.level,
            muted: v.muted,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
pub struct DisplayInfo {
    pub width: u32,
    pub height: u32,
    pub scale: u32,
    pub recommended: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
pub struct DisplayState {
    pub displays: Vec<DisplayInfo>,
    #[serde(default)]
    pub taskbar_autohide: bool,
}

#[derive(Debug, Clone, Serialize, Type)]
pub struct LaptopState {
    pub screen_on: bool,
    pub keyboard_on: bool,
    pub bluetooth_keyboard: bool,
    pub restart_needed: bool,
    pub setup_needed: bool,
    /// Why a change was not made, in a sentence to show.
    pub refused: Option<String>,
}

impl From<Laptop> for LaptopState {
    fn from(l: Laptop) -> Self {
        Self {
            screen_on: l.screen_on,
            keyboard_on: l.keyboard_on,
            bluetooth_keyboard: l.bluetooth_keyboard,
            restart_needed: l.restart_needed,
            setup_needed: l.setup_needed,
            refused: l.refused,
        }
    }
}

#[derive(Debug, Clone, Serialize, Type)]
pub struct StoragePlanGame {
    pub game_key: String,
    pub title: String,
    pub folder: Option<String>,
    pub drive: String,
    pub size_bytes: u64,
    /// RFC 3339, null when never played.
    pub last_played: Option<String>,
    pub refused: Option<String>,
    pub picked: bool,
}

#[derive(Debug, Clone, Serialize, Type)]
pub struct StoragePlanDrive {
    pub root: String,
    pub free_bytes: u64,
    pub total_bytes: u64,
    pub floor_bytes: u64,
    pub picked_bytes: u64,
}

#[derive(Debug, Clone, Serialize, Type)]
pub struct StoragePlanView {
    pub drives: Vec<StoragePlanDrive>,
    pub games: Vec<StoragePlanGame>,
}

fn view_of(plan: StoragePlan) -> StoragePlanView {
    StoragePlanView {
        drives: plan
            .drives
            .into_iter()
            .map(|d| StoragePlanDrive {
                root: d.root,
                free_bytes: d.free_bytes,
                total_bytes: d.total_bytes,
                floor_bytes: d.floor_bytes,
                picked_bytes: d.picked_bytes,
            })
            .collect(),
        games: plan
            .games
            .into_iter()
            .map(|g| StoragePlanGame {
                game_key: g.game_key,
                title: g.title,
                folder: g.folder,
                drive: g.drive,
                size_bytes: g.size_bytes,
                last_played: g.last_played.map(|t| t.to_rfc3339()),
                refused: g.refused,
                picked: g.picked,
            })
            .collect(),
    }
}

#[cfg(windows)]
fn read_extra() -> Result<PcExtra, String> {
    use windows::Win32::System::SystemInformation::{
        GetTickCount64, GlobalMemoryStatusEx, MEMORYSTATUSEX,
    };
    let mut mem = MEMORYSTATUSEX {
        dwLength: std::mem::size_of::<MEMORYSTATUSEX>() as u32,
        ..Default::default()
    };
    // SAFETY: `mem` is a valid MEMORYSTATUSEX with dwLength set.
    unsafe { GlobalMemoryStatusEx(&mut mem) }.map_err(|e| e.to_string())?;
    // SAFETY: GetTickCount64 has no preconditions.
    let up_seconds = unsafe { GetTickCount64() } / 1000;
    let now = u64::try_from(chrono::Utc::now().timestamp()).unwrap_or(0);
    Ok(PcExtra {
        memory_used_bytes: mem.ullTotalPhys.saturating_sub(mem.ullAvailPhys),
        memory_total_bytes: mem.ullTotalPhys,
        boot_unix: now.saturating_sub(up_seconds),
    })
}

#[cfg(not(windows))]
fn read_extra() -> Result<PcExtra, String> {
    Err("Memory is only read on Windows".into())
}

async fn blocking<T: Send + 'static>(
    f: impl FnOnce() -> Result<T, String> + Send + 'static,
) -> Result<T, String> {
    tokio::task::spawn_blocking(f)
        .await
        .map_err(|e| e.to_string())?
}

/// Memory and boot time for the This PC page.
#[tauri::command]
#[specta]
pub async fn kynthos_pc_extra() -> Result<PcExtra, String> {
    blocking(read_extra).await
}

/// The default playback device's volume and mute.
#[tauri::command]
#[specta]
pub async fn kynthos_volume_get() -> Result<VolumeState, String> {
    blocking(|| pc::read_volume().map(VolumeState::from)).await
}

/// Sets the volume (0 to 100) and/or mute; a null field is left alone.
#[tauri::command]
#[specta]
pub async fn kynthos_volume_set(
    level: Option<u32>,
    muted: Option<bool>,
) -> Result<VolumeState, String> {
    blocking(move || pc::write_volume(level, muted).map(VolumeState::from)).await
}

async fn display_run(args: Vec<String>) -> Result<DisplayState, String> {
    let value = pc::run_display(args).await.map_err(|e| e.1)?;
    serde_json::from_value(value).map_err(|e| format!("The display script gave odd output: {e}"))
}

/// Windows display scaling for each screen.
#[tauri::command]
#[specta]
pub async fn kynthos_display_get() -> Result<DisplayState, String> {
    display_run(vec!["-Mode".into(), "json".into()]).await
}

/// Sets Windows scaling for every screen (0 = recommended).
#[tauri::command]
#[specta]
pub async fn kynthos_display_set(scale: u32) -> Result<DisplayState, String> {
    if !SCALES.contains(&scale) {
        return Err(format!("Windows has no {scale}% scaling step"));
    }
    let args = vec![
        "-Mode".into(),
        "set".into(),
        "-Scale".into(),
        scale.to_string(),
    ];
    display_run(args).await
}

const LAPTOP_UNREADABLE: &str = "Could not read the laptop state";

/// The laptop's own screen and built-in keyboard.
#[tauri::command]
#[specta]
pub async fn kynthos_laptop_get() -> Result<LaptopState, String> {
    if !laptop::is_laptop() {
        return Err(laptop::NOT_A_LAPTOP.to_string());
    }
    blocking(|| {
        laptop::read_state()
            .map(|(l, _)| LaptopState::from(l))
            .ok_or_else(|| LAPTOP_UNREADABLE.to_string())
    })
    .await
}

/// Turns the laptop screen and/or keyboard on or off, never leaving neither (see `refused`).
#[tauri::command]
#[specta]
pub async fn kynthos_laptop_set(
    screen_on: Option<bool>,
    keyboard_on: Option<bool>,
) -> Result<LaptopState, String> {
    if !laptop::is_laptop() {
        return Err(laptop::NOT_A_LAPTOP.to_string());
    }
    blocking(move || {
        let change = Change {
            screen_on,
            keyboard_on,
        };
        laptop::apply(&change)
            .map(LaptopState::from)
            .ok_or_else(|| LAPTOP_UNREADABLE.to_string())
    })
    .await
}

/// Installed games, least recently played first, with the ones that would free the most space picked.
#[tauri::command]
#[specta]
pub async fn kynthos_storage_plan(state: State<'_, Shared>) -> Result<StoragePlanView, String> {
    let plan = storage::build_plan(&state).await.map_err(|e| e.1)?;
    Ok(view_of(plan))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn turning_both_laptop_parts_off_is_refused() {
        let now = Laptop {
            screen_on: true,
            keyboard_on: true,
            bluetooth_keyboard: true,
            restart_needed: false,
            setup_needed: false,
            refused: None,
        };
        let change = Change {
            screen_on: Some(false),
            keyboard_on: Some(false),
        };
        assert!(laptop::check(&change, &now, 1).is_err());
    }

    #[test]
    fn display_output_parses() {
        let v = serde_json::json!({"displays":[{"width":1920,"height":1080,"scale":125,"recommended":125}],"taskbar_autohide":false});
        let d: DisplayState = serde_json::from_value(v).expect("parses");
        assert_eq!(d.displays[0].scale, 125);
    }
}
