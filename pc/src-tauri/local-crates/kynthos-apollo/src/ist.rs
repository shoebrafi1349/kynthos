//! Dates in Indian Standard Time (UTC+5:30), built from plain calendar fields
//! (never `toISOString`-style UTC conversion by the reader).

use chrono::{DateTime, Datelike, Duration, Timelike, Utc};

const IST_OFFSET_MINUTES: i64 = 5 * 60 + 30;

/// The IST wall clock of `at`, as `(year, month, day, hour, minute, second)`.
pub fn fields(at: DateTime<Utc>) -> (i32, u32, u32, u32, u32, u32) {
    let ist = at + Duration::minutes(IST_OFFSET_MINUTES);
    (
        ist.year(),
        ist.month(),
        ist.day(),
        ist.hour(),
        ist.minute(),
        ist.second(),
    )
}

/// "2026-10-09 12:16", for lines shown to a person.
pub fn minute_string(at: DateTime<Utc>) -> String {
    let (y, mo, d, h, mi, _) = fields(at);
    format!("{y:04}-{mo:02}-{d:02} {h:02}:{mi:02}")
}

/// "2026-10-09T12:16:00+05:30", an ISO-like string that names its offset.
pub fn iso_string(at: DateTime<Utc>) -> String {
    let (y, mo, d, h, mi, s) = fields(at);
    format!("{y:04}-{mo:02}-{d:02}T{h:02}:{mi:02}:{s:02}+05:30")
}

/// "261009.1216": two-digit year, month, day, a dot, then hour and minute.
pub fn build_id(at: DateTime<Utc>) -> String {
    let (y, mo, d, h, mi, _) = fields(at);
    format!("{:02}{mo:02}{d:02}.{h:02}{mi:02}", y % 100)
}

/// Days between `then` and `now`, whole days, never negative.
pub fn days_between(then: DateTime<Utc>, now: DateTime<Utc>) -> i64 {
    (now - then).num_days().max(0)
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::TimeZone;

    fn utc(y: i32, mo: u32, d: u32, h: u32, mi: u32) -> DateTime<Utc> {
        Utc.with_ymd_and_hms(y, mo, d, h, mi, 0).unwrap()
    }

    #[test]
    fn utc_evening_is_the_next_ist_morning() {
        let at = utc(2026, 10, 8, 20, 0);
        assert_eq!(minute_string(at), "2026-10-09 01:30");
        assert_eq!(build_id(at), "261009.0130");
        assert_eq!(iso_string(at), "2026-10-09T01:30:00+05:30");
    }

    #[test]
    fn the_year_rolls_over_in_ist_first() {
        assert_eq!(build_id(utc(2026, 12, 31, 19, 0)), "270101.0030");
    }

    #[test]
    fn days_between_never_goes_negative() {
        assert_eq!(
            days_between(utc(2026, 10, 1, 0, 0), utc(2026, 10, 9, 0, 0)),
            8
        );
        assert_eq!(
            days_between(utc(2026, 10, 9, 0, 0), utc(2026, 10, 1, 0, 0)),
            0
        );
    }
}
