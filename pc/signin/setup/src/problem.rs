//! Everything that can go wrong, in plain words, with the exit code Kynthos looks at.

use std::fmt;

#[derive(Debug, PartialEq, Eq)]
pub enum Problem {
    /// Something unexpected before anything was changed.
    Unexpected(String),
    Usage(String),
    NotElevated,
    Cancelled,
    WrongPassword,
    /// A Microsoft, work or school account, or no person at all.
    AccountNotSupported(String),
    /// Windows does not let the account sign in, for example because it is locked.
    AccountCannotSignIn(String),
    /// Setting up failed. Everything was removed again.
    Undone(String),
    /// Something is left on the PC.
    NotClean(String),
    /// Others can change the folder of Kynthos.
    UnsafeFolder(String),
    /// Windows "Fast startup" is on.
    FastStartup,
}

impl Problem {
    pub fn exit_code(&self) -> u8 {
        match self {
            Problem::Unexpected(_) => 1,
            Problem::Usage(_) => 2,
            Problem::NotElevated => 3,
            Problem::Cancelled => 4,
            Problem::WrongPassword => 5,
            Problem::AccountNotSupported(_) => 6,
            Problem::AccountCannotSignIn(_) => 7,
            Problem::Undone(_) => 8,
            Problem::NotClean(_) => 9,
            Problem::UnsafeFolder(_) => 10,
            Problem::FastStartup => 11,
        }
    }
}

impl fmt::Display for Problem {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Problem::Usage(text) => f.write_str(text),
            Problem::Unexpected(why) => {
                write!(f, "Something went wrong, nothing was changed: {why}")
            }
            Problem::FastStartup => f.write_str(
                "Windows Fast startup is on. Turn it off in the power options first. Nothing was changed.",
            ),
            Problem::NotElevated => f.write_str("This needs administrator rights."),
            Problem::Cancelled => f.write_str("Cancelled. Nothing was changed."),
            Problem::WrongPassword => {
                f.write_str("The password was wrong three times. Nothing was changed.")
            }
            Problem::AccountNotSupported(why) => {
                write!(
                    f,
                    "Unlock from the phone cannot be set up for this account. {why}"
                )
            }
            Problem::AccountCannotSignIn(why) => {
                write!(
                    f,
                    "Windows does not let this account sign in: {why}. Nothing was changed."
                )
            }
            Problem::Undone(why) => {
                write!(
                    f,
                    "Setting up did not work, so everything was removed again: {why}"
                )
            }
            Problem::UnsafeFolder(why) => write!(f, "{why} Nothing was changed."),
            Problem::NotClean(why) => write!(f, "Not everything could be removed: {why}"),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_problem_has_its_own_code() {
        let text = String::new;
        let mut codes: Vec<u8> = [
            Problem::Unexpected(text()),
            Problem::Usage(text()),
            Problem::NotElevated,
            Problem::Cancelled,
            Problem::WrongPassword,
            Problem::AccountNotSupported(text()),
            Problem::AccountCannotSignIn(text()),
            Problem::Undone(text()),
            Problem::NotClean(text()),
            Problem::UnsafeFolder(text()),
        ]
        .iter()
        .map(Problem::exit_code)
        .collect();
        assert!(!codes.contains(&0));
        codes.dedup();
        assert_eq!(codes, (1..=10).collect::<Vec<u8>>());
    }
}
