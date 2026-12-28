//! Which accounts can be set up: a normal account that lives on this PC, with its own password.

use std::io;

use kynthos_signin_core::ident::Sid;
use kynthos_signin_core::sys::{Account, computer_name, is_on_this_pc, lookup_account, wide};
use windows::Win32::NetworkManagement::NetManagement::{
    NetApiBufferFree, NetUserGetInfo, USER_INFO_24,
};
use windows::core::PCWSTR;

use crate::problem::Problem;

/// Pure rule. `online` is `None` when Windows could not say whether it is a Microsoft account.
fn judge(on_this_pc: bool, online: Option<bool>) -> Result<(), Problem> {
    let no = |why: &str| Err(Problem::AccountNotSupported(why.to_owned()));
    match (on_this_pc, online) {
        (false, _) => {
            no("It is a work, school or network account. Only an account of this PC works.")
        }
        (true, Some(true)) => no(
            "It signs in with a Microsoft account. Only a local account of this PC works for now.",
        ),
        (true, None) => {
            no("Windows did not say whether it is a Microsoft account, so it was left alone.")
        }
        (true, Some(false)) => Ok(()),
    }
}

pub fn find(user: &Sid) -> Result<Account, Problem> {
    let account = lookup_account(user)
        .map_err(|_| Problem::AccountNotSupported("Windows does not know it.".to_owned()))?;
    let computer = computer_name().map_err(|e| Problem::Unexpected(e.to_string()))?;
    let on_this_pc = is_on_this_pc(&account, &computer);
    let online = on_this_pc
        .then(|| is_microsoft_account(&account.name).ok())
        .flatten();
    judge(on_this_pc, online).map(|()| account)
}

fn is_microsoft_account(name: &str) -> io::Result<bool> {
    let name = wide(name);
    let mut info: *mut u8 = std::ptr::null_mut();
    // SAFETY: the name ends in a zero and the out pointer is valid. Level 24 gives a USER_INFO_24.
    let answer = unsafe { NetUserGetInfo(PCWSTR::null(), PCWSTR(name.as_ptr()), 24, &mut info) };
    if answer != 0 || info.is_null() {
        return Err(io::Error::from_raw_os_error(answer.cast_signed()));
    }
    // SAFETY: on success the block holds a USER_INFO_24, and it is ours to free.
    unsafe {
        let online = (*info.cast::<USER_INFO_24>())
            .usri24_internet_identity
            .as_bool();
        NetApiBufferFree(Some(info.cast_const().cast()));
        Ok(online)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use kynthos_signin_core::sys::{my_token, token_user};

    #[test]
    fn only_a_sure_local_account_is_taken() {
        assert_eq!(judge(true, Some(false)), Ok(()));
        for (on_this_pc, online) in [
            (true, Some(true)),
            (true, None),
            (false, None),
            (false, Some(false)),
        ] {
            assert!(judge(on_this_pc, online).is_err());
        }
    }

    #[test]
    fn unknown_accounts_are_refused() {
        let nobody = Sid::parse("S-1-5-21-1-2-3-1001").unwrap();
        assert!(find(&nobody).is_err());
    }

    /// Depends on the PC, so it only runs when asked: `cargo test -- --ignored`.
    #[test]
    #[ignore = "true only for a local account"]
    fn my_own_account_can_be_set_up() {
        let me = token_user(&my_token().unwrap()).unwrap();
        assert!(find(&me).is_ok());
    }
}
