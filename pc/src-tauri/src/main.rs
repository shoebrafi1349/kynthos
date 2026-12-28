// Prevents additional console window on Windows in release, DO NOT REMOVE!!
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]
pub mod utils;

pub mod about;
pub mod clipboard_key;
pub mod finder;
pub mod kynthos;
pub mod problem_report;

pub mod bootstrap;
pub(crate) mod game_info;
pub mod library_tools;

use crate::bootstrap::{init_logging, start_app};
use tracing::warn;

pub use crate::about::*;
pub use crate::clipboard_key::*;
pub use crate::finder::*;
pub use crate::game_info::*;
pub use crate::kynthos::*;
pub use crate::library_tools::*;
pub use crate::problem_report::*;
pub use crate::utils::*;

#[tokio::main]
async fn main() {
    let supervising = bootstrap::autostart::has_arg(bootstrap::autostart::SUPERVISE_ARG);
    // Before logging: it opens a file in the data folder.
    let data = match bootstrap::data_move::prepare() {
        Ok(data) => data,
        Err(why) => {
            if !supervising {
                bootstrap::data_move::tell(why);
            }
            return;
        }
    };
    init_logging();
    tracing::info!("{}", data.log);

    if supervising {
        // Started at sign-in: keep the app running in the tray (see autostart.rs).
        bootstrap::autostart::supervise();
        return;
    }

    warn!("Starting application (bootstrap)");
    if let Some(notice) = data.notice {
        std::thread::spawn(move || bootstrap::data_move::tell(notice));
    }

    if let Err(e) = start_app().await {
        eprintln!("Failed to start application: {:#?}", e);
    }
}
