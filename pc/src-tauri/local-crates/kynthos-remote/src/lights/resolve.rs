//! Pure light priority resolver, schedule matcher, and manual override expiry logic.
//!
//! Priority order (highest first):
//! 1. Master switch off (`!settings.lights.on`)
//! 2. Signal flash (2.1 s, then back)
//! 3. Screen match
//! 4. Game while streaming (`auto` uses art colour when `games_auto`, `custom`, `profile`, `off`)
//! 5. Manual override (until "Use schedule" or the next schedule boundary)
//! 6. Active schedule (last matching row in list order wins, skipped when paused)
//! 7. Default profile

use super::cities::find_city;
use super::model::{
    City, GameLightMode, GameLightPref, Look, OFF_PROFILE_ID, Schedule, Source, signal_look,
    still_look, validate_hex_color,
};
use super::sun::{SunTimes, sun_times_for_city};
use crate::hw_effects::parse_hhmm;
use crate::hw_settings::HwSettings;
use chrono::{Datelike, Days, NaiveDate, NaiveDateTime, NaiveTime, Timelike};

/// Active signal flash passed into `resolve`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SignalFlash {
    pub id: String,
    pub name: String,
    pub color: String,
}

/// Active streaming game passed into `resolve`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StreamingGameContext {
    pub game_key: String,
    pub title: String,
    pub pref: GameLightPref,
    pub art_color: Option<String>,
}

/// Runtime context needed to resolve the current light look.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ResolveContext {
    pub signal_flash: Option<SignalFlash>,
    pub screen_match_color: Option<String>,
    pub streaming_game: Option<StreamingGameContext>,
    /// Optional precomputed sun times for `now_local.date()`. When `None`, computed from `daylight_city_id`.
    pub sun_times: Option<SunTimes>,
}

/// Resolves a schedule boundary string (`"HH:MM"`, `"sunrise"`, or `"sunset"`) to minutes after midnight.
pub fn resolve_time_str(raw: &str, sun: Option<SunTimes>) -> Option<u32> {
    let trimmed = raw.trim();
    if trimmed.eq_ignore_ascii_case("sunrise") {
        return sun.map(|s| s.sunrise_min);
    }
    if trimmed.eq_ignore_ascii_case("sunset") {
        return sun.map(|s| s.sunset_min);
    }
    parse_hhmm(trimmed)
}

/// Returns whether a schedule matches `(weekday, now_minutes)`.
///
/// Ranges that end before they start (`start > end`) cross midnight, and the day they start counts:
/// - `now >= start`: matches if `weekday` is in `schedule.days`.
/// - `now < end`: matches if `prev_weekday` (`(weekday + 6) % 7`) is in `schedule.days`.
///
/// Equal `start == end` never matches.
pub fn schedule_matches(
    schedule: &Schedule,
    weekday: u8,
    now_minutes: u32,
    sun_today: Option<SunTimes>,
    sun_yesterday: Option<SunTimes>,
) -> bool {
    let prev_weekday = (weekday + 6) % 7;

    // Check today's start (for same-day ranges, or the evening half of an overnight range).
    if schedule.days.contains(&weekday)
        && let (Some(start), Some(end)) = (
            resolve_time_str(&schedule.start, sun_today),
            resolve_time_str(&schedule.end, sun_today),
        )
    {
        if start < end && (start..end).contains(&now_minutes) {
            return true;
        }
        if start > end && now_minutes >= start {
            return true;
        }
    }

    // Check yesterday's overnight range continuing into today before `end`.
    if schedule.days.contains(&prev_weekday)
        && let (Some(start), Some(end)) = (
            resolve_time_str(&schedule.start, sun_yesterday),
            resolve_time_str(&schedule.end, sun_today),
        )
        && start > end
        && now_minutes < end
    {
        return true;
    }

    false
}

/// Finds the active schedule (last matching row in list order wins).
pub fn active_schedule(
    schedules: &[Schedule],
    schedules_paused: bool,
    weekday: u8,
    now_minutes: u32,
    sun_today: Option<SunTimes>,
    sun_yesterday: Option<SunTimes>,
) -> Option<&Schedule> {
    if schedules_paused {
        return None;
    }
    schedules
        .iter()
        .rev()
        .find(|s| schedule_matches(s, weekday, now_minutes, sun_today, sun_yesterday))
}

fn sun_for(city: Option<&City>, date: NaiveDate) -> Option<SunTimes> {
    city.and_then(|c| sun_times_for_city(c, date))
}

fn dt_for(date: NaiveDate, minutes: u32) -> Option<NaiveDateTime> {
    let m = minutes % 1440;
    let time = NaiveTime::from_hms_opt(m / 60, m % 60, 0)?;
    Some(NaiveDateTime::new(date, time))
}

/// Returns the earliest schedule boundary strictly after `after`, or `None` if schedules are paused
/// or no valid schedule boundary exists.
pub fn next_boundary(
    after: NaiveDateTime,
    schedules: &[Schedule],
    schedules_paused: bool,
    city: Option<&City>,
) -> Option<NaiveDateTime> {
    if schedules_paused || schedules.is_empty() {
        return None;
    }
    let mut best: Option<NaiveDateTime> = None;
    let mut consider = |dt: NaiveDateTime| {
        if dt > after && best.is_none_or(|b| dt < b) {
            best = Some(dt);
        }
    };

    for offset in 0u64..=8 {
        let Some(date) = after.date().checked_add_days(Days::new(offset)) else {
            continue;
        };
        let Some(prev_date) = date.pred_opt() else {
            continue;
        };
        let wd = date.weekday().num_days_from_monday() as u8;
        let prev_wd = (wd + 6) % 7;
        let sun_today = sun_for(city, date);
        let sun_yesterday = sun_for(city, prev_date);

        for sched in schedules {
            if sched.days.contains(&wd)
                && let (Some(start), Some(end)) = (
                    resolve_time_str(&sched.start, sun_today),
                    resolve_time_str(&sched.end, sun_today),
                )
                && start != end
            {
                if let Some(dt) = dt_for(date, start) {
                    consider(dt);
                }
                if start < end
                    && let Some(dt) = dt_for(date, end)
                {
                    consider(dt);
                }
            }

            if sched.days.contains(&prev_wd)
                && let (Some(start), Some(end)) = (
                    resolve_time_str(&sched.start, sun_yesterday),
                    resolve_time_str(&sched.end, sun_today),
                )
                && start > end
                && let Some(dt) = dt_for(date, end)
            {
                consider(dt);
            }
        }
    }
    best
}

/// Whether a manual override set at `set_at` is still valid at `now` (no schedule boundary crossed).
pub fn is_manual_valid(
    set_at: NaiveDateTime,
    now: NaiveDateTime,
    schedules: &[Schedule],
    schedules_paused: bool,
    city: Option<&City>,
) -> bool {
    if now < set_at {
        return true;
    }
    match next_boundary(set_at, schedules, schedules_paused, city) {
        Some(boundary) => now < boundary,
        None => true,
    }
}

fn default_profile(settings: &HwSettings) -> Option<&super::model::Profile> {
    settings
        .profiles
        .iter()
        .find(|p| p.id == settings.default_profile_id)
        .or_else(|| settings.profiles.iter().find(|p| p.id != OFF_PROFILE_ID))
        .or_else(|| settings.profiles.first())
}

/// Pure resolver: returns `(Option<Look>, Source, source_label)` for the given local timestamp,
/// weekday (`0 = Monday .. 6 = Sunday`), settings, and live context.
pub fn resolve(
    now_local: NaiveDateTime,
    weekday: u8,
    settings: &HwSettings,
    context: &ResolveContext,
) -> (Option<Look>, Source, String) {
    // 1. Master switch off
    if !settings.lights.on {
        return (None, Source::Off, "Lights are off".to_string());
    }

    // 2. Signal (held until seen, or 2.1 s preview)
    if let Some(sig) = &context.signal_flash {
        let color = validate_hex_color(&sig.color).unwrap_or_else(|_| "#FFFFFF".to_string());
        let label = if sig.name.starts_with("Signal: ") {
            sig.name.clone()
        } else {
            format!("Signal: {}", sig.name)
        };
        return (Some(signal_look(&color)), Source::Signal, label);
    }

    // 3. Screen match
    if settings.screen_match {
        let color = context
            .screen_match_color
            .as_deref()
            .and_then(|c| validate_hex_color(c).ok())
            .unwrap_or_else(|| "#FFFFFF".to_string());
        return (
            Some(still_look(&color, settings.lights.brightness.max(1))),
            Source::ScreenMatch,
            "Screen match".to_string(),
        );
    }

    // 4. Game while streaming
    if let Some(game) = &context.streaming_game {
        let label = format!("Playing {}", game.title);
        let default_brightness = default_profile(settings)
            .map_or(settings.lights.brightness, |p| p.look.brightness)
            .max(1);
        match game.pref.mode {
            GameLightMode::Off => {
                return (None, Source::Game, label);
            }
            GameLightMode::Custom => {
                if let Some(color) = game
                    .pref
                    .color
                    .as_deref()
                    .and_then(|c| validate_hex_color(c).ok())
                {
                    return (
                        Some(still_look(&color, default_brightness)),
                        Source::Game,
                        label,
                    );
                }
            }
            GameLightMode::Profile => {
                if let Some(pid) = &game.pref.profile_id
                    && let Some(profile) = settings.profiles.iter().find(|p| p.id == *pid)
                {
                    let look = (profile.id != OFF_PROFILE_ID).then(|| profile.look.clone());
                    return (look, Source::Game, label);
                }
            }
            GameLightMode::Auto => {
                if settings.games_auto
                    && let Some(color) = game
                        .art_color
                        .as_deref()
                        .and_then(|c| validate_hex_color(c).ok())
                {
                    return (
                        Some(still_look(&color, default_brightness)),
                        Source::Game,
                        label,
                    );
                }
            }
        }
    }

    // 5. Manual override
    if let Some(manual) = &settings.manual {
        return (
            Some(manual.clone()),
            Source::Manual,
            "Set by you".to_string(),
        );
    }

    // 6. Active schedule (later row wins)
    let city = settings.daylight_city_id.as_deref().and_then(find_city);
    let sun_today = context
        .sun_times
        .or_else(|| sun_for(city.as_ref(), now_local.date()));
    let sun_yesterday = context.sun_times.or_else(|| {
        now_local
            .date()
            .pred_opt()
            .and_then(|d| sun_for(city.as_ref(), d))
    });
    let now_minutes = now_local.hour() * 60 + now_local.minute();
    if let Some(sched) = active_schedule(
        &settings.schedules,
        settings.schedules_paused,
        weekday,
        now_minutes,
        sun_today,
        sun_yesterday,
    ) {
        let label = format!("Schedule: {}", sched.name);
        let look = match &sched.profile_id {
            None => None,
            Some(pid) => settings
                .profiles
                .iter()
                .find(|p| p.id == *pid)
                .or_else(|| default_profile(settings))
                .and_then(|p| (p.id != OFF_PROFILE_ID).then(|| p.look.clone())),
        };
        return (look, Source::Schedule, label);
    }

    // 7. Default profile
    if let Some(profile) = default_profile(settings) {
        let look = (profile.id != OFF_PROFILE_ID).then(|| profile.look.clone());
        return (look, Source::Default, profile.name.clone());
    }

    (None, Source::Default, "Default".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::lights::model::Profile;

    fn dt(y: i32, m: u32, d: u32, hh: u32, mm: u32) -> NaiveDateTime {
        NaiveDate::from_ymd_opt(y, m, d)
            .unwrap()
            .and_hms_opt(hh, mm, 0)
            .unwrap()
    }

    fn settings_with_schedule() -> HwSettings {
        let mut s = HwSettings::default();
        s.schedules.push(Schedule {
            id: "weeknights".into(),
            name: "Weeknights".into(),
            days: vec![0, 1, 2, 3, 4],
            start: "22:00".into(),
            end: "07:00".into(),
            profile_id: None,
        });
        s
    }

    #[test]
    fn resolve_priority_table_respects_every_rung() {
        let now = dt(2026, 12, 17, 23, 0); // Thursday 23:00 (inside Weeknights)
        let wd = now.weekday().num_days_from_monday() as u8;
        let mut s = settings_with_schedule();
        s.manual = Some(still_look("#112233", 60));
        s.screen_match = true;

        let mut ctx = ResolveContext {
            signal_flash: Some(SignalFlash {
                id: "download_done".into(),
                name: "Download finished".into(),
                color: "#4CD6A0".into(),
            }),
            screen_match_color: Some("#ABCDEF".into()),
            streaming_game: Some(StreamingGameContext {
                game_key: "elden".into(),
                title: "Elden Ring".into(),
                pref: GameLightPref {
                    mode: GameLightMode::Auto,
                    color: None,
                    profile_id: None,
                },
                art_color: Some("#DAA520".into()),
            }),
            sun_times: None,
        };

        // 1. Master off beats everything
        s.lights.on = false;
        let (look, src, label) = resolve(now, wd, &s, &ctx);
        assert_eq!(
            (look, src, label.as_str()),
            (None, Source::Off, "Lights are off")
        );

        // 2. Signal beats screen match, game, manual, schedule, default
        s.lights.on = true;
        let (look, src, label) = resolve(now, wd, &s, &ctx);
        assert_eq!(src, Source::Signal);
        assert_eq!(label, "Signal: Download finished");
        let sig_look = look.unwrap();
        assert_eq!(sig_look.effect, "breathe");
        assert_eq!(sig_look.speed, 67);
        assert_eq!(sig_look.brightness, 100);
        assert_eq!(sig_look.parts["default"].colors, vec!["#4CD6A0"]);

        // 3. Screen match beats game, manual, schedule, default
        ctx.signal_flash = None;
        let (look, src, label) = resolve(now, wd, &s, &ctx);
        assert_eq!(src, Source::ScreenMatch);
        assert_eq!(label, "Screen match");
        assert_eq!(look.unwrap().parts["default"].colors, vec!["#ABCDEF"]);

        // 4. Streaming game beats manual, schedule, default
        s.screen_match = false;
        let (look, src, label) = resolve(now, wd, &s, &ctx);
        assert_eq!(src, Source::Game);
        assert_eq!(label, "Playing Elden Ring");
        assert_eq!(look.unwrap().parts["default"].colors, vec!["#DAA520"]);

        // 5. Manual beats schedule and default
        ctx.streaming_game = None;
        let (look, src, label) = resolve(now, wd, &s, &ctx);
        assert_eq!(src, Source::Manual);
        assert_eq!(label, "Set by you");
        assert_eq!(look.unwrap().parts["default"].colors, vec!["#112233"]);

        // 6. Active schedule beats default
        s.manual = None;
        let (look, src, label) = resolve(now, wd, &s, &ctx);
        assert_eq!(src, Source::Schedule);
        assert_eq!(label, "Schedule: Weeknights");
        assert!(look.is_none());

        // 7. Paused schedule falls back to default
        s.schedules_paused = true;
        let (look, src, label) = resolve(now, wd, &s, &ctx);
        assert_eq!(src, Source::Default);
        assert_eq!(label, "Chill blue");
        assert!(look.is_some());
    }

    #[test]
    fn game_modes_cover_auto_custom_profile_and_off() {
        let now = dt(2026, 12, 17, 14, 0);
        let wd = now.weekday().num_days_from_monday() as u8;
        let mut s = HwSettings::default();
        let ctx_for = |pref: GameLightPref| ResolveContext {
            streaming_game: Some(StreamingGameContext {
                game_key: "g1".into(),
                title: "Hades".into(),
                pref,
                art_color: Some("#FF4400".into()),
            }),
            ..Default::default()
        };

        // Auto with games_auto=false falls through to default
        s.games_auto = false;
        let (_, src, _) = resolve(now, wd, &s, &ctx_for(GameLightPref::default()));
        assert_eq!(src, Source::Default);

        // Custom color
        let (look, src, label) = resolve(
            now,
            wd,
            &s,
            &ctx_for(GameLightPref {
                mode: GameLightMode::Custom,
                color: Some("#00FF88".into()),
                profile_id: None,
            }),
        );
        assert_eq!(src, Source::Game);
        assert_eq!(label, "Playing Hades");
        assert_eq!(look.unwrap().parts["default"].colors, vec!["#00FF88"]);

        // Profile
        let (look, src, _) = resolve(
            now,
            wd,
            &s,
            &ctx_for(GameLightPref {
                mode: GameLightMode::Profile,
                color: None,
                profile_id: Some("sunset".into()),
            }),
        );
        assert_eq!(src, Source::Game);
        assert_eq!(look.unwrap().effect, "gradient");

        // Off
        let (look, src, _) = resolve(
            now,
            wd,
            &s,
            &ctx_for(GameLightPref {
                mode: GameLightMode::Off,
                color: None,
                profile_id: None,
            }),
        );
        assert_eq!(src, Source::Game);
        assert!(look.is_none());
    }

    #[test]
    fn schedules_across_midnight_later_row_wins_and_sunset_sunrise_work() {
        let mut s = HwSettings {
            daylight_city_id: Some("mumbai".into()),
            ..HwSettings::default()
        };
        s.profiles.push(Profile {
            id: "warm".into(),
            name: "Warm".into(),
            look: still_look("#FFAA00", 70),
            built_in: false,
        });
        // Row 1: Mon-Fri 22:00..07:00 -> off
        s.schedules.push(Schedule {
            id: "night".into(),
            name: "Weeknights".into(),
            days: vec![0, 1, 2, 3, 4],
            start: "22:00".into(),
            end: "07:00".into(),
            profile_id: None,
        });
        // Row 2: Friday sunset..sunrise -> Warm (later row wins on Friday night!)
        s.schedules.push(Schedule {
            id: "fri_sunset".into(),
            name: "Friday evening".into(),
            days: vec![4],
            start: "sunset".into(),
            end: "sunrise".into(),
            profile_id: Some("warm".into()),
        });

        // Saturday 02:00 AM (day 5): Friday (day 4) started at sunset/22:00, so BOTH match, later wins!
        let sat_2am = dt(2026, 12, 19, 2, 0);
        let (_, src, label) = resolve(sat_2am, 5, &s, &ResolveContext::default());
        assert_eq!(src, Source::Schedule);
        assert_eq!(label, "Schedule: Friday evening");

        // Tuesday 02:00 AM (day 1): Monday (day 0) started at 22:00, only Weeknights matches.
        let tue_2am = dt(2026, 12, 15, 2, 0);
        let (look, src, label) = resolve(tue_2am, 1, &s, &ResolveContext::default());
        assert_eq!(src, Source::Schedule);
        assert_eq!(label, "Schedule: Weeknights");
        assert!(look.is_none());

        // Monday 02:00 AM (day 0): Sunday (day 6) is NOT in Mon..Fri, so no schedule matches!
        let mon_2am = dt(2026, 12, 14, 2, 0);
        let (_, src, _) = resolve(mon_2am, 0, &s, &ResolveContext::default());
        assert_eq!(src, Source::Default);

        // Start == end never matches.
        let mut eq = HwSettings::default();
        eq.schedules.push(Schedule {
            id: "noop".into(),
            name: "Noop".into(),
            days: vec![0, 1, 2, 3, 4, 5, 6],
            start: "12:00".into(),
            end: "12:00".into(),
            profile_id: None,
        });
        let (_, src, _) = resolve(dt(2026, 12, 14, 12, 0), 0, &eq, &ResolveContext::default());
        assert_eq!(src, Source::Default);
    }

    #[test]
    fn manual_override_clears_at_next_schedule_boundary() {
        let s = settings_with_schedule(); // Mon..Fri 22:00..07:00
        let set_at = dt(2026, 12, 17, 21, 30); // Thursday 21:30
        let boundary = next_boundary(set_at, &s.schedules, false, None).unwrap();
        assert_eq!(boundary, dt(2026, 12, 17, 22, 0));

        assert!(is_manual_valid(
            set_at,
            dt(2026, 12, 17, 21, 59),
            &s.schedules,
            false,
            None
        ));
        assert!(!is_manual_valid(
            set_at,
            dt(2026, 12, 17, 22, 0),
            &s.schedules,
            false,
            None
        ));
        assert!(!is_manual_valid(
            set_at,
            dt(2026, 12, 18, 0, 10),
            &s.schedules,
            false,
            None
        ));

        // Setting manual right on 22:00 holds until 07:00 the next morning.
        let at_22 = dt(2026, 12, 17, 22, 0);
        assert_eq!(
            next_boundary(at_22, &s.schedules, false, None),
            Some(dt(2026, 12, 18, 7, 0))
        );
        assert!(is_manual_valid(
            at_22,
            dt(2026, 12, 18, 6, 59),
            &s.schedules,
            false,
            None
        ));
        assert!(!is_manual_valid(
            at_22,
            dt(2026, 12, 18, 7, 0),
            &s.schedules,
            false,
            None
        ));

        // Paused schedules never clear manual.
        assert_eq!(next_boundary(set_at, &s.schedules, true, None), None);
        assert!(is_manual_valid(
            set_at,
            dt(2026, 12, 18, 12, 0),
            &s.schedules,
            true,
            None
        ));
    }

    #[test]
    fn held_signal_resolves_to_breathe_speed_67_and_source_signal() {
        let now = dt(2026, 12, 17, 15, 0);
        let wd = now.weekday().num_days_from_monday() as u8;
        let s = HwSettings::default();
        let ctx = ResolveContext {
            signal_flash: Some(SignalFlash {
                id: "pc_hot".into(),
                name: "PC is too hot".into(),
                color: "#f2b84b".into(),
            }),
            ..Default::default()
        };
        let (look, src, label) = resolve(now, wd, &s, &ctx);
        assert_eq!(src, Source::Signal);
        assert_eq!(label, "Signal: PC is too hot");
        let look = look.expect("held signal resolves to a look");
        assert_eq!(look.effect, "breathe");
        assert_eq!(look.speed, 67);
        assert_eq!(look.brightness, 100);
        assert_eq!(look.wave_style, None);
        assert_eq!(look.parts.len(), 1);
        assert!(look.parts["default"].on);
        assert_eq!(look.parts["default"].colors, vec!["#F2B84B"]);
    }
}
