//! Small registry helpers. Every path is below HKEY_LOCAL_MACHINE, in the 64-bit view.

use std::ffi::c_void;
use std::io;

use windows::Win32::Foundation::{ERROR_FILE_NOT_FOUND, WIN32_ERROR};
use windows::Win32::System::Registry::{
    HKEY, HKEY_LOCAL_MACHINE, KEY_QUERY_VALUE, KEY_SET_VALUE, KEY_WOW64_64KEY, REG_DWORD,
    REG_ROUTINE_FLAGS, REG_SAM_FLAGS, REG_SZ, RRF_RT_REG_DWORD, RRF_RT_REG_SZ,
    RRF_SUBKEY_WOW6464KEY, RegCloseKey, RegGetValueW, RegOpenKeyExW, RegSetValueExW,
};
use windows::core::PCWSTR;

use crate::sys::wide;

/// An open key, closed on drop.
pub struct Key(HKEY);

impl Drop for Key {
    fn drop(&mut self) {
        // SAFETY: the handle came from a successful open or create call and is closed only here.
        let _ = unsafe { RegCloseKey(self.0) };
    }
}

pub fn check(result: WIN32_ERROR) -> io::Result<()> {
    if result.is_ok() {
        Ok(())
    } else {
        Err(io::Error::from_raw_os_error(result.0.cast_signed()))
    }
}

impl Key {
    /// # Safety
    /// `raw` must be an open key that nothing else closes.
    pub unsafe fn from_raw(raw: HKEY) -> Key {
        Key(raw)
    }

    pub fn raw(&self) -> HKEY {
        self.0
    }

    fn open(path: &str, access: REG_SAM_FLAGS) -> io::Result<Key> {
        let path = wide(path);
        let mut key = HKEY::default();
        // SAFETY: the path ends in a zero and both pointers are valid for the call.
        check(unsafe {
            RegOpenKeyExW(
                HKEY_LOCAL_MACHINE,
                PCWSTR(path.as_ptr()),
                None,
                access | KEY_WOW64_64KEY,
                &mut key,
            )
        })?;
        Ok(Key(key))
    }

    pub fn open_to_write(path: &str) -> io::Result<Key> {
        Key::open(path, KEY_SET_VALUE)
    }

    pub fn set_string(&self, name: &str, value: &str) -> io::Result<()> {
        let bytes: Vec<u8> = wide(value).into_iter().flat_map(u16::to_le_bytes).collect();
        let name = wide(name);
        // SAFETY: the key is open and the name ends in a zero.
        check(unsafe { RegSetValueExW(self.0, PCWSTR(name.as_ptr()), None, REG_SZ, Some(&bytes)) })
    }

    pub fn set_number(&self, name: &str, value: u32) -> io::Result<()> {
        let name = wide(name);
        // SAFETY: the key is open and the name ends in a zero.
        check(unsafe {
            RegSetValueExW(
                self.0,
                PCWSTR(name.as_ptr()),
                None,
                REG_DWORD,
                Some(&value.to_le_bytes()),
            )
        })
    }
}

pub fn exists(path: &str) -> bool {
    Key::open(path, KEY_QUERY_VALUE).is_ok()
}

/// Reads one value into `buffer`. `Ok(None)` when the key or the value is not there.
fn read(
    path: &str,
    name: &str,
    kind: REG_ROUTINE_FLAGS,
    buffer: &mut [u8],
) -> io::Result<Option<usize>> {
    let (path, name) = (wide(path), wide(name));
    let mut size = u32::try_from(buffer.len()).map_err(io::Error::other)?;
    // SAFETY: both names end in a zero, and `size` says how long the buffer is.
    let result = unsafe {
        RegGetValueW(
            HKEY_LOCAL_MACHINE,
            PCWSTR(path.as_ptr()),
            PCWSTR(name.as_ptr()),
            kind | RRF_SUBKEY_WOW6464KEY,
            None,
            Some(buffer.as_mut_ptr().cast::<c_void>()),
            Some(&mut size),
        )
    };
    if result == ERROR_FILE_NOT_FOUND {
        return Ok(None);
    }
    check(result)?;
    Ok(Some(size as usize))
}

/// Room for a full power-on list with long names.
const MAX_TEXT: usize = 32 * 1024;

/// `Ok(None)` when it is not there. Another type, an unusually long text or no access is an error.
pub fn try_read_string(path: &str, name: &str) -> io::Result<Option<String>> {
    let mut buffer = vec![0u8; MAX_TEXT];
    let Some(size) = read(path, name, RRF_RT_REG_SZ, &mut buffer)? else {
        return Ok(None);
    };
    let (pairs, _) = buffer[..size.min(MAX_TEXT)].as_chunks::<2>();
    let units: Vec<u16> = pairs
        .iter()
        .map(|pair| u16::from_le_bytes(*pair))
        .take_while(|unit| *unit != 0)
        .collect();
    String::from_utf16(&units)
        .map(Some)
        .map_err(io::Error::other)
}

pub fn read_string(path: &str, name: &str) -> Option<String> {
    try_read_string(path, name).ok().flatten()
}

/// `Ok(None)` when it is not there. Another type or no access is an error.
pub fn try_read_number(path: &str, name: &str) -> io::Result<Option<u32>> {
    let mut buffer = [0u8; 4];
    let size = read(path, name, RRF_RT_REG_DWORD, &mut buffer)?;
    Ok(size.map(|_| u32::from_le_bytes(buffer)))
}

pub fn read_number(path: &str, name: &str) -> Option<u32> {
    try_read_number(path, name).ok().flatten()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_what_windows_always_has() {
        let version = r"SOFTWARE\Microsoft\Windows NT\CurrentVersion";
        assert!(exists(version));
        assert!(read_string(version, "CurrentBuild").unwrap().len() >= 5);
        assert!(read_number(version, "CurrentMajorVersionNumber").unwrap() >= 10);
        // Wrong type, missing value, missing key.
        assert_eq!(read_number(version, "CurrentBuild__"), None);
        assert_eq!(read_string(version, "NoSuchValue"), None);
        assert_eq!(read_string(r"SOFTWARE\NoSuchKeyKynthos", "x"), None);
        assert!(matches!(try_read_string(version, "NoSuchValue"), Ok(None)));
        assert!(try_read_number(version, "CurrentBuild").is_err());
        assert!(!exists(r"SOFTWARE\NoSuchKeyKynthos"));
    }
}
