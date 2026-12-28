//! Single source of truth for the app identifier.
//!
//! Every per-user directory (config, cache, logs, torrents) is named after it,
//! so changing it here fully separates this build's data from any other install.
//! Must match `identifier` in `tauri.conf.json`.
//!
//! A test build can set `KYNTHOS_APP_ID` at compile time (with the same
//! `identifier` in `tauri.test.conf.json`) to run beside the installed app:
//! its own data, its own single-instance lock.
//!
//! [`data_move`] carries the data of an older Kynthos over to this id. If that
//! cannot be done safely, the app keeps running on [`OLD_APP_ID`].

pub mod data_move;

use std::sync::OnceLock;

/// The id this build is made with.
pub const APP_ID: &str = match option_env!("KYNTHOS_APP_ID") {
    Some(id) => id,
    None => "app.kynthos.pc",
};

/// The id older versions kept their data under.
pub const OLD_APP_ID: &str = "com.fitlauncher.personal";

static CHOSEN: OnceLock<&str> = OnceLock::new();

/// The id whose folders this run uses.
pub fn app_id() -> &'static str {
    CHOSEN.get().copied().unwrap_or(APP_ID)
}

/// Keeps this run on the old folders. Must be called before anything calls [`app_id`].
pub fn keep_old_id() {
    let _ = CHOSEN.set(OLD_APP_ID);
}
