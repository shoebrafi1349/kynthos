//! Pairing codes: several at once (one per role), single use, short lived,
//! and burned after repeated wrong tries.
//!
//! Wrong tries are counted per source address and per code. An address that has used five tries on
//! a code is out of tries for that code (even with the right one), but the code stays, so one
//! hostile device on the network cannot keep the person next to it from pairing. Each address adds
//! at most five tries to the total, and twenty in total burn the code, so a guesser still only gets
//! a bounded number of tries.

use crate::auth::{DeviceRole, PairError};
use chrono::{DateTime, Duration, Utc};
use rand::Rng;
use std::collections::HashMap;
use std::net::IpAddr;

/// Code lifetime when the code is offered over the home network.
pub const LAN_CODE_MINUTES: i64 = 10;
/// Code lifetime over Tailscale (and the default).
pub const TAILSCALE_CODE_MINUTES: i64 = 5;
/// Wrong tries one address gets on a code before it is out of tries for that code.
pub const MAX_CODE_FAILURES: u32 = 5;
/// Wrong tries from all addresses together before a code is thrown away.
pub const MAX_CODE_FAILURES_TOTAL: u32 = 20;
/// Codes kept at once.
pub const MAX_CODES: usize = 3;

/// Which way a code was offered; decides its lifetime and is remembered on the device.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Via {
    Lan,
    Tailscale,
    Local,
    /// A guest pass that ends at `until`. Only for the home network.
    Guest {
        until: DateTime<Utc>,
    },
}

impl Via {
    pub fn ttl_minutes(self) -> i64 {
        match self {
            Via::Lan | Via::Guest { .. } => LAN_CODE_MINUTES,
            Via::Tailscale | Via::Local => TAILSCALE_CODE_MINUTES,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Via::Lan => "lan",
            Via::Tailscale => "tailscale",
            Via::Local => "local",
            Via::Guest { .. } => kynthos_hub_core::guest::GUEST_VIA,
        }
    }

    /// The end of the pass, for a guest code.
    pub fn guest_until(self) -> Option<DateTime<Utc>> {
        match self {
            Via::Guest { until } => Some(until),
            _ => None,
        }
    }
}

#[derive(Debug, Clone)]
struct PendingCode {
    code: String,
    role: DeviceRole,
    via: Via,
    expires_at: DateTime<Utc>,
    failures_by_ip: HashMap<Option<IpAddr>, u32>,
    failures_total: u32,
}

#[derive(Debug, Default)]
pub struct PairCodes {
    codes: Vec<PendingCode>,
}

/// Compares without exiting early on the first differing byte.
pub fn constant_time_eq(a: &str, b: &str) -> bool {
    a.len() == b.len()
        && a.bytes()
            .zip(b.bytes())
            .fold(0u8, |acc, (x, y)| acc | (x ^ y))
            == 0
}

fn random_code() -> String {
    format!("{:06}", rand::rng().random_range(0..1_000_000))
}

impl PairCodes {
    /// Starts a window for `role` (replacing that role's old code) and returns the code. A guest code
    /// is never open next to another one, so what is being paired is never in doubt.
    pub fn issue(
        &mut self,
        now: DateTime<Utc>,
        role: DeviceRole,
        via: Via,
    ) -> (String, DateTime<Utc>) {
        let guest = via.guest_until().is_some();
        self.codes.retain(|c| {
            c.role != role && c.expires_at > now && !guest && c.via.guest_until().is_none()
        });
        let mut code = random_code();
        while self.codes.iter().any(|c| c.code == code) {
            code = random_code();
        }
        let expires_at = now + Duration::minutes(via.ttl_minutes());
        self.codes.push(PendingCode {
            code: code.clone(),
            role,
            via,
            expires_at,
            failures_by_ip: HashMap::new(),
            failures_total: 0,
        });
        while self.codes.len() > MAX_CODES {
            self.codes.remove(0);
        }
        (code, expires_at)
    }

    pub fn cancel(&mut self) {
        self.codes.clear();
    }

    /// The latest expiry among live codes, if any are open.
    pub fn open_until(&mut self, now: DateTime<Utc>) -> Option<DateTime<Utc>> {
        self.codes.retain(|c| c.expires_at > now);
        self.codes.iter().map(|c| c.expires_at).max()
    }

    /// The role of the code opened most recently and still alive: what the person is pairing
    /// right now (the "session type").
    pub fn latest_role(&mut self, now: DateTime<Utc>) -> Option<DeviceRole> {
        self.codes.retain(|c| c.expires_at > now);
        self.codes.last().map(|c| c.role)
    }

    /// The end of the pass being given out right now, when the open code is a guest code.
    pub fn guest_session(&self, now: DateTime<Utc>) -> Option<DateTime<Utc>> {
        let live = |c: &&PendingCode| c.expires_at > now;
        let mut open = self.codes.iter().filter(live);
        open.find_map(|c| c.via.guest_until())
    }

    /// Exchanges a code: removes it and returns its role and how it was offered.
    pub fn redeem(
        &mut self,
        code: &str,
        now: DateTime<Utc>,
        ip: Option<IpAddr>,
    ) -> Result<(DeviceRole, Via), PairError> {
        self.lookup(code, now, ip, true)
    }

    /// Like `redeem` but leaves a right code in place (the person still has to allow the device).
    /// Wrong tries count the same way.
    pub fn check(
        &mut self,
        code: &str,
        now: DateTime<Utc>,
        ip: Option<IpAddr>,
    ) -> Result<(DeviceRole, Via), PairError> {
        self.lookup(code, now, ip, false)
    }

    /// Whether `code` is a live code right now. Changes nothing and counts no failure, so a
    /// guess can be told from the real thing without burning anything.
    pub fn is_live(&self, code: &str, now: DateTime<Utc>) -> bool {
        let code = code.trim();
        self.codes.iter().fold(false, |hit, c| {
            constant_time_eq(&c.code, code) & (now <= c.expires_at) | hit
        })
    }

    fn lookup(
        &mut self,
        code: &str,
        now: DateTime<Utc>,
        ip: Option<IpAddr>,
        consume: bool,
    ) -> Result<(DeviceRole, Via), PairError> {
        if self.codes.is_empty() {
            return Err(PairError::NoCode);
        }
        let code = code.trim();
        let mut hit = None;
        for (i, c) in self.codes.iter().enumerate() {
            if constant_time_eq(&c.code, code) {
                hit = Some(i);
            }
        }
        if let Some(i) = hit {
            if now > self.codes[i].expires_at {
                self.codes.remove(i);
                return Err(PairError::Expired);
            }
            if self.codes[i].failures_by_ip.get(&ip).copied().unwrap_or(0) >= MAX_CODE_FAILURES {
                return Err(PairError::TooManyAttempts);
            }
            let (role, via) = (self.codes[i].role, self.codes[i].via);
            if consume {
                self.codes.remove(i);
            }
            return Ok((role, via));
        }
        if self.codes.iter().all(|c| now > c.expires_at) {
            self.codes.clear();
            return Err(PairError::Expired);
        }
        self.codes.retain(|c| now <= c.expires_at);
        Err(if self.count_failure(ip) {
            PairError::TooManyAttempts
        } else {
            PairError::Wrong
        })
    }

    /// Counts one wrong try from `ip` against every live code; true when this address is out of
    /// tries on a code or a code was burned by the total. A code is thrown away only by the total.
    fn count_failure(&mut self, ip: Option<IpAddr>) -> bool {
        let mut limited = false;
        for c in &mut self.codes {
            let mine = c.failures_by_ip.entry(ip).or_insert(0);
            if *mine < MAX_CODE_FAILURES {
                *mine += 1;
                c.failures_total += 1;
            }
            limited |= *mine >= MAX_CODE_FAILURES || c.failures_total >= MAX_CODE_FAILURES_TOTAL;
        }
        self.codes
            .retain(|c| c.failures_total < MAX_CODE_FAILURES_TOTAL);
        limited
    }

    /// A wrong guess that was turned away by a lock before it was compared with the codes still
    /// counts against the live codes, like any other wrong try: an address that keeps guessing
    /// while the endpoint is locked cannot probe for free. The caller answers it exactly like any
    /// other locked request.
    pub fn count_blocked_guess(&mut self, now: DateTime<Utc>, ip: Option<IpAddr>) {
        self.codes.retain(|c| now <= c.expires_at);
        self.count_failure(ip);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn now() -> DateTime<Utc> {
        DateTime::parse_from_rfc3339("2026-10-09T10:00:00Z")
            .unwrap()
            .with_timezone(&Utc)
    }

    fn wrong_for(code: &str) -> &'static str {
        if code == "000000" { "111111" } else { "000000" }
    }

    fn ip(n: u8) -> Option<IpAddr> {
        Some(IpAddr::from([192, 168, 1, n]))
    }

    #[test]
    fn lan_codes_live_ten_minutes_and_tailscale_codes_five() {
        let mut c = PairCodes::default();
        let (_, lan) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        let (_, ts) = c.issue(now(), DeviceRole::Tv, Via::Tailscale);
        assert_eq!(lan - now(), Duration::minutes(10));
        assert_eq!(ts - now(), Duration::minutes(5));
    }

    #[test]
    fn a_code_works_once_and_carries_role_and_via() {
        let mut c = PairCodes::default();
        let (code, _) = c.issue(now(), DeviceRole::Tv, Via::Lan);
        assert_eq!(c.redeem(&code, now(), None), Ok((DeviceRole::Tv, Via::Lan)));
        assert_eq!(c.redeem(&code, now(), None), Err(PairError::NoCode));
    }

    #[test]
    fn check_leaves_a_right_code_in_place_until_it_is_redeemed() {
        let mut c = PairCodes::default();
        let (code, _) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        assert!(c.check(&code, now(), ip(5)).is_ok());
        assert!(c.check(&code, now(), ip(6)).is_ok());
        assert!(c.redeem(&code, now(), ip(5)).is_ok());
        assert_eq!(c.check(&code, now(), ip(6)), Err(PairError::NoCode));
    }

    #[test]
    fn an_expired_code_is_refused() {
        let mut c = PairCodes::default();
        let (code, _) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        let later = now() + Duration::minutes(11);
        assert_eq!(c.redeem(&code, later, None), Err(PairError::Expired));
    }

    #[test]
    fn five_wrong_tries_use_up_one_address_but_the_code_stays_for_others() {
        let mut c = PairCodes::default();
        let (code, _) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        for _ in 0..MAX_CODE_FAILURES - 1 {
            assert_eq!(
                c.redeem(wrong_for(&code), now(), ip(9)),
                Err(PairError::Wrong)
            );
        }
        assert_eq!(
            c.redeem(wrong_for(&code), now(), ip(9)),
            Err(PairError::TooManyAttempts)
        );
        // That address is out of tries, even with the right code; another address pairs fine.
        assert_eq!(
            c.redeem(&code, now(), ip(9)),
            Err(PairError::TooManyAttempts)
        );
        assert!(c.redeem(&code, now(), ip(5)).is_ok());
    }

    #[test]
    fn one_hostile_address_cannot_burn_the_code_however_long_it_keeps_going() {
        let mut c = PairCodes::default();
        let (code, _) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        for _ in 0..200 {
            let _ = c.redeem(wrong_for(&code), now(), ip(9));
            c.count_blocked_guess(now(), ip(9));
        }
        assert!(c.is_live(&code, now()));
        assert!(c.redeem(&code, now(), ip(5)).is_ok());
    }

    #[test]
    fn wrong_tries_from_different_addresses_do_not_burn_a_code_quickly() {
        let mut c = PairCodes::default();
        let (code, _) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        for n in 0..10u8 {
            assert_eq!(
                c.redeem(wrong_for(&code), now(), ip(100 + n)),
                Err(PairError::Wrong)
            );
        }
        // The person with the right code still gets in.
        assert!(c.redeem(&code, now(), ip(5)).is_ok());
    }

    #[test]
    fn twenty_wrong_tries_in_total_burn_a_code() {
        let mut c = PairCodes::default();
        let (code, _) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        let mut last = Err(PairError::Wrong);
        // One try from each of twenty addresses: no address is out of tries, the total is.
        for n in 0..MAX_CODE_FAILURES_TOTAL as u8 {
            last = c.redeem(wrong_for(&code), now(), ip(100 + n)).map(|_| ());
        }
        assert_eq!(last, Err(PairError::TooManyAttempts));
        assert_eq!(c.redeem(&code, now(), ip(5)), Err(PairError::NoCode));
    }

    #[test]
    fn wrong_guesses_turned_away_by_a_lock_use_up_that_address_but_leave_the_code() {
        let mut c = PairCodes::default();
        let (code, _) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        // Five blocked guesses use up the address like five compared ones, and no more.
        for _ in 0..MAX_CODE_FAILURES {
            c.count_blocked_guess(now(), ip(9));
        }
        assert_eq!(
            c.redeem(&code, now(), ip(9)),
            Err(PairError::TooManyAttempts)
        );
        assert!(c.redeem(&code, now(), ip(5)).is_ok());
    }

    #[test]
    fn blocked_guesses_from_many_addresses_burn_a_code_after_twenty() {
        let mut c = PairCodes::default();
        let (code, _) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        for n in 0..MAX_CODE_FAILURES_TOTAL as u8 - 1 {
            c.count_blocked_guess(now(), ip(100 + n));
        }
        assert!(c.is_live(&code, now()), "nineteen is not enough");
        c.count_blocked_guess(now(), ip(200));
        assert!(!c.is_live(&code, now()));
    }

    #[test]
    fn a_phone_and_a_tv_can_hold_codes_at_the_same_time() {
        let mut c = PairCodes::default();
        let (phone, _) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        let (tv, _) = c.issue(now(), DeviceRole::Tv, Via::Lan);
        assert_ne!(phone, tv);
        assert_eq!(c.redeem(&tv, now(), None).unwrap().0, DeviceRole::Tv);
        assert_eq!(c.redeem(&phone, now(), None).unwrap().0, DeviceRole::Phone);
    }

    #[test]
    fn the_latest_role_is_what_is_being_paired_right_now() {
        let mut c = PairCodes::default();
        assert_eq!(c.latest_role(now()), None);
        c.issue(now(), DeviceRole::Phone, Via::Lan);
        c.issue(now(), DeviceRole::Tv, Via::Lan);
        assert_eq!(c.latest_role(now()), Some(DeviceRole::Tv));
        assert_eq!(c.latest_role(now() + Duration::minutes(11)), None);
    }

    #[test]
    fn a_guest_code_is_never_open_next_to_another_code() {
        let until = now() + Duration::hours(3);
        let mut c = PairCodes::default();
        let (tv, _) = c.issue(now(), DeviceRole::Tv, Via::Lan);
        assert_eq!(c.guest_session(now()), None);
        let (guest, ends) = c.issue(now(), DeviceRole::Phone, Via::Guest { until });
        assert_eq!(ends - now(), Duration::minutes(10));
        assert!(!c.is_live(&tv, now()) || tv == guest);
        assert_eq!(c.guest_session(now()), Some(until));
        assert_eq!(c.guest_session(ends), None);
        assert_eq!(
            c.check(&guest, now(), None),
            Ok((DeviceRole::Phone, Via::Guest { until }))
        );
        let (_, _) = c.issue(now(), DeviceRole::Tv, Via::Lan);
        assert_eq!(c.guest_session(now()), None);
        assert!(c.redeem(&guest, now(), None).is_err() || c.open_until(now()).is_none());
    }

    #[test]
    fn a_new_code_for_the_same_role_replaces_the_old_one() {
        let mut c = PairCodes::default();
        let (first, _) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        let (second, _) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        if first != second {
            assert_eq!(c.redeem(&first, now(), None), Err(PairError::Wrong));
        }
        assert!(c.redeem(&second, now(), None).is_ok());
    }

    #[test]
    fn cancel_and_open_until() {
        let mut c = PairCodes::default();
        assert_eq!(c.open_until(now()), None);
        let (_, exp) = c.issue(now(), DeviceRole::Phone, Via::Lan);
        assert_eq!(c.open_until(now()), Some(exp));
        assert_eq!(c.open_until(exp + Duration::seconds(1)), None);
        c.issue(now(), DeviceRole::Phone, Via::Lan);
        c.cancel();
        assert_eq!(c.open_until(now()), None);
    }
}
