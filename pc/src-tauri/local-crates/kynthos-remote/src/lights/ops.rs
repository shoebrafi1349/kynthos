//! Shared operations for PC lights HTTP routes and Tauri commands.

use super::cities;
use super::model::{
    GameLightMode, GameLightPref, LightsState, Look, MAX_NAME_LEN, OFF_PROFILE_ID, Profile,
    Schedule, ScheduleInput, unique_slug, validate_hex_color, validate_look, validate_name,
    validate_part_name, validate_schedule_input,
};
use super::parts::discover_parts;
use super::state::{current_state_async, emit_changed, runtime};
use super::store::migrate_game_enabled;
use crate::Shared;
use crate::hw_api::{
    hw_found_async, hw_lights_engine, hw_settings, hw_streaming_memo, hw_try_update,
    refresh_streaming_lights,
};
use crate::hw_lights::{Found, Owner, decide_owner};
use axum::{
    Json,
    http::StatusCode,
    response::{IntoResponse, Response},
};
use serde_json::json;
use std::collections::HashSet;
use std::time::Duration;

const SIGNAL_FLASH_DURATION: Duration = Duration::from_millis(2100);
const FIND_PART_DURATION: Duration = Duration::from_secs(3);

/// Plain-word error mapped to HTTP `{error, message}` and Tauri `Err(String)`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum OpError {
    BadInput(String),
    NotFound(String),
    NoOpenRgb(String),
    Internal(String),
}

impl OpError {
    pub fn message(self) -> String {
        match self {
            Self::BadInput(m) | Self::NotFound(m) | Self::NoOpenRgb(m) | Self::Internal(m) => m,
        }
    }

    pub fn into_response(self) -> Response {
        let (status, code, message) = match self {
            Self::BadInput(m) => (StatusCode::BAD_REQUEST, "bad_request", m),
            Self::NotFound(m) => (StatusCode::NOT_FOUND, "not_found", m),
            Self::NoOpenRgb(m) => (StatusCode::CONFLICT, "no_openrgb", m),
            Self::Internal(m) => (StatusCode::INTERNAL_SERVER_ERROR, "failed", m),
        };
        (status, Json(json!({ "error": code, "message": message }))).into_response()
    }
}

/// What a person reads when a lights step fails internally. The detail goes to the log, never to the phone.
pub(crate) fn plain_lights_error(what: &str, e: &str) -> OpError {
    tracing::warn!("lights: {what}: {e}");
    let text = match what {
        "save light settings" => {
            "The light settings could not be saved. Check free space on the PC and try again."
        }
        _ => "Could not check the PC lights right now. Try again in a moment.",
    };
    OpError::Internal(text.to_string())
}

pub(crate) async fn require_openrgb() -> Result<Found, OpError> {
    let found = hw_found_async(false)
        .await
        .map_err(|e| plain_lights_error("check OpenRGB", &e))?;
    match decide_owner(
        found.sdk_reachable,
        found.vendor_running,
        found.openrgb_installed,
    ) {
        Owner::Kynthos => Ok(found),
        Owner::Vendor => Err(OpError::NoOpenRgb(
            "Another lighting program is running the lights. Open Setup and health to let Kynthos take over."
                .to_string(),
        )),
        Owner::None => Err(OpError::NoOpenRgb(
            "OpenRGB is not installed on this PC. Open Setup and health to set up PC lights."
                .to_string(),
        )),
    }
}

fn update_settings(
    f: impl FnOnce(crate::hw_settings::HwSettings) -> Result<crate::hw_settings::HwSettings, OpError>,
) -> Result<(), OpError> {
    match hw_try_update(f) {
        Ok(Ok(_)) => Ok(()),
        Ok(Err(e)) => Err(e),
        Err(msg) => Err(plain_lights_error("save light settings", &msg)),
    }
}

/// A look the person chose by hand must show: a held signal (such as "PC is too hot", which can
/// sit there for hours) would otherwise keep overriding it, so the controls seem to do nothing.
fn user_took_over_look() {
    runtime().dismiss_signals();
}

async fn finish_change(shared: Option<&Shared>) -> Result<LightsState, OpError> {
    hw_lights_engine().wake_now();
    let state = current_state_async()
        .await
        .map_err(|e| plain_lights_error("read light state", &e))?;
    if let Some(s) = shared {
        emit_changed(s, &state);
    }
    Ok(state)
}

fn map_schedule_err(msg: String) -> OpError {
    if msg.contains("does not exist") {
        OpError::NotFound(msg)
    } else {
        OpError::BadInput(msg)
    }
}

/// Builds `"<name> copy"` within the 28-character limit.
pub fn copy_label(name: &str) -> String {
    const SUFFIX: &str = " copy";
    let prefix: String = name
        .trim()
        .chars()
        .take(MAX_NAME_LEN - SUFFIX.len())
        .collect();
    format!("{}{}", prefix.trim_end(), SUFFIX)
}

pub async fn op_state() -> Result<LightsState, OpError> {
    current_state_async()
        .await
        .map_err(|e| plain_lights_error("read light state", &e))
}

pub async fn op_state_seen(shared: Option<&Shared>) -> Result<LightsState, OpError> {
    if runtime().mark_signals_seen() {
        finish_change(shared).await
    } else {
        op_state().await
    }
}

pub async fn op_set(
    shared: Option<&Shared>,
    look: Option<Look>,
    on: Option<bool>,
) -> Result<LightsState, OpError> {
    let validated_look = match look {
        Some(l) => Some(validate_look(&l).map_err(OpError::BadInput)?),
        None => None,
    };
    require_openrgb().await?;
    let now_unix = chrono::Utc::now().timestamp();
    if validated_look.is_some() {
        user_took_over_look();
    }
    update_settings(|mut s| {
        if let Some(v) = on {
            s.lights.on = v;
        }
        if let Some(l) = validated_look {
            s.manual = Some(l);
            s.manual_set_at = Some(now_unix);
        }
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_resume(shared: Option<&Shared>) -> Result<LightsState, OpError> {
    require_openrgb().await?;
    update_settings(|mut s| {
        s.manual = None;
        s.manual_set_at = None;
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_profile_create(
    shared: Option<&Shared>,
    name: String,
    look: Look,
) -> Result<LightsState, OpError> {
    let name = validate_name(&name, "profile").map_err(OpError::BadInput)?;
    let look = validate_look(&look).map_err(OpError::BadInput)?;
    update_settings(|mut s| {
        let id = unique_slug(&name, s.profiles.iter().map(|p| p.id.as_str()));
        s.profiles.push(Profile {
            id,
            name,
            look,
            built_in: false,
        });
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_profile_update(
    shared: Option<&Shared>,
    id: String,
    name: Option<String>,
    look: Option<Look>,
) -> Result<LightsState, OpError> {
    let name = match name {
        Some(n) => Some(validate_name(&n, "profile").map_err(OpError::BadInput)?),
        None => None,
    };
    let look = match look {
        Some(l) => Some(validate_look(&l).map_err(OpError::BadInput)?),
        None => None,
    };
    update_settings(|mut s| {
        let Some(p) = s.profiles.iter_mut().find(|p| p.id == id) else {
            return Err(OpError::NotFound("That profile was not found.".to_string()));
        };
        if p.id == OFF_PROFILE_ID {
            return Err(OpError::BadInput(
                "The Off profile cannot be changed.".to_string(),
            ));
        }
        if let Some(n) = name {
            p.name = n;
        }
        if let Some(l) = look {
            p.look = l;
        }
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_profile_delete(
    shared: Option<&Shared>,
    id: String,
) -> Result<LightsState, OpError> {
    update_settings(|mut s| {
        if !s.profiles.iter().any(|p| p.id == id) {
            return Err(OpError::NotFound("That profile was not found.".to_string()));
        }
        if id == OFF_PROFILE_ID {
            return Err(OpError::BadInput(
                "The Off profile cannot be deleted.".to_string(),
            ));
        }
        if id == s.default_profile_id {
            return Err(OpError::BadInput(
                "Pick another default profile before deleting this one.".to_string(),
            ));
        }
        s.profiles.retain(|p| p.id != id);
        let fallback = s.default_profile_id.clone();
        for sched in &mut s.schedules {
            if sched.profile_id.as_deref() == Some(id.as_str()) {
                sched.profile_id = Some(fallback.clone());
            }
        }
        for pref in s.game_prefs.values_mut() {
            if pref.profile_id.as_deref() == Some(id.as_str()) {
                pref.profile_id = None;
                if pref.mode == GameLightMode::Profile {
                    pref.mode = GameLightMode::Auto;
                }
            }
        }
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_profile_duplicate(
    shared: Option<&Shared>,
    id: String,
) -> Result<LightsState, OpError> {
    update_settings(|mut s| {
        let Some(orig) = s.profiles.iter().find(|p| p.id == id).cloned() else {
            return Err(OpError::NotFound("That profile was not found.".to_string()));
        };
        let copy_name = copy_label(&orig.name);
        let new_id = unique_slug(&copy_name, s.profiles.iter().map(|p| p.id.as_str()));
        s.profiles.push(Profile {
            id: new_id,
            name: copy_name,
            look: orig.look,
            built_in: false,
        });
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_profile_apply(shared: Option<&Shared>, id: String) -> Result<LightsState, OpError> {
    require_openrgb().await?;
    let now_unix = chrono::Utc::now().timestamp();
    update_settings(|mut s| {
        let Some(profile) = s.profiles.iter().find(|p| p.id == id).cloned() else {
            return Err(OpError::NotFound("That profile was not found.".to_string()));
        };
        if profile.id != OFF_PROFILE_ID {
            s.lights.on = true;
        }
        s.manual = Some(profile.look);
        s.manual_set_at = Some(now_unix);
        Ok(s)
    })?;
    user_took_over_look();
    finish_change(shared).await
}

pub async fn op_default_set(
    shared: Option<&Shared>,
    profile_id: String,
) -> Result<LightsState, OpError> {
    update_settings(|mut s| {
        if !s.profiles.iter().any(|p| p.id == profile_id) {
            return Err(OpError::NotFound("That profile was not found.".to_string()));
        }
        s.default_profile_id = profile_id;
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_schedule_create(
    shared: Option<&Shared>,
    input: ScheduleInput,
) -> Result<LightsState, OpError> {
    update_settings(|mut s| {
        let clean = validate_schedule_input(&input, &s.profiles).map_err(map_schedule_err)?;
        let id = unique_slug(&clean.name, s.schedules.iter().map(|r| r.id.as_str()));
        s.schedules.push(Schedule {
            id,
            name: clean.name,
            days: clean.days,
            start: clean.start,
            end: clean.end,
            profile_id: clean.profile_id,
        });
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_schedule_update(
    shared: Option<&Shared>,
    id: String,
    input: ScheduleInput,
) -> Result<LightsState, OpError> {
    update_settings(|mut s| {
        if !s.schedules.iter().any(|r| r.id == id) {
            return Err(OpError::NotFound(
                "That schedule was not found.".to_string(),
            ));
        }
        let clean = validate_schedule_input(&input, &s.profiles).map_err(map_schedule_err)?;
        if let Some(row) = s.schedules.iter_mut().find(|r| r.id == id) {
            row.name = clean.name;
            row.days = clean.days;
            row.start = clean.start;
            row.end = clean.end;
            row.profile_id = clean.profile_id;
        }
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_schedule_delete(
    shared: Option<&Shared>,
    id: String,
) -> Result<LightsState, OpError> {
    update_settings(|mut s| {
        let before = s.schedules.len();
        s.schedules.retain(|r| r.id != id);
        if s.schedules.len() == before {
            return Err(OpError::NotFound(
                "That schedule was not found.".to_string(),
            ));
        }
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_schedule_order(
    shared: Option<&Shared>,
    ids: Vec<String>,
) -> Result<LightsState, OpError> {
    update_settings(|mut s| {
        let current: HashSet<&str> = s.schedules.iter().map(|r| r.id.as_str()).collect();
        let wanted: HashSet<&str> = ids.iter().map(String::as_str).collect();
        if ids.len() != s.schedules.len() || wanted.len() != ids.len() || current != wanted {
            return Err(OpError::BadInput(
                "The schedule order must list every existing schedule once.".to_string(),
            ));
        }
        let mut old = std::mem::take(&mut s.schedules);
        for id in ids {
            if let Some(pos) = old.iter().position(|r| r.id == id) {
                s.schedules.push(old.remove(pos));
            }
        }
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_schedules_pause(
    shared: Option<&Shared>,
    paused: bool,
) -> Result<LightsState, OpError> {
    update_settings(|mut s| {
        s.schedules_paused = paused;
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_daylight_set(
    shared: Option<&Shared>,
    city_id: String,
) -> Result<LightsState, OpError> {
    let Some(city) = cities::find_city(city_id.trim()) else {
        return Err(OpError::NotFound("That city was not found.".to_string()));
    };
    update_settings(|mut s| {
        s.daylight_city_id = Some(city.id);
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_games_auto(shared: Option<&Shared>, enabled: bool) -> Result<LightsState, OpError> {
    update_settings(|mut s| {
        s.games_auto = enabled;
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_game_set(
    shared: Option<&Shared>,
    game_key: String,
    mode: Option<GameLightMode>,
    color: Option<String>,
    profile_id: Option<String>,
    enabled: Option<bool>,
) -> Result<LightsState, OpError> {
    let validated_color = match color {
        Some(c) => Some(validate_hex_color(&c).map_err(OpError::BadInput)?),
        None => None,
    };

    update_settings(|mut s| {
        let prev = s.game_prefs.get(&game_key).cloned();
        let next = if let Some(m) = mode {
            let color_val = validated_color.or_else(|| prev.as_ref().and_then(|p| p.color.clone()));
            let profile_val =
                profile_id.or_else(|| prev.as_ref().and_then(|p| p.profile_id.clone()));
            match m {
                GameLightMode::Custom if color_val.is_none() => {
                    return Err(OpError::BadInput(
                        "Pick a colour for custom game lights.".to_string(),
                    ));
                }
                GameLightMode::Profile => {
                    let Some(pid) = profile_val.as_deref() else {
                        return Err(OpError::BadInput(
                            "Pick a profile for game lights.".to_string(),
                        ));
                    };
                    if !s.profiles.iter().any(|p| p.id == pid) {
                        return Err(OpError::NotFound("That profile was not found.".to_string()));
                    }
                }
                _ => {}
            }
            GameLightPref {
                mode: m,
                color: color_val,
                profile_id: profile_val,
            }
        } else if let Some(en) = enabled {
            migrate_game_enabled(en, prev)
        } else {
            return Err(OpError::BadInput(
                "Choose a game lights mode (auto, custom, profile, or off).".to_string(),
            ));
        };

        s.lights_off_games.retain(|k| k != &game_key);
        s.game_prefs.insert(game_key.clone(), next);
        Ok(s)
    })?;

    if let Some(s) = shared
        && let Some(memo) = hw_streaming_memo()
    {
        refresh_streaming_lights(s, &memo.app_uuid).await;
    }
    finish_change(shared).await
}

/// Applies a bulk light mode ("auto", "off", "profile:<id>", "<profile_id>", or "custom:#RRGGBB")
/// onto `s.game_prefs` for each key in `game_keys`. Returns the keys whose effective preference changed.
pub fn apply_bulk_light_mode(
    s: &mut crate::hw_settings::HwSettings,
    game_keys: &[String],
    light_mode: &str,
) -> Result<Vec<String>, OpError> {
    let trimmed = light_mode.trim();
    if trimmed.is_empty() {
        return Err(OpError::BadInput("Choose a game lights mode.".to_string()));
    }

    enum Target {
        Auto,
        Off,
        Profile(String),
        Custom(String),
    }

    let target = if trimmed.eq_ignore_ascii_case("auto")
        || trimmed.eq_ignore_ascii_case("match")
        || trimmed.eq_ignore_ascii_case("from_art")
        || trimmed.eq_ignore_ascii_case("match game art")
    {
        Target::Auto
    } else if trimmed.eq_ignore_ascii_case("off")
        || trimmed.eq_ignore_ascii_case("lights off")
        || trimmed.eq_ignore_ascii_case("lights_off")
    {
        Target::Off
    } else if let Some(hex) = trimmed.strip_prefix("custom:") {
        let valid = validate_hex_color(hex).map_err(OpError::BadInput)?;
        Target::Custom(valid)
    } else {
        let wanted = trimmed.strip_prefix("profile:").unwrap_or(trimmed).trim();
        if wanted == OFF_PROFILE_ID {
            Target::Off
        } else if let Some(profile) = s
            .profiles
            .iter()
            .find(|p| p.id == wanted || p.name.eq_ignore_ascii_case(wanted))
        {
            Target::Profile(profile.id.clone())
        } else {
            return Err(OpError::NotFound("That profile was not found.".to_string()));
        }
    };

    let mut changed = Vec::new();
    for key in game_keys {
        let prev = s.game_prefs.get(key).cloned();
        let prev_effective = prev.clone().unwrap_or_else(|| GameLightPref {
            mode: if s.game_lights_enabled(key) {
                GameLightMode::Auto
            } else {
                GameLightMode::Off
            },
            color: None,
            profile_id: None,
        });
        let next = match &target {
            Target::Auto => GameLightPref {
                mode: GameLightMode::Auto,
                color: prev.as_ref().and_then(|p| p.color.clone()),
                profile_id: prev.as_ref().and_then(|p| p.profile_id.clone()),
            },
            Target::Off => GameLightPref {
                mode: GameLightMode::Off,
                color: prev.as_ref().and_then(|p| p.color.clone()),
                profile_id: prev.as_ref().and_then(|p| p.profile_id.clone()),
            },
            Target::Profile(pid) => GameLightPref {
                mode: GameLightMode::Profile,
                color: prev.as_ref().and_then(|p| p.color.clone()),
                profile_id: Some(pid.clone()),
            },
            Target::Custom(hex) => GameLightPref {
                mode: GameLightMode::Custom,
                color: Some(hex.clone()),
                profile_id: prev.as_ref().and_then(|p| p.profile_id.clone()),
            },
        };
        if prev_effective != next {
            changed.push(key.clone());
        }
        s.lights_off_games.retain(|k| k != key);
        s.game_prefs.insert(key.clone(), next);
    }
    Ok(changed)
}

/// Applies `light_mode` to all `game_keys` in `HwSettings.game_prefs`, saves once, and emits `lights::changed` if anything changed.
pub async fn op_games_bulk_set(
    shared: Option<&Shared>,
    game_keys: &[String],
    light_mode: &str,
) -> Result<Vec<String>, OpError> {
    if game_keys.is_empty() {
        return Ok(Vec::new());
    }
    let mut changed = Vec::new();
    update_settings(|mut s| {
        changed = apply_bulk_light_mode(&mut s, game_keys, light_mode)?;
        Ok(s)
    })?;
    if !changed.is_empty() {
        if let Some(s) = shared
            && let Some(memo) = hw_streaming_memo()
        {
            refresh_streaming_lights(s, &memo.app_uuid).await;
        }
        finish_change(shared).await?;
    }
    Ok(changed)
}

pub async fn op_signal_set(
    shared: Option<&Shared>,
    id: String,
    enabled: bool,
) -> Result<LightsState, OpError> {
    update_settings(|mut s| {
        let Some(sig) = s.signals.iter_mut().find(|x| x.id == id) else {
            return Err(OpError::NotFound("That signal was not found.".to_string()));
        };
        sig.enabled = enabled;
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_signal_preview(
    shared: Option<&Shared>,
    id: String,
) -> Result<LightsState, OpError> {
    let settings = hw_settings();
    let Some(sig) = settings.signals.iter().find(|x| x.id == id).cloned() else {
        return Err(OpError::NotFound("That signal was not found.".to_string()));
    };
    require_openrgb().await?;
    let token = runtime().set_signal_preview(&sig, SIGNAL_FLASH_DURATION);
    let state = finish_change(shared).await?;

    let shared_clone = shared.cloned();
    tokio::spawn(async move {
        tokio::time::sleep(SIGNAL_FLASH_DURATION).await;
        if runtime().expire_signal_preview(token) {
            hw_lights_engine().wake_now();
            if let Some(s) = shared_clone
                && let Ok(st) = current_state_async().await
            {
                emit_changed(&s, &st);
            }
        }
    });
    Ok(state)
}

pub async fn op_signal_dismiss(shared: Option<&Shared>) -> Result<LightsState, OpError> {
    runtime().dismiss_signals();
    finish_change(shared).await
}

pub async fn op_screen_match(shared: Option<&Shared>, on: bool) -> Result<LightsState, OpError> {
    if on {
        require_openrgb().await?;
    }
    update_settings(|mut s| {
        s.screen_match = on;
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_part_set(
    shared: Option<&Shared>,
    id: String,
    name: Option<String>,
    hidden: Option<bool>,
) -> Result<LightsState, OpError> {
    let cleaned_name = match name {
        Some(n) => Some(validate_part_name(&n).map_err(OpError::BadInput)?),
        None => None,
    };
    let devices = hw_lights_engine().discovered_devices();
    update_settings(|mut s| {
        let parts = discover_parts(&devices, &s.part_names, &s.part_hidden);
        let known = parts.iter().any(|p| p.id == id)
            || s.part_names.contains_key(&id)
            || s.part_hidden.contains_key(&id);
        if !known {
            return Err(OpError::NotFound(
                "That light part was not found.".to_string(),
            ));
        }
        if let Some(maybe_name) = cleaned_name {
            match maybe_name {
                Some(n) => {
                    s.part_names.insert(id.clone(), n);
                }
                None => {
                    s.part_names.remove(&id);
                }
            }
        }
        if let Some(h) = hidden {
            if h {
                s.part_hidden.insert(id, true);
            } else {
                s.part_hidden.remove(&id);
            }
        }
        Ok(s)
    })?;
    finish_change(shared).await
}

pub async fn op_part_find(shared: Option<&Shared>, id: String) -> Result<LightsState, OpError> {
    require_openrgb().await?;
    let settings = hw_settings();
    let devices = hw_lights_engine().discovered_devices();
    let parts = discover_parts(&devices, &settings.part_names, &settings.part_hidden);
    if !parts.iter().any(|p| p.id == id) {
        return Err(OpError::NotFound(
            "That light part was not found.".to_string(),
        ));
    }
    runtime().set_find_part(id, FIND_PART_DURATION);
    hw_lights_engine().wake_now();

    tokio::spawn(async {
        for _ in 0..7 {
            tokio::time::sleep(Duration::from_millis(500)).await;
            hw_lights_engine().wake_now();
            if runtime().live_find_part().is_none() {
                break;
            }
        }
    });

    finish_change(shared).await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn choosing_a_look_by_hand_clears_a_held_signal() {
        let sig = crate::lights::model::Signal {
            id: "pc_hot".to_string(),
            name: "PC is too hot".to_string(),
            color: "#b026ff".to_string(),
            enabled: true,
        };
        runtime().hold_signal_at(&sig, std::time::Instant::now(), 1);
        assert!(runtime().active_signal().is_some());
        user_took_over_look();
        assert!(runtime().active_signal().is_none());
    }

    #[test]
    fn copy_label_respects_max_name_len() {
        assert_eq!(copy_label("Chill blue"), "Chill blue copy");
        let long = "a".repeat(28);
        let copied = copy_label(&long);
        assert!(copied.chars().count() <= MAX_NAME_LEN);
        assert!(copied.ends_with(" copy"));
    }

    #[test]
    fn bulk_light_mode_updates_game_prefs_and_tracks_changes() {
        let mut s = crate::hw_settings::HwSettings::default();
        let keys = vec!["k1".to_string(), "k2".to_string()];

        // Setting off changes both (implicit default is Auto).
        let changed = apply_bulk_light_mode(&mut s, &keys, "off").unwrap();
        assert_eq!(changed, keys);
        assert_eq!(s.game_prefs["k1"].mode, GameLightMode::Off);
        assert_eq!(s.game_prefs["k2"].mode, GameLightMode::Off);

        // Applying off again changes nothing.
        assert!(
            apply_bulk_light_mode(&mut s, &keys, "off")
                .unwrap()
                .is_empty()
        );

        // Profile by id or name.
        let changed_prof = apply_bulk_light_mode(&mut s, &keys, "profile:chill_blue").unwrap();
        assert_eq!(changed_prof, keys);
        assert_eq!(s.game_prefs["k1"].mode, GameLightMode::Profile);
        assert_eq!(s.game_prefs["k1"].profile_id.as_deref(), Some("chill_blue"));

        let changed_name = apply_bulk_light_mode(&mut s, &keys, "Sunset").unwrap();
        assert_eq!(changed_name, keys);
        assert_eq!(s.game_prefs["k1"].profile_id.as_deref(), Some("sunset"));

        // Auto resets back.
        let changed_auto = apply_bulk_light_mode(&mut s, &keys, "auto").unwrap();
        assert_eq!(changed_auto, keys);
        assert_eq!(s.game_prefs["k1"].mode, GameLightMode::Auto);

        // Unknown profile fails cleanly.
        assert!(matches!(
            apply_bulk_light_mode(&mut s, &keys, "profile:missing"),
            Err(OpError::NotFound(_))
        ));
    }

    #[tokio::test]
    async fn error_responses_use_contract_codes_and_statuses() {
        use http_body_util::BodyExt;
        for (err, expected_status, expected_code) in [
            (
                OpError::BadInput("Bad".into()),
                StatusCode::BAD_REQUEST,
                "bad_request",
            ),
            (
                OpError::NotFound("Missing".into()),
                StatusCode::NOT_FOUND,
                "not_found",
            ),
            (
                OpError::NoOpenRgb("No OpenRGB".into()),
                StatusCode::CONFLICT,
                "no_openrgb",
            ),
        ] {
            let resp = err.into_response();
            assert_eq!(resp.status(), expected_status);
            let bytes = resp.into_body().collect().await.unwrap().to_bytes();
            let v: serde_json::Value = serde_json::from_slice(&bytes).unwrap();
            assert_eq!(v["error"], expected_code);
            assert!(v["message"].as_str().is_some_and(|s| !s.is_empty()));
        }
    }

    #[test]
    fn plain_lights_error_hides_raw_paths_and_os_text() {
        let err = plain_lights_error(
            "save light settings",
            r"could not save the PC settings: C:\Users\secret\hardware.json: os error 5",
        );
        let msg = err.message();
        assert!(!msg.contains("hardware.json"));
        assert!(!msg.contains("os error"));
        assert!(!msg.contains(r"C:\"));
        assert!(msg.contains("could not be saved"));

        let read_err = plain_lights_error("read light state", "raw internal failure");
        assert!(!read_err.message().contains("raw internal failure"));
    }
}
