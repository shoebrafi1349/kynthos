//! Moves the data folders of an older Kynthos to the new app id.
//!
//! Each folder is renamed (one step, nothing is copied) and a directory junction
//! is left under the old name. Saved data, the streaming host's entries, hook
//! scripts and outside tools hold full paths with the old name; the junction keeps
//! every one of them working without rewriting any of them.
//!
//! Rules: the folders move together or the run stays on the old id; data is never
//! merged, overwritten or deleted; a half-done move is finished on the next start.

use std::{
    fs, io,
    path::{Path, PathBuf},
    thread,
    time::Duration,
};

/// Written into a folder before it is moved, so it is known to be the moved one.
pub const MARKER: &str = ".moved-to-new-name";

#[derive(Debug, PartialEq, Eq)]
pub enum Outcome {
    /// Use the new id: moved now, moved earlier, or there was nothing to move.
    UseNew { moved: usize },
    /// Use the old id; nothing is lost. Holds why.
    KeepOld(String),
    /// A folder is under its new name only and cannot be reached by the old one: do not start.
    Stop(String),
}

#[derive(Debug, PartialEq, Eq)]
enum State {
    /// Nothing under the old name needs doing.
    Ready,
    /// Moved, but the junction under the old name is missing.
    NeedsLink,
    Move,
    /// Both names hold data.
    Conflict,
}

/// True if there is at least one file (or anything unreadable) below `dir`.
fn holds_data(dir: &Path) -> bool {
    match fs::read_dir(dir) {
        Ok(mut entries) => entries.any(|e| match e {
            Ok(e) => match e.file_type() {
                Ok(t) if t.is_dir() => holds_data(&e.path()),
                _ => true,
            },
            Err(_) => true,
        }),
        Err(e) => e.kind() != io::ErrorKind::NotFound,
    }
}

fn state(old: &Path, new: &Path) -> io::Result<State> {
    match fs::symlink_metadata(old) {
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(if new.join(MARKER).is_file() {
            State::NeedsLink
        } else {
            State::Ready
        }),
        Err(e) => Err(e),
        Ok(_) => {
            let same =
                matches!((fs::canonicalize(old), fs::canonicalize(new)), (Ok(a), Ok(b)) if a == b);
            // With the marker in the new folder the move was done, and a real folder that
            // reappeared under the old name is left alone.
            Ok(if same || new.join(MARKER).is_file() {
                State::Ready
            } else if !holds_data(new) {
                State::Move
            } else if !holds_data(old) {
                State::Ready
            } else {
                State::Conflict
            })
        }
    }
}

/// Makes `link` a directory junction to `target` (no administrator rights needed).
#[cfg(windows)]
pub fn link_dir(target: &Path, link: &Path) -> io::Result<()> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let out = std::process::Command::new("cmd.exe")
        .raw_arg(format!(
            "/d /c mklink /J \"{}\" \"{}\"",
            link.display(),
            target.display()
        ))
        .creation_flags(CREATE_NO_WINDOW)
        .output()?;
    if out.status.success() && link.is_dir() {
        Ok(())
    } else {
        Err(io::Error::other(
            String::from_utf8_lossy(&out.stderr).trim().to_owned(),
        ))
    }
}

#[cfg(not(windows))]
pub fn link_dir(target: &Path, link: &Path) -> io::Result<()> {
    std::os::unix::fs::symlink(target, link)
}

/// Renames a folder inside the data folder, leaving a junction under its old name. If it
/// cannot be renamed, the new name becomes a junction to it instead, so the saved files are
/// found either way. An error means neither worked.
pub fn rename_folder(parent: &Path, old: &str, new: &str) -> io::Result<()> {
    let (old, new) = (parent.join(old), parent.join(new));
    let real_old = fs::symlink_metadata(&old).is_ok_and(|m| m.is_dir());
    if !real_old {
        // Interrupted between the rename and the junction.
        if new.join(MARKER).is_file() && !old.exists() {
            link_dir(&new, &old)?;
        }
        return Ok(());
    }
    if new.exists() {
        if holds_data(&new) {
            return Ok(());
        }
        remove_empty_tree(&new)?;
    }
    fs::write(old.join(MARKER), b"")?;
    if rename_with_retries(&old, &new, 4).is_err() {
        return link_dir(&old, &new);
    }
    link_dir(&new, &old)
}

/// Removes a tree that holds only empty folders.
fn remove_empty_tree(dir: &Path) -> io::Result<()> {
    for entry in fs::read_dir(dir)? {
        remove_empty_tree(&entry?.path())?;
    }
    fs::remove_dir(dir)
}

fn rename_with_retries(from: &Path, to: &Path, tries: u32) -> io::Result<()> {
    let mut left = tries;
    loop {
        match fs::rename(from, to) {
            Err(_) if left > 1 => {
                left -= 1;
                thread::sleep(Duration::from_millis(500));
            }
            result => return result,
        }
    }
}

type Link<'a> = &'a dyn Fn(&Path, &Path) -> io::Result<()>;

fn move_one(old: &Path, new: &Path, tries: u32, link: Link) -> Result<(), Outcome> {
    let what = |step: &str, e: io::Error| format!("could not {step} {}: {e}", old.display());
    if new.exists() {
        remove_empty_tree(new)
            .map_err(|e| Outcome::KeepOld(what("clear the empty new folder for", e)))?;
    }
    fs::write(old.join(MARKER), b"").map_err(|e| Outcome::KeepOld(what("write in", e)))?;
    rename_with_retries(old, new, tries).map_err(|e| Outcome::KeepOld(what("rename", e)))?;
    if let Err(e) = link(new, old) {
        let why = what("link the old name of", e);
        return match fs::rename(new, old) {
            Ok(()) => Err(Outcome::KeepOld(why)),
            Err(back) => Err(Outcome::Stop(format!(
                "{why}; moving it back failed too: {back}. The data is safe in {}",
                new.display()
            ))),
        };
    }
    Ok(())
}

/// Moves `<root>\<old_id>` to `<root>\<new_id>` for every root (roaming and local).
pub fn move_data(roots: &[PathBuf], old_id: &str, new_id: &str) -> Outcome {
    move_data_with(roots, old_id, new_id, 20, &link_dir)
}

fn move_data_with(
    roots: &[PathBuf],
    old_id: &str,
    new_id: &str,
    tries: u32,
    link: Link,
) -> Outcome {
    let pairs: Vec<_> = roots
        .iter()
        .map(|r| (r.join(old_id), r.join(new_id)))
        .collect();

    // Finish an interrupted move first, so the old name works whatever happens next.
    for (old, new) in &pairs {
        if matches!(state(old, new), Ok(State::NeedsLink))
            && let Err(e) = link(new, old)
            && let Err(back) = fs::rename(new, old)
        {
            // The data stays in the new folder; only saved full paths miss it.
            eprintln!("no link for {}: {e}; {back}", old.display());
        }
    }

    let mut to_move = Vec::new();
    for (old, new) in &pairs {
        match state(old, new) {
            Ok(State::Move) => to_move.push((old, new)),
            Ok(State::Conflict) => {
                return Outcome::KeepOld(format!(
                    "both {} and {} hold data",
                    old.display(),
                    new.display()
                ));
            }
            Ok(State::Ready | State::NeedsLink) => {}
            Err(e) => return Outcome::KeepOld(format!("could not read {}: {e}", old.display())),
        }
    }

    for (old, new) in &to_move {
        // A folder already moved stays moved: its old name is a junction to it.
        if let Err(outcome) = move_one(old, new, tries, link) {
            return outcome;
        }
    }
    Outcome::UseNew {
        moved: to_move.len(),
    }
}

#[cfg(test)]
mod tests;
