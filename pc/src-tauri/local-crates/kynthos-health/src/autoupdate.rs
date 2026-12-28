//! Engine auto update. Kynthos only ever moves to the engine version it was tested with (the
//! pin in `kynthos-setup::pins`), never to "whatever is newest". A failed update is rolled
//! back by installing the previous version again.

use crate::repair::EngineInstaller;
use crate::report::parse_version;
use crate::sys::{health_dir, write_atomic};
use serde::{Deserialize, Serialize};
use std::path::PathBuf;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Decision {
    /// No engine here: the setup assistant installs it, not auto update.
    NotInstalled,
    Disabled,
    NoOp,
    /// The pinned version is newer but someone is playing right now.
    Defer,
    Update {
        from: String,
        to: String,
    },
}

/// `failed_for` is the pinned version an earlier update attempt failed on (not retried silently).
pub fn decide(
    installed: Option<&str>,
    pinned: &str,
    enabled: bool,
    busy: bool,
    failed_for: Option<&str>,
) -> Decision {
    let Some(installed) = installed else {
        return Decision::NotInstalled;
    };
    if !enabled {
        return Decision::Disabled;
    }
    let (Some(have), Some(want)) = (parse_version(installed), parse_version(pinned)) else {
        return Decision::NoOp;
    };
    if want <= have || failed_for == Some(pinned) {
        return Decision::NoOp;
    }
    if busy {
        return Decision::Defer;
    }
    Decision::Update {
        from: installed.to_string(),
        to: pinned.to_string(),
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UpdateResult {
    Updated,
    /// The new version failed; the old one is back.
    RolledBack {
        reason: String,
    },
    /// The new version failed and the old one could not be restored.
    Failed {
        reason: String,
    },
    /// Reinstalling is not wired in this build: nothing was touched.
    Unavailable,
}

/// Installs `to`; if that fails (or the engine is not healthy afterwards) installs `from` again.
pub fn run_update(
    installer: &dyn EngineInstaller,
    from: &str,
    to: &str,
    can_roll_back: bool,
    healthy_after: &dyn Fn() -> bool,
) -> UpdateResult {
    let failure = match installer.install(to) {
        Ok(()) if healthy_after() => return UpdateResult::Updated,
        Ok(()) => "the new version did not start".to_string(),
        Err(e) if e.code == "installerUnavailable" => return UpdateResult::Unavailable,
        Err(e) => e.message,
    };
    if !can_roll_back {
        return UpdateResult::Failed {
            reason: format!("{failure}; no earlier installer was kept"),
        };
    }
    match installer.install(from) {
        Ok(()) => UpdateResult::RolledBack { reason: failure },
        Err(e) => UpdateResult::Failed {
            reason: format!("{failure}; going back also failed: {}", e.message),
        },
    }
}

// ---------------------------------------------------------------------------------------------
// Settings file
// ---------------------------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Settings {
    pub auto_update: bool,
    pub away_skipped: bool,
    pub update_failed_for: Option<String>,
}

impl Default for Settings {
    /// Automatic updates are OFF unless someone turned them on, or Kynthos installed the engine
    /// itself (see `SettingsStore::load_effective`): a streaming engine Kynthos did not install is
    /// never touched on its own.
    fn default() -> Self {
        Self {
            auto_update: false,
            away_skipped: false,
            update_failed_for: None,
        }
    }
}

pub struct SettingsStore {
    path: PathBuf,
}

impl SettingsStore {
    pub fn new(path: PathBuf) -> Self {
        Self { path }
    }

    pub fn default_store() -> Self {
        Self::new(health_dir().join("health-settings.json"))
    }

    pub fn load(&self) -> Settings {
        std::fs::read_to_string(&self.path)
            .ok()
            .and_then(|t| serde_json::from_str(t.trim_start_matches('\u{feff}')).ok())
            .unwrap_or_default()
    }

    /// The settings as they apply: when nobody has saved a choice yet, automatic updates are on
    /// only for an engine Kynthos installed itself (`installed_by_kynthos`).
    pub fn load_effective(&self, installed_by_kynthos: bool) -> Settings {
        let saved = self.path.exists();
        let mut s = self.load();
        if !saved && installed_by_kynthos {
            s.auto_update = true;
        }
        s
    }

    pub fn update(&self, change: impl FnOnce(Settings) -> Settings) -> std::io::Result<Settings> {
        let next = change(self.load());
        let bytes = serde_json::to_vec_pretty(&next).map_err(std::io::Error::other)?;
        write_atomic(&self.path, &bytes)?;
        Ok(next)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::types::HealthError;
    use std::sync::Mutex;

    #[test]
    fn same_pinned_version_is_a_noop() {
        assert_eq!(
            decide(Some("2.0.0"), "2.0.0", true, false, None),
            Decision::NoOp
        );
        assert_eq!(
            decide(Some("2.1.0"), "2.0.0", true, false, None),
            Decision::NoOp
        );
    }

    #[test]
    fn newer_pinned_version_updates() {
        assert_eq!(
            decide(Some("1.9.4"), "2.0.0", true, false, None),
            Decision::Update {
                from: "1.9.4".into(),
                to: "2.0.0".into()
            }
        );
    }

    #[test]
    fn disabled_missing_busy_and_failed_never_update() {
        assert_eq!(
            decide(Some("1.9.4"), "2.0.0", false, false, None),
            Decision::Disabled
        );
        assert_eq!(
            decide(None, "2.0.0", true, false, None),
            Decision::NotInstalled
        );
        assert_eq!(
            decide(Some("1.9.4"), "2.0.0", true, true, None),
            Decision::Defer
        );
        assert_eq!(
            decide(Some("1.9.4"), "2.0.0", true, false, Some("2.0.0")),
            Decision::NoOp
        );
        assert_eq!(
            decide(Some("1.9.4"), "2.1.0", true, false, Some("2.0.0")),
            Decision::Update {
                from: "1.9.4".into(),
                to: "2.1.0".into()
            }
        );
        assert_eq!(
            decide(Some("unknown"), "2.0.0", true, false, None),
            Decision::NoOp
        );
    }

    struct FakeInstaller {
        calls: Mutex<Vec<String>>,
        fail_on: Vec<&'static str>,
        unavailable: bool,
    }

    impl FakeInstaller {
        fn new(fail_on: Vec<&'static str>) -> Self {
            Self {
                calls: Mutex::new(vec![]),
                fail_on,
                unavailable: false,
            }
        }
    }

    impl EngineInstaller for FakeInstaller {
        fn install(&self, version: &str) -> Result<(), HealthError> {
            self.calls.lock().unwrap().push(version.into());
            if self.unavailable {
                return Err(HealthError::new("installerUnavailable", "no"));
            }
            if self.fail_on.contains(&version) {
                return Err(HealthError::new(
                    "installFailed",
                    "The installer did not finish.",
                ));
            }
            Ok(())
        }
    }

    #[test]
    fn successful_update() {
        let i = FakeInstaller::new(vec![]);
        assert_eq!(
            run_update(&i, "1.9.4", "2.0.0", true, &|| true),
            UpdateResult::Updated
        );
        assert_eq!(*i.calls.lock().unwrap(), ["2.0.0"]);
    }

    #[test]
    fn failure_rolls_back_to_the_previous_version() {
        let i = FakeInstaller::new(vec!["2.0.0"]);
        let r = run_update(&i, "1.9.4", "2.0.0", true, &|| true);
        assert!(matches!(r, UpdateResult::RolledBack { .. }));
        assert_eq!(*i.calls.lock().unwrap(), ["2.0.0", "1.9.4"]);
    }

    #[test]
    fn unhealthy_after_install_also_rolls_back() {
        let i = FakeInstaller::new(vec![]);
        let r = run_update(&i, "1.9.4", "2.0.0", true, &|| false);
        assert!(matches!(r, UpdateResult::RolledBack { .. }));
        assert_eq!(*i.calls.lock().unwrap(), ["2.0.0", "1.9.4"]);
    }

    #[test]
    fn no_old_installer_means_failed_not_rollback() {
        let i = FakeInstaller::new(vec!["2.0.0"]);
        let r = run_update(&i, "1.9.4", "2.0.0", false, &|| true);
        assert!(matches!(r, UpdateResult::Failed { .. }));
        assert_eq!(i.calls.lock().unwrap().len(), 1);
    }

    #[test]
    fn rollback_failure_is_reported() {
        let i = FakeInstaller::new(vec!["2.0.0", "1.9.4"]);
        let r = run_update(&i, "1.9.4", "2.0.0", true, &|| true);
        assert!(matches!(r, UpdateResult::Failed { .. }));
    }

    #[test]
    fn unwired_installer_touches_nothing() {
        let mut i = FakeInstaller::new(vec![]);
        i.unavailable = true;
        assert_eq!(
            run_update(&i, "1.9.4", "2.0.0", true, &|| true),
            UpdateResult::Unavailable
        );
        assert_eq!(i.calls.lock().unwrap().len(), 1);
    }

    #[test]
    fn automatic_updates_are_off_by_default_and_on_only_for_an_engine_kynthos_installed() {
        let dir = std::env::temp_dir().join(format!("kynthos-set-{}", uuid::Uuid::new_v4()));
        let store = SettingsStore::new(dir.join("health-settings.json"));
        assert!(!store.load().auto_update);
        assert!(
            !store.load_effective(false).auto_update,
            "an engine Kynthos did not install"
        );
        assert!(
            store.load_effective(true).auto_update,
            "Kynthos installed it"
        );
        // A saved choice always wins.
        store
            .update(|s| Settings {
                auto_update: false,
                ..s
            })
            .unwrap();
        assert!(!store.load_effective(true).auto_update);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn settings_persist() {
        let dir = std::env::temp_dir().join(format!("kynthos-set-{}", uuid::Uuid::new_v4()));
        let store = SettingsStore::new(dir.join("health-settings.json"));
        store
            .update(|s| Settings {
                auto_update: true,
                ..s
            })
            .unwrap();
        assert!(store.load().auto_update);
        store
            .update(|s| Settings {
                auto_update: false,
                ..s
            })
            .unwrap();
        assert!(!store.load().auto_update);
        store
            .update(|s| Settings {
                update_failed_for: Some("2.0.0".into()),
                ..s
            })
            .unwrap();
        let s = store.load();
        assert!(!s.auto_update);
        assert_eq!(s.update_failed_for.as_deref(), Some("2.0.0"));
        let _ = std::fs::remove_dir_all(dir);
    }
}
