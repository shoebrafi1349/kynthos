//! Bridges a resolved Phase 1 `Look` onto the existing `LightSettings`-based hardware engine.

use super::model::{Look, Part, PartKind, PartLook, parse_wave_style, still_look};
use crate::hw_effects::rgb_to_hsv;
use crate::hw_settings::{LightSettings, parse_hex, to_hex};
use std::collections::BTreeMap;

pub(crate) fn part_look_for<'a>(look: &'a Look, part_id: &str) -> Option<&'a PartLook> {
    look.parts
        .get(part_id)
        .or_else(|| look.parts.get("default"))
        .or_else(|| look.parts.values().next())
}

fn first_color(look: &Look, parts: &[Part]) -> Option<[u8; 3]> {
    for part in parts.iter().filter(|p| !p.hidden) {
        if let Some(pl) = part_look_for(look, &part.id)
            && pl.on
            && let Some(hex) = pl.colors.first().and_then(|c| parse_hex(c))
        {
            return Some(hex);
        }
    }
    look.parts
        .values()
        .flat_map(|pl| pl.colors.iter())
        .find_map(|c| parse_hex(c))
}

/// Maps a resolved `Look` (or `None` when lights are off) onto `LightSettings` for `hw_effects`.
///
/// Clears `match_game` and `off_at_night` on the returned copy because `lights::resolve` has
/// already applied game matching and schedules.
pub fn look_to_light_settings(
    resolved: Option<&Look>,
    parts: &[Part],
    base: &LightSettings,
) -> LightSettings {
    let Some(look) = resolved else {
        return LightSettings {
            on: false,
            match_game: false,
            off_at_night: false,
            ..base.clone()
        };
    };

    let visible_gpus: Vec<&Part> = parts
        .iter()
        .filter(|p| !p.hidden && p.kind == PartKind::Gpu)
        .collect();
    let visible_boards: Vec<&Part> = parts
        .iter()
        .filter(|p| !p.hidden && p.kind != PartKind::Gpu)
        .collect();

    let fallback_on = look.parts.values().next().is_some_and(|p| p.on);
    let gpu_enabled = if parts.is_empty() {
        fallback_on
    } else if visible_gpus.is_empty() {
        false
    } else {
        visible_gpus
            .iter()
            .any(|p| part_look_for(look, &p.id).is_some_and(|pl| pl.on))
    };
    let board_enabled = if parts.is_empty() {
        fallback_on
    } else if visible_boards.is_empty() {
        false
    } else {
        visible_boards
            .iter()
            .any(|p| part_look_for(look, &p.id).is_some_and(|pl| pl.on))
    };

    let rgb = first_color(look, parts)
        .or_else(|| parse_hex(&base.color))
        .unwrap_or([0x3B, 0x82, 0xF6]);
    let (hue, saturation, value) = rgb_to_hsv(rgb);
    let wave_style = look
        .wave_style
        .as_deref()
        .and_then(parse_wave_style)
        .unwrap_or(1);

    LightSettings {
        on: gpu_enabled || board_enabled,
        color: to_hex(rgb),
        effect: look.effect.clone(),
        hue,
        saturation,
        value,
        brightness: look.brightness.min(100),
        speed: look.speed.min(100),
        wave_style,
        gpu_enabled,
        board_enabled,
        match_game: false,
        off_at_night: false,
        night_from: base.night_from.clone(),
        night_to: base.night_to.clone(),
        off_while_asleep: base.off_while_asleep,
    }
}

/// Converts a legacy `LightSettings` update into a `Look` for the `manual` override.
pub fn light_settings_to_look(s: &LightSettings, parts: &[Part]) -> Look {
    let hex = to_hex(parse_hex(&s.color).unwrap_or_else(|| crate::hw_effects::base_color(s)))
        .to_ascii_uppercase();
    let info = super::model::effect_info(&s.effect);
    let slots_min = info.as_ref().map_or(1, |i| i.slots_min);
    let make_colors = || {
        if slots_min == 0 {
            Vec::new()
        } else {
            vec![hex.clone(); usize::from(slots_min)]
        }
    };

    let mut map = BTreeMap::new();
    if parts.is_empty() {
        map.insert(
            "default".to_string(),
            PartLook {
                on: s.gpu_enabled || s.board_enabled,
                colors: make_colors(),
            },
        );
    } else {
        for p in parts {
            let on = match p.kind {
                PartKind::Gpu => s.gpu_enabled,
                _ => s.board_enabled,
            };
            map.insert(
                p.id.clone(),
                PartLook {
                    on,
                    colors: make_colors(),
                },
            );
        }
    }

    let wave_style = (s.effect == "wave").then(|| {
        super::model::WAVE_STYLES
            .get(usize::from(s.wave_style.clamp(1, 4) - 1))
            .copied()
            .unwrap_or("Wave 1")
            .to_string()
    });

    Look {
        effect: s.effect.clone(),
        brightness: s.brightness.min(100),
        speed: s.speed.min(100),
        wave_style,
        parts: map,
    }
}

/// Builds a white `still` look highlighting only `target_part_id` for "Find it".
pub fn find_part_look(target_part_id: &str, parts: &[Part]) -> Look {
    let mut map = BTreeMap::new();
    if parts.is_empty() {
        return still_look("#FFFFFF", 100);
    }
    for p in parts {
        map.insert(
            p.id.clone(),
            PartLook {
                on: p.id == target_part_id,
                colors: vec!["#FFFFFF".to_string()],
            },
        );
    }
    Look {
        effect: "still".to_string(),
        brightness: 100,
        speed: 50,
        wave_style: None,
        parts: map,
    }
}

/// Full per-part resolution carried to `LightsEngine` without changing Phase 1's `state.rs`.
#[derive(Debug, Clone)]
pub struct EngineResolved {
    pub light_settings: LightSettings,
    pub look: Option<Look>,
    pub parts: Vec<Part>,
    pub find_part: Option<(String, bool)>,
    pub master_on: bool,
    pub screen_match_active: bool,
}

/// Resolves the active look (including `screen_color` and `Find it`), updates source notifications,
/// and returns both the legacy `LightSettings` and per-part `Look`.
pub fn resolve_engine_look(
    openrgb_devices: &[crate::openrgb::Device],
    fallback_devices: &[crate::hw_lights::DiscoveredDevice],
    screen_color: Option<[u8; 3]>,
) -> EngineResolved {
    use chrono::Datelike;

    let now_local = chrono::Local::now().naive_local();
    let (settings, cleared) = super::state::current_settings_with_expiry(now_local);
    let parts = if openrgb_devices.is_empty() {
        super::parts::discover_parts(
            fallback_devices,
            &settings.part_names,
            &settings.part_hidden,
        )
    } else {
        super::parts::discover_parts_from_openrgb(
            openrgb_devices,
            &settings.part_names,
            &settings.part_hidden,
        )
    };

    let mut ctx = super::state::live_context(&settings);
    ctx.screen_match_color = screen_color.map(to_hex);

    let weekday = now_local.weekday().num_days_from_monday() as u8;
    let (resolved, source, label) = super::resolve::resolve(now_local, weekday, &settings, &ctx);

    let find_part = super::state::runtime().live_find_part();
    let light_settings = match &find_part {
        Some((part_id, lit)) => {
            if *lit {
                let look = find_part_look(part_id, &parts);
                look_to_light_settings(Some(&look), &parts, &settings.lights)
            } else {
                look_to_light_settings(None, &parts, &settings.lights)
            }
        }
        None => look_to_light_settings(resolved.as_ref(), &parts, &settings.lights),
    };

    let source_changed = super::state::runtime().note_source(source, &label);
    if (cleared || source_changed)
        && let Some(shared) = crate::shared()
    {
        let devices_copy = fallback_devices.to_vec();
        let screen_hex = ctx.screen_match_color.clone();
        tauri::async_runtime::spawn(async move {
            if let Ok(found) = crate::hw_api::hw_found_async(false).await {
                let now = chrono::Local::now().naive_local();
                let s = crate::hw_api::hw_settings();
                let mut c = super::state::live_context(&s);
                c.screen_match_color = screen_hex;
                let active = super::state::runtime().active_signal();
                let state = super::state::build_state_with_signal(
                    &s,
                    &found,
                    &devices_copy,
                    now,
                    &c,
                    active,
                );
                use tauri::Emitter;
                let _ = shared.app.emit("lights::changed", &state);
            }
        });
    }

    EngineResolved {
        light_settings,
        look: resolved,
        parts,
        find_part,
        master_on: settings.lights.on,
        screen_match_active: settings.screen_match && settings.lights.on,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_parts() -> Vec<Part> {
        vec![
            Part {
                id: "0-aaa:all".into(),
                name: "GPU".into(),
                default_name: "Graphics card".into(),
                kind: PartKind::Gpu,
                hidden: false,
            },
            Part {
                id: "1-bbb:all".into(),
                name: "Board".into(),
                default_name: "Onboard lights".into(),
                kind: PartKind::Onboard,
                hidden: false,
            },
        ]
    }

    #[test]
    fn none_resolved_turns_lights_off_and_clears_legacy_overrides() {
        let base = LightSettings {
            on: true,
            match_game: true,
            off_at_night: true,
            ..Default::default()
        };
        let mapped = look_to_light_settings(None, &sample_parts(), &base);
        assert!(!mapped.on);
        assert!(!mapped.match_game);
        assert!(!mapped.off_at_night);
    }

    #[test]
    fn resolved_look_maps_effect_color_speed_wave_and_part_switches() {
        let parts = sample_parts();
        let mut map = BTreeMap::new();
        map.insert(
            "0-aaa:all".into(),
            PartLook {
                on: true,
                colors: vec!["#FF0000".into()],
            },
        );
        map.insert(
            "1-bbb:all".into(),
            PartLook {
                on: false,
                colors: vec!["#00FF00".into()],
            },
        );
        let look = Look {
            effect: "wave".into(),
            brightness: 65,
            speed: 80,
            wave_style: Some("Wave 3".into()),
            parts: map,
        };
        let mapped = look_to_light_settings(Some(&look), &parts, &LightSettings::default());
        assert!(mapped.on);
        assert_eq!(mapped.effect, "wave");
        assert_eq!(mapped.brightness, 65);
        assert_eq!(mapped.speed, 80);
        assert_eq!(mapped.wave_style, 3);
        assert!(mapped.gpu_enabled);
        assert!(!mapped.board_enabled);
        assert_eq!(mapped.color, "#ff0000");
        assert_eq!(mapped.hue, 0);
    }

    #[test]
    fn hidden_part_is_treated_as_off_and_missing_part_uses_first_entry() {
        let mut parts = sample_parts();
        parts[0].hidden = true;
        let look = still_look("#00FF00", 70);
        let mapped = look_to_light_settings(Some(&look), &parts, &LightSettings::default());
        assert!(!mapped.gpu_enabled);
        assert!(mapped.board_enabled);
        assert_eq!(mapped.color, "#00ff00");
    }

    #[test]
    fn legacy_light_settings_round_trip_to_look() {
        let parts = sample_parts();
        let legacy = LightSettings {
            effect: "gradient".into(),
            color: "#ff6b35".into(),
            brightness: 90,
            speed: 35,
            gpu_enabled: true,
            board_enabled: false,
            ..Default::default()
        };
        let look = light_settings_to_look(&legacy, &parts);
        assert_eq!(look.effect, "gradient");
        assert_eq!(look.parts["0-aaa:all"].colors.len(), 2);
        assert!(look.parts["0-aaa:all"].on);
        assert!(!look.parts["1-bbb:all"].on);
    }
}
