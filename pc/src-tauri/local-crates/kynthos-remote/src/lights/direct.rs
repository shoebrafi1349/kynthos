//! Direct-mode driver: hardware-vs-direct decision, per-zone frame buffers, change detection,
//! per-device FPS caps, and next-wake timing.

use super::engine_bridge::part_look_for;
use super::model::{Look, Part, PartKind, parse_wave_style};
use super::render::{frame_interval, is_animated, render};
use super::zones::ZonePart;
use crate::hw_effects::{Wanted, effect_by_id, rgb_to_hsv};
use crate::hw_settings::{LightSettings, parse_hex, to_hex};
use crate::openrgb::{Device, OpenRgb, RgbError};
use std::collections::{HashMap, HashSet};
use std::time::{Duration, Instant};

/// Whether a device runs via its own built-in hardware mode or Kynthos's per-LED Direct renderer.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DeviceDriveMode {
    Hardware,
    Direct,
}

fn parse_colors(hexes: &[String]) -> Vec<[u8; 3]> {
    hexes.iter().filter_map(|h| parse_hex(h)).collect()
}

fn distinct_device_parts<'a>(device_zones: &[&ZonePart], parts: &'a [Part]) -> Vec<&'a Part> {
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for zp in device_zones {
        if seen.insert(zp.part_id.as_str())
            && let Some(p) = parts.iter().find(|part| part.id == zp.part_id)
        {
            out.push(p);
        }
    }
    out
}

/// Pure decision: uses Hardware mode only when Find-it is inactive and every visible part on
/// `device` agrees on `on` and `colors`, and the device has the matching built-in mode.
pub fn decide_device_mode(
    device: &Device,
    device_zones: &[&ZonePart],
    parts: &[Part],
    look: Option<&Look>,
    find_active: bool,
) -> DeviceDriveMode {
    if find_active {
        return DeviceDriveMode::Direct;
    }
    let Some(look) = look else {
        return DeviceDriveMode::Hardware;
    };
    if look.brightness == 0 {
        return DeviceDriveMode::Hardware;
    }

    let visible: Vec<&Part> = distinct_device_parts(device_zones, parts)
        .into_iter()
        .filter(|p| !p.hidden)
        .collect();
    if visible.is_empty() {
        return DeviceDriveMode::Hardware;
    }
    // Addressable headers (Gigabyte ARGB) ignore the board's built-in modes and only show the
    // per-LED buffer in Direct mode, so a visible header always means Direct.
    let header_visible = visible.iter().any(|p| p.kind == PartKind::Header);

    let mut any_on = false;
    let mut any_off = false;
    let mut common_colors: Option<Vec<[u8; 3]>> = None;

    for part in visible {
        let Some(pl) = part_look_for(look, &part.id) else {
            any_off = true;
            continue;
        };
        if !pl.on {
            any_off = true;
            continue;
        }
        any_on = true;
        let parsed = parse_colors(&pl.colors);
        match &common_colors {
            None => common_colors = Some(parsed),
            Some(first) if *first == parsed => {}
            Some(_) => return DeviceDriveMode::Direct,
        }
    }

    if !any_on {
        return DeviceDriveMode::Hardware;
    }
    if any_off || header_visible {
        return DeviceDriveMode::Direct;
    }

    let Some(eff) = effect_by_id(&look.effect) else {
        return DeviceDriveMode::Direct;
    };
    let hw_part = crate::hw_effects::Part::of_device(device);
    if !eff.supports(hw_part) {
        return DeviceDriveMode::Direct;
    }
    if eff.uses_colour && common_colors.as_ref().is_some_and(|c| c.len() > 1) {
        return DeviceDriveMode::Direct;
    }

    let style_idx = look
        .wave_style
        .as_deref()
        .and_then(parse_wave_style)
        .unwrap_or(1)
        .clamp(1, 4) as usize
        - 1;
    let names = eff.mode_names(hw_part);
    let Some(wanted_mode) = names.get(style_idx).or_else(|| names.first()) else {
        return DeviceDriveMode::Direct;
    };

    let has_mode = device
        .modes
        .iter()
        .any(|m| m.name.eq_ignore_ascii_case(wanted_mode));
    if has_mode {
        DeviceDriveMode::Hardware
    } else {
        DeviceDriveMode::Direct
    }
}

/// Builds per-device `Wanted` and `LightSettings` for `hw_effects::plan_device` when a device
/// runs in `DeviceDriveMode::Hardware`.
pub fn hardware_device_params(
    device_zones: &[&ZonePart],
    parts: &[Part],
    look: Option<&Look>,
    master_on: bool,
    base: &LightSettings,
) -> (Wanted, LightSettings) {
    let off = || {
        (
            Wanted {
                lit: false,
                base: [0, 0, 0],
            },
            LightSettings {
                on: false,
                gpu_enabled: false,
                board_enabled: false,
                match_game: false,
                off_at_night: false,
                ..base.clone()
            },
        )
    };

    if !master_on {
        return off();
    }
    let Some(look) = look else {
        return off();
    };
    if look.brightness == 0 {
        return off();
    }

    let visible: Vec<&Part> = distinct_device_parts(device_zones, parts)
        .into_iter()
        .filter(|p| !p.hidden)
        .collect();
    let active_color = if visible.is_empty() {
        None
    } else {
        visible.iter().find_map(|p| {
            part_look_for(look, &p.id).filter(|pl| pl.on).map(|pl| {
                pl.colors
                    .first()
                    .and_then(|c| parse_hex(c))
                    .or_else(|| parse_hex(&base.color))
                    .unwrap_or([0x3B, 0x82, 0xF6])
            })
        })
    };

    let Some(rgb) = active_color else {
        return off();
    };

    let (hue, saturation, value) = rgb_to_hsv(rgb);
    let wave_style = look
        .wave_style
        .as_deref()
        .and_then(parse_wave_style)
        .unwrap_or(1);
    let ls = LightSettings {
        on: true,
        color: to_hex(rgb),
        effect: look.effect.clone(),
        hue,
        saturation,
        value,
        brightness: look.brightness.min(100),
        speed: look.speed.min(100),
        wave_style,
        gpu_enabled: true,
        board_enabled: true,
        match_game: false,
        off_at_night: false,
        night_from: base.night_from.clone(),
        night_to: base.night_to.clone(),
        off_while_asleep: base.off_while_asleep,
    };
    (
        Wanted {
            lit: true,
            base: rgb,
        },
        ls,
    )
}

fn render_zone_frame_with_len(
    zp: &ZonePart,
    led_count: usize,
    parts: &[Part],
    look: Option<&Look>,
    find_part: Option<&(String, bool)>,
    t: f64,
    seed: u64,
) -> Vec<[u8; 3]> {
    if led_count == 0 {
        return Vec::new();
    }
    if let Some((target_id, lit)) = find_part {
        let rgb = if zp.part_id == *target_id && *lit {
            [255, 255, 255]
        } else {
            [0, 0, 0]
        };
        return vec![rgb; led_count];
    }
    if parts.iter().any(|p| p.id == zp.part_id && p.hidden) {
        return vec![[0, 0, 0]; led_count];
    }
    let Some(look) = look else {
        return vec![[0, 0, 0]; led_count];
    };
    if look.brightness == 0 {
        return vec![[0, 0, 0]; led_count];
    }
    let Some(pl) = part_look_for(look, &zp.part_id) else {
        return vec![[0, 0, 0]; led_count];
    };
    if !pl.on {
        return vec![[0, 0, 0]; led_count];
    }
    let colors = parse_colors(&pl.colors);
    render(
        &look.effect,
        &colors,
        look.speed,
        look.brightness,
        look.wave_style.as_deref(),
        led_count,
        t,
        seed,
    )
}

/// Renders one zone's LED frame in Direct mode, applying Find-it and hidden-part rules.
pub fn render_zone_frame(
    zp: &ZonePart,
    parts: &[Part],
    look: Option<&Look>,
    find_part: Option<&(String, bool)>,
    t: f64,
    seed: u64,
) -> Vec<[u8; 3]> {
    render_zone_frame_with_len(zp, zp.led_count, parts, look, find_part, t, seed)
}

/// True when a device exposes multiple 1-LED zones (such as the Gigabyte Radeon RX 9070 GRE),
/// which should be laid out as one virtual strip so multi-colour looks spread across its zones.
pub fn is_single_led_zones_strip(device_zones: &[&ZonePart]) -> bool {
    device_zones.len() > 1 && device_zones.iter().all(|zp| zp.led_count == 1)
}

fn is_full_single_led_strip(device: &Device, device_zones: &[&ZonePart]) -> bool {
    is_single_led_zones_strip(device_zones)
        && device.led_count == device_zones.len()
        && device_zones
            .iter()
            .enumerate()
            .all(|(pos, zp)| zp.led_offset == pos && zp.led_count == 1)
}

/// Computes zone frames and returns only `(zone_index, colors)` for zones whose frame changed.
#[allow(clippy::too_many_arguments)]
pub fn collect_changed_zones(
    device_zones: &[&ZonePart],
    parts: &[Part],
    look: Option<&Look>,
    find_part: Option<&(String, bool)>,
    t: f64,
    seed: u64,
    last_frames: &HashMap<(u32, u32), Vec<[u8; 3]>>,
) -> Vec<(u32, Vec<[u8; 3]>)> {
    let mut changed = Vec::new();
    if is_single_led_zones_strip(device_zones) {
        let strip_len = device_zones.len();
        let mut strip_cache: HashMap<&str, Vec<[u8; 3]>> = HashMap::new();
        for (pos, zp) in device_zones.iter().enumerate() {
            let strip = strip_cache.entry(zp.part_id.as_str()).or_insert_with(|| {
                render_zone_frame_with_len(zp, strip_len, parts, look, find_part, t, seed)
            });
            let frame = strip
                .get(pos)
                .copied()
                .map(|rgb| vec![rgb])
                .unwrap_or_default();
            if last_frames.get(&(zp.device_index, zp.zone_index)) != Some(&frame) {
                changed.push((zp.zone_index, frame));
            }
        }
        return changed;
    }
    for zp in device_zones {
        let frame = render_zone_frame(zp, parts, look, find_part, t, seed);
        if last_frames.get(&(zp.device_index, zp.zone_index)) != Some(&frame) {
            changed.push((zp.zone_index, frame));
        }
    }
    changed
}

/// Pure timing helper returning how long the engine loop should sleep before the next tick.
pub fn next_wake_delay(
    has_conn: bool,
    gpu_animated: bool,
    board_animated: bool,
    last_gpu_tick: Option<Instant>,
    last_board_tick: Option<Instant>,
    now: Instant,
    idle_step: Duration,
) -> Duration {
    if !has_conn || (!gpu_animated && !board_animated) {
        return idle_step;
    }
    let mut best = idle_step;
    if gpu_animated {
        let interval = frame_interval(true);
        let rem = match last_gpu_tick {
            Some(prev) => interval.saturating_sub(now.saturating_duration_since(prev)),
            None => Duration::ZERO,
        };
        best = best.min(rem);
    }
    if board_animated {
        let interval = frame_interval(false);
        let rem = match last_board_tick {
            Some(prev) => interval.saturating_sub(now.saturating_duration_since(prev)),
            None => Duration::ZERO,
        };
        best = best.min(rem);
    }
    best
}

fn device_has_animated_direct_part(
    device_zones: &[&ZonePart],
    parts: &[Part],
    look: Option<&Look>,
    find_part: Option<&(String, bool)>,
) -> bool {
    if find_part.is_some() {
        return false;
    }
    let Some(look) = look else {
        return false;
    };
    if look.brightness == 0 || !is_animated(&look.effect) {
        return false;
    }
    distinct_device_parts(device_zones, parts)
        .into_iter()
        .filter(|p| !p.hidden)
        .any(|p| part_look_for(look, &p.id).is_some_and(|pl| pl.on))
}

/// Manages Direct-mode state, per-zone frame buffers, and FPS caps across engine passes.
pub struct DirectDriver {
    direct_devices: HashSet<u32>,
    last_frames: HashMap<(u32, u32), Vec<[u8; 3]>>,
    last_device_tick: HashMap<u32, Instant>,
    last_gpu_tick: Option<Instant>,
    last_board_tick: Option<Instant>,
    anim_epoch: Instant,
    anim_key: Option<String>,
    seed: u64,
}

impl Default for DirectDriver {
    fn default() -> Self {
        Self::new()
    }
}

impl DirectDriver {
    pub fn new() -> Self {
        Self {
            direct_devices: HashSet::new(),
            last_frames: HashMap::new(),
            last_device_tick: HashMap::new(),
            last_gpu_tick: None,
            last_board_tick: None,
            anim_epoch: Instant::now(),
            anim_key: None,
            seed: 0x5A17_9E37_79B9_7F4A,
        }
    }

    pub fn reset(&mut self) {
        self.direct_devices.clear();
        self.last_frames.clear();
        self.last_device_tick.clear();
        self.last_gpu_tick = None;
        self.last_board_tick = None;
    }

    pub fn clear_device(&mut self, device_index: u32) {
        self.direct_devices.remove(&device_index);
        self.last_frames.retain(|&(d, _), _| d != device_index);
        self.last_device_tick.remove(&device_index);
    }

    /// Updates the animation start time when the look's effect, speed, or wave style changes.
    pub fn sync_epoch(&mut self, look: Option<&Look>, find_active: bool, now: Instant) {
        let key = if find_active {
            Some("__find__".to_string())
        } else {
            look.map(|l| {
                format!(
                    "{}:{}:{:?}",
                    l.effect,
                    l.speed,
                    l.wave_style.as_deref().unwrap_or("")
                )
            })
        };
        if self.anim_key != key {
            self.anim_key = key;
            self.anim_epoch = now;
        }
    }

    /// Drives one device in Direct mode. Returns `Ok((animated, wrote_to_openrgb))`.
    #[allow(clippy::too_many_arguments)]
    pub async fn drive_device_checked(
        &mut self,
        conn: &mut OpenRgb,
        device: &Device,
        device_zones: &[&ZonePart],
        parts: &[Part],
        look: Option<&Look>,
        find_part: Option<&(String, bool)>,
        now: Instant,
    ) -> Result<(bool, bool), RgbError> {
        let animated = device_has_animated_direct_part(device_zones, parts, look, find_part);
        let is_gpu = device.device_type == crate::openrgb::DEVICE_TYPE_GPU;
        let first_entry = !self.direct_devices.contains(&device.index);
        let missing_frame = device_zones.iter().any(|zp| {
            !self
                .last_frames
                .contains_key(&(zp.device_index, zp.zone_index))
        });

        let due = if first_entry || missing_frame || !animated {
            true
        } else {
            match self.last_device_tick.get(&device.index) {
                Some(&prev) => now.saturating_duration_since(prev) >= frame_interval(is_gpu),
                None => true,
            }
        };

        if !due {
            return Ok((animated, false));
        }

        let mut wrote = false;
        if first_entry {
            conn.set_device_direct_mode_for(device).await?;
            self.direct_devices.insert(device.index);
            wrote = true;
        }

        let t = now.saturating_duration_since(self.anim_epoch).as_secs_f64();
        let changed = collect_changed_zones(
            device_zones,
            parts,
            look,
            find_part,
            t,
            self.seed,
            &self.last_frames,
        );

        if device.zones.is_empty() {
            if let Some((_, frame)) = changed.first() {
                conn.update_leds(device.index, frame).await?;
                wrote = true;
            }
        } else if is_full_single_led_strip(device, device_zones) {
            if !changed.is_empty() {
                let full_frame: Vec<[u8; 3]> = device_zones
                    .iter()
                    .filter_map(|zp| {
                        changed
                            .iter()
                            .find(|(zi, _)| *zi == zp.zone_index)
                            .map(|(_, f)| f)
                            .or_else(|| self.last_frames.get(&(device.index, zp.zone_index)))
                            .and_then(|f| f.first().copied())
                    })
                    .collect();
                if full_frame.len() == device.led_count {
                    conn.update_leds(device.index, &full_frame).await?;
                    wrote = true;
                } else {
                    for (zone_idx, frame) in &changed {
                        conn.update_zone_leds(device.index, *zone_idx, frame)
                            .await?;
                        wrote = true;
                    }
                }
            }
        } else {
            for (zone_idx, frame) in &changed {
                conn.update_zone_leds(device.index, *zone_idx, frame)
                    .await?;
                wrote = true;
            }
        }

        for (zone_idx, frame) in changed {
            self.last_frames.insert((device.index, zone_idx), frame);
        }
        self.last_device_tick.insert(device.index, now);
        if animated {
            if is_gpu {
                self.last_gpu_tick = Some(now);
            } else {
                self.last_board_tick = Some(now);
            }
        }

        Ok((animated, wrote))
    }

    /// Drives one device in Direct mode. Returns `Ok(true)` if the device is actively animated in
    /// Direct mode (needs ongoing frame ticks), `Ok(false)` if static/off.
    #[allow(clippy::too_many_arguments)]
    pub async fn drive_device(
        &mut self,
        conn: &mut OpenRgb,
        device: &Device,
        device_zones: &[&ZonePart],
        parts: &[Part],
        look: Option<&Look>,
        find_part: Option<&(String, bool)>,
        now: Instant,
    ) -> Result<bool, RgbError> {
        self.drive_device_checked(conn, device, device_zones, parts, look, find_part, now)
            .await
            .map(|(animated, _)| animated)
    }

    pub fn next_wake(
        &self,
        has_conn: bool,
        gpu_animated: bool,
        board_animated: bool,
        now: Instant,
        idle_step: Duration,
    ) -> Duration {
        next_wake_delay(
            has_conn,
            gpu_animated,
            board_animated,
            self.last_gpu_tick,
            self.last_board_tick,
            now,
            idle_step,
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::lights::model::{PartKind, PartLook};
    use crate::openrgb::{DEVICE_TYPE_GPU, DEVICE_TYPE_MOTHERBOARD, ZONE_LINEAR, Zone};
    use std::collections::BTreeMap;

    fn mk_mode(name: &str) -> crate::openrgb::Mode {
        crate::openrgb::Mode {
            name: name.into(),
            ..Default::default()
        }
    }

    fn mk_board() -> Device {
        Device {
            index: 1,
            name: "Board".into(),
            device_type: DEVICE_TYPE_MOTHERBOARD,
            led_count: 74,
            zones: vec![
                Zone {
                    name: "Onboard".into(),
                    kind: 0,
                    leds_min: 2,
                    leds_max: 2,
                    leds_count: 2,
                },
                Zone {
                    name: "ARGB_V2_1".into(),
                    kind: ZONE_LINEAR,
                    leds_min: 0,
                    leds_max: 256,
                    leds_count: 36,
                },
                Zone {
                    name: "ARGB_V2_2".into(),
                    kind: ZONE_LINEAR,
                    leds_min: 0,
                    leds_max: 256,
                    leds_count: 36,
                },
            ],
            modes: vec![
                mk_mode("Direct"),
                mk_mode("Static"),
                mk_mode("Breathing"),
                mk_mode("Wave 1"),
            ],
            active_mode: 1,
        }
    }

    fn board_parts_and_zones() -> (Vec<Part>, Vec<ZonePart>) {
        let board = mk_board();
        let zps = crate::lights::zones::discover_zones(&[board]);
        let parts = crate::lights::parts::discover_parts_from_openrgb(
            &[mk_board()],
            &BTreeMap::new(),
            &BTreeMap::new(),
        );
        (parts, zps)
    }

    #[test]
    fn hardware_vs_direct_decision_handles_uniform_split_hidden_multicolor_and_find() {
        let board = mk_board();
        let (mut parts, zps) = board_parts_and_zones();
        let refs: Vec<&ZonePart> = zps.iter().collect();

        // 1. A board with visible ARGB headers is always Direct, even for a uniform colour or a
        //    built-in effect (flash), because the headers ignore the built-in modes.
        let uniform = crate::lights::model::still_look("#3B82F6", 80);
        assert_eq!(
            decide_device_mode(&board, &refs, &parts, Some(&uniform), false),
            DeviceDriveMode::Direct
        );
        let flash = Look {
            effect: "flash".into(),
            ..uniform.clone()
        };
        assert_eq!(
            decide_device_mode(&board, &refs, &parts, Some(&flash), false),
            DeviceDriveMode::Direct
        );

        // 2. Find-it active -> Direct.
        assert_eq!(
            decide_device_mode(&board, &refs, &parts, Some(&uniform), true),
            DeviceDriveMode::Direct
        );

        // 3. Different colors across visible headers -> Direct.
        let mut split_map = BTreeMap::new();
        split_map.insert(
            parts[0].id.clone(),
            PartLook {
                on: true,
                colors: vec!["#3B82F6".into()],
            },
        );
        split_map.insert(
            parts[1].id.clone(),
            PartLook {
                on: true,
                colors: vec!["#FF0000".into()],
            },
        );
        split_map.insert(
            parts[2].id.clone(),
            PartLook {
                on: true,
                colors: vec!["#3B82F6".into()],
            },
        );
        let split_look = Look {
            effect: "still".into(),
            brightness: 80,
            speed: 50,
            wave_style: None,
            parts: split_map.clone(),
        };
        assert_eq!(
            decide_device_mode(&board, &refs, &parts, Some(&split_look), false),
            DeviceDriveMode::Direct
        );

        // 4. With every header hidden only the onboard LEDs are left, and they can use the
        //    built-in modes (a hidden part with another colour does not block Hardware).
        parts[1].hidden = true;
        parts[2].hidden = true;
        assert_eq!(
            decide_device_mode(&board, &refs, &parts, Some(&split_look), false),
            DeviceDriveMode::Hardware
        );
        parts[1].hidden = false;
        parts[2].hidden = false;

        // 5. Mixed on/off among visible parts -> Direct.
        let mut mixed_map = split_map.clone();
        mixed_map.get_mut(&parts[1].id).unwrap().on = false;
        mixed_map.get_mut(&parts[1].id).unwrap().colors = vec!["#3B82F6".into()];
        let mixed_look = Look {
            parts: mixed_map,
            ..split_look.clone()
        };
        assert_eq!(
            decide_device_mode(&board, &refs, &parts, Some(&mixed_look), false),
            DeviceDriveMode::Direct
        );

        // 6. Multi-color gradient (or unsupported effect) -> Direct.
        let mut grad_map = BTreeMap::new();
        grad_map.insert(
            "default".into(),
            PartLook {
                on: true,
                colors: vec!["#FF6B35".into(), "#F7C59F".into()],
            },
        );
        let grad_look = Look {
            effect: "gradient".into(),
            brightness: 80,
            speed: 40,
            wave_style: None,
            parts: grad_map,
        };
        assert_eq!(
            decide_device_mode(&board, &refs, &parts, Some(&grad_look), false),
            DeviceDriveMode::Direct
        );

        // 7. Two-color breathe -> Direct (hardware only takes 1 color).
        let mut b2 = BTreeMap::new();
        b2.insert(
            "default".into(),
            PartLook {
                on: true,
                colors: vec!["#FF0000".into(), "#0000FF".into()],
            },
        );
        let breathe2 = Look {
            effect: "breathe".into(),
            brightness: 80,
            speed: 50,
            wave_style: None,
            parts: b2,
        };
        assert_eq!(
            decide_device_mode(&board, &refs, &parts, Some(&breathe2), false),
            DeviceDriveMode::Direct
        );
    }

    #[test]
    fn frame_change_detection_skips_unchanged_zones_and_handles_find_and_hidden() {
        let (mut parts, zps) = board_parts_and_zones();
        parts[0].hidden = true; // Onboard hidden -> stays black
        let refs: Vec<&ZonePart> = zps.iter().collect();

        let mut map = BTreeMap::new();
        map.insert(
            parts[1].id.clone(),
            PartLook {
                on: true,
                colors: vec!["#FF0000".into()],
            },
        );
        map.insert(
            parts[2].id.clone(),
            PartLook {
                on: false,
                colors: vec!["#00FF00".into()],
            },
        );
        let look = Look {
            effect: "still".into(),
            brightness: 100,
            speed: 50,
            wave_style: None,
            parts: map,
        };

        let mut cache = HashMap::new();
        let first = collect_changed_zones(&refs, &parts, Some(&look), None, 0.0, 0, &cache);
        assert_eq!(first.len(), 3);
        assert_eq!(first[0].1, vec![[0, 0, 0]; 2]); // hidden
        assert_eq!(first[1].1, vec![[255, 0, 0]; 36]); // header 1 on
        assert_eq!(first[2].1, vec![[0, 0, 0]; 36]); // header 2 off

        for (zi, f) in first {
            cache.insert((1, zi), f);
        }
        // Second call with identical state sends nothing.
        let second = collect_changed_zones(&refs, &parts, Some(&look), None, 1.0, 0, &cache);
        assert!(second.is_empty());

        // Find-it lights only target part white while lit, others black.
        let find = collect_changed_zones(
            &refs,
            &parts,
            Some(&look),
            Some(&(parts[2].id.clone(), true)),
            0.0,
            0,
            &cache,
        );
        assert_eq!(find.len(), 2); // zone 0 was already black, zones 1 and 2 changed
        assert_eq!(find[0], (1, vec![[0, 0, 0]; 36]));
        assert_eq!(find[1], (2, vec![[255, 255, 255]; 36]));
    }

    #[test]
    fn next_wake_delay_respects_fps_caps_and_sleeps_when_idle() {
        let now = Instant::now();
        let idle = Duration::from_secs(5);
        assert_eq!(
            next_wake_delay(false, true, true, None, None, now, idle),
            idle
        );
        assert_eq!(
            next_wake_delay(true, false, false, None, None, now, idle),
            idle
        );
        // GPU only -> 100 ms cap
        assert_eq!(
            next_wake_delay(
                true,
                true,
                false,
                Some(now - Duration::from_millis(20)),
                None,
                now,
                idle
            ),
            Duration::from_millis(80)
        );
        // Board -> 33 ms cap wins over GPU 100 ms
        assert_eq!(
            next_wake_delay(
                true,
                true,
                true,
                Some(now - Duration::from_millis(10)),
                Some(now - Duration::from_millis(10)),
                now,
                idle
            ),
            Duration::from_millis(23)
        );
        // Slow write/sync measured post-I/O never stacks another full interval.
        assert_eq!(
            next_wake_delay(
                true,
                false,
                true,
                None,
                Some(now - Duration::from_millis(45)),
                now,
                idle
            ),
            Duration::ZERO
        );
        let _ = (DEVICE_TYPE_GPU, PartKind::Gpu);
    }

    fn mk_rx9070_gpu() -> Device {
        let mut static_mode = mk_mode("Static");
        static_mode.value = 1;
        static_mode.flags = crate::openrgb::FLAG_HAS_BRIGHTNESS;
        static_mode.brightness_min = 1;
        static_mode.brightness_max = 10;
        static_mode.brightness = 10;
        static_mode.color_mode = crate::openrgb::COLORS_PER_LED;

        let mut direct_mode = mk_mode("Direct");
        direct_mode.value = 1;
        direct_mode.flags = crate::openrgb::FLAG_HAS_BRIGHTNESS;
        direct_mode.brightness_min = 1;
        direct_mode.brightness_max = 10;
        direct_mode.brightness = 10;
        direct_mode.color_mode = crate::openrgb::COLORS_PER_LED;

        Device {
            index: 0,
            name: "Gigabyte Radeon RX 9070 GRE GAMING OC 12G".into(),
            device_type: DEVICE_TYPE_GPU,
            led_count: 4,
            zones: ["Right fan", "Left fan", "Center fan", "Side"]
                .into_iter()
                .map(|name| Zone {
                    name: name.into(),
                    kind: 0,
                    leds_min: 1,
                    leds_max: 1,
                    leds_count: 1,
                })
                .collect(),
            modes: vec![
                static_mode,
                direct_mode,
                mk_mode("Pulse"),
                mk_mode("Flash"),
                mk_mode("Double Flash"),
                mk_mode("Color Cycle"),
                mk_mode("Wave"),
                mk_mode("Gradient"),
                mk_mode("Color Shift"),
                mk_mode("Dazzle"),
            ],
            active_mode: 0,
        }
    }

    fn gpu_parts_and_zones(gpu: &Device) -> (Vec<Part>, Vec<ZonePart>) {
        let zps = crate::lights::zones::discover_zones(std::slice::from_ref(gpu));
        let parts = crate::lights::parts::discover_parts_from_openrgb(
            std::slice::from_ref(gpu),
            &BTreeMap::new(),
            &BTreeMap::new(),
        );
        (parts, zps)
    }

    #[test]
    fn single_led_zone_gpu_uses_hardware_for_single_color_and_direct_for_multicolor() {
        let gpu = mk_rx9070_gpu();
        let (parts, zps) = gpu_parts_and_zones(&gpu);
        let refs: Vec<&ZonePart> = zps.iter().collect();
        assert!(is_single_led_zones_strip(&refs));

        // Single-colour Still and Breathe stay on the GPU's built-in Static / Pulse modes.
        let one_still = crate::lights::model::still_look("#FF0000", 100);
        assert_eq!(
            decide_device_mode(&gpu, &refs, &parts, Some(&one_still), false),
            DeviceDriveMode::Hardware
        );
        let one_breathe = Look {
            effect: "breathe".into(),
            ..one_still.clone()
        };
        assert_eq!(
            decide_device_mode(&gpu, &refs, &parts, Some(&one_breathe), false),
            DeviceDriveMode::Hardware
        );

        // Multi-colour looks (Still, Breathe, Flash, Gradient, Dazzle) must use Direct mode.
        let mut multi_map = BTreeMap::new();
        multi_map.insert(
            parts[0].id.clone(),
            PartLook {
                on: true,
                colors: vec!["#FF0000".into(), "#00FF00".into()],
            },
        );
        for effect in [
            "still",
            "breathe",
            "flash",
            "double_flash",
            "gradient",
            "dazzle",
        ] {
            let look = Look {
                effect: effect.into(),
                brightness: 100,
                speed: 50,
                wave_style: None,
                parts: multi_map.clone(),
            };
            assert_eq!(
                decide_device_mode(&gpu, &refs, &parts, Some(&look), false),
                DeviceDriveMode::Direct,
                "{effect} with 2 colours must use Direct"
            );
        }
    }

    #[test]
    fn single_led_zone_gpu_spreads_multicolor_looks_across_all_four_zones() {
        let gpu = mk_rx9070_gpu();
        let (parts, zps) = gpu_parts_and_zones(&gpu);
        let refs: Vec<&ZonePart> = zps.iter().collect();
        let mut cache = HashMap::new();

        // Still with 2 colours alternates across the 4 zones: R, G, R, G.
        let mut two_map = BTreeMap::new();
        two_map.insert(
            parts[0].id.clone(),
            PartLook {
                on: true,
                colors: vec!["#FF0000".into(), "#00FF00".into()],
            },
        );
        let still2 = Look {
            effect: "still".into(),
            brightness: 100,
            speed: 50,
            wave_style: None,
            parts: two_map.clone(),
        };
        assert_eq!(
            collect_changed_zones(&refs, &parts, Some(&still2), None, 0.0, 0, &cache),
            vec![
                (0, vec![[255, 0, 0]]),
                (1, vec![[0, 255, 0]]),
                (2, vec![[255, 0, 0]]),
                (3, vec![[0, 255, 0]]),
            ]
        );

        // Still with 3 colours alternates across the 4 zones: R, G, B, R.
        let mut three_map = BTreeMap::new();
        three_map.insert(
            parts[0].id.clone(),
            PartLook {
                on: true,
                colors: vec!["#FF0000".into(), "#00FF00".into(), "#0000FF".into()],
            },
        );
        let still3 = Look {
            effect: "still".into(),
            brightness: 100,
            speed: 50,
            wave_style: None,
            parts: three_map.clone(),
        };
        assert_eq!(
            collect_changed_zones(&refs, &parts, Some(&still3), None, 0.0, 0, &cache),
            vec![
                (0, vec![[255, 0, 0]]),
                (1, vec![[0, 255, 0]]),
                (2, vec![[0, 0, 255]]),
                (3, vec![[255, 0, 0]]),
            ]
        );

        // Breathe (t=0, peak) and Flash (on-phase) use bands across the 4 zones: R, R, G, G.
        let breathe2 = Look {
            effect: "breathe".into(),
            ..still2.clone()
        };
        assert!(device_has_animated_direct_part(
            &refs,
            &parts,
            Some(&breathe2),
            None
        ));
        let breathe_peak =
            collect_changed_zones(&refs, &parts, Some(&breathe2), None, 0.0, 0, &cache);
        assert_eq!(
            breathe_peak,
            vec![
                (0, vec![[255, 0, 0]]),
                (1, vec![[255, 0, 0]]),
                (2, vec![[0, 255, 0]]),
                (3, vec![[0, 255, 0]]),
            ]
        );

        // Switching from Breathe (mid-dip) back to Still updates changed zones immediately and
        // marks the device non-animated.
        let breathe_mid =
            collect_changed_zones(&refs, &parts, Some(&breathe2), None, 0.5, 0, &cache);
        for (zi, f) in breathe_mid {
            cache.insert((0, zi), f);
        }
        assert!(!device_has_animated_direct_part(
            &refs,
            &parts,
            Some(&still2),
            None
        ));
        let switched = collect_changed_zones(&refs, &parts, Some(&still2), None, 0.5, 0, &cache);
        assert_eq!(
            switched,
            vec![
                (0, vec![[255, 0, 0]]),
                (1, vec![[0, 255, 0]]),
                (2, vec![[255, 0, 0]]),
                (3, vec![[0, 255, 0]]),
            ]
        );

        // Gradient spreads across all 4 zones rather than repeating zone 0.
        let grad2 = Look {
            effect: "gradient".into(),
            ..still2
        };
        let grad_zones =
            collect_changed_zones(&refs, &parts, Some(&grad2), None, 0.0, 0, &HashMap::new());
        assert_eq!(grad_zones[0], (0, vec![[255, 0, 0]]));
        assert_eq!(grad_zones[3], (3, vec![[0, 255, 0]]));
        assert_ne!(grad_zones[1].1, grad_zones[0].1);
        assert_ne!(grad_zones[2].1, grad_zones[3].1);
    }

    fn encode_test_device_v5(device: &Device) -> Vec<u8> {
        fn push_str(b: &mut Vec<u8>, s: &str) {
            b.extend_from_slice(&((s.len() + 1) as u16).to_le_bytes());
            b.extend_from_slice(s.as_bytes());
            b.push(0);
        }

        let mut b = vec![0u8; 4];
        b.extend_from_slice(&device.device_type.to_le_bytes());
        push_str(&mut b, &device.name);
        push_str(&mut b, "Gigabyte");
        for s in ["GPU", "1.0", "serial", "PCI"] {
            push_str(&mut b, s);
        }
        b.extend_from_slice(&(device.modes.len() as u16).to_le_bytes());
        b.extend_from_slice(&device.active_mode.to_le_bytes());
        for m in &device.modes {
            b.extend_from_slice(&m.encode(5));
        }
        b.extend_from_slice(&(device.zones.len() as u16).to_le_bytes());
        for z in &device.zones {
            push_str(&mut b, &z.name);
            b.extend_from_slice(&z.kind.to_le_bytes());
            b.extend_from_slice(&z.leds_min.to_le_bytes());
            b.extend_from_slice(&z.leds_max.to_le_bytes());
            b.extend_from_slice(&z.leds_count.to_le_bytes());
            b.extend_from_slice(&0u16.to_le_bytes()); // matrix_len
            b.extend_from_slice(&0u16.to_le_bytes()); // segment_count (v4+)
            b.extend_from_slice(&0u32.to_le_bytes()); // zone_flags (v5+)
        }
        b.extend_from_slice(&(device.led_count as u16).to_le_bytes());
        for i in 0..device.led_count {
            push_str(&mut b, &format!("LED {i}"));
            b.extend_from_slice(&(i as u32).to_le_bytes());
        }
        b.extend_from_slice(&(device.led_count as u16).to_le_bytes());
        for _ in 0..device.led_count {
            b.extend_from_slice(&[0, 0, 0, 0]);
        }
        let size = b.len() as u32;
        b[..4].copy_from_slice(&size.to_le_bytes());
        b
    }

    #[tokio::test]
    async fn rx9070_two_colour_still_uses_direct_mode_and_alternates_leds_while_one_colour_keeps_static()
     {
        use crate::openrgb::{
            ID_REQUEST_CONTROLLER_COUNT, ID_REQUEST_CONTROLLER_DATA, ID_REQUEST_PROTOCOL_VERSION,
            ID_SET_CUSTOM_MODE, ID_UPDATE_LEDS, ID_UPDATE_MODE, packet, update_leds_payload,
        };
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpListener;

        let gpu = mk_rx9070_gpu();
        let (parts, zps) = gpu_parts_and_zones(&gpu);
        let refs: Vec<&ZonePart> = zps.iter().collect();

        // One-colour Still keeps using the card's built-in Static mode.
        let one_still = crate::lights::model::still_look("#FFFFFF", 100);
        assert_eq!(
            decide_device_mode(&gpu, &refs, &parts, Some(&one_still), false),
            DeviceDriveMode::Hardware
        );
        let (want, dev_settings) = hardware_device_params(
            &refs,
            &parts,
            Some(&one_still),
            true,
            &LightSettings::default(),
        );
        let hw_plan = crate::hw_effects::plan_device(&gpu, &want, &dev_settings).unwrap();
        assert_eq!(hw_plan.mode.name, "Static");
        assert_eq!(hw_plan.leds, Some([255, 255, 255]));

        // Two-colour Still (#FFFFFF and #3B82F6) must switch to Direct (index 1, not Static 0)
        // and lay out the 4 LEDs as [c0, c1, c0, c1].
        let mut two_parts = BTreeMap::new();
        two_parts.insert(
            parts[0].id.clone(),
            PartLook {
                on: true,
                colors: vec!["#FFFFFF".into(), "#3B82F6".into()],
            },
        );
        let two_still = Look {
            effect: "still".into(),
            brightness: 100,
            speed: 50,
            wave_style: None,
            parts: two_parts,
        };
        assert_eq!(
            decide_device_mode(&gpu, &refs, &parts, Some(&two_still), false),
            DeviceDriveMode::Direct
        );

        let desc = encode_test_device_v5(&gpu);
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut s, _) = listener.accept().await.unwrap();
            let mut packets = Vec::new();
            let mut saw_leds = false;
            loop {
                let mut head = [0u8; 16];
                if s.read_exact(&mut head).await.is_err() {
                    break;
                }
                let dev = u32::from_le_bytes(head[4..8].try_into().unwrap());
                let id = u32::from_le_bytes(head[8..12].try_into().unwrap());
                let size = u32::from_le_bytes(head[12..16].try_into().unwrap()) as usize;
                let mut body = vec![0u8; size];
                if s.read_exact(&mut body).await.is_err() {
                    break;
                }
                packets.push((dev, id, body));
                match id {
                    ID_REQUEST_PROTOCOL_VERSION => {
                        s.write_all(&packet(0, id, &5u32.to_le_bytes()))
                            .await
                            .unwrap();
                    }
                    ID_REQUEST_CONTROLLER_COUNT => {
                        s.write_all(&packet(0, id, &1u32.to_le_bytes()))
                            .await
                            .unwrap();
                        if saw_leds {
                            break;
                        }
                    }
                    ID_REQUEST_CONTROLLER_DATA => {
                        s.write_all(&packet(dev, id, &desc)).await.unwrap();
                    }
                    ID_UPDATE_LEDS => {
                        saw_leds = true;
                    }
                    _ => {}
                }
            }
            packets
        });

        let mut conn = OpenRgb::connect(addr).await.unwrap();
        let mut driver = DirectDriver::new();
        let (animated, wrote) = driver
            .drive_device_checked(
                &mut conn,
                &gpu,
                &refs,
                &parts,
                Some(&two_still),
                None,
                Instant::now(),
            )
            .await
            .unwrap();
        assert!(!animated);
        assert!(wrote);
        conn.sync().await.unwrap();

        let packets = server.await.unwrap();
        assert!(
            !packets.iter().any(|(_, id, _)| *id == ID_SET_CUSTOM_MODE),
            "must select Direct explicitly via UPDATE_MODE instead of ID_SET_CUSTOM_MODE"
        );
        let mode_pkt = packets
            .iter()
            .find(|(_, id, _)| *id == ID_UPDATE_MODE)
            .expect("expected ID_UPDATE_MODE for Direct");
        assert_eq!(mode_pkt.0, 0);
        assert_eq!(
            u32::from_le_bytes(mode_pkt.2[4..8].try_into().unwrap()),
            1,
            "mode_index must be 1 (Direct), not 0 (Static)"
        );

        let c0 = [255, 255, 255];
        let c1 = [0x3B, 0x82, 0xF6];
        let leds_pkt = packets
            .iter()
            .find(|(_, id, _)| *id == ID_UPDATE_LEDS)
            .expect("expected ID_UPDATE_LEDS");
        assert_eq!(leds_pkt.0, 0);
        assert_eq!(leds_pkt.2, update_leds_payload(&[c0, c1, c0, c1]));
    }
}
