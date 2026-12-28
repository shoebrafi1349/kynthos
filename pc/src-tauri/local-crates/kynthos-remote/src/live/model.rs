//! Data types and pure merge logic for Live now.

use crate::playtime::model::format_local;
use chrono::{DateTime, Duration, Local};
use kynthos_apollo::service::CurrentSession;
use serde::{Deserialize, Deserializer, Serialize};
use specta::Type;
use std::net::Ipv4Addr;

/// Live reports older than this count as gone.
pub const REPORT_TTL_SECS: i64 = 15;

/// Maximum length in characters for a PC-to-device message.
pub const MESSAGE_MAX_CHARS: usize = 120;

/// How a streaming device is reaching the PC.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum LiveRoute {
    Home,
    Away,
    Unknown,
}

impl LiveRoute {
    /// Parses `"home"` or `"away"` from a device report.
    pub fn parse(raw: &str) -> Option<Self> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "home" => Some(Self::Home),
            "away" => Some(Self::Away),
            "unknown" => Some(Self::Unknown),
            _ => None,
        }
    }
}

fn de_opt_u32<'de, D>(deserializer: D) -> Result<Option<u32>, D::Error>
where
    D: Deserializer<'de>,
{
    let val = Option::<f64>::deserialize(deserializer)?;
    Ok(val.and_then(|n| {
        if n.is_finite() && n >= 0.0 {
            Some(n.round().min(u32::MAX as f64) as u32)
        } else {
            None
        }
    }))
}

/// Payload sent by a phone or TV to `POST /stream/live`.
#[derive(Debug, Clone, Default, Deserialize)]
pub struct LiveReportIn {
    #[serde(default)]
    pub app: String,
    #[serde(default)]
    pub fps: Option<f64>,
    #[serde(default, deserialize_with = "de_opt_u32")]
    pub bitrate_kbps: Option<u32>,
    #[serde(default)]
    pub route: Option<String>,
    #[serde(default, deserialize_with = "de_opt_u32")]
    pub width: Option<u32>,
    #[serde(default, deserialize_with = "de_opt_u32")]
    pub height: Option<u32>,
    #[serde(default)]
    pub ended: bool,
}

/// Latest live report kept in memory per device name, stamped with local receive time.
#[derive(Debug, Clone, PartialEq)]
pub struct LiveReport {
    pub device: String,
    pub app: String,
    pub fps: Option<f64>,
    pub bitrate_kbps: Option<u32>,
    pub route: Option<LiveRoute>,
    pub width: Option<u32>,
    pub height: Option<u32>,
    pub received_at: DateTime<Local>,
}

impl LiveReport {
    /// Builds a stamped in-memory report from a validated request body.
    pub fn from_input(device: &str, input: LiveReportIn, now: DateTime<Local>) -> Self {
        Self {
            device: device.to_string(),
            app: input.app,
            fps: input.fps.filter(|f| f.is_finite() && *f >= 0.0),
            bitrate_kbps: input.bitrate_kbps,
            route: input.route.as_deref().and_then(LiveRoute::parse),
            width: input.width,
            height: input.height,
            received_at: now,
        }
    }

    /// True if this report is still within the 15-second freshness window at `now`.
    pub fn is_fresh(&self, now: DateTime<Local>) -> bool {
        now.signed_duration_since(self.received_at) <= Duration::seconds(REPORT_TTL_SECS)
    }
}

/// Merged live stream view shared over `GET /stream/live`, `stream::live`, and Tauri UI.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
pub struct LiveView {
    pub device: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub game_key: Option<String>,
    pub game_title: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cover: Option<String>,
    pub started_at: String,
    pub seconds: i64,
    pub route: LiveRoute,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub fps: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub bitrate_kbps: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub width: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub height: Option<u32>,
}

/// Payload for the `pc::message` event sent from PC to connected devices.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct PcMessage {
    pub text: String,
    pub to_device: String,
    pub at: String,
}

/// Resolves the stream route from a live report, else `PairedDevice.last_ip` via `network::is_tailscale`.
pub fn resolve_route(report_route: Option<LiveRoute>, last_ip: Option<&str>) -> LiveRoute {
    if let Some(route) = report_route
        && route != LiveRoute::Unknown
    {
        return route;
    }
    if let Some(raw_ip) = last_ip
        && let Ok(ip) = raw_ip.trim().parse::<Ipv4Addr>()
    {
        return if crate::network::is_tailscale(&ip) {
            LiveRoute::Away
        } else {
            LiveRoute::Home
        };
    }
    LiveRoute::Unknown
}

fn local_started_at(raw: &str) -> String {
    DateTime::parse_from_rfc3339(raw.trim())
        .map(|dt| format_local(dt.with_timezone(&Local)))
        .unwrap_or_else(|_| raw.to_string())
}

/// Merges the active Apollo `CurrentSession` with the device's live report and IP fallback.
pub fn merge_live_view(
    session: Option<&CurrentSession>,
    resolved_game: Option<(String, String)>,
    cover: Option<String>,
    report: Option<&LiveReport>,
    last_ip: Option<&str>,
    now: DateTime<Local>,
) -> Option<LiveView> {
    let s = session?;
    if !s.connected {
        return None;
    }

    let fresh = report.filter(|r| r.is_fresh(now));
    let (game_key, game_title) = match resolved_game {
        Some((key, title)) => (Some(key), title),
        None => {
            let fallback = s.app_name.trim();
            (
                None,
                if fallback.is_empty() {
                    "Stream".to_string()
                } else {
                    fallback.to_string()
                },
            )
        }
    };

    Some(LiveView {
        device: s.device.clone(),
        game_key,
        game_title,
        cover,
        started_at: local_started_at(&s.started_at),
        seconds: s.seconds.max(0),
        route: resolve_route(fresh.and_then(|r| r.route), last_ip),
        fps: fresh.and_then(|r| r.fps),
        bitrate_kbps: fresh.and_then(|r| r.bitrate_kbps),
        width: fresh.and_then(|r| r.width),
        height: fresh.and_then(|r| r.height),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::TimeZone;
    use kynthos_apollo::profile::Orientation;

    fn at(h: u32, m: u32, s: u32) -> DateTime<Local> {
        let ndt = chrono::NaiveDate::from_ymd_opt(2026, 12, 17)
            .unwrap()
            .and_hms_opt(h, m, s)
            .unwrap();
        Local.from_local_datetime(&ndt).earliest().unwrap()
    }

    fn sample_session(connected: bool) -> CurrentSession {
        CurrentSession {
            app_uuid: "u-er".into(),
            app_name: "eldenring".into(),
            device: "Pixel 9".into(),
            orientation: Orientation::Landscape,
            started_at: format_local(at(18, 0, 0)),
            seconds: 120,
            connected,
            paused: None,
            screen_lost: None,
        }
    }

    fn sample_report(received_at: DateTime<Local>, route: Option<LiveRoute>) -> LiveReport {
        LiveReport {
            device: "Pixel 9".into(),
            app: "Elden Ring".into(),
            fps: Some(120.0),
            bitrate_kbps: Some(42600),
            route,
            width: Some(2560),
            height: Some(1440),
            received_at,
        }
    }

    #[test]
    fn merge_returns_none_when_disconnected_or_absent() {
        let now = at(18, 2, 0);
        assert!(merge_live_view(None, None, None, None, None, now).is_none());
        let disc = sample_session(false);
        assert!(merge_live_view(Some(&disc), None, None, None, None, now).is_none());
    }

    #[test]
    fn merge_uses_fresh_report_and_drops_stale_report_over_15_seconds() {
        let s = sample_session(true);
        let now = at(18, 2, 0);
        let fresh = sample_report(at(18, 1, 50), Some(LiveRoute::Home));
        let view = merge_live_view(
            Some(&s),
            Some(("er-key".into(), "Elden Ring".into())),
            Some("/api/v1/covers/u-er".into()),
            Some(&fresh),
            Some("100.80.1.2"),
            now,
        )
        .unwrap();
        assert_eq!(view.game_key.as_deref(), Some("er-key"));
        assert_eq!(view.game_title, "Elden Ring");
        assert_eq!(view.route, LiveRoute::Home);
        assert_eq!(view.fps, Some(120.0));
        assert_eq!(view.bitrate_kbps, Some(42600));
        assert_eq!(view.width, Some(2560));
        assert_eq!(view.height, Some(1440));

        // 16 seconds old -> counts as gone, falls back to last_ip tailscale -> away.
        let stale = sample_report(at(18, 1, 44), Some(LiveRoute::Home));
        let view_stale = merge_live_view(
            Some(&s),
            Some(("er-key".into(), "Elden Ring".into())),
            None,
            Some(&stale),
            Some("100.80.1.2"),
            now,
        )
        .unwrap();
        assert_eq!(view_stale.route, LiveRoute::Away);
        assert_eq!(view_stale.fps, None);
        assert_eq!(view_stale.bitrate_kbps, None);
        assert_eq!(view_stale.width, None);
        assert_eq!(view_stale.height, None);
    }

    #[test]
    fn route_fallback_checks_tailscale_then_home_then_unknown() {
        assert_eq!(resolve_route(None, Some("100.64.0.21")), LiveRoute::Away);
        assert_eq!(resolve_route(None, Some("192.168.1.44")), LiveRoute::Home);
        assert_eq!(resolve_route(None, Some("not-an-ip")), LiveRoute::Unknown);
        assert_eq!(resolve_route(None, None), LiveRoute::Unknown);
        assert_eq!(
            resolve_route(Some(LiveRoute::Unknown), Some("100.64.0.5")),
            LiveRoute::Away
        );
    }
}
