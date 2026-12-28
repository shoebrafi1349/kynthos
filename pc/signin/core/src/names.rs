//! Every name the sign-in part uses on a PC, in one place.

use windows::core::GUID;

/// Class id of the credential provider.
pub const CLSID: GUID = GUID::from_u128(0xd675740a_e33d_4622_ae26_2439286b820a);
pub const CLSID_TEXT: &str = "{D675740A-E33D-4622-AE26-2439286B820A}";

/// All keys are below HKEY_LOCAL_MACHINE.
pub const CONFIG_KEY: &str = r"SOFTWARE\KynthosSignIn";
/// The DLL writes its last result here. Normal users can only read it.
pub const STATE_KEY: &str = r"SOFTWARE\KynthosSignIn\State";
pub const CLASS_KEY: &str = r"SOFTWARE\Classes\CLSID\{D675740A-E33D-4622-AE26-2439286B820A}";
pub const PROVIDER_KEY: &str = r"SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers\{D675740A-E33D-4622-AE26-2439286B820A}";

pub const VALUE_USER_SID: &str = "UserSid";
pub const VALUE_APP_PATH: &str = "AppPath";
/// Where the power-on service is. Only there while a phone may do the first sign-in after a start.
/// What the power-on list holds, for the Kynthos page. No secrets: every user may read it.
pub const VALUE_POWER_ON: &str = "PowerOnList";
pub const VALUE_SERVICE_PATH: &str = "ServicePath";
pub const VALUE_DLL_PATH: &str = "DllPath";
pub const VALUE_VERSION: &str = "Version";
pub const VALUE_PASSWORD_STORED: &str = "PasswordStored";

pub const VALUE_PASSWORD_REJECTED: &str = "PasswordRejected";
/// Tries without a known good end, see [`crate::attempts`].
pub const VALUE_ATTEMPTS: &str = "OpenAttempts";
pub const VALUE_LAST_RESULT: &str = "LastResult";
pub const VALUE_LAST_RESULT_AT: &str = "LastResultAtUnixMs";

/// `L$` makes it a local secret: it cannot be read over the network.
pub const SECRET_NAME: &str = "L$KynthosSignIn";

pub const DLL_NAME: &str = "kynthos_signin.dll";

/// The well-known SID of the Windows system account.
pub const SYSTEM_SID: &str = "S-1-5-18";

/// The power-on service. It runs under its own account with few rights, never as SYSTEM.
pub const SERVICE_NAME: &str = "KynthosWake";
/// The account `NT SERVICE\KynthosWake`. Windows makes this SID from the name alone (`sc showsid KynthosWake`).
pub const SERVICE_SID: &str = "S-1-5-80-1536728005-2804873393-1168129921-1452502019-1330545209";

/// One pipe per Windows session, so two sign-in screens never fight over one name.
pub fn pipe_name(session: u32) -> String {
    format!(r"\\.\pipe\Kynthos.SignIn.v1.{session}")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_class_id_is_the_same_everywhere() {
        assert_eq!(format!("{{{CLSID:?}}}"), CLSID_TEXT);
        assert!(CLASS_KEY.ends_with(CLSID_TEXT));
        assert!(PROVIDER_KEY.ends_with(CLSID_TEXT));
    }
}
