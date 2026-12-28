//! What the provider needs from Windows. Tests put a pretend PC in its place.

use std::io;

use kynthos_signin_core::attempts::Attempts;
use kynthos_signin_core::config::Config;
use kynthos_signin_core::gate::Now;
use kynthos_signin_core::ident::Sid;
use kynthos_signin_core::names;
use kynthos_signin_core::outcome::{Outcome, describe};
use kynthos_signin_core::pipe::pipe_sddl;
use kynthos_signin_core::reg::{self, Key};
use kynthos_signin_core::secret::{self, Secret};
use kynthos_signin_core::sys::{self, Account};
use windows::Win32::Foundation::{HANDLE, NTSTATUS};
use windows::Win32::Security::Authentication::Identity::{
    LSA_STRING, LsaConnectUntrusted, LsaDeregisterLogonProcess, LsaLookupAuthenticationPackage,
};
use windows::Win32::Security::Credentials::CredProtectW;
use windows::core::{PSTR, PWSTR, Result};
use zeroize::Zeroizing;

pub trait Host: Send + Sync {
    fn config(&self) -> Option<Config>;
    fn password_rejected(&self) -> io::Result<bool>;
    fn attempts(&self) -> io::Result<Attempts>;
    fn set_attempts(&self, attempts: Attempts) -> io::Result<()>;
    fn password(&self) -> io::Result<Option<Secret>>;
    /// Makes the password unreadable for everything but Windows sign-in.
    fn protect(&self, password: &Secret) -> Result<Secret>;
    fn account(&self, user: &Sid) -> io::Result<Account>;
    fn sign_in_package(&self) -> Result<u32>;
    fn session(&self) -> io::Result<u32>;
    fn pipe_name(&self, session: u32) -> String;
    fn pipe_rules(&self, config: &Config) -> String;
    fn nobody_signed_in(&self, session: u32) -> bool;
    fn now(&self) -> Now;
    /// Writes down how a try ended. A good end also wipes the open tries.
    fn record(&self, outcome: Outcome, status: i32) -> io::Result<()>;
    /// Writes down a problem before anything was tried.
    fn note(&self, what: &str, code: i32) -> io::Result<()>;
}

/// The real PC.
pub struct Windows;

impl Host for Windows {
    fn config(&self) -> Option<Config> {
        Config::load()
    }

    fn password_rejected(&self) -> io::Result<bool> {
        let mark = reg::try_read_number(names::STATE_KEY, names::VALUE_PASSWORD_REJECTED)?;
        Ok(mark.is_some_and(|mark| mark != 0))
    }

    fn attempts(&self) -> io::Result<Attempts> {
        let text = reg::try_read_string(names::STATE_KEY, names::VALUE_ATTEMPTS)?;
        Ok(Attempts::from_text(text.as_deref()))
    }

    fn set_attempts(&self, attempts: Attempts) -> io::Result<()> {
        Key::open_to_write(names::STATE_KEY)?.set_string(names::VALUE_ATTEMPTS, &attempts.to_text())
    }

    fn password(&self) -> io::Result<Option<Secret>> {
        secret::load()
    }

    fn protect(&self, password: &Secret) -> Result<Secret> {
        // CredProtect wants a zero at the end. The room is reserved first, so the copy never moves.
        let mut plain: Secret = Zeroizing::new(Vec::with_capacity(password.len() + 1));
        plain.extend_from_slice(password);
        plain.push(0);
        let mut size = 0u32;
        // SAFETY: a null buffer with size 0 only asks for the size. That call always ends with an error.
        let _ = unsafe { CredProtectW(false, &plain, PWSTR::null(), &mut size, None) };
        let mut sealed: Secret = Zeroizing::new(vec![0; size as usize]);
        // SAFETY: the buffer is writable and `size` is its size.
        unsafe { CredProtectW(false, &plain, PWSTR(sealed.as_mut_ptr()), &mut size, None) }?;
        let end = sealed.iter().position(|unit| *unit == 0);
        if let Some(end) = end {
            sealed.truncate(end);
        }
        Ok(sealed)
    }

    fn account(&self, user: &Sid) -> io::Result<Account> {
        let account = sys::lookup_account(user)?;
        if sys::is_on_this_pc(&account, &sys::computer_name()?) {
            Ok(account)
        } else {
            Err(io::Error::from(io::ErrorKind::Unsupported))
        }
    }

    fn sign_in_package(&self) -> Result<u32> {
        let mut name = *b"Negotiate";
        let text = LSA_STRING {
            Length: name.len() as u16,
            MaximumLength: name.len() as u16,
            Buffer: PSTR(name.as_mut_ptr()),
        };
        let mut lsa = HANDLE::default();
        let mut package = 0u32;
        // SAFETY: `text` points at `name`, which outlives the calls, and the connection is closed right after.
        let status: NTSTATUS = unsafe {
            LsaConnectUntrusted(&mut lsa).ok()?;
            let status = LsaLookupAuthenticationPackage(lsa, &text, &mut package);
            let _ = LsaDeregisterLogonProcess(lsa);
            status
        };
        status.ok()?;
        Ok(package)
    }

    fn session(&self) -> io::Result<u32> {
        sys::my_session()
    }

    fn pipe_name(&self, session: u32) -> String {
        names::pipe_name(session)
    }

    fn pipe_rules(&self, config: &Config) -> String {
        pipe_sddl(config)
    }

    fn nobody_signed_in(&self, session: u32) -> bool {
        sys::nobody_signed_in(session)
    }

    fn now(&self) -> Now {
        sys::now()
    }

    fn record(&self, outcome: Outcome, status: i32) -> io::Result<()> {
        let key = Key::open_to_write(names::STATE_KEY)?;
        // What decides about later tries comes first.
        match outcome {
            Outcome::SignedIn => self.set_attempts(Attempts::default())?,
            Outcome::PasswordRejected => key.set_number(names::VALUE_PASSWORD_REJECTED, 1)?,
            // The open try stays, so failures of any kind add up too.
            Outcome::Failed => {}
        }
        self.write_result(&key, &describe(outcome, status))
    }

    fn note(&self, what: &str, code: i32) -> io::Result<()> {
        let key = Key::open_to_write(names::STATE_KEY)?;
        self.write_result(&key, &format!("{what} 0x{:08X}", code.cast_unsigned()))
    }
}

impl Windows {
    fn write_result(&self, key: &Key, text: &str) -> io::Result<()> {
        key.set_string(names::VALUE_LAST_RESULT, text)?;
        key.set_string(names::VALUE_LAST_RESULT_AT, &self.now().wall.to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn windows_knows_the_negotiate_package() {
        assert!(Windows.sign_in_package().is_ok());
    }

    #[test]
    fn a_protected_password_does_not_show_the_password() {
        let plain: Vec<u16> = "just a test word".encode_utf16().collect();
        let sealed = Windows.protect(&Zeroizing::new(plain.clone())).unwrap();
        assert!(!sealed.is_empty() && !sealed.contains(&0));
        assert!(
            !sealed
                .windows(4)
                .any(|part| plain.windows(4).any(|p| p == part))
        );
    }

    #[test]
    fn accounts_that_are_no_users_are_refused() {
        assert!(
            Windows
                .account(&Sid::parse("S-1-5-32-544").unwrap())
                .is_err()
        );
    }
}
