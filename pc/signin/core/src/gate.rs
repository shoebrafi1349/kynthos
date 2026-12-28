//! The state machine: when a pass is taken, when the tile may be shown, and when to stop trying.
//!
//! One gate lives as long as the LogonUI process. A provider opens it in `Advise` and closes it in `UnAdvise`.
//! Every opening has its own number, so a late message for a closed provider changes nothing.

use crate::outcome::Outcome;
use crate::pass::{CLOCK_SLACK_MS, MAX_LIFE_MS, Nonce, Pass, Refusal};

/// More passes than this for one lock screen is not normal use.
const MAX_NONCES: usize = 64;

/// The two clocks the gate needs, both in milliseconds.
#[derive(Clone, Copy, Debug)]
pub struct Now {
    /// Unix time. Only used to read the expiry in the pass.
    pub wall: u64,
    /// Time since the PC started, sleep included. Nobody can set it back.
    pub tick: u64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Opening(u64);

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Slot {
    Empty,
    Ready {
        until: u64,
    },
    /// Handed to Windows, result not known yet.
    Submitted,
}

#[derive(Debug)]
pub struct Gate {
    opening: u64,
    open: bool,
    slot: Slot,
    used: Vec<Nonce>,
    /// Set after any failed try. It stays until LogonUI ends or a sign-in works.
    blocked: Option<Refusal>,
}

impl Default for Gate {
    fn default() -> Self {
        Gate::new()
    }
}

impl Gate {
    pub const fn new() -> Gate {
        Gate {
            opening: 0,
            open: false,
            slot: Slot::Empty,
            used: Vec::new(),
            blocked: None,
        }
    }

    pub fn open(&mut self) -> Opening {
        self.drop_slot();
        self.opening += 1;
        self.open = true;
        Opening(self.opening)
    }

    pub fn close(&mut self, opening: Opening) {
        if self.is_current(opening) {
            self.drop_slot();
            self.open = false;
        }
    }

    fn is_current(&self, opening: Opening) -> bool {
        self.open && self.opening == opening.0
    }

    /// A try whose result never came may have been a wrong password. Count it as failed.
    fn drop_slot(&mut self) {
        if self.slot == Slot::Submitted {
            self.blocked = Some(Refusal::BlockedForNow);
        }
        self.slot = Slot::Empty;
    }

    pub fn accept(&mut self, opening: Opening, pass: &Pass, now: Now) -> Result<(), Refusal> {
        if !self.is_current(opening) {
            return Err(Refusal::Closed);
        }
        if let Some(reason) = self.blocked {
            return Err(reason);
        }
        self.expire(opening, now.tick);
        if self.slot != Slot::Empty {
            return Err(Refusal::Busy);
        }
        let left = pass.expires_ms.saturating_sub(now.wall);
        if left == 0 {
            return Err(Refusal::Expired);
        }
        if left > MAX_LIFE_MS + CLOCK_SLACK_MS {
            return Err(Refusal::TooFarAhead);
        }
        if self.used.contains(&pass.nonce) {
            return Err(Refusal::AlreadyUsed);
        }
        if self.used.len() >= MAX_NONCES {
            return Err(Refusal::BlockedForNow);
        }
        self.used.push(pass.nonce);
        self.slot = Slot::Ready {
            until: now.tick.saturating_add(left.min(MAX_LIFE_MS)),
        };
        Ok(())
    }

    /// May the tile be offered right now?
    pub fn is_ready(&self, opening: Opening, tick: u64) -> bool {
        self.is_current(opening) && matches!(self.slot, Slot::Ready { until } if tick < until)
    }

    /// Uses the pass up. True at most once per pass.
    pub fn take(&mut self, opening: Opening, tick: u64) -> bool {
        let ready = self.is_ready(opening, tick);
        if ready {
            self.slot = Slot::Submitted;
        }
        ready
    }

    /// The pass was taken but nothing was handed to Windows, so no password was tried.
    pub fn nothing_sent(&mut self, opening: Opening) {
        if self.is_current(opening) && self.slot == Slot::Submitted {
            self.slot = Slot::Empty;
        }
    }

    /// Wipes a pass that ran out. True when there was one.
    pub fn expire(&mut self, opening: Opening, tick: u64) -> bool {
        let over =
            self.is_current(opening) && matches!(self.slot, Slot::Ready { until } if tick >= until);
        if over {
            self.slot = Slot::Empty;
        }
        over
    }

    /// Milliseconds until the held pass runs out.
    pub fn time_left(&self, opening: Opening, tick: u64) -> Option<u64> {
        match self.slot {
            Slot::Ready { until } if self.is_current(opening) => Some(until.saturating_sub(tick)),
            _ => None,
        }
    }

    /// Windows told us how the try went. The answer may come after the provider was closed, and still counts. It
    /// never touches the pass of a newer opening.
    pub fn report(&mut self, opening: Opening, outcome: Outcome) {
        if self.is_current(opening) {
            self.slot = Slot::Empty;
        }
        self.blocked = match outcome {
            Outcome::SignedIn => None,
            Outcome::PasswordRejected => Some(Refusal::PasswordRejected),
            Outcome::Failed => Some(Refusal::BlockedForNow),
        };
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const WALL: u64 = 1_766_400_000_000;

    fn at(tick: u64) -> Now {
        Now {
            wall: WALL + tick,
            tick,
        }
    }

    fn pass(id: u8, expires: u64) -> Pass {
        Pass {
            nonce: [id; 32],
            expires_ms: WALL + expires,
        }
    }

    fn opened() -> (Gate, Opening) {
        let mut gate = Gate::new();
        let opening = gate.open();
        (gate, opening)
    }

    #[test]
    fn nothing_is_offered_without_a_pass() {
        let (mut gate, o) = opened();
        assert!(!gate.is_ready(o, 0));
        assert!(!gate.take(o, 0));
        assert_eq!(gate.time_left(o, 0), None);
    }

    #[test]
    fn a_pass_works_exactly_once() {
        let (mut gate, o) = opened();
        assert_eq!(gate.accept(o, &pass(1, 60_000), at(0)), Ok(()));
        assert!(gate.is_ready(o, 10));
        assert!(gate.take(o, 10));
        assert!(!gate.is_ready(o, 10));
        assert!(!gate.take(o, 10));
        gate.report(o, Outcome::SignedIn);
        assert_eq!(
            gate.accept(o, &pass(1, 60_000), at(20)),
            Err(Refusal::AlreadyUsed)
        );
        assert_eq!(gate.accept(o, &pass(2, 60_000), at(20)), Ok(()));
    }

    #[test]
    fn a_used_pass_stays_used_for_the_next_lock_screen() {
        let (mut gate, o) = opened();
        assert_eq!(gate.accept(o, &pass(1, 60_000), at(0)), Ok(()));
        gate.close(o);
        let o = gate.open();
        assert_eq!(
            gate.accept(o, &pass(1, 60_000), at(1)),
            Err(Refusal::AlreadyUsed)
        );
    }

    #[test]
    fn only_one_pass_at_a_time() {
        let (mut gate, o) = opened();
        assert_eq!(gate.accept(o, &pass(1, 60_000), at(0)), Ok(()));
        assert_eq!(gate.accept(o, &pass(2, 60_000), at(1)), Err(Refusal::Busy));
        assert!(gate.take(o, 2));
        assert_eq!(gate.accept(o, &pass(2, 60_000), at(3)), Err(Refusal::Busy));
    }

    #[test]
    fn a_pass_runs_out() {
        let (mut gate, o) = opened();
        assert_eq!(gate.accept(o, &pass(1, 0), at(0)), Err(Refusal::Expired));
        assert_eq!(gate.accept(o, &pass(1, 5), at(9)), Err(Refusal::Expired));
        assert_eq!(gate.accept(o, &pass(1, 1_000), at(0)), Ok(()));
        assert_eq!(gate.time_left(o, 400), Some(600));
        assert!(gate.is_ready(o, 999));
        assert!(!gate.is_ready(o, 1_000));
        assert!(!gate.take(o, 1_000));
        assert!(!gate.expire(o, 999));
        assert!(gate.expire(o, 1_000));
        assert!(!gate.expire(o, 1_000));
    }

    #[test]
    fn a_pass_never_lives_longer_than_two_minutes() {
        let (mut gate, o) = opened();
        assert_eq!(
            gate.accept(o, &pass(1, 125_001), at(0)),
            Err(Refusal::TooFarAhead)
        );
        assert_eq!(
            gate.accept(
                o,
                &Pass {
                    nonce: [1; 32],
                    expires_ms: u64::MAX
                },
                at(0)
            ),
            Err(Refusal::TooFarAhead)
        );
        assert_eq!(gate.accept(o, &pass(1, 125_000), at(0)), Ok(()));
        assert!(gate.is_ready(o, 119_999));
        assert!(!gate.is_ready(o, 120_000));
    }

    #[test]
    fn setting_the_pc_clock_back_does_not_help() {
        let (mut gate, o) = opened();
        assert_eq!(gate.accept(o, &pass(1, 1_000), at(0)), Ok(()));
        // Only the tick counts once the pass is held.
        assert!(!gate.is_ready(o, 5_000));
    }

    #[test]
    fn closing_wipes_the_pass_and_ignores_late_messages() {
        let (mut gate, old) = opened();
        assert_eq!(gate.accept(old, &pass(1, 60_000), at(0)), Ok(()));
        gate.close(old);
        assert!(!gate.is_ready(old, 1));
        assert_eq!(
            gate.accept(old, &pass(2, 60_000), at(1)),
            Err(Refusal::Closed)
        );
        let new = gate.open();
        assert!(!gate.is_ready(new, 1));
        assert_eq!(
            gate.accept(old, &pass(3, 60_000), at(1)),
            Err(Refusal::Closed)
        );
        assert_eq!(gate.accept(new, &pass(4, 60_000), at(1)), Ok(()));
        // The old provider going away late does not hurt the new one.
        gate.close(old);
        assert!(!gate.take(old, 2));
        assert!(gate.take(new, 2));
    }

    #[test]
    fn an_old_provider_cannot_touch_the_pass_of_a_newer_one() {
        let (mut gate, old) = opened();
        let new = gate.open();
        assert_eq!(gate.accept(new, &pass(1, 1_000), at(0)), Ok(()));
        assert_eq!(gate.time_left(old, 0), None);
        assert!(!gate.expire(old, u64::MAX));
        gate.report(old, Outcome::SignedIn);
        assert!(gate.is_ready(new, 1));
        assert_eq!(gate.time_left(new, 0), Some(1_000));
    }

    #[test]
    fn no_second_try_after_a_failure() {
        for (outcome, reason) in [
            (Outcome::PasswordRejected, Refusal::PasswordRejected),
            (Outcome::Failed, Refusal::BlockedForNow),
        ] {
            let (mut gate, o) = opened();
            assert_eq!(gate.accept(o, &pass(1, 60_000), at(0)), Ok(()));
            assert!(gate.take(o, 1));
            gate.report(o, outcome);
            assert!(!gate.is_ready(o, 2));
            assert_eq!(gate.accept(o, &pass(2, 60_000), at(2)), Err(reason));
            gate.close(o);
            let o = gate.open();
            assert_eq!(gate.accept(o, &pass(3, 60_000), at(3)), Err(reason));
        }
    }

    #[test]
    fn a_try_without_a_result_counts_as_failed() {
        let (mut gate, o) = opened();
        assert_eq!(gate.accept(o, &pass(1, 60_000), at(0)), Ok(()));
        assert!(gate.take(o, 1));
        gate.close(o);
        let o = gate.open();
        assert_eq!(
            gate.accept(o, &pass(2, 60_000), at(2)),
            Err(Refusal::BlockedForNow)
        );
        // The result came late after all, and it was good.
        gate.report(o, Outcome::SignedIn);
        assert_eq!(gate.accept(o, &pass(3, 60_000), at(3)), Ok(()));
    }

    #[test]
    fn a_problem_before_anything_was_sent_is_not_a_failed_try() {
        let (mut gate, o) = opened();
        assert_eq!(gate.accept(o, &pass(1, 60_000), at(0)), Ok(()));
        assert!(gate.take(o, 1));
        gate.nothing_sent(o);
        assert_eq!(gate.accept(o, &pass(2, 60_000), at(2)), Ok(()));
    }

    #[test]
    fn a_flood_of_passes_is_stopped() {
        let (mut gate, o) = opened();
        for id in 0..64 {
            assert_eq!(gate.accept(o, &pass(id, 60_000), at(0)), Ok(()));
            assert!(gate.take(o, 0));
            gate.nothing_sent(o);
        }
        assert_eq!(
            gate.accept(o, &pass(100, 60_000), at(0)),
            Err(Refusal::BlockedForNow)
        );
    }
}
