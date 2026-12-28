//! Health, repair, auto update and Tailscale "away" commands (WP-C owns this crate).
//! See docs/family-edition-tech.md sections (b) and (c).
//!
//! Layout: `report` (pure aggregation), `engine` (read-only probes), `repair` (fix steps and the
//! privileged plans), `autoupdate`, `tailscale` (feed, status, install), `away` (runtime),
//! `history`, `service` (glue), `commands` (Tauri).

pub mod autoupdate;
pub mod away;
pub mod commands;
pub mod engine;
pub mod history;
pub mod repair;
pub mod report;
pub mod service;
pub mod sys;
pub mod tailscale;
pub mod types;

pub use commands::*;
pub use types::*;

/// Called once at app start from `bootstrap/setup.rs`: keeps the app handle for events and
/// starts the background auto update check.
pub fn init(app: tauri::AppHandle) {
    service::start_background(app);
}
