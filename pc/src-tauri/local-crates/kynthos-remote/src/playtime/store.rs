//! Atomic JSON persistence and 400-day retention for playtime history.

use super::model::{KEEP_DAYS, PlaytimeData, format_local, parse_local};
use chrono::{DateTime, Duration, Local};
use std::path::{Path, PathBuf};

/// Path to `remote/playtime.json` inside the app data folder.
pub fn default_path() -> PathBuf {
    crate::lan_config::data_dir()
        .join("remote")
        .join("playtime.json")
}

/// Loads playtime data; a missing file returns empty defaults and a broken file is moved aside.
pub fn load(path: &Path) -> PlaytimeData {
    let Ok(text) = std::fs::read_to_string(path) else {
        return PlaytimeData::default();
    };
    match serde_json::from_str::<PlaytimeData>(&text) {
        Ok(data) => data,
        Err(e) => {
            tracing::error!("playtime.json could not be read ({e}); keeping it aside");
            let aside = path.with_extension("json.broken");
            let _ = std::fs::rename(path, aside);
            PlaytimeData::default()
        }
    }
}

/// Writes playtime data atomically through a `.new` sibling file before renaming.
pub fn save(path: &Path, data: &PlaytimeData) -> Result<(), String> {
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)
            .map_err(|e| format!("Could not save playtime history: {e}"))?;
    }
    let text = serde_json::to_string_pretty(data).map_err(|e| e.to_string())?;
    let tmp = path.with_extension("json.new");
    std::fs::write(&tmp, text).map_err(|e| format!("Could not save playtime history: {e}"))?;
    std::fs::rename(&tmp, path).map_err(|e| format!("Could not save playtime history: {e}"))
}

/// Removes finished sessions older than `KEEP_DAYS` (400 days) relative to `now` in local time.
/// Their time stays in the per-game `pruned` totals. Returns how many sessions were removed.
pub fn prune_old_sessions(data: &mut PlaytimeData, now: DateTime<Local>) -> usize {
    note_first(data);
    let cutoff = now.date_naive() - Duration::days(KEEP_DAYS);
    let before = data.sessions.len();
    let pruned = &mut data.pruned;
    data.sessions.retain(|s| {
        let Some(end) = parse_local(&s.end).or_else(|| parse_local(&s.start)) else {
            return false;
        };
        if end.date_naive() >= cutoff {
            return true;
        }
        let total = pruned.entry(s.game_key.clone()).or_default();
        total.seconds +=
            parse_local(&s.start).map_or(0, |start| (end - start).num_seconds().max(0));
        if parse_local(&total.last_end).is_none_or(|last| end > last) {
            total.last_end = format_local(end);
        }
        false
    });
    before.saturating_sub(data.sessions.len())
}

/// Moves `first_recorded` back to the earliest session on file.
fn note_first(data: &mut PlaytimeData) {
    let first = data
        .sessions
        .iter()
        .map(|s| s.start.as_str())
        .chain(data.first_recorded.as_deref())
        .filter_map(parse_local)
        .min();
    if let Some(first) = first {
        data.first_recorded = Some(format_local(first));
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::playtime::model::{OpenSession, PlaySource, PlaytimeSession, format_local};
    use chrono::TimeZone;

    fn temp_file(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "kynthos-playtime-store-{name}-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir.join("playtime.json")
    }

    fn local_at(year: i32, month: u32, day: u32, hour: u32, min: u32) -> DateTime<Local> {
        let naive = chrono::NaiveDate::from_ymd_opt(year, month, day)
            .unwrap()
            .and_hms_opt(hour, min, 0)
            .unwrap();
        Local.from_local_datetime(&naive).earliest().unwrap()
    }

    #[test]
    fn missing_file_returns_empty_defaults() {
        let p = temp_file("missing");
        assert_eq!(load(&p), PlaytimeData::default());
        let _ = std::fs::remove_dir_all(p.parent().unwrap());
    }

    #[test]
    fn save_and_load_round_trip_and_broken_file_is_kept_aside() {
        let p = temp_file("roundtrip");
        let t1 = local_at(2026, 12, 17, 18, 0);
        let t2 = local_at(2026, 12, 17, 19, 0);
        let data = PlaytimeData {
            sessions: vec![PlaytimeSession {
                game_key: "game-1".into(),
                name: "Witcher 3".into(),
                start: format_local(t1),
                end: format_local(t2),
                source: PlaySource::Stream,
            }],
            open: Some(OpenSession {
                game_key: "game-2".into(),
                name: "Elden Ring".into(),
                start: format_local(t2),
                last_seen: format_local(t2),
                source: PlaySource::Desk,
            }),
            ..PlaytimeData::default()
        };
        save(&p, &data).unwrap();
        assert_eq!(load(&p), data);
        assert!(!p.with_extension("json.new").exists());

        std::fs::write(&p, "{bad json").unwrap();
        assert_eq!(load(&p), PlaytimeData::default());
        assert!(p.with_extension("json.broken").exists());
        let _ = std::fs::remove_dir_all(p.parent().unwrap());
    }

    #[test]
    fn prunes_sessions_older_than_400_days_and_keeps_day_400() {
        let now = local_at(2026, 12, 17, 12, 0);
        let exact_400 = now - Duration::days(400);
        let older_401 = now - Duration::days(401);

        let sessions = vec![
            PlaytimeSession {
                game_key: "old".into(),
                name: "Old Game".into(),
                start: format_local(older_401 - Duration::minutes(30)),
                end: format_local(older_401),
                source: PlaySource::Desk,
            },
            PlaytimeSession {
                game_key: "edge".into(),
                name: "Edge Game".into(),
                start: format_local(exact_400 - Duration::minutes(30)),
                end: format_local(exact_400),
                source: PlaySource::Stream,
            },
            PlaytimeSession {
                game_key: "recent".into(),
                name: "Recent Game".into(),
                start: format_local(now - Duration::minutes(30)),
                end: format_local(now),
                source: PlaySource::Desk,
            },
        ];

        let mut data = PlaytimeData {
            sessions,
            ..PlaytimeData::default()
        };
        let removed = prune_old_sessions(&mut data, now);
        assert_eq!(removed, 1);
        assert_eq!(data.sessions.len(), 2);
        assert_eq!(data.sessions[0].game_key, "edge");
        assert_eq!(data.sessions[1].game_key, "recent");
        // The dropped time and the first recorded day are kept, and a second pass adds nothing.
        assert_eq!(data.pruned["old"].seconds, 30 * 60);
        let first = format_local(older_401 - Duration::minutes(30));
        assert_eq!(data.first_recorded.as_deref(), Some(first.as_str()));
        assert_eq!(prune_old_sessions(&mut data, now), 0);
        assert_eq!(data.pruned["old"].seconds, 30 * 60);
        assert_eq!(data.first_recorded.as_deref(), Some(first.as_str()));
    }
}
