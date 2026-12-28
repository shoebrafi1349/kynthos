//! Asks for the Windows password and checks it once per try. It never leaves this process except to Windows.

use std::ffi::c_void;
use std::io;

use kynthos_signin_core::ident::Sid;
use kynthos_signin_core::secret::Secret;
use kynthos_signin_core::sys::{Account, own, token_user, wide};
use windows::Win32::Foundation::{ERROR_CANCELLED, ERROR_LOGON_FAILURE, ERROR_SUCCESS, HANDLE};
use windows::Win32::Security::Credentials::{
    CRED_PACK_GENERIC_CREDENTIALS, CRED_PACK_PROTECTED_CREDENTIALS, CREDUI_INFOW,
    CREDUIWIN_GENERIC, CredPackAuthenticationBufferW, CredUIPromptForWindowsCredentialsW,
    CredUnPackAuthenticationBufferW,
};
use windows::Win32::Security::{LOGON32_LOGON_INTERACTIVE, LOGON32_PROVIDER_DEFAULT, LogonUserW};
use windows::Win32::System::Com::CoTaskMemFree;
use windows::core::{PCWSTR, PWSTR};
use zeroize::{Zeroize, Zeroizing};

use crate::problem::Problem;

pub const TRIES: u32 = 3;

pub enum Verdict {
    Right,
    Wrong,
    /// Another try would not help.
    Stop(Problem),
}

/// At most [`TRIES`] tries. `ask` gets true when the last one was wrong, `check` sees every password once.
pub fn ask_until_right(
    mut ask: impl FnMut(bool) -> Result<Secret, Problem>,
    mut check: impl FnMut(&Secret) -> Verdict,
) -> Result<Secret, Problem> {
    for attempt in 0..TRIES {
        let password = ask(attempt > 0)?;
        // An empty password cannot unlock anything, so Windows is not even asked.
        if password.is_empty() {
            continue;
        }
        match check(&password) {
            Verdict::Right => return Ok(password),
            Verdict::Wrong => {}
            Verdict::Stop(problem) => return Err(problem),
        }
    }
    Err(Problem::WrongPassword)
}

fn unexpected(error: impl Into<io::Error>) -> Problem {
    Problem::Unexpected(error.into().to_string())
}

/// The user name for the dialog, packed the way the dialog wants it.
fn pack_name(name: &str) -> io::Result<Vec<u8>> {
    let name = wide(name);
    let empty = [0u16; 1];
    let mut size = 0u32;
    // SAFETY: both texts end in a zero. Without a buffer this only asks for the size, and always "fails".
    let _ = unsafe {
        CredPackAuthenticationBufferW(
            CRED_PACK_GENERIC_CREDENTIALS,
            PCWSTR(name.as_ptr()),
            PCWSTR(empty.as_ptr()),
            None,
            &mut size,
        )
    };
    let mut packed = vec![0u8; size as usize];
    // SAFETY: as above, and the buffer has the size Windows asked for.
    unsafe {
        CredPackAuthenticationBufferW(
            CRED_PACK_GENERIC_CREDENTIALS,
            PCWSTR(name.as_ptr()),
            PCWSTR(empty.as_ptr()),
            Some(packed.as_mut_ptr()),
            &mut size,
        )
    }?;
    Ok(packed)
}

/// Takes the password out of what the dialog gave back.
fn unpack_password(packed: &[u8]) -> io::Result<Secret> {
    // The longest password Windows takes is 256 characters.
    let mut password: Secret = Zeroizing::new(vec![0u16; 1024]);
    let mut name = [0u16; 1024];
    let (mut name_len, mut password_len) = (name.len() as u32, password.len() as u32);
    // SAFETY: all buffers are valid and their real sizes are passed.
    unsafe {
        CredUnPackAuthenticationBufferW(
            CRED_PACK_PROTECTED_CREDENTIALS,
            packed.as_ptr().cast(),
            packed.len() as u32,
            Some(PWSTR(name.as_mut_ptr())),
            &mut name_len,
            None,
            None,
            Some(PWSTR(password.as_mut_ptr())),
            &mut password_len,
        )
    }?;
    let end = password.iter().position(|unit| *unit == 0).unwrap_or(0);
    password.truncate(end);
    Ok(password)
}

/// Shows the Windows password dialog.
pub fn prompt(account: &Account, wrong_before: bool) -> Result<Secret, Problem> {
    let caption = wide("Kynthos: Wake and unlock");
    let message = wide(&format!(
        "Type the Windows password of {}. Not the PIN. Windows keeps it safe on this PC, Kynthos never sees it.",
        account.name
    ));
    let info = CREDUI_INFOW {
        cbSize: size_of::<CREDUI_INFOW>() as u32,
        pszMessageText: PCWSTR(message.as_ptr()),
        pszCaptionText: PCWSTR(caption.as_ptr()),
        ..Default::default()
    };
    let known = pack_name(&format!(r"{}\{}", account.domain, account.name)).map_err(unexpected)?;
    let mut package = 0u32;
    let mut packed: *mut c_void = std::ptr::null_mut();
    let mut size = 0u32;
    let last_error = if wrong_before {
        ERROR_LOGON_FAILURE.0
    } else {
        0
    };
    // SAFETY: the texts end in a zero and outlive the call, and all sizes and out pointers are right.
    let answer = unsafe {
        CredUIPromptForWindowsCredentialsW(
            Some(&info),
            last_error,
            &mut package,
            Some(known.as_ptr().cast()),
            known.len() as u32,
            &mut packed,
            &mut size,
            None,
            CREDUIWIN_GENERIC,
        )
    };
    if answer == ERROR_CANCELLED.0 {
        return Err(Problem::Cancelled);
    }
    if answer != ERROR_SUCCESS.0 || packed.is_null() {
        return Err(unexpected(io::Error::from_raw_os_error(
            answer.cast_signed(),
        )));
    }
    // SAFETY: on success Windows gives `size` bytes that are ours. They are overwritten before they are freed.
    unsafe {
        let bytes = std::slice::from_raw_parts_mut(packed.cast::<u8>(), size as usize);
        let password = unpack_password(bytes);
        bytes.zeroize();
        CoTaskMemFree(Some(packed.cast_const()));
        password.map_err(unexpected)
    }
}

/// Asks Windows once whether the password is right, with the same kind of sign-in the lock screen uses.
pub fn check(account: &Account, user: &Sid, password: &Secret) -> Verdict {
    let (name, domain) = (wide(&account.name), wide(&account.domain));
    // The room is reserved first, so the copy never moves.
    let mut text: Secret = Zeroizing::new(Vec::with_capacity(password.len() + 1));
    text.extend_from_slice(password);
    text.push(0);
    let mut token = HANDLE::default();
    // SAFETY: all texts end in a zero and the out pointer is valid.
    let result = unsafe {
        LogonUserW(
            PCWSTR(name.as_ptr()),
            PCWSTR(domain.as_ptr()),
            PCWSTR(text.as_ptr()),
            LOGON32_LOGON_INTERACTIVE,
            LOGON32_PROVIDER_DEFAULT,
            &mut token,
        )
    };
    if let Err(error) = result {
        return if error.code() == ERROR_LOGON_FAILURE.to_hresult() {
            Verdict::Wrong
        } else {
            Verdict::Stop(Problem::AccountCannotSignIn(error.message()))
        };
    }
    // SAFETY: the call above just made this handle.
    let token = unsafe { own(token) };
    match token_user(&token) {
        Ok(found) if found == *user => Verdict::Right,
        Ok(_) => Verdict::Stop(Problem::Unexpected(
            "Windows signed in another account".into(),
        )),
        Err(error) => Verdict::Stop(unexpected(error)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn secret(text: &str) -> Secret {
        Zeroizing::new(text.encode_utf16().collect())
    }

    #[test]
    fn the_right_password_ends_the_questions() {
        let mut asked = Vec::new();
        let mut answers = ["no", "yes", "never"].iter();
        let got = ask_until_right(
            |wrong| {
                asked.push(wrong);
                Ok(secret(answers.next().unwrap()))
            },
            |p| {
                if *p == secret("yes") {
                    Verdict::Right
                } else {
                    Verdict::Wrong
                }
            },
        );
        assert_eq!(got, Ok(secret("yes")));
        assert_eq!(asked, [false, true]);
    }

    #[test]
    fn three_wrong_ones_and_it_is_over() {
        let mut checks = 0;
        let got = ask_until_right(
            |_| Ok(secret("no")),
            |_| {
                checks += 1;
                Verdict::Wrong
            },
        );
        assert_eq!(got, Err(Problem::WrongPassword));
        assert_eq!(checks, 3);
    }

    #[test]
    fn a_locked_account_or_cancel_stops_at_once() {
        let mut checks = 0;
        let got = ask_until_right(
            |_| Ok(secret("no")),
            |_| {
                checks += 1;
                Verdict::Stop(Problem::AccountCannotSignIn("locked".into()))
            },
        );
        assert_eq!(got, Err(Problem::AccountCannotSignIn("locked".into())));
        assert_eq!(checks, 1);
        let got = ask_until_right(|_| Err(Problem::Cancelled), |_| Verdict::Right);
        assert_eq!(got, Err(Problem::Cancelled));
    }

    #[test]
    fn an_empty_password_is_never_tried() {
        let got = ask_until_right(|_| Ok(secret("")), |_| Verdict::Right);
        assert_eq!(got, Err(Problem::WrongPassword));
    }

    #[test]
    fn the_dialog_format_is_understood() {
        let packed = pack_name(r"MY-PC\Sam").unwrap();
        assert!(!packed.is_empty());
        assert_eq!(unpack_password(&packed).unwrap(), secret(""));
        assert!(unpack_password(&[1, 2, 3]).is_err());

        // The same with a password in it, as the dialog gives it back.
        let (name, word) = (wide(r"MY-PC\Sam"), wide("test w\u{f6}rd"));
        let mut size = 1024u32;
        let mut packed = vec![0u8; size as usize];
        // SAFETY: both texts end in a zero and the size of the buffer is passed.
        unsafe {
            CredPackAuthenticationBufferW(
                CRED_PACK_GENERIC_CREDENTIALS,
                PCWSTR(name.as_ptr()),
                PCWSTR(word.as_ptr()),
                Some(packed.as_mut_ptr()),
                &mut size,
            )
        }
        .unwrap();
        let got = unpack_password(&packed[..size as usize]).unwrap();
        assert_eq!(got, secret("test w\u{f6}rd"));
    }
}
