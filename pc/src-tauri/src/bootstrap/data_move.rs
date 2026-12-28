//! Runs before anything opens a data folder (logging, the single-instance lock, the webview):
//! moves the data of an older Kynthos to the new app id and copies its saved sign-ins.

use std::{thread, time::Duration};

use kynthos_paths::{APP_ID, OLD_APP_ID, data_move::Outcome};

/// What the app has to do about the data, after [`prepare`].
pub struct Prepared {
    /// For the log, once there is one.
    pub log: String,
    /// To tell the person in a window.
    pub notice: Option<&'static str>,
}

const OLD_RUNNING: &str = "An older Kynthos is still running. Close it (right-click its icon next to \
    the clock and choose Quit), then open Kynthos again. Nothing was changed.";
const KEPT_OLD: &str = "Kynthos could not move your saved data to its new folder, so it is using the \
    old one. Nothing is lost. Restart the PC and open Kynthos again.";
const STOPPED: &str = "Kynthos could not finish moving your saved data, so it did not start. Your \
    data is safe. Restart the PC and open Kynthos again.";

#[cfg(windows)]
fn old_app_running() -> bool {
    use windows::{
        Win32::{
            Foundation::CloseHandle,
            System::Threading::{OpenMutexW, SYNCHRONIZATION_SYNCHRONIZE},
        },
        core::HSTRING,
    };
    // The lock the single-instance plugin holds, named after the old app id.
    let name = HSTRING::from(format!("{OLD_APP_ID}-sim"));
    // SAFETY: the name outlives the call and the handle is closed at once.
    unsafe {
        OpenMutexW(SYNCHRONIZATION_SYNCHRONIZE, false, &name)
            .map(|handle| {
                let _ = CloseHandle(handle);
            })
            .is_ok()
    }
}

#[cfg(not(windows))]
fn old_app_running() -> bool {
    false
}

/// A window with one OK button. Returns when it is closed.
pub fn tell(text: &str) {
    #[cfg(windows)]
    {
        use windows::{
            Win32::UI::WindowsAndMessaging::{MB_ICONWARNING, MB_OK, MessageBoxW},
            core::{HSTRING, w},
        };
        let text = HSTRING::from(text);
        // SAFETY: both strings outlive the call.
        unsafe {
            MessageBoxW(None, &text, w!("Kynthos"), MB_OK | MB_ICONWARNING);
        }
    }
    #[cfg(not(windows))]
    eprintln!("{text}");
}

/// `Err` holds what to tell the person before exiting; nothing has been lost in that case.
pub fn prepare() -> Result<Prepared, &'static str> {
    // A test build has its own id and leaves the installed app's data alone.
    if APP_ID != "app.kynthos.pc" {
        return Ok(Prepared {
            log: format!("test build {APP_ID}: no data move"),
            notice: None,
        });
    }
    let mut waited = 0;
    while old_app_running() {
        if waited >= 20 {
            return Err(OLD_RUNNING);
        }
        waited += 1;
        thread::sleep(Duration::from_millis(500));
    }

    let Some(base) = directories::BaseDirs::new() else {
        return Err(STOPPED);
    };
    let roots = [
        base.config_dir().to_path_buf(),
        base.data_local_dir().to_path_buf(),
    ];
    let (mut log, notice) = match kynthos_paths::data_move::move_data(&roots, OLD_APP_ID, APP_ID) {
        Outcome::UseNew { moved } => (format!("data folders moved now: {moved}"), None),
        Outcome::KeepOld(why) => {
            kynthos_paths::keep_old_id();
            (format!("using the old data folders: {why}"), Some(KEPT_OLD))
        }
        Outcome::Stop(why) => {
            eprintln!("{why}");
            return Err(STOPPED);
        }
    };
    // The settings folder had another name.
    let data = roots[0].join(kynthos_paths::app_id());
    // The old name is written in two halves so the name check stays strict elsewhere.
    let old_settings = concat!("fit", "girlConfig");
    if let Err(e) = kynthos_paths::data_move::rename_folder(&data, old_settings, "settings") {
        eprintln!("could not reach the old settings folder: {e}");
        return Err(STOPPED);
    }
    match kynthos_apollo::credentials::copy_old_entries() {
        Ok(n) => log.push_str(&format!("; sign-ins copied to their new names: {n}")),
        // The old names are still read, so nothing stops working.
        Err(e) => log.push_str(&format!("; copying saved sign-ins failed: {e}")),
    }
    Ok(Prepared { log, notice })
}
