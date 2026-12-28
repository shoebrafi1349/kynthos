//! Guest pass: a friend's phone that may only play, only on the home network, and only until the
//! end of the pass. The rules that need no store live here, so the PC app and the hub agree.
//!
//! Everything fails closed: a pass whose end is missing or unreadable is over, and a device with
//! any trace of a pass (`PairedDevice::is_guest`) never counts as an ordinary device.

use chrono::{DateTime, Days, Duration, NaiveTime, TimeZone, Utc};
use serde::{Deserialize, Deserializer};
use serde_json::Value;

/// `PairedDevice::created_via` of a guest. A Kynthos from before guest passes drops the two newer
/// fields when it saves, but keeps this one, so the device is still known as a guest (whose end is
/// missing, so the pass is over).
pub const GUEST_VIA: &str = "guest";

/// A pass made shortly before midnight still lasts this long.
pub fn shortest_pass() -> Duration {
    Duration::hours(1)
}

/// What one press on "One more hour" adds.
pub fn one_more() -> Duration {
    Duration::hours(1)
}

/// "One more hour" never moves the end further away than this.
pub fn longest_ahead() -> Duration {
    Duration::hours(24)
}

/// An end further away than this was never given (the longest day has 25 hours): the clock was set
/// back or the file was changed, so the pass does not count.
pub(crate) fn longest_believed() -> Duration {
    Duration::hours(26)
}

/// When a pass made at `now` ends: the next midnight on the clock of `tz`, but never less than an
/// hour away.
pub fn pass_end<Tz: TimeZone>(now: DateTime<Utc>, tz: &Tz) -> DateTime<Utc> {
    let soonest = now + shortest_pass();
    next_midnight(now, tz).map_or(soonest, |midnight| midnight.max(soonest))
}

/// In a few places the clock jumps over midnight itself; the day then starts at the first minute
/// that exists.
fn next_midnight<Tz: TimeZone>(now: DateTime<Utc>, tz: &Tz) -> Option<DateTime<Utc>> {
    let tomorrow = now.with_timezone(tz).date_naive() + Days::new(1);
    let midnight = tomorrow.and_time(NaiveTime::MIN);
    (0..=12).find_map(|quarter| {
        tz.from_local_datetime(&(midnight + Duration::minutes(15 * quarter)))
            .earliest()
            .map(|t| t.with_timezone(&Utc))
    })
}

/// The saved guest marker: only a clear `false` means "not a guest".
pub(crate) fn read_marker<'de, D: Deserializer<'de>>(d: D) -> Result<bool, D::Error> {
    Ok(Value::deserialize(d)? != Value::Bool(false))
}

/// The saved end. One that cannot be read is an end long ago, never "no end".
pub(crate) fn read_end<'de, D: Deserializer<'de>>(d: D) -> Result<Option<DateTime<Utc>>, D::Error> {
    Ok(match Value::deserialize(d)? {
        Value::Null => None,
        v => Some(
            v.as_str()
                .and_then(|t| DateTime::parse_from_rfc3339(t).ok())
                .map_or(DateTime::UNIX_EPOCH, |t| t.with_timezone(&Utc)),
        ),
    })
}

/// What a guest may read: the games, their pictures and what is running.
const GUEST_READS: &[&str] = &[
    "/status",
    "/ping",
    "/events",
    "/home",
    "/library",
    "/library/collections",
    "/library/cover",
    "/art",
    "/img",
    "/session",
    "/pc/info",
    "/pc/ready",
    "/pc/ready/speed",
    "/apollo/apps",
    "/kynthos/latest",
    "/kynthos/apk",
];

/// What a guest may do: start and quit games. No volume, no TV, no waking, no Tonight.
const GUEST_ACTIONS: &[&str] = &[
    "/launch-orientation",
    "/session/end",
    "/stream/live",
    "/streams/report",
    "/host/pair",
];

/// Whether a guest may call `method` on `path` (relative to /api/v1). Shorter than the list of a
/// phone that may only play; everything not listed is refused.
pub(crate) fn guest_allows(method: &str, path: &str) -> bool {
    let path = path.trim_end_matches('/');
    if method.eq_ignore_ascii_case("GET") {
        let parts: Vec<&str> = path.split('/').collect();
        let picture = matches!(parts.as_slice(),
            ["", "covers", id] | ["", "apollo", "apps", id, "image"] if !id.is_empty());
        GUEST_READS.contains(&path) || picture
    } else {
        method.eq_ignore_ascii_case("POST") && GUEST_ACTIONS.contains(&path)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::devices::{DeviceAccess, DeviceRole, PairedDevice};
    use chrono::{FixedOffset, MappedLocalTime, NaiveDate, NaiveDateTime};

    fn utc(text: &str) -> DateTime<Utc> {
        DateTime::parse_from_rfc3339(text)
            .unwrap()
            .with_timezone(&Utc)
    }

    /// A zone with one hour of summer time between two moments of 2026.
    #[derive(Clone, Copy, Debug)]
    struct Summer<const CAIRO: bool>;
    type Berlin = Summer<false>;
    type Cairo = Summer<true>;

    impl<const CAIRO: bool> Summer<CAIRO> {
        fn at(utc_time: &NaiveDateTime) -> FixedOffset {
            let (hours, from, to) = if CAIRO {
                (2, "2026-04-23T22:00:00Z", "2026-10-29T21:00:00Z")
            } else {
                (1, "2026-03-29T01:00:00Z", "2026-10-25T01:00:00Z")
            };
            let t = utc_time.and_utc();
            let summer = t >= utc(from) && t < utc(to);
            FixedOffset::east_opt((hours + i32::from(summer)) * 3600).unwrap()
        }
    }

    impl<const CAIRO: bool> TimeZone for Summer<CAIRO> {
        type Offset = FixedOffset;
        fn from_offset(_: &FixedOffset) -> Self {
            Self
        }
        fn offset_from_local_date(&self, d: &NaiveDate) -> MappedLocalTime<FixedOffset> {
            self.offset_from_local_datetime(&d.and_time(NaiveTime::MIN))
        }
        fn offset_from_local_datetime(&self, t: &NaiveDateTime) -> MappedLocalTime<FixedOffset> {
            let base = if CAIRO { 2 } else { 1 };
            let fits: Vec<_> = [base + 1, base]
                .into_iter()
                .map(|h| FixedOffset::east_opt(h * 3600).unwrap())
                .filter(|o| Self::at(&(*t - *o)) == *o)
                .collect();
            match fits.as_slice() {
                [] => MappedLocalTime::None,
                [one] => MappedLocalTime::Single(*one),
                [a, b, ..] => MappedLocalTime::Ambiguous(*a, *b),
            }
        }
        fn offset_from_utc_date(&self, d: &NaiveDate) -> FixedOffset {
            Self::at(&d.and_time(NaiveTime::MIN))
        }
        fn offset_from_utc_datetime(&self, t: &NaiveDateTime) -> FixedOffset {
            Self::at(t)
        }
    }

    #[test]
    fn a_pass_ends_at_the_next_midnight_in_india_not_in_utc() {
        let ist = FixedOffset::east_opt(5 * 3600 + 1800).unwrap();
        // 21:40 in India: UTC midnight would be 05:30 the next morning.
        assert_eq!(
            pass_end(utc("2026-12-25T16:10:00Z"), &ist),
            utc("2026-12-25T18:30:00Z")
        );
        // 02:00 in India, still the day before in UTC.
        assert_eq!(
            pass_end(utc("2026-12-24T20:30:00Z"), &ist),
            utc("2026-12-25T18:30:00Z")
        );
        // Exactly midnight: the whole new day.
        assert_eq!(
            pass_end(utc("2026-12-25T18:30:00Z"), &ist),
            utc("2026-12-26T18:30:00Z")
        );
    }

    #[test]
    fn a_pass_made_after_eleven_lasts_one_hour() {
        let ist = FixedOffset::east_opt(5 * 3600 + 1800).unwrap();
        // 23:00 still ends at midnight; 23:50 ends at 00:50.
        assert_eq!(
            pass_end(utc("2026-12-25T17:30:00Z"), &ist),
            utc("2026-12-25T18:30:00Z")
        );
        assert_eq!(
            pass_end(utc("2026-12-25T18:20:00Z"), &ist),
            utc("2026-12-25T19:20:00Z")
        );
    }

    #[test]
    fn midnight_is_right_on_the_days_the_clock_changes() {
        // Berlin, 25 October 00:30 summer time: the day has 25 hours.
        let start = utc("2026-10-24T22:30:00Z");
        assert_eq!(
            pass_end(start, &Summer::<false> as &Berlin),
            utc("2026-10-25T23:00:00Z")
        );
        // Berlin, 29 March 00:30 winter time: the day has 23 hours.
        assert_eq!(
            pass_end(utc("2026-03-28T23:30:00Z"), &Summer::<false>),
            utc("2026-03-29T22:00:00Z")
        );
        // Cairo, 23 April 20:00: 24 April starts at 01:00, there is no midnight.
        assert_eq!(
            pass_end(utc("2026-04-23T18:00:00Z"), &Summer::<true> as &Cairo),
            utc("2026-04-23T22:00:00Z")
        );
    }

    fn load(extra: &str) -> PairedDevice {
        serde_json::from_str(&format!(
            r#"{{"id":"a","name":"Phone","access":"full","paired_at":"2026-12-25T10:00:00Z"{extra}}}"#
        ))
        .unwrap()
    }

    #[test]
    fn a_damaged_pass_is_over_and_never_an_ordinary_device() {
        let now = utc("2026-12-25T12:00:00Z");
        for extra in [
            r#","guest":true"#,
            r#","guest":true,"expires_at":null"#,
            r#","guest":true,"expires_at":"soon""#,
            r#","guest":true,"expires_at":17"#,
            r#","guest":"yes","expires_at":{}"#,
            r#","guest":null"#,
            r#","expires_at":"soon""#,
            r#","guest":false,"expires_at":false"#,
            r#","guest":true,"expires_at":"2036-12-25T18:30:00Z""#,
            // What an older Kynthos leaves behind after a save.
            r#","created_via":"guest""#,
        ] {
            let d = load(extra);
            assert!(d.is_guest(), "{extra}");
            assert!(d.is_expired(now), "{extra}");
            assert!(!d.allows("POST", "/pc/power"), "{extra}");
        }
        // A good end without the marker still counts as a guest with that end.
        let d = load(r#","expires_at":"2026-12-25T18:30:00Z""#);
        assert!(d.is_guest() && !d.is_expired(now));
        assert!(d.is_expired(utc("2026-12-25T18:30:00Z")));
    }

    #[test]
    fn older_saved_devices_load_unchanged_and_a_guest_survives_saving() {
        let old = load("");
        assert!(!old.is_guest() && !old.is_expired(utc("2026-12-26T12:00:00Z")));
        assert!(old.allows("POST", "/pc/power"));
        let text = serde_json::to_string(&old).unwrap();
        assert!(!text.contains("guest") && !text.contains("expires_at"));
        let guest = load(r#","guest":true,"expires_at":"2026-12-25T18:30:00Z""#);
        let again: PairedDevice =
            serde_json::from_str(&serde_json::to_string(&guest).unwrap()).unwrap();
        assert!(again.guest && again.expires_at == guest.expires_at);
    }

    #[test]
    fn a_guest_may_only_play_whatever_role_or_access_is_saved() {
        let mut d = load(r#","guest":true,"expires_at":"2026-12-25T18:30:00Z""#);
        for (role, access) in [
            (DeviceRole::Phone, DeviceAccess::Player),
            (DeviceRole::Phone, DeviceAccess::Full),
            (DeviceRole::Tv, DeviceAccess::Full),
        ] {
            (d.role, d.access) = (role, access);
            for (m, path) in [
                ("GET", "/library"),
                ("GET", "/covers/ab"),
                ("GET", "/events"),
                ("GET", "/pc/ready/speed"),
                ("POST", "/session/end"),
                ("POST", "/host/pair"),
            ] {
                assert!(d.allows(m, path), "{m} {path}");
            }
            for (m, path) in [
                ("POST", "/pc/power"),
                ("POST", "/pc/wake"),
                ("POST", "/pc/volume"),
                ("GET", "/pc/unlock"),
                ("GET", "/files"),
                ("GET", "/library/saves"),
                ("POST", "/library/saves/bring-back"),
                ("GET", "/tv/wall"),
                ("GET", "/tv/events"),
                ("POST", "/tv/event"),
                ("POST", "/tonight"),
                ("GET", "/streams/reports"),
                ("GET", "/stream/live"),
                ("GET", "/launcher/layout"),
                ("POST", "/relay/invite"),
                ("POST", "/relay/join"),
                ("POST", "/pair"),
                ("POST", "/library/exe"),
                ("GET", "/covers/"),
                ("DELETE", "/library"),
            ] {
                assert!(!d.allows(m, path), "{m} {path}");
            }
        }
    }
}
