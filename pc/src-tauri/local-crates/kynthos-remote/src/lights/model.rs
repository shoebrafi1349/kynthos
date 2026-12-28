//! Shared data types, effect metadata, and plain-word validators for PC lights.

use crate::hw_lights::Owner;
use serde::{Deserialize, Serialize};
use specta::Type;
use std::collections::BTreeMap;

/// Maximum length of a profile or schedule name.
pub const MAX_NAME_LEN: usize = 28;
/// Maximum length of a custom part name.
pub const MAX_PART_NAME_LEN: usize = 40;

pub const DEFAULT_PROFILE_ID: &str = "chill_blue";
pub const OFF_PROFILE_ID: &str = "off";

pub const WAVE_STYLES: [&str; 4] = ["Wave 1", "Wave 2", "Wave 3", "Wave 4"];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "snake_case")]
pub enum Source {
    Off,
    Signal,
    ScreenMatch,
    Game,
    Manual,
    Schedule,
    Default,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct EffectInfo {
    pub id: String,
    pub name: String,
    pub slots_min: u8,
    pub slots_max: u8,
    pub has_speed: bool,
    pub styles: Vec<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "snake_case")]
pub enum PartKind {
    Gpu,
    Header,
    Onboard,
    Device,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct Part {
    pub id: String,
    pub name: String,
    pub default_name: String,
    pub kind: PartKind,
    pub hidden: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct PartLook {
    pub on: bool,
    pub colors: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct Look {
    pub effect: String,
    pub brightness: u8,
    pub speed: u8,
    pub wave_style: Option<String>,
    pub parts: BTreeMap<String, PartLook>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct Profile {
    pub id: String,
    pub name: String,
    pub look: Look,
    pub built_in: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct Schedule {
    pub id: String,
    pub name: String,
    /// 0 = Monday .. 6 = Sunday.
    pub days: Vec<u8>,
    /// "HH:MM" or "sunset" (also accepts "sunrise").
    pub start: String,
    /// "HH:MM" or "sunrise" (also accepts "sunset").
    pub end: String,
    /// `None` means lights off.
    pub profile_id: Option<String>,
}

/// Schedule fields supplied when creating or updating a schedule.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct ScheduleInput {
    pub name: String,
    pub days: Vec<u8>,
    pub start: String,
    pub end: String,
    pub profile_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct Signal {
    pub id: String,
    pub name: String,
    pub color: String,
    pub enabled: bool,
}

/// A signal currently held until seen or dismissed.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct ActiveSignal {
    pub id: String,
    pub name: String,
    pub color: String,
    pub since_ms: u64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
pub struct City {
    pub id: String,
    pub name: String,
    pub country: String,
    pub lat: f64,
    pub lon: f64,
    pub tz: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct Daylight {
    pub city_id: Option<String>,
    pub city_name: Option<String>,
    pub sunrise: Option<String>,
    pub sunset: Option<String>,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "snake_case")]
pub enum GameLightMode {
    #[default]
    Auto,
    Custom,
    Profile,
    Off,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(default)]
pub struct GameLightPref {
    pub mode: GameLightMode,
    pub color: Option<String>,
    pub profile_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
pub struct LightsState {
    pub available: bool,
    pub owner: Owner,
    pub openrgb_installed: bool,
    pub on: bool,
    pub source: Source,
    pub source_label: String,
    pub now: Option<Look>,
    pub effects: Vec<EffectInfo>,
    pub parts: Vec<Part>,
    pub profiles: Vec<Profile>,
    pub default_profile_id: String,
    pub manual: Option<Look>,
    pub schedules: Vec<Schedule>,
    pub schedules_paused: bool,
    pub daylight: Daylight,
    pub games_auto: bool,
    pub signals: Vec<Signal>,
    pub screen_match: bool,
    #[serde(default)]
    pub active_signal: Option<ActiveSignal>,
}

/// All 10 supported light effects in contract order.
pub fn effects_info() -> Vec<EffectInfo> {
    const TABLE: [(&str, &str, u8, u8, bool); 10] = [
        ("still", "Still", 1, 6, false),
        ("breathe", "Breathe", 1, 6, true),
        ("flash", "Flash", 1, 6, true),
        ("double_flash", "Double flash", 1, 6, true),
        ("colour_cycle", "Colour cycle", 0, 0, true),
        ("wave", "Wave", 0, 0, true),
        ("random", "Random colours", 0, 0, false),
        ("gradient", "Gradient", 2, 4, true),
        ("colour_shift", "Colour shift", 2, 8, true),
        ("dazzle", "Dazzle", 2, 8, true),
    ];
    TABLE
        .into_iter()
        .map(|(id, name, slots_min, slots_max, has_speed)| EffectInfo {
            id: id.into(),
            name: name.into(),
            slots_min,
            slots_max,
            has_speed,
            styles: if id == "wave" {
                WAVE_STYLES.iter().map(|s| (*s).to_string()).collect()
            } else {
                Vec::new()
            },
        })
        .collect()
}

pub fn effect_info(id: &str) -> Option<EffectInfo> {
    effects_info().into_iter().find(|e| e.id == id)
}

/// Validates a `#RRGGBB` hex colour and returns the normalized uppercase `#RRGGBB` string.
pub fn validate_hex_color(raw: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    let hex = trimmed.strip_prefix('#').ok_or_else(|| {
        "That colour is not valid. Use a 6-digit hex colour like #3B82F6.".to_string()
    })?;
    if hex.len() != 6 || !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err("That colour is not valid. Use a 6-digit hex colour like #3B82F6.".to_string());
    }
    Ok(format!("#{}", hex.to_ascii_uppercase()))
}

/// Validates a profile or schedule name (non-empty, max 28 characters).
pub fn validate_name(raw: &str, kind: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(format!("Enter a {kind} name."));
    }
    if trimmed.chars().count() > MAX_NAME_LEN {
        return Err(format!(
            "Keep the {kind} name to {MAX_NAME_LEN} characters or fewer."
        ));
    }
    if trimmed.chars().any(|c| c.is_control()) {
        return Err(format!(
            "Remove special control characters from the {kind} name."
        ));
    }
    Ok(trimmed.to_string())
}

/// Validates a custom part name (empty clears it back to default; otherwise max 40 chars).
pub fn validate_part_name(raw: &str) -> Result<Option<String>, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(None);
    }
    if trimmed.chars().count() > MAX_PART_NAME_LEN {
        return Err(format!(
            "Keep the part name to {MAX_PART_NAME_LEN} characters or fewer."
        ));
    }
    if trimmed.chars().any(|c| c.is_control()) {
        return Err("Remove special control characters from the part name.".to_string());
    }
    Ok(Some(trimmed.to_string()))
}

/// Validates `"HH:MM"` (24-hour clock) and returns normalized `"HH:MM"`.
pub fn validate_hhmm(raw: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    let (h_str, m_str) = trimmed
        .split_once(':')
        .ok_or_else(|| "Times look like 22:00 (24-hour clock).".to_string())?;
    if h_str.len() != 2 || m_str.len() != 2 {
        return Err("Times look like 22:00 (24-hour clock).".to_string());
    }
    let h: u32 = h_str
        .parse()
        .map_err(|_| "Times look like 22:00 (24-hour clock).".to_string())?;
    let m: u32 = m_str
        .parse()
        .map_err(|_| "Times look like 22:00 (24-hour clock).".to_string())?;
    if h >= 24 || m >= 60 {
        return Err("Times go from 00:00 to 23:59.".to_string());
    }
    Ok(format!("{h:02}:{m:02}"))
}

/// Validates a schedule time boundary: `"sunrise"`, `"sunset"`, or `"HH:MM"`.
pub fn validate_schedule_time(raw: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    if trimmed.eq_ignore_ascii_case("sunrise") {
        return Ok("sunrise".to_string());
    }
    if trimmed.eq_ignore_ascii_case("sunset") {
        return Ok("sunset".to_string());
    }
    validate_hhmm(trimmed)
}

/// Validates weekdays (`0` = Monday through `6` = Sunday), removing duplicates while keeping order.
pub fn validate_days(days: &[u8]) -> Result<Vec<u8>, String> {
    let mut out = Vec::with_capacity(days.len());
    for &d in days {
        if d > 6 {
            return Err("Days must be between 0 (Monday) and 6 (Sunday).".to_string());
        }
        if !out.contains(&d) {
            out.push(d);
        }
    }
    Ok(out)
}

/// Parses a wave style string (`"Wave 1"`..`"Wave 4"` or `"1"`..`"4"`) to `1..=4`.
pub fn parse_wave_style(style: &str) -> Option<u8> {
    match style.trim() {
        "Wave 1" | "wave 1" | "1" => Some(1),
        "Wave 2" | "wave 2" | "2" => Some(2),
        "Wave 3" | "wave 3" | "3" => Some(3),
        "Wave 4" | "wave 4" | "4" => Some(4),
        _ => None,
    }
}

/// Validates a `Look` against the effect table, range limits, and hex colours.
pub fn validate_look(look: &Look) -> Result<Look, String> {
    let info = effect_info(&look.effect).ok_or_else(|| {
        format!(
            "That light effect does not exist. Choose one of: {}.",
            effects_info()
                .iter()
                .map(|e| e.id.as_str())
                .collect::<Vec<_>>()
                .join(", ")
        )
    })?;
    if look.brightness > 100 {
        return Err("Brightness goes from 0 to 100.".to_string());
    }
    if look.speed > 100 {
        return Err("Speed goes from 0 to 100.".to_string());
    }
    let wave_style = match (&look.wave_style, info.styles.is_empty()) {
        (Some(s), true) => {
            if !s.trim().is_empty() {
                return Err(format!("{} does not use a wave style.", info.name));
            }
            None
        }
        (Some(s), false) => {
            let n = parse_wave_style(s).ok_or_else(|| {
                "Wave style must be one of Wave 1, Wave 2, Wave 3, or Wave 4.".to_string()
            })?;
            Some(WAVE_STYLES[usize::from(n - 1)].to_string())
        }
        (None, false) => Some(WAVE_STYLES[0].to_string()),
        (None, true) => None,
    };
    if look.parts.is_empty() {
        return Err("Include at least one light part in the look.".to_string());
    }
    let mut normalized_parts = BTreeMap::new();
    for (part_id, part_look) in &look.parts {
        let key = part_id.trim();
        if key.is_empty() {
            return Err("Part id cannot be empty.".to_string());
        }
        let mut colors = Vec::with_capacity(part_look.colors.len());
        for c in &part_look.colors {
            colors.push(validate_hex_color(c)?);
        }
        let count = colors.len();
        let min = usize::from(info.slots_min);
        let max = usize::from(info.slots_max);
        // Parts that are switched off may carry 0 colours or valid slot colours.
        if (part_look.on || !colors.is_empty()) && !(min..=max).contains(&count) {
            if min == 0 && max == 0 {
                return Err(format!("{} picks its own colours.", info.name));
            } else if min == max {
                return Err(format!(
                    "{} needs {min} colour{}.",
                    info.name,
                    if min == 1 { "" } else { "s" }
                ));
            } else {
                return Err(format!(
                    "{} needs between {min} and {max} colours.",
                    info.name
                ));
            }
        }
        normalized_parts.insert(
            key.to_string(),
            PartLook {
                on: part_look.on,
                colors,
            },
        );
    }
    Ok(Look {
        effect: info.id,
        brightness: look.brightness,
        speed: look.speed,
        wave_style,
        parts: normalized_parts,
    })
}

/// Validates a `ScheduleInput` and ensures `profile_id` exists when `Some`.
pub fn validate_schedule_input(
    input: &ScheduleInput,
    profiles: &[Profile],
) -> Result<ScheduleInput, String> {
    let name = validate_name(&input.name, "schedule")?;
    let days = validate_days(&input.days)?;
    let start = validate_schedule_time(&input.start)?;
    let end = validate_schedule_time(&input.end)?;
    if let Some(pid) = &input.profile_id
        && !profiles.iter().any(|p| p.id == *pid)
    {
        return Err("That light profile does not exist.".to_string());
    }
    Ok(ScheduleInput {
        name,
        days,
        start,
        end,
        profile_id: input.profile_id.clone(),
    })
}

/// Picks a unique id slug based on `name` that does not collide with `existing`.
pub fn unique_slug<'a>(name: &str, existing: impl IntoIterator<Item = &'a str>) -> String {
    let used: std::collections::HashSet<&str> = existing.into_iter().collect();
    let mut base = String::new();
    let mut prev_underscore = false;
    for ch in name.chars() {
        let lower = ch.to_ascii_lowercase();
        if lower.is_ascii_alphanumeric() {
            base.push(lower);
            prev_underscore = false;
        } else if !prev_underscore && !base.is_empty() {
            base.push('_');
            prev_underscore = true;
        }
    }
    let base = base.trim_matches('_').to_string();
    let base = if base.is_empty() {
        "item".to_string()
    } else {
        base
    };
    if !used.contains(base.as_str()) {
        return base;
    }
    for n in 2u32..10_000 {
        let candidate = format!("{base}_{n}");
        if !used.contains(candidate.as_str()) {
            return candidate;
        }
    }
    format!("{base}_{}", chrono::Utc::now().timestamp_millis())
}

/// Builds a simple single-colour `still` look applied to `"default"`.
pub fn still_look(color: &str, brightness: u8) -> Look {
    let mut parts = BTreeMap::new();
    parts.insert(
        "default".to_string(),
        PartLook {
            on: true,
            colors: vec![color.to_string()],
        },
    );
    Look {
        effect: "still".to_string(),
        brightness: brightness.min(100),
        speed: 50,
        wave_style: None,
        parts,
    }
}

/// Builds the slow-pulse `breathe` look used while a signal is held (speed 67, brightness 100, all parts on).
pub fn signal_look(color: &str) -> Look {
    let mut parts = BTreeMap::new();
    parts.insert(
        "default".to_string(),
        PartLook {
            on: true,
            colors: vec![color.to_string()],
        },
    );
    Look {
        effect: "breathe".to_string(),
        brightness: 100,
        speed: 67,
        wave_style: None,
        parts,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn effects_info_has_all_10_in_contract_order_with_exact_slots() {
        let effects = effects_info();
        let ids: Vec<&str> = effects.iter().map(|e| e.id.as_str()).collect();
        assert_eq!(
            ids,
            vec![
                "still",
                "breathe",
                "flash",
                "double_flash",
                "colour_cycle",
                "wave",
                "random",
                "gradient",
                "colour_shift",
                "dazzle",
            ]
        );
        let slots: Vec<(u8, u8)> = effects.iter().map(|e| (e.slots_min, e.slots_max)).collect();
        assert_eq!(
            slots,
            vec![
                (1, 6),
                (1, 6),
                (1, 6),
                (1, 6),
                (0, 0),
                (0, 0),
                (0, 0),
                (2, 4),
                (2, 8),
                (2, 8),
            ]
        );
        let wave = effects.iter().find(|e| e.id == "wave").unwrap();
        assert_eq!(wave.styles.len(), 4);
        assert!(wave.has_speed);
        assert!(!effects[0].has_speed);
        assert!(!effects[6].has_speed);
    }

    #[test]
    fn validators_check_colors_names_times_days_and_looks() {
        assert_eq!(validate_hex_color(" #3b82f6 ").unwrap(), "#3B82F6");
        assert!(validate_hex_color("3B82F6").is_err());
        assert!(validate_hex_color("#FFF").is_err());
        assert!(validate_hex_color("#GGGGGG").is_err());

        assert_eq!(validate_name("  Chill  ", "profile").unwrap(), "Chill");
        assert!(validate_name("   ", "profile").is_err());
        assert!(validate_name(&"a".repeat(29), "profile").is_err());
        assert!(validate_name(&"a".repeat(28), "profile").is_ok());

        assert_eq!(validate_hhmm("07:05").unwrap(), "07:05");
        assert!(validate_hhmm("7:05").is_err());
        assert!(validate_hhmm("24:00").is_err());
        assert!(validate_hhmm("12:60").is_err());
        assert_eq!(validate_schedule_time("SUNSET").unwrap(), "sunset");
        assert_eq!(validate_schedule_time("sunrise").unwrap(), "sunrise");

        assert_eq!(validate_days(&[0, 4, 0, 6]).unwrap(), vec![0, 4, 6]);
        assert!(validate_days(&[7]).is_err());

        let ok = still_look("#3b82f6", 80);
        let validated = validate_look(&ok).unwrap();
        assert_eq!(validated.parts["default"].colors, vec!["#3B82F6"]);

        let mut bad_slots = ok.clone();
        bad_slots.effect = "gradient".into();
        assert!(validate_look(&bad_slots).is_err());

        let mut bad_bright = ok.clone();
        bad_bright.brightness = 101;
        assert!(validate_look(&bad_bright).is_err());

        let mut bad_wave = still_look("#3B82F6", 80);
        bad_wave.effect = "wave".into();
        bad_wave.parts.get_mut("default").unwrap().colors.clear();
        bad_wave.wave_style = Some("Wave 5".into());
        assert!(validate_look(&bad_wave).is_err());
        bad_wave.wave_style = Some("2".into());
        assert_eq!(
            validate_look(&bad_wave).unwrap().wave_style.as_deref(),
            Some("Wave 2")
        );
    }

    #[test]
    fn lights_state_and_look_serialize_with_contract_json_keys() {
        let look = still_look("#3B82F6", 75);
        let state = LightsState {
            available: true,
            owner: Owner::Kynthos,
            openrgb_installed: true,
            on: true,
            source: Source::Default,
            source_label: "Default: Chill blue".into(),
            now: Some(look.clone()),
            effects: effects_info(),
            parts: vec![Part {
                id: "0-abcd1234:all".into(),
                name: "GPU".into(),
                default_name: "Graphics card".into(),
                kind: PartKind::Gpu,
                hidden: false,
            }],
            profiles: vec![Profile {
                id: "chill_blue".into(),
                name: "Chill blue".into(),
                look,
                built_in: true,
            }],
            default_profile_id: "chill_blue".into(),
            manual: None,
            schedules: vec![Schedule {
                id: "weeknights".into(),
                name: "Weeknights".into(),
                days: vec![0, 1, 2, 3, 4],
                start: "sunset".into(),
                end: "sunrise".into(),
                profile_id: None,
            }],
            schedules_paused: false,
            daylight: Daylight {
                city_id: Some("mumbai".into()),
                city_name: Some("Mumbai".into()),
                sunrise: Some("07:15".into()),
                sunset: Some("17:58".into()),
            },
            games_auto: true,
            signals: vec![Signal {
                id: "download_done".into(),
                name: "Download finished".into(),
                color: "#4CD6A0".into(),
                enabled: true,
            }],
            screen_match: false,
            active_signal: None,
        };
        let v = serde_json::to_value(&state).unwrap();
        for key in [
            "available",
            "owner",
            "openrgb_installed",
            "on",
            "source",
            "source_label",
            "now",
            "effects",
            "parts",
            "profiles",
            "default_profile_id",
            "manual",
            "schedules",
            "schedules_paused",
            "daylight",
            "games_auto",
            "signals",
            "screen_match",
            "active_signal",
        ] {
            assert!(v.get(key).is_some(), "missing key {key}");
        }
        assert!(v["active_signal"].is_null());
        assert_eq!(v["owner"], "kynthos");
        assert_eq!(v["source"], "default");
        assert_eq!(v["effects"].as_array().unwrap().len(), 10);
        assert_eq!(v["now"]["effect"], "still");
        assert_eq!(v["now"]["parts"]["default"]["on"], true);
        assert_eq!(
            v["now"]["parts"]["default"]["colors"],
            serde_json::json!(["#3B82F6"])
        );
        assert_eq!(v["daylight"]["city_id"], "mumbai");
    }

    #[test]
    fn active_signal_json_shape_and_older_json_default() {
        let active = ActiveSignal {
            id: "pc_hot".into(),
            name: "PC is too hot".into(),
            color: "#B026FF".into(),
            since_ms: 1_765_000_000_123,
        };
        let active_val = serde_json::to_value(&active).unwrap();
        assert_eq!(
            active_val,
            serde_json::json!({
                "id": "pc_hot",
                "name": "PC is too hot",
                "color": "#B026FF",
                "since_ms": 1_765_000_000_123u64,
            })
        );

        let look = still_look("#3B82F6", 75);
        let state = LightsState {
            available: true,
            owner: Owner::Kynthos,
            openrgb_installed: true,
            on: true,
            source: Source::Signal,
            source_label: "Signal: PC is too hot".into(),
            now: Some(signal_look("#B026FF")),
            effects: effects_info(),
            parts: Vec::new(),
            profiles: Vec::new(),
            default_profile_id: "chill_blue".into(),
            manual: None,
            schedules: Vec::new(),
            schedules_paused: false,
            daylight: Daylight {
                city_id: None,
                city_name: None,
                sunrise: None,
                sunset: None,
            },
            games_auto: true,
            signals: Vec::new(),
            screen_match: false,
            active_signal: Some(active.clone()),
        };
        let mut obj = serde_json::to_value(&state).unwrap();
        assert_eq!(obj["active_signal"], active_val);

        // Older JSON without `active_signal` must still deserialize with `None`.
        obj.as_object_mut().unwrap().remove("active_signal");
        let parsed: LightsState = serde_json::from_value(obj).unwrap();
        assert_eq!(parsed.active_signal, None);
        let _ = look;
    }
}
