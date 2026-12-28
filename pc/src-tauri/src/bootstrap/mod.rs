pub mod autostart;
pub mod catalog;
pub mod data_move;
pub mod hooks;
pub mod housekeeping;
pub mod logging;
pub mod memory;
pub mod setup;
pub mod tray;

pub use logging::init_logging;
pub use setup::start_app;
pub use tray::setup_tray;

pub use crate::game_info::*;
pub use crate::utils::*;
