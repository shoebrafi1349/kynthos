//! What a Windows sign-in result means for us.

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Outcome {
    SignedIn,
    /// The saved password is of no use any more. Kynthos must ask for it again.
    PasswordRejected,
    /// Something else, for example the account is locked out. The saved password may still be right.
    Failed,
}

const STATUS_WRONG_PASSWORD: u32 = 0xC000_006A;
const STATUS_LOGON_FAILURE: u32 = 0xC000_006D;
const STATUS_PASSWORD_EXPIRED: u32 = 0xC000_0071;
const STATUS_PASSWORD_MUST_CHANGE: u32 = 0xC000_0224;

/// `status` and `substatus` are the NTSTATUS values LogonUI hands to `ReportResult`.
pub fn classify(status: i32, substatus: i32) -> Outcome {
    if status >= 0 {
        return Outcome::SignedIn;
    }
    let is_password = |code: i32| {
        matches!(
            code.cast_unsigned(),
            STATUS_WRONG_PASSWORD
                | STATUS_LOGON_FAILURE
                | STATUS_PASSWORD_EXPIRED
                | STATUS_PASSWORD_MUST_CHANGE
        )
    };
    if is_password(status) || is_password(substatus) {
        Outcome::PasswordRejected
    } else {
        Outcome::Failed
    }
}

/// The short text kept in the registry. Never holds anything private.
pub fn describe(outcome: Outcome, status: i32) -> String {
    match outcome {
        Outcome::SignedIn => "signed_in".to_owned(),
        Outcome::PasswordRejected => format!("password_rejected 0x{:08X}", status.cast_unsigned()),
        Outcome::Failed => format!("failed 0x{:08X}", status.cast_unsigned()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn code(value: u32) -> i32 {
        value.cast_signed()
    }

    #[test]
    fn results_are_sorted_right() {
        assert_eq!(classify(0, 0), Outcome::SignedIn);
        assert_eq!(
            classify(code(STATUS_LOGON_FAILURE), code(STATUS_WRONG_PASSWORD)),
            Outcome::PasswordRejected
        );
        assert_eq!(
            classify(code(STATUS_LOGON_FAILURE), 0),
            Outcome::PasswordRejected
        );
        // STATUS_ACCOUNT_RESTRICTION with an expired password behind it.
        assert_eq!(
            classify(code(0xC000_006E), code(STATUS_PASSWORD_EXPIRED)),
            Outcome::PasswordRejected
        );
        // STATUS_ACCOUNT_LOCKED_OUT and STATUS_INTERNAL_ERROR.
        assert_eq!(classify(code(0xC000_0234), 0), Outcome::Failed);
        assert_eq!(classify(code(0xC000_00E5), 0), Outcome::Failed);
    }

    #[test]
    fn the_record_says_why() {
        assert_eq!(describe(Outcome::SignedIn, 0), "signed_in");
        assert_eq!(
            describe(Outcome::Failed, code(0xC000_0234)),
            "failed 0xC0000234"
        );
    }
}
