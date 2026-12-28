//! What the Kynthos app uses: hand over a one-time pass, and ask how things stand.
//!
//! Both calls can take some seconds, so call them away from the UI thread.

use std::fmt;
use std::path::Path;
use std::time::Duration;

use serde::Serialize;
use windows::Win32::Security::Cryptography::{BCRYPT_USE_SYSTEM_PREFERRED_RNG, BCryptGenRandom};

use crate::attempts::Attempts;
use crate::config::Config;
use crate::events::{self, Event};
pub use crate::folder::AppFolderError;
use crate::pass::{self, MAX_LIFE_MS, Pass, Refusal};
use crate::pipe::{self, CallError};
use crate::trust::Summary;
use crate::{folder, names, reg, sys};

/// After a wake the sign-in screen can need a moment.
const PATIENCE: Duration = Duration::from_secs(10);

#[derive(Debug)]
pub enum UnlockError {
    NotSetUp,
    /// The PC is not locked, or the sign-in screen did not load our part.
    NotOnSignInScreen,
    Refused(Refusal),
    /// Another program pretends to be the sign-in screen.
    NotWindows,
    Failed(std::io::Error),
}

impl fmt::Display for UnlockError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            UnlockError::NotSetUp => f.write_str("Unlock is not set up on this PC."),
            UnlockError::NotOnSignInScreen => {
                f.write_str("The PC is not at the lock screen, or the lock screen is not ready yet.")
            }
            UnlockError::Refused(refusal) => f.write_str(refusal.message()),
            UnlockError::NotWindows => f.write_str(
                "Another program is in the way of the Windows sign-in screen. Nothing was unlocked.",
            ),
            UnlockError::Failed(error) => {
                write!(f, "The sign-in screen could not be reached ({error}).")
            }
        }
    }
}

impl std::error::Error for UnlockError {}

fn new_pass() -> std::io::Result<Pass> {
    let mut nonce = [0u8; 32];
    // SAFETY: the buffer is writable and its size is known. `None` with this flag means the Windows default source.
    unsafe { BCryptGenRandom(None, &mut nonce, BCRYPT_USE_SYSTEM_PREFERRED_RNG) }
        .ok()
        .map_err(std::io::Error::from)?;
    Ok(Pass {
        nonce,
        expires_ms: sys::now().wall.saturating_add(MAX_LIFE_MS),
    })
}

fn explain(error: CallError) -> UnlockError {
    match error {
        CallError::NobodyThere => UnlockError::NotOnSignInScreen,
        CallError::Impostor => UnlockError::NotWindows,
        CallError::Io(error) => UnlockError::Failed(error),
    }
}

/// Asks the lock screen to unlock this session once.
///
/// `Ok` means the pass was taken, not yet that Windows is unlocked. Watch for the session unlock event, or read
/// `last_result` in [`status`]. Do not send another pass by yourself after a failure.
pub fn send_pass() -> Result<(), UnlockError> {
    if Config::load().is_none() {
        return Err(UnlockError::NotSetUp);
    }
    send_to(sys::my_session().map_err(UnlockError::Failed)?)
}

/// For the power-on service: asks the sign-in screen to do the first sign-in after a start, once.
///
/// The sign-in part refuses it as soon as anybody is signed in there. The same rules as for [`send_pass`] apply.
pub fn send_first_pass() -> Result<(), UnlockError> {
    if Config::load().is_none_or(|config| config.service.is_none()) {
        return Err(UnlockError::NotSetUp);
    }
    send_to(sys::console_session().ok_or(UnlockError::NotOnSignInScreen)?)
}

fn send_to(session: u32) -> Result<(), UnlockError> {
    let pass = new_pass().map_err(UnlockError::Failed)?;
    pipe::call(&names::pipe_name(session), &pass::encode(&pass), PATIENCE)
        .map_err(explain)?
        .into_result()
        .map_err(UnlockError::Refused)
}

/// Is this `Kynthos.exe` in a place that only this user and Windows itself can change?
///
/// Setup refuses any other place. Ask here first, without administrator rights, so the setup page can explain it.
/// The text of the error names the open folder.
pub fn check_app_folder(app: &Path) -> Result<(), AppFolderError> {
    let me = sys::my_token()
        .and_then(|token| sys::token_user(&token))
        .map_err(|error| AppFolderError::Unreadable(app.to_path_buf(), error))?;
    folder::check(app, &me).map(drop)
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
pub struct Status {
    /// Every part is there.
    pub installed: bool,
    /// Only some parts are there. Run the setup program again, or let it remove everything.
    pub partial: bool,
    pub password_stored: bool,
    /// Windows refused the saved password. Set up again.
    pub needs_new_password: bool,
    /// Tries in the last day whose good end was not seen. At 3 unlocking pauses.
    pub open_attempts: u32,
    pub version: Option<String>,
    pub app: Option<String>,
    pub last_result: Option<String>,
    pub last_result_at_unix_ms: Option<u64>,
    /// Set while the power-on service may ask.
    pub power_on: Option<Summary>,
}

/// Which parts were found on the PC.
#[derive(Clone, Copy, Debug)]
struct Parts {
    config: bool,
    class: bool,
    provider: bool,
    dll: bool,
}

impl Parts {
    fn all(self) -> bool {
        self.config && self.class && self.provider && self.dll
    }

    fn any(self) -> bool {
        self.config || self.class || self.provider || self.dll
    }
}

/// What the power-on service did, newest first.
pub fn power_on_events() -> Vec<Event> {
    reg::read_string(names::CONFIG_KEY, names::VALUE_SERVICE_PATH)
        .filter(|path| !path.is_empty())
        .and_then(|path| {
            Some(events::read(
                &Path::new(&path).parent()?.join(events::FOLDER),
            ))
        })
        .unwrap_or_default()
}

/// An unreadable list still means that there is a service.
fn power_on_list(text: Option<&str>) -> Summary {
    text.and_then(|text| serde_json::from_str(text).ok())
        .unwrap_or_default()
}

/// Reads only what every user may read. Needs no administrator rights.
pub fn status() -> Status {
    let config = |name| reg::read_string(names::CONFIG_KEY, name);
    let state = |name| reg::read_string(names::STATE_KEY, name);
    let is_set = |key, name| reg::read_number(key, name) == Some(1);
    let parts = Parts {
        config: Config::load().is_some(),
        class: reg::exists(names::CLASS_KEY),
        provider: reg::exists(names::PROVIDER_KEY),
        dll: config(names::VALUE_DLL_PATH).is_some_and(|path| Path::new(&path).is_file()),
    };
    let password_stored = is_set(names::CONFIG_KEY, names::VALUE_PASSWORD_STORED);
    Status {
        installed: parts.all() && password_stored,
        partial: (parts.any() || reg::exists(names::CONFIG_KEY))
            && !(parts.all() && password_stored),
        password_stored,
        needs_new_password: is_set(names::STATE_KEY, names::VALUE_PASSWORD_REJECTED),
        open_attempts: Attempts::from_text(state(names::VALUE_ATTEMPTS).as_deref())
            .open(sys::now().wall),
        version: config(names::VALUE_VERSION),
        app: config(names::VALUE_APP_PATH),
        last_result: state(names::VALUE_LAST_RESULT),
        last_result_at_unix_ms: state(names::VALUE_LAST_RESULT_AT).and_then(|t| t.parse().ok()),
        power_on: config(names::VALUE_SERVICE_PATH)
            .filter(|path| !path.is_empty())
            .map(|_| power_on_list(config(names::VALUE_POWER_ON).as_deref())),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_pass_is_new_and_short() {
        let (a, b) = (new_pass().unwrap(), new_pass().unwrap());
        assert_ne!(a.nonce, b.nonce);
        assert_ne!(a.nonce, [0; 32]);
        assert!(a.expires_ms <= sys::now().wall + MAX_LIFE_MS);
    }

    #[test]
    fn errors_speak_plainly() {
        for error in [
            UnlockError::NotSetUp,
            explain(CallError::NobodyThere),
            explain(CallError::Impostor),
            UnlockError::Refused(Refusal::Expired),
        ] {
            assert!(error.to_string().ends_with('.'), "{error}");
        }
    }

    #[test]
    fn parts_add_up() {
        let mut parts = Parts {
            config: false,
            class: false,
            provider: false,
            dll: false,
        };
        assert!(!parts.any());
        parts.provider = true;
        assert!(parts.any() && !parts.all());
    }
}
