//! Light signals: hold-until-seen state, seen rules, event producers, and pure helpers.
//!
//! When an enabled signal fires, all visible PC light parts slow-pulse the signal colour
//! (`breathe` at speed 67, brightness 100) until the signal is seen or dismissed.
//!
//! ## What counts as seen
//! 1. The user opens or focuses the PC app window (Tauri main window `Focused(true)` event,
//!    plus window shown transition from hidden or minimized): dismisses all held signals.
//! 2. The phone app requests `GET /api/v1/pc/lights/state?seen=1` (only sent when the user
//!    opens the Lights+ page; plain polls and event refetches stay read-only): dismisses all.
//! 3. `POST /api/v1/pc/lights/signal/dismiss` or Tauri command `lights_dismiss_signal`:
//!    always dismisses all immediately and returns `200 LightsState`.
//!
//! A signal that fired less than 1.5 s ago cannot be dismissed by (1) or (2) (grace window,
//! so the focus event that caused the alert does not clear it). Explicit dismiss (3) always works.
//! If a new signal fires while another is held, the newest signal is shown while earlier ones
//! stay held until dismissal; dismissing clears all held signals. Signals do not fire during the
//! first 20 s after app start.

use super::model::{ActiveSignal, Signal, validate_hex_color};
use super::state::{current_state_async, emit_changed, runtime};
use crate::Shared;
use crate::hw_api::{hw_lights_engine, hw_settings, parse_session};
use crate::pc_live::read_sensors;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tauri::{AppHandle, Listener, Manager, WindowEvent};

/// Grace period during which automatic seen triggers (focus, `?seen=1`) do not clear a signal.
pub const SEEN_GRACE: Duration = Duration::from_millis(1500);
/// Default preview duration (a held signal that auto-dismisses after 2.1 s).
pub const PREVIEW_DURATION: Duration = Duration::from_millis(2100);
/// Startup quiet window where signal producers do not fire.
pub const STARTUP_QUIET: Duration = Duration::from_secs(20);
/// Interval between sensor polls for `pc_hot`.
pub const HOT_POLL_INTERVAL: Duration = Duration::from_secs(30);
/// Minimum cooldown between repeated `pc_hot` fires (10 minutes).
pub const HOT_COOLDOWN: Duration = Duration::from_secs(10 * 60);
/// Temperature threshold in Celsius for `pc_hot`.
pub const HOT_THRESHOLD_C: f32 = 85.0;


#[derive(Debug, Clone, PartialEq, Eq)]
struct HeldEntry {
    active: ActiveSignal,
    fired_at: Instant,
    expires_at: Option<Instant>,
    seq: u64,
    session_id: Option<String>,
}

/// Time-injectable store of held signals and short-lived previews.
#[derive(Debug, Default)]
pub struct SignalHold {
    entries: Vec<HeldEntry>,
    next_seq: u64,
}

impl SignalHold {
    /// Removes any preview entries whose expiry has passed at `now`. Returns whether any were removed.
    pub fn prune_expired(&mut self, now: Instant) -> bool {
        let before = self.entries.len();
        self.entries
            .retain(|e| e.expires_at.is_none_or(|exp| now < exp));
        self.entries.len() != before
    }

    /// Holds a real signal until seen or dismissed. Replaces any prior entry for the same signal id.
    pub fn hold(&mut self, sig: &Signal, now: Instant, now_unix_ms: u64) -> u64 {
        self.hold_with_session(sig, None, now, now_unix_ms)
    }

    /// Holds a real signal, optionally tagged with a `session_id`, until seen or dismissed.
    /// Replaces any prior entry for the same signal id.
    pub fn hold_with_session(
        &mut self,
        sig: &Signal,
        session_id: Option<&str>,
        now: Instant,
        now_unix_ms: u64,
    ) -> u64 {
        self.prune_expired(now);
        self.entries.retain(|e| e.active.id != sig.id);
        let seq = self.next_seq;
        self.next_seq = self.next_seq.saturating_add(1);
        let color = validate_hex_color(&sig.color).unwrap_or_else(|_| "#FFFFFF".to_string());
        let session_id = normalize_session_id(session_id).map(str::to_string);
        self.entries.push(HeldEntry {
            active: ActiveSignal {
                id: sig.id.clone(),
                name: sig.name.clone(),
                color,
                since_ms: now_unix_ms,
            },
            fired_at: now,
            expires_at: None,
            seq,
            session_id,
        });
        seq
    }

    /// Holds a preview signal that auto-dismisses after `duration`.
    pub fn preview(
        &mut self,
        sig: &Signal,
        duration: Duration,
        now: Instant,
        now_unix_ms: u64,
    ) -> u64 {
        self.prune_expired(now);
        self.entries
            .retain(|e| !(e.active.id == sig.id && e.expires_at.is_some()));
        let seq = self.next_seq;
        self.next_seq = self.next_seq.saturating_add(1);
        let color = validate_hex_color(&sig.color).unwrap_or_else(|_| "#FFFFFF".to_string());
        self.entries.push(HeldEntry {
            active: ActiveSignal {
                id: sig.id.clone(),
                name: sig.name.clone(),
                color,
                since_ms: now_unix_ms,
            },
            fired_at: now,
            expires_at: Some(now + duration),
            seq,
            session_id: None,
        });
        seq
    }

    /// Expires a preview entry if its deadline has passed at `now`.
    /// Returns `true` when at least one expired preview was removed.
    pub fn expire_preview(&mut self, _token: u64, now: Instant) -> bool {
        self.prune_expired(now)
    }

    /// Returns the newest active signal (pruning expired previews first).
    pub fn newest(&mut self, now: Instant) -> Option<ActiveSignal> {
        self.prune_expired(now);
        self.entries
            .iter()
            .max_by_key(|e| (e.active.since_ms, e.seq))
            .map(|e| e.active.clone())
    }

    /// Automatic seen trigger (window focus/show or phone `?seen=1`).
    /// Clears all held signals unless any held signal is still inside the 1.5 s grace window.
    /// Returns `true` when held signals were cleared.
    pub fn seen(&mut self, now: Instant) -> bool {
        self.prune_expired(now);
        if self.entries.is_empty() {
            return false;
        }
        if self
            .entries
            .iter()
            .any(|e| within_grace(e.fired_at, now, SEEN_GRACE))
        {
            return false;
        }
        self.entries.clear();
        true
    }

    /// Explicit dismiss: always clears all held signals regardless of grace.
    /// Returns `true` when at least one entry was cleared.
    pub fn dismiss_all(&mut self, now: Instant) -> bool {
        self.prune_expired(now);
        if self.entries.is_empty() {
            return false;
        }
        self.entries.clear();
        true
    }

}

/// Returns `true` while `now` is strictly less than `grace` after `fired_at`.
pub fn within_grace(fired_at: Instant, now: Instant, grace: Duration) -> bool {
    now.saturating_duration_since(fired_at) < grace
}

/// Returns `true` once `STARTUP_QUIET` (20 s) has elapsed since `started_at`.
pub fn past_startup_quiet(started_at: Instant, now: Instant) -> bool {
    now.saturating_duration_since(started_at) >= STARTUP_QUIET
}

/// Pure temperature and 10-minute cooldown check for `pc_hot`.
pub fn should_fire_hot(
    temps: (Option<f32>, Option<f32>),
    last_fired: Option<Instant>,
    now: Instant,
) -> bool {
    let is_hot = temps.0.is_some_and(|c| c >= HOT_THRESHOLD_C)
        || temps.1.is_some_and(|g| g >= HOT_THRESHOLD_C);
    if !is_hot {
        return false;
    }
    match last_fired {
        None => true,
        Some(prev) => now.saturating_duration_since(prev) >= HOT_COOLDOWN,
    }
}

/// Pure transition check for `stream_joined` (`connected` changed from `false` to `true`).
pub fn joined(before_connected: bool, now_connected: bool) -> bool {
    !before_connected && now_connected
}

/// Returns the enabled `Signal` definition when past startup quiet and enabled; `None` otherwise.
pub fn resolve_fireable_signal<'a>(
    signals: &'a [Signal],
    id: &str,
    started_at: Instant,
    now: Instant,
) -> Option<&'a Signal> {
    if !past_startup_quiet(started_at, now) {
        return None;
    }
    signals.iter().find(|s| s.id == id && s.enabled)
}

fn normalize_session_id(raw: Option<&str>) -> Option<&str> {
    raw.map(str::trim).filter(|s| !s.is_empty())
}


/// Current unix epoch milliseconds (clamped at 0).
pub fn unix_now_ms() -> u64 {
    u64::try_from(chrono::Utc::now().timestamp_millis()).unwrap_or(0)
}

static STARTED: AtomicBool = AtomicBool::new(false);

fn wake_and_emit(shared: &Shared) {
    hw_lights_engine().wake_now();
    let shared = shared.clone();
    tauri::async_runtime::spawn(async move {
        if let Ok(st) = current_state_async().await {
            emit_changed(&shared, &st);
        }
    });
}

fn trigger_signal_for_session(
    shared: &Shared,
    signal_id: &str,
    session_id: Option<&str>,
    started_at: Instant,
) {
    let now = Instant::now();
    let settings = hw_settings();
    let Some(sig) = resolve_fireable_signal(&settings.signals, signal_id, started_at, now).cloned()
    else {
        return;
    };
    runtime().hold_signal_with_session_at(&sig, session_id, now, unix_now_ms());
    wake_and_emit(shared);
}

fn trigger_signal(shared: &Shared, signal_id: &str, started_at: Instant) {
    trigger_signal_for_session(shared, signal_id, None, started_at);
}


fn handle_window_seen(shared: &Shared) {
    if runtime().mark_signals_seen() {
        wake_and_emit(shared);
    }
}

fn is_main_window_shown(app: &AppHandle) -> bool {
    let Some(main) = app.get_webview_window("main") else {
        return false;
    };
    main.is_visible().unwrap_or(false) && !main.is_minimized().unwrap_or(false)
}

/// Spawns signal producers and window-seen watchers once for the running app.
pub fn listen(state: Shared) {
    if STARTED.swap(true, Ordering::AcqRel) {
        return;
    }
    let started_at = Instant::now();

    // 1. Seen trigger: main window focus and window shown transition.
    if let Some(main) = state.app.get_webview_window("main") {
        let shared = state.clone();
        main.on_window_event(move |event| {
            if matches!(event, WindowEvent::Focused(true)) {
                handle_window_seen(&shared);
            }
        });
    }
    {
        let shared = state.clone();
        tauri::async_runtime::spawn(async move {
            let mut was_shown = is_main_window_shown(&shared.app);
            loop {
                tokio::time::sleep(Duration::from_secs(1)).await;
                let shown = is_main_window_shown(&shared.app);
                if !was_shown && shown {
                    handle_window_seen(&shared);
                }
                was_shown = shown;
            }
        });
    }

    // 2. download_done: Tauri event "download::job_completed".
    {
        let shared = state.clone();
        state.app.listen_any("download::job_completed", move |_| {
            trigger_signal(&shared, "download_done", started_at);
        });
    }


    // 4. stream_joined: "session::changed" connected false -> true.
    {
        let shared = state.clone();
        let prev_connected = Arc::new(Mutex::new(false));
        state.app.listen_any("session::changed", move |event| {
            let Some(view) = parse_session(event.payload()) else {
                return;
            };
            let did_join = {
                let mut g = prev_connected.lock().unwrap_or_else(|e| e.into_inner());
                let d = joined(*g, view.connected);
                *g = view.connected;
                d
            };
            if did_join {
                trigger_signal(&shared, "stream_joined", started_at);
            }
        });
    }

    // 5. pc_hot: every 30 s check sensors in spawn_blocking; >= 85.0 C; once per 10 min.
    {
        let shared = state.clone();
        tauri::async_runtime::spawn(async move {
            let mut ticker = tokio::time::interval(HOT_POLL_INTERVAL);
            ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
            let mut last_fired: Option<Instant> = None;
            loop {
                ticker.tick().await;
                let now = Instant::now();
                if !past_startup_quiet(started_at, now) {
                    continue;
                }
                let settings = hw_settings();
                if resolve_fireable_signal(&settings.signals, "pc_hot", started_at, now).is_none() {
                    continue;
                }
                let Ok(sensors) = tokio::task::spawn_blocking(read_sensors).await else {
                    continue;
                };
                let check_now = Instant::now();
                if should_fire_hot(
                    (sensors.cpu_celsius, sensors.gpu_celsius),
                    last_fired,
                    check_now,
                ) {
                    last_fired = Some(check_now);
                    trigger_signal(&shared, "pc_hot", started_at);
                }
            }
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::lights::store::default_signals;

    fn sig(id: &str) -> Signal {
        default_signals().into_iter().find(|s| s.id == id).unwrap()
    }

    #[test]
    fn should_fire_hot_checks_threshold_none_and_ten_minute_cooldown() {
        let t0 = Instant::now();
        assert!(!should_fire_hot((Some(84.9), Some(84.9)), None, t0));
        assert!(!should_fire_hot((None, None), None, t0));
        assert!(should_fire_hot((Some(85.0), None), None, t0));
        assert!(should_fire_hot((None, Some(85.0)), None, t0));
        assert!(should_fire_hot((Some(92.5), Some(60.0)), None, t0));

        // Repeat within 10 minutes is suppressed.
        assert!(!should_fire_hot(
            (Some(90.0), None),
            Some(t0),
            t0 + Duration::from_secs(599)
        ));
        // After 10 minutes it may fire again.
        assert!(should_fire_hot(
            (Some(90.0), None),
            Some(t0),
            t0 + Duration::from_secs(600)
        ));
    }

    #[test]
    fn joined_only_fires_on_false_to_true_transition() {
        assert!(joined(false, true));
        assert!(!joined(false, false));
        assert!(!joined(true, true));
        assert!(!joined(true, false));
    }

    #[test]
    fn grace_window_blocks_seen_under_1500ms_and_allows_explicit_dismiss() {
        let t0 = Instant::now();
        assert!(within_grace(t0, t0, SEEN_GRACE));
        assert!(within_grace(
            t0,
            t0 + Duration::from_millis(1499),
            SEEN_GRACE
        ));
        assert!(!within_grace(
            t0,
            t0 + Duration::from_millis(1500),
            SEEN_GRACE
        ));

        let mut hold = SignalHold::default();
        let s = sig("download_done");
        hold.hold(&s, t0, 1_000);

        // Automatic seen inside 1.5 s does not dismiss.
        assert!(!hold.seen(t0 + Duration::from_millis(1499)));
        assert!(hold.newest(t0 + Duration::from_millis(1499)).is_some());

        // Automatic seen at/after 1.5 s clears all.
        assert!(hold.seen(t0 + Duration::from_millis(1500)));
        assert!(hold.newest(t0 + Duration::from_millis(1500)).is_none());

        // Explicit dismiss always clears even inside grace.
        hold.hold(&s, t0, 2_000);
        assert!(hold.dismiss_all(t0 + Duration::from_millis(10)));
        assert!(hold.newest(t0 + Duration::from_millis(10)).is_none());
    }

    #[test]
    fn newest_wins_and_dismiss_clears_all() {
        let t0 = Instant::now();
        let mut hold = SignalHold::default();
        hold.hold(&sig("download_done"), t0, 10_000);
        hold.hold(&sig("pc_hot"), t0 + Duration::from_millis(50), 10_050);

        let top = hold.newest(t0 + Duration::from_millis(100)).unwrap();
        assert_eq!(top.id, "pc_hot");
        assert_eq!(top.since_ms, 10_050);

        // Even with equal millisecond timestamps, the later fire wins.
        hold.hold(
            &sig("stream_joined"),
            t0 + Duration::from_millis(100),
            10_050,
        );
        let top2 = hold.newest(t0 + Duration::from_millis(100)).unwrap();
        assert_eq!(top2.id, "stream_joined");

        // Dismiss clears all held signals so none remain underneath.
        assert!(hold.dismiss_all(t0 + Duration::from_millis(100)));
        assert!(hold.newest(t0 + Duration::from_millis(100)).is_none());
    }

    #[test]
    fn preview_auto_dismisses_after_2100ms_without_clearing_real_signals() {
        let t0 = Instant::now();
        let mut hold = SignalHold::default();
        let tok = hold.preview(&sig("download_done"), PREVIEW_DURATION, t0, 5_000);

        assert_eq!(
            hold.newest(t0 + Duration::from_millis(2099)).map(|a| a.id),
            Some("download_done".to_string())
        );
        assert!(!hold.expire_preview(tok, t0 + Duration::from_millis(2099)));

        // At 2.1 s, the preview expires.
        assert!(hold.expire_preview(tok, t0 + Duration::from_millis(2100)));
        assert!(hold.newest(t0 + Duration::from_millis(2100)).is_none());

        // A real signal fired underneath survives when an earlier preview expires.
        let tok2 = hold.preview(&sig("download_done"), PREVIEW_DURATION, t0, 6_000);
        hold.hold(
            &sig("stream_joined"),
            t0 + Duration::from_millis(500),
            6_500,
        );
        assert!(hold.expire_preview(tok2, t0 + Duration::from_millis(2100)));
        assert_eq!(
            hold.newest(t0 + Duration::from_millis(2100)).map(|a| a.id),
            Some("stream_joined".to_string())
        );
    }

    #[test]
    fn disabled_signal_and_startup_quiet_never_fire() {
        let t0 = Instant::now();
        let signals = default_signals();
        // `stream_joined` is disabled by default; `download_done` is enabled.
        assert!(
            resolve_fireable_signal(&signals, "download_done", t0, t0 + Duration::from_secs(19))
                .is_none()
        );
        assert!(
            resolve_fireable_signal(&signals, "download_done", t0, t0 + Duration::from_secs(20))
                .is_some()
        );
        assert!(
            resolve_fireable_signal(&signals, "stream_joined", t0, t0 + Duration::from_secs(60))
                .is_none()
        );
        assert!(
            resolve_fireable_signal(&signals, "missing_id", t0, t0 + Duration::from_secs(60))
                .is_none()
        );
    }

}
