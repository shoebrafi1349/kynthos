//! Is Kynthos installed somewhere only trusted accounts can change?
//!
//! The sign-in screen only takes a pass from the set-up `Kynthos.exe`. That means little when any program can replace
//! that file. So the file, its folder and every folder above are checked. Nothing here changes a permission.

use std::fmt;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use windows::Win32::Security::Authorization::{GetNamedSecurityInfoW, SE_FILE_OBJECT};
use windows::Win32::Security::{
    ACCESS_ALLOWED_ACE, ACE_HEADER, ACL, DACL_SECURITY_INFORMATION, GetAce,
    OWNER_SECURITY_INFORMATION, PSECURITY_DESCRIPTOR, PSID,
};
use windows::core::PCWSTR;

use crate::ident::{AppPath, Sid};
use crate::sys::{Local, sid_text, wide};

/// SYSTEM, Administrators and TrustedInstaller.
const TRUSTED: [&str; 3] = [
    crate::names::SYSTEM_SID,
    "S-1-5-32-544",
    "S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464",
];
/// Stand for "whoever owns the new file" and "whoever owns this". The owner is checked on its own.
const CREATOR_OWNER: &str = "S-1-3-0";
const OWNER_RIGHTS: &str = "S-1-3-4";

const DELETE_CHILD: u32 = 0x40;
const DELETE: u32 = 0x0001_0000;
const WRITE_DAC: u32 = 0x0004_0000;
const WRITE_OWNER: u32 = 0x0008_0000;
const GENERIC_ALL: u32 = 0x1000_0000;
const GENERIC_WRITE: u32 = 0x4000_0000;
/// Write or add, append or add a folder, extended attributes, attributes (a link can be made with those).
const WRITE: u32 = 0x2 | 0x4 | 0x10 | 0x100;

/// Enough to swap a whole folder for another one.
const REPLACE: u32 = DELETE_CHILD | DELETE | WRITE_DAC | WRITE_OWNER | GENERIC_ALL;
const CHANGE: u32 = REPLACE | WRITE | GENERIC_WRITE;

const INHERIT_ONLY: u8 = 0x8;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Place {
    Program,
    Folder,
    /// A folder above. New things may be added there, but nothing on our way may be replaced.
    Above,
}

/// One entry of a permission list that may give rights.
#[derive(Clone, Debug)]
struct Entry {
    inherit_only: bool,
    rights: u32,
    /// `None` when the account has an unusual form. Never trusted.
    who: Option<Sid>,
}

#[derive(Clone, Debug)]
struct Access {
    owner: Option<Sid>,
    /// `None` means no list at all: everybody may do everything.
    entries: Option<Vec<Entry>>,
}

/// Entries that forbid something are not looked at, so the answer can only be too strict.
fn is_safe(place: Place, access: &Access, user: &Sid) -> bool {
    let trusted = |who: &Sid| who == user || TRUSTED.contains(&who.as_str());
    let Some(entries) = &access.entries else {
        return false;
    };
    if !access.owner.as_ref().is_some_and(trusted) {
        return false;
    }
    let dangerous = if place == Place::Above {
        REPLACE
    } else {
        CHANGE
    };
    entries.iter().all(|entry| {
        // Such an entry only counts for things inside. In the folder of Kynthos those matter, higher up they do not.
        if entry.inherit_only && place != Place::Folder {
            return true;
        }
        entry.rights & dangerous == 0
            || entry.who.as_ref().is_some_and(|who| {
                trusted(who)
                    || who.as_str() == OWNER_RIGHTS
                    || (entry.inherit_only && who.as_str() == CREATOR_OWNER)
            })
    })
}

#[derive(Debug)]
pub enum AppFolderError {
    /// The program is not there, or not on a local drive.
    NotFound,
    /// Others can change this file or folder.
    OpenToOthers(PathBuf),
    /// Windows did not let us look.
    Unreadable(PathBuf, io::Error),
}

impl fmt::Display for AppFolderError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            AppFolderError::NotFound => f.write_str("Kynthos was not found on a drive of this PC."),
            AppFolderError::OpenToOthers(path) => write!(
                f,
                "{} is open to others: other accounts or programs on this PC can change it. \
                 Install Kynthos somewhere only you can change it, for example in Program Files, and try again.",
                path.display()
            ),
            AppFolderError::Unreadable(path, error) => {
                write!(
                    f,
                    "Windows did not say who can change {} ({error}).",
                    path.display()
                )
            }
        }
    }
}

impl std::error::Error for AppFolderError {}

/// Checks from the drive down to the program, and gives the real path, with every link resolved.
pub fn check(app: &Path, user: &Sid) -> Result<AppPath, AppFolderError> {
    let app = real_path(app)?;
    // From the program up: the program, its folder, and all above.
    let steps: Vec<(Place, PathBuf)> = Path::new(app.as_str())
        .ancestors()
        .enumerate()
        .map(|(depth, path)| {
            let place = match depth {
                0 => Place::Program,
                1 => Place::Folder,
                _ => Place::Above,
            };
            (place, path.to_path_buf())
        })
        .collect();
    // The highest open folder is the one worth naming, so start there.
    for (place, path) in steps.into_iter().rev() {
        match read_access(&path) {
            Ok(access) if is_safe(place, &access, user) => {}
            Ok(_) => return Err(AppFolderError::OpenToOthers(path)),
            Err(error) => return Err(AppFolderError::Unreadable(path, error)),
        }
    }
    // Nobody may have turned a folder into a link while we looked.
    if real_path(Path::new(app.as_str()))? != app {
        return Err(AppFolderError::NotFound);
    }
    Ok(app)
}

fn real_path(app: &Path) -> Result<AppPath, AppFolderError> {
    let real = fs::canonicalize(app).map_err(|_| AppFolderError::NotFound)?;
    if !real.is_file() {
        return Err(AppFolderError::NotFound);
    }
    real.to_str()
        .and_then(AppPath::parse)
        .ok_or(AppFolderError::NotFound)
}

fn read_access(path: &Path) -> io::Result<Access> {
    let name = wide(path.to_str().ok_or(io::ErrorKind::InvalidInput)?);
    let mut owner = PSID::default();
    let mut list: *mut ACL = std::ptr::null_mut();
    let mut descriptor = PSECURITY_DESCRIPTOR::default();
    // SAFETY: the name ends in a zero and the out pointers are valid. `owner` and `list` point into `descriptor`.
    unsafe {
        GetNamedSecurityInfoW(
            PCWSTR(name.as_ptr()),
            SE_FILE_OBJECT,
            OWNER_SECURITY_INFORMATION | DACL_SECURITY_INFORMATION,
            Some(&mut owner),
            None,
            Some(&mut list),
            None,
            &mut descriptor,
        )
    }
    .ok()?;
    let _free = Local(descriptor.0);
    // SAFETY: Windows filled both in, and `_free` keeps their memory until the end of this function.
    unsafe {
        Ok(Access {
            owner: (!owner.is_invalid())
                .then(|| sid_text(owner).ok())
                .flatten(),
            entries: if list.is_null() {
                None
            } else {
                Some(read_entries(list)?)
            },
        })
    }
}

/// # Safety
/// `list` must point to a valid permission list.
unsafe fn read_entries(list: *const ACL) -> io::Result<Vec<Entry>> {
    const ALLOW: u8 = 0;
    const ALLOW_CALLBACK: u8 = 9;
    const DENY: [u8; 4] = [1, 6, 10, 12];
    let mut entries = Vec::new();
    // SAFETY: the caller promises a valid list.
    let count = unsafe { (*list).AceCount };
    for index in 0..u32::from(count) {
        let mut raw = std::ptr::null_mut();
        // SAFETY: the list is valid, `index` is below its count, and the out pointer is valid.
        unsafe { GetAce(list, index, &mut raw) }?;
        // SAFETY: every entry starts with this header.
        let header = unsafe { *raw.cast::<ACE_HEADER>() };
        if DENY.contains(&header.AceType) {
            continue;
        }
        let (rights, who) = if matches!(header.AceType, ALLOW | ALLOW_CALLBACK) {
            let entry = raw.cast::<ACCESS_ALLOWED_ACE>();
            // SAFETY: both kinds are laid out like ACCESS_ALLOWED_ACE, with a valid SID that begins at SidStart.
            unsafe {
                let sid = PSID((&raw mut (*entry).SidStart).cast());
                ((*entry).Mask, sid_text(sid).ok())
            }
        } else {
            // A kind that files do not normally have: assume the worst.
            (u32::MAX, None)
        };
        entries.push(Entry {
            inherit_only: header.AceFlags & INHERIT_ONLY != 0,
            rights,
            who,
        });
    }
    Ok(entries)
}

#[cfg(test)]
mod tests {
    use super::*;

    const ME: &str = "S-1-5-21-1-2-3-1001";
    const EVERY_USER: &str = "S-1-5-11";
    const MODIFY: u32 = 0x0013_01BF;
    const FULL: u32 = 0x001F_01FF;
    const READ: u32 = 0x0012_00A9;

    fn sid(text: &str) -> Sid {
        Sid::parse(text).unwrap()
    }

    fn entry(who: &str, rights: u32) -> Entry {
        Entry {
            inherit_only: false,
            rights,
            who: Sid::parse(who),
        }
    }

    fn inside(who: &str, rights: u32) -> Entry {
        Entry {
            inherit_only: true,
            ..entry(who, rights)
        }
    }

    fn safe(place: Place, owner: &str, entries: Vec<Entry>) -> bool {
        let access = Access {
            owner: Sid::parse(owner),
            entries: Some(entries),
        };
        is_safe(place, &access, &sid(ME))
    }

    const EVERYWHERE: [Place; 3] = [Place::Program, Place::Folder, Place::Above];

    #[test]
    fn trusted_accounts_may_do_everything() {
        for place in EVERYWHERE {
            for owner in TRUSTED.into_iter().chain([ME]) {
                let entries = TRUSTED.into_iter().chain([ME]).map(|who| entry(who, FULL));
                let mut entries: Vec<Entry> = entries.collect();
                entries.push(entry("S-1-5-32-545", READ));
                entries.push(inside(CREATOR_OWNER, GENERIC_ALL));
                assert!(safe(place, owner, entries), "{place:?} {owner}");
            }
        }
    }

    #[test]
    fn others_may_not_own_or_change_anything_on_the_way() {
        for place in EVERYWHERE {
            assert!(!safe(place, "S-1-5-21-1-2-3-1002", vec![]));
            assert!(!safe(place, "not a sid", vec![]));
            assert!(!safe(place, ME, vec![entry(EVERY_USER, MODIFY)]));
            assert!(!safe(place, ME, vec![entry("odd", MODIFY)]));
            assert!(!safe(place, ME, vec![entry(CREATOR_OWNER, FULL)]));
            for right in [DELETE, WRITE_DAC, WRITE_OWNER, DELETE_CHILD, GENERIC_ALL] {
                assert!(
                    !safe(place, ME, vec![entry(EVERY_USER, right)]),
                    "{right:x}"
                );
            }
        }
    }

    #[test]
    fn no_list_at_all_is_unsafe_and_an_empty_one_is_safe() {
        for place in EVERYWHERE {
            let access = Access {
                owner: Some(sid(ME)),
                entries: None,
            };
            assert!(!is_safe(place, &access, &sid(ME)));
            assert!(safe(place, ME, vec![]));
        }
    }

    #[test]
    fn a_normal_drive_passes_but_not_as_the_folder_of_kynthos() {
        // What C:\ looks like: every user may add folders, and may change what is inside.
        let drive = || {
            vec![
                entry("S-1-5-32-544", FULL),
                entry(EVERY_USER, 0x4),
                inside(EVERY_USER, MODIFY),
            ]
        };
        assert!(safe(Place::Above, TRUSTED[2], drive()));
        assert!(!safe(Place::Folder, TRUSTED[2], drive()));
        assert!(!safe(
            Place::Folder,
            TRUSTED[2],
            vec![inside(EVERY_USER, MODIFY)]
        ));
        assert!(!safe(
            Place::Folder,
            TRUSTED[2],
            vec![entry(EVERY_USER, 0x4)]
        ));
        assert!(!safe(
            Place::Program,
            TRUSTED[2],
            vec![entry(EVERY_USER, 0x2)]
        ));
    }

    #[test]
    fn the_windows_folder_passes_on_a_real_pc() {
        let app = Path::new(r"C:\Windows\System32\notepad.exe");
        let real = check(app, &sid(ME)).unwrap();
        assert!(real.is_same(&AppPath::parse(app.to_str().unwrap()).unwrap()));
    }

    #[test]
    fn a_missing_program_or_a_folder_is_not_found() {
        for path in [
            r"C:\no such folder\Kynthos.exe",
            r"C:\Windows",
            "Kynthos.exe",
        ] {
            let result = check(Path::new(path), &sid(ME));
            assert!(matches!(result, Err(AppFolderError::NotFound)), "{path}");
        }
    }

    #[test]
    fn the_message_names_the_folder() {
        let text = AppFolderError::OpenToOthers(r"C:\Software".into()).to_string();
        assert!(text.starts_with(r"C:\Software is open to others"), "{text}");
        assert!(text.contains("Program Files"));
    }

    /// Depends on the PC: `cargo test -- --ignored`.
    #[test]
    #[ignore = "true only on the test PC as of 2026-12-22"]
    fn todays_kynthos_folder_is_open() {
        let error = check(Path::new(r"C:\Software\Kynthos\Kynthos.exe"), &sid(ME)).unwrap_err();
        assert!(matches!(error, AppFolderError::OpenToOthers(p) if p == Path::new(r"C:\Software")));
    }
}
