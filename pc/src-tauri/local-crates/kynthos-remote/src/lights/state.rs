//! Assembles `LightsState`, tracks short-lived signal/find flashes, and resolves for the engine.

use super::cities::find_city;
use super::engine_bridge::{find_part_look, look_to_light_settings};
use super::model::{ActiveSignal, Daylight, GameLightPref, LightsState, Signal, Source};
use super::parts::discover_parts;
use super::resolve::{ResolveContext, SignalFlash, StreamingGameContext, is_manual_valid, resolve};
use super::signals::{SignalHold, unix_now_ms};
use super::sun::{format_hhmm, sun_times_for_city};
use crate::Shared;
use crate::hw_lights::{DiscoveredDevice, Found, Owner, decide_owner};
use crate::hw_settings::{HwSettings, LightSettings};
use chrono::{DateTime, Datelike, NaiveDateTime};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};
use tauri::Emitter;

#[derive(Clone)]
struct ActiveFind {
    part_id: String,
    started: Instant,
    until: Instant,
}

/// In-memory live light overrides (held signals, signal preview, Find it blink, and last emitted source).
#[derive(Default)]
pub struct LightsRuntime {
    signal_hold: Mutex<SignalHold>,
    find_part: Mutex<Option<ActiveFind>>,
    last_source: Mutex<Option<(Source, String)>>,
}

pub fn runtime() -> &'static LightsRuntime {
    static RT: OnceLock<LightsRuntime> = OnceLock::new();
    RT.get_or_init(LightsRuntime::default)
}

impl LightsRuntime {
    pub fn set_signal_flash(&self, sig: &Signal, duration: Duration) {
        let _ = self.set_signal_preview(sig, duration);
    }

    pub fn set_signal_preview(&self, sig: &Signal, duration: Duration) -> u64 {
        let mut g = self.signal_hold.lock().unwrap_or_else(|e| e.into_inner());
        g.preview(sig, duration, Instant::now(), unix_now_ms())
    }

    pub fn expire_signal_preview(&self, token: u64) -> bool {
        let mut g = self.signal_hold.lock().unwrap_or_else(|e| e.into_inner());
        g.expire_preview(token, Instant::now())
    }

    pub fn hold_signal_at(&self, sig: &Signal, now: Instant, now_unix_ms: u64) -> u64 {
        let mut g = self.signal_hold.lock().unwrap_or_else(|e| e.into_inner());
        g.hold(sig, now, now_unix_ms)
    }

    pub fn hold_signal_with_session_at(
        &self,
        sig: &Signal,
        session_id: Option<&str>,
        now: Instant,
        now_unix_ms: u64,
    ) -> u64 {
        let mut g = self.signal_hold.lock().unwrap_or_else(|e| e.into_inner());
        g.hold_with_session(sig, session_id, now, now_unix_ms)
    }



    pub fn active_signal(&self) -> Option<ActiveSignal> {
        let mut g = self.signal_hold.lock().unwrap_or_else(|e| e.into_inner());
        g.newest(Instant::now())
    }

    pub fn mark_signals_seen(&self) -> bool {
        let mut g = self.signal_hold.lock().unwrap_or_else(|e| e.into_inner());
        g.seen(Instant::now())
    }

    pub fn dismiss_signals(&self) -> bool {
        let mut g = self.signal_hold.lock().unwrap_or_else(|e| e.into_inner());
        g.dismiss_all(Instant::now())
    }

    pub fn live_signal_flash(&self) -> Option<SignalFlash> {
        self.active_signal().map(|sig| SignalFlash {
            id: sig.id,
            name: sig.name,
            color: sig.color,
        })
    }

    pub fn set_find_part(&self, part_id: String, duration: Duration) {
        let now = Instant::now();
        let mut g = self.find_part.lock().unwrap_or_else(|e| e.into_inner());
        *g = Some(ActiveFind {
            part_id,
            started: now,
            until: now + duration,
        });
    }

    /// Returns `(part_id, lit_phase)` while a Find it blink is active.
    pub fn live_find_part(&self) -> Option<(String, bool)> {
        let mut g = self.find_part.lock().unwrap_or_else(|e| e.into_inner());
        match g.as_ref() {
            Some(f) if Instant::now() < f.until => {
                let elapsed_ms = f.started.elapsed().as_millis();
                let lit = (elapsed_ms / 500) % 2 == 0;
                Some((f.part_id.clone(), lit))
            }
            Some(_) => {
                *g = None;
                None
            }
            None => None,
        }
    }

    /// Records the emitted source/label and returns whether it changed since the last check.
    pub fn note_source(&self, source: Source, label: &str) -> bool {
        let mut g = self.last_source.lock().unwrap_or_else(|e| e.into_inner());
        let next = (source, label.to_string());
        if g.as_ref() == Some(&next) {
            false
        } else {
            *g = Some(next);
            true
        }
    }
}

/// Pure assembly of `LightsState` from settings, hardware discovery, timestamp, and context.
pub fn build_state(
    settings: &HwSettings,
    found: &Found,
    devices: &[DiscoveredDevice],
    now_local: NaiveDateTime,
    context: &ResolveContext,
) -> LightsState {
    let fallback_active = context.signal_flash.as_ref().map(|sf| ActiveSignal {
        id: sf.id.clone(),
        name: sf.name.clone(),
        color: sf.color.clone(),
        since_ms: 0,
    });
    build_state_with_signal(
        settings,
        found,
        devices,
        now_local,
        context,
        fallback_active,
    )
}

/// Pure assembly of `LightsState` with an explicit `active_signal` snapshot.
pub fn build_state_with_signal(
    settings: &HwSettings,
    found: &Found,
    devices: &[DiscoveredDevice],
    now_local: NaiveDateTime,
    context: &ResolveContext,
    active_signal: Option<ActiveSignal>,
) -> LightsState {
    let owner = decide_owner(
        found.sdk_reachable,
        found.vendor_running,
        found.openrgb_installed,
    );
    let available = owner != Owner::None;
    let parts = discover_parts(devices, &settings.part_names, &settings.part_hidden);
    let weekday = now_local.weekday().num_days_from_monday() as u8;
    let (now, source, source_label) = resolve(now_local, weekday, settings, context);

    let daylight = match settings.daylight_city_id.as_deref().and_then(find_city) {
        Some(city) => {
            let sun = sun_times_for_city(&city, now_local.date());
            Daylight {
                city_id: Some(city.id),
                city_name: Some(city.name),
                sunrise: sun.map(|s| format_hhmm(s.sunrise_min)),
                sunset: sun.map(|s| format_hhmm(s.sunset_min)),
            }
        }
        None => Daylight {
            city_id: None,
            city_name: None,
            sunrise: None,
            sunset: None,
        },
    };

    LightsState {
        available,
        owner,
        openrgb_installed: found.openrgb_installed,
        on: settings.lights.on,
        source,
        source_label,
        now,
        effects: super::model::effects_info(),
        parts,
        profiles: settings.profiles.clone(),
        default_profile_id: settings.default_profile_id.clone(),
        manual: settings.manual.clone(),
        schedules: settings.schedules.clone(),
        schedules_paused: settings.schedules_paused,
        daylight,
        games_auto: settings.games_auto,
        signals: settings.signals.clone(),
        screen_match: settings.screen_match,
        active_signal,
    }
}

/// Builds the live `ResolveContext` from runtime flashes and active streaming game.
pub fn live_context(settings: &HwSettings) -> ResolveContext {
    let streaming_game = crate::hw_api::hw_streaming_memo().map(|memo| {
        let key = memo
            .game_key
            .clone()
            .unwrap_or_else(|| format!("apollo:{}", memo.app_uuid));
        let pref = settings
            .game_prefs
            .get(&key)
            .cloned()
            .unwrap_or_else(|| GameLightPref {
                mode: if settings.game_lights_enabled(&key) {
                    super::model::GameLightMode::Auto
                } else {
                    super::model::GameLightMode::Off
                },
                color: None,
                profile_id: None,
            });
        StreamingGameContext {
            game_key: key,
            title: memo.app_name,
            pref,
            art_color: memo.art_color,
        }
    });

    ResolveContext {
        signal_flash: runtime().live_signal_flash(),
        screen_match_color: None,
        streaming_game,
        sun_times: None,
    }
}

fn manual_expired(settings: &HwSettings, now_local: NaiveDateTime) -> bool {
    if settings.manual.is_none() {
        return false;
    }
    let Some(ts) = settings.manual_set_at else {
        return false;
    };
    let Some(utc) = DateTime::from_timestamp(ts, 0) else {
        return false;
    };
    let set_local = utc.with_timezone(&chrono::Local).naive_local();
    let city = settings.daylight_city_id.as_deref().and_then(find_city);
    !is_manual_valid(
        set_local,
        now_local,
        &settings.schedules,
        settings.schedules_paused,
        city.as_ref(),
    )
}

/// Clears `manual` if a schedule boundary passed since it was set. Returns `(settings, cleared)`.
pub fn current_settings_with_expiry(now_local: NaiveDateTime) -> (HwSettings, bool) {
    let s = crate::hw_api::hw_settings();
    if manual_expired(&s, now_local)
        && let Ok(updated) = crate::hw_api::hw_update(|mut cur| {
            if manual_expired(&cur, now_local) {
                cur.manual = None;
                cur.manual_set_at = None;
            }
            cur
        })
    {
        return (updated, true);
    }
    (s, false)
}

/// Snapshot of the current `LightsState` using live `Found` and `DiscoveredDevice`s.
pub async fn current_state_async() -> Result<LightsState, String> {
    let now_local = chrono::Local::now().naive_local();
    let (settings, _) = current_settings_with_expiry(now_local);
    let found = crate::hw_api::hw_found_async(false).await?;
    let devices = crate::hw_api::hw_lights_engine().discovered_devices();
    let ctx = live_context(&settings);
    let active = runtime().active_signal();
    Ok(build_state_with_signal(
        &settings, &found, &devices, now_local, &ctx, active,
    ))
}

/// Emits `"lights::changed"` to Tauri and SSE listeners.
pub fn emit_changed(shared: &Shared, lights_state: &LightsState) {
    runtime().note_source(lights_state.source, &lights_state.source_label);
    if let Err(e) = shared.app.emit("lights::changed", lights_state) {
        tracing::warn!("Could not emit lights::changed: {e}");
    }
}

/// Called by `LightsEngine::step` to resolve the active look onto `LightSettings` and emit
/// `"lights::changed"` whenever the source or expired manual state changes.
pub fn resolve_for_engine(devices: &[DiscoveredDevice]) -> LightSettings {
    let now_local = chrono::Local::now().naive_local();
    let (settings, cleared) = current_settings_with_expiry(now_local);
    let parts = discover_parts(devices, &settings.part_names, &settings.part_hidden);

    if let Some((part_id, lit)) = runtime().live_find_part() {
        if !lit {
            return look_to_light_settings(None, &parts, &settings.lights);
        }
        let look = find_part_look(&part_id, &parts);
        return look_to_light_settings(Some(&look), &parts, &settings.lights);
    }

    let ctx = live_context(&settings);
    let weekday = now_local.weekday().num_days_from_monday() as u8;
    let (resolved, source, label) = resolve(now_local, weekday, &settings, &ctx);

    let source_changed = runtime().note_source(source, &label);
    if (cleared || source_changed)
        && let Some(shared) = crate::shared()
    {
        let devices_copy = devices.to_vec();
        tauri::async_runtime::spawn(async move {
            if let Ok(found) = crate::hw_api::hw_found_async(false).await {
                let now = chrono::Local::now().naive_local();
                let s = crate::hw_api::hw_settings();
                let c = live_context(&s);
                let active = runtime().active_signal();
                let state = build_state_with_signal(&s, &found, &devices_copy, now, &c, active);
                let _ = shared.app.emit("lights::changed", &state);
            }
        });
    }

    look_to_light_settings(resolved.as_ref(), &parts, &settings.lights)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::lights::model::Source;
    use chrono::NaiveDate;

    #[test]
    fn build_state_populates_daylight_parts_and_resolved_look() {
        let s = HwSettings {
            daylight_city_id: Some("mumbai".into()),
            ..HwSettings::default()
        };
        let found = Found {
            sdk_reachable: true,
            vendor_running: false,
            openrgb_running: true,
            openrgb_installed: true,
        };
        let devices = vec![DiscoveredDevice {
            index: 0,
            name: "GPU".into(),
            device_type: crate::openrgb::DEVICE_TYPE_GPU,
        }];
        let now = NaiveDate::from_ymd_opt(2026, 6, 21)
            .unwrap()
            .and_hms_opt(14, 0, 0)
            .unwrap();
        let st = build_state(&s, &found, &devices, now, &ResolveContext::default());
        assert!(st.available);
        assert_eq!(st.owner, Owner::Kynthos);
        assert!(st.openrgb_installed);
        assert_eq!(st.source, Source::Default);
        assert_eq!(st.parts.len(), 1);
        assert_eq!(st.effects.len(), 10);
        assert_eq!(st.daylight.city_id.as_deref(), Some("mumbai"));
        assert_eq!(st.daylight.city_name.as_deref(), Some("Mumbai"));
        assert!(st.daylight.sunrise.is_some());
        assert!(st.daylight.sunset.is_some());
        assert!(st.active_signal.is_none());
    }

    #[test]
    fn build_state_with_signal_preserves_active_signal_even_when_master_off() {
        let mut s = HwSettings::default();
        s.lights.on = false;
        let found = Found {
            sdk_reachable: true,
            vendor_running: false,
            openrgb_running: true,
            openrgb_installed: true,
        };
        let now = NaiveDate::from_ymd_opt(2026, 6, 21)
            .unwrap()
            .and_hms_opt(14, 0, 0)
            .unwrap();
        let active = ActiveSignal {
            id: "download_done".into(),
            name: "Download finished".into(),
            color: "#4CD6A0".into(),
            since_ms: 1_765_000_000_000,
        };
        let ctx = ResolveContext {
            signal_flash: Some(SignalFlash {
                id: active.id.clone(),
                name: active.name.clone(),
                color: active.color.clone(),
            }),
            ..Default::default()
        };
        let st = build_state_with_signal(&s, &found, &[], now, &ctx, Some(active.clone()));
        assert!(!st.on);
        assert_eq!(st.source, Source::Off);
        assert!(st.now.is_none());
        assert_eq!(st.active_signal, Some(active));
    }
}
