//! The light effects Kynthos offers and how each maps onto a light's own hardware mode.
//!
//! Nothing here talks to the network: it is the pure part (effect table, colour and speed maths,
//! the night window, and the plan that says which mode and values one device should get), so it
//! can be tested without OpenRGB. The lights run their own effects; Kynthos only picks the mode and
//! sends it once.

use crate::hw_settings::LightSettings;
use crate::openrgb::{COLORS_MODE_SPECIFIC, COLORS_PER_LED, DEVICE_TYPE_GPU, Device, Mode};

/// The two kinds of light Kynthos treats as one switch each.
#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Part {
    Gpu,
    /// The motherboard, with the fan and cooler headers that hang on it.
    Board,
}

impl Part {
    pub const ALL: [Part; 2] = [Part::Gpu, Part::Board];

    pub fn id(self) -> &'static str {
        match self {
            Part::Gpu => "gpu",
            Part::Board => "board",
        }
    }

    pub fn name(self) -> &'static str {
        match self {
            Part::Gpu => "Graphics card",
            Part::Board => "Motherboard and fans",
        }
    }

    /// Which part a device belongs to: a graphics card is `Gpu`, everything else rides with the board.
    pub fn of_device(d: &Device) -> Part {
        if d.device_type == DEVICE_TYPE_GPU {
            Part::Gpu
        } else {
            Part::Board
        }
    }
}

/// One friendly effect and the hardware mode names that make it on each part (empty: none).
pub struct EffectDef {
    pub id: &'static str,
    pub name: &'static str,
    /// Whether the chosen colour matters (a colour cycle makes its own colours).
    pub uses_colour: bool,
    gpu: &'static [&'static str],
    /// One name per wave style on the board; every other effect has at most one.
    board: &'static [&'static str],
    /// Whether the speed slider does something on at least one part.
    pub has_speed: bool,
}

impl EffectDef {
    pub fn mode_names(&self, part: Part) -> &'static [&'static str] {
        match part {
            Part::Gpu => self.gpu,
            Part::Board => self.board,
        }
    }

    pub fn supports(&self, part: Part) -> bool {
        !self.mode_names(part).is_empty()
    }

    /// How many styles the effect has (0: none). Only the board's wave has four.
    pub fn styles(&self) -> u8 {
        if self.board.len() > 1 {
            self.board.len() as u8
        } else {
            0
        }
    }

    /// What a part that lacks this effect does instead.
    pub fn fallback(&self, part: Part) -> &'static str {
        if self.id == "double_flash" && EFFECTS[2].supports(part) {
            "flash"
        } else {
            "still"
        }
    }
}

pub const WAVE_STYLES: u8 = 4;

pub const EFFECTS: [EffectDef; 10] = [
    EffectDef {
        id: "still",
        name: "Still",
        uses_colour: true,
        gpu: &["Static"],
        board: &["Static"],
        has_speed: false,
    },
    EffectDef {
        id: "breathe",
        name: "Breathe",
        uses_colour: true,
        gpu: &["Pulse"],
        board: &["Breathing"],
        has_speed: true,
    },
    EffectDef {
        id: "flash",
        name: "Flash",
        uses_colour: true,
        gpu: &["Flash"],
        board: &["Flashing"],
        has_speed: true,
    },
    EffectDef {
        id: "double_flash",
        name: "Double flash",
        uses_colour: true,
        gpu: &["Double Flash"],
        board: &["Double Flash"],
        has_speed: true,
    },
    EffectDef {
        id: "colour_cycle",
        name: "Colour cycle",
        uses_colour: false,
        gpu: &["Color Cycle"],
        board: &["Color Cycle"],
        has_speed: true,
    },
    EffectDef {
        id: "wave",
        name: "Wave",
        uses_colour: false,
        gpu: &["Wave"],
        board: &["Wave 1", "Wave 2", "Wave 3", "Wave 4"],
        has_speed: true,
    },
    EffectDef {
        id: "random",
        name: "Random colours",
        uses_colour: false,
        gpu: &[],
        board: &["Random"],
        has_speed: false,
    },
    EffectDef {
        id: "gradient",
        name: "Gradient",
        uses_colour: true,
        gpu: &["Gradient"],
        board: &[],
        has_speed: true,
    },
    EffectDef {
        id: "colour_shift",
        name: "Colour shift",
        uses_colour: true,
        gpu: &["Color Shift"],
        board: &[],
        has_speed: true,
    },
    EffectDef {
        id: "dazzle",
        name: "Dazzle",
        uses_colour: true,
        gpu: &["Dazzle"],
        board: &[],
        has_speed: true,
    },
];

/// The effect with this id; `rainbow` (the first phone app's word) is the colour cycle.
pub fn effect_by_id(id: &str) -> Option<&'static EffectDef> {
    let id = if id == "rainbow" { "colour_cycle" } else { id };
    EFFECTS.iter().find(|e| e.id == id)
}

/// The id the first phone app understands: it only knows `still`, `breathe` and `rainbow`.
pub fn legacy_effect_id(id: &str) -> &str {
    if id == "colour_cycle" { "rainbow" } else { id }
}

// ------------------------------------------------------------------ colour and number maths

pub fn hsv_to_rgb(h: f32, s: f32, v: f32) -> [u8; 3] {
    let h = h.rem_euclid(360.0) / 60.0;
    let (i, f) = (h.floor() as u32, h.fract());
    let (p, q, t) = (v * (1.0 - s), v * (1.0 - s * f), v * (1.0 - s * (1.0 - f)));
    let (r, g, b) = match i % 6 {
        0 => (v, t, p),
        1 => (q, v, p),
        2 => (p, v, t),
        3 => (p, q, v),
        4 => (t, p, v),
        _ => (v, p, q),
    };
    [r, g, b].map(|c| (c * 255.0).round() as u8)
}

/// Hue 0 to 359, saturation 0 to 100, value 0 to 100.
pub fn rgb_to_hsv(rgb: [u8; 3]) -> (u16, u8, u8) {
    let [r, g, b] = rgb.map(|c| f32::from(c) / 255.0);
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let d = max - min;
    let h = if d == 0.0 {
        0.0
    } else if max == r {
        ((g - b) / d).rem_euclid(6.0) * 60.0
    } else if max == g {
        ((b - r) / d + 2.0) * 60.0
    } else {
        ((r - g) / d + 4.0) * 60.0
    };
    let s = if max == 0.0 { 0.0 } else { d / max };
    (
        (h.round() as u16) % 360,
        (s * 100.0).round() as u8,
        (max * 100.0).round() as u8,
    )
}

/// The colour the settings ask for (hue, saturation, value).
pub fn base_color(s: &LightSettings) -> [u8; 3] {
    hsv_to_rgb(
        f32::from(s.hue),
        f32::from(s.saturation.min(100)) / 100.0,
        f32::from(s.value.min(100)) / 100.0,
    )
}

pub fn scale(rgb: [u8; 3], percent: u32) -> [u8; 3] {
    let p = percent.min(100);
    rgb.map(|c| ((u32::from(c) * p + 50) / 100) as u8)
}

/// A point `percent` (0 to 100) of the way from `from` to `to`; `from` may be the bigger number
/// (some lights count speed downwards).
pub fn map_range(percent: u8, from: u32, to: u32) -> u32 {
    let t = f64::from(percent.min(100)) / 100.0;
    (f64::from(from) + (f64::from(to) - f64::from(from)) * t).round() as u32
}

/// The same colour turned `degrees` round the colour wheel.
fn rotate_hue(rgb: [u8; 3], degrees: f32) -> [u8; 3] {
    let (h, s, v) = rgb_to_hsv(rgb);
    hsv_to_rgb(
        f32::from(h) + degrees,
        f32::from(s) / 100.0,
        f32::from(v) / 100.0,
    )
}

/// The colours of a mode that takes a list: one for a mode that wants one, otherwise three
/// evenly spaced around the wheel from the chosen colour (a shift or dazzle needs several).
pub fn palette(base: [u8; 3], colors_min: u32, colors_max: u32) -> Vec<[u8; 3]> {
    let want = if colors_max > 1 { 3 } else { 1 };
    let n = want.clamp(colors_min.max(1), colors_max.max(1));
    (0..n)
        .map(|i| {
            if i == 0 {
                base
            } else {
                rotate_hue(base, 360.0 / n as f32 * i as f32)
            }
        })
        .collect()
}

// ------------------------------------------------------------------ night window

/// `HH:MM` to minutes after midnight.
pub fn parse_hhmm(text: &str) -> Option<u32> {
    let (h, m) = text.trim().split_once(':')?;
    if h.len() != 2 || m.len() != 2 {
        return None;
    }
    let (h, m) = (h.parse::<u32>().ok()?, m.parse::<u32>().ok()?);
    (h < 24 && m < 60).then_some(h * 60 + m)
}

/// Whether `now` (minutes after midnight) is inside `from` (inclusive) to `to` (exclusive). A
/// window may run past midnight (22:00 to 07:00); equal times mean no window at all.
pub fn in_night_window(from: u32, to: u32, now: u32) -> bool {
    if from == to {
        false
    } else if from < to {
        (from..to).contains(&now)
    } else {
        now >= from || now < to
    }
}

/// What the lights should be doing right now.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Wanted {
    pub lit: bool,
    pub base: [u8; 3],
}

/// `now_minutes` is the local time as minutes after midnight.
pub fn wanted(
    s: &LightSettings,
    game_color: Option<[u8; 3]>,
    sleeping: bool,
    now_minutes: u32,
) -> Wanted {
    let night = s.off_at_night
        && match (parse_hhmm(&s.night_from), parse_hhmm(&s.night_to)) {
            (Some(f), Some(t)) => in_night_window(f, t, now_minutes),
            _ => false,
        };
    let off = !s.on || (sleeping && s.off_while_asleep) || night || s.brightness == 0;
    let manual = base_color(s);
    let base = if s.match_game {
        game_color.unwrap_or(manual)
    } else {
        manual
    };
    Wanted { lit: !off, base }
}

// ------------------------------------------------------------------ the plan for one device

/// What one device should be told: the mode to switch to, and a colour for every LED when the
/// mode takes its colour per LED.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DevicePlan {
    pub device: u32,
    pub mode_index: u32,
    pub mode: Mode,
    pub leds: Option<[u8; 3]>,
    /// The effect id the device really shows (differs from the one asked for on a fall back).
    pub shows: &'static str,
}

fn find_mode(d: &Device, name: &str) -> Option<usize> {
    d.modes
        .iter()
        .position(|m| m.name.eq_ignore_ascii_case(name))
}

/// Sets the speed, brightness and colour on a copy of `mode`. A mode without a brightness
/// control gets a dimmed colour instead.
fn tuned(
    mode: &Mode,
    rgb: [u8; 3],
    brightness: u8,
    speed: u8,
    uses_speed: bool,
) -> (Mode, Option<[u8; 3]>) {
    let mut m = mode.clone();
    if uses_speed && m.has_speed() {
        m.speed = map_range(speed, m.speed_min, m.speed_max);
    }
    let color = if m.has_brightness() {
        m.brightness = map_range(brightness, m.brightness_min, m.brightness_max);
        rgb
    } else {
        scale(rgb, u32::from(brightness))
    };
    let mut leds = None;
    match m.color_mode {
        // Some boards (Gigabyte ARGB headers) show the per-LED buffer even in a mode-colour
        // mode, so the LEDs get the look colour too or the old colour keeps glowing.
        COLORS_MODE_SPECIFIC => {
            m.colors = palette(color, m.colors_min, m.colors_max);
            leds = Some(color);
        }
        COLORS_PER_LED => leds = Some(color),
        _ => {}
    }
    (m, leds)
}

/// The plan for one device, or `None` when it has neither the wanted mode, a Static mode nor a
/// Direct mode to fall back to.
pub fn plan_device(d: &Device, want: &Wanted, s: &LightSettings) -> Option<DevicePlan> {
    let part = Part::of_device(d);
    let enabled = match part {
        Part::Gpu => s.gpu_enabled,
        Part::Board => s.board_enabled,
    };
    let still = &EFFECTS[0];
    let asked = effect_by_id(&s.effect).unwrap_or(still);
    let (effect, style) = if want.lit && enabled {
        let style = usize::from(s.wave_style.clamp(1, WAVE_STYLES)) - 1;
        if asked.supports(part) {
            (asked, style)
        } else {
            let fb = effect_by_id(asked.fallback(part)).unwrap_or(still);
            (fb, 0)
        }
    } else {
        (still, 0)
    };
    let names = effect.mode_names(part);
    let name = names.get(style).or_else(|| names.first())?;
    let color = if want.lit && enabled {
        want.base
    } else {
        [0, 0, 0]
    };
    let brightness = if want.lit && enabled {
        s.brightness
    } else {
        100
    };
    let found = find_mode(d, name)
        // A device that lists its own Static under another name still has a Direct mode.
        .map(|i| (i, effect))
        .or_else(|| find_mode(d, "Direct").map(|i| (i, still)))?;
    let (mut index, shown) = found;
    // A board whose Static takes a mode colour (Gigabyte ARGB headers) ignores that colour on
    // its headers; only the per-LED buffer in Direct mode really lights or darkens them.
    if shown.id == still.id
        && d.modes[index].color_mode == COLORS_MODE_SPECIFIC
        && let Some(direct) = find_mode(d, "Direct")
    {
        index = direct;
    }
    let (mode, leds) = tuned(&d.modes[index], color, brightness, s.speed, shown.has_speed);
    // A mode that takes no colour at all (Direct lists none) is driven per LED.
    let leds =
        leds.or_else(|| (d.modes[index].name.eq_ignore_ascii_case("Direct")).then_some(color));
    Some(DevicePlan {
        device: d.index,
        mode_index: index as u32,
        mode,
        leds,
        shows: shown.id,
    })
}

/// Plans for every device.
pub fn plan_all(devices: &[Device], want: &Wanted, s: &LightSettings) -> Vec<DevicePlan> {
    devices
        .iter()
        .filter_map(|d| plan_device(d, want, s))
        .collect()
}

// ------------------------------------------------------------------ tests

#[cfg(test)]
mod tests {
    use super::*;

    fn mode(
        name: &str,
        flags: u32,
        speed: (u32, u32),
        bright: (u32, u32),
        colors: (u32, u32),
        cm: u32,
    ) -> Mode {
        Mode {
            name: name.into(),
            value: 1,
            flags,
            speed_min: speed.0,
            speed_max: speed.1,
            speed: speed.0,
            brightness_min: bright.0,
            brightness_max: bright.1,
            brightness: bright.1,
            colors_min: colors.0,
            colors_max: colors.1,
            color_mode: cm,
            ..Default::default()
        }
    }

    /// The graphics card and the board as the live OpenRGB describes them (2026-12-13).
    fn gpu() -> Device {
        Device {
            index: 0,
            name: "Gigabyte Radeon".into(),
            device_type: DEVICE_TYPE_GPU,
            led_count: 4,
            zones: vec![],
            active_mode: 1,
            modes: vec![
                mode("Static", 0x130, (0, 0), (1, 10), (0, 0), 1),
                mode("Direct", 0x130, (0, 0), (1, 10), (0, 0), 1),
                mode("Pulse", 0x121, (1, 6), (1, 10), (0, 0), 1),
                mode("Flash", 0x131, (1, 6), (1, 10), (0, 0), 1),
                mode("Double Flash", 0x131, (1, 6), (1, 10), (0, 0), 1),
                mode("Color Cycle", 0x111, (1, 6), (1, 10), (0, 0), 0),
                mode("Wave", 0x111, (1, 6), (1, 10), (0, 0), 0),
                mode("Gradient", 0x131, (1, 6), (1, 10), (0, 0), 1),
                mode("Color Shift", 0x151, (1, 6), (1, 10), (1, 8), 2),
                mode("Dazzle", 0x151, (1, 6), (1, 10), (1, 8), 2),
            ],
        }
    }

    fn board() -> Device {
        Device {
            index: 1,
            name: "B850M".into(),
            device_type: 0,
            led_count: 108,
            zones: vec![],
            active_mode: 0,
            modes: vec![
                mode("Direct", 0x30, (0, 0), (0, 255), (0, 0), 1),
                mode("Static", 0x150, (0, 0), (0, 255), (1, 1), 2),
                mode("Breathing", 0x1d1, (9, 0), (0, 100), (1, 1), 2),
                mode("Flashing", 0x1d1, (9, 0), (0, 255), (1, 1), 2),
                mode("Color Cycle", 0x111, (9, 0), (0, 255), (0, 0), 0),
                mode("Double Flash", 0x1d1, (9, 0), (0, 255), (1, 1), 2),
                mode("Random", 0x110, (0, 0), (0, 255), (0, 0), 0),
                mode("Wave 1", 0x510, (0, 0), (0, 255), (0, 0), 0),
                mode("Wave 2", 0x510, (0, 0), (0, 255), (0, 0), 0),
                mode("Wave 3", 0x510, (0, 0), (0, 255), (0, 0), 0),
                mode("Wave 4", 0x510, (0, 0), (0, 255), (0, 0), 0),
            ],
        }
    }

    fn lit(base: [u8; 3]) -> Wanted {
        Wanted { lit: true, base }
    }

    fn settings(effect: &str) -> LightSettings {
        LightSettings {
            effect: effect.into(),
            brightness: 100,
            ..Default::default()
        }
    }

    #[test]
    fn every_effect_is_named_once_and_rainbow_is_the_colour_cycle() {
        let mut ids: Vec<_> = EFFECTS.iter().map(|e| e.id).collect();
        ids.sort_unstable();
        ids.dedup();
        assert_eq!(ids.len(), EFFECTS.len());
        assert_eq!(effect_by_id("rainbow").unwrap().id, "colour_cycle");
        assert!(effect_by_id("strobe").is_none());
        assert_eq!(legacy_effect_id("colour_cycle"), "rainbow");
        assert_eq!(legacy_effect_id("breathe"), "breathe");
        // Only the board's wave has styles; Gpu-only and Board-only effects are as listed.
        assert_eq!(effect_by_id("wave").unwrap().styles(), 4);
        assert_eq!(effect_by_id("still").unwrap().styles(), 0);
        assert!(!effect_by_id("random").unwrap().supports(Part::Gpu));
        assert!(!effect_by_id("dazzle").unwrap().supports(Part::Board));
    }

    #[test]
    fn hsv_and_rgb_convert_both_ways() {
        assert_eq!(hsv_to_rgb(0.0, 1.0, 1.0), [255, 0, 0]);
        assert_eq!(hsv_to_rgb(120.0, 1.0, 1.0), [0, 255, 0]);
        assert_eq!(hsv_to_rgb(240.0, 1.0, 0.5), [0, 0, 128]);
        assert_eq!(hsv_to_rgb(0.0, 0.0, 1.0), [255, 255, 255]);
        assert_eq!(hsv_to_rgb(360.0, 1.0, 1.0), [255, 0, 0], "hue wraps");
        assert_eq!(rgb_to_hsv([255, 0, 0]), (0, 100, 100));
        assert_eq!(rgb_to_hsv([0, 0, 255]), (240, 100, 100));
        assert_eq!(rgb_to_hsv([255, 255, 255]), (0, 0, 100));
        assert_eq!(rgb_to_hsv([0, 0, 0]), (0, 0, 0));
        for rgb in [[125, 211, 252], [10, 200, 30], [255, 128, 0]] {
            let (h, s, v) = rgb_to_hsv(rgb);
            let back = hsv_to_rgb(f32::from(h), f32::from(s) / 100.0, f32::from(v) / 100.0);
            for i in 0..3 {
                assert!(back[i].abs_diff(rgb[i]) <= 4, "{rgb:?} -> {back:?}");
            }
        }
    }

    #[test]
    fn speed_maps_onto_each_lights_range_even_when_it_counts_down() {
        assert_eq!(map_range(0, 1, 6), 1);
        assert_eq!(map_range(100, 1, 6), 6);
        assert_eq!(map_range(50, 1, 6), 4);
        assert_eq!(map_range(0, 9, 0), 9, "board: slowest is 9");
        assert_eq!(map_range(100, 9, 0), 0);
        assert_eq!(map_range(50, 0, 0), 0);
        assert_eq!(map_range(200, 0, 10), 10, "over 100 is clamped");
    }

    #[test]
    fn the_night_window_runs_past_midnight() {
        let (from, to) = (parse_hhmm("22:00").unwrap(), parse_hhmm("07:00").unwrap());
        for t in ["22:00", "23:59", "00:00", "06:59"] {
            assert!(in_night_window(from, to, parse_hhmm(t).unwrap()), "{t}");
        }
        for t in ["07:00", "12:00", "21:59"] {
            assert!(!in_night_window(from, to, parse_hhmm(t).unwrap()), "{t}");
        }
        // A window inside one day, and equal times (no window).
        let (f, t) = (parse_hhmm("01:30").unwrap(), parse_hhmm("05:15").unwrap());
        assert!(in_night_window(f, t, parse_hhmm("01:30").unwrap()));
        assert!(!in_night_window(f, t, parse_hhmm("05:15").unwrap()));
        assert!(!in_night_window(f, t, parse_hhmm("23:00").unwrap()));
        assert!(!in_night_window(100, 100, 100));
        assert_eq!(parse_hhmm("7:00"), None);
        assert_eq!(parse_hhmm("24:00"), None);
        assert_eq!(parse_hhmm("12:60"), None);
        assert_eq!(parse_hhmm("noon"), None);
    }

    #[test]
    fn the_wanted_state_follows_switches_night_and_sleep() {
        let mut s = LightSettings {
            hue: 0,
            saturation: 100,
            value: 100,
            ..Default::default()
        };
        let noon = 12 * 60;
        let late = 23 * 60;
        assert_eq!(wanted(&s, None, false, noon), lit([255, 0, 0]));
        assert!(!wanted(&s, None, true, noon).lit, "asleep means dark");
        s.off_while_asleep = false;
        assert!(wanted(&s, None, true, noon).lit, "unless told otherwise");
        s.off_at_night = true;
        assert!(!wanted(&s, None, false, late).lit);
        assert!(wanted(&s, None, false, noon).lit);
        s.night_from = "12:00".into();
        s.night_to = "13:00".into();
        assert!(!wanted(&s, None, false, noon).lit, "configurable window");
        assert!(wanted(&s, None, false, late).lit);
        s.night_from = "bad".into();
        assert!(
            wanted(&s, None, false, noon).lit,
            "a broken time never blacks out"
        );
        s.on = false;
        assert!(!wanted(&s, None, false, noon).lit);
        s.on = true;
        s.brightness = 0;
        assert!(!wanted(&s, None, false, noon).lit, "0 brightness is off");
        s.brightness = 70;
        s.match_game = true;
        assert_eq!(wanted(&s, Some([0, 0, 255]), false, noon).base, [0, 0, 255]);
        assert_eq!(wanted(&s, None, false, noon).base, [255, 0, 0]);
    }

    #[test]
    fn still_is_the_static_mode_on_both_with_the_colour_in_the_right_place() {
        let s = settings("still");
        let g = plan_device(&gpu(), &lit([255, 0, 0]), &s).unwrap();
        assert_eq!(g.mode.name, "Static");
        assert_eq!(g.leds, Some([255, 0, 0]), "Gpu takes colour per LED");
        assert_eq!(
            g.mode.brightness, 10,
            "full brightness: the mode's own maximum"
        );
        let b = plan_device(&board(), &lit([255, 0, 0]), &s).unwrap();
        assert_eq!(
            b.mode.name, "Direct",
            "board headers only obey the LED buffer"
        );
        assert_eq!(b.leds, Some([255, 0, 0]));
        assert_eq!(b.mode.brightness, 255);
    }

    #[test]
    fn effects_pick_each_parts_own_mode() {
        let names = |e: &str| {
            let s = settings(e);
            (
                plan_device(&gpu(), &lit([1, 2, 3]), &s).unwrap().mode.name,
                plan_device(&board(), &lit([1, 2, 3]), &s)
                    .unwrap()
                    .mode
                    .name,
            )
        };
        assert_eq!(names("breathe"), ("Pulse".into(), "Breathing".into()));
        assert_eq!(names("flash"), ("Flash".into(), "Flashing".into()));
        assert_eq!(
            names("double_flash"),
            ("Double Flash".into(), "Double Flash".into())
        );
        assert_eq!(
            names("colour_cycle"),
            ("Color Cycle".into(), "Color Cycle".into())
        );
        assert_eq!(
            names("rainbow"),
            ("Color Cycle".into(), "Color Cycle".into())
        );
        assert_eq!(names("wave"), ("Wave".into(), "Wave 1".into()));
    }

    #[test]
    fn wave_style_chooses_the_boards_wave() {
        for (style, name) in [
            (1, "Wave 1"),
            (2, "Wave 2"),
            (3, "Wave 3"),
            (4, "Wave 4"),
            (9, "Wave 4"),
        ] {
            let s = LightSettings {
                wave_style: style,
                ..settings("wave")
            };
            assert_eq!(
                plan_device(&board(), &lit([0; 3]), &s).unwrap().mode.name,
                name
            );
        }
    }

    #[test]
    fn a_part_without_the_effect_falls_back_and_says_so() {
        let s = settings("random");
        let g = plan_device(&gpu(), &lit([9, 9, 9]), &s).unwrap();
        assert_eq!((g.mode.name.as_str(), g.shows), ("Static", "still"));
        let b = plan_device(&board(), &lit([9, 9, 9]), &s).unwrap();
        assert_eq!((b.mode.name.as_str(), b.shows), ("Random", "random"));
        let s = settings("dazzle");
        let b = plan_device(&board(), &lit([9, 9, 9]), &s).unwrap();
        assert_eq!((b.mode.name.as_str(), b.shows), ("Direct", "still"));
        assert_eq!(
            effect_by_id("dazzle").unwrap().fallback(Part::Board),
            "still"
        );
        assert_eq!(
            effect_by_id("breathe").unwrap().fallback(Part::Board),
            "still"
        );
    }

    #[test]
    fn a_missing_mode_falls_back_to_direct_per_led() {
        let mut d = board();
        d.modes.retain(|m| m.name == "Direct");
        let p = plan_device(&d, &lit([5, 6, 7]), &settings("still")).unwrap();
        assert_eq!(p.mode.name, "Direct");
        assert_eq!(p.leds, Some([5, 6, 7]));
        d.modes.clear();
        assert!(plan_device(&d, &lit([5, 6, 7]), &settings("still")).is_none());
    }

    #[test]
    fn speed_brightness_and_dimming_follow_the_modes_own_ranges() {
        let s = LightSettings {
            speed: 100,
            brightness: 50,
            ..settings("breathe")
        };
        let g = plan_device(&gpu(), &lit([200, 100, 0]), &s).unwrap();
        assert_eq!(g.mode.speed, 6);
        // The card's Pulse has no brightness control (flags 0x121), so the colour is dimmed.
        assert_eq!(g.leds, Some([100, 50, 0]));
        let still = plan_device(
            &gpu(),
            &lit([200, 100, 0]),
            &LightSettings {
                brightness: 50,
                ..settings("still")
            },
        )
        .unwrap();
        assert_eq!(
            still.mode.brightness, 6,
            "Static has it: 1..10 at 50 percent"
        );
        assert_eq!(
            still.leds,
            Some([200, 100, 0]),
            "brightness is the mode's, not the colour's"
        );
        let b = plan_device(&board(), &lit([200, 100, 0]), &s).unwrap();
        assert_eq!(b.mode.speed, 0, "the board counts speed down");
        assert_eq!(b.mode.brightness, 50, "0..100 at 50 percent");
        // A mode without brightness control gets a dimmed colour instead.
        let mut d = board();
        for m in &mut d.modes {
            m.flags &= !crate::openrgb::FLAG_HAS_BRIGHTNESS;
        }
        d.modes.retain(|m| m.name != "Direct");
        let p = plan_device(&d, &lit([200, 100, 0]), &settings("still")).unwrap();
        assert_eq!(p.mode.colors, vec![[200, 100, 0]]);
        let s = LightSettings {
            brightness: 50,
            ..settings("still")
        };
        let p = plan_device(&d, &lit([200, 100, 0]), &s).unwrap();
        assert_eq!(p.mode.colors, vec![[100, 50, 0]]);
    }

    #[test]
    fn colour_shift_gets_three_colours_and_other_modes_one() {
        let s = settings("colour_shift");
        let g = plan_device(&gpu(), &lit([255, 0, 0]), &s).unwrap();
        assert_eq!(g.mode.colors, vec![[255, 0, 0], [0, 255, 0], [0, 0, 255]]);
        assert_eq!(palette([255, 0, 0], 1, 1).len(), 1);
        assert_eq!(palette([255, 0, 0], 0, 0).len(), 1);
        assert_eq!(palette([255, 0, 0], 5, 8).len(), 5);
    }

    #[test]
    fn off_and_disabled_parts_go_static_black() {
        let s = settings("breathe");
        let off = Wanted {
            lit: false,
            base: [1, 2, 3],
        };
        let g = plan_device(&gpu(), &off, &s).unwrap();
        assert_eq!((g.mode.name.as_str(), g.leds), ("Static", Some([0, 0, 0])));
        let b = plan_device(&board(), &off, &s).unwrap();
        assert_eq!(
            b.mode.name, "Direct",
            "off uses the LED buffer on the board"
        );
        assert_eq!(
            b.leds,
            Some([0, 0, 0]),
            "off paints the board's LEDs black too"
        );
        // One part switched off while the other follows the effect.
        let s = LightSettings {
            gpu_enabled: false,
            ..settings("breathe")
        };
        let g = plan_device(&gpu(), &lit([9, 9, 9]), &s).unwrap();
        assert_eq!((g.mode.name.as_str(), g.leds), ("Static", Some([0, 0, 0])));
        let b = plan_device(&board(), &lit([9, 9, 9]), &s).unwrap();
        assert_eq!(b.mode.name, "Breathing");
        assert_eq!(
            b.leds,
            Some([9, 9, 9]),
            "mode-colour effects also paint the LEDs"
        );
        // Planning twice gives the same plan, so an unchanged plan is not sent again.
        assert_eq!(
            plan_all(&[gpu(), board()], &lit([9, 9, 9]), &s),
            plan_all(&[gpu(), board()], &lit([9, 9, 9]), &s)
        );
    }
}
