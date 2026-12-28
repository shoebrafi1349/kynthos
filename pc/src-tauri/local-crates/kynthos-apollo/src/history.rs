//! Stream history, from Apollo itself: every 10 seconds Kynthos asks Apollo
//! which app is running (`current_app`) and which clients are connected, and
//! turns that into sessions: app, device, shape, start and end. This feeds
//! "Continue playing", last played, playtime and "Most played" on the phone,
//! the widgets and the TV.

use crate::profile::Orientation;
use chrono::{DateTime, Duration, Utc};
use serde::{Deserialize, Serialize};
use specta::Type;
use std::collections::HashMap;
use std::path::PathBuf;

/// Sessions kept on disk; older ones are dropped.
const MAX_ENTRIES: usize = 2000;
/// A session not seen for this long (Kynthos was closed, the PC slept) is
/// ended at the last time it was seen.
pub const GAP: Duration = Duration::minutes(2);

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
pub struct Session {
    pub app_uuid: String,
    pub app_name: String,
    pub device: String,
    pub orientation: Orientation,
    pub started_at: DateTime<Utc>,
    /// Last poll that saw it running; also its end once closed.
    pub last_seen: DateTime<Utc>,
    pub ended: bool,
}

impl Session {
    pub fn seconds(&self) -> i64 {
        (self.last_seen - self.started_at).num_seconds().max(0)
    }
}

/// What one poll changed (see `History::observe_events`).
#[derive(Debug, Clone, PartialEq)]
pub enum SessionEvent {
    Started(Session),
    Ended(Session),
}

/// Per-app totals for library cards and widgets.
#[derive(Debug, Clone, PartialEq, Serialize, Type)]
pub struct AppStats {
    pub app_uuid: String,
    pub app_name: String,
    pub plays: u32,
    pub total_seconds: i64,
    pub last_played: DateTime<Utc>,
    pub last_device: String,
}

#[derive(Debug, Default, Serialize, Deserialize)]
pub struct History {
    #[serde(default)]
    pub sessions: Vec<Session>,
}

pub fn store_path() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id())
        .join("apollo")
        .join("history.json")
}

/// What one poll saw.
pub struct Observation<'a> {
    pub now: DateTime<Utc>,
    /// Apollo's `current_app`; empty when nothing runs.
    pub app_uuid: &'a str,
    pub app_name: &'a str,
    pub connected: &'a [String],
    pub orientation: Orientation,
}

impl History {
    pub fn load() -> Self {
        std::fs::read(store_path())
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default()
    }

    pub fn save(&self) -> std::io::Result<()> {
        let path = store_path();
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let tmp = path.with_extension("json.new");
        std::fs::write(&tmp, serde_json::to_vec_pretty(self)?)?;
        std::fs::rename(tmp, path)
    }

    pub fn open(&self) -> Option<&Session> {
        self.sessions.last().filter(|s| !s.ended)
    }

    /// Applies one poll. Returns true when something changed worth saving
    /// (a session started or ended); a running session's `last_seen` is
    /// updated in memory every time.
    pub fn observe(&mut self, o: &Observation) -> bool {
        !self.observe_events(o).is_empty()
    }

    /// Applies one poll and says what happened: a session ended (at the last time it was seen), a new one
    /// started, or both. A running session's `last_seen` is updated in memory and reported as nothing.
    pub fn observe_events(&mut self, o: &Observation) -> Vec<SessionEvent> {
        let streaming = !o.app_uuid.is_empty() && !o.connected.is_empty();
        let mut events = Vec::new();

        if let Some(open) = self.sessions.last_mut().filter(|s| !s.ended) {
            let stale = o.now - open.last_seen > GAP;
            let same =
                streaming && open.app_uuid == o.app_uuid && o.connected.contains(&open.device);
            if stale || !same {
                // Ended at the last time it was seen running.
                open.ended = true;
                events.push(SessionEvent::Ended(open.clone()));
            } else {
                open.last_seen = o.now;
                return events;
            }
        }

        if streaming {
            let session = Session {
                app_uuid: o.app_uuid.to_string(),
                app_name: o.app_name.to_string(),
                device: o.connected[0].clone(),
                orientation: o.orientation,
                started_at: o.now,
                last_seen: o.now,
                ended: false,
            };
            events.push(SessionEvent::Started(session.clone()));
            self.sessions.push(session);
        }
        if self.sessions.len() > MAX_ENTRIES {
            let excess = self.sessions.len() - MAX_ENTRIES;
            self.sessions.drain(..excess);
        }
        events
    }

    /// The session running now, if any.
    pub fn open_session(&self) -> Option<&Session> {
        self.sessions.last().filter(|s| !s.ended)
    }

    /// Newest first.
    pub fn recent(&self, limit: usize) -> Vec<Session> {
        self.sessions.iter().rev().take(limit).cloned().collect()
    }

    /// Totals per app, most recently played first.
    pub fn stats(&self) -> Vec<AppStats> {
        let mut by_app: HashMap<&str, AppStats> = HashMap::new();
        for s in &self.sessions {
            let entry = by_app.entry(&s.app_uuid).or_insert_with(|| AppStats {
                app_uuid: s.app_uuid.clone(),
                app_name: s.app_name.clone(),
                plays: 0,
                total_seconds: 0,
                last_played: s.last_seen,
                last_device: s.device.clone(),
            });
            entry.plays += 1;
            entry.total_seconds += s.seconds();
            if s.last_seen >= entry.last_played {
                entry.last_played = s.last_seen;
                entry.last_device = s.device.clone();
                entry.app_name = s.app_name.clone();
            }
        }
        let mut stats: Vec<AppStats> = by_app.into_values().collect();
        stats.sort_by_key(|s| std::cmp::Reverse(s.last_played));
        stats
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn t(min: i64) -> DateTime<Utc> {
        DateTime::parse_from_rfc3339("2026-10-01T20:00:00Z")
            .unwrap()
            .with_timezone(&Utc)
            + Duration::minutes(min)
    }

    fn see(h: &mut History, min: i64, app: &str, connected: &[&str]) -> bool {
        let connected: Vec<String> = connected.iter().map(|s| s.to_string()).collect();
        h.observe(&Observation {
            now: t(min),
            app_uuid: app,
            app_name: if app.is_empty() { "" } else { "Elden Ring" },
            connected: &connected,
            orientation: Orientation::Landscape,
        })
    }

    #[test]
    fn a_stream_becomes_one_session_with_its_length() {
        let mut h = History::default();
        assert!(see(&mut h, 0, "ER", &["Test phone"]));
        for m in 1..=30 {
            assert!(!see(&mut h, m, "ER", &["Test phone"]));
        }
        assert!(see(&mut h, 31, "", &[]));
        assert_eq!(h.sessions.len(), 1);
        let s = &h.sessions[0];
        assert!(s.ended);
        assert_eq!(s.device, "Test phone");
        assert_eq!(s.seconds(), 30 * 60);
    }

    #[test]
    fn switching_device_or_app_starts_a_new_session() {
        let mut h = History::default();
        see(&mut h, 0, "ER", &["Test phone"]);
        see(&mut h, 1, "ER", &["Living room TV"]);
        see(&mut h, 2, "Sekiro", &["Living room TV"]);
        assert_eq!(h.sessions.len(), 3);
        assert_eq!(h.sessions[1].device, "Living room TV");
        assert!(h.sessions[0].ended && h.sessions[1].ended && !h.sessions[2].ended);
    }

    #[test]
    fn a_gap_ends_the_session_at_the_last_sighting() {
        let mut h = History::default();
        for m in 0..=10 {
            see(&mut h, m, "ER", &["Test phone"]);
        }
        // Kynthos was closed for an hour; the app is still running.
        see(&mut h, 70, "ER", &["Test phone"]);
        assert_eq!(h.sessions.len(), 2);
        assert_eq!(h.sessions[0].seconds(), 10 * 60);
        assert!(!h.sessions[1].ended);
    }

    #[test]
    fn an_app_running_with_nobody_connected_is_not_a_session() {
        let mut h = History::default();
        assert!(!see(&mut h, 0, "ER", &[]));
        assert!(h.sessions.is_empty());
    }

    #[test]
    fn stats_add_up_per_app_newest_first() {
        let mut h = History::default();
        for m in 0..=20 {
            see(&mut h, m, "ER", &["Test phone"]);
        }
        see(&mut h, 21, "", &[]);
        for m in 30..=40 {
            see(&mut h, m, "Sekiro", &["Living room TV"]);
        }
        let stats = h.stats();
        assert_eq!(stats[0].app_uuid, "Sekiro");
        assert_eq!(stats[1].app_uuid, "ER");
        assert_eq!(stats[1].total_seconds, 20 * 60);
        assert_eq!(stats[1].plays, 1);
    }
}
