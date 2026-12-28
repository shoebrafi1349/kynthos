//! Pipe-name hand-off for a service started by the scheduled task.
//!
//! A scheduled task cannot take arguments, so the app writes the one-time pipe name to a small
//! file and the service reads and deletes it on start. The file is user-writable, so the service
//! trusts it for nothing except a name that matches the exact shape the app generates, and only
//! while it is fresh.

use std::io;
use std::path::{Path, PathBuf};
use std::time::Duration;

pub const HANDOFF_FILE_NAME: &str = "elevated-pipe.txt";
pub const PIPE_PREFIX: &str = r"\\.\pipe\kynthos-automation-";
/// A hand-off older than this is ignored (left over from a start that never happened).
pub const HANDOFF_MAX_AGE: Duration = Duration::from_secs(60);

const UUID_LEN: usize = 36;
/// The hand-off holds one pipe name (69 characters); anything bigger is not ours.
const HANDOFF_MAX_BYTES: u64 = 128;

pub fn handoff_path(dir: &Path) -> PathBuf {
    dir.join(HANDOFF_FILE_NAME)
}

/// True for `\\.\pipe\kynthos-automation-<uuid>` and nothing else.
pub fn is_valid_pipe_name(name: &str) -> bool {
    let Some(rest) = name.strip_prefix(PIPE_PREFIX) else {
        return false;
    };
    rest.len() == UUID_LEN && rest.chars().all(|c| c.is_ascii_hexdigit() || c == '-')
}

/// Reads a hand-off file's text: the trimmed pipe name when valid.
pub fn parse_handoff(contents: &str) -> Option<String> {
    let name = contents.trim();
    is_valid_pipe_name(name).then(|| name.to_string())
}

pub fn write_handoff(dir: &Path, pipe_name: &str) -> io::Result<()> {
    if !is_valid_pipe_name(pipe_name) {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "not a controller pipe name",
        ));
    }
    std::fs::create_dir_all(dir)?;
    std::fs::write(handoff_path(dir), pipe_name)
}

pub fn clear_handoff(dir: &Path) {
    let _ = std::fs::remove_file(handoff_path(dir));
}

/// Reads and deletes the hand-off. Returns the pipe name only when the file is fresh and valid.
/// The file is deleted whatever it held (deleting a link removes the link, not its target).
pub fn take_handoff(dir: &Path, max_age: Duration) -> Option<String> {
    let path = handoff_path(dir);
    let name = read_handoff_file(&path, max_age);
    let _ = std::fs::remove_file(&path);
    name
}

/// A hand-off is a plain file of at most [`HANDOFF_MAX_BYTES`]: never a link, never large.
fn read_handoff_file(path: &Path, max_age: Duration) -> Option<String> {
    use std::io::Read;
    let meta = std::fs::symlink_metadata(path).ok()?;
    if !meta.file_type().is_file() || meta.len() > HANDOFF_MAX_BYTES {
        return None;
    }
    let age = meta.modified().ok()?.elapsed().ok()?;
    if age > max_age {
        return None;
    }
    let mut contents = String::new();
    std::fs::File::open(path)
        .ok()?
        .take(HANDOFF_MAX_BYTES)
        .read_to_string(&mut contents)
        .ok()?;
    parse_handoff(&contents)
}

#[cfg(test)]
mod tests {
    use super::*;

    const GOOD: &str = r"\\.\pipe\kynthos-automation-0b1c2d3e-4f50-4a6b-8c7d-9e0f1a2b3c4d";

    fn scratch(tag: &str) -> PathBuf {
        let dir =
            std::env::temp_dir().join(format!("kynthos-handoff-{tag}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn accepts_the_generated_shape() {
        assert!(is_valid_pipe_name(GOOD));
    }

    #[test]
    fn rejects_other_names() {
        assert!(!is_valid_pipe_name(r"\\.\pipe\KynthosService"));
        assert!(!is_valid_pipe_name(r"\\.\pipe\kynthos-automation-"));
        assert!(!is_valid_pipe_name(&format!(r"{GOOD}\..\x")));
        assert!(!is_valid_pipe_name(&format!(r"\\evil\pipe\{}", &GOOD[9..])));
        assert!(!is_valid_pipe_name(
            r"\\.\pipe\kynthos-automation-zzzzzzzz-zzzz-zzzz-zzzz-zzzzzzzzzzzz"
        ));
    }

    #[test]
    fn parse_trims_and_validates() {
        assert_eq!(parse_handoff(&format!("{GOOD}\r\n")).as_deref(), Some(GOOD));
        assert_eq!(parse_handoff("calc.exe"), None);
        assert_eq!(parse_handoff(""), None);
    }

    #[test]
    fn take_reads_then_deletes() {
        let dir = scratch("take");
        write_handoff(&dir, GOOD).unwrap();
        assert_eq!(take_handoff(&dir, HANDOFF_MAX_AGE).as_deref(), Some(GOOD));
        assert!(!handoff_path(&dir).exists());
        assert_eq!(take_handoff(&dir, HANDOFF_MAX_AGE), None);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn take_deletes_but_ignores_a_stale_or_bad_file() {
        let dir = scratch("stale");
        write_handoff(&dir, GOOD).unwrap();
        assert_eq!(take_handoff(&dir, Duration::ZERO), None);
        assert!(!handoff_path(&dir).exists());

        std::fs::write(handoff_path(&dir), r"C:\Windows\notepad.exe").unwrap();
        assert_eq!(take_handoff(&dir, HANDOFF_MAX_AGE), None);
        assert!(!handoff_path(&dir).exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn take_ignores_and_deletes_an_oversized_file() {
        let dir = scratch("big");
        // A valid name followed by padding: right start, too large.
        let padded = format!("{GOOD}{}", " ".repeat(200));
        std::fs::write(handoff_path(&dir), padded).unwrap();
        assert_eq!(take_handoff(&dir, HANDOFF_MAX_AGE), None);
        assert!(!handoff_path(&dir).exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[cfg(windows)]
    #[test]
    fn take_refuses_a_link_and_leaves_its_target() {
        let dir = scratch("link");
        let target = dir.join("target.txt");
        std::fs::write(&target, GOOD).unwrap();
        let link = handoff_path(&dir);
        // Symlinks need a privilege on Windows; a hard-to-make link is skipped, not faked.
        if std::os::windows::fs::symlink_file(&target, &link).is_ok() {
            assert_eq!(take_handoff(&dir, HANDOFF_MAX_AGE), None);
            assert!(!link.exists());
            assert!(target.exists());
        }
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn take_refuses_a_directory() {
        let dir = scratch("dir");
        std::fs::create_dir_all(handoff_path(&dir)).unwrap();
        assert_eq!(take_handoff(&dir, HANDOFF_MAX_AGE), None);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn write_refuses_a_bad_name() {
        let dir = scratch("bad");
        assert!(write_handoff(&dir, "x").is_err());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
