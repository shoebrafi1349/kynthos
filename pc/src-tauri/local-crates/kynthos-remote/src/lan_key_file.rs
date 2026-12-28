//! A second home for the home-network private key: a file next to the certificate that only this
//! Windows user can read (DPAPI, current-user scope). Windows Credential Manager writes can be lost
//! when Kynthos is started from a non-interactive session; this copy is not, so a restart cannot
//! leave the certificate without its key (which would force every phone to pair again).

use crate::lan_tls::KeyStore;
use std::path::PathBuf;

/// The key, DPAPI-protected, in one file (`remote\lan-key.bin`).
pub struct DpapiFileKeyStore {
    path: PathBuf,
}

impl DpapiFileKeyStore {
    pub fn new(path: PathBuf) -> Self {
        Self { path }
    }

    /// `lan-key.bin` in the same folder as the certificate.
    pub fn beside(cert_path: &std::path::Path) -> Self {
        Self::new(cert_path.with_file_name("lan-key.bin"))
    }
}

impl KeyStore for DpapiFileKeyStore {
    fn load(&self) -> Result<Option<String>, String> {
        let sealed = match std::fs::read(&self.path) {
            Ok(bytes) => bytes,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
            Err(e) => return Err(e.to_string()),
        };
        let plain = unprotect(&sealed)?;
        String::from_utf8(plain)
            .map(Some)
            .map_err(|e| e.to_string())
    }

    fn save(&self, key_hex: &str) -> Result<(), String> {
        let sealed = protect(key_hex.as_bytes())?;
        if let Some(dir) = self.path.parent() {
            std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
        }
        // Write a sibling first so a crash never leaves a half-written key.
        let tmp = self.path.with_extension("bin.new");
        std::fs::write(&tmp, &sealed).map_err(|e| e.to_string())?;
        std::fs::rename(&tmp, &self.path).map_err(|e| e.to_string())
    }
}

#[cfg(windows)]
fn protect(plain: &[u8]) -> Result<Vec<u8>, String> {
    use windows::Win32::Foundation::{HLOCAL, LocalFree};
    use windows::Win32::Security::Cryptography::{
        CRYPT_INTEGER_BLOB, CRYPTPROTECT_UI_FORBIDDEN, CryptProtectData,
    };
    let input = CRYPT_INTEGER_BLOB {
        cbData: plain.len() as u32,
        pbData: plain.as_ptr() as *mut u8,
    };
    let mut output = CRYPT_INTEGER_BLOB::default();
    // SAFETY: `input` points at `plain`, which outlives the call; `output` is filled by Windows
    // and freed with LocalFree after its bytes are copied.
    unsafe {
        CryptProtectData(
            &input,
            None,
            None,
            None,
            None,
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut output,
        )
        .map_err(|e| e.to_string())?;
        let bytes = std::slice::from_raw_parts(output.pbData, output.cbData as usize).to_vec();
        let _ = LocalFree(Some(HLOCAL(output.pbData as *mut _)));
        Ok(bytes)
    }
}

#[cfg(windows)]
fn unprotect(sealed: &[u8]) -> Result<Vec<u8>, String> {
    use windows::Win32::Foundation::{HLOCAL, LocalFree};
    use windows::Win32::Security::Cryptography::{
        CRYPT_INTEGER_BLOB, CRYPTPROTECT_UI_FORBIDDEN, CryptUnprotectData,
    };
    let input = CRYPT_INTEGER_BLOB {
        cbData: sealed.len() as u32,
        pbData: sealed.as_ptr() as *mut u8,
    };
    let mut output = CRYPT_INTEGER_BLOB::default();
    // SAFETY: as in `protect`.
    unsafe {
        CryptUnprotectData(
            &input,
            None,
            None,
            None,
            None,
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut output,
        )
        .map_err(|e| e.to_string())?;
        let bytes = std::slice::from_raw_parts(output.pbData, output.cbData as usize).to_vec();
        let _ = LocalFree(Some(HLOCAL(output.pbData as *mut _)));
        Ok(bytes)
    }
}

// Kynthos only ships on Windows; elsewhere the file is not protected, so it is not kept at all.
#[cfg(not(windows))]
fn protect(_plain: &[u8]) -> Result<Vec<u8>, String> {
    Err("no DPAPI on this system".into())
}

#[cfg(not(windows))]
fn unprotect(_sealed: &[u8]) -> Result<Vec<u8>, String> {
    Err("no DPAPI on this system".into())
}

#[cfg(all(test, windows))]
mod tests {
    use super::*;

    fn temp_file() -> PathBuf {
        std::env::temp_dir()
            .join(format!("kynthos-key-{}", rand::random::<u32>()))
            .join("lan-key.bin")
    }

    #[test]
    fn the_key_round_trips_and_is_not_stored_in_clear() {
        let path = temp_file();
        let store = DpapiFileKeyStore::new(path.clone());
        assert_eq!(store.load().unwrap(), None);
        store.save("00ff10ab").unwrap();
        assert_eq!(store.load().unwrap().as_deref(), Some("00ff10ab"));
        let raw = std::fs::read(&path).unwrap();
        assert!(!String::from_utf8_lossy(&raw).contains("00ff10ab"));
    }

    #[test]
    fn a_garbled_file_is_an_error_not_a_key() {
        let path = temp_file();
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(&path, b"not dpapi data").unwrap();
        assert!(DpapiFileKeyStore::new(path).load().is_err());
    }
}
