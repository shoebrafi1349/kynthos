//! Discovered light parts with stable IDs and stored user names / hidden flags.
//!
//! Phase 2 is done: `discover_parts_from_openrgb` and `discover_parts` emit per-zone parts
//! (individual ARGB headers on motherboards plus one grouped "Onboard lights" part, grouped GPU
//! unless separately addressable, and one part per other device) using `lights::zones`.

use super::model::{Part, PartKind};
use super::zones::{discover_zones, live_device_for};
use crate::hw_lights::DiscoveredDevice;
use crate::openrgb::{DEVICE_TYPE_GPU, DEVICE_TYPE_MOTHERBOARD, Device};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashSet};

/// Deterministic 8-hex-char hash of a device name so part ids stay stable across restarts.
pub fn name_hash(name: &str) -> String {
    let digest = Sha256::digest(name.as_bytes());
    format!(
        "{:02x}{:02x}{:02x}{:02x}",
        digest[0], digest[1], digest[2], digest[3]
    )
}

/// Stable part id `"<device index>-<name hash>:<zone or 'all'>"`.
pub fn part_id(device_index: u32, device_name: &str, zone: &str) -> String {
    format!("{device_index}-{}:{zone}", name_hash(device_name))
}

fn kind_and_default_name(d: &DiscoveredDevice) -> (PartKind, String) {
    match d.device_type {
        DEVICE_TYPE_GPU => (PartKind::Gpu, "Graphics card".to_string()),
        DEVICE_TYPE_MOTHERBOARD => (PartKind::Onboard, "Onboard lights".to_string()),
        _ => {
            let fallback = if d.name.trim().is_empty() {
                format!("Light {}", d.index + 1)
            } else {
                d.name.trim().to_string()
            };
            (PartKind::Device, fallback)
        }
    }
}

fn make_part(
    id: String,
    kind: PartKind,
    default_name: String,
    part_names: &BTreeMap<String, String>,
    part_hidden: &BTreeMap<String, bool>,
) -> Part {
    let name = part_names
        .get(&id)
        .cloned()
        .unwrap_or_else(|| default_name.clone());
    let hidden = part_hidden.get(&id).copied().unwrap_or(false);
    Part {
        id,
        name,
        default_name,
        kind,
        hidden,
    }
}

/// Builds deduplicated `Part` values directly from full OpenRGB `Device`s and their zones.
pub fn discover_parts_from_openrgb(
    devices: &[Device],
    part_names: &BTreeMap<String, String>,
    part_hidden: &BTreeMap<String, bool>,
) -> Vec<Part> {
    let zone_parts = discover_zones(devices);
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for zp in zone_parts {
        if seen.insert(zp.part_id.clone()) {
            out.push(make_part(
                zp.part_id,
                zp.kind,
                zp.default_name,
                part_names,
                part_hidden,
            ));
        }
    }
    out
}

/// Builds the discovered `Part` list from live OpenRGB devices, applying stored names and hidden flags.
/// Uses cached per-zone OpenRGB metadata when present and falls back to one part per device otherwise.
pub fn discover_parts(
    devices: &[DiscoveredDevice],
    part_names: &BTreeMap<String, String>,
    part_hidden: &BTreeMap<String, bool>,
) -> Vec<Part> {
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    for d in devices {
        if let Some(full) = live_device_for(d.index, &d.name, d.device_type) {
            for part in discover_parts_from_openrgb(&[full], part_names, part_hidden) {
                if seen.insert(part.id.clone()) {
                    out.push(part);
                }
            }
            continue;
        }
        let id = part_id(d.index, &d.name, "all");
        if seen.insert(id.clone()) {
            let (kind, default_name) = kind_and_default_name(d);
            out.push(make_part(id, kind, default_name, part_names, part_hidden));
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn part_ids_are_deterministic_and_apply_stored_names_and_hidden() {
        let devices = vec![
            DiscoveredDevice {
                index: 0,
                name: "Gigabyte Radeon".into(),
                device_type: DEVICE_TYPE_GPU,
            },
            DiscoveredDevice {
                index: 1,
                name: "B850M".into(),
                device_type: DEVICE_TYPE_MOTHERBOARD,
            },
        ];
        let first = discover_parts(&devices, &BTreeMap::new(), &BTreeMap::new());
        assert_eq!(first.len(), 2);
        assert_eq!(first[0].kind, PartKind::Gpu);
        assert_eq!(first[0].default_name, "Graphics card");
        assert_eq!(first[0].name, "Graphics card");
        assert!(first[0].id.ends_with(":all"));
        assert!(!first[0].hidden);

        assert_eq!(first[1].kind, PartKind::Onboard);
        assert_eq!(first[1].default_name, "Onboard lights");

        // Second call produces identical ids.
        let second = discover_parts(&devices, &BTreeMap::new(), &BTreeMap::new());
        assert_eq!(first[0].id, second[0].id);
        assert_eq!(first[1].id, second[1].id);

        // Stored names and hidden flags override defaults.
        let mut names = BTreeMap::new();
        names.insert(first[0].id.clone(), "GPU bar".into());
        let mut hidden = BTreeMap::new();
        hidden.insert(first[1].id.clone(), true);
        let customized = discover_parts(&devices, &names, &hidden);
        assert_eq!(customized[0].name, "GPU bar");
        assert_eq!(customized[0].default_name, "Graphics card");
        assert!(customized[1].hidden);
    }

    #[test]
    fn openrgb_devices_produce_per_zone_parts_with_grouped_onboard_and_separate_headers() {
        use crate::openrgb::{ZONE_LINEAR, Zone};
        let devices = vec![
            Device {
                index: 0,
                name: "Gigabyte Radeon".into(),
                device_type: DEVICE_TYPE_GPU,
                led_count: 4,
                zones: vec![Zone {
                    name: "GPU".into(),
                    kind: 0,
                    leds_min: 4,
                    leds_max: 4,
                    leds_count: 4,
                }],
                modes: vec![],
                active_mode: 0,
            },
            Device {
                index: 1,
                name: "B850M".into(),
                device_type: DEVICE_TYPE_MOTHERBOARD,
                led_count: 76,
                zones: vec![
                    Zone {
                        name: "IO".into(),
                        kind: 0,
                        leds_min: 2,
                        leds_max: 2,
                        leds_count: 2,
                    },
                    Zone {
                        name: "PCH".into(),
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
                modes: vec![],
                active_mode: 0,
            },
        ];
        let parts = discover_parts_from_openrgb(&devices, &BTreeMap::new(), &BTreeMap::new());
        assert_eq!(parts.len(), 4);
        assert_eq!(parts[0].kind, PartKind::Gpu);
        assert!(parts[0].id.ends_with(":all"));
        assert_eq!(parts[1].kind, PartKind::Onboard);
        assert_eq!(parts[1].default_name, "Onboard lights");
        assert!(parts[1].id.ends_with(":all"));
        assert_eq!(parts[2].kind, PartKind::Header);
        assert_eq!(parts[2].default_name, "ARGB_V2_1");
        assert!(parts[2].id.ends_with(":ARGB_V2_1"));
        assert_eq!(parts[3].kind, PartKind::Header);
        assert_eq!(parts[3].default_name, "ARGB_V2_2");
    }
}
