//! The setup state machine. Pure: no IO, so every transition is unit tested.

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub enum SetupState {
    #[default]
    NotStarted,
    Welcome,
    Checking,
    CheckResult,
    ReadyToInstall,
    NeedsAttention,
    Downloading,
    Verifying,
    Installing,
    RestartNeeded,
    WaitingForHost,
    CreatingLogin,
    Configuring,
    VerifyingHost,
    ConnectDevices,
    Ready,
    Done,
    Failed,
    AwayInstall,
    AwaySignIn,
    AwayWaiting,
    AwayDone,
    AwaySkipped,
}

/// What happens to the machine. Each one is a fact, not a request.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Trigger {
    Begin,
    RunCheck,
    CheckFinished,
    Classified {
        needs_attention: bool,
    },
    Start,
    EngineAlreadyThere,
    Downloaded,
    Verified,
    Installed {
        restart: bool,
    },
    InstalledManually,
    HostUp,
    LoginReady,
    Configured,
    HostVerified,
    Continue,
    Fail,
    Cancel,
    Retry,
    Skip,
    /// The check could not finish (a probe hung): back to the start screen.
    CheckAborted,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, thiserror::Error)]
#[error("cannot go from {from:?} on {trigger:?}")]
pub struct TransitionError {
    pub from: SetupState,
    pub trigger: Trigger,
}

impl SetupState {
    pub fn as_str(self) -> &'static str {
        use SetupState::*;
        match self {
            NotStarted => "notStarted",
            Welcome => "welcome",
            Checking => "checking",
            CheckResult => "checkResult",
            ReadyToInstall => "readyToInstall",
            NeedsAttention => "needsAttention",
            Downloading => "downloading",
            Verifying => "verifying",
            Installing => "installing",
            RestartNeeded => "restartNeeded",
            WaitingForHost => "waitingForHost",
            CreatingLogin => "creatingLogin",
            Configuring => "configuring",
            VerifyingHost => "verifyingHost",
            ConnectDevices => "connectDevices",
            Ready => "ready",
            Done => "done",
            Failed => "failed",
            AwayInstall => "awayInstall",
            AwaySignIn => "awaySignIn",
            AwayWaiting => "awayWaiting",
            AwayDone => "awayDone",
            AwaySkipped => "awaySkipped",
        }
    }

    /// States where the pipeline is doing work right now.
    pub fn is_in_flight(self) -> bool {
        use SetupState::*;
        matches!(
            self,
            Downloading
                | Verifying
                | Installing
                | WaitingForHost
                | CreatingLogin
                | Configuring
                | VerifyingHost
        )
    }

    /// The big stepper position in the wizard: 0 Welcome, 1 Check, 2 Set up,
    /// 3 Connect a device, 4 Ready. `Failed` has none of its own.
    pub fn step_index(self) -> Option<u32> {
        use SetupState::*;
        match self {
            NotStarted | Welcome => Some(0),
            Checking | CheckResult | ReadyToInstall | NeedsAttention => Some(1),
            Downloading | Verifying | Installing | RestartNeeded | WaitingForHost
            | CreatingLogin | Configuring | VerifyingHost => Some(2),
            ConnectDevices => Some(3),
            Ready | Done | AwayInstall | AwaySignIn | AwayWaiting | AwayDone | AwaySkipped => {
                Some(4)
            }
            Failed => None,
        }
    }

    /// Where to pick up after the app was closed. Work in flight restarts from
    /// `ReadyToInstall`: every step re-checks what is already done. `RestartNeeded` is kept: the
    /// installer finished and asked for a restart, which is exactly where the person is after
    /// the reboot (the next Start goes on to wait for the host).
    pub fn resume(self) -> Self {
        use SetupState::*;
        match self {
            Checking | CheckResult => Welcome,
            Downloading | Verifying | Installing | WaitingForHost | CreatingLogin | Configuring
            | VerifyingHost => ReadyToInstall,
            other => other,
        }
    }
}

/// The transition table.
pub fn transition(from: SetupState, trigger: Trigger) -> Result<SetupState, TransitionError> {
    use SetupState as S;
    use Trigger as T;
    let next = match (from, trigger) {
        (S::NotStarted, T::Begin) => Some(S::Welcome),
        (
            S::Welcome | S::CheckResult | S::ReadyToInstall | S::NeedsAttention | S::RestartNeeded,
            T::RunCheck,
        ) => Some(S::Checking),
        // Cancel on the restart screen goes back to the start of the install.
        (S::RestartNeeded, T::Cancel) => Some(S::ReadyToInstall),
        (S::Checking, T::CheckFinished) => Some(S::CheckResult),
        (S::Checking, T::CheckAborted) => Some(S::Welcome),
        (S::CheckResult, T::Classified { needs_attention }) => Some(if needs_attention {
            S::NeedsAttention
        } else {
            S::ReadyToInstall
        }),
        (S::ReadyToInstall | S::NeedsAttention, T::Start) => Some(S::Downloading),
        (S::RestartNeeded, T::Start) => Some(S::WaitingForHost),
        (S::Downloading, T::EngineAlreadyThere) => Some(S::WaitingForHost),
        (S::Downloading, T::Downloaded) => Some(S::Verifying),
        (S::Verifying, T::Verified) => Some(S::Installing),
        (S::Installing, T::Installed { restart: false }) => Some(S::WaitingForHost),
        (S::Installing, T::Installed { restart: true }) => Some(S::RestartNeeded),
        (S::Failed | S::ReadyToInstall | S::NeedsAttention, T::InstalledManually) => {
            Some(S::WaitingForHost)
        }
        (S::WaitingForHost, T::HostUp) => Some(S::CreatingLogin),
        (S::CreatingLogin, T::LoginReady) => Some(S::Configuring),
        (S::Configuring, T::Configured) => Some(S::VerifyingHost),
        (S::VerifyingHost, T::HostVerified) => Some(S::ConnectDevices),
        (S::ConnectDevices, T::Continue) => Some(S::Ready),
        (S::Ready, T::Continue) => Some(S::Done),
        (S::Failed, T::Retry) => Some(S::ReadyToInstall),
        (s, T::Cancel) if s.is_in_flight() => Some(S::ReadyToInstall),
        (S::Done, T::Fail) => None,
        (_, T::Fail) => Some(S::Failed),
        (_, T::Skip) => Some(S::Done),
        _ => None,
    };
    next.ok_or(TransitionError { from, trigger })
}

/// One row of the install list.
pub struct RowDef {
    pub id: &'static str,
    pub label: &'static str,
}

pub const ROWS: [RowDef; 4] = [
    RowDef {
        id: "download",
        label: "Download the streaming engine",
    },
    RowDef {
        id: "install",
        label: "Install the streaming engine",
    },
    RowDef {
        id: "login",
        label: "Set up the connection",
    },
    RowDef {
        id: "configure",
        label: "Choose good starting settings",
    },
];

/// Index into `ROWS` that is active in this state, or `None` when no row is
/// active (before the install, or after it).
pub fn active_row(state: SetupState) -> Option<usize> {
    use SetupState::*;
    match state {
        Downloading | Verifying => Some(0),
        Installing => Some(1),
        WaitingForHost | CreatingLogin => Some(2),
        Configuring | VerifyingHost => Some(3),
        _ => None,
    }
}

/// How many rows are finished in this state (not counting a failed one).
pub fn rows_done(state: SetupState) -> usize {
    use SetupState::*;
    match state {
        NotStarted | Welcome | Checking | CheckResult | ReadyToInstall | NeedsAttention
        | Downloading | Verifying | Failed => 0,
        Installing => 1,
        RestartNeeded => 2,
        WaitingForHost | CreatingLogin => 2,
        Configuring | VerifyingHost => 3,
        _ => 4,
    }
}

/// Row index a failure id points to.
pub fn row_index(id: &str) -> Option<usize> {
    ROWS.iter().position(|r| r.id == id)
}

#[cfg(test)]
mod tests {
    use super::*;
    use SetupState as S;
    use Trigger as T;

    const ALL: [S; 23] = [
        S::NotStarted,
        S::Welcome,
        S::Checking,
        S::CheckResult,
        S::ReadyToInstall,
        S::NeedsAttention,
        S::Downloading,
        S::Verifying,
        S::Installing,
        S::RestartNeeded,
        S::WaitingForHost,
        S::CreatingLogin,
        S::Configuring,
        S::VerifyingHost,
        S::ConnectDevices,
        S::Ready,
        S::Done,
        S::Failed,
        S::AwayInstall,
        S::AwaySignIn,
        S::AwayWaiting,
        S::AwayDone,
        S::AwaySkipped,
    ];

    fn walk(start: S, triggers: &[T]) -> S {
        triggers.iter().fold(start, |s, t| {
            transition(s, *t).unwrap_or_else(|e| panic!("{e}"))
        })
    }

    #[test]
    fn the_happy_path_reaches_done() {
        let end = walk(
            S::NotStarted,
            &[
                T::Begin,
                T::RunCheck,
                T::CheckFinished,
                T::Classified {
                    needs_attention: false,
                },
                T::Start,
                T::Downloaded,
                T::Verified,
                T::Installed { restart: false },
                T::HostUp,
                T::LoginReady,
                T::Configured,
                T::HostVerified,
                T::Continue,
                T::Continue,
            ],
        );
        assert_eq!(end, S::Done);
    }

    #[test]
    fn a_weak_check_lands_on_needs_attention_and_can_still_start() {
        let s = walk(
            S::Welcome,
            &[
                T::RunCheck,
                T::CheckFinished,
                T::Classified {
                    needs_attention: true,
                },
            ],
        );
        assert_eq!(s, S::NeedsAttention);
        assert_eq!(transition(s, T::Start), Ok(S::Downloading));
    }

    #[test]
    fn a_restart_request_stops_at_restart_needed_and_continues_after() {
        let s = walk(
            S::ReadyToInstall,
            &[
                T::Start,
                T::Downloaded,
                T::Verified,
                T::Installed { restart: true },
            ],
        );
        assert_eq!(s, S::RestartNeeded);
        assert_eq!(transition(s, T::Start), Ok(S::WaitingForHost));
    }

    #[test]
    fn an_existing_engine_skips_download_and_install() {
        let s = walk(S::ReadyToInstall, &[T::Start, T::EngineAlreadyThere]);
        assert_eq!(s, S::WaitingForHost);
    }

    #[test]
    fn failure_is_possible_from_everything_but_done_and_retry_goes_back() {
        for s in ALL {
            let r = transition(s, T::Fail);
            if s == S::Done {
                assert!(r.is_err());
            } else {
                assert_eq!(r, Ok(S::Failed), "{s:?}");
            }
        }
        assert_eq!(transition(S::Failed, T::Retry), Ok(S::ReadyToInstall));
        assert_eq!(
            transition(S::Failed, T::InstalledManually),
            Ok(S::WaitingForHost)
        );
    }

    #[test]
    fn cancel_only_works_while_work_is_in_flight() {
        for s in ALL {
            let r = transition(s, T::Cancel);
            if s.is_in_flight() || s == S::RestartNeeded {
                assert_eq!(r, Ok(S::ReadyToInstall), "{s:?}");
            } else {
                assert!(r.is_err(), "{s:?}");
            }
        }
    }

    #[test]
    fn skip_for_an_existing_install_ends_in_done_from_anywhere() {
        for s in ALL {
            assert_eq!(transition(s, T::Skip), Ok(S::Done));
        }
    }

    #[test]
    fn out_of_order_triggers_are_refused() {
        assert!(transition(S::Welcome, T::Start).is_err());
        assert!(transition(S::Downloading, T::HostUp).is_err());
        assert!(transition(S::Done, T::Retry).is_err());
        assert!(transition(S::Installing, T::Configured).is_err());
    }

    #[test]
    fn resume_from_every_state_lands_on_a_stable_one() {
        for s in ALL {
            let r = s.resume();
            assert!(!r.is_in_flight(), "{s:?} -> {r:?}");
            assert_ne!(r, S::Checking);
            assert_ne!(r, S::CheckResult);
            assert_eq!(r.resume(), r, "resume is idempotent for {s:?}");
        }
        // The restart the installer asked for survives closing the app and the reboot.
        assert_eq!(S::RestartNeeded.resume(), S::RestartNeeded);
        assert_eq!(
            transition(S::RestartNeeded, T::Start),
            Ok(S::WaitingForHost)
        );
        assert_eq!(transition(S::RestartNeeded, T::RunCheck), Ok(S::Checking));
        assert_eq!(S::Downloading.resume(), S::ReadyToInstall);
        assert_eq!(S::CreatingLogin.resume(), S::ReadyToInstall);
        assert_eq!(S::ConnectDevices.resume(), S::ConnectDevices);
        assert_eq!(S::Failed.resume(), S::Failed);
        assert_eq!(S::Done.resume(), S::Done);
    }

    #[test]
    fn resumed_states_can_start_the_pipeline_again() {
        for s in ALL {
            let r = s.resume();
            if matches!(r, S::ReadyToInstall | S::NeedsAttention) {
                assert_eq!(transition(r, T::Start), Ok(S::Downloading));
            }
        }
    }

    #[test]
    fn states_serialize_as_camel_case_strings() {
        for s in ALL {
            let json = serde_json::to_string(&s).unwrap();
            assert_eq!(json, format!("\"{}\"", s.as_str()));
        }
    }

    #[test]
    fn rows_follow_the_state() {
        assert_eq!(active_row(S::Downloading), Some(0));
        assert_eq!(active_row(S::Installing), Some(1));
        assert_eq!(active_row(S::CreatingLogin), Some(2));
        assert_eq!(active_row(S::Configuring), Some(3));
        assert_eq!(active_row(S::ConnectDevices), None);
        assert_eq!(rows_done(S::ConnectDevices), 4);
        assert_eq!(rows_done(S::ReadyToInstall), 0);
        assert_eq!(row_index("configure"), Some(3));
        assert_eq!(row_index("login"), Some(2));
        assert_eq!(row_index("nope"), None);
    }

    #[test]
    fn stepper_positions_match_the_mockup() {
        assert_eq!(S::Welcome.step_index(), Some(0));
        assert_eq!(S::NeedsAttention.step_index(), Some(1));
        assert_eq!(S::Installing.step_index(), Some(2));
        assert_eq!(S::ConnectDevices.step_index(), Some(3));
        assert_eq!(S::Ready.step_index(), Some(4));
        assert_eq!(S::Failed.step_index(), None);
    }
}
