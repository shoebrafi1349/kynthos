//! Zone discovery: maps OpenRGB devices and their zones into `ZonePart` spans with stable IDs.

use super::model::PartKind;
use super::parts::part_id;
use crate::openrgb::{
    DEVICE_TYPE_GPU, DEVICE_TYPE_MOTHERBOARD, Device, ZONE_LINEAR, zone_led_offsets,
};
use std::collections::HashSet;
use std::sync::{Mutex, OnceLock};

/// One OpenRGB zone mapped to a logical `Part`. Multiple `ZonePart` entries may share the same
/// `part_id` when zones are grouped (for example motherboard onboard zones or grouped GPU zones).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ZonePart {
    pub part_id: String,
    pub default_name: String,
    pub device_index: u32,
    pub zone_index: u32,
    pub led_offset: usize,
    pub led_count: usize,
    pub kind: PartKind,
    pub is_gpu: bool,
}

static LIVE_DEVICES: OnceLock<Mutex<Vec<Device>>> = OnceLock::new();

fn live_store() -> &'static Mutex<Vec<Device>> {
    LIVE_DEVICES.get_or_init(|| Mutex::new(Vec::new()))
}

/// Caches the most recent OpenRGB device list so `discover_parts` can resolve per-zone parts
/// without changing its Phase 1 signature.
pub fn set_live_devices(devices: &[Device]) {
    let mut g = live_store().lock().unwrap_or_else(|e| e.into_inner());
    *g = devices.to_vec();
}

/// Finds a cached full OpenRGB `Device` matching a `DiscoveredDevice` identity.
pub fn live_device_for(index: u32, name: &str, device_type: u32) -> Option<Device> {
    let g = live_store().lock().unwrap_or_else(|e| e.into_inner());
    g.iter()
        .find(|d| d.index == index && d.name == name && d.device_type == device_type)
        .cloned()
}

fn clean_zone_name(raw: &str, zone_index: u32, fallback_prefix: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        format!("{fallback_prefix} {}", zone_index + 1)
    } else {
        trimmed.to_string()
    }
}

fn unique_part_id(
    device_index: u32,
    device_name: &str,
    zone_label: &str,
    zone_index: u32,
    seen: &mut HashSet<String>,
) -> String {
    let candidate = part_id(device_index, device_name, zone_label);
    if seen.insert(candidate.clone()) {
        return candidate;
    }
    let disambiguated = part_id(
        device_index,
        device_name,
        &format!("{zone_label}#{}", zone_index + 1),
    );
    seen.insert(disambiguated.clone());
    disambiguated
}

fn device_fallback_name(d: &Device) -> String {
    let trimmed = d.name.trim();
    if trimmed.is_empty() {
        format!("Light {}", d.index + 1)
    } else {
        trimmed.to_string()
    }
}

/// Turns live OpenRGB `Device`s into `ZonePart` entries (one entry per non-empty OpenRGB zone).
pub fn discover_zones(devices: &[Device]) -> Vec<ZonePart> {
    let mut out = Vec::new();
    let mut seen_ids = HashSet::new();

    for device in devices {
        let spans: Vec<(u32, usize, usize)> = zone_led_offsets(device)
            .into_iter()
            .filter(|&(_, _, count)| count > 0)
            .collect();
        if spans.is_empty() {
            continue;
        }

        let is_gpu = device.device_type == DEVICE_TYPE_GPU;
        if is_gpu {
            let linear_zones = spans
                .iter()
                .filter(|&&(zi, _, _)| {
                    device
                        .zones
                        .get(zi as usize)
                        .is_some_and(|z| z.kind == ZONE_LINEAR)
                })
                .count();
            let separate = spans.len() > 1 && linear_zones > 1;
            let grouped_id = part_id(device.index, &device.name, "all");

            for (zi, led_offset, led_count) in spans {
                let (pid, default_name) = if separate {
                    let raw_name = device
                        .zones
                        .get(zi as usize)
                        .map_or("", |z| z.name.as_str());
                    let label = clean_zone_name(raw_name, zi, "GPU zone");
                    let pid = unique_part_id(device.index, &device.name, &label, zi, &mut seen_ids);
                    (pid, label)
                } else {
                    (grouped_id.clone(), "Graphics card".to_string())
                };
                out.push(ZonePart {
                    part_id: pid,
                    default_name,
                    device_index: device.index,
                    zone_index: zi,
                    led_offset,
                    led_count,
                    kind: PartKind::Gpu,
                    is_gpu: true,
                });
            }
            continue;
        }

        if device.device_type == DEVICE_TYPE_MOTHERBOARD {
            let onboard_id = part_id(device.index, &device.name, "all");
            for (zi, led_offset, led_count) in spans {
                let zone = device.zones.get(zi as usize);
                let is_header =
                    zone.is_some_and(|z| z.kind == ZONE_LINEAR && z.leds_max > z.leds_min);
                if is_header {
                    let raw_name = zone.map_or("", |z| z.name.as_str());
                    let label = clean_zone_name(raw_name, zi, "Header");
                    let pid = unique_part_id(device.index, &device.name, &label, zi, &mut seen_ids);
                    out.push(ZonePart {
                        part_id: pid,
                        default_name: label,
                        device_index: device.index,
                        zone_index: zi,
                        led_offset,
                        led_count,
                        kind: PartKind::Header,
                        is_gpu: false,
                    });
                } else {
                    out.push(ZonePart {
                        part_id: onboard_id.clone(),
                        default_name: "Onboard lights".to_string(),
                        device_index: device.index,
                        zone_index: zi,
                        led_offset,
                        led_count,
                        kind: PartKind::Onboard,
                        is_gpu: false,
                    });
                }
            }
            continue;
        }

        let dev_id = part_id(device.index, &device.name, "all");
        let default_name = device_fallback_name(device);
        for (zi, led_offset, led_count) in spans {
            out.push(ZonePart {
                part_id: dev_id.clone(),
                default_name: default_name.clone(),
                device_index: device.index,
                zone_index: zi,
                led_offset,
                led_count,
                kind: PartKind::Device,
                is_gpu: false,
            });
        }
    }

    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::openrgb::Zone;

    fn zone(name: &str, kind: u32, min: u32, max: u32, count: u32) -> Zone {
        Zone {
            name: name.into(),
            kind,
            leds_min: min,
            leds_max: max,
            leds_count: count,
        }
    }

    #[test]
    fn gpu_groups_fixed_zones_but_splits_multiple_addressable_zones() {
        let single_gpu = Device {
            index: 0,
            name: "Gigabyte Radeon".into(),
            device_type: DEVICE_TYPE_GPU,
            led_count: 4,
            zones: vec![zone("Logo", 0, 1, 1, 1), zone("Side", 0, 3, 3, 3)],
            modes: vec![],
            active_mode: 0,
        };
        let zps = discover_zones(std::slice::from_ref(&single_gpu));
        assert_eq!(zps.len(), 2);
        assert!(zps.iter().all(|z| z.part_id.ends_with(":all")));
        assert_eq!(zps[0].led_offset, 0);
        assert_eq!(zps[1].led_offset, 1);
        assert!(zps.iter().all(|z| z.kind == PartKind::Gpu && z.is_gpu));

        let multi_gpu = Device {
            index: 0,
            name: "Fancy GPU".into(),
            device_type: DEVICE_TYPE_GPU,
            led_count: 16,
            zones: vec![
                zone("Light Bar", ZONE_LINEAR, 10, 10, 10),
                zone("Backplate", ZONE_LINEAR, 6, 6, 6),
            ],
            modes: vec![],
            active_mode: 0,
        };
        let split = discover_zones(&[multi_gpu]);
        assert_eq!(split.len(), 2);
        assert!(split[0].part_id.ends_with(":Light Bar"));
        assert!(split[1].part_id.ends_with(":Backplate"));
        assert_eq!(split[1].led_offset, 10);
        assert_eq!(split[1].led_count, 6);
    }

    #[test]
    fn motherboard_separates_argb_headers_groups_onboard_and_skips_empty_zones() {
        let board = Device {
            index: 1,
            name: "B850M".into(),
            device_type: DEVICE_TYPE_MOTHERBOARD,
            led_count: 42,
            zones: vec![
                zone("IO Cover", 0, 2, 2, 2),
                zone("PCH", 0, 4, 4, 4),
                zone("ARGB_V2_1", ZONE_LINEAR, 0, 256, 36),
                zone("ARGB_V2_2", ZONE_LINEAR, 0, 256, 0),
            ],
            modes: vec![],
            active_mode: 0,
        };
        let zps = discover_zones(&[board]);
        assert_eq!(zps.len(), 3);
        assert_eq!(zps[0].kind, PartKind::Onboard);
        assert_eq!(zps[1].kind, PartKind::Onboard);
        assert_eq!(zps[0].part_id, zps[1].part_id);
        assert!(zps[0].part_id.ends_with(":all"));
        assert_eq!(zps[0].led_offset, 0);
        assert_eq!(zps[1].led_offset, 2);

        assert_eq!(zps[2].kind, PartKind::Header);
        assert!(zps[2].part_id.ends_with(":ARGB_V2_1"));
        assert_eq!(zps[2].zone_index, 2);
        assert_eq!(zps[2].led_offset, 6);
        assert_eq!(zps[2].led_count, 36);
    }

    #[test]
    fn other_devices_use_single_device_part_and_stable_ids() {
        let ram = Device {
            index: 2,
            name: "DDR5 Stick".into(),
            device_type: 5,
            led_count: 8,
            zones: vec![zone("RAM", ZONE_LINEAR, 8, 8, 8)],
            modes: vec![],
            active_mode: 0,
        };
        let a = discover_zones(std::slice::from_ref(&ram));
        let b = discover_zones(&[ram]);
        assert_eq!(a, b);
        assert_eq!(a.len(), 1);
        assert_eq!(a[0].kind, PartKind::Device);
        assert!(a[0].part_id.ends_with(":all"));
        assert_eq!(a[0].default_name, "DDR5 Stick");
    }
}
