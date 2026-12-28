//! Event listeners and background health-transition check for Activity.

use super::model::{
    ActivityEntry, ActivityKind, format_added_game, format_found_game, format_sent_message,
    format_stream_finished, format_stream_started, make_entry,
};
use super::store::{ActivityStore, default_path};
use crate::Shared;
use crate::game_finds::{AddProgress, AddStep, FoundState, Store};
use crate::live::model::{LiveRoute, PcMessage, resolve_route};
use crate::live::store::{active_report_for, device_last_ip, last_stats_for};
use crate::setup_health::Status;
use chrono::{DateTime, Local};
use kynthos_apollo::ApolloService;
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use tauri::{AppHandle, Emitter, Listener, Manager};

const HEALTH_INITIAL_DELAY: std::time::Duration = std::time::Duration::from_secs(8);
const HEALTH_POLL_INTERVAL: std::time::Duration = std::time::Duration::from_secs(15 * 60);

static STORE: OnceLock<Mutex<ActivityStore>> = OnceLock::new();
static STARTED: AtomicBool = AtomicBool::new(false);

pub(crate) fn store() -> &'static Mutex<ActivityStore> {
    STORE.get_or_init(|| Mutex::new(ActivityStore::open(default_path())))
}

pub(crate) fn emit_changed(app: &AppHandle) {
    let _ = app.emit("activity::changed", ());
}

fn append_and_emit(app: &AppHandle, entry: ActivityEntry, now: DateTime<Local>) {
    let res = {
        let mut g = store().lock().unwrap_or_else(|e| e.into_inner());
        g.append(entry, now)
    };
    match res {
        Ok(()) => emit_changed(app),
        Err(e) => tracing::warn!("Could not write activity entry: {e}"),
    }
}

#[derive(Debug, Clone)]
struct ActiveStream {
    app_uuid: String,
    game_key: Option<String>,
    game_title: String,
    device: String,
    started_at: DateTime<Local>,
}

fn store_display_name(store: Store) -> &'static str {
    match store {
        Store::Steam => "Steam",
        Store::Epic => "Epic Games",
        Store::Gog => "GOG",
        Store::HoYoPlay => "HoYoPlay",
        Store::Xbox => "Xbox",
        Store::Ea => "EA",
        Store::Folder => "a custom folder",
    }
}

async fn handle_session_payload(state: &Shared, active: &mut Option<ActiveStream>, payload: &str) {
    let Ok(val) = serde_json::from_str::<serde_json::Value>(payload) else {
        return;
    };
    let app_uuid = val
        .get("app_uuid")
        .and_then(|v| v.as_str())
        .unwrap_or_default()
        .to_string();
    let app_name = val
        .get("app_name")
        .and_then(|v| v.as_str())
        .unwrap_or_default()
        .to_string();
    let device = val
        .get("device")
        .and_then(|v| v.as_str())
        .unwrap_or_default()
        .to_string();
    let connected = val
        .get("connected")
        .and_then(|v| v.as_bool())
        .unwrap_or(false);

    let now = Local::now();
    let is_live = connected && !app_uuid.is_empty();

    if is_live {
        let same = active
            .as_ref()
            .is_some_and(|a| a.app_uuid == app_uuid && a.device == device);
        if same {
            return;
        }
        if let Some(prev) = active.take() {
            record_stream_finish(state, prev, now).await;
        }
        let resolved =
            crate::playtime::recorder::resolve_stream_game(&state.app, &app_uuid, &app_name);
        let (game_key, game_title) = match resolved {
            Some((k, t)) => (Some(k), t),
            None => (
                None,
                if app_name.trim().is_empty() {
                    "Stream".to_string()
                } else {
                    state
                        .app
                        .try_state::<Arc<ApolloService>>()
                        .map_or_else(|| app_name.clone(), |s| s.shown_name(&app_uuid, &app_name))
                },
            ),
        };
        let report = active_report_for(&device, now);
        let last_ip = device_last_ip(state, &device).await;
        let route = resolve_route(report.as_ref().and_then(|r| r.route), last_ip.as_deref());
        let (title, detail) = format_stream_started(
            &game_title,
            &device,
            route,
            report.as_ref().and_then(|r| r.width),
            report.as_ref().and_then(|r| r.height),
            report.as_ref().and_then(|r| r.fps),
        );
        append_and_emit(
            &state.app,
            make_entry(
                now,
                ActivityKind::Stream,
                title,
                detail,
                game_key.clone(),
                None,
            ),
            now,
        );
        *active = Some(ActiveStream {
            app_uuid,
            game_key,
            game_title,
            device,
            started_at: now,
        });
    } else if let Some(prev) = active.take() {
        record_stream_finish(state, prev, now).await;
    }
}

async fn record_stream_finish(state: &Shared, prev: ActiveStream, now: DateTime<Local>) {
    let duration_secs = now
        .signed_duration_since(prev.started_at)
        .num_seconds()
        .max(0);
    let report = last_stats_for(&prev.device, now);
    let last_ip = device_last_ip(state, &prev.device).await;
    let route: LiveRoute = resolve_route(report.as_ref().and_then(|r| r.route), last_ip.as_deref());
    let (title, detail) = format_stream_finished(
        &prev.game_title,
        duration_secs,
        &prev.device,
        route,
        report.as_ref().and_then(|r| r.bitrate_kbps),
        report.as_ref().and_then(|r| r.fps),
    );
    append_and_emit(
        &state.app,
        make_entry(
            now,
            ActivityKind::Stream,
            title,
            detail,
            prev.game_key,
            None,
        ),
        now,
    );
}

/// Applies setup-and-health item transitions against `last_statuses` and `store`.
/// Returns true if the activity store changed.
pub(crate) fn apply_health_report(
    store: &mut ActivityStore,
    last_statuses: &mut HashMap<String, Status>,
    items: &[crate::setup_health::Item],
    now: DateTime<Local>,
) -> bool {
    let mut changed = false;
    for item in items {
        let prev = last_statuses.insert(item.id.clone(), item.status);
        match item.status {
            Status::Problem | Status::Needs => {
                let was_issue = matches!(prev, Some(Status::Problem | Status::Needs));
                if !was_issue
                    && let Ok(true) = store.record_problem(
                        &item.id,
                        item.title.clone(),
                        item.summary.clone(),
                        now,
                    )
                {
                    changed = true;
                }
            }
            Status::Ready => {
                if let Ok(true) = store.mark_fix_id_fixed(&item.id) {
                    changed = true;
                }
            }
            Status::Optional => {}
        }
    }
    changed
}

/// Spawns all Activity event listeners and the setup-health watcher once.
pub fn spawn(state: Shared) {
    if STARTED.swap(true, Ordering::AcqRel) {
        return;
    }
    let _ = store();

    // 1. session::changed (ordered via unbounded mpsc to avoid start/end races).
    {
        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<String>();
        state.app.listen("session::changed", move |event| {
            let _ = tx.send(event.payload().to_string());
        });
        let s = state.clone();
        tauri::async_runtime::spawn(async move {
            let mut active: Option<ActiveStream> = None;
            while let Some(payload) = rx.recv().await {
                handle_session_payload(&s, &mut active, &payload).await;
            }
        });
    }

    // 2. pc::message (messages sent from PC to devices).
    {
        let app = state.app.clone();
        state.app.listen("pc::message", move |event| {
            let Ok(msg) = serde_json::from_str::<PcMessage>(event.payload()) else {
                return;
            };
            let now = Local::now();
            let (title, detail) = format_sent_message(&msg.to_device, &msg.text);
            append_and_emit(
                &app,
                make_entry(now, ActivityKind::Message, title, detail, None, None),
                now,
            );
        });
    }

    // 3. discovery::updated (newly found games).
    {
        let app = state.app.clone();
        let seen_finds: Mutex<HashSet<String>> = Mutex::new(HashSet::new());
        state.app.listen("discovery::updated", move |event| {
            let Ok(found) = serde_json::from_str::<FoundState>(event.payload()) else {
                return;
            };
            let now = Local::now();
            let mut added_any = false;
            let mut seen = seen_finds.lock().unwrap_or_else(|e| e.into_inner());
            for find in found.finds {
                if seen.insert(find.id) {
                    let (title, detail) =
                        format_found_game(&find.title, Some(store_display_name(find.store)));
                    let entry = make_entry(now, ActivityKind::Game, title, detail, None, None);
                    let mut g = store().lock().unwrap_or_else(|e| e.into_inner());
                    if g.append(entry, now).is_ok() {
                        added_any = true;
                    }
                }
            }
            if added_any {
                emit_changed(&app);
            }
        });
    }

    // 4. apollo::added (games auto-added after install).
    {
        let app = state.app.clone();
        state.app.listen("apollo::added", move |event| {
            let Ok(val) = serde_json::from_str::<serde_json::Value>(event.payload()) else {
                return;
            };
            let title_raw = val
                .get("title")
                .and_then(|v| v.as_str())
                .unwrap_or_default();
            if title_raw.trim().is_empty() {
                return;
            }
            let game_key = val
                .get("game_key")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .map(str::to_string);
            let now = Local::now();
            let (title, detail) = format_added_game(title_raw);
            append_and_emit(
                &app,
                make_entry(now, ActivityKind::Game, title, detail, game_key, None),
                now,
            );
        });
    }

    // 5. discovery::progress (discovered game finished adding).
    {
        let app = state.app.clone();
        state.app.listen("discovery::progress", move |event| {
            let Ok(prog) = serde_json::from_str::<AddProgress>(event.payload()) else {
                return;
            };
            if prog.step != AddStep::Ready {
                return;
            }
            let now = Local::now();
            let (title, detail) = format_added_game(&prog.title);
            append_and_emit(
                &app,
                make_entry(now, ActivityKind::Game, title, detail, prog.game_key, None),
                now,
            );
        });
    }

    // 6. setup-and-health results turning to problem/needs and back to ready.
    {
        let app = state.app.clone();
        tauri::async_runtime::spawn(async move {
            tokio::time::sleep(HEALTH_INITIAL_DELAY).await;
            let mut last_statuses: HashMap<String, Status> = HashMap::new();
            let mut ticker = tokio::time::interval(HEALTH_POLL_INTERVAL);
            ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
            let mut fresh = crate::setup_health::subscribe_fresh();
            loop {
                // Wake on the slow poll, or whenever the Setup page produces a report.
                let report = tokio::select! {
                    _ = ticker.tick() => crate::setup_health::report(false).await,
                    got = fresh.recv() => match got {
                        Ok(r) => r,
                        Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => continue,
                        Err(_) => {
                            fresh = crate::setup_health::subscribe_fresh();
                            continue;
                        }
                    },
                };
                let now = Local::now();
                let changed = {
                    let mut g = store().lock().unwrap_or_else(|e| e.into_inner());
                    apply_health_report(&mut g, &mut last_statuses, &report.items, now)
                };
                if changed {
                    emit_changed(&app);
                }
            }
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::setup_health::Item;
    use chrono::TimeZone;

    fn at(h: u32, m: u32) -> DateTime<Local> {
        let ndt = chrono::NaiveDate::from_ymd_opt(2026, 12, 17)
            .unwrap()
            .and_hms_opt(h, m, 0)
            .unwrap();
        Local.from_local_datetime(&ndt).earliest().unwrap()
    }

    #[test]
    fn health_transitions_record_problem_and_mark_fixed_when_ready() {
        let dir = std::env::temp_dir().join(format!("kynthos-act-health-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let path = dir.join("activity.jsonl");
        let mut s = ActivityStore::open_at(path, at(18, 0));
        let mut last = HashMap::new();

        let needs =
            vec![Item::new("firewall", "Firewall", "", false).status(Status::Needs, "No rule")];
        assert!(apply_health_report(&mut s, &mut last, &needs, at(18, 5)));
        assert_eq!(s.list(10).len(), 1);
        assert!(!s.list(10)[0].fixed);

        // Repeated needs check does not duplicate.
        assert!(!apply_health_report(&mut s, &mut last, &needs, at(18, 6)));
        assert_eq!(s.list(10).len(), 1);

        // Turning ready marks it fixed.
        let ready =
            vec![Item::new("firewall", "Firewall", "", false).status(Status::Ready, "Open")];
        assert!(apply_health_report(&mut s, &mut last, &ready, at(18, 10)));
        assert!(s.list(10)[0].fixed);

        let _ = std::fs::remove_dir_all(&dir);
    }
}
