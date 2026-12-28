//! Pure local-time aggregation of playtime sessions into summary and per-game views.

use super::model::{
    DayPlaytime, GamePlaytime, PlaySource, PlaytimeGameInfo, PlaytimeSession, PlaytimeSummary,
    SummaryRange, parse_local,
};
use chrono::{DateTime, Datelike, Duration, Local, NaiveDate, TimeZone};
use std::collections::HashMap;

/// Converts local date `date` to `00:00:00` in `chrono::Local`.
pub fn local_day_start(date: NaiveDate) -> Option<DateTime<Local>> {
    let ndt = date.and_hms_opt(0, 0, 0)?;
    Local
        .from_local_datetime(&ndt)
        .earliest()
        .or_else(|| Local.from_local_datetime(&ndt).latest())
}

/// Returns `(start_date, end_date_inclusive, range_start, range_end_exclusive)` in local time.
pub fn range_bounds(
    range: SummaryRange,
    now: DateTime<Local>,
) -> Option<(NaiveDate, NaiveDate, DateTime<Local>, DateTime<Local>)> {
    let today = now.date_naive();
    let (start_date, end_date) = match range {
        SummaryRange::Week => (today - Duration::days(6), today),
        SummaryRange::Month => (
            NaiveDate::from_ymd_opt(today.year(), today.month(), 1)?,
            today,
        ),
        SummaryRange::LastMonth => {
            let (prev_year, prev_month) = if today.month() == 1 {
                (today.year() - 1, 12)
            } else {
                (today.year(), today.month() - 1)
            };
            let first_this_month = NaiveDate::from_ymd_opt(today.year(), today.month(), 1)?;
            let start = NaiveDate::from_ymd_opt(prev_year, prev_month, 1)?;
            let end = first_this_month.pred_opt()?;
            (start, end)
        }
    };
    let next_day = end_date.succ_opt()?;
    let range_start = local_day_start(start_date)?;
    let range_end = local_day_start(next_day)?;
    Some((start_date, end_date, range_start, range_end))
}

/// Rounds seconds to the nearest whole minute.
fn secs_to_minutes(secs: u64) -> u64 {
    (secs + 30) / 60
}

#[derive(Default)]
struct GameAccum {
    name: String,
    latest_end: Option<DateTime<Local>>,
    stream_secs: u64,
    desk_secs: u64,
}

/// Pure aggregation: `sessions + now + range -> PlaytimeSummary` in local time.
pub fn summarize(
    sessions: &[PlaytimeSession],
    now: DateTime<Local>,
    range: SummaryRange,
) -> PlaytimeSummary {
    let Some((start_date, end_date, range_start, range_end)) = range_bounds(range, now) else {
        return PlaytimeSummary {
            range,
            total_minutes: 0,
            total_stream_minutes: 0,
            per_game: Vec::new(),
            per_day: Vec::new(),
        };
    };

    let mut day_secs: HashMap<NaiveDate, u64> = HashMap::new();
    let mut cursor = start_date;
    while cursor <= end_date {
        day_secs.insert(cursor, 0);
        match cursor.succ_opt() {
            Some(next) => cursor = next,
            None => break,
        }
    }

    let mut games: HashMap<String, GameAccum> = HashMap::new();
    let mut day_games: HashMap<NaiveDate, HashMap<&str, u64>> = HashMap::new();

    for session in sessions {
        let Some(raw_start) = parse_local(&session.start) else {
            continue;
        };
        let Some(raw_end) = parse_local(&session.end) else {
            continue;
        };
        if raw_end <= raw_start {
            continue;
        }
        let s = raw_start.max(range_start);
        let e = raw_end.min(range_end);
        if e <= s {
            continue;
        }

        let secs = u64::try_from((e - s).num_seconds().max(0)).unwrap_or(0);
        if secs == 0 {
            continue;
        }

        let acc = games.entry(session.game_key.clone()).or_default();
        if acc.latest_end.is_none_or(|prev| raw_end >= prev) {
            acc.latest_end = Some(raw_end);
            acc.name = session.name.clone();
        }
        match session.source {
            PlaySource::Stream => acc.stream_secs = acc.stream_secs.saturating_add(secs),
            PlaySource::Desk => acc.desk_secs = acc.desk_secs.saturating_add(secs),
        }

        // Split the clamped interval across local calendar days.
        let mut day = s.date_naive().max(start_date);
        while day <= end_date {
            let Some(day_start) = local_day_start(day) else {
                break;
            };
            let Some(next_day) = day.succ_opt() else {
                break;
            };
            let Some(day_end) = local_day_start(next_day) else {
                break;
            };
            let slice_start = s.max(day_start);
            let slice_end = e.min(day_end);
            if slice_end > slice_start {
                let slice_secs =
                    u64::try_from((slice_end - slice_start).num_seconds().max(0)).unwrap_or(0);
                if let Some(entry) = day_secs.get_mut(&day) {
                    *entry = entry.saturating_add(slice_secs);
                }
                let played = day_games
                    .entry(day)
                    .or_default()
                    .entry(session.game_key.as_str())
                    .or_default();
                *played = played.saturating_add(slice_secs);
            }
            if slice_end >= e {
                break;
            }
            day = next_day;
        }
    }

    let mut per_game: Vec<GamePlaytime> = games
        .into_iter()
        .filter_map(|(game_key, acc)| {
            let stream_minutes = secs_to_minutes(acc.stream_secs);
            let desk_minutes = secs_to_minutes(acc.desk_secs);
            let minutes = stream_minutes.saturating_add(desk_minutes);
            (minutes > 0).then_some(GamePlaytime {
                game_key,
                name: acc.name,
                minutes,
                stream_minutes,
            })
        })
        .collect();

    per_game.sort_by(|a, b| {
        b.minutes
            .cmp(&a.minutes)
            .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
            .then_with(|| a.game_key.cmp(&b.game_key))
    });

    let total_minutes = per_game.iter().map(|g| g.minutes).sum();
    let total_stream_minutes = per_game.iter().map(|g| g.stream_minutes).sum();

    let mut per_day = Vec::new();
    let mut day = start_date;
    while day <= end_date {
        let secs = day_secs.get(&day).copied().unwrap_or(0);
        per_day.push(DayPlaytime {
            date: day.format("%Y-%m-%d").to_string(),
            minutes: secs_to_minutes(secs),
            // Equal times go to the first key, so the answer does not change between calls.
            top_game: day_games.get(&day).and_then(|played| {
                played
                    .iter()
                    .max_by(|a, b| a.1.cmp(b.1).then_with(|| b.0.cmp(a.0)))
                    .map(|(key, _)| (*key).to_string())
            }),
        });
        match day.succ_opt() {
            Some(next) => day = next,
            None => break,
        }
    }

    PlaytimeSummary {
        range,
        total_minutes,
        total_stream_minutes,
        per_game,
        per_day,
    }
}

/// Pure lookup for one game: minutes played this calendar month and last played local date.
pub fn game_info(
    sessions: &[PlaytimeSession],
    key: &str,
    now: DateTime<Local>,
) -> PlaytimeGameInfo {
    let matching: Vec<PlaytimeSession> = sessions
        .iter()
        .filter(|s| s.game_key == key)
        .cloned()
        .collect();
    let month = summarize(&matching, now, SummaryRange::Month);
    let last_date = matching
        .iter()
        .filter_map(|s| {
            let start = parse_local(&s.start)?;
            let end = parse_local(&s.end)?;
            (end > start).then_some(end.date_naive())
        })
        .max();

    PlaytimeGameInfo {
        game_key: key.to_string(),
        minutes_month: month.total_minutes,
        last_played: last_date.map(|d| d.format("%Y-%m-%d").to_string()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::playtime::model::format_local;

    fn at(y: i32, m: u32, d: u32, hh: u32, mm: u32) -> DateTime<Local> {
        let ndt = NaiveDate::from_ymd_opt(y, m, d)
            .unwrap()
            .and_hms_opt(hh, mm, 0)
            .unwrap();
        Local
            .from_local_datetime(&ndt)
            .earliest()
            .or_else(|| Local.from_local_datetime(&ndt).latest())
            .unwrap()
    }

    fn sess(
        key: &str,
        name: &str,
        start: DateTime<Local>,
        end: DateTime<Local>,
        source: PlaySource,
    ) -> PlaytimeSession {
        PlaytimeSession {
            game_key: key.into(),
            name: name.into(),
            start: format_local(start),
            end: format_local(end),
            source,
        }
    }

    #[test]
    fn each_day_names_the_game_played_longest() {
        let now = at(2026, 12, 17, 22, 0);
        let desk = |k, h, m| {
            let start = at(2026, 12, 17, h, 0);
            sess(k, k, start, at(2026, 12, 17, h, m), PlaySource::Desk)
        };
        // Two short sessions of one game beat one longer session of another.
        let sessions = vec![desk("a", 10, 25), desk("b", 12, 40), desk("a", 14, 25)];
        let wk = summarize(&sessions, now, SummaryRange::Week);
        assert_eq!(wk.per_day[6].top_game.as_deref(), Some("a"));
        assert_eq!(wk.per_day[5].top_game, None);
    }

    #[test]
    fn session_crossing_local_midnight_splits_between_both_days() {
        let now = at(2026, 12, 17, 15, 0);
        let sessions = vec![sess(
            "witcher",
            "The Witcher 3",
            at(2026, 12, 16, 23, 30),
            at(2026, 12, 17, 0, 45),
            PlaySource::Stream,
        )];

        let wk = summarize(&sessions, now, SummaryRange::Week);
        assert_eq!(wk.total_minutes, 75);
        assert_eq!(wk.total_stream_minutes, 75);
        assert_eq!(wk.per_day.len(), 7);
        assert_eq!(wk.per_day[5].date, "2026-12-16");
        assert_eq!(wk.per_day[5].minutes, 30);
        assert_eq!(wk.per_day[6].date, "2026-12-17");
        assert_eq!(wk.per_day[6].minutes, 45);
    }

    #[test]
    fn week_month_and_last_month_boundaries_work_across_year_rollover() {
        let jan_now = at(2027, 1, 5, 10, 0);
        let sessions = vec![
            sess(
                "g1",
                "Game 1",
                at(2026, 12, 1, 10, 0),
                at(2026, 12, 1, 11, 0),
                PlaySource::Desk,
            ),
            sess(
                "g1",
                "Game 1",
                at(2026, 12, 31, 23, 30),
                at(2027, 1, 1, 0, 30),
                PlaySource::Stream,
            ),
            sess(
                "g2",
                "Game 2",
                at(2026, 11, 30, 22, 0),
                at(2026, 11, 30, 23, 0),
                PlaySource::Desk,
            ),
        ];

        let last_month = summarize(&sessions, jan_now, SummaryRange::LastMonth);
        assert_eq!(last_month.per_day.len(), 31);
        assert_eq!(last_month.per_day[0].date, "2026-12-01");
        assert_eq!(last_month.per_day[30].date, "2026-12-31");
        assert_eq!(last_month.total_minutes, 90);
        assert_eq!(last_month.total_stream_minutes, 30);

        let month = summarize(&sessions, jan_now, SummaryRange::Month);
        assert_eq!(month.per_day.len(), 5);
        assert_eq!(month.per_day[0].date, "2027-01-01");
        assert_eq!(month.per_day[4].date, "2027-01-05");
        assert_eq!(month.total_minutes, 30);
        assert_eq!(month.total_stream_minutes, 30);

        let week = summarize(&sessions, jan_now, SummaryRange::Week);
        assert_eq!(week.per_day.len(), 7);
        assert_eq!(week.per_day[0].date, "2026-12-30");
        assert_eq!(week.per_day[6].date, "2027-01-05");
        assert_eq!(week.total_minutes, 60);
        assert_eq!(week.total_stream_minutes, 60);
    }

    #[test]
    fn per_game_is_sorted_descending_and_zero_days_are_present() {
        let now = at(2026, 12, 4, 18, 0);
        let sessions = vec![
            sess(
                "b",
                "Small Game",
                at(2026, 12, 2, 14, 0),
                at(2026, 12, 2, 14, 30),
                PlaySource::Desk,
            ),
            sess(
                "a",
                "Big Game",
                at(2026, 12, 1, 20, 0),
                at(2026, 12, 1, 21, 30),
                PlaySource::Stream,
            ),
            sess(
                "a",
                "Big Game",
                at(2026, 12, 4, 10, 0),
                at(2026, 12, 4, 10, 45),
                PlaySource::Desk,
            ),
        ];

        let summary = summarize(&sessions, now, SummaryRange::Month);
        assert_eq!(summary.per_day.len(), 4);
        assert_eq!(
            summary
                .per_day
                .iter()
                .map(|d| (d.date.as_str(), d.minutes))
                .collect::<Vec<_>>(),
            vec![
                ("2026-12-01", 90),
                ("2026-12-02", 30),
                ("2026-12-03", 0),
                ("2026-12-04", 45),
            ]
        );

        assert_eq!(summary.per_game.len(), 2);
        assert_eq!(summary.per_game[0].game_key, "a");
        assert_eq!(summary.per_game[0].minutes, 135);
        assert_eq!(summary.per_game[0].stream_minutes, 90);
        assert_eq!(summary.per_game[1].game_key, "b");
        assert_eq!(summary.per_game[1].minutes, 30);
        assert_eq!(summary.per_game[1].stream_minutes, 0);
        assert_eq!(summary.total_minutes, 165);
        assert_eq!(summary.total_stream_minutes, 90);
    }

    #[test]
    fn game_info_returns_month_minutes_and_last_played_across_months() {
        let now = at(2026, 12, 17, 19, 0);
        let sessions = vec![
            sess(
                "old",
                "NieR",
                at(2026, 11, 22, 16, 0),
                at(2026, 11, 22, 19, 0),
                PlaySource::Stream,
            ),
            sess(
                "w3",
                "Witcher 3",
                at(2026, 12, 10, 20, 0),
                at(2026, 12, 10, 22, 0),
                PlaySource::Desk,
            ),
        ];

        let old_info = game_info(&sessions, "old", now);
        assert_eq!(old_info.minutes_month, 0);
        assert_eq!(old_info.last_played.as_deref(), Some("2026-11-22"));

        let w3_info = game_info(&sessions, "w3", now);
        assert_eq!(w3_info.minutes_month, 120);
        assert_eq!(w3_info.last_played.as_deref(), Some("2026-12-10"));

        let missing = game_info(&sessions, "none", now);
        assert_eq!(missing.minutes_month, 0);
        assert_eq!(missing.last_played, None);
    }
}
