//! Abuse accounting for the pairing request flow (pairing v2.1, docs/pairing-v2-spec.md section 4).
//!
//! Abandoning a request used to be free and invisible, so a relay could start many requests and
//! throw away the ones whose PC side number did not match. Now every request that is replaced,
//! expires unrevealed, or is denied is a strike against its source address; three strikes inside
//! ten minutes block new requests from that address for five minutes. On top of that:
//! 3 creates per minute per address and 6 per minute overall, a 60 second pause after the person
//! presses Deny, and at most one "did not finish" notice per address per ten minutes.
//!
//! Memory only. Time is passed in, so the rules can be tested without waiting.

use chrono::{DateTime, Duration, Utc};
use std::collections::HashMap;
use std::net::IpAddr;

/// An unrevealed request (the PC has seen only the commit) lives this long.
pub const UNREVEALED_SECONDS: i64 = 15;
/// Unrevealed requests at once, over all addresses.
pub const MAX_UNREVEALED: usize = 10;
/// Unrevealed requests at once from one address.
pub const MAX_UNREVEALED_PER_ADDRESS: usize = 3;

const STRIKE_WINDOW_MINUTES: i64 = 10;
const STRIKES_TO_BLOCK: usize = 3;
const BLOCK_MINUTES: i64 = 5;
const CREATES_PER_ADDRESS: usize = 3;
const CREATES_OVERALL: usize = 6;
const CREATE_WINDOW_SECONDS: i64 = 60;
const DENY_COOLDOWN_SECONDS: i64 = 60;
const NOTICE_MINUTES: i64 = 10;
const MAX_NAME_CHARS: usize = 60;

/// Why a new request is refused right now, with the seconds to wait.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Refusal {
    /// Three strikes in ten minutes.
    Blocked(u64),
    /// The person pressed Deny for this address a moment ago.
    Cooldown(u64),
    /// Too many creates this minute (from this address, or overall).
    TooFast(u64),
}

#[derive(Debug, Default)]
pub struct AbuseLedger {
    strikes: HashMap<IpAddr, Vec<DateTime<Utc>>>,
    blocked_until: HashMap<IpAddr, DateTime<Utc>>,
    deny_until: HashMap<IpAddr, DateTime<Utc>>,
    creates: HashMap<IpAddr, Vec<DateTime<Utc>>>,
    creates_all: Vec<DateTime<Utc>>,
    noticed: HashMap<IpAddr, DateTime<Utc>>,
}

fn secs_until(until: DateTime<Utc>, now: DateTime<Utc>) -> u64 {
    (until - now).num_seconds().max(0) as u64 + 1
}

impl AbuseLedger {
    fn forget_old(&mut self, now: DateTime<Utc>) {
        let create_cut = now - Duration::seconds(CREATE_WINDOW_SECONDS);
        self.creates_all.retain(|t| *t > create_cut);
        self.creates.retain(|_, v| {
            v.retain(|t| *t > create_cut);
            !v.is_empty()
        });
        let strike_cut = now - Duration::minutes(STRIKE_WINDOW_MINUTES);
        self.strikes.retain(|_, v| {
            v.retain(|t| *t > strike_cut);
            !v.is_empty()
        });
        self.blocked_until.retain(|_, t| *t > now);
        self.deny_until.retain(|_, t| *t > now);
        let notice_cut = now - Duration::minutes(NOTICE_MINUTES);
        self.noticed.retain(|_, t| *t > notice_cut);
    }

    /// Whether `ip` may start a new request now. Does not count anything.
    pub fn check_create(&mut self, ip: IpAddr, now: DateTime<Utc>) -> Result<(), Refusal> {
        self.forget_old(now);
        if let Some(until) = self.blocked_until.get(&ip) {
            return Err(Refusal::Blocked(secs_until(*until, now)));
        }
        if let Some(until) = self.deny_until.get(&ip) {
            return Err(Refusal::Cooldown(secs_until(*until, now)));
        }
        let window = Duration::seconds(CREATE_WINDOW_SECONDS);
        let mine = self.creates.get(&ip).map_or(0, Vec::len);
        let oldest_mine = self.creates.get(&ip).and_then(|v| v.first().copied());
        if mine >= CREATES_PER_ADDRESS {
            let until = oldest_mine.map_or(now, |t| t + window);
            return Err(Refusal::TooFast(secs_until(until, now)));
        }
        if self.creates_all.len() >= CREATES_OVERALL {
            let until = self.creates_all.first().map_or(now, |t| *t + window);
            return Err(Refusal::TooFast(secs_until(until, now)));
        }
        Ok(())
    }

    /// Counts an accepted create against both create limits.
    pub fn record_create(&mut self, ip: IpAddr, now: DateTime<Utc>) {
        self.creates.entry(ip).or_default().push(now);
        self.creates_all.push(now);
    }

    /// A request from `ip` was replaced, expired unrevealed, or was denied at `at`.
    pub fn strike(&mut self, ip: IpAddr, at: DateTime<Utc>) {
        let cut = at - Duration::minutes(STRIKE_WINDOW_MINUTES);
        let list = self.strikes.entry(ip).or_default();
        list.retain(|t| *t > cut);
        list.push(at);
        if list.len() >= STRIKES_TO_BLOCK {
            let until = at + Duration::minutes(BLOCK_MINUTES);
            let slot = self.blocked_until.entry(ip).or_insert(until);
            *slot = (*slot).max(until);
        }
    }

    /// The person allowed a revealed request from `ip`: its strikes are forgiven.
    pub fn clear_strikes(&mut self, ip: IpAddr) {
        self.strikes.remove(&ip);
        self.blocked_until.remove(&ip);
    }

    /// The person pressed Deny for a request from `ip`.
    pub fn start_cooldown(&mut self, ip: IpAddr, now: DateTime<Utc>) {
        self.deny_until
            .insert(ip, now + Duration::seconds(DENY_COOLDOWN_SECONDS));
    }

    /// Strikes of `ip` that still count at `now` (for tests and diagnostics).
    pub fn strike_count(&self, ip: IpAddr, now: DateTime<Utc>) -> usize {
        let cut = now - Duration::minutes(STRIKE_WINDOW_MINUTES);
        self.strikes
            .get(&ip)
            .map_or(0, |v| v.iter().filter(|t| **t > cut).count())
    }

    /// True at most once per address per ten minutes: the screen may show its notice now.
    pub fn should_notice(&mut self, ip: IpAddr, at: DateTime<Utc>) -> bool {
        let cut = at - Duration::minutes(NOTICE_MINUTES);
        if self.noticed.get(&ip).is_some_and(|t| *t > cut) {
            return false;
        }
        self.noticed.insert(ip, at);
        true
    }
}

/// Characters that show nothing but change how a name reads: bidirectional marks and overrides
/// (U+200E, U+200F, U+202A to U+202E, U+2066 to U+2069, U+061C), zero-width characters (U+200B to
/// U+200D, U+2060, U+FEFF) and the soft hyphen (U+00AD). The phone app and setupLogic.ts use the same set.
pub(crate) fn is_hidden_format_char(c: char) -> bool {
    matches!(
        c,
        '\u{202A}'..='\u{202E}'
            | '\u{2066}'..='\u{2069}'
            | '\u{200B}'..='\u{200F}'
            | '\u{2060}'
            | '\u{FEFF}'
            | '\u{061C}'
            | '\u{00AD}'
    )
}

/// A device name as it is stored and shown: control characters and bidirectional-override
/// characters removed, trimmed, at most 60 characters.
pub fn clean_display_name(raw: &str) -> String {
    let kept: String = raw
        .chars()
        .filter(|c| !c.is_control() && !is_hidden_format_char(*c))
        .collect();
    kept.trim().chars().take(MAX_NAME_CHARS).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn t0() -> DateTime<Utc> {
        DateTime::parse_from_rfc3339("2026-10-14T10:00:00Z")
            .unwrap()
            .with_timezone(&Utc)
    }

    fn ip(n: u8) -> IpAddr {
        IpAddr::from([192, 168, 1, n])
    }

    fn secs(n: i64) -> Duration {
        Duration::seconds(n)
    }

    #[test]
    fn three_strikes_in_ten_minutes_block_for_five_minutes() {
        let mut l = AbuseLedger::default();
        l.strike(ip(5), t0());
        l.strike(ip(5), t0() + secs(100));
        assert!(l.check_create(ip(5), t0() + secs(101)).is_ok());
        l.strike(ip(5), t0() + secs(200));
        let at = t0() + secs(201);
        assert!(matches!(
            l.check_create(ip(5), at),
            Err(Refusal::Blocked(_))
        ));
        assert!(
            l.check_create(ip(6), at).is_ok(),
            "other addresses are not blocked"
        );
        assert!(l.check_create(ip(5), t0() + secs(200 + 299)).is_err());
        assert!(l.check_create(ip(5), t0() + secs(200 + 301)).is_ok());
    }

    #[test]
    fn strikes_older_than_ten_minutes_do_not_add_up() {
        let mut l = AbuseLedger::default();
        l.strike(ip(5), t0());
        l.strike(ip(5), t0() + secs(300));
        l.strike(ip(5), t0() + secs(601));
        assert!(l.check_create(ip(5), t0() + secs(602)).is_ok());
        assert_eq!(l.strike_count(ip(5), t0() + secs(602)), 2);
    }

    #[test]
    fn an_allowed_request_clears_the_strikes_and_a_block() {
        let mut l = AbuseLedger::default();
        for i in 0..3 {
            l.strike(ip(5), t0() + secs(i));
        }
        assert!(l.check_create(ip(5), t0() + secs(5)).is_err());
        l.clear_strikes(ip(5));
        assert!(l.check_create(ip(5), t0() + secs(6)).is_ok());
        assert_eq!(l.strike_count(ip(5), t0() + secs(6)), 0);
    }

    #[test]
    fn three_creates_a_minute_per_address_and_six_overall() {
        let mut l = AbuseLedger::default();
        for i in 0..3 {
            assert!(l.check_create(ip(5), t0() + secs(i)).is_ok());
            l.record_create(ip(5), t0() + secs(i));
        }
        let at = t0() + secs(5);
        assert!(matches!(
            l.check_create(ip(5), at),
            Err(Refusal::TooFast(_))
        ));
        assert!(l.check_create(ip(6), at).is_ok());
        for n in 6..9u8 {
            l.record_create(ip(n), at);
        }
        // Six creates are in the window now: a seventh from a fresh address waits.
        assert!(matches!(
            l.check_create(ip(50), at),
            Err(Refusal::TooFast(_))
        ));
        assert!(l.check_create(ip(50), t0() + secs(62)).is_ok());
        assert!(
            l.check_create(ip(5), t0() + secs(62)).is_ok(),
            "a minute later it may ask again"
        );
    }

    #[test]
    fn a_deny_pauses_the_address_for_sixty_seconds() {
        let mut l = AbuseLedger::default();
        l.start_cooldown(ip(5), t0());
        assert!(matches!(
            l.check_create(ip(5), t0() + secs(59)),
            Err(Refusal::Cooldown(_))
        ));
        assert!(l.check_create(ip(5), t0() + secs(61)).is_ok());
        assert!(l.check_create(ip(6), t0() + secs(1)).is_ok());
    }

    #[test]
    fn a_notice_comes_once_per_address_per_ten_minutes() {
        let mut l = AbuseLedger::default();
        assert!(l.should_notice(ip(5), t0()));
        assert!(!l.should_notice(ip(5), t0() + secs(599)));
        assert!(l.should_notice(ip(6), t0() + secs(1)));
        assert!(l.should_notice(ip(5), t0() + secs(601)));
    }

    #[test]
    fn names_lose_control_and_direction_override_characters() {
        let raw = "  Sam\u{202E}'s\u{2066} TV\u{200F}\u{0007}\n ";
        assert_eq!(clean_display_name(raw), "Sam's TV");
        assert_eq!(
            clean_display_name("\u{202A}\u{202B}\u{202C}\u{202D}\u{2069}"),
            ""
        );
        assert_eq!(clean_display_name(&"x".repeat(100)).chars().count(), 60);
        assert_eq!(clean_display_name("Galaxy S24"), "Galaxy S24");
    }

    #[test]
    fn names_lose_zero_width_and_soft_hyphen_characters() {
        let raw = "Gal\u{200B}a\u{200C}x\u{200D}y\u{2060} S\u{FEFF}2\u{061C}4\u{00AD}";
        assert_eq!(clean_display_name(raw), "Galaxy S24");
        assert_eq!(clean_display_name("\u{200B}\u{FEFF}\u{00AD}"), "");
        for c in ['\u{200E}', '\u{200F}', '\u{061C}', '\u{00AD}', '\u{2060}'] {
            assert!(is_hidden_format_char(c), "{c:?}");
        }
        assert!(!is_hidden_format_char('a'));
    }
}
