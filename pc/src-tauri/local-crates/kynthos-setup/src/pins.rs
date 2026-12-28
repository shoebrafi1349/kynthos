//! Pinned engine release (owned by WP-A, read by WP-C).

/// One pinned downloadable file.
#[derive(Debug, Clone, Copy)]
pub struct EnginePin {
    pub name: &'static str,
    pub version: &'static str,
    pub file: &'static str,
    pub sha256: &'static str,
    pub size: u64,
    pub url: &'static str,
}

/// The engine release Kynthos installs and tests against (2.0.6, the version running on the test PC since
/// 2026-11-05; installer verified by hash and by its SignPath Foundation signature). Its installer has no
/// silent switch, so the install arguments are still untested: reinstall and auto update stay hidden in
/// the app until they are tried on a spare machine (review H2).
pub const ENGINE_PIN: EnginePin = EnginePin {
    name: "Vibepollo",
    version: "2.0.6",
    file: "VibepolloSetup-v2.0.6.exe",
    sha256: "c488977ac49e391dfd963d97439a01a9c56d4ff21a6061226adb6d69d0aae9e4",
    size: 47_472_936,
    url: "https://github.com/Nonary/Vibepollo/releases/download/2.0.6/VibepolloSetup-v2.0.6.exe",
};

/// The release before the pin, kept so a failed update can go back to it.
pub const ENGINE_PREVIOUS: EnginePin = EnginePin {
    name: "Vibepollo",
    version: "2.0.1",
    file: "VibepolloSetup-v2.0.1.exe",
    sha256: "fae5f3c901f88ecfb92e1d039ec0cd492c1e37dd093128639a0fd9a72f14ff95",
    size: 46_481_704,
    url: "https://github.com/Nonary/Vibepollo/releases/download/2.0.1/VibepolloSetup-v2.0.1.exe",
};

/// An older release that also stays allowed for a rollback.
pub const ENGINE_OLDEST: EnginePin = EnginePin {
    name: "Vibepollo",
    version: "2.0.0",
    file: "VibepolloSetup-v2.0.0.exe",
    sha256: "7b3500ec0c774644ce5a435a48f61c046c48494d0f18b67afa0b3561931794b7",
    size: 45_578_024,
    url: "https://github.com/Nonary/Vibepollo/releases/download/2.0.0/VibepolloSetup-v2.0.0.exe",
};

pub const ENGINE_RELEASE_PAGE: &str = "https://github.com/Nonary/Vibepollo/releases/tag/2.0.6";

/// Every engine version Kynthos may ever install or roll back to. Anything an elevated step runs
/// must be one of these (version, file, SHA-256, size); a hash read from a file on disk never
/// decides an elevated run.
pub const ALLOWED_ENGINES: &[EnginePin] = &[ENGINE_PIN, ENGINE_PREVIOUS, ENGINE_OLDEST];

/// The allow-listed engine with this version, if any.
pub fn allowed_engine(version: &str) -> Option<EnginePin> {
    ALLOWED_ENGINES
        .iter()
        .copied()
        .find(|p| p.version == version)
}

/// Who must have signed the engine installer (Authenticode subject, organisation or common name).
/// Checked on the staged copy inside the elevated step, next to the SHA-256.
pub const ENGINE_SIGNERS: &[&str] = &["SignPath Foundation"];

#[cfg(test)]
mod tests {
    use super::ENGINE_PIN;

    #[test]
    fn only_listed_versions_are_allowed() {
        assert!(super::allowed_engine(ENGINE_PIN.version).is_some());
        assert!(super::allowed_engine("0.0.1").is_none());
        assert!(!super::ENGINE_SIGNERS.is_empty());
    }

    #[test]
    fn pin_hash_is_64_hex_chars() {
        assert_eq!(ENGINE_PIN.sha256.len(), 64);
        assert!(ENGINE_PIN.sha256.chars().all(|c| c.is_ascii_hexdigit()));
    }

    #[test]
    fn the_previous_release_stays_allowed_for_a_rollback() {
        let old = super::allowed_engine("2.0.0").expect("2.0.0 stays allowed");
        assert_eq!(old.sha256.len(), 64);
        assert_ne!(old.sha256, ENGINE_PIN.sha256);
        assert_ne!(old.version, ENGINE_PIN.version);
    }

    #[test]
    fn the_pin_points_at_its_own_release() {
        assert!(ENGINE_PIN.url.contains(ENGINE_PIN.version));
        assert!(ENGINE_PIN.url.ends_with(ENGINE_PIN.file));
        assert!(super::ENGINE_RELEASE_PAGE.ends_with(ENGINE_PIN.version));
    }
}
