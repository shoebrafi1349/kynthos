//! Data types and plain-English text builders for Activity entries.

use crate::live::model::LiveRoute;
use crate::playtime::model::format_local;
use chrono::{DateTime, Local};
use serde::{Deserialize, Serialize};
use specta::Type;
use std::sync::atomic::{AtomicU64, Ordering};

/// Maximum number of activity entries retained in `activity.jsonl`.
pub const MAX_ENTRIES: usize = 2000;

/// Maximum age in days of activity entries retained in `activity.jsonl`.
pub const KEEP_DAYS: i64 = 90;

static NEXT_SEQ: AtomicU64 = AtomicU64::new(1);

/// Category of an activity timeline item.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum ActivityKind {
    Stream,
    Game,
    Art,
    Device,
    Problem,
    Message,
}

/// One entry in the Activity timeline, stored in local time.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct ActivityEntry {
    pub id: String,
    pub at: String,
    pub kind: ActivityKind,
    pub title: String,
    pub detail: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub game_key: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub fix_id: Option<String>,
    #[serde(default)]
    pub fixed: bool,
}

/// Result returned by `activity_fix`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct ActivityFixReply {
    pub state: String,
    pub message: String,
    pub entry: ActivityEntry,
}

/// Generates a unique monotonic id for a new activity entry.
pub fn next_id(now: DateTime<Local>) -> String {
    let seq = NEXT_SEQ.fetch_add(1, Ordering::Relaxed);
    format!("{}-{seq}", now.timestamp_millis())
}

/// Creates a new `ActivityEntry` stamped with `now` in local time.
pub fn make_entry(
    now: DateTime<Local>,
    kind: ActivityKind,
    title: impl Into<String>,
    detail: impl Into<String>,
    game_key: Option<String>,
    fix_id: Option<String>,
) -> ActivityEntry {
    ActivityEntry {
        id: next_id(now),
        at: format_local(now),
        kind,
        title: title.into(),
        detail: detail.into(),
        game_key,
        fix_id,
        fixed: false,
    }
}

/// Plain-English route label.
pub fn route_label(route: LiveRoute) -> &'static str {
    match route {
        LiveRoute::Home => "Home Wi-Fi",
        LiveRoute::Away => "Away",
        LiveRoute::Unknown => "Unknown route",
    }
}

/// Builds the title and detail for a stream start entry.
pub fn format_stream_started(
    game_title: &str,
    device: &str,
    route: LiveRoute,
    _width: Option<u32>,
    height: Option<u32>,
    fps: Option<f64>,
) -> (String, String) {
    let game = non_empty_or(game_title, "Stream");
    let dev = device.trim();
    let title = if dev.is_empty() {
        format!("Started streaming {game}")
    } else {
        format!("Started streaming {game} on {dev}")
    };

    let mut parts = Vec::new();
    if route != LiveRoute::Unknown {
        parts.push(route_label(route).to_string());
    }
    let res = height.filter(|h| *h > 0).map(|h| format!("{h}p"));
    let fps_str = fps
        .filter(|f| f.is_finite() && *f > 0.0)
        .map(|f| format!("{} fps", f.round() as u32));
    match (res, fps_str) {
        (Some(r), Some(f)) => parts.push(format!("{r} at {f}")),
        (Some(r), None) => parts.push(r),
        (None, Some(f)) => parts.push(f),
        (None, None) => {}
    }

    let detail = if parts.is_empty() {
        "Stream connected".to_string()
    } else {
        parts.join(", ")
    };
    (title, detail)
}

/// Builds the title and detail for a finished stream entry.
pub fn format_stream_finished(
    game_title: &str,
    duration_secs: i64,
    device: &str,
    route: LiveRoute,
    bitrate_kbps: Option<u32>,
    fps: Option<f64>,
) -> (String, String) {
    let game = non_empty_or(game_title, "Stream");
    let mins = (duration_secs.max(0) + 30) / 60;
    let title = format!("Finished {mins} min stream of {game}");

    let mut parts = Vec::new();
    let dev = device.trim();
    if !dev.is_empty() {
        parts.push(dev.to_string());
    }
    if route != LiveRoute::Unknown {
        parts.push(route_label(route).to_string());
    }
    if let Some(kbps) = bitrate_kbps.filter(|b| *b > 0) {
        parts.push(format!("{:.1} Mbps", f64::from(kbps) / 1000.0));
    }
    if let Some(f) = fps.filter(|f| f.is_finite() && *f > 0.0) {
        parts.push(format!("{} fps", f.round() as u32));
    }

    let detail = if parts.is_empty() {
        "Stream ended".to_string()
    } else {
        parts.join(", ")
    };
    (title, detail)
}

/// Builds the title and detail for a newly found game.
pub fn format_found_game(title_raw: &str, store_label: Option<&str>) -> (String, String) {
    let game = non_empty_or(title_raw, "New game");
    let title = format!("Found new game: {game}");
    let detail = match store_label.map(str::trim).filter(|s| !s.is_empty()) {
        Some(store) => format!("Detected in {store}"),
        None => "Ready to add to your library".to_string(),
    };
    (title, detail)
}

/// Builds the title and detail for a game added to the library.
pub fn format_added_game(title_raw: &str) -> (String, String) {
    let game = non_empty_or(title_raw, "Game");
    (
        format!("Added {game} to library"),
        "Ready to play and stream".to_string(),
    )
}

/// Builds the title and detail for a message sent from PC to a device.
pub fn format_sent_message(to_device: &str, text: &str) -> (String, String) {
    let dev = non_empty_or(to_device, "device");
    (format!("Sent message to {dev}"), text.trim().to_string())
}

fn non_empty_or<'a>(raw: &'a str, fallback: &'a str) -> &'a str {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        fallback
    } else {
        trimmed
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stream_started_matches_mockup_wording() {
        let (title, detail) = format_stream_started(
            "Elden Ring",
            "Pixel 9",
            LiveRoute::Home,
            Some(2560),
            Some(1440),
            Some(120.0),
        );
        assert_eq!(title, "Started streaming Elden Ring on Pixel 9");
        assert_eq!(detail, "Home Wi-Fi, 1440p at 120 fps");

        let (title_min, detail_min) =
            format_stream_started("Desktop", "", LiveRoute::Unknown, None, None, None);
        assert_eq!(title_min, "Started streaming Desktop");
        assert_eq!(detail_min, "Stream connected");
    }

    #[test]
    fn stream_finished_matches_mockup_wording() {
        let (title, detail) = format_stream_finished(
            "Black Myth: Wukong",
            2520,
            "Living Room TV",
            LiveRoute::Away,
            Some(42600),
            Some(120.0),
        );
        assert_eq!(title, "Finished 42 min stream of Black Myth: Wukong");
        assert_eq!(detail, "Living Room TV, Away, 42.6 Mbps, 120 fps");
    }

    #[test]
    fn game_and_message_text_match_mockup_wording() {
        let (ft, fd) = format_found_game("Hades II", Some("Steam"));
        assert_eq!(ft, "Found new game: Hades II");
        assert_eq!(fd, "Detected in Steam");

        let (mt, md) = format_sent_message("Pixel 9", "Dinner is ready");
        assert_eq!(mt, "Sent message to Pixel 9");
        assert_eq!(md, "Dinner is ready");
    }
}
