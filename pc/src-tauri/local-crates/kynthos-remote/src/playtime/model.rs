//! Data types and constants for PC playtime tracking.

use chrono::{DateTime, Local, SecondsFormat};
use serde::{Deserialize, Serialize};
use specta::Type;
use std::collections::BTreeMap;

/// Minimum session length in seconds (sessions under 2 minutes are ignored).
pub const MIN_SESSION_SECS: i64 = 120;

/// How many days of finished sessions to retain on disk.
pub const KEEP_DAYS: i64 = 400;

/// How a game session was played.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum PlaySource {
    Stream,
    Desk,
}

/// One finished play session stored in local time.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PlaytimeSession {
    pub game_key: String,
    pub name: String,
    /// Local start timestamp (RFC 3339 with offset).
    pub start: String,
    /// Local end timestamp (RFC 3339 with offset).
    pub end: String,
    pub source: PlaySource,
}

/// An in-progress play session persisted so restarts do not double count.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct OpenSession {
    pub game_key: String,
    pub name: String,
    pub start: String,
    pub last_seen: String,
    pub source: PlaySource,
}

/// On-disk JSON payload for playtime history and any open session.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct PlaytimeData {
    pub sessions: Vec<PlaytimeSession>,
    pub open: Option<OpenSession>,
    /// Start of the first session ever recorded; kept when old sessions are dropped.
    pub first_recorded: Option<String>,
    /// Totals of the sessions dropped for their age, by game key.
    pub pruned: BTreeMap<String, PrunedTotal>,
    /// Games left open by an ended stream, and when it ended (kept across restarts).
    pub left_open: BTreeMap<String, String>,
}

/// What is kept of a game's dropped sessions.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct PrunedTotal {
    pub seconds: i64,
    pub last_end: String,
}

/// Summary range accepted by `/pc/playtime/summary` and `playtime_summary`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "snake_case")]
pub enum SummaryRange {
    Week,
    Month,
    LastMonth,
}

impl SummaryRange {
    /// Parses `"week"`, `"month"`, or `"last_month"` into a `SummaryRange`.
    pub fn parse(raw: &str) -> Result<Self, String> {
        match raw.trim() {
            "week" => Ok(Self::Week),
            "month" => Ok(Self::Month),
            "last_month" => Ok(Self::LastMonth),
            _ => Err("Use week, month, or last_month for the range.".to_string()),
        }
    }
}

/// Per-game playtime totals within a summary range.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct GamePlaytime {
    pub game_key: String,
    pub name: String,
    pub minutes: u64,
    pub stream_minutes: u64,
}

/// Per-day playtime total within a summary range.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct DayPlaytime {
    pub date: String,
    pub minutes: u64,
    /// Key of the game played longest that day; none when nothing was played.
    #[serde(default)]
    pub top_game: Option<String>,
}

/// Response for `GET /pc/playtime/summary` and `playtime_summary`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct PlaytimeSummary {
    pub range: SummaryRange,
    pub total_minutes: u64,
    pub total_stream_minutes: u64,
    pub per_game: Vec<GamePlaytime>,
    pub per_day: Vec<DayPlaytime>,
}

/// Response for `GET /pc/playtime/game` and `playtime_game`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct PlaytimeGameInfo {
    pub game_key: String,
    pub minutes_month: u64,
    pub last_played: Option<String>,
}

/// Formats a local timestamp as RFC 3339 with the local offset.
pub fn format_local(dt: DateTime<Local>) -> String {
    dt.to_rfc3339_opts(SecondsFormat::Secs, false)
}

/// Parses an RFC 3339 timestamp string into `chrono::Local`.
pub fn parse_local(raw: &str) -> Option<DateTime<Local>> {
    DateTime::parse_from_rfc3339(raw.trim())
        .ok()
        .map(|dt| dt.with_timezone(&Local))
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::TimeZone;

    #[test]
    fn summary_range_parses_only_contract_values() {
        assert_eq!(SummaryRange::parse("week"), Ok(SummaryRange::Week));
        assert_eq!(SummaryRange::parse("month"), Ok(SummaryRange::Month));
        assert_eq!(
            SummaryRange::parse("last_month"),
            Ok(SummaryRange::LastMonth)
        );
        assert_eq!(SummaryRange::parse(" month "), Ok(SummaryRange::Month));
        assert!(SummaryRange::parse("").is_err());
        assert!(SummaryRange::parse("year").is_err());
    }

    #[test]
    fn local_timestamps_round_trip_with_offset() {
        let naive = chrono::NaiveDate::from_ymd_opt(2026, 12, 17)
            .unwrap()
            .and_hms_opt(19, 12, 41)
            .unwrap();
        let dt = Local.from_local_datetime(&naive).earliest().unwrap();
        let formatted = format_local(dt);
        assert!(formatted.starts_with("2026-12-17T19:12:41"));
        assert!(!formatted.ends_with('Z') || dt.offset().local_minus_utc() == 0);
        assert_eq!(parse_local(&formatted), Some(dt));
        assert_eq!(parse_local("not a timestamp"), None);
    }
}
