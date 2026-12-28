//! Tauri commands for the PC lights UI (re-exported at the `kynthos_remote` crate root).

use super::cities;
use super::model::{City, GameLightMode, LightsState, Look, ScheduleInput};
use super::ops::{
    OpError, op_daylight_set, op_default_set, op_game_set, op_games_auto, op_part_find,
    op_part_set, op_profile_apply, op_profile_create, op_profile_delete, op_profile_duplicate,
    op_profile_update, op_resume, op_schedule_create, op_schedule_delete, op_schedule_order,
    op_schedule_update, op_schedules_pause, op_screen_match, op_set, op_signal_dismiss,
    op_signal_preview, op_signal_set, op_state,
};
use crate::Shared;
use specta::specta;
use tauri::State;

#[tauri::command]
#[specta]
pub async fn lights_state() -> Result<LightsState, String> {
    op_state().await.map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_set(
    state: State<'_, Shared>,
    look: Option<Look>,
    on: Option<bool>,
) -> Result<LightsState, String> {
    op_set(Some(state.inner()), look, on)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_resume(state: State<'_, Shared>) -> Result<LightsState, String> {
    op_resume(Some(state.inner()))
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_profile_create(
    state: State<'_, Shared>,
    name: String,
    look: Look,
) -> Result<LightsState, String> {
    op_profile_create(Some(state.inner()), name, look)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_profile_update(
    state: State<'_, Shared>,
    id: String,
    name: Option<String>,
    look: Option<Look>,
) -> Result<LightsState, String> {
    op_profile_update(Some(state.inner()), id, name, look)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_profile_delete(
    state: State<'_, Shared>,
    id: String,
) -> Result<LightsState, String> {
    op_profile_delete(Some(state.inner()), id)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_profile_duplicate(
    state: State<'_, Shared>,
    id: String,
) -> Result<LightsState, String> {
    op_profile_duplicate(Some(state.inner()), id)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_profile_apply(
    state: State<'_, Shared>,
    id: String,
) -> Result<LightsState, String> {
    op_profile_apply(Some(state.inner()), id)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_default_set(
    state: State<'_, Shared>,
    profile_id: String,
) -> Result<LightsState, String> {
    op_default_set(Some(state.inner()), profile_id)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_schedule_create(
    state: State<'_, Shared>,
    schedule: ScheduleInput,
) -> Result<LightsState, String> {
    op_schedule_create(Some(state.inner()), schedule)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_schedule_update(
    state: State<'_, Shared>,
    id: String,
    schedule: ScheduleInput,
) -> Result<LightsState, String> {
    op_schedule_update(Some(state.inner()), id, schedule)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_schedule_delete(
    state: State<'_, Shared>,
    id: String,
) -> Result<LightsState, String> {
    op_schedule_delete(Some(state.inner()), id)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_schedule_order(
    state: State<'_, Shared>,
    ids: Vec<String>,
) -> Result<LightsState, String> {
    op_schedule_order(Some(state.inner()), ids)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_schedules_pause(
    state: State<'_, Shared>,
    paused: bool,
) -> Result<LightsState, String> {
    op_schedules_pause(Some(state.inner()), paused)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_cities(q: Option<String>) -> Result<Vec<City>, String> {
    Ok(cities::search(q.as_deref().unwrap_or(""), 20))
}

#[tauri::command]
#[specta]
pub async fn lights_daylight_set(
    state: State<'_, Shared>,
    city_id: String,
) -> Result<LightsState, String> {
    op_daylight_set(Some(state.inner()), city_id)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_games_auto(
    state: State<'_, Shared>,
    enabled: bool,
) -> Result<LightsState, String> {
    op_games_auto(Some(state.inner()), enabled)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_game_set(
    state: State<'_, Shared>,
    game_key: String,
    mode: Option<GameLightMode>,
    color: Option<String>,
    profile_id: Option<String>,
    enabled: Option<bool>,
) -> Result<LightsState, String> {
    op_game_set(
        Some(state.inner()),
        game_key,
        mode,
        color,
        profile_id,
        enabled,
    )
    .await
    .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_signal_set(
    state: State<'_, Shared>,
    id: String,
    enabled: bool,
) -> Result<LightsState, String> {
    op_signal_set(Some(state.inner()), id, enabled)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_signal_preview(
    state: State<'_, Shared>,
    id: String,
) -> Result<LightsState, String> {
    op_signal_preview(Some(state.inner()), id)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_dismiss_signal(state: State<'_, Shared>) -> Result<LightsState, String> {
    op_signal_dismiss(Some(state.inner()))
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_screen_match(
    state: State<'_, Shared>,
    on: bool,
) -> Result<LightsState, String> {
    op_screen_match(Some(state.inner()), on)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_part_set(
    state: State<'_, Shared>,
    id: String,
    name: Option<String>,
    hidden: Option<bool>,
) -> Result<LightsState, String> {
    op_part_set(Some(state.inner()), id, name, hidden)
        .await
        .map_err(OpError::message)
}

#[tauri::command]
#[specta]
pub async fn lights_part_find(state: State<'_, Shared>, id: String) -> Result<LightsState, String> {
    op_part_find(Some(state.inner()), id)
        .await
        .map_err(OpError::message)
}
