//! What the latest history poll saw, kept apart from the stored history. A
//! game can keep running on the PC with nobody connected (the phone left the
//! stream): history ends the session then, but `/session` still reports the
//! game so the phone keeps its LIVE badge and Resume button.

use crate::history::{GAP, History, Session};
use crate::profile::Orientation;
use crate::screen_guard::{Inputs, screen_lost};
use crate::service::CurrentSession;
use chrono::{DateTime, Utc};
use serde_json::{Value, json};

/// Event sent to devices when the running app or the connected clients change.
pub const SESSION_CHANGED: &str = "session::changed";

/// One poll: what runs on the PC and who is connected.
#[derive(Debug, Clone, PartialEq)]
pub struct Live {
    pub at: DateTime<Utc>,
    /// Apollo's `current_app`; empty when nothing runs.
    pub app_uuid: String,
    pub app_name: String,
    pub orientation: Orientation,
    /// Sorted, so polls compare equal whatever order Apollo lists them in.
    pub connected: Vec<String>,
    /// First poll in this Kynthos run that saw this app running.
    pub running_since: DateTime<Utc>,
    /// The host's pause flag; `None` when the host did not say (older token, error).
    pub paused: Option<bool>,
    /// What the stream guard saw (see screen_guard.rs); `None` when unknown.
    pub guard: Option<Inputs>,
}

impl Live {
    /// This poll with what the host said about pausing and what the stream guard saw.
    pub fn with_guard(self, paused: Option<bool>, guard: Option<Inputs>) -> Live {
        Live {
            paused,
            guard,
            ..self
        }
    }

    /// The poll after `prev`.
    pub fn next(
        prev: Option<&Live>,
        now: DateTime<Utc>,
        app_uuid: &str,
        app_name: &str,
        orientation: Orientation,
        connected: &[String],
    ) -> Live {
        let mut connected = connected.to_vec();
        connected.sort();
        connected.dedup();
        let running_since = prev
            .filter(|p| !app_uuid.is_empty() && p.app_uuid == app_uuid)
            .map_or(now, |p| p.running_since);
        Live {
            at: now,
            app_uuid: app_uuid.to_string(),
            app_name: app_name.to_string(),
            orientation,
            connected,
            running_since,
            paused: None,
            guard: None,
        }
    }

    pub fn running(&self) -> bool {
        !self.app_uuid.is_empty()
    }

    /// True when the running app or the connected clients differ from `prev`
    /// (no earlier poll counts as nothing running, nobody connected).
    pub fn changed_from(&self, prev: Option<&Live>) -> bool {
        match prev {
            Some(p) => p.app_uuid != self.app_uuid || p.connected != self.connected,
            None => self.running() || !self.connected.is_empty(),
        }
    }

    /// The history session of this run of the app: the open one, or the
    /// latest one that ended while it was already running.
    fn history_session<'a>(&self, history: &'a History) -> Option<&'a Session> {
        history
            .sessions
            .iter()
            .rev()
            .find(|s| s.app_uuid == self.app_uuid)
            .filter(|s| !s.ended || s.last_seen + GAP >= self.running_since)
    }

    /// The connected device, else the one that last streamed this app.
    fn device(&self, history: &History) -> String {
        if let Some(open) = history
            .open()
            .filter(|s| s.app_uuid == self.app_uuid && self.connected.contains(&s.device))
        {
            return open.device.clone();
        }
        if let Some(first) = self.connected.first() {
            return first.clone();
        }
        history
            .sessions
            .iter()
            .rev()
            .find(|s| s.app_uuid == self.app_uuid)
            .map(|s| s.device.clone())
            .unwrap_or_default()
    }

    /// What `/session` reports: the running app, connected or not. `None`
    /// when nothing runs, or the last poll is too old to trust.
    pub fn session(&self, history: &History, now: DateTime<Utc>) -> Option<CurrentSession> {
        if !self.running() || now - self.at > GAP {
            return None;
        }
        let (orientation, started_at, seconds) = match self.history_session(history) {
            Some(s) => (s.orientation, s.started_at, s.seconds()),
            None => (
                self.orientation,
                self.running_since,
                (self.at - self.running_since).num_seconds().max(0),
            ),
        };
        Some(CurrentSession {
            app_uuid: self.app_uuid.clone(),
            app_name: self.app_name.clone(),
            device: self.device(history),
            orientation,
            started_at: started_at.to_rfc3339(),
            seconds,
            connected: !self.connected.is_empty(),
            paused: self.paused,
            screen_lost: self.guard.map(|inputs| screen_lost(&inputs, now - self.at)),
        })
    }

    /// The `session::changed` payload; `{}` when nothing runs.
    pub fn event(&self, history: &History) -> Value {
        if !self.running() {
            return json!({});
        }
        json!({
            "app_uuid": self.app_uuid,
            "app_name": self.app_name,
            "device": self.device(history),
            "connected": !self.connected.is_empty(),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::history::Observation;
    use chrono::Duration;

    fn t(min: i64) -> DateTime<Utc> {
        DateTime::parse_from_rfc3339("2026-10-01T20:00:00Z")
            .unwrap()
            .with_timezone(&Utc)
            + Duration::minutes(min)
    }

    /// One poll, applied to history and to the live state like the service does.
    fn poll(h: &mut History, prev: Option<&Live>, min: i64, app: &str, connected: &[&str]) -> Live {
        let connected: Vec<String> = connected.iter().map(|s| s.to_string()).collect();
        let name = if app.is_empty() { "" } else { "Elden Ring" };
        h.observe(&Observation {
            now: t(min),
            app_uuid: app,
            app_name: name,
            connected: &connected,
            orientation: Orientation::Portrait,
        });
        Live::next(prev, t(min), app, name, Orientation::Landscape, &connected)
    }

    /// A poll every minute from `from` to `to`, like the real one (every 10 s).
    fn polls(
        h: &mut History,
        mut prev: Option<Live>,
        from: i64,
        to: i64,
        app: &str,
        connected: &[&str],
    ) -> Live {
        for m in from..=to {
            prev = Some(poll(h, prev.as_ref(), m, app, connected));
        }
        prev.unwrap()
    }

    #[test]
    fn a_connected_stream_is_reported_as_connected() {
        let mut h = History::default();
        let b = polls(&mut h, None, 0, 5, "ER", &["Test phone"]);
        let s = b.session(&h, t(5)).unwrap();
        assert!(s.connected);
        assert_eq!(s.device, "Test phone");
        assert_eq!(s.app_name, "Elden Ring");
        assert_eq!(s.seconds, 5 * 60);
        assert_eq!(s.started_at, t(0).to_rfc3339());
        assert_eq!(s.orientation, Orientation::Portrait);
    }

    #[test]
    fn a_game_left_running_after_the_phone_leaves_is_still_reported() {
        let mut h = History::default();
        let b = polls(&mut h, None, 0, 10, "ER", &["Test phone"]);
        let c = poll(&mut h, Some(&b), 11, "ER", &[]);
        // History still ends the stream when nobody is connected.
        assert!(h.open().is_none());
        assert_eq!(h.sessions.len(), 1);
        let s = c.session(&h, t(11)).unwrap();
        assert!(!s.connected);
        assert_eq!(s.device, "Test phone");
        assert_eq!(s.started_at, t(0).to_rfc3339());
        assert_eq!(s.seconds, 10 * 60);
    }

    #[test]
    fn a_game_never_streamed_this_run_uses_when_it_was_first_seen() {
        let mut h = History::default();
        // An old stream of the same app, long before this run.
        polls(&mut h, None, -600, -590, "ER", &["Living room TV"]);
        poll(&mut h, None, -589, "", &[]);
        let b = polls(&mut h, None, 0, 3, "ER", &[]);
        let s = b.session(&h, t(3)).unwrap();
        assert!(!s.connected);
        assert_eq!(s.device, "Living room TV");
        assert_eq!(s.started_at, t(0).to_rfc3339());
        assert_eq!(s.seconds, 3 * 60);
        assert_eq!(s.orientation, Orientation::Landscape);
    }

    #[test]
    fn nothing_running_or_a_stale_poll_is_no_session() {
        let mut h = History::default();
        let idle = poll(&mut h, None, 0, "", &[]);
        assert!(idle.session(&h, t(0)).is_none());
        let running = poll(&mut h, Some(&idle), 1, "ER", &[]);
        assert!(running.session(&h, t(1)).is_some());
        assert!(running.session(&h, t(10)).is_none());
    }

    #[test]
    fn changes_are_the_app_or_the_connected_set_only() {
        let mut h = History::default();
        let idle = poll(&mut h, None, 0, "", &[]);
        assert!(!idle.changed_from(None));
        let a = poll(
            &mut h,
            Some(&idle),
            1,
            "ER",
            &["Test phone", "Living room TV"],
        );
        assert!(a.changed_from(Some(&idle)));
        // Same clients in another order, a minute later: no change.
        let b = poll(&mut h, Some(&a), 2, "ER", &["Living room TV", "Test phone"]);
        assert!(!b.changed_from(Some(&a)));
        let c = poll(&mut h, Some(&b), 3, "ER", &["Living room TV"]);
        assert!(c.changed_from(Some(&b)));
        let d = poll(&mut h, Some(&c), 4, "Sekiro", &["Living room TV"]);
        assert!(d.changed_from(Some(&c)));
        assert!(poll(&mut h, None, 5, "ER", &[]).changed_from(None));
    }

    #[test]
    fn the_event_names_the_app_device_and_connection() {
        let mut h = History::default();
        let a = poll(&mut h, None, 0, "ER", &["Test phone"]);
        assert_eq!(
            a.event(&h),
            json!({
                "app_uuid": "ER",
                "app_name": "Elden Ring",
                "device": "Test phone",
                "connected": true,
            })
        );
        let b = poll(&mut h, Some(&a), 1, "ER", &[]);
        assert_eq!(b.event(&h)["connected"], json!(false));
        assert_eq!(b.event(&h)["device"], json!("Test phone"));
        let c = poll(&mut h, Some(&b), 2, "", &[]);
        assert_eq!(c.event(&h), json!({}));
        assert!(c.session(&h, t(2)).is_none());
    }

    #[test]
    fn the_session_carries_the_pause_flag_and_the_guard_verdict() {
        use crate::screen_guard::{DisplayState, Streak};
        let h = History::default();
        let gone = DisplayState {
            driver_installed: true,
            monitor_present: false,
        };
        let streak = Streak::default()
            .after(t(0), true)
            .after(t(0) + Duration::seconds(10), true);
        let inputs = Inputs {
            paused: true,
            app_running: true,
            client_connected: false,
            display: Some(gone),
            streak,
            seen_attached: true,
        };
        let base = Live::next(None, t(0), "ER", "Elden Ring", Orientation::Landscape, &[]);
        let plain = base.session(&h, t(0)).unwrap();
        assert_eq!((plain.paused, plain.screen_lost), (None, None));
        let lost = base.clone().with_guard(Some(true), Some(inputs));
        let s = lost.session(&h, t(0)).unwrap();
        assert_eq!((s.paused, s.screen_lost), (Some(true), Some(true)));
        // Past the gap the poll is stale: no session at all.
        assert!(lost.session(&h, t(3)).is_none());
    }

    #[test]
    fn running_since_resets_when_the_app_changes() {
        let a = Live::next(None, t(0), "ER", "Elden Ring", Orientation::Landscape, &[]);
        let b = Live::next(
            Some(&a),
            t(5),
            "ER",
            "Elden Ring",
            Orientation::Landscape,
            &[],
        );
        assert_eq!(b.running_since, t(0));
        let c = Live::next(
            Some(&b),
            t(6),
            "Sekiro",
            "Sekiro",
            Orientation::Landscape,
            &[],
        );
        assert_eq!(c.running_since, t(6));
    }
}
