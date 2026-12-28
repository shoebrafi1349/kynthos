//! The Windows password in the protected store of Windows (an LSA secret).
//!
//! Only SYSTEM and administrators can read it. Every copy we hold is overwritten before it is freed.

use std::io;

use windows::Win32::Foundation::{NTSTATUS, STATUS_OBJECT_NAME_NOT_FOUND};
use windows::Win32::Security::Authentication::Identity::{
    LSA_HANDLE, LSA_OBJECT_ATTRIBUTES, LSA_UNICODE_STRING, LsaClose, LsaFreeMemory,
    LsaNtStatusToWinError, LsaOpenPolicy, LsaRetrievePrivateData, LsaStorePrivateData,
    POLICY_CREATE_SECRET, POLICY_GET_PRIVATE_INFORMATION,
};
use windows::core::PWSTR;
use zeroize::{Zeroize, Zeroizing};

use crate::names::SECRET_NAME;

/// UTF-16 text without a zero at the end. Overwritten on drop.
pub type Secret = Zeroizing<Vec<u16>>;

fn check(status: NTSTATUS) -> io::Result<()> {
    if status.is_ok() {
        return Ok(());
    }
    // SAFETY: only turns one number into another.
    let code = unsafe { LsaNtStatusToWinError(status) };
    Err(io::Error::from_raw_os_error(code.cast_signed()))
}

struct Policy(LSA_HANDLE);

impl Policy {
    fn open(access: i32) -> io::Result<Policy> {
        let attributes = LSA_OBJECT_ATTRIBUTES::default();
        let mut raw = LSA_HANDLE::default();
        // SAFETY: `None` means this PC, the attributes are not used by Windows, the out pointer is valid.
        check(unsafe { LsaOpenPolicy(None, &attributes, access.cast_unsigned(), &mut raw) })?;
        Ok(Policy(raw))
    }
}

impl Drop for Policy {
    fn drop(&mut self) {
        // SAFETY: the handle came from LsaOpenPolicy and is closed only here.
        let _ = unsafe { LsaClose(self.0) };
    }
}

/// A view on `text`. Only valid while `text` is not moved or changed.
fn view(text: &[u16]) -> io::Result<LSA_UNICODE_STRING> {
    let bytes = u16::try_from(size_of_val(text))
        .map_err(|_| io::Error::from(io::ErrorKind::InvalidInput))?;
    Ok(LSA_UNICODE_STRING {
        Length: bytes,
        MaximumLength: bytes,
        // Windows only reads through this pointer.
        Buffer: PWSTR(text.as_ptr().cast_mut()),
    })
}

/// `Ok(None)` when nothing is stored.
pub fn load() -> io::Result<Option<Secret>> {
    let policy = Policy::open(POLICY_GET_PRIVATE_INFORMATION)?;
    let name: Vec<u16> = SECRET_NAME.encode_utf16().collect();
    let key = view(&name)?;
    let mut found: *mut LSA_UNICODE_STRING = std::ptr::null_mut();
    // SAFETY: the policy is open, and `key` points at `name`, which lives until the end of this function.
    let status = unsafe { LsaRetrievePrivateData(policy.0, &key, &mut found) };
    if status == STATUS_OBJECT_NAME_NOT_FOUND {
        return Ok(None);
    }
    check(status)?;
    if found.is_null() {
        return Ok(None);
    }
    // SAFETY: on success Windows gives one LSA_UNICODE_STRING whose buffer holds `Length` bytes. It is ours until
    // LsaFreeMemory, so it can be overwritten first.
    let secret = unsafe {
        let text = &*found;
        let secret = if text.Buffer.is_null() {
            Secret::default()
        } else {
            let units = std::slice::from_raw_parts_mut(text.Buffer.0, usize::from(text.Length) / 2);
            let copy = Zeroizing::new(units.to_vec());
            units.zeroize();
            copy
        };
        let _ = LsaFreeMemory(Some(found.cast_const().cast()));
        secret
    };
    Ok(Some(secret).filter(|s| !s.is_empty()))
}

pub fn store(password: &[u16]) -> io::Result<()> {
    write(Some(password))
}

/// Deleting what is not there is fine.
pub fn delete() -> io::Result<()> {
    write(None)
}

fn write(password: Option<&[u16]>) -> io::Result<()> {
    let policy = Policy::open(POLICY_CREATE_SECRET)?;
    let name: Vec<u16> = SECRET_NAME.encode_utf16().collect();
    let key = view(&name)?;
    let data = password.map(view).transpose()?;
    // SAFETY: the policy is open, and `key` and `data` point at buffers that outlive the call. A missing `data`
    // means "delete".
    let status =
        unsafe { LsaStorePrivateData(policy.0, &key, data.as_ref().map(std::ptr::from_ref)) };
    if password.is_none() && status == STATUS_OBJECT_NAME_NOT_FOUND {
        return Ok(());
    }
    check(status)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn too_long_text_is_refused_before_windows_sees_it() {
        assert!(view(&[0u16; 40_000]).is_err());
        assert_eq!(view(&[0u16; 3]).unwrap().Length, 6);
    }
}
