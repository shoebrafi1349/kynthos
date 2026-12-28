//! Everything setup does to the outside world goes through `SetupBackend`, so
//! the whole wizard can run against a fake PC, fake host and fake installer.

use crate::check::CheckInputs;
use crate::dirs::{Dirs, Mode};
use crate::download::DownloadSpec;
use crate::elevate::{ElevateError, ExitOutcome};
use crate::fake::FakeBackend;
use crate::real::RealBackend;
use crate::steam_scan::SteamGame;
use crate::sys::DriveRaw;
use std::future::Future;
use std::path::Path;

pub trait SetupBackend: Send + Sync + 'static {
    fn mode(&self) -> Mode;
    fn dirs(&self) -> &Dirs;
    /// What to download and check.
    fn spec(&self) -> DownloadSpec;
    /// Where the host's web API answers.
    fn host_base(&self) -> String;
    /// Folder the engine is installed in (for the state file).
    fn engine_install_dir(&self) -> String;
    /// Read-only look at the PC for the check screen.
    fn probe(&self, drive: &str) -> impl Future<Output = CheckInputs> + Send;
    fn engine_installed(&self) -> impl Future<Output = bool> + Send;
    fn other_host_installed(&self) -> impl Future<Output = bool> + Send;
    /// Runs the installer once with administrator rights and maps its exit code.
    fn install_engine(
        &self,
        installer: &Path,
        spec: &DownloadSpec,
        stop_other_host: bool,
    ) -> impl Future<Output = Result<ExitOutcome, ElevateError>> + Send;
    /// The service start type, the firewall rules and the service rights, without installing
    /// anything (the engine is already there). One permission question.
    fn install_extras(&self) -> impl Future<Output = Result<ExitOutcome, ElevateError>> + Send;
    /// Remembers the drive chosen for games so installs really go there.
    fn set_games_drive(&self, drive: &str) -> Result<(), String>;
    fn load_login(&self) -> Option<(String, String)>;
    fn save_login(&self, username: &str, password: &str) -> Result<(), String>;
    fn clear_login(&self);
    fn open_url(&self, url: &str) -> Result<(), String>;
    fn restart_pc(&self) -> Result<(), String>;
    /// Fixed drives for "Choose another drive".
    fn list_drives(&self) -> Vec<DriveRaw>;
    /// Installed Steam games, read only.
    fn scan_steam(&self) -> Vec<SteamGame>;
}

/// The backend chosen at start-up.
pub enum AnyBackend {
    Real(RealBackend),
    Fake(Box<FakeBackend>),
}

macro_rules! delegate {
    ($self:ident, $b:ident => $e:expr) => {
        match $self {
            AnyBackend::Real($b) => $e,
            AnyBackend::Fake($b) => $e,
        }
    };
}

impl SetupBackend for AnyBackend {
    fn mode(&self) -> Mode {
        delegate!(self, b => b.mode())
    }
    fn dirs(&self) -> &Dirs {
        delegate!(self, b => b.dirs())
    }
    fn spec(&self) -> DownloadSpec {
        delegate!(self, b => b.spec())
    }
    fn host_base(&self) -> String {
        delegate!(self, b => b.host_base())
    }
    fn engine_install_dir(&self) -> String {
        delegate!(self, b => b.engine_install_dir())
    }
    async fn probe(&self, drive: &str) -> CheckInputs {
        delegate!(self, b => b.probe(drive).await)
    }
    async fn engine_installed(&self) -> bool {
        delegate!(self, b => b.engine_installed().await)
    }
    async fn other_host_installed(&self) -> bool {
        delegate!(self, b => b.other_host_installed().await)
    }
    async fn install_engine(
        &self,
        installer: &Path,
        spec: &DownloadSpec,
        stop_other_host: bool,
    ) -> Result<ExitOutcome, ElevateError> {
        delegate!(self, b => b.install_engine(installer, spec, stop_other_host).await)
    }
    async fn install_extras(&self) -> Result<ExitOutcome, ElevateError> {
        delegate!(self, b => b.install_extras().await)
    }
    fn set_games_drive(&self, drive: &str) -> Result<(), String> {
        delegate!(self, b => b.set_games_drive(drive))
    }
    fn load_login(&self) -> Option<(String, String)> {
        delegate!(self, b => b.load_login())
    }
    fn save_login(&self, username: &str, password: &str) -> Result<(), String> {
        delegate!(self, b => b.save_login(username, password))
    }
    fn clear_login(&self) {
        delegate!(self, b => b.clear_login())
    }
    fn open_url(&self, url: &str) -> Result<(), String> {
        delegate!(self, b => b.open_url(url))
    }
    fn restart_pc(&self) -> Result<(), String> {
        delegate!(self, b => b.restart_pc())
    }
    fn list_drives(&self) -> Vec<DriveRaw> {
        delegate!(self, b => b.list_drives())
    }
    fn scan_steam(&self) -> Vec<SteamGame> {
        delegate!(self, b => b.scan_steam())
    }
}
