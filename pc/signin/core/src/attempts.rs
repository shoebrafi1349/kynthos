//! Counts sign-in tries whose good end was never seen. Kept in the registry, so it outlives LogonUI.
//!
//! The mark is written before Windows gets the password, and wiped when Windows says it worked. So a crash, or a
//! result that never comes, still counts. Windows 11 locks an account after 10 wrong tries in 10 minutes by default.
//! Three a day stays far below that, and leaves a few for typing mistakes. The count ends by itself after a day, so
//! that a PC where the "it worked" message never arrives is slowed down, not blocked for ever.
//!
//! An unlock seen afterwards is deliberately not taken as success: Windows does not say who did it, and it may have
//! been the PIN.

pub const MAX_OPEN: u32 = 3;
const DAY_MS: u64 = 24 * 60 * 60 * 1000;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Attempts {
    open: u32,
    /// Unix time of the last one, in milliseconds.
    last_ms: u64,
}

impl Attempts {
    /// `None` is "never tried". Text that makes no sense counts as too many, not as none.
    pub fn from_text(text: Option<&str>) -> Attempts {
        let Some(text) = text else {
            return Attempts::default();
        };
        let read = || {
            let (open, last) = text.split_once(' ')?;
            Some(Attempts {
                open: open.parse().ok()?,
                last_ms: last.parse().ok()?,
            })
        };
        read().unwrap_or(Attempts {
            open: MAX_OPEN,
            last_ms: u64::MAX,
        })
    }

    pub fn to_text(self) -> String {
        format!("{} {}", self.open, self.last_ms)
    }

    /// How many still count. A clock that was set back does not make them older.
    pub fn open(self, now_ms: u64) -> u32 {
        if now_ms.saturating_sub(self.last_ms) >= DAY_MS {
            0
        } else {
            self.open
        }
    }

    /// The count with one more try, or `None` when there were enough.
    pub fn one_more(self, now_ms: u64) -> Option<Attempts> {
        let open = self.open(now_ms);
        (open < MAX_OPEN).then_some(Attempts {
            open: open + 1,
            last_ms: now_ms.max(if open == 0 { 0 } else { self.last_ms }),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const NOW: u64 = 1_766_400_000_000;

    #[test]
    fn three_and_no_more_until_a_day_has_passed() {
        let mut tries = Attempts::from_text(None);
        for count in 1..=3 {
            tries = tries.one_more(NOW + u64::from(count)).unwrap();
            assert_eq!(tries.open(NOW + 10), count);
            assert_eq!(Attempts::from_text(Some(&tries.to_text())), tries);
        }
        assert_eq!(tries.one_more(NOW + 10), None);
        assert_eq!(tries.one_more(NOW + DAY_MS), None);
        let next = tries.one_more(NOW + 3 + DAY_MS).unwrap();
        assert_eq!(next.open(NOW + 3 + DAY_MS), 1);
    }

    #[test]
    fn setting_the_clock_back_does_not_help() {
        let mut tries = Attempts::default();
        for now in [NOW, NOW - DAY_MS * 5, NOW - DAY_MS * 9] {
            tries = tries.one_more(now).unwrap();
        }
        assert_eq!(tries.one_more(NOW - DAY_MS * 9), None);
        assert_eq!(tries.one_more(NOW + 1), None);
    }

    #[test]
    fn broken_text_blocks() {
        for text in ["", "1", "x 5", "1 x", "-1 5", "1 2 3"] {
            assert_eq!(
                Attempts::from_text(Some(text)).one_more(NOW),
                None,
                "{text}"
            );
        }
    }
}
