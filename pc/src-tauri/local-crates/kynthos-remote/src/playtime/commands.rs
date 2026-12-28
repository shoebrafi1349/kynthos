//! Tauri commands for PC playtime views (re-exported at the `kynthos_remote` crate root).

use super::model::{PlaytimeGameInfo, PlaytimeSummary};
use super::recorder;
use super::routes::{validate_game_key, validate_range};
use specta::specta;

#[tauri::command]
#[specta]
pub async fn playtime_summary(range: String) -> Result<PlaytimeSummary, String> {
    let parsed = validate_range(Some(&range))?;
    Ok(recorder::summary(parsed))
}

#[tauri::command]
#[specta]
pub async fn playtime_game(key: String) -> Result<PlaytimeGameInfo, String> {
    let valid_key = validate_game_key(Some(&key))?;
    Ok(recorder::game_info(&valid_key))
}
