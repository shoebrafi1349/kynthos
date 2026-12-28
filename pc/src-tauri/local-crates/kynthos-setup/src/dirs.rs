//! Where setup keeps its files. `KYNTHOS_SETUP_DATA_DIR` moves all of it into one
//! scratch folder so tests never touch the real app data.

use std::path::{Path, PathBuf};

pub const ENV_DATA_DIR: &str = "KYNTHOS_SETUP_DATA_DIR";
pub const ENV_MODE: &str = "KYNTHOS_SETUP_MODE";

/// Which backend runs: the real machine or the fake one.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Mode {
    Real,
    Fake,
}

/// Whether the test and dry-run variables count at all. Only debug builds and builds made with
/// the `test-env` feature honour them; a shipped (release) build ignores them, so a stale
/// variable can neither move the app's data nor change what an elevated step runs.
pub const fn test_env_allowed() -> bool {
    cfg!(debug_assertions) || cfg!(feature = "test-env")
}

impl Mode {
    pub fn from_env() -> Self {
        if !test_env_allowed() {
            return Mode::Real;
        }
        match std::env::var(ENV_MODE).as_deref() {
            Ok("fake") => Mode::Fake,
            _ => Mode::Real,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Mode::Real => "real",
            Mode::Fake => "fake",
        }
    }
}

#[derive(Debug, Clone)]
pub struct Dirs {
    /// `%APPDATA%\<app id>`
    pub data: PathBuf,
    /// `%LOCALAPPDATA%\<app id>`
    pub local: PathBuf,
    /// `%ProgramData%`
    pub program_data: PathBuf,
}

impl Dirs {
    /// Everything under one root (tests, fake mode).
    pub fn for_root(root: &Path) -> Self {
        Self {
            data: root.join("roaming"),
            local: root.join("local"),
            program_data: root.join("programdata"),
        }
    }

    /// Real folders, unless `KYNTHOS_SETUP_DATA_DIR` is set. Fake mode without
    /// that variable uses a temp folder, never the real app data.
    pub fn from_env(mode: Mode) -> Self {
        if test_env_allowed()
            && let Ok(root) = std::env::var(ENV_DATA_DIR)
            && !root.trim().is_empty()
        {
            return Self::for_root(Path::new(&root));
        }
        if mode == Mode::Fake {
            return Self::for_root(&std::env::temp_dir().join("kynthos-setup-fake"));
        }
        let base = directories::BaseDirs::new();
        let data = base
            .as_ref()
            .map(|b| b.config_dir().join(kynthos_paths::app_id()))
            .unwrap_or_else(|| PathBuf::from(kynthos_paths::app_id()));
        let local = base
            .as_ref()
            .map(|b| b.data_local_dir().join(kynthos_paths::app_id()))
            .unwrap_or_else(|| data.join("local"));
        let program_data = std::env::var_os("PROGRAMDATA")
            .map(PathBuf::from)
            .unwrap_or_else(|| PathBuf::from(r"C:\ProgramData"));
        Self {
            data,
            local,
            program_data,
        }
    }

    pub fn setup_dir(&self) -> PathBuf {
        self.data.join("setup")
    }

    pub fn state_file(&self) -> PathBuf {
        self.setup_dir().join("setup-state.json")
    }

    pub fn lan_file(&self) -> PathBuf {
        self.data.join("remote").join("lan.json")
    }

    pub fn log_file(&self) -> PathBuf {
        self.local.join("logs").join("setup.log")
    }

    /// Where the downloaded installer of one engine version lives.
    pub fn engine_dir(&self, version: &str) -> PathBuf {
        self.program_data
            .join("Kynthos")
            .join("engine")
            .join(version)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn for_root_keeps_everything_under_the_root() {
        let d = Dirs::for_root(Path::new("X"));
        assert!(d.state_file().starts_with("X"));
        assert!(d.log_file().starts_with("X"));
        assert!(d.engine_dir("2.0.0").starts_with("X"));
        assert!(d.lan_file().starts_with("X"));
    }
}
