//! Plain-words failures. Every code has a message a stranger can read, says
//! whether trying again can help, and names the help button the wizard shows.

use crate::persist::FailureRecord;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FailCode {
    DownloadFailed,
    HashMismatch,
    UacCancelled,
    InstallFailed,
    InstallerMissing,
    HostNotStarting,
    HostHasLogin,
    LoginFailed,
    CredentialStore,
    EngineNotFound,
    OtherHostNeedsChoice,
    OtherHostStopFailed,
    Cancelled,
    NotReady,
    Internal,
}

pub const ALL_CODES: [FailCode; 15] = [
    FailCode::DownloadFailed,
    FailCode::HashMismatch,
    FailCode::UacCancelled,
    FailCode::InstallFailed,
    FailCode::InstallerMissing,
    FailCode::HostNotStarting,
    FailCode::HostHasLogin,
    FailCode::LoginFailed,
    FailCode::CredentialStore,
    FailCode::EngineNotFound,
    FailCode::OtherHostNeedsChoice,
    FailCode::OtherHostStopFailed,
    FailCode::Cancelled,
    FailCode::NotReady,
    FailCode::Internal,
];

impl FailCode {
    pub fn from_code(code: &str) -> Option<Self> {
        ALL_CODES.iter().copied().find(|c| c.code() == code)
    }

    pub fn code(self) -> &'static str {
        match self {
            FailCode::DownloadFailed => "downloadFailed",
            FailCode::HashMismatch => "hashMismatch",
            FailCode::UacCancelled => "uacCancelled",
            FailCode::InstallFailed => "installFailed",
            FailCode::InstallerMissing => "installerMissing",
            FailCode::HostNotStarting => "hostNotStarting",
            FailCode::HostHasLogin => "hostHasLogin",
            FailCode::LoginFailed => "loginFailed",
            FailCode::CredentialStore => "credentialStore",
            FailCode::EngineNotFound => "engineNotFound",
            FailCode::OtherHostNeedsChoice => "otherHostNeedsChoice",
            FailCode::OtherHostStopFailed => "otherHostStopFailed",
            FailCode::Cancelled => "cancelled",
            FailCode::NotReady => "notReady",
            FailCode::Internal => "internal",
        }
    }

    /// Plain words. No technical names; the details field carries those.
    pub fn message(self) -> &'static str {
        match self {
            FailCode::DownloadFailed => {
                "The streaming engine could not be downloaded. Nothing on your PC was changed. \
                 Your internet connection, antivirus or firewall may have stopped it."
            }
            FailCode::HashMismatch => {
                "The downloaded file was not the one Kynthos expected, so it was not used. \
                 Nothing on your PC was changed."
            }
            FailCode::UacCancelled => {
                "Windows asked for permission and the answer was No, so no changes were made. \
                 Try again and choose Yes."
            }
            FailCode::InstallFailed => {
                "Windows could not finish installing the streaming engine. \
                 Try again, or install it yourself from the download page."
            }
            FailCode::InstallerMissing => {
                "The downloaded installer is no longer there. Try again and Kynthos will download it again."
            }
            FailCode::HostNotStarting => {
                "The streaming engine was installed but did not start in time. \
                 Try again in a minute, or restart your PC and open Kynthos again."
            }
            FailCode::HostHasLogin => {
                "The streaming engine already has a sign-in that Kynthos does not know. \
                 Enter it once in Settings, or reinstall the engine."
            }
            FailCode::LoginFailed => {
                "Kynthos could not sign in to the streaming engine. Try again."
            }
            FailCode::CredentialStore => {
                "Kynthos could not save the private key for your devices on this PC. \
                 Check that Windows Credential Manager is available, then try again."
            }
            FailCode::EngineNotFound => {
                "Kynthos cannot find the streaming engine on this PC yet. \
                 Finish installing it, then choose \"I installed it\"."
            }
            FailCode::OtherHostNeedsChoice => {
                "Another streaming app is installed on this PC. Choose whether to switch to \
                 Kynthos's own streaming engine before continuing."
            }
            FailCode::OtherHostStopFailed => {
                "Kynthos could not stop the other streaming app that is already on this PC, so \
                 nothing was changed. Close or stop it, then try again."
            }
            FailCode::Cancelled => "Setup was stopped. Nothing was removed.",
            FailCode::NotReady => "That is not possible at this point of the setup.",
            FailCode::Internal => "Something unexpected went wrong. Copy the details for support.",
        }
    }

    pub fn can_retry(self) -> bool {
        !matches!(
            self,
            FailCode::NotReady | FailCode::EngineNotFound | FailCode::OtherHostNeedsChoice
        )
    }

    /// `openDownloadPage` | `checkAntivirus` | `tryAgain`
    pub fn help_action(self) -> Option<&'static str> {
        match self {
            FailCode::DownloadFailed | FailCode::InstallFailed | FailCode::HostHasLogin => {
                Some("openDownloadPage")
            }
            FailCode::HashMismatch | FailCode::InstallerMissing => Some("checkAntivirus"),
            FailCode::UacCancelled
            | FailCode::HostNotStarting
            | FailCode::LoginFailed
            | FailCode::CredentialStore
            | FailCode::OtherHostStopFailed
            | FailCode::Cancelled => Some("tryAgain"),
            FailCode::EngineNotFound
            | FailCode::OtherHostNeedsChoice
            | FailCode::NotReady
            | FailCode::Internal => None,
        }
    }
}

impl crate::commands::SetupError {
    pub fn from_code(code: FailCode, details: Option<String>) -> Self {
        Self {
            code: code.code().to_string(),
            message: code.message().to_string(),
            details,
        }
    }

    pub fn not_ready() -> Self {
        Self::from_code(FailCode::NotReady, None)
    }

    pub fn not_initialised() -> Self {
        Self::from_code(
            FailCode::Internal,
            Some("setup has not started yet".to_string()),
        )
    }
}

/// A failure in the pipeline: which row, which code, and technical details
/// for the support text (redacted before anyone sees them).
#[derive(Debug, Clone)]
pub struct Failure {
    pub step: &'static str,
    pub code: FailCode,
    pub details: Option<String>,
}

impl Failure {
    pub fn new(step: &'static str, code: FailCode) -> Self {
        Self {
            step,
            code,
            details: None,
        }
    }

    pub fn with(step: &'static str, code: FailCode, details: impl ToString) -> Self {
        Self {
            step,
            code,
            details: Some(details.to_string()),
        }
    }

    pub fn record(&self) -> FailureRecord {
        FailureRecord {
            step: self.step.to_string(),
            code: self.code.code().to_string(),
            message: self.code.message().to_string(),
            // Redacted before it is saved or shown (addresses, codes, tokens and the like).
            details: self.details.as_ref().map(|d| crate::redact::redact(d, &[])),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_code_has_a_plain_message_without_technical_words() {
        for c in ALL_CODES {
            let m = c.message();
            assert!(m.len() > 20, "{c:?}");
            let lower = m.to_lowercase();
            for banned in [
                "sha",
                "uac",
                "http",
                "exit code",
                "vibepollo",
                "api",
                "credential store",
            ] {
                assert!(
                    !lower.contains(banned) || c == FailCode::CredentialStore,
                    "{c:?} says {banned}"
                );
            }
            assert!(!m.contains('\u{2014}'), "no em dashes");
        }
    }

    #[test]
    fn codes_are_unique_camel_case() {
        let mut seen = std::collections::HashSet::new();
        for c in ALL_CODES {
            assert!(seen.insert(c.code()));
            assert!(c.code().chars().next().unwrap().is_lowercase());
        }
    }

    #[test]
    fn retry_and_help_actions_are_consistent() {
        assert!(FailCode::DownloadFailed.can_retry());
        assert_eq!(
            FailCode::DownloadFailed.help_action(),
            Some("openDownloadPage")
        );
        assert_eq!(FailCode::HashMismatch.help_action(), Some("checkAntivirus"));
        assert_eq!(FailCode::UacCancelled.help_action(), Some("tryAgain"));
        assert!(!FailCode::NotReady.can_retry());
    }

    #[test]
    fn a_failure_record_keeps_the_code_and_details() {
        let r = Failure::with("download", FailCode::DownloadFailed, "timeout").record();
        assert_eq!(r.step, "download");
        assert_eq!(r.code, "downloadFailed");
        assert_eq!(r.details.as_deref(), Some("timeout"));
    }

    #[test]
    fn failure_details_are_redacted_before_they_are_kept() {
        let r = Failure::with(
            "tailscale",
            FailCode::Internal,
            "sign in at https://login.tailscale.com/a/abc123 as me@example.com on pc.tailnet.ts.net",
        )
        .record();
        let d = r.details.unwrap();
        assert!(!d.contains("abc123") && !d.contains("me@example.com") && !d.contains("ts.net"));
    }
}
