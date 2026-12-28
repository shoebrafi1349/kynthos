//! Starting catalog games on this PC (docs/architecture/game-catalog.md, section 3.2, step 3).
//!
//! `plan` works out what to start from a record (pure). `saves` backs up a save first. `process` starts the
//! program in its own Windows job object and follows every process it starts. `service::Launcher` ties them
//! together and writes the play history to the catalog.

pub mod apps;
pub mod finder;
#[cfg(windows)]
pub mod installed;
#[cfg(windows)]
pub mod keeper;
#[cfg(windows)]
pub mod keeper_page;
pub mod plan;
#[cfg(windows)]
pub mod process;
#[cfg(windows)]
pub mod routines;
pub mod saves;
pub mod screens;
#[cfg(windows)]
pub mod service;
pub mod steps;
#[cfg(test)]
mod testing;

pub use plan::LaunchPlan;
#[cfg(windows)]
pub use routines::{By, Notice, PlayView, Routines, RoutinesConfig};
pub use saves::{BackupOutcome, BackupPolicy};
pub use screens::Screen;
#[cfg(windows)]
pub use service::{
    LaunchEvent, LaunchOptions, Launched, Launcher, LauncherConfig, ResumeReport, RunningGame,
};

use std::path::PathBuf;

#[derive(Debug, thiserror::Error)]
pub enum LaunchError {
    #[error("{0} is not a game, so it is not started on the PC")]
    NotAGame(String),
    #[error("{0} has no program to start yet")]
    NothingToStart(String),
    #[error("the program is not there: {}", .0.display())]
    ProgramMissing(PathBuf),
    #[error("Windows could not start it: {0}")]
    Start(String),
    /// Parked until a game needs it: docs/architecture/admin-games.md.
    #[error("{0} needs administrator rights, which Kynthos does not grant games yet")]
    NeedsAdmin(String),
    #[error("the save backup failed, so the game was not started: {0}")]
    Backup(std::io::Error),
    #[error("that game is not in the catalog")]
    NotFound,
    #[error("that game is not running")]
    NotRunning,
    #[error("that game is starting already")]
    AlreadyStarting,
    #[error(transparent)]
    Catalog(#[from] kynthos_catalog::CatalogError),
}
