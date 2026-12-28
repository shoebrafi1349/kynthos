//! PC playtime tracking, local-time aggregation, HTTP routes, and Tauri commands.

pub mod aggregate;
pub mod commands;
pub mod detect;
pub mod model;
pub mod recorder;
pub mod routes;
pub mod store;

pub use commands::{playtime_game, playtime_summary};
pub use routes::routes;
