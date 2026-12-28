//! In-memory store for live stream reports, LiveView assembly, and expiry watcher.

use super::model::{LiveReport, LiveReportIn, LiveView, merge_live_view};
use crate::Shared;
use chrono::{DateTime, Duration, Local};
use kynthos_apollo::ApolloService;
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use tauri::{AppHandle, Emitter, Listener, Manager};

const SWEEP_INTERVAL: std::time::Duration = std::time::Duration::from_secs(5);
const LAST_KNOWN_TTL_SECS: i64 = 5 * 60;

#[derive(Default)]
pub struct LiveReportStore {
    active: HashMap<String, LiveReport>,
    last_known: HashMap<String, LiveReport>,
}

fn norm_device(name: &str) -> String {
    name.trim().to_ascii_lowercase()
}

impl LiveReportStore {
    pub fn record(&mut self, device: &str, input: LiveReportIn, now: DateTime<Local>) {
        let key = norm_device(device);
        if key.is_empty() {
            return;
        }
        let report = LiveReport::from_input(device, input, now);
        self.last_known.insert(key.clone(), report.clone());
        self.active.insert(key, report);
    }

    pub fn mark_ended(&mut self, device: &str, now: DateTime<Local>) {
        let key = norm_device(device);
        if key.is_empty() {
            return;
        }
        if let Some(mut r) = self.active.remove(&key) {
            r.received_at = now;
            self.last_known.insert(key, r);
        }
    }

    pub fn active_for(&self, device: &str, now: DateTime<Local>) -> Option<LiveReport> {
        let key = norm_device(device);
        self.active.get(&key).filter(|r| r.is_fresh(now)).cloned()
    }

    /// Last stats seen for `device` within a short window, used by activity on stream end.
    pub fn last_known_for(&self, device: &str, now: DateTime<Local>) -> Option<LiveReport> {
        let key = norm_device(device);
        self.active
            .get(&key)
            .or_else(|| self.last_known.get(&key))
            .filter(|r| {
                now.signed_duration_since(r.received_at) <= Duration::seconds(LAST_KNOWN_TTL_SECS)
            })
            .cloned()
    }

    /// Removes active reports older than 15 s; returns true if any expired.
    pub fn prune_expired(&mut self, now: DateTime<Local>) -> bool {
        let before = self.active.len();
        self.active.retain(|_, r| r.is_fresh(now));
        self.last_known.retain(|_, r| {
            now.signed_duration_since(r.received_at) <= Duration::seconds(LAST_KNOWN_TTL_SECS)
        });
        self.active.len() < before
    }
}

static STORE: OnceLock<Mutex<LiveReportStore>> = OnceLock::new();
static STARTED: AtomicBool = AtomicBool::new(false);

fn store() -> &'static Mutex<LiveReportStore> {
    STORE.get_or_init(|| Mutex::new(LiveReportStore::default()))
}

pub fn record_report(device: &str, input: LiveReportIn, now: DateTime<Local>) {
    let mut g = store().lock().unwrap_or_else(|e| e.into_inner());
    g.record(device, input, now);
}

pub fn mark_ended(device: &str, now: DateTime<Local>) {
    let mut g = store().lock().unwrap_or_else(|e| e.into_inner());
    g.mark_ended(device, now);
}

pub fn active_report_for(device: &str, now: DateTime<Local>) -> Option<LiveReport> {
    let g = store().lock().unwrap_or_else(|e| e.into_inner());
    g.active_for(device, now)
}

pub fn last_stats_for(device: &str, now: DateTime<Local>) -> Option<LiveReport> {
    let g = store().lock().unwrap_or_else(|e| e.into_inner());
    g.last_known_for(device, now)
}

pub async fn device_last_ip(state: &Shared, device_name: &str) -> Option<String> {
    let devices = state.devices.lock().await.devices();
    devices
        .iter()
        .find(|d| d.name == device_name)
        .or_else(|| {
            devices
                .iter()
                .find(|d| d.name.eq_ignore_ascii_case(device_name))
        })
        .and_then(|d| d.last_ip.clone())
}

/// Builds the current `LiveView` from Apollo's `CurrentSession`, paired device IP, and latest report.
pub async fn current_live_view(state: &Shared) -> Option<LiveView> {
    let apollo = state.app.try_state::<Arc<ApolloService>>()?.inner().clone();
    let session = apollo.current_session().await?;
    if !session.connected {
        return None;
    }

    let resolved_game = crate::playtime::recorder::resolve_stream_game(
        &state.app,
        &session.app_uuid,
        &session.app_name,
    );
    let cover = if !session.app_uuid.is_empty()
        && apollo.linked_games().await.ok().is_some_and(|games| {
            games
                .into_iter()
                .any(|g| g.link.apollo_uuid == session.app_uuid && g.cover_file.is_some())
        }) {
        Some(format!("/api/v1/covers/{}", session.app_uuid))
    } else {
        None
    };

    let last_ip = device_last_ip(state, &session.device).await;
    let now = Local::now();
    let report = active_report_for(&session.device, now);

    merge_live_view(
        Some(&session),
        resolved_game,
        cover,
        report.as_ref(),
        last_ip.as_deref(),
        now,
    )
}

pub(crate) fn emit_live_event(app: &AppHandle, view: Option<&LiveView>) {
    let payload = match view {
        Some(v) => serde_json::to_value(v).unwrap_or_else(|_| serde_json::json!({})),
        None => serde_json::json!({}),
    };
    let _ = app.emit("stream::live", payload);
}

/// Spawns `session::changed` sync and the 5 s stale-report expiry sweep once.
pub fn spawn(state: Shared) {
    if STARTED.swap(true, Ordering::AcqRel) {
        return;
    }

    {
        let state_ev = state.clone();
        state.app.listen("session::changed", move |event| {
            let parsed = crate::hw_api::parse_session(event.payload());
            let device = serde_json::from_str::<serde_json::Value>(event.payload())
                .ok()
                .and_then(|v| v.get("device").and_then(|d| d.as_str()).map(str::to_string))
                .unwrap_or_default();
            let disconnected = parsed.is_some_and(|p| !p.connected || p.app_uuid.is_empty());
            if disconnected && !device.is_empty() {
                mark_ended(&device, Local::now());
            }
            let s = state_ev.clone();
            tauri::async_runtime::spawn(async move {
                let view = current_live_view(&s).await;
                emit_live_event(&s.app, view.as_ref());
            });
        });
    }

    tauri::async_runtime::spawn(async move {
        let mut ticker = tokio::time::interval(SWEEP_INTERVAL);
        ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        loop {
            ticker.tick().await;
            let expired = {
                let mut g = store().lock().unwrap_or_else(|e| e.into_inner());
                g.prune_expired(Local::now())
            };
            if expired {
                let view = current_live_view(&state).await;
                if view.is_some() {
                    emit_live_event(&state.app, view.as_ref());
                }
            }
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::live::model::LiveRoute;
    use chrono::TimeZone;

    fn at(h: u32, m: u32, s: u32) -> DateTime<Local> {
        let ndt = chrono::NaiveDate::from_ymd_opt(2026, 12, 17)
            .unwrap()
            .and_hms_opt(h, m, s)
            .unwrap();
        Local.from_local_datetime(&ndt).earliest().unwrap()
    }

    #[test]
    fn store_tracks_fresh_expires_after_15s_and_keeps_last_known_after_end() {
        let mut s = LiveReportStore::default();
        s.record(
            "Pixel 9",
            LiveReportIn {
                app: "Elden Ring".into(),
                fps: Some(120.0),
                bitrate_kbps: Some(42600),
                route: Some("home".into()),
                width: Some(2560),
                height: Some(1440),
                ended: false,
            },
            at(18, 0, 0),
        );

        let fresh = s.active_for("pixel 9", at(18, 0, 15)).unwrap();
        assert_eq!(fresh.fps, Some(120.0));
        assert_eq!(fresh.route, Some(LiveRoute::Home));

        // 16 seconds later -> gone from active, pruned.
        assert!(s.active_for("Pixel 9", at(18, 0, 16)).is_none());
        assert!(s.prune_expired(at(18, 0, 16)));
        assert!(!s.prune_expired(at(18, 0, 17)));

        // Still available briefly via last_known_for for activity finish entry.
        assert!(s.last_known_for("Pixel 9", at(18, 0, 20)).is_some());

        // Recording and explicitly ending removes active but preserves last_known_for.
        s.record(
            "Pixel 9",
            LiveReportIn {
                app: "Elden Ring".into(),
                fps: Some(90.0),
                bitrate_kbps: Some(30000),
                route: Some("away".into()),
                width: Some(1920),
                height: Some(1080),
                ended: false,
            },
            at(18, 1, 0),
        );
        s.mark_ended("Pixel 9", at(18, 2, 0));
        assert!(s.active_for("Pixel 9", at(18, 2, 1)).is_none());
        let last = s.last_known_for("Pixel 9", at(18, 2, 5)).unwrap();
        assert_eq!(last.fps, Some(90.0));
        assert_eq!(last.route, Some(LiveRoute::Away));
    }
}
