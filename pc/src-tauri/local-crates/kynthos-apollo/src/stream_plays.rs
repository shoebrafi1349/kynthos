//! Stream plays in the catalog (docs/architecture/game-catalog.md, step 5): the host poll's sessions
//! (`history::History`, kept in memory as the tracker) become catalog plays, and the history the phone, TV and PC
//! read is built back from the catalog, so plays on this PC count too.
//!
//! While a stream runs, when it was last seen is noted (at most once a minute) in `stream-seen.json` beside the
//! catalog. A play left open by a crash or a shut-down PC is ended at that time on the next start.

use crate::history::{AppStats, History, Session, SessionEvent};
use crate::profile::Orientation as OldOrientation;
use crate::views::game_key;
use chrono::{DateTime, Utc};
use kynthos_catalog::{
    CatalogStore, GameId, GameRecord, Kind, ListFilter, Orientation, Place, Play,
};
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::Mutex;

/// The device name history shows for plays on this PC.
pub const PC_DEVICE: &str = "PC";
/// How often "still streaming" is written down.
const NOTE_EVERY: chrono::Duration = chrono::Duration::seconds(60);

pub struct StreamPlays {
    /// The open catalog play for each running session, by host entry (upper case) and start time.
    open: Mutex<HashMap<(String, i64), i64>>,
    /// Running sessions left out because the game was already open as a play on this PC.
    covered: Mutex<HashSet<(String, i64)>>,
    /// Play id to when it was last seen (UTC millis), mirrored in the seen file.
    seen: Mutex<HashMap<i64, i64>>,
    seen_file: Option<PathBuf>,
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn new_shape(o: OldOrientation) -> Orientation {
    match o {
        OldOrientation::Landscape => Orientation::Landscape,
        OldOrientation::Portrait => Orientation::Portrait,
    }
}

fn old_shape(o: Orientation) -> OldOrientation {
    match o {
        Orientation::Landscape => OldOrientation::Landscape,
        Orientation::Portrait => OldOrientation::Portrait,
    }
}

fn key(s: &Session) -> (String, i64) {
    (
        s.app_uuid.trim().to_uppercase(),
        s.started_at.timestamp_millis(),
    )
}

impl StreamPlays {
    pub fn new(folder: Option<&Path>) -> Self {
        let seen_file = folder.map(|f| f.join("stream-seen.json"));
        let seen = seen_file.as_deref().map(read_seen).unwrap_or_default();
        Self {
            open: Mutex::new(HashMap::new()),
            covered: Mutex::new(HashSet::new()),
            seen: Mutex::new(seen),
            seen_file,
        }
    }

    /// At startup: stream plays left open end at the last time they were seen (or with no time, when never).
    /// Returns how many were closed.
    pub fn close_left_open(&self, store: &mut CatalogStore) -> usize {
        let open = match store.open_plays() {
            Ok(p) => p,
            Err(e) => {
                tracing::warn!("cannot read open plays: {e}");
                return 0;
            }
        };
        let mut closed = 0;
        for play in open
            .into_iter()
            .filter(|p| matches!(p.place, Place::Stream(_)))
        {
            let at = lock(&self.seen)
                .get(&play.id)
                .and_then(|ms| DateTime::from_timestamp_millis(*ms))
                .filter(|t| *t <= Utc::now())
                .unwrap_or(play.started_at);
            match store.end_play(play.id, at) {
                Ok(()) => closed += 1,
                Err(e) => tracing::warn!("cannot end play {}: {e}", play.id),
            }
        }
        let mut seen = lock(&self.seen);
        seen.clear();
        self.write_seen(&seen);
        closed
    }

    /// Applies what one poll changed to the catalog. Returns true when a session of a host entry the catalog does
    /// not know yet was seen, so the caller can ask for a host sync (which imports it).
    pub fn apply(&self, store: &mut CatalogStore, events: &[SessionEvent]) -> bool {
        let mut saw_unknown = false;
        for event in events {
            if let SessionEvent::Started(s) = event {
                saw_unknown |= self.started(store, s);
            } else if let SessionEvent::Ended(s) = event {
                self.ended(store, s);
            }
        }
        saw_unknown
    }

    /// Starts the catalog play for a stream. Returns true when the host entry is not in the catalog yet.
    fn started(&self, store: &mut CatalogStore, s: &Session) -> bool {
        let record = match store.find_by_host_app(&s.app_uuid) {
            Ok(Some(r)) => r,
            Ok(None) => {
                // A host entry the catalog does not know yet; the ending is recorded once the sync imports it.
                tracing::info!(
                    "stream of {} not recorded yet: not in the catalog",
                    s.app_name
                );
                return true;
            }
            Err(e) => {
                tracing::warn!("cannot look up {}: {e}", s.app_name);
                return false;
            }
        };
        // `start_play` hands back a play that is already open, so a game open on this PC would be mixed up with
        // the stream. The PC play covers that time.
        let open_on_pc = store.open_plays().is_ok_and(|plays| {
            plays
                .iter()
                .any(|p| p.game_id == record.id && p.place == Place::Pc)
        });
        if open_on_pc {
            tracing::info!(
                "stream of {} not recorded: the game is already open on this PC",
                record.title
            );
            lock(&self.covered).insert(key(s));
            return false;
        }
        let place = Place::Stream(s.device.clone());
        match store.start_play(
            &record.id,
            &place,
            Some(new_shape(s.orientation)),
            s.started_at,
        ) {
            Ok(id) => {
                lock(&self.open).insert(key(s), id);
                self.note(id, s.started_at);
            }
            Err(e) => tracing::warn!("cannot record the stream of {}: {e}", record.title),
        }
        false
    }

    /// Ends the catalog play of a stream. Never ends a play on this PC.
    fn ended(&self, store: &mut CatalogStore, s: &Session) {
        if lock(&self.covered).remove(&key(s)) {
            return;
        }
        let id = lock(&self.open).remove(&key(s));
        let record = store.find_by_host_app(&s.app_uuid).ok().flatten();
        // A session that started before Kynthos did has no id here: its open stream play is found by game.
        let id = id.or_else(|| {
            let record = record.as_ref()?;
            store
                .open_plays()
                .ok()?
                .into_iter()
                .find(|p| p.game_id == record.id && matches!(p.place, Place::Stream(_)))
                .map(|p| p.id)
        });
        let Some(id) = id else {
            // The entry was not in the catalog when the stream started but is now: record the whole stream.
            if let Some(record) = record {
                let place = Place::Stream(s.device.clone());
                if let Err(e) = store.record_play(
                    &record.id,
                    &place,
                    Some(new_shape(s.orientation)),
                    s.started_at,
                    s.last_seen,
                ) {
                    tracing::warn!("cannot record the stream of {}: {e}", record.title);
                }
            }
            return;
        };
        if let Err(e) = store.end_play(id, s.last_seen) {
            tracing::warn!("cannot end the stream of {}: {e}", s.app_name);
        }
        let mut seen = lock(&self.seen);
        if seen.remove(&id).is_some() {
            self.write_seen(&seen);
        }
    }

    /// Notes that the running session was seen now (written at most once a minute).
    pub fn still_running(&self, session: Option<&Session>) {
        let Some(s) = session else { return };
        let Some(id) = lock(&self.open).get(&key(s)).copied() else {
            return;
        };
        let due = lock(&self.seen)
            .get(&id)
            .and_then(|ms| DateTime::from_timestamp_millis(*ms))
            .is_none_or(|last| s.last_seen - last >= NOTE_EVERY);
        if due {
            self.note(id, s.last_seen);
        }
    }

    fn note(&self, id: i64, at: DateTime<Utc>) {
        let mut seen = lock(&self.seen);
        seen.insert(id, at.timestamp_millis());
        self.write_seen(&seen);
    }

    fn write_seen(&self, seen: &HashMap<i64, i64>) {
        let Some(path) = &self.seen_file else { return };
        let map: HashMap<String, i64> = seen.iter().map(|(k, v)| (k.to_string(), *v)).collect();
        let result = serde_json::to_vec(&map)
            .map_err(std::io::Error::other)
            .and_then(|bytes| {
                let tmp = path.with_extension("json.new");
                std::fs::write(&tmp, bytes)?;
                std::fs::rename(&tmp, path)
            });
        if let Err(e) = result {
            tracing::warn!("cannot note the running stream: {e}");
        }
    }
}

fn read_seen(path: &Path) -> HashMap<i64, i64> {
    std::fs::read(path)
        .ok()
        .and_then(|b| serde_json::from_slice::<HashMap<String, i64>>(&b).ok())
        .map(|m| {
            m.into_iter()
                .filter_map(|(k, v)| k.parse().ok().map(|k| (k, v)))
                .collect()
        })
        .unwrap_or_default()
}

/// One game's time as the PC's playtime recorder counted it.
#[derive(Debug, Clone)]
pub struct RecordedGame {
    pub seconds: i64,
    pub last_end: DateTime<Utc>,
}

/// What the recorder knows: when it began, and each game's time since then by game key.
#[derive(Debug, Clone)]
pub struct Recorded {
    pub since: DateTime<Utc>,
    pub games: HashMap<String, RecordedGame>,
}

/// Every key (lower case) the recorder may have filed this game's time under.
pub fn record_keys(rec: &GameRecord) -> HashSet<String> {
    let mut keys: HashSet<String> = rec.keys.iter().map(|k| k.to_lowercase()).collect();
    keys.insert(game_key(rec).to_lowercase());
    if let Some(uuid) = &rec.streaming.host_app_uuid {
        keys.insert(format!("apollo:{uuid}").to_lowercase());
    }
    keys
}

/// The finished plays of games from before the recorder began: the only catalog time that counts as hours.
pub fn older_plays(store: &CatalogStore, since: DateTime<Utc>) -> Vec<(GameRecord, Play)> {
    let mut plays = finished_plays(store);
    plays.retain(|(_, p)| p.ended_at.is_some_and(|end| end <= since));
    plays
}

/// Every finished play of a game (apps left out), with its record.
pub fn finished_plays(store: &CatalogStore) -> Vec<(GameRecord, Play)> {
    let filter = ListFilter {
        kind: Some(Kind::Game),
        include_hidden: true,
    };
    let (records, plays) = match (store.list(&filter), store.recent_plays(usize::MAX)) {
        (Ok(r), Ok(p)) => (r, p),
        (Err(e), _) | (_, Err(e)) => {
            tracing::warn!("cannot read past plays: {e}");
            return Vec::new();
        }
    };
    let by_id: HashMap<&GameId, _> = records.iter().map(|r| (&r.id, r)).collect();
    plays
        .into_iter()
        .filter(|p| p.ended_at.is_some())
        .filter_map(|p| Some(((*by_id.get(&p.game_id)?).clone(), p)))
        .collect()
}

/// Replaces each game's hours with the older catalog plays plus the recorder's total, so tiles and pages show
/// the same time as the Playtime page. Apps are not recorded and keep their catalog time.
pub fn apply_recorded(stats: &mut Vec<AppStats>, store: &CatalogStore, recorded: &Recorded) {
    let records = match store.list(&ListFilter {
        kind: Some(Kind::Game),
        include_hidden: true,
    }) {
        Ok(r) => r,
        Err(e) => {
            tracing::warn!("cannot read the catalog for hours: {e}");
            return;
        }
    };
    let mut older: HashMap<GameId, i64> = HashMap::new();
    for (rec, play) in older_plays(store, recorded.since) {
        if let Some(end) = play.ended_at {
            *older.entry(rec.id).or_default() += (end - play.started_at).num_seconds().max(0);
        }
    }
    for rec in &records {
        let Some(uuid) = &rec.streaming.host_app_uuid else {
            continue;
        };
        let keys = record_keys(rec);
        let mine: Vec<&RecordedGame> = recorded
            .games
            .iter()
            .filter(|(k, _)| keys.contains(&k.to_lowercase()))
            .map(|(_, g)| g)
            .collect();
        let total =
            older.get(&rec.id).copied().unwrap_or(0) + mine.iter().map(|g| g.seconds).sum::<i64>();
        if let Some(entry) = stats
            .iter_mut()
            .find(|s| s.app_uuid.eq_ignore_ascii_case(uuid))
        {
            entry.total_seconds = total;
        } else if let Some(last) = mine.iter().map(|g| g.last_end).max() {
            stats.push(AppStats {
                app_uuid: uuid.clone(),
                app_name: rec.title.clone(),
                plays: 1,
                total_seconds: total,
                last_played: last,
                last_device: PC_DEVICE.to_string(),
            });
        }
    }
    stats.sort_by_key(|s| std::cmp::Reverse(s.last_played));
}

/// The history as the phone, TV and PC read it, built from the catalog: every play of a game with a host entry
/// (streams with their device, plays on this PC as "PC"), oldest first. `limit` keeps the newest.
pub fn history_from_catalog(store: &CatalogStore, limit: usize) -> History {
    let records = match store.list(&ListFilter {
        kind: None,
        include_hidden: true,
    }) {
        Ok(r) => r,
        Err(e) => {
            tracing::warn!("cannot read the catalog for history: {e}");
            return History::default();
        }
    };
    let by_id: HashMap<&GameId, _> = records.iter().map(|r| (&r.id, r)).collect();
    let plays = store.recent_host_plays(limit).unwrap_or_else(|e| {
        tracing::warn!("cannot read plays: {e}");
        Vec::new()
    });
    let now = Utc::now();
    let mut sessions: Vec<Session> = plays
        .into_iter()
        .filter_map(|p| {
            let r = by_id.get(&p.game_id)?;
            let uuid = r.streaming.host_app_uuid.clone()?;
            let device = match &p.place {
                Place::Pc => PC_DEVICE.to_string(),
                Place::Stream(d) => d.clone(),
            };
            Some(Session {
                app_uuid: uuid,
                app_name: r.title.clone(),
                device,
                orientation: old_shape(p.shape.unwrap_or(r.streaming.orientation)),
                started_at: p.started_at,
                last_seen: p.ended_at.unwrap_or(now),
                ended: p.ended_at.is_some(),
            })
        })
        .collect();
    sessions.reverse();
    History { sessions }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::history::Observation;
    use chrono::TimeZone;
    use kynthos_catalog::Source;

    fn t(min: i64) -> DateTime<Utc> {
        Utc.with_ymd_and_hms(2026, 11, 1, 20, 0, 0).unwrap() + chrono::Duration::minutes(min)
    }

    fn store_with_game() -> (CatalogStore, GameRecord) {
        let mut s = CatalogStore::open_in_memory().unwrap();
        let mut g = GameRecord::draft("Palworld", Kind::Game, Source::Host, t(0));
        g.streaming.host_app_uuid = Some("PAL-1".into());
        let g = s.insert(&g, t(0)).unwrap();
        (s, g)
    }

    fn poll(
        h: &mut History,
        at: i64,
        uuid: &str,
        who: &[&str],
        shape: OldOrientation,
    ) -> Vec<SessionEvent> {
        let connected: Vec<String> = who.iter().map(|s| s.to_string()).collect();
        h.observe_events(&Observation {
            now: t(at),
            app_uuid: uuid,
            app_name: "Palworld",
            connected: &connected,
            orientation: shape,
        })
    }

    #[test]
    fn a_stream_becomes_one_catalog_play_with_device_shape_and_times() {
        let (mut s, g) = store_with_game();
        let plays = StreamPlays::new(None);
        let mut h = History::default();
        // Polled every minute (the real poll is every 10 seconds) for half an hour, then the stream stops.
        for m in 1..=30 {
            let ev = poll(
                &mut h,
                m,
                "PAL-1",
                &["Example Phone"],
                OldOrientation::Portrait,
            );
            plays.apply(&mut s, &ev);
        }
        plays.apply(
            &mut s,
            &poll(&mut h, 31, "", &[], OldOrientation::Landscape),
        );
        let p = s.plays(&g.id).unwrap();
        assert_eq!(p.len(), 1);
        assert_eq!(p[0].place, Place::Stream("Example Phone".into()));
        assert_eq!(p[0].shape, Some(Orientation::Portrait));
        assert_eq!((p[0].started_at, p[0].ended_at), (t(1), Some(t(30))));
    }

    #[test]
    fn a_stream_of_an_unknown_entry_is_not_recorded_and_breaks_nothing() {
        let (mut s, _) = store_with_game();
        let plays = StreamPlays::new(None);
        let mut h = History::default();
        plays.apply(
            &mut s,
            &poll(&mut h, 1, "OTHER", &["TV"], OldOrientation::Landscape),
        );
        plays.apply(&mut s, &poll(&mut h, 5, "", &[], OldOrientation::Landscape));
        assert!(s.open_plays().unwrap().is_empty());
    }

    #[test]
    fn a_stream_of_a_game_open_on_this_pc_leaves_the_pc_play_alone() {
        let (mut s, g) = store_with_game();
        s.start_play(&g.id, &Place::Pc, None, t(0)).unwrap();
        let plays = StreamPlays::new(None);
        let mut h = History::default();
        plays.apply(
            &mut s,
            &poll(&mut h, 1, "PAL-1", &["TV"], OldOrientation::Landscape),
        );
        plays.apply(&mut s, &poll(&mut h, 5, "", &[], OldOrientation::Landscape));
        let all = s.plays(&g.id).unwrap();
        assert_eq!(all.len(), 1);
        assert_eq!(all[0].place, Place::Pc);
        assert!(all[0].ended_at.is_none());
    }

    #[test]
    fn a_stream_started_before_its_entry_was_imported_is_recorded_when_it_ends() {
        let mut s = CatalogStore::open_in_memory().unwrap();
        let plays = StreamPlays::new(None);
        let mut h = History::default();
        let ev = poll(&mut h, 1, "PAL-1", &["TV"], OldOrientation::Landscape);
        assert!(plays.apply(&mut s, &ev), "an unknown entry is reported");
        let mut g = GameRecord::draft("Palworld", Kind::Game, Source::Host, t(0));
        g.streaming.host_app_uuid = Some("PAL-1".into());
        let g = s.insert(&g, t(2)).unwrap();
        for m in 2..=9 {
            let ev = poll(&mut h, m, "PAL-1", &["TV"], OldOrientation::Landscape);
            assert!(!plays.apply(&mut s, &ev));
        }
        let ev = poll(&mut h, 10, "", &[], OldOrientation::Landscape);
        assert!(!plays.apply(&mut s, &ev));
        let all = s.plays(&g.id).unwrap();
        assert_eq!(all.len(), 1);
        assert_eq!(all[0].place, Place::Stream("TV".into()));
        assert_eq!((all[0].started_at, all[0].ended_at), (t(1), Some(t(9))));
    }

    #[test]
    fn a_play_left_open_by_a_crash_ends_when_last_seen() {
        let dir = std::env::temp_dir().join(format!("kynthos-plays-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let (mut s, g) = store_with_game();
        {
            let plays = StreamPlays::new(Some(&dir));
            let mut h = History::default();
            for m in 1..=20 {
                let ev = poll(&mut h, m, "PAL-1", &["TV"], OldOrientation::Landscape);
                plays.apply(&mut s, &ev);
                plays.still_running(h.open_session());
            }
        }
        // Kynthos crashed mid-stream; the next start closes the play at the last note.
        let again = StreamPlays::new(Some(&dir));
        assert_eq!(again.close_left_open(&mut s), 1);
        assert_eq!(s.plays(&g.id).unwrap()[0].ended_at, Some(t(20)));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn history_is_built_from_the_catalog_with_pc_plays_as_pc() {
        let (mut s, g) = store_with_game();
        s.record_play(
            &g.id,
            &Place::Stream("S24".into()),
            Some(Orientation::Portrait),
            t(1),
            t(31),
        )
        .unwrap();
        s.record_play(&g.id, &Place::Pc, None, t(40), t(100))
            .unwrap();
        let h = history_from_catalog(&s, 100);
        let recent = h.recent(10);
        assert_eq!(recent[0].device, PC_DEVICE);
        assert_eq!(recent[1].orientation, OldOrientation::Portrait);
        let stats = h.stats();
        assert_eq!(stats.len(), 1);
        assert_eq!(stats[0].app_uuid, "PAL-1");
        assert_eq!((stats[0].plays, stats[0].total_seconds), (2, 90 * 60));
        assert_eq!(stats[0].last_device, PC_DEVICE);
    }

    #[test]
    fn hours_are_older_catalog_plays_plus_the_recorders_total() {
        let (mut s, g) = store_with_game();
        // 30 min before the recorder began; 60 min afterwards that only the recorder's figure counts.
        s.record_play(&g.id, &Place::Pc, None, t(0), t(30)).unwrap();
        s.record_play(&g.id, &Place::Pc, None, t(100), t(160))
            .unwrap();
        let recorded = Recorded {
            since: t(90),
            games: HashMap::from([(
                "apollo:PAL-1".to_string(),
                RecordedGame {
                    seconds: 10 * 60,
                    last_end: t(160),
                },
            )]),
        };
        let mut stats = history_from_catalog(&s, usize::MAX).stats();
        apply_recorded(&mut stats, &s, &recorded);
        assert_eq!((stats.len(), stats[0].total_seconds), (1, 40 * 60));

        // A game only the recorder saw still gets its hours.
        let mut none = Vec::new();
        let (empty, _) = store_with_game();
        apply_recorded(&mut none, &empty, &recorded);
        assert_eq!(none[0].total_seconds, 10 * 60);
    }
}
