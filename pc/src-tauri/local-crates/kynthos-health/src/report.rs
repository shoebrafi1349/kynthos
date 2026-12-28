//! Health report aggregation. Pure: takes plain snapshots, returns the report the UI shows.
//! Words are plain on purpose ("engine" is what the family sees for the streaming host).

use crate::types::{HealthItem, HealthReport, HelpAction};
use chrono::{DateTime, Utc};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ServiceState {
    NotInstalled,
    Running,
    Stopped,
    Other,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EncoderStatus {
    Ready,
    Failed,
    Unknown,
}

#[derive(Debug, Clone)]
pub struct EngineSnapshot {
    pub service: ServiceState,
    /// The host's web page answered on localhost.
    pub web_reachable: bool,
    /// The web page refused because its certificate is not the one Kynthos trusted (the cause of
    /// `!web_reachable`; Kynthos can trust the new one).
    pub pin_changed: bool,
    pub installed_version: Option<String>,
    pub encoder: EncoderStatus,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FirewallSnapshot {
    /// None = could not check.
    pub engine_rule: Option<bool>,
    pub kynthos_rule: Option<bool>,
}

#[derive(Debug, Clone)]
pub struct ReportInputs {
    pub engine: EngineSnapshot,
    /// None = could not read the device list.
    pub paired_devices: Option<usize>,
    /// The `AwayStatus.state` value.
    pub away_state: String,
    pub away_skipped: bool,
    pub firewall: FirewallSnapshot,
    pub lan_enabled: bool,
    /// None = unknown.
    pub network_is_public: Option<bool>,
    pub tested_latest: String,
    pub auto_update: bool,
    pub now: DateTime<Utc>,
}

fn item(id: &str, status: &str, title: &str, detail: &str, fixable: bool) -> HealthItem {
    HealthItem {
        id: id.into(),
        status: status.into(),
        title: title.into(),
        detail: detail.into(),
        fixable,
        help_action: None,
    }
}

/// Numeric `major.minor.patch` found in a version string, e.g. "v2.0.0-1" gives (2, 0, 0).
pub fn parse_version(text: &str) -> Option<(u32, u32, u32)> {
    let chars: Vec<char> = text.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        if chars[i].is_ascii_digit() {
            let mut parts: Vec<u32> = Vec::new();
            let mut j = i;
            let mut current = String::new();
            while j < chars.len() && (chars[j].is_ascii_digit() || chars[j] == '.') {
                if chars[j] == '.' {
                    if current.is_empty() {
                        break;
                    }
                    parts.push(current.parse().ok()?);
                    current.clear();
                } else {
                    current.push(chars[j]);
                }
                j += 1;
            }
            if !current.is_empty() {
                parts.push(current.parse().ok()?);
            }
            if parts.len() >= 3 {
                return Some((parts[0], parts[1], parts[2]));
            }
            i = j.max(i + 1);
        } else {
            i += 1;
        }
    }
    None
}

pub fn engine_item(e: &EngineSnapshot, tested_latest: &str) -> HealthItem {
    match e.service {
        ServiceState::NotInstalled => item(
            "engine",
            "bad",
            "The streaming engine is not installed",
            "Kynthos can install it again for you.",
            true,
        ),
        ServiceState::Stopped => item(
            "engine",
            "bad",
            "The streaming engine is switched off",
            "Phones and TVs cannot play games until it is running.",
            true,
        ),
        ServiceState::Other => item(
            "engine",
            "bad",
            "The streaming engine is busy starting or stopping",
            "Wait a moment, then check again.",
            true,
        ),
        ServiceState::Running if !e.web_reachable && e.pin_changed => item(
            "engine",
            "bad",
            "The streaming engine's security certificate changed",
            "Kynthos can trust the new one.",
            true,
        ),
        ServiceState::Running if !e.web_reachable => item(
            "engine",
            "bad",
            "The streaming engine is on but not answering",
            "Restarting it usually fixes this.",
            true,
        ),
        ServiceState::Running => {
            let behind = match (
                e.installed_version.as_deref().and_then(parse_version),
                parse_version(tested_latest),
            ) {
                (Some(have), Some(want)) => have < want,
                _ => false,
            };
            if behind {
                item(
                    "engine",
                    "warn",
                    "A newer streaming engine has been tested",
                    &format!(
                        "You have {}, Kynthos tested {}.",
                        e.installed_version.as_deref().unwrap_or("an older version"),
                        tested_latest
                    ),
                    true,
                )
            } else {
                item(
                    "engine",
                    "ok",
                    "The streaming engine is running",
                    "Everything is on and answering.",
                    false,
                )
            }
        }
    }
}

fn graphics_item(e: &EngineSnapshot) -> HealthItem {
    match e.encoder {
        EncoderStatus::Failed => item(
            "graphics",
            "bad",
            "The graphics card cannot stream video",
            "Update the graphics driver, then check again.",
            false,
        ),
        EncoderStatus::Ready => item(
            "graphics",
            "ok",
            "Graphics card is ready",
            "Video streaming is available.",
            false,
        ),
        EncoderStatus::Unknown => item(
            "graphics",
            "ok",
            "Graphics card",
            "Nothing wrong was found. It is checked fully while the engine is running.",
            false,
        ),
    }
}

fn devices_item(count: Option<usize>) -> HealthItem {
    match count {
        Some(0) => item(
            "devices",
            "warn",
            "No phone or TV is connected yet",
            "Connect a device from Phone and TV.",
            false,
        ),
        Some(1) => item(
            "devices",
            "ok",
            "1 device is connected",
            "Your phone or TV can reach this PC.",
            false,
        ),
        Some(n) => item(
            "devices",
            "ok",
            &format!("{n} devices are connected"),
            "Your phones and TVs can reach this PC.",
            false,
        ),
        None => item(
            "devices",
            "warn",
            "Connected devices could not be checked",
            "Try again in a moment.",
            false,
        ),
    }
}

fn away_item(state: &str, skipped: bool) -> HealthItem {
    match state {
        "running" => item(
            "away",
            "ok",
            "Away from home is on",
            "You can play from outside your home network.",
            false,
        ),
        "notInstalled" if skipped => item(
            "away",
            "ok",
            "Away from home is off",
            "You chose to skip it. You can turn it on any time.",
            false,
        ),
        "notInstalled" => item(
            "away",
            "ok",
            "Away from home is not set up",
            "Optional. Only needed to play outside your home Wi-Fi.",
            false,
        ),
        "needsLogin" | "waiting" => item(
            "away",
            "warn",
            "Away from home needs you to sign in",
            "Open the sign in page to finish.",
            false,
        ),
        "stopped" => item(
            "away",
            "warn",
            "Away from home is paused",
            "Switch it back on in Tailscale.",
            false,
        ),
        "installed" => item(
            "away",
            "warn",
            "Away from home is installed but not running",
            "Open Away from home to finish.",
            false,
        ),
        _ => item(
            "away",
            "warn",
            "Away from home has a problem",
            "Open Away from home for details.",
            false,
        ),
    }
}

fn firewall_item(f: &FirewallSnapshot, lan_enabled: bool) -> HealthItem {
    let engine_missing = f.engine_rule == Some(false);
    let kynthos_missing = lan_enabled && f.kynthos_rule == Some(false);
    if engine_missing || kynthos_missing {
        return item(
            "firewall",
            "bad",
            "Windows may be blocking your phone or TV",
            "Kynthos can add the missing firewall rule.",
            true,
        );
    }
    if f.engine_rule.is_none() {
        return item(
            "firewall",
            "warn",
            "Windows Firewall could not be checked",
            "Try again in a moment.",
            false,
        );
    }
    item(
        "firewall",
        "ok",
        "Windows Firewall lets your devices in",
        "The needed rules are in place.",
        false,
    )
}

fn lan_item(lan_enabled: bool) -> HealthItem {
    if lan_enabled {
        item(
            "lan",
            "ok",
            "Home Wi-Fi connection is on",
            "Devices on your Wi-Fi can find this PC.",
            false,
        )
    } else {
        item(
            "lan",
            "ok",
            "Home Wi-Fi connection is off",
            "Devices connect through Away from home only.",
            false,
        )
    }
}

fn network_item(is_public: Option<bool>, lan_enabled: bool) -> HealthItem {
    match is_public {
        Some(true) if lan_enabled => HealthItem {
            help_action: Some(HelpAction {
                label: "Open Windows settings".into(),
                uri: "ms-settings:network-wifi".into(),
            }),
            ..item(
                "network",
                "warn",
                "Your Wi-Fi is set to Public",
                "Windows hides this PC from your phone and TV on a Public network. Change it to Private in Windows: Settings, Network, Wi-Fi, your network.",
                false,
            )
        },
        _ => item(
            "network",
            "ok",
            "Network",
            "No network problem was found.",
            false,
        ),
    }
}

pub fn overall_of(items: &[HealthItem]) -> &'static str {
    if items.iter().any(|i| i.status == "bad") {
        "broken"
    } else if items.iter().any(|i| i.status == "warn") {
        "attention"
    } else {
        "ok"
    }
}

/// True while some item is fixable by "Fix it for me" and not yet "ok".
pub fn has_fixable_problem(items: &[HealthItem]) -> bool {
    items.iter().any(|i| i.fixable && i.status != "ok")
}

pub fn build_report(input: &ReportInputs) -> HealthReport {
    let items = vec![
        engine_item(&input.engine, &input.tested_latest),
        devices_item(input.paired_devices),
        away_item(&input.away_state, input.away_skipped),
        graphics_item(&input.engine),
        firewall_item(&input.firewall, input.lan_enabled),
        lan_item(input.lan_enabled),
        network_item(input.network_is_public, input.lan_enabled),
    ];
    HealthReport {
        overall: overall_of(&items).into(),
        items,
        engine_version: input.engine.installed_version.clone(),
        tested_latest: Some(input.tested_latest.clone()),
        last_checked_at: kynthos_apollo::ist::iso_string(input.now),
        auto_update: input.auto_update,
    }
}

#[cfg(test)]
pub(crate) fn healthy_inputs() -> ReportInputs {
    ReportInputs {
        engine: EngineSnapshot {
            service: ServiceState::Running,
            web_reachable: true,
            pin_changed: false,
            installed_version: Some("2.0.0".into()),
            encoder: EncoderStatus::Ready,
        },
        paired_devices: Some(2),
        away_state: "running".into(),
        away_skipped: false,
        firewall: FirewallSnapshot {
            engine_rule: Some(true),
            kynthos_rule: Some(true),
        },
        lan_enabled: false,
        network_is_public: Some(false),
        tested_latest: "2.0.0".into(),
        auto_update: true,
        now: chrono::DateTime::from_timestamp(1_790_000_000, 0).unwrap(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn status_of<'a>(r: &'a HealthReport, id: &str) -> &'a str {
        &r.items.iter().find(|i| i.id == id).unwrap().status
    }

    #[test]
    fn all_good_is_ok() {
        let r = build_report(&healthy_inputs());
        assert_eq!(r.overall, "ok");
        assert_eq!(r.items.len(), 7);
        assert!(r.items.iter().all(|i| i.status == "ok"));
        assert!(r.last_checked_at.ends_with("+05:30"));
    }

    #[test]
    fn one_warning_is_attention() {
        let mut i = healthy_inputs();
        i.paired_devices = Some(0);
        let r = build_report(&i);
        assert_eq!(r.overall, "attention");
        assert_eq!(status_of(&r, "devices"), "warn");
    }

    #[test]
    fn one_bad_is_broken_even_with_warnings() {
        let mut i = healthy_inputs();
        i.paired_devices = Some(0);
        i.engine.service = ServiceState::Stopped;
        let r = build_report(&i);
        assert_eq!(r.overall, "broken");
        let engine = r.items.iter().find(|x| x.id == "engine").unwrap();
        assert!(engine.fixable);
    }

    #[test]
    fn unknown_inputs_are_not_failures() {
        let mut i = healthy_inputs();
        i.engine.encoder = EncoderStatus::Unknown;
        i.network_is_public = None;
        let r = build_report(&i);
        assert_eq!(r.overall, "ok");
    }

    #[test]
    fn unknown_device_list_and_firewall_warn() {
        let mut i = healthy_inputs();
        i.paired_devices = None;
        i.firewall.engine_rule = None;
        let r = build_report(&i);
        assert_eq!(status_of(&r, "devices"), "warn");
        assert_eq!(status_of(&r, "firewall"), "warn");
        assert_eq!(r.overall, "attention");
    }

    #[test]
    fn running_but_not_answering_is_bad_and_fixable() {
        let mut i = healthy_inputs();
        i.engine.web_reachable = false;
        let r = build_report(&i);
        assert_eq!(status_of(&r, "engine"), "bad");
    }

    #[test]
    fn a_changed_certificate_is_said_plainly_and_is_fixable() {
        let mut i = healthy_inputs();
        i.engine.web_reachable = false;
        i.engine.pin_changed = true;
        let r = build_report(&i);
        let engine = r.items.iter().find(|x| x.id == "engine").unwrap();
        assert_eq!(engine.status, "bad");
        assert!(engine.fixable);
        let said = format!("{} {}", engine.title, engine.detail);
        assert!(said.contains("security certificate changed"));
        assert!(said.contains("Kynthos can trust the new one."));
        assert!(!said.contains("Restarting it usually fixes this"));
        // Any other cause of "not answering" keeps its old words.
        i.engine.pin_changed = false;
        let other = build_report(&i);
        let item = other.items.iter().find(|x| x.id == "engine").unwrap();
        assert!(item.detail.contains("Restarting it usually fixes this"));
    }

    #[test]
    fn older_engine_than_tested_warns() {
        let mut i = healthy_inputs();
        i.engine.installed_version = Some("1.9.4".into());
        let r = build_report(&i);
        assert_eq!(status_of(&r, "engine"), "warn");
    }

    #[test]
    fn newer_engine_than_tested_is_fine() {
        let mut i = healthy_inputs();
        i.engine.installed_version = Some("2.1.0".into());
        assert_eq!(status_of(&build_report(&i), "engine"), "ok");
    }

    #[test]
    fn missing_kynthos_rule_only_matters_with_lan_on() {
        let mut i = healthy_inputs();
        i.firewall.kynthos_rule = Some(false);
        assert_eq!(status_of(&build_report(&i), "firewall"), "ok");
        i.lan_enabled = true;
        let r = build_report(&i);
        assert_eq!(status_of(&r, "firewall"), "bad");
        assert!(r.items.iter().find(|x| x.id == "firewall").unwrap().fixable);
    }

    #[test]
    fn public_wifi_warns_only_with_lan_on() {
        let mut i = healthy_inputs();
        i.network_is_public = Some(true);
        assert_eq!(status_of(&build_report(&i), "network"), "ok");
        i.lan_enabled = true;
        assert_eq!(status_of(&build_report(&i), "network"), "warn");
    }

    #[test]
    fn public_wifi_item_has_real_words_help_button_and_no_fix() {
        let mut i = healthy_inputs();
        i.network_is_public = Some(true);
        i.lan_enabled = true;
        let r = build_report(&i);
        let net = r.items.iter().find(|x| x.id == "network").unwrap();
        assert_eq!(net.title, "Your Wi-Fi is set to Public");
        assert_eq!(
            net.detail,
            "Windows hides this PC from your phone and TV on a Public network. Change it to Private in Windows: Settings, Network, Wi-Fi, your network."
        );
        assert!(!net.fixable);
        let help = net.help_action.as_ref().unwrap();
        assert_eq!(help.label, "Open Windows settings");
        assert_eq!(help.uri, "ms-settings:network-wifi");
        assert!(!has_fixable_problem(&r.items));
        // Only that one item carries a help button.
        assert_eq!(
            r.items.iter().filter(|x| x.help_action.is_some()).count(),
            1
        );
    }

    #[test]
    fn away_states_map_to_status() {
        for (state, want) in [
            ("running", "ok"),
            ("notInstalled", "ok"),
            ("needsLogin", "warn"),
            ("waiting", "warn"),
            ("stopped", "warn"),
            ("error", "warn"),
        ] {
            assert_eq!(away_item(state, false).status, want, "{state}");
        }
    }

    #[test]
    fn a_fixable_problem_is_a_fixable_item_that_is_not_ok() {
        assert!(!has_fixable_problem(&build_report(&healthy_inputs()).items));
        let mut i = healthy_inputs();
        i.engine.service = ServiceState::Stopped;
        assert!(has_fixable_problem(&build_report(&i).items));
        assert!(!has_fixable_problem(&[]));
    }

    #[test]
    fn unfixable_problems_do_not_count_as_fixable() {
        let mut i = healthy_inputs();
        i.paired_devices = Some(0);
        i.engine.encoder = EncoderStatus::Failed;
        assert_eq!(build_report(&i).overall, "broken");
        assert!(!has_fixable_problem(&build_report(&i).items));
    }

    #[test]
    fn a_fixable_warning_counts_too() {
        let mut i = healthy_inputs();
        i.engine.installed_version = Some("1.9.4".into());
        let r = build_report(&i);
        assert_eq!(r.overall, "attention");
        assert!(has_fixable_problem(&r.items));
    }

    #[test]
    fn parses_versions() {
        assert_eq!(parse_version("2.0.0"), Some((2, 0, 0)));
        assert_eq!(parse_version("v2.0.0-1"), Some((2, 0, 0)));
        assert_eq!(parse_version("Vibepollo 2.1.13.0"), Some((2, 1, 13)));
        assert_eq!(parse_version("1.104.1"), Some((1, 104, 1)));
        assert_eq!(parse_version("nope"), None);
        assert_eq!(parse_version("2.0"), None);
    }
}
