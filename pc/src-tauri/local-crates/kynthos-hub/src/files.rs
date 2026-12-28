//! Small file helpers: the same `.new`-then-rename write the PC uses, and the secrets.

use rand::Rng;
use std::path::{Path, PathBuf};

/// Writes `bytes` to `path.new` and renames it over `path`, so a crash never leaves half a file.
pub fn write_atomic(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let tmp = new_sibling(path);
    std::fs::write(&tmp, bytes)?;
    std::fs::rename(&tmp, path)
}

fn new_sibling(path: &Path) -> PathBuf {
    let mut name = path.as_os_str().to_owned();
    name.push(".new");
    PathBuf::from(name)
}

/// Like `write_atomic`, and readable by the owner only (Unix).
pub fn write_private(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    write_atomic(path, bytes)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600))?;
    }
    Ok(())
}

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// The hub admin secret: 32 random bytes as hex, made on first start and kept in the data dir.
/// Returns the secret and whether it was just made.
pub fn load_or_create_admin_secret(data: &Path) -> std::io::Result<(String, bool)> {
    let path = data.join("admin-secret");
    if let Ok(text) = std::fs::read_to_string(&path) {
        let secret = text.trim().to_string();
        if secret.len() == 64 && secret.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Ok((secret, false));
        }
    }
    let bytes: [u8; 32] = rand::rng().random();
    let secret = hex(&bytes);
    write_private(&path, secret.as_bytes())?;
    Ok((secret, true))
}

#[cfg(test)]
pub mod tests {
    use super::*;

    pub fn temp_dir(name: &str) -> PathBuf {
        let dir =
            std::env::temp_dir().join(format!("kynthos-hub-{name}-{}", rand::random::<u32>()));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn the_admin_secret_is_made_once_and_reused() {
        let dir = temp_dir("secret");
        let (first, made) = load_or_create_admin_secret(&dir).unwrap();
        assert!(made);
        assert_eq!(first.len(), 64);
        let (again, made) = load_or_create_admin_secret(&dir).unwrap();
        assert!(!made);
        assert_eq!(first, again);
    }

    #[test]
    fn an_atomic_write_leaves_no_new_file_behind() {
        let dir = temp_dir("atomic");
        let path = dir.join("x.json");
        write_atomic(&path, b"1").unwrap();
        write_atomic(&path, b"2").unwrap();
        assert_eq!(std::fs::read(&path).unwrap(), b"2");
        assert!(!new_sibling(&path).exists());
    }
}
