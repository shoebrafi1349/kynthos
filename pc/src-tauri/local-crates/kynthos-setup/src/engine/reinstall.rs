//! Reinstalling the engine or going back to the version before (used by the
//! health page's "Reinstall" and by the automatic update's rollback). It runs
//! the same download check and the same single elevated step as first setup,
//! against whichever backend is active (real or fake).
//!
//! Only engine versions on the compiled-in allow-list (`pins::ALLOWED_ENGINES`) can be
//! installed, each with its own pinned hash and size. A hash or a file name found on disk
//! (`setup-state.json`, the engine folder) never decides what an elevated step runs.

use super::*;
use crate::download::DownloadSpec;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReinstallError {
    pub code: &'static str,
    pub message: String,
}

impl ReinstallError {
    fn new(code: &'static str, message: impl Into<String>) -> Self {
        Self {
            code,
            message: message.into(),
        }
    }
}

impl<B: SetupBackend> SetupEngine<B> {
    /// The pinned download of an engine version Kynthos may install: the backend's own pin, or
    /// another entry of the allow-list. `None` for anything else.
    fn allowed_spec(&self, version: &str) -> Option<DownloadSpec> {
        let own = self.backend.spec();
        if own.version == version {
            return Some(own);
        }
        crate::pins::allowed_engine(version).map(DownloadSpec::from)
    }

    /// Whether Kynthos could install `version` again (it is on the allow-list).
    pub fn can_install_version(&self, version: &str) -> bool {
        self.allowed_spec(version).is_some()
    }

    /// Installs `version` again: it is downloaded when missing and checked against the pinned
    /// size and SHA-256. Returns true when Windows wants a restart.
    pub async fn reinstall_engine(&self, version: &str) -> Result<bool, ReinstallError> {
        let Some(spec) = self.allowed_spec(version) else {
            return Err(ReinstallError::new(
                "installerMissing",
                "Kynthos does not have a tested installer for that version.",
            ));
        };
        let dir = self.backend.dirs().engine_dir(version);
        let never = AtomicBool::new(false);
        let path = download::download_verified(&spec, &dir, &never, |_, _| {})
            .await
            .map_err(|e| ReinstallError::new("downloadFailed", e.to_string()))?;
        self.log("info", &format!("reinstalling engine {version}"));
        let outcome = self
            .backend
            .install_engine(&path, &spec, false)
            .await
            .map_err(|e| ReinstallError::new("installFailed", e.to_string()))?;
        let restart = match outcome {
            ExitOutcome::Success => false,
            ExitOutcome::RestartNeeded => true,
            ExitOutcome::UserCancelled => {
                return Err(ReinstallError::new(
                    "uacCancelled",
                    "No changes were made: the Windows question was not approved.",
                ));
            }
            ExitOutcome::HashChanged | ExitOutcome::BadSignature => {
                return Err(ReinstallError::new(
                    "hashMismatch",
                    "The installer was not the expected one, so it was not run.",
                ));
            }
            ExitOutcome::StopOtherHostFailed => {
                return Err(ReinstallError::new(
                    "otherHostStopFailed",
                    "Another streaming app could not be stopped before reinstalling.",
                ));
            }
            ExitOutcome::Failed(code) => {
                return Err(ReinstallError::new(
                    "installFailed",
                    format!("The installer did not finish (code {code})."),
                ));
            }
        };
        let install_dir = self.backend.engine_install_dir();
        let sha256 = spec.sha256.clone();
        self.edit(|p| {
            if p.engine.version != version && !p.engine.version.is_empty() {
                p.engine.previous_version = std::mem::take(&mut p.engine.version);
                p.engine.previous_sha256 = std::mem::take(&mut p.engine.sha256);
            }
            p.engine.version = version.to_string();
            p.engine.sha256 = sha256;
            p.engine.install_path = install_dir;
            p.engine.installed_at = Some(now_ist());
            p.extras_done = true;
        });
        Ok(restart)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fake::{FakeBackend, FakeConfig};

    async fn rig(exit: u32) -> (SetupEngine<FakeBackend>, Dirs, tempfile::TempDir) {
        let tmp = tempfile::tempdir().unwrap();
        let dirs = Dirs::for_root(tmp.path());
        let backend = FakeBackend::start(
            dirs.clone(),
            FakeConfig {
                install_exit: exit,
                ..FakeConfig::default()
            },
        )
        .await
        .unwrap();
        let engine = SetupEngine::new(backend, &dirs, Arc::new(NullEvents), EngineConfig::fast());
        (engine, dirs, tmp)
    }

    #[tokio::test]
    async fn reinstalling_the_pinned_version_downloads_checks_and_installs() {
        let (e, dirs, _t) = rig(0).await;
        let v = e.backend().spec().version;
        assert_eq!(e.reinstall_engine(&v).await, Ok(false));
        assert_eq!(e.backend().install_calls(), 1);
        assert!(dirs.data.join("fake-installed.marker").exists());
        assert_eq!(e.persisted().engine.version, v);
    }

    #[tokio::test]
    async fn a_restart_request_is_passed_on_and_a_no_is_plain() {
        let (e, _d, _t) = rig(3010).await;
        let v = e.backend().spec().version;
        assert_eq!(e.reinstall_engine(&v).await, Ok(true));
        let (e, _d, _t) = rig(1223).await;
        let v = e.backend().spec().version;
        assert_eq!(
            e.reinstall_engine(&v).await.unwrap_err().code,
            "uacCancelled"
        );
    }

    #[tokio::test]
    async fn an_unknown_version_has_no_installer() {
        let (e, _d, _t) = rig(0).await;
        assert_eq!(
            e.reinstall_engine("0.1.0").await.unwrap_err().code,
            "installerMissing"
        );
        assert_eq!(e.backend().install_calls(), 0);
    }

    #[tokio::test]
    async fn a_doctored_setup_state_cannot_make_an_unlisted_installer_run() {
        let (e, dirs, _t) = rig(0).await;
        // A same-user program plants its own installer and writes its hash into the state file.
        let old_dir = dirs.engine_dir("1.9.0");
        std::fs::create_dir_all(&old_dir).unwrap();
        let evil = old_dir.join("old-setup.exe");
        std::fs::write(&evil, b"evil installer").unwrap();
        let evil_sha = download::sha256_file(&evil).unwrap();
        e.edit(|p| {
            p.engine.version = e.backend().spec().version;
            p.engine.previous_version = "1.9.0".into();
            p.engine.previous_sha256 = evil_sha.clone();
        });
        assert_eq!(
            e.reinstall_engine("1.9.0").await.unwrap_err().code,
            "installerMissing"
        );
        assert_eq!(e.backend().install_calls(), 0, "nothing was run");
        assert!(!e.can_install_version("1.9.0"));
    }

    #[tokio::test]
    async fn a_pinned_file_that_does_not_match_is_never_run() {
        let tmp = tempfile::tempdir().unwrap();
        let dirs = Dirs::for_root(tmp.path());
        let backend = FakeBackend::start(
            dirs.clone(),
            FakeConfig {
                corrupt_download: true,
                ..FakeConfig::default()
            },
        )
        .await
        .unwrap();
        let e = SetupEngine::new(backend, &dirs, Arc::new(NullEvents), EngineConfig::fast());
        let v = e.backend().spec().version;
        assert_eq!(
            e.reinstall_engine(&v).await.unwrap_err().code,
            "downloadFailed"
        );
        assert_eq!(e.backend().install_calls(), 0);
    }
}
