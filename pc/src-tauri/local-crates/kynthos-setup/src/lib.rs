//! First-run setup engine: checks the PC, downloads and verifies the streaming
//! engine, installs it with one Windows permission question, creates the
//! host login without a browser, and keeps its progress on disk so it can
//! resume. `KYNTHOS_SETUP_MODE=fake` runs the same wizard against a pretend PC.

pub mod backend;
pub mod check;
pub mod commands;
pub mod defaults;
pub mod dirs;
pub mod download;
pub mod elevate;
pub mod engine;
pub mod errors;
pub mod fake;
pub mod first_login;
pub mod found_games;
pub mod install_engine;
pub mod pair_host;
pub mod persist;
pub mod pins;
pub mod real;
pub mod redact;
pub mod staged;
pub mod state;
pub mod steam_scan;
pub mod sys;
pub mod wake;
pub mod wake_check;

#[cfg(test)]
mod engine_tests;

pub use commands::*;
pub use found_games::setup_found_games;
pub use wake::{setup_wake_enable, setup_wake_status};

use backend::AnyBackend;
use dirs::{Dirs, Mode};
use engine::{EngineConfig, SetupEngine, TauriEvents};
use std::sync::{Arc, OnceLock};

/// The engine the commands talk to.
pub type Runtime = SetupEngine<AnyBackend>;

static RUNTIME: OnceLock<Arc<Runtime>> = OnceLock::new();

pub fn runtime() -> Option<Arc<Runtime>> {
    RUNTIME.get().cloned()
}

/// Called once at app start from `bootstrap/setup.rs`: builds the engine
/// (real or fake), resumes from the saved state, and skips setup silently on a
/// PC that already has a working engine and login.
pub fn init(app: tauri::AppHandle) {
    let mode = Mode::from_env();
    let dirs = Dirs::from_env(mode);
    let backend = match mode {
        Mode::Real => AnyBackend::Real(real::RealBackend::new(dirs.clone())),
        Mode::Fake => {
            let started = tauri::async_runtime::block_on(fake::FakeBackend::start(
                dirs.clone(),
                fake::FakeConfig::from_env(),
            ));
            match started {
                Ok(b) => AnyBackend::Fake(Box::new(b)),
                Err(e) => {
                    tracing::error!("fake setup backend did not start: {e}");
                    return;
                }
            }
        }
    };
    let config = match mode {
        Mode::Real => EngineConfig::real(),
        Mode::Fake => EngineConfig::fast(),
    };
    let engine = Arc::new(SetupEngine::new(
        backend,
        &dirs,
        Arc::new(TauriEvents(app)),
        config,
    ));
    if RUNTIME.set(engine.clone()).is_err() {
        tracing::warn!("setup engine was already initialised");
        return;
    }
    tauri::async_runtime::spawn(async move {
        if engine.detect_existing().await {
            tracing::info!("setup: existing install found, setup skipped");
        }
    });
}
