//! Pure playtime session state machine and the background recorder runtime.

use super::aggregate;
use super::detect::{self, DetectedGame};
use super::model::{
    KEEP_DAYS, MIN_SESSION_SECS, OpenSession, PlaySource, PlaytimeData, PlaytimeGameInfo,
    PlaytimeSession, PlaytimeSummary, SummaryRange, format_local, parse_local,
};
use super::store;
use crate::Shared;
use crate::hw_api::parse_session;
use chrono::{DateTime, Duration, Local, Utc};
use kynthos_apollo::ApolloService;
use kynthos_apollo::stream_plays::{
    Recorded, RecordedGame, finished_plays, older_plays, record_keys,
};
use kynthos_apollo::views::game_key;
use kynthos_catalog::{CatalogStore, GameId, GameRecord, Kind, ListFilter, Place, Play};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use tauri::{AppHandle, Emitter, Listener, Manager};

const POLL_INTERVAL: std::time::Duration = std::time::Duration::from_secs(15);
const OPEN_HEARTBEAT_SECS: i64 = 60;

/// Events fed into the pure playtime state machine.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TrackerEvent {
    StreamStarted {
        game_key: String,
        name: String,
        at: DateTime<Local>,
    },
    StreamEnded {
        game_key: Option<String>,
        at: DateTime<Local>,
    },
    LocalLaunched {
        game_key: String,
        name: String,
        at: DateTime<Local>,
    },
    LocalEnded {
        game_key: String,
        at: DateTime<Local>,
    },
    ProcessTick {
        running: Vec<DetectedGame>,
        /// When the PC's own mouse, keyboard or controller was last used, when Windows can say.
        last_input: Option<DateTime<Local>>,
        /// The running game whose own window is in front, when Windows can say.
        foreground: Option<String>,
        at: DateTime<Local>,
    },
    Flush {
        at: DateTime<Local>,
    },
}

#[derive(Debug, Clone)]
struct ActiveGame {
    game_key: String,
    name: String,
    start: DateTime<Local>,
    last_seen: DateTime<Local>,
    source: PlaySource,
    stream_active: bool,
    local_active: bool,
    process_seen: bool,
}

impl ActiveGame {
    fn new(game_key: String, name: String, at: DateTime<Local>, source: PlaySource) -> Self {
        Self {
            game_key,
            name,
            start: at,
            last_seen: at,
            source,
            stream_active: false,
            local_active: false,
            process_seen: false,
        }
    }

    fn finish(self, end: DateTime<Local>) -> Option<PlaytimeSession> {
        let clamped_end = end.max(self.start);
        if (clamped_end - self.start).num_seconds() < MIN_SESSION_SECS {
            return None;
        }
        Some(PlaytimeSession {
            game_key: self.game_key,
            name: self.name,
            start: format_local(self.start),
            end: format_local(clamped_end),
            source: self.source,
        })
    }

    fn to_open(&self) -> OpenSession {
        OpenSession {
            game_key: self.game_key.clone(),
            name: self.name.clone(),
            start: format_local(self.start),
            last_seen: format_local(self.last_seen),
            source: self.source,
        }
    }
}

/// Pure state machine turning stream, launch, and process events into finished sessions.
#[derive(Debug, Default)]
pub struct PlaytimeTracker {
    active: BTreeMap<String, ActiveGame>,
    /// Games left open by a stream that ended, and when: nobody plays them until someone at the PC has
    /// the game in front.
    left_open: BTreeMap<String, DateTime<Local>>,
}

/// Input this soon after a stream ends may still be the stream's own.
const AFTER_STREAM_SECS: i64 = 30;

impl PlaytimeTracker {
    /// A tracker that still knows which games a stream left open before a restart. A stream session that
    /// was open then counts as left open from the last time it was seen.
    pub fn restore(left_open: &BTreeMap<String, String>, open: Option<&OpenSession>) -> Self {
        let mut left: BTreeMap<String, DateTime<Local>> = left_open
            .iter()
            .filter_map(|(k, at)| Some((k.clone(), parse_local(at)?)))
            .collect();
        if let Some(open) = open.filter(|o| o.source == PlaySource::Stream)
            && let Some(seen) = parse_local(&open.last_seen)
        {
            left.insert(open.game_key.clone(), seen);
        }
        Self {
            active: BTreeMap::new(),
            left_open: left,
        }
    }

    fn left_open_saved(&self) -> BTreeMap<String, String> {
        self.left_open
            .iter()
            .map(|(k, at)| (k.clone(), format_local(*at)))
            .collect()
    }

    /// Closes an open session persisted from a previous run at its `last_seen` time so a restart
    /// mid-session never double-counts time before the restart.
    pub fn recover_open(
        persisted_open: Option<OpenSession>,
        now: DateTime<Local>,
    ) -> Option<PlaytimeSession> {
        let open = persisted_open?;
        let start = parse_local(&open.start)?;
        let last_seen = parse_local(&open.last_seen).unwrap_or(start);
        let end = last_seen.max(start).min(now);
        if (end - start).num_seconds() < MIN_SESSION_SECS {
            return None;
        }
        Some(PlaytimeSession {
            game_key: open.game_key,
            name: open.name,
            start: format_local(start),
            end: format_local(end),
            source: open.source,
        })
    }

    fn upsert_active(
        &mut self,
        game_key: String,
        name: String,
        at: DateTime<Local>,
        default_source: PlaySource,
    ) -> &mut ActiveGame {
        let entry = self
            .active
            .entry(game_key.clone())
            .or_insert_with(|| ActiveGame::new(game_key, name.clone(), at, default_source));
        if !name.trim().is_empty() {
            entry.name = name;
        }
        entry.last_seen = entry.last_seen.max(at);
        entry
    }

    fn finish_key(&mut self, key: &str, at: DateTime<Local>, finished: &mut Vec<PlaytimeSession>) {
        if let Some(game) = self.active.remove(key)
            && let Some(session) = game.finish(at)
        {
            finished.push(session);
        }
    }

    /// Processes one event and returns any sessions that finished.
    pub fn handle(&mut self, event: TrackerEvent) -> Vec<PlaytimeSession> {
        let mut finished = Vec::new();
        match event {
            TrackerEvent::StreamStarted { game_key, name, at } => {
                // Only one stream runs on the host at once; close any previous stream.
                let other_streams: Vec<String> = self
                    .active
                    .iter()
                    .filter(|(k, g)| *k != &game_key && g.stream_active)
                    .map(|(k, _)| k.clone())
                    .collect();
                for k in other_streams {
                    self.finish_key(&k, at, &mut finished);
                    self.left_open.insert(k, at);
                }

                self.left_open.remove(&game_key);
                // Time at the desk before the stream is a session of its own.
                let before = self
                    .active
                    .get(&game_key)
                    .filter(|g| !g.stream_active)
                    .map(|g| (g.local_active, g.process_seen));
                if before.is_some() {
                    self.finish_key(&game_key, at, &mut finished);
                }
                let entry = self.upsert_active(game_key, name, at, PlaySource::Stream);
                entry.source = PlaySource::Stream;
                entry.stream_active = true;
                if let Some((local_active, process_seen)) = before {
                    entry.local_active = local_active;
                    entry.process_seen = process_seen;
                }
            }
            TrackerEvent::StreamEnded { game_key, at } => {
                let target = game_key
                    .filter(|k| self.active.contains_key(k))
                    .or_else(|| {
                        self.active
                            .iter()
                            .find(|(_, g)| g.stream_active)
                            .map(|(k, _)| k.clone())
                    });
                if let Some(k) = target {
                    self.finish_key(&k, at, &mut finished);
                    self.left_open.insert(k, at);
                }
            }
            TrackerEvent::LocalLaunched { game_key, name, at } => {
                self.left_open.remove(&game_key);
                let entry = self.upsert_active(game_key, name, at, PlaySource::Desk);
                entry.local_active = true;
            }
            TrackerEvent::LocalEnded { game_key, at } => {
                if self.active.get(&game_key).is_some_and(|g| !g.stream_active) {
                    self.finish_key(&game_key, at, &mut finished);
                } else if let Some(game) = self.active.get_mut(&game_key) {
                    game.local_active = false;
                }
            }
            TrackerEvent::ProcessTick {
                running,
                last_input,
                foreground,
                at,
            } => {
                // A game Kynthos launched is seen for as long as its launch lasts, even when its process
                // cannot be told (a launcher starting another program). Without this a restart would keep
                // none of its time.
                for game in self.active.values_mut().filter(|g| g.local_active) {
                    game.last_seen = game.last_seen.max(at);
                }
                let running_keys: HashSet<String> =
                    running.iter().map(|g| g.game_key.clone()).collect();
                self.left_open.retain(|k, ended| {
                    let used_again = foreground.as_ref() == Some(k)
                        && last_input
                            .is_some_and(|t| (t - *ended).num_seconds() > AFTER_STREAM_SECS);
                    running_keys.contains(k) && !used_again
                });
                for g in running {
                    if self.left_open.contains_key(&g.game_key) {
                        continue;
                    }
                    let entry = self.upsert_active(g.game_key, g.name, at, PlaySource::Desk);
                    entry.process_seen = true;
                }

                let gone_keys: Vec<String> = self
                    .active
                    .iter()
                    .filter(|(k, _)| !running_keys.contains(*k))
                    .map(|(k, _)| k.clone())
                    .collect();
                for k in gone_keys {
                    let close = if let Some(g) = self.active.get_mut(&k) {
                        g.process_seen = false;
                        !g.stream_active && !g.local_active
                    } else {
                        false
                    };
                    if close {
                        self.finish_key(&k, at, &mut finished);
                    }
                }
            }
            TrackerEvent::Flush { at } => {
                let keys: Vec<String> = self.active.keys().cloned().collect();
                for k in keys {
                    self.finish_key(&k, at, &mut finished);
                }
            }
        }
        finished
    }

    /// Returns the primary open session for crash/restart recovery persistence.
    pub fn primary_open(&self) -> Option<OpenSession> {
        self.active
            .values()
            .find(|g| g.stream_active)
            .or_else(|| self.active.values().min_by_key(|g| g.start))
            .map(ActiveGame::to_open)
    }

    /// Returns active sessions that have already crossed `MIN_SESSION_SECS` at `now`.
    pub fn open_sessions_if_valid(&self, now: DateTime<Local>) -> Vec<PlaytimeSession> {
        self.active
            .values()
            .filter_map(|g| g.clone().finish(now))
            .collect()
    }
}

struct PlaytimeRuntime {
    path: PathBuf,
    data: PlaytimeData,
    tracker: PlaytimeTracker,
    last_open_persist: Option<DateTime<Local>>,
}

impl PlaytimeRuntime {
    fn load_default() -> Self {
        let path = store::default_path();
        let now = Local::now();
        let mut data = store::load(&path);
        let had_open = data.open.is_some();
        let tracker = PlaytimeTracker::restore(&data.left_open, data.open.as_ref());
        data.left_open = tracker.left_open_saved();
        if let Some(recovered) = PlaytimeTracker::recover_open(data.open.take(), now) {
            data.sessions.push(recovered);
        }
        let had_first = data.first_recorded.is_some();
        let pruned = store::prune_old_sessions(&mut data, now);
        if (had_open || pruned > 0 || had_first != data.first_recorded.is_some())
            && let Err(e) = store::save(&path, &data)
        {
            tracing::warn!("Could not save recovered playtime history: {e}");
        }
        Self {
            path,
            data,
            tracker,
            last_open_persist: None,
        }
    }

    fn apply_event(&mut self, event: TrackerEvent, now: DateTime<Local>) -> bool {
        let prev_open_key = self
            .data
            .open
            .as_ref()
            .map(|o| (o.game_key.clone(), o.source));
        let finished = self.tracker.handle(event);
        let had_finished = !finished.is_empty();
        if had_finished {
            self.data.sessions.extend(finished);
            store::prune_old_sessions(&mut self.data, now);
        }
        let left_open = self.tracker.left_open_saved();
        let left_changed = left_open != self.data.left_open;
        self.data.left_open = left_open;

        let next_open = self.tracker.primary_open();
        let next_open_key = next_open.as_ref().map(|o| (o.game_key.clone(), o.source));
        let open_changed = prev_open_key != next_open_key;
        let heartbeat_due = next_open.is_some()
            && self
                .last_open_persist
                .is_none_or(|t| (now - t) >= Duration::seconds(OPEN_HEARTBEAT_SECS));

        if had_finished || open_changed || heartbeat_due || left_changed {
            self.data.open = next_open;
            if let Err(e) = store::save(&self.path, &self.data) {
                tracing::warn!("Could not save playtime history: {e}");
            } else {
                self.last_open_persist = self.data.open.as_ref().map(|_| now);
            }
        }

        had_finished || open_changed
    }

    fn sessions_snapshot(&self, now: DateTime<Local>) -> Vec<PlaytimeSession> {
        let mut out = self.data.sessions.clone();
        out.extend(self.tracker.open_sessions_if_valid(now));
        out
    }

    /// Adds the plays on this PC that the catalog has and the recorder missed. Returns how many.
    fn backfill(&mut self, plays: &[(GameRecord, Play)], now: DateTime<Local>) -> usize {
        let Some(first) = self.data.first_recorded.as_deref().and_then(parse_local) else {
            return 0;
        };
        let missed = missed_desk_sessions(plays, &self.sessions_snapshot(now), first, now);
        let added = missed.len();
        if added > 0 {
            self.data.sessions.extend(missed);
            if let Err(e) = store::save(&self.path, &self.data) {
                tracing::warn!("Could not save playtime history: {e}");
            }
        }
        added
    }

    /// Every recorded game's total time, and when recording began.
    fn recorded(&self, now: DateTime<Local>) -> Recorded {
        recorded_totals(&self.sessions_snapshot(now), &self.data, now)
    }
}

/// The desk sessions missing from `recorded`: finished plays on this PC, started since recording began and
/// young enough to be kept, long enough to count, and overlapping nothing recorded for the same game.
/// (Plays that young cannot be among the dropped sessions, so their totals stay as they are.)
fn missed_desk_sessions(
    plays: &[(GameRecord, Play)],
    recorded: &[PlaytimeSession],
    first: DateTime<Local>,
    now: DateTime<Local>,
) -> Vec<PlaytimeSession> {
    let cutoff = now.date_naive() - Duration::days(KEEP_DAYS);
    let mut missed: Vec<PlaytimeSession> = Vec::new();
    for (rec, play) in plays {
        if rec.kind != Kind::Game || play.place != Place::Pc {
            continue;
        }
        let Some(ended) = play.ended_at else {
            continue;
        };
        let start = play.started_at.with_timezone(&Local);
        let end = ended.with_timezone(&Local);
        if start <= first
            || start.date_naive() < cutoff
            || (end - start).num_seconds() < MIN_SESSION_SECS
        {
            continue;
        }
        let keys = record_keys(rec);
        let overlaps = recorded.iter().chain(&missed).any(|s| {
            keys.contains(&s.game_key.to_lowercase())
                && parse_local(&s.start).is_some_and(|from| from < end)
                && parse_local(&s.end).is_some_and(|to| to > start)
        });
        if !overlaps {
            missed.push(PlaytimeSession {
                game_key: game_key(rec),
                name: rec.title.clone(),
                start: format_local(start),
                end: format_local(end),
                source: PlaySource::Desk,
            });
        }
    }
    missed
}

/// Per-game totals of `sessions` plus the dropped ones in `data`, and when recording began.
fn recorded_totals(
    sessions: &[PlaytimeSession],
    data: &PlaytimeData,
    now: DateTime<Local>,
) -> Recorded {
    let mut since = data.first_recorded.as_deref().and_then(parse_local);
    let mut games: HashMap<String, RecordedGame> = HashMap::new();
    let mut add = |key: &str, seconds: i64, end: DateTime<Local>| {
        let game = games.entry(key.to_string()).or_insert(RecordedGame {
            seconds: 0,
            last_end: end.to_utc(),
        });
        game.seconds += seconds;
        game.last_end = game.last_end.max(end.to_utc());
    };
    for (key, total) in &data.pruned {
        if let Some(end) = parse_local(&total.last_end) {
            add(key, total.seconds, end);
        }
    }
    for s in sessions {
        let (Some(start), Some(end)) = (parse_local(&s.start), parse_local(&s.end)) else {
            continue;
        };
        since = Some(since.map_or(start, |first| first.min(start)));
        add(&s.game_key, (end - start).num_seconds().max(0), end);
    }
    Recorded {
        since: since.unwrap_or(now).to_utc(),
        games,
    }
}

static RUNTIME: OnceLock<Mutex<PlaytimeRuntime>> = OnceLock::new();
static STARTED: AtomicBool = AtomicBool::new(false);
static SERVICE: OnceLock<Arc<ApolloService>> = OnceLock::new();

fn runtime() -> &'static Mutex<PlaytimeRuntime> {
    RUNTIME.get_or_init(|| Mutex::new(PlaytimeRuntime::load_default()))
}

fn recorded() -> Recorded {
    let guard = runtime().lock().unwrap_or_else(|e| e.into_inner());
    guard.recorded(Local::now())
}

/// The recorder's sessions plus the catalog's plays from before it began, so every view counts the same.
fn all_sessions(now: DateTime<Local>) -> Vec<PlaytimeSession> {
    let (mut sessions, since) = {
        let guard = runtime().lock().unwrap_or_else(|e| e.into_inner());
        (guard.sessions_snapshot(now), guard.recorded(now).since)
    };
    if let Some(svc) = SERVICE.get() {
        sessions.extend(older_sessions(
            &svc.games()
                .store()
                .lock()
                .unwrap_or_else(|e| e.into_inner()),
            since,
        ));
    }
    sessions
}

fn older_sessions(store: &CatalogStore, since: DateTime<Utc>) -> Vec<PlaytimeSession> {
    older_plays(store, since)
        .into_iter()
        .filter_map(|(rec, play)| {
            Some(PlaytimeSession {
                game_key: game_key(&rec),
                name: rec.title,
                start: format_local(play.started_at.with_timezone(&Local)),
                end: format_local(play.ended_at?.with_timezone(&Local)),
                source: match play.place {
                    Place::Pc => PlaySource::Desk,
                    Place::Stream(_) => PlaySource::Stream,
                },
            })
        })
        .collect()
}

/// Computes a playtime summary for `range` in local time.
pub fn summary(range: SummaryRange) -> PlaytimeSummary {
    let now = Local::now();
    aggregate::summarize(&all_sessions(now), now, range)
}

/// Computes per-game playtime info for `game_key` in local time.
pub fn game_info(game_key: &str) -> PlaytimeGameInfo {
    let now = Local::now();
    aggregate::game_info(&all_sessions(now), game_key, now)
}

fn apollo_service(app: &AppHandle) -> Option<Arc<ApolloService>> {
    app.try_state::<Arc<ApolloService>>()
        .map(|s| s.inner().clone())
}

pub(crate) fn resolve_stream_game(
    app: &AppHandle,
    app_uuid: &str,
    fallback_name: &str,
) -> Option<(String, String)> {
    let svc = apollo_service(app)?;
    let found = svc
        .games()
        .store()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .find_by_host_app(app_uuid)
        .ok()
        .flatten();
    if let Some(rec) = found {
        return (rec.kind == Kind::Game).then(|| (game_key(&rec), rec.title));
    }
    let host_apps = svc.games().host_apps();
    let entry = host_apps.get(&app_uuid.trim().to_uppercase())?;
    let cmd = entry
        .get("cmd")
        .and_then(|v| v.as_str())
        .unwrap_or_default()
        .trim();
    if cmd.is_empty() {
        return None;
    }
    let name = entry
        .get("name")
        .and_then(|v| v.as_str())
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(fallback_name)
        .to_string();
    Some((format!("apollo:{app_uuid}"), name))
}

fn resolve_catalog_game(app: &AppHandle, game_id: &str) -> Option<(String, String)> {
    let svc = apollo_service(app)?;
    let rec = svc
        .games()
        .store()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .get(&GameId(game_id.to_string()))
        .ok()
        .flatten()?;
    (rec.kind == Kind::Game).then(|| (game_key(&rec), rec.title))
}

fn known_games_snapshot(app: &AppHandle) -> Vec<detect::KnownGameExe> {
    let Some(svc) = apollo_service(app) else {
        return Vec::new();
    };
    let records = svc
        .games()
        .store()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .list(&ListFilter {
            kind: Some(Kind::Game),
            include_hidden: false,
        })
        .unwrap_or_default();
    detect::build_known_games(records.iter())
}

fn dispatch_event(app: &AppHandle, event: TrackerEvent) {
    let now = Local::now();
    let changed = {
        let mut guard = runtime().lock().unwrap_or_else(|e| e.into_inner());
        guard.apply_event(event, now)
    };
    if changed && let Err(e) = app.emit("playtime::changed", ()) {
        tracing::debug!("Could not emit playtime::changed: {e}");
    }
}

/// Once the catalog service is there: gives it the recorder's hours and fills in the plays the recorder
/// missed. Does nothing after the first time.
fn connect_catalog(app: &AppHandle) {
    if SERVICE.get().is_some() {
        return;
    }
    let Some(svc) = apollo_service(app) else {
        return;
    };
    if SERVICE.set(svc.clone()).is_err() {
        return;
    }
    // Game tiles and pages (PC, phone, TV) take their hours from here.
    svc.set_recorded_source(Box::new(recorded));
    let plays = finished_plays(
        &svc.games()
            .store()
            .lock()
            .unwrap_or_else(|e| e.into_inner()),
    );
    let added = runtime()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .backfill(&plays, Local::now());
    if added > 0 {
        tracing::info!("added {added} plays on this PC that the playtime recorder had missed");
        if let Err(e) = app.emit("playtime::changed", ()) {
            tracing::debug!("Could not emit playtime::changed: {e}");
        }
    }
}

/// Starts the playtime event listeners and 15 s process watcher once.
pub fn spawn(state: Shared) {
    if STARTED.swap(true, Ordering::AcqRel) {
        return;
    }
    let _ = runtime();
    connect_catalog(&state.app);

    // 1. Stream start/end from Apollo's `session::changed`.
    {
        let app = state.app.clone();
        let active_stream_key: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
        state.app.listen("session::changed", move |event| {
            let Some(view) = parse_session(event.payload()) else {
                return;
            };
            let now = Local::now();
            if view.connected && !view.app_uuid.is_empty() {
                if let Some((key, name)) = resolve_stream_game(&app, &view.app_uuid, &view.app_name)
                {
                    *active_stream_key.lock().unwrap_or_else(|e| e.into_inner()) =
                        Some(key.clone());
                    dispatch_event(
                        &app,
                        TrackerEvent::StreamStarted {
                            game_key: key,
                            name,
                            at: now,
                        },
                    );
                } else if let Some(prev) = active_stream_key
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .take()
                {
                    dispatch_event(
                        &app,
                        TrackerEvent::StreamEnded {
                            game_key: Some(prev),
                            at: now,
                        },
                    );
                }
            } else if let Some(prev) = active_stream_key
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .take()
            {
                dispatch_event(
                    &app,
                    TrackerEvent::StreamEnded {
                        game_key: Some(prev),
                        at: now,
                    },
                );
            }
        });
    }

    // 2. Local Kynthos game launches from `game::launch`.
    {
        let app = state.app.clone();
        state.app.listen("game::launch", move |event| {
            let Ok(v) = serde_json::from_str::<serde_json::Value>(event.payload()) else {
                return;
            };
            let kind = v.get("kind").and_then(|x| x.as_str()).unwrap_or_default();
            let game_id = v
                .get("game_id")
                .and_then(|x| x.as_str())
                .unwrap_or_default();
            if game_id.is_empty() {
                return;
            }
            let Some((key, name)) = resolve_catalog_game(&app, game_id) else {
                return;
            };
            let now = Local::now();
            match kind {
                "started" => dispatch_event(
                    &app,
                    TrackerEvent::LocalLaunched {
                        game_key: key,
                        name,
                        at: now,
                    },
                ),
                "ended" => dispatch_event(
                    &app,
                    TrackerEvent::LocalEnded {
                        game_key: key,
                        at: now,
                    },
                ),
                _ => {}
            }
        });
    }

    // 3. 15-second process polling for desk play of known library games.
    {
        let app = state.app.clone();
        tauri::async_runtime::spawn(async move {
            let mut ticker = tokio::time::interval(POLL_INTERVAL);
            ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
            loop {
                ticker.tick().await;
                connect_catalog(&app);
                let known = known_games_snapshot(&app);
                let polled = if known.is_empty() {
                    Some((Vec::new(), None))
                } else {
                    tokio::task::spawn_blocking(move || {
                        let stems = detect::running_process_stems();
                        // No process list at all means the look failed, not that every game closed.
                        (!stems.is_empty()).then(|| {
                            let front = crate::foreground::front_stem().and_then(|stem| {
                                detect::match_running_games(&known, &[stem]).pop()
                            });
                            (
                                detect::match_running_games(&known, &stems),
                                front.map(|g| g.game_key),
                            )
                        })
                    })
                    .await
                    .ok()
                    .flatten()
                };
                let Some((running, foreground)) = polled else {
                    continue;
                };
                dispatch_event(
                    &app,
                    TrackerEvent::ProcessTick {
                        running,
                        foreground,
                        last_input: last_input(),
                        at: Local::now(),
                    },
                );
            }
        });
    }
}

fn last_input() -> Option<DateTime<Local>> {
    let idle = i64::try_from(crate::pc::idle_seconds()?).ok()?;
    Some(Local::now() - Duration::seconds(idle))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::playtime::model::PrunedTotal;
    use chrono::TimeZone;

    fn at(h: u32, m: u32, s: u32) -> DateTime<Local> {
        let ndt = chrono::NaiveDate::from_ymd_opt(2026, 12, 17)
            .unwrap()
            .and_hms_opt(h, m, s)
            .unwrap();
        Local.from_local_datetime(&ndt).earliest().unwrap()
    }

    fn running(key: &str, name: &str) -> Vec<DetectedGame> {
        vec![DetectedGame {
            game_key: key.into(),
            name: name.into(),
        }]
    }

    #[test]
    fn sessions_under_two_minutes_are_dropped() {
        let mut tracker = PlaytimeTracker::default();
        assert!(
            tracker
                .handle(TrackerEvent::StreamStarted {
                    game_key: "g1".into(),
                    name: "Witcher 3".into(),
                    at: at(19, 0, 0)
                })
                .is_empty()
        );
        assert!(
            tracker
                .handle(TrackerEvent::StreamEnded {
                    game_key: Some("g1".into()),
                    at: at(19, 1, 59)
                })
                .is_empty()
        );

        tracker.handle(TrackerEvent::LocalLaunched {
            game_key: "g1".into(),
            name: "Witcher 3".into(),
            at: at(19, 5, 0),
        });
        let kept = tracker.handle(TrackerEvent::LocalEnded {
            game_key: "g1".into(),
            at: at(19, 7, 0),
        });
        assert_eq!(kept.len(), 1);
        assert_eq!(kept[0].source, PlaySource::Desk);
    }

    #[test]
    fn a_game_left_open_after_a_stream_is_not_play_until_the_pc_is_used() {
        let mut tracker = PlaytimeTracker::default();
        let tick = |h, m, last_input| TrackerEvent::ProcessTick {
            running: running("ms", "Moon Sweepers"),
            last_input,
            foreground: Some("ms".into()),
            at: at(h, m, 0),
        };
        let start = |h, m| TrackerEvent::StreamStarted {
            game_key: "ms".into(),
            name: "Moon Sweepers".into(),
            at: at(h, m, 0),
        };
        let end = |h, m| TrackerEvent::StreamEnded {
            game_key: Some("ms".into()),
            at: at(h, m, 0),
        };
        tracker.handle(start(4, 22));
        assert_eq!(tracker.handle(end(4, 25)).len(), 1);
        // The last input came through the stream; the game sits open all night.
        assert!(tracker.handle(tick(4, 26, Some(at(4, 25, 0)))).is_empty());
        assert!(tracker.handle(tick(9, 0, Some(at(4, 25, 0)))).is_empty());
        assert!(tracker.primary_open().is_none());
        tracker.handle(start(10, 50));
        let morning = tracker.handle(end(10, 59));
        assert_eq!(morning.len(), 1);
        assert_eq!(morning[0].start, format_local(at(10, 50, 0)));
        // Someone sits down at the PC: that is play again.
        tracker.handle(tick(11, 30, Some(at(11, 29, 0))));
        assert_eq!(tracker.primary_open().unwrap().source, PlaySource::Desk);
    }

    #[test]
    fn stream_wins_over_desk_and_simultaneous_play_counts_once() {
        let mut tracker = PlaytimeTracker::default();
        tracker.handle(TrackerEvent::ProcessTick {
            running: running("er", "Elden Ring"),
            last_input: None,
            foreground: None,
            at: at(19, 0, 0),
        });
        tracker.handle(TrackerEvent::StreamStarted {
            game_key: "er".into(),
            name: "Elden Ring".into(),
            at: at(19, 5, 0),
        });
        tracker.handle(TrackerEvent::ProcessTick {
            running: running("er", "Elden Ring"),
            last_input: None,
            foreground: None,
            at: at(19, 10, 0),
        });
        let done = tracker.handle(TrackerEvent::StreamEnded {
            game_key: Some("er".into()),
            at: at(19, 20, 0),
        });
        assert_eq!(done.len(), 1);
        assert_eq!(done[0].source, PlaySource::Stream);
        assert_eq!(done[0].start, format_local(at(19, 5, 0)));
        assert_eq!(done[0].end, format_local(at(19, 20, 0)));

        tracker.handle(TrackerEvent::StreamStarted {
            game_key: "w3".into(),
            name: "Witcher 3".into(),
            at: at(20, 0, 0),
        });
        tracker.handle(TrackerEvent::ProcessTick {
            running: running("w3", "Witcher 3"),
            last_input: None,
            foreground: None,
            at: at(20, 5, 0),
        });
        let done2 = tracker.handle(TrackerEvent::StreamEnded {
            game_key: Some("w3".into()),
            at: at(20, 15, 0),
        });
        assert_eq!(done2.len(), 1);
        assert_eq!(done2[0].source, PlaySource::Stream);
    }

    #[test]
    fn process_seen_starts_and_stops_desk_session() {
        let mut tracker = PlaytimeTracker::default();
        assert!(
            tracker
                .handle(TrackerEvent::ProcessTick {
                    running: running("sekiro", "Sekiro"),
                    last_input: None,
                    foreground: None,
                    at: at(18, 0, 0)
                })
                .is_empty()
        );
        assert!(tracker.primary_open().is_some());
        assert!(
            tracker
                .handle(TrackerEvent::ProcessTick {
                    running: running("sekiro", "Sekiro"),
                    last_input: None,
                    foreground: None,
                    at: at(18, 10, 0)
                })
                .is_empty()
        );
        let done = tracker.handle(TrackerEvent::ProcessTick {
            running: Vec::new(),
            last_input: None,
            foreground: None,
            at: at(18, 15, 0),
        });
        assert_eq!(done.len(), 1);
        assert_eq!(done[0].game_key, "sekiro");
        assert_eq!(done[0].source, PlaySource::Desk);
        assert_eq!(done[0].start, format_local(at(18, 0, 0)));
        assert_eq!(done[0].end, format_local(at(18, 15, 0)));
        assert!(tracker.primary_open().is_none());
    }

    #[test]
    fn app_restart_mid_session_closes_at_last_seen_without_double_counting() {
        let mut before_restart = PlaytimeTracker::default();
        before_restart.handle(TrackerEvent::ProcessTick {
            running: running("er", "Elden Ring"),
            last_input: None,
            foreground: None,
            at: at(19, 0, 0),
        });
        before_restart.handle(TrackerEvent::ProcessTick {
            running: running("er", "Elden Ring"),
            last_input: None,
            foreground: None,
            at: at(19, 20, 0),
        });
        let persisted = before_restart.primary_open();
        assert!(persisted.is_some());

        let recovered = PlaytimeTracker::recover_open(persisted, at(19, 25, 0)).unwrap();
        assert_eq!(recovered.start, format_local(at(19, 0, 0)));
        assert_eq!(recovered.end, format_local(at(19, 20, 0)));

        let mut after_restart = PlaytimeTracker::default();
        after_restart.handle(TrackerEvent::ProcessTick {
            running: running("er", "Elden Ring"),
            last_input: None,
            foreground: None,
            at: at(19, 25, 0),
        });
        let resumed = after_restart
            .handle(TrackerEvent::ProcessTick {
                running: Vec::new(),
                last_input: None,
                foreground: None,
                at: at(19, 35, 0),
            })
            .pop()
            .unwrap();

        let summary =
            aggregate::summarize(&[recovered, resumed], at(19, 40, 0), SummaryRange::Month);
        assert_eq!(summary.total_minutes, 30);
    }

    #[test]
    fn a_left_open_game_resumes_only_in_front_with_new_input() {
        let tick = |m, foreground: Option<&str>, input_m| TrackerEvent::ProcessTick {
            running: running("ms", "Moon Sweepers"),
            last_input: Some(at(5, input_m, 0)),
            foreground: foreground.map(str::to_string),
            at: at(5, m, 0),
        };
        let mut tracker = PlaytimeTracker::default();
        tracker.handle(TrackerEvent::StreamStarted {
            game_key: "ms".into(),
            name: "Moon Sweepers".into(),
            at: at(5, 0, 0),
        });
        tracker.handle(TrackerEvent::StreamEnded {
            game_key: Some("ms".into()),
            at: at(5, 10, 0),
        });
        // Browsing with the game behind, the game in front with no new input, and no readable window.
        for t in [
            tick(20, None, 19),
            tick(21, Some("other"), 20),
            tick(22, Some("ms"), 10),
        ] {
            assert!(tracker.handle(t).is_empty());
            assert!(tracker.primary_open().is_none());
        }
        tracker.handle(tick(30, Some("ms"), 29));
        assert_eq!(tracker.primary_open().unwrap().source, PlaySource::Desk);
    }

    #[test]
    fn switching_streams_leaves_the_first_game_open_without_counting_it() {
        let mut tracker = PlaytimeTracker::default();
        for (key, m) in [("a", 0), ("b", 10)] {
            tracker.handle(TrackerEvent::StreamStarted {
                game_key: key.into(),
                name: key.into(),
                at: at(6, m, 0),
            });
        }
        tracker.handle(TrackerEvent::ProcessTick {
            running: running("a", "a"),
            last_input: None,
            foreground: None,
            at: at(6, 20, 0),
        });
        assert!(
            tracker
                .open_sessions_if_valid(at(6, 30, 0))
                .iter()
                .all(|s| s.game_key == "b")
        );
    }

    #[test]
    fn a_restart_keeps_a_streamed_game_left_open() {
        let mut before = PlaytimeTracker::default();
        before.handle(TrackerEvent::StreamStarted {
            game_key: "ms".into(),
            name: "Moon Sweepers".into(),
            at: at(7, 0, 0),
        });
        // Once mid-stream (only the open session is saved), once after it ended (the list is saved).
        let mid_stream = PlaytimeTracker::restore(&BTreeMap::new(), before.primary_open().as_ref());
        before.handle(TrackerEvent::StreamEnded {
            game_key: Some("ms".into()),
            at: at(7, 10, 0),
        });
        let ended = PlaytimeTracker::restore(&before.left_open_saved(), None);
        for mut tracker in [mid_stream, ended] {
            tracker.handle(TrackerEvent::ProcessTick {
                running: running("ms", "Moon Sweepers"),
                last_input: None,
                foreground: None,
                at: at(8, 0, 0),
            });
            assert!(tracker.primary_open().is_none());
        }
    }

    #[test]
    fn totals_add_pruned_time_and_keep_the_first_recorded_day() {
        let data = PlaytimeData {
            first_recorded: Some(format_local(at(1, 0, 0))),
            pruned: BTreeMap::from([(
                "ms".to_string(),
                PrunedTotal {
                    seconds: 600,
                    last_end: format_local(at(2, 0, 0)),
                },
            )]),
            ..PlaytimeData::default()
        };
        let session = PlaytimeSession {
            game_key: "ms".into(),
            name: "Moon Sweepers".into(),
            start: format_local(at(9, 0, 0)),
            end: format_local(at(9, 5, 0)),
            source: PlaySource::Desk,
        };
        let totals = recorded_totals(&[session], &data, at(10, 0, 0));
        assert_eq!(totals.since, at(1, 0, 0).to_utc());
        assert_eq!(totals.games["ms"].seconds, 900);
        assert_eq!(totals.games["ms"].last_end, at(9, 5, 0).to_utc());
    }

    fn pc_play(place: Place, from: DateTime<Local>, minutes: i64) -> (GameRecord, Play) {
        let mut rec = GameRecord::draft(
            "Minecraft",
            Kind::Game,
            kynthos_catalog::Source::Host,
            from.to_utc(),
        );
        rec.keys = vec!["mc".into()];
        let play = Play {
            id: 1,
            game_id: rec.id.clone(),
            place,
            started_at: from.to_utc(),
            ended_at: Some((from + Duration::minutes(minutes)).to_utc()),
            shape: None,
        };
        (rec, play)
    }

    #[test]
    fn a_missed_desk_play_is_added_once() {
        let plays = [pc_play(Place::Pc, at(12, 0, 0), 90)];
        let added = missed_desk_sessions(&plays, &[], at(1, 0, 0), at(20, 0, 0));
        assert_eq!(added.len(), 1);
        assert_eq!(added[0].game_key, "mc");
        assert_eq!(added[0].source, PlaySource::Desk);
        assert_eq!(added[0].start, format_local(at(12, 0, 0)));
        assert_eq!(added[0].end, format_local(at(13, 30, 0)));
        // A second start finds it recorded.
        assert!(missed_desk_sessions(&plays, &added, at(1, 0, 0), at(21, 0, 0)).is_empty());
    }

    #[test]
    fn overlapping_short_stream_early_and_expired_plays_are_not_added() {
        let recorded = [PlaytimeSession {
            game_key: "MC".into(),
            name: "Minecraft".into(),
            start: format_local(at(13, 0, 0)),
            end: format_local(at(14, 0, 0)),
            source: PlaySource::Stream,
        }];
        let first = at(10, 0, 0);
        let none = |play: (GameRecord, Play), now| {
            assert!(missed_desk_sessions(&[play], &recorded, first, now).is_empty());
        };
        none(pc_play(Place::Pc, at(12, 30, 0), 60), at(20, 0, 0));
        none(pc_play(Place::Pc, at(15, 0, 0), 1), at(20, 0, 0));
        none(
            pc_play(Place::Stream("Phone".into()), at(15, 0, 0), 60),
            at(20, 0, 0),
        );
        none(pc_play(Place::Pc, at(9, 0, 0), 30), at(20, 0, 0));
        none(
            pc_play(Place::Pc, at(15, 0, 0), 60),
            at(20, 0, 0) + Duration::days(KEEP_DAYS + 1),
        );
    }

    #[test]
    fn a_launched_game_with_no_process_to_see_survives_a_restart() {
        let mut tracker = PlaytimeTracker::default();
        tracker.handle(TrackerEvent::LocalLaunched {
            game_key: "mc".into(),
            name: "Minecraft".into(),
            at: at(17, 51, 0),
        });
        tracker.handle(TrackerEvent::ProcessTick {
            running: Vec::new(),
            last_input: None,
            foreground: None,
            at: at(19, 21, 0),
        });
        let kept = PlaytimeTracker::recover_open(tracker.primary_open(), at(19, 23, 0)).unwrap();
        assert_eq!(kept.end, format_local(at(19, 21, 0)));
    }
}
