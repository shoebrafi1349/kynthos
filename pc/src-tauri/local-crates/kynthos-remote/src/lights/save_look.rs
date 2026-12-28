//! Let-go hardware look mapping and save: when Kynthos lets go (app exit, PC sleep/shutdown, or
//! OpenRGB hand-back), writes the closest built-in mode per device with `update_mode` then
//! `save_mode` so lights keep running without Kynthos (or stay off when the master switch is off).

use super::engine_bridge::part_look_for;
use super::model::{Look, Part, parse_wave_style};
use super::zones::{ZonePart, discover_zones};
use crate::hw_effects::{map_range, palette, scale};
use crate::hw_settings::parse_hex;
use crate::openrgb::{COLORS_MODE_SPECIFIC, COLORS_PER_LED, Device, Mode, OpenRgb, RgbError};
use std::collections::HashSet;

const DIM_FALLBACK: [u8; 3] = [36, 48, 64];

/// Planned hardware save for one OpenRGB device.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SavePlan {
    pub device: u32,
    pub mode_index: u32,
    pub mode: Mode,
    pub leds: Option<[u8; 3]>,
}

fn find_mode_ci(device: &Device, name: &str) -> Option<usize> {
    device
        .modes
        .iter()
        .position(|m| m.name.eq_ignore_ascii_case(name))
}

fn candidate_mode_names<'a>(effect: &str, wave_style: Option<&'a str>) -> Vec<&'a str> {
    match effect {
        "still" => vec!["Static"],
        "breathe" => vec!["Breathing", "Pulse"],
        "flash" => vec!["Flashing", "Flash"],
        "double_flash" => vec!["Double Flash", "Flashing", "Flash"],
        "colour_cycle" | "rainbow" => vec!["Color Cycle", "Rainbow", "Spectrum"],
        "wave" => {
            let mut v = Vec::new();
            if let Some(ws) = wave_style {
                match parse_wave_style(ws) {
                    Some(1) => v.push("Wave 1"),
                    Some(2) => v.push("Wave 2"),
                    Some(3) => v.push("Wave 3"),
                    Some(4) => v.push("Wave 4"),
                    _ => {}
                }
            }
            v.extend(["Wave", "Wave 1", "Color Cycle", "Rainbow"]);
            v
        }
        "random" => vec!["Random", "Color Cycle", "Rainbow"],
        "gradient" => vec!["Gradient", "Static"],
        "colour_shift" => vec!["Color Shift", "Color Cycle", "Breathing", "Pulse", "Static"],
        "dazzle" => vec!["Dazzle", "Spectrum", "Color Cycle", "Rainbow", "Static"],
        _ => vec!["Static"],
    }
}

fn device_visible_parts<'a>(zone_parts: &[&ZonePart], parts: &'a [Part]) -> Vec<&'a Part> {
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for zp in zone_parts {
        if seen.insert(zp.part_id.as_str())
            && let Some(p) = parts
                .iter()
                .find(|part| part.id == zp.part_id && !part.hidden)
        {
            out.push(p);
        }
    }
    out
}

fn first_look_colors(look: &Look, visible_parts: &[&Part]) -> (bool, Vec<[u8; 3]>) {
    if !visible_parts.is_empty() {
        for p in visible_parts {
            if let Some(pl) = part_look_for(look, &p.id)
                && pl.on
            {
                let colors: Vec<[u8; 3]> = pl.colors.iter().filter_map(|c| parse_hex(c)).collect();
                return (true, colors);
            }
        }
        return (false, Vec::new());
    }

    if let Some(pl) = look.parts.values().find(|pl| pl.on) {
        let colors: Vec<[u8; 3]> = pl.colors.iter().filter_map(|c| parse_hex(c)).collect();
        return (true, colors);
    }
    (false, Vec::new())
}

fn tune_saved_mode(
    mode: &Mode,
    colors: &[[u8; 3]],
    brightness: u8,
    speed: u8,
    uses_speed: bool,
    force_off: bool,
) -> (Mode, Option<[u8; 3]>) {
    let mut m = mode.clone();
    if !force_off && uses_speed && m.has_speed() {
        m.speed = map_range(speed, m.speed_min, m.speed_max);
    }

    let primary = if force_off {
        [0, 0, 0]
    } else {
        colors.first().copied().unwrap_or(DIM_FALLBACK)
    };
    let effective_bright = if force_off { 100 } else { brightness.min(100) };

    let base_for_color = if m.has_brightness() {
        m.brightness = map_range(
            if force_off { 0 } else { effective_bright },
            m.brightness_min,
            m.brightness_max,
        );
        primary
    } else {
        scale(primary, u32::from(effective_bright))
    };

    let mut leds = None;
    match m.color_mode {
        COLORS_MODE_SPECIFIC => {
            if !force_off && colors.len() > 1 && m.colors_max > 1 {
                let mut list: Vec<[u8; 3]> = colors
                    .iter()
                    .take(m.colors_max as usize)
                    .map(|&c| {
                        if m.has_brightness() {
                            c
                        } else {
                            scale(c, u32::from(effective_bright))
                        }
                    })
                    .collect();
                while list.len() < (m.colors_min as usize) {
                    list.push(base_for_color);
                }
                m.colors = list;
            } else {
                m.colors = palette(base_for_color, m.colors_min, m.colors_max);
            }
        }
        COLORS_PER_LED => {
            leds = Some(base_for_color);
        }
        _ => {}
    }
    if m.name.eq_ignore_ascii_case("Direct") {
        leds = Some(base_for_color);
    }
    (m, leds)
}

/// Pure mapping from a resolved `Look` (and `master_on`) to the closest built-in hardware mode
/// for `device`, falling back to `Static` of the first colour or a dim colour when needed.
pub fn plan_save_device(
    device: &Device,
    look: Option<&Look>,
    master_on: bool,
    parts: &[Part],
    zone_parts: &[&ZonePart],
) -> Option<SavePlan> {
    if device.modes.is_empty() {
        return None;
    }

    let visible = device_visible_parts(zone_parts, parts);
    let active_look = if master_on {
        look.filter(|l| l.brightness > 0)
    } else {
        None
    };

    let (device_on, user_colors) = match active_look {
        Some(l) => first_look_colors(l, &visible),
        None => (false, Vec::new()),
    };

    if !device_on {
        let idx = find_mode_ci(device, "Static")
            .or_else(|| find_mode_ci(device, "Direct"))
            .unwrap_or(0);
        let (mode, leds) = tune_saved_mode(&device.modes[idx], &[], 0, 0, false, true);
        return Some(SavePlan {
            device: device.index,
            mode_index: idx as u32,
            mode,
            leds,
        });
    }

    let l = active_look?;
    let candidates = candidate_mode_names(&l.effect, l.wave_style.as_deref());
    let matched_idx = candidates
        .into_iter()
        .find_map(|name| {
            find_mode_ci(device, name)
                .filter(|&i| !device.modes[i].name.eq_ignore_ascii_case("Direct"))
        })
        .or_else(|| find_mode_ci(device, "Static"))
        .or_else(|| {
            device
                .modes
                .iter()
                .position(|m| !m.name.eq_ignore_ascii_case("Direct"))
        })
        .unwrap_or(0);

    let chosen = &device.modes[matched_idx];
    let uses_speed = !matches!(l.effect.as_str(), "still" | "random")
        && !chosen.name.eq_ignore_ascii_case("Static");
    let (mode, leds) = tune_saved_mode(
        chosen,
        &user_colors,
        l.brightness,
        l.speed,
        uses_speed,
        false,
    );

    Some(SavePlan {
        device: device.index,
        mode_index: matched_idx as u32,
        mode,
        leds,
    })
}

/// Plans saved hardware looks for all OpenRGB devices.
pub fn plan_save_all(
    devices: &[Device],
    look: Option<&Look>,
    master_on: bool,
    parts: &[Part],
    zone_parts: &[ZonePart],
) -> Vec<SavePlan> {
    devices
        .iter()
        .filter_map(|d| {
            let dz: Vec<&ZonePart> = zone_parts
                .iter()
                .filter(|zp| zp.device_index == d.index)
                .collect();
            plan_save_device(d, look, master_on, parts, &dz)
        })
        .collect()
}

/// Applies and persists (`update_mode` then `save_mode`) the let-go look for every connected device.
pub async fn save_look_to_devices(
    conn: &mut OpenRgb,
    look: Option<&Look>,
    master_on: bool,
    parts: &[Part],
) -> Result<(), RgbError> {
    let zones = discover_zones(&conn.devices);
    let plans = plan_save_all(&conn.devices, look, master_on, parts, &zones);
    for p in plans {
        conn.update_mode(p.device, p.mode_index, &p.mode).await?;
        if let Some(rgb) = p.leds {
            conn.set_device_color(p.device, rgb).await?;
        }
        conn.save_mode(p.device, p.mode_index, &p.mode).await?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::lights::model::{PartLook, still_look};
    use crate::openrgb::{
        COLORS_NONE, DEVICE_TYPE_GPU, DEVICE_TYPE_MOTHERBOARD, FLAG_HAS_BRIGHTNESS, FLAG_HAS_SPEED,
        Zone,
    };
    use std::collections::BTreeMap;

    fn mk_mode(name: &str, cm: u32, has_bright: bool, has_speed: bool) -> Mode {
        let mut flags = 0;
        if has_bright {
            flags |= FLAG_HAS_BRIGHTNESS;
        }
        if has_speed {
            flags |= FLAG_HAS_SPEED;
        }
        Mode {
            name: name.into(),
            flags,
            speed_min: 0,
            speed_max: 10,
            brightness_min: 0,
            brightness_max: 100,
            colors_min: if cm == COLORS_MODE_SPECIFIC { 1 } else { 0 },
            colors_max: if cm == COLORS_MODE_SPECIFIC { 4 } else { 0 },
            color_mode: cm,
            ..Default::default()
        }
    }

    fn gpu() -> Device {
        Device {
            index: 0,
            name: "GPU".into(),
            device_type: DEVICE_TYPE_GPU,
            led_count: 4,
            zones: vec![Zone {
                name: "GPU".into(),
                kind: 0,
                leds_min: 4,
                leds_max: 4,
                leds_count: 4,
            }],
            modes: vec![
                mk_mode("Direct", COLORS_PER_LED, true, false),
                mk_mode("Static", COLORS_PER_LED, true, false),
                mk_mode("Pulse", COLORS_PER_LED, false, true),
                mk_mode("Color Cycle", COLORS_NONE, true, true),
                mk_mode("Spectrum", COLORS_NONE, true, true),
            ],
            active_mode: 0,
        }
    }

    fn limited_device() -> Device {
        Device {
            index: 1,
            name: "Strip".into(),
            device_type: DEVICE_TYPE_MOTHERBOARD,
            led_count: 10,
            zones: vec![Zone {
                name: "Strip".into(),
                kind: 0,
                leds_min: 10,
                leds_max: 10,
                leds_count: 10,
            }],
            modes: vec![
                mk_mode("Direct", COLORS_PER_LED, true, false),
                mk_mode("Static", COLORS_MODE_SPECIFIC, true, false),
                mk_mode("Breathing", COLORS_MODE_SPECIFIC, true, true),
            ],
            active_mode: 0,
        }
    }

    #[test]
    fn master_off_saves_static_black() {
        let g = gpu();
        let look = still_look("#FF0000", 80);
        let plan = plan_save_device(&g, Some(&look), false, &[], &[]).unwrap();
        assert_eq!(plan.mode.name, "Static");
        assert_eq!(plan.leds, Some([0, 0, 0]));
        assert_eq!(plan.mode.brightness, 0);
    }

    #[test]
    fn effects_map_to_closest_built_in_modes_and_fall_back_cleanly() {
        let g = gpu();
        let b = limited_device();

        // Breathe maps to Pulse on GPU and Breathing on board.
        let mut br = still_look("#102030", 80);
        br.effect = "breathe".into();
        let pg = plan_save_device(&g, Some(&br), true, &[], &[]).unwrap();
        let pb = plan_save_device(&b, Some(&br), true, &[], &[]).unwrap();
        assert_eq!(pg.mode.name, "Pulse");
        assert_eq!(pb.mode.name, "Breathing");
        assert_eq!(pb.mode.colors[0], [0x10, 0x20, 0x30]);

        // Dazzle maps to Spectrum on GPU, falls back to Static of first colour on limited board.
        let mut dz_parts = BTreeMap::new();
        dz_parts.insert(
            "default".into(),
            PartLook {
                on: true,
                colors: vec!["#FF8800".into(), "#0088FF".into()],
            },
        );
        let dz = Look {
            effect: "dazzle".into(),
            brightness: 70,
            speed: 50,
            wave_style: None,
            parts: dz_parts,
        };
        assert_eq!(
            plan_save_device(&g, Some(&dz), true, &[], &[])
                .unwrap()
                .mode
                .name,
            "Spectrum"
        );
        let db = plan_save_device(&b, Some(&dz), true, &[], &[]).unwrap();
        assert_eq!(db.mode.name, "Static");
        assert_eq!(db.mode.colors[0], [0xFF, 0x88, 0x00]);

        // Colour cycle with no user colours on a device without Rainbow/Color Cycle falls back to Static dim colour.
        let mut cyc_parts = BTreeMap::new();
        cyc_parts.insert(
            "default".into(),
            PartLook {
                on: true,
                colors: vec![],
            },
        );
        let cyc = Look {
            effect: "colour_cycle".into(),
            brightness: 80,
            speed: 50,
            wave_style: None,
            parts: cyc_parts,
        };
        assert_eq!(
            plan_save_device(&g, Some(&cyc), true, &[], &[])
                .unwrap()
                .mode
                .name,
            "Color Cycle"
        );
        let cb = plan_save_device(&b, Some(&cyc), true, &[], &[]).unwrap();
        assert_eq!(cb.mode.name, "Static");
        assert_eq!(cb.mode.colors[0], DIM_FALLBACK);
    }
}
