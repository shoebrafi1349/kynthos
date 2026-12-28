//! Bridges Tauri events to phones over Server-Sent Events, and keeps the
//! notable ones in a short feed (`GET /notifications`) so a phone that was
//! not listening still hears about them on its next (hourly) check.

use chrono::Utc;
use serde::Serialize;
use std::collections::VecDeque;
use std::sync::{Arc, Mutex};
use tauri::{AppHandle, Listener};
use tokio::sync::broadcast;

/// Events forwarded to phones, by Tauri event name.
const FORWARDED: &[&str] = &[
    "download::job_updated",
    "download::job_completed",
    "download::job_removed",
    "download::attention",
    "ddl::challenge",
    "ddl::challenge_solved",
    "ddl::step",
    "files::received",
    "apollo::added",
    "apollo::needs_exe",
    "inbox::added",
    "downloads::held",
    "library::uninstalled",
    "library::changed",
    // The running game or its connected devices changed; never a notification.
    "session::changed",
    "discovery::updated",
    "discovery::progress",
    "discovery::settings",
    "lights::changed",
    "playtime::changed",
    "stream::live",
    "pc::message",
];

/// Events worth a notification on the phone, also kept in the feed.
const NOTABLE: &[&str] = &[
    "download::job_completed",
    "download::attention",
    "ddl::challenge",
    "apollo::needs_exe",
    "inbox::added",
    "library::update_available",
    "pc::message",
];

/// Feed entries kept.
const FEED_KEEP: usize = 100;

#[derive(Debug, Clone, Serialize)]
pub struct RemoteEvent {
    pub event: String,
    /// The Tauri payload, already JSON.
    pub data: String,
}

/// One notable event. `id` is the time in milliseconds, made unique, so it
/// keeps growing across restarts of the PC and a phone can ask for "after".
#[derive(Debug, Clone, Serialize)]
pub struct FeedItem {
    pub id: i64,
    pub event: String,
    pub data: String,
}

#[derive(Default)]
struct Feed {
    items: VecDeque<FeedItem>,
    last_id: i64,
}

impl Feed {
    fn push(&mut self, event: &str, data: &str) {
        if !NOTABLE.contains(&event) {
            return;
        }
        let id = Utc::now().timestamp_millis().max(self.last_id + 1);
        self.last_id = id;
        self.items.push_back(FeedItem {
            id,
            event: event.to_string(),
            data: data.to_string(),
        });
        while self.items.len() > FEED_KEEP {
            self.items.pop_front();
        }
    }
}

pub struct EventHub {
    tx: broadcast::Sender<RemoteEvent>,
    feed: Arc<Mutex<Feed>>,
}

impl EventHub {
    pub fn new(app: &AppHandle) -> Self {
        // Slow phones miss old progress ticks rather than stalling the sender.
        let (tx, _) = broadcast::channel(256);
        let feed = Arc::new(Mutex::new(Feed::default()));
        for name in FORWARDED {
            let tx = tx.clone();
            let feed = feed.clone();
            let event = name.to_string();
            app.listen_any(*name, move |e| {
                let data = e.payload().to_string();
                if let Ok(mut f) = feed.lock() {
                    f.push(&event, &data);
                }
                let _ = tx.send(RemoteEvent {
                    event: event.clone(),
                    data,
                });
            });
        }
        Self { tx, feed }
    }

    /// Sends an event that does not come from a Tauri event.
    pub fn publish(&self, event: &str, data: String) {
        if let Ok(mut f) = self.feed.lock() {
            f.push(event, &data);
        }
        let _ = self.tx.send(RemoteEvent {
            event: event.to_string(),
            data,
        });
    }

    pub fn subscribe(&self) -> broadcast::Receiver<RemoteEvent> {
        self.tx.subscribe()
    }

    /// Notable events newer than `after` (an id from an earlier answer; 0 for all).
    pub fn feed_after(&self, after: i64) -> Vec<FeedItem> {
        self.feed
            .lock()
            .map(|f| f.items.iter().filter(|i| i.id > after).cloned().collect())
            .unwrap_or_default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_notable_events_enter_the_feed_with_growing_ids() {
        let mut f = Feed::default();
        f.push("download::job_updated", "{}");
        f.push("download::job_completed", r#"{"a":1}"#);
        f.push("inbox::added", r#"{"b":2}"#);
        assert_eq!(f.items.len(), 2);
        assert!(f.items[1].id > f.items[0].id);
        for _ in 0..(FEED_KEEP + 5) {
            f.push("inbox::added", "{}");
        }
        assert_eq!(f.items.len(), FEED_KEEP);
    }

    #[test]
    fn session_changes_reach_devices_but_never_notify() {
        let name = kynthos_apollo::live::SESSION_CHANGED;
        assert!(FORWARDED.contains(&name));
        assert!(!NOTABLE.contains(&name));
        let mut f = Feed::default();
        f.push(name, r#"{"app_uuid":"ER","connected":false}"#);
        assert!(f.items.is_empty());
    }

    #[test]
    fn library_changed_is_forwarded_to_phones() {
        assert!(FORWARDED.contains(&"library::changed"));
        assert!(!NOTABLE.contains(&"library::changed"));
    }

    #[test]
    fn live_and_activity_event_routing_matches_contract() {
        assert!(FORWARDED.contains(&"pc::message"));
        assert!(NOTABLE.contains(&"pc::message"));
        assert!(FORWARDED.contains(&"stream::live"));
        assert!(!NOTABLE.contains(&"stream::live"));
        assert!(!FORWARDED.contains(&"activity::changed"));
        assert!(!NOTABLE.contains(&"activity::changed"));
    }
}
