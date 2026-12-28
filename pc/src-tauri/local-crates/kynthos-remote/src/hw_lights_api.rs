//! The lights part of the PC hardware API: what `GET /pc/hardware` says about the lights, and how
//! a `POST /pc/lights` change is checked and applied to the saved settings. See
//! `docs/pc-hardware-api.md`.

use crate::hw_effects::{
    EFFECTS, Part, WAVE_STYLES, base_color, effect_by_id, hsv_to_rgb, legacy_effect_id, parse_hhmm,
    rgb_to_hsv,
};
use crate::hw_lights::Owner;
use crate::hw_settings::{LightSettings, parse_hex, to_hex};
use serde::{Deserialize, Serialize};

/// A change to the lights. Every field is optional; numbers are wide so a bad one gets a
/// plain-English answer instead of a parse error. `color` and `effect: "rainbow"` are what the
/// first phone app sends; `hue`, `saturation` and `value` are the colour as HSV.
#[derive(Deserialize, Default, Debug, Clone)]
pub struct LightsChange {
    pub on: Option<bool>,
    pub color: Option<String>,
    pub effect: Option<String>,
    pub hue: Option<i64>,
    pub saturation: Option<i64>,
    pub value: Option<i64>,
    pub brightness: Option<i64>,
    pub speed: Option<i64>,
    pub wave_style: Option<i64>,
    pub gpu_enabled: Option<bool>,
    pub board_enabled: Option<bool>,
    pub match_game: Option<bool>,
    pub off_at_night: Option<bool>,
    pub night_from: Option<String>,
    pub night_to: Option<String>,
    pub off_while_asleep: Option<bool>,
    #[serde(default)]
    pub look: Option<crate::lights::model::Look>,
}

impl LightsChange {
    /// True when any pre-Lights+ field is present in the request.
    pub fn has_legacy_fields(&self) -> bool {
        self.color.is_some()
            || self.effect.is_some()
            || self.hue.is_some()
            || self.saturation.is_some()
            || self.value.is_some()
            || self.brightness.is_some()
            || self.speed.is_some()
            || self.wave_style.is_some()
            || self.gpu_enabled.is_some()
            || self.board_enabled.is_some()
            || self.match_game.is_some()
            || self.off_at_night.is_some()
            || self.night_from.is_some()
            || self.night_to.is_some()
            || self.off_while_asleep.is_some()
    }
}

fn in_range(v: Option<i64>, lo: i64, hi: i64, message: &str) -> Result<(), String> {
    match v {
        Some(n) if !(lo..=hi).contains(&n) => Err(message.into()),
        _ => Ok(()),
    }
}

/// Checks a lights change; the message is plain words.
pub fn check_lights(c: &LightsChange) -> Result<(), String> {
    if let Some(col) = &c.color
        && parse_hex(col).is_none()
    {
        return Err("That colour is not valid. Use a colour like #7dd3fc.".into());
    }
    if let Some(e) = &c.effect
        && effect_by_id(e).is_none()
    {
        return Err(format!(
            "That light effect does not exist. Use one of: {}.",
            EFFECTS.iter().map(|e| e.id).collect::<Vec<_>>().join(", ")
        ));
    }
    in_range(c.hue, 0, 359, "Hue goes from 0 to 359.")?;
    in_range(c.saturation, 0, 100, "Saturation goes from 0 to 100.")?;
    in_range(c.value, 0, 100, "Colour value goes from 0 to 100.")?;
    in_range(c.brightness, 0, 100, "Brightness goes from 0 to 100.")?;
    in_range(c.speed, 0, 100, "Speed goes from 0 to 100.")?;
    in_range(
        c.wave_style,
        1,
        i64::from(WAVE_STYLES),
        "Wave style goes from 1 to 4.",
    )?;
    for t in [&c.night_from, &c.night_to].into_iter().flatten() {
        if parse_hhmm(t).is_none() {
            return Err("Night times look like 22:00 (hours and minutes, 24 hour clock).".into());
        }
    }
    Ok(())
}

/// The settings after `c`, which must have passed `check_lights`. A hex colour sets hue,
/// saturation and value; hue, saturation or value alone change only that part of the colour. When
/// both are sent, the HSV numbers win.
pub fn apply_change(mut s: LightSettings, c: &LightsChange) -> LightSettings {
    if let Some(v) = c.on {
        s.on = v;
    }
    if let Some(hex) = c.color.as_deref().and_then(parse_hex) {
        let (h, sat, val) = rgb_to_hsv(hex);
        (s.hue, s.saturation, s.value) = (h, sat, val);
    }
    if let Some(v) = c.hue {
        s.hue = v as u16;
    }
    if let Some(v) = c.saturation {
        s.saturation = v as u8;
    }
    if let Some(v) = c.value {
        s.value = v as u8;
    }
    s.color = to_hex(base_color(&s));
    if let Some(e) = c.effect.as_deref().and_then(effect_by_id) {
        s.effect = e.id.into();
    }
    if let Some(v) = c.brightness {
        s.brightness = v as u8;
    }
    if let Some(v) = c.speed {
        s.speed = v as u8;
    }
    if let Some(v) = c.wave_style {
        s.wave_style = v as u8;
    }
    if let Some(v) = c.gpu_enabled {
        s.gpu_enabled = v;
    }
    if let Some(v) = c.board_enabled {
        s.board_enabled = v;
    }
    if let Some(v) = c.match_game {
        s.match_game = v;
    }
    if let Some(v) = c.off_at_night {
        s.off_at_night = v;
    }
    if let Some(v) = &c.night_from {
        s.night_from = v.trim().into();
    }
    if let Some(v) = &c.night_to {
        s.night_to = v.trim().into();
    }
    if let Some(v) = c.off_while_asleep {
        s.off_while_asleep = v;
    }
    s
}

#[derive(Serialize)]
struct PartBody {
    id: &'static str,
    name: &'static str,
    /// `gpu` or `board`.
    kind: Part,
    enabled: bool,
    /// Whether OpenRGB has a device for it right now.
    present: bool,
}

#[derive(Serialize)]
struct EffectBody {
    id: &'static str,
    name: &'static str,
    /// The parts that run this effect in their own hardware.
    parts: Vec<&'static str>,
    /// What a part that lacks it shows instead: `{"gpu": "still"}`.
    fallbacks: std::collections::BTreeMap<&'static str, &'static str>,
    uses_colour: bool,
    has_speed: bool,
    /// How many styles (the board's wave has 4); 0 for none.
    styles: u8,
}

#[derive(Serialize)]
pub struct LightsBody {
    available: bool,
    owner: Owner,
    on: bool,
    color: String,
    /// What the first phone app understands: `still`, `breathe` or `rainbow` (for the colour
    /// cycle); the other effects appear under their own id.
    effect: String,
    /// The effect id from `effects`.
    effect_id: String,
    hue: u16,
    saturation: u8,
    value: u8,
    brightness: u8,
    speed: u8,
    wave_style: u8,
    match_game: bool,
    off_at_night: bool,
    night_from: String,
    night_to: String,
    off_while_asleep: bool,
    parts: Vec<PartBody>,
    effects: Vec<EffectBody>,
}

fn effects_body() -> Vec<EffectBody> {
    EFFECTS
        .iter()
        .map(|e| EffectBody {
            id: e.id,
            name: e.name,
            parts: Part::ALL
                .into_iter()
                .filter(|p| e.supports(*p))
                .map(Part::id)
                .collect(),
            fallbacks: Part::ALL
                .into_iter()
                .filter(|p| !e.supports(*p))
                .map(|p| (p.id(), e.fallback(p)))
                .collect(),
            uses_colour: e.uses_colour,
            has_speed: e.has_speed,
            styles: e.styles(),
        })
        .collect()
}

/// `present` is the parts that have a device in OpenRGB.
pub fn lights_body(s: &LightSettings, owner: Owner, present: &[Part]) -> LightsBody {
    let rgb = hsv_to_rgb(
        f32::from(s.hue),
        f32::from(s.saturation) / 100.0,
        f32::from(s.value) / 100.0,
    );
    LightsBody {
        available: owner != Owner::None,
        owner,
        on: s.on,
        color: to_hex(rgb),
        effect: legacy_effect_id(&s.effect).into(),
        effect_id: s.effect.clone(),
        hue: s.hue,
        saturation: s.saturation,
        value: s.value,
        brightness: s.brightness,
        speed: s.speed,
        wave_style: s.wave_style,
        match_game: s.match_game,
        off_at_night: s.off_at_night,
        night_from: s.night_from.clone(),
        night_to: s.night_to.clone(),
        off_while_asleep: s.off_while_asleep,
        parts: Part::ALL
            .into_iter()
            .map(|p| PartBody {
                id: p.id(),
                name: p.name(),
                kind: p,
                enabled: match p {
                    Part::Gpu => s.gpu_enabled,
                    Part::Board => s.board_enabled,
                },
                present: present.contains(&p),
            })
            .collect(),
        effects: effects_body(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn change(f: impl FnOnce(&mut LightsChange)) -> LightsChange {
        let mut c = LightsChange::default();
        f(&mut c);
        c
    }

    #[test]
    fn bad_requests_are_refused_in_plain_words() {
        let bad: Vec<(LightsChange, &str)> = vec![
            (change(|c| c.color = Some("red".into())), "colour"),
            (change(|c| c.effect = Some("strobe".into())), "effect"),
            (change(|c| c.hue = Some(360)), "Hue"),
            (change(|c| c.hue = Some(-1)), "Hue"),
            (change(|c| c.saturation = Some(101)), "Saturation"),
            (change(|c| c.value = Some(101)), "value"),
            (change(|c| c.brightness = Some(101)), "Brightness"),
            (change(|c| c.speed = Some(101)), "Speed"),
            (change(|c| c.wave_style = Some(0)), "Wave"),
            (change(|c| c.wave_style = Some(5)), "Wave"),
            (change(|c| c.night_from = Some("25:00".into())), "Night"),
            (change(|c| c.night_to = Some("7pm".into())), "Night"),
        ];
        for (c, word) in bad {
            let e = check_lights(&c).expect_err(&format!("{c:?}"));
            assert!(e.contains(word), "{e}");
            assert!(!e.contains('—'));
        }
        let ok = change(|c| {
            c.color = Some("#aabbcc".into());
            c.effect = Some("rainbow".into());
            c.hue = Some(359);
            c.saturation = Some(0);
            c.value = Some(100);
            c.brightness = Some(100);
            c.speed = Some(0);
            c.wave_style = Some(4);
            c.night_from = Some("22:00".into());
            c.night_to = Some("07:30".into());
        });
        assert!(check_lights(&ok).is_ok());
        assert!(check_lights(&LightsChange::default()).is_ok());
    }

    #[test]
    fn the_first_phone_apps_fields_keep_working() {
        let s = apply_change(
            LightSettings::default(),
            &change(|c| {
                c.on = Some(false);
                c.color = Some("#ff0000".into());
                c.effect = Some("rainbow".into());
                c.brightness = Some(40);
                c.off_at_night = Some(true);
            }),
        );
        assert!(!s.on && s.off_at_night);
        assert_eq!((s.hue, s.saturation, s.value), (0, 100, 100));
        assert_eq!(s.color, "#ff0000");
        assert_eq!(s.effect, "colour_cycle");
        assert_eq!(s.brightness, 40);
        let b = serde_json::to_value(lights_body(&s, Owner::Kynthos, &[])).unwrap();
        assert_eq!(b["effect"], "rainbow", "the old app reads rainbow");
        assert_eq!(b["effect_id"], "colour_cycle");
        assert_eq!(b["color"], "#ff0000");
    }

    #[test]
    fn hsv_fields_win_over_hex_and_change_only_what_they_name() {
        let s = apply_change(
            LightSettings::default(),
            &change(|c| {
                c.color = Some("#ff0000".into());
                c.hue = Some(120);
            }),
        );
        assert_eq!((s.hue, s.saturation, s.value), (120, 100, 100));
        assert_eq!(s.color, "#00ff00");
        let s = apply_change(s, &change(|c| c.saturation = Some(0)));
        assert_eq!((s.hue, s.saturation), (120, 0), "hue is kept while grey");
        assert_eq!(s.color, "#ffffff");
    }

    #[test]
    fn the_body_lists_parts_effects_and_what_each_part_supports() {
        let s = LightSettings {
            board_enabled: false,
            ..Default::default()
        };
        let v = serde_json::to_value(lights_body(&s, Owner::Kynthos, &[Part::Gpu])).unwrap();
        let parts = v["parts"].as_array().unwrap();
        assert_eq!(parts.len(), 2);
        assert_eq!(parts[0]["id"], "gpu");
        assert_eq!(parts[0]["enabled"], true);
        assert_eq!(parts[0]["present"], true);
        assert_eq!(parts[1]["kind"], "board");
        assert_eq!(parts[1]["enabled"], false);
        assert_eq!(parts[1]["present"], false);
        let effects = v["effects"].as_array().unwrap();
        assert_eq!(effects.len(), 10);
        let by = |id: &str| effects.iter().find(|e| e["id"] == id).unwrap();
        assert_eq!(by("still")["parts"], serde_json::json!(["gpu", "board"]));
        assert_eq!(by("random")["parts"], serde_json::json!(["board"]));
        assert_eq!(by("random")["fallbacks"]["gpu"], "still");
        assert_eq!(by("dazzle")["parts"], serde_json::json!(["gpu"]));
        assert_eq!(by("wave")["styles"], 4);
        assert_eq!(by("colour_cycle")["uses_colour"], false);
        assert_eq!(by("breathe")["has_speed"], true);
        assert_eq!(v["speed"], 50);
        assert_eq!(v["wave_style"], 1);
        assert_eq!(v["night_from"], "22:00");
    }

    #[test]
    fn the_lights_body_is_unavailable_only_when_nothing_can_drive_them() {
        let s = LightSettings::default();
        assert!(lights_body(&s, Owner::Kynthos, &[]).available);
        assert!(lights_body(&s, Owner::Vendor, &[]).available);
        assert!(!lights_body(&s, Owner::None, &[]).available);
        let v = serde_json::to_value(lights_body(&s, Owner::Vendor, &[])).unwrap();
        assert_eq!(v["owner"], "vendor");
    }
}
