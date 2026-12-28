//! What the setup program wrote down: who may be unlocked, and which program may ask.

use crate::ident::{AppPath, Sid};
use crate::{names, reg};

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Config {
    pub user: Sid,
    pub app: AppPath,
    /// The power-on service, when it is set up. It may only ask on a screen where nobody is signed in.
    pub service: Option<AppPath>,
}

impl Config {
    /// Anything missing or odd gives `None`, and then nothing is offered.
    pub fn from_values(user_sid: Option<&str>, app_path: Option<&str>) -> Option<Config> {
        let user = Sid::parse(user_sid?).filter(Sid::is_person_account)?;
        let app = AppPath::parse(app_path?)?;
        Some(Config {
            user,
            app,
            service: None,
        })
    }

    pub fn load() -> Option<Config> {
        let text = |name| reg::read_string(names::CONFIG_KEY, name);
        let config = Config::from_values(
            text(names::VALUE_USER_SID).as_deref(),
            text(names::VALUE_APP_PATH).as_deref(),
        )?;
        // An odd service path only switches the service off.
        let service = text(names::VALUE_SERVICE_PATH).and_then(|path| AppPath::parse(&path));
        Some(Config { service, ..config })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const SID: &str = "S-1-5-21-1-2-3-1001";
    const APP: &str = r"C:\Software\Kynthos\Kynthos.exe";

    #[test]
    fn a_full_config_is_read() {
        let config = Config::from_values(Some(SID), Some(APP)).unwrap();
        assert_eq!(config.user.as_str(), SID);
        assert_eq!(config.app.as_str(), APP);
    }

    #[test]
    fn half_a_config_is_no_config() {
        assert_eq!(Config::from_values(None, Some(APP)), None);
        assert_eq!(Config::from_values(Some(SID), None), None);
        assert_eq!(Config::from_values(Some(""), Some(APP)), None);
        assert_eq!(Config::from_values(Some("S-1-5-18"), Some(APP)), None);
        assert_eq!(Config::from_values(Some(SID), Some("Kynthos.exe")), None);
    }
}
