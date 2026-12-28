//! The Windows side, behind a trait. Tests use a fake: nothing in a test may reach the real lock
//! screen, the real sign-in part or the setup program.

use super::store::LogEntry;
use std::time::Duration;

/// How the sign-in part stands.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SignIn {
    /// Every part is there and a password is stored.
    pub installed: bool,
    /// Only some parts are there.
    pub partial: bool,
    /// Windows refused the stored password.
    pub needs_new_password: bool,
    /// `signed_in`, `password_rejected ...` or `failed ...`, with when it was written.
    pub last_result: Option<String>,
    pub last_result_at: Option<u64>,
    /// What is really in the power-on list; `None` when there is no power-on service.
    pub power_on: Option<PowerOn>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct PowerOn {
    pub away: bool,
    pub phones: Vec<PowerOnPhone>,
    /// What the service did while Kynthos was not running, newest first.
    pub events: Vec<LogEntry>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PowerOnPhone {
    pub id: String,
    pub name: String,
    /// Belongs to the phone's key, as on both screens.
    pub number: String,
}

pub trait Machine: Send + Sync {
    fn sign_in(&self) -> SignIn;
    /// Hands Windows a one-time pass. `Ok` means it was taken, not that the PC is unlocked. Can block
    /// for ten seconds.
    fn send_pass(&self) -> Result<(), String>;
    /// Whether this session is locked; `None` when Windows does not say.
    fn locked(&self) -> Option<bool>;
    fn lock(&self) -> Result<(), String>;
    /// How long ago the PC woke from sleep; `None` when it did not sleep since Kynthos started.
    fn since_wake(&self) -> Option<Duration>;
    fn wait(&self, time: Duration);
    /// Why Kynthos cannot be set up in the folder it is in; `None` when it can.
    fn folder_problem(&self) -> Option<String>;
}

/// Finds wakes by comparing two Windows clocks: one stops while the PC sleeps, the other does not.
#[derive(Debug, Default)]
pub struct WakeWatch {
    last: Option<(Duration, Duration)>,
    woke_at: Option<Duration>,
}

impl WakeWatch {
    /// Clocks can differ by a little without any sleep.
    const SLEPT: Duration = Duration::from_secs(2);

    /// `all` counts sleep too, `awake` does not. Answers how long ago the last wake was. When the wake
    /// lies between two looks, the earliest possible moment counts.
    pub fn look(&mut self, all: Duration, awake: Duration) -> Option<Duration> {
        if let Some((last_all, last_awake)) = self.last {
            let awake_since = awake.saturating_sub(last_awake);
            let slept = all.saturating_sub(last_all).saturating_sub(awake_since);
            if slept >= Self::SLEPT {
                self.woke_at = Some(all.saturating_sub(awake_since));
            }
        }
        self.last = Some((all, awake));
        self.woke_at.map(|at| all.saturating_sub(at))
    }
}

#[cfg(windows)]
pub use real::{ThisPc, read_sign_in};

#[cfg(windows)]
mod real {
    use super::super::store::{LogEntry, LogKind};
    use super::{Machine, PowerOn, PowerOnPhone, SignIn, WakeWatch};
    use crate::playtime::model::format_local;
    use kynthos_signin_core::events::{Event, Kind};
    use std::sync::{Arc, Mutex};
    use std::time::Duration;
    use windows::Win32::System::RemoteDesktop::{
        WTS_CURRENT_SESSION, WTS_SESSIONSTATE_LOCK, WTS_SESSIONSTATE_UNLOCK, WTSFreeMemory,
        WTSINFOEXW, WTSQuerySessionInformationW, WTSSessionInfoEx,
    };
    use windows::Win32::System::WindowsProgramming::{
        QueryInterruptTime, QueryUnbiasedInterruptTime,
    };
    use windows::core::PWSTR;

    const LOOK_EVERY: Duration = Duration::from_secs(1);

    pub struct ThisPc {
        watch: Arc<Mutex<WakeWatch>>,
    }

    /// Both clocks count in steps of 100 nanoseconds.
    fn clocks() -> (Duration, Duration) {
        let mut awake = 0u64;
        // SAFETY: the first call takes nothing, the second writes one u64 we own.
        let all = unsafe {
            let _ = QueryUnbiasedInterruptTime(&mut awake);
            QueryInterruptTime()
        };
        let time = |ticks: u64| Duration::from_micros(ticks / 10);
        (time(all), time(awake))
    }

    fn look(watch: &Mutex<WakeWatch>) -> Option<Duration> {
        let mut watch = watch.lock().unwrap_or_else(|e| e.into_inner());
        let (all, awake) = clocks();
        watch.look(all, awake)
    }

    /// Only reads; it changes nothing.
    pub fn read_sign_in() -> SignIn {
        let s = kynthos_signin_core::client::status();
        SignIn {
            installed: s.installed,
            partial: s.partial,
            needs_new_password: s.needs_new_password,
            last_result: s.last_result,
            last_result_at: s.last_result_at_unix_ms,
            power_on: s.power_on.map(|list| PowerOn {
                away: list.away,
                phones: list
                    .phones
                    .into_iter()
                    .map(|p| PowerOnPhone {
                        id: p.id,
                        name: p.name,
                        number: p.number,
                    })
                    .collect(),
                events: kynthos_signin_core::client::power_on_events()
                    .into_iter()
                    .filter_map(log_entry)
                    .collect(),
            }),
        }
    }

    fn log_entry(event: Event) -> Option<LogEntry> {
        let at = chrono::DateTime::from_timestamp_millis(i64::try_from(event.at_unix_ms).ok()?)?;
        let phone = event.phone;
        let (kind, text, detail) = match event.kind {
            Kind::SignedIn => (
                LogKind::Ok,
                format!("First sign-in from {phone}"),
                "After the PC was switched on.".to_string(),
            ),
            Kind::Failed => (
                LogKind::Warn,
                format!("First sign-in from {phone} did not work"),
                event.detail,
            ),
            Kind::WrongProof => (
                LogKind::Bad,
                format!("First sign-in refused for {phone}"),
                "The proof from this phone was not right.".to_string(),
            ),
            Kind::Stopped => (
                LogKind::Bad,
                format!("First sign-in turned off for {phone}"),
                "Too many wrong tries. If that was you, turn Also after power-on off and on again."
                    .to_string(),
            ),
        };
        Some(LogEntry {
            at: format_local(at.with_timezone(&chrono::Local)),
            device: phone,
            text,
            kind,
            detail,
        })
    }

    impl ThisPc {
        /// Also starts the small thread that notices when the PC wakes up.
        pub fn start() -> Self {
            let watch = Arc::new(Mutex::new(WakeWatch::default()));
            look(&watch);
            let theirs = watch.clone();
            let started = std::thread::Builder::new()
                .name("kynthos-wake-watch".into())
                .spawn(move || {
                    loop {
                        std::thread::sleep(LOOK_EVERY);
                        look(&theirs);
                    }
                });
            if let Err(e) = started {
                tracing::error!("Kynthos cannot notice when the PC wakes up: {e}");
            }
            Self { watch }
        }
    }

    impl Machine for ThisPc {
        fn sign_in(&self) -> SignIn {
            read_sign_in()
        }

        fn send_pass(&self) -> Result<(), String> {
            kynthos_signin_core::client::send_pass().map_err(|e| e.to_string())
        }

        fn locked(&self) -> Option<bool> {
            let mut buffer = PWSTR::null();
            let mut bytes = 0u32;
            // SAFETY: Windows fills in a buffer and its size; it is freed below, once.
            unsafe {
                WTSQuerySessionInformationW(
                    None,
                    WTS_CURRENT_SESSION,
                    WTSSessionInfoEx,
                    &mut buffer,
                    &mut bytes,
                )
            }
            .inspect_err(|e| tracing::warn!("Windows does not say whether it is locked: {e}"))
            .ok()?;
            let flags = if !buffer.is_null() && bytes as usize >= size_of::<WTSINFOEXW>() {
                // SAFETY: the size was checked. The buffer may not be aligned, so it is copied out.
                let info = unsafe { buffer.0.cast::<WTSINFOEXW>().read_unaligned() };
                // SAFETY: level 1 is the only member of the union, and it is plain numbers.
                if info.Level == 1 {
                    Some(unsafe { info.Data.WTSInfoExLevel1.SessionFlags })
                } else {
                    None
                }
            } else {
                None
            };
            // SAFETY: the buffer came from the call above and is not used again.
            unsafe { WTSFreeMemory(buffer.0.cast()) };
            match flags?.cast_unsigned() {
                WTS_SESSIONSTATE_LOCK => Some(true),
                WTS_SESSIONSTATE_UNLOCK => Some(false),
                _ => None,
            }
        }

        fn lock(&self) -> Result<(), String> {
            // SAFETY: takes nothing; it only needs the user's own session, which Kynthos runs in.
            unsafe { windows::Win32::System::Shutdown::LockWorkStation() }
                .map_err(|e| format!("Windows did not lock the PC ({}).", e.message()))
        }

        fn since_wake(&self) -> Option<Duration> {
            look(&self.watch)
        }

        fn wait(&self, time: Duration) {
            std::thread::sleep(time);
        }

        fn folder_problem(&self) -> Option<String> {
            use kynthos_signin_core::client::{AppFolderError, check_app_folder};
            let app = match std::env::current_exe() {
                Ok(app) => app,
                Err(e) => return Some(format!("Kynthos did not find itself ({e}).")),
            };
            match check_app_folder(&app) {
                Ok(()) => None,
                Err(AppFolderError::OpenToOthers(folder)) => Some(format!(
                    "Other accounts or programs on this PC can change {}, where Kynthos is installed. They could \
                     then pretend to be Kynthos. Uninstall Kynthos, install it again and keep the folder it suggests, then turn \
                     this on.",
                    folder.display()
                )),
                Err(e) => Some(e.to_string()),
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const fn s(n: u64) -> Duration {
        Duration::from_secs(n)
    }

    #[test]
    fn only_a_real_sleep_counts_as_a_wake() {
        let mut watch = WakeWatch::default();
        assert_eq!(
            watch.look(s(1000), s(900)),
            None,
            "slept before Kynthos ran"
        );
        assert_eq!(watch.look(s(1001), s(901)), None);
        // 500 seconds asleep, looked at again after 1 second awake.
        assert_eq!(watch.look(s(1502), s(902)), Some(s(1)));
        assert_eq!(watch.look(s(1602), s(1002)), Some(s(101)));
    }

    #[test]
    fn a_late_look_does_not_make_the_wake_newer() {
        let mut watch = WakeWatch::default();
        watch.look(s(100), s(100));
        // Slept 1000 seconds, then nobody looked for 200 seconds.
        assert_eq!(watch.look(s(1300), s(300)), Some(s(200)));
    }
}
