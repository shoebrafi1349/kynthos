//! The real steps on this PC.

use std::ffi::c_void;
use std::fs;
use std::io;
use std::os::windows::ffi::OsStrExt;
use std::path::{Path, PathBuf};

use kynthos_signin_core::config::Config;
use kynthos_signin_core::names;
use kynthos_signin_core::reg::{self, Key, check};
use kynthos_signin_core::secret::{self, Secret};
use kynthos_signin_core::sys::{Security, handle, my_token, wide};
use windows::Win32::Foundation::{
    ERROR_ALREADY_EXISTS, ERROR_FILE_NOT_FOUND, ERROR_PATH_NOT_FOUND,
};
use windows::Win32::Security::{
    DACL_SECURITY_INFORMATION, GetTokenInformation, PROTECTED_DACL_SECURITY_INFORMATION,
    SetFileSecurityW, TOKEN_ELEVATION, TokenElevation,
};
use windows::Win32::Storage::FileSystem::{
    CreateDirectoryW, MOVEFILE_DELAY_UNTIL_REBOOT, MOVEFILE_REPLACE_EXISTING,
    MOVEFILE_WRITE_THROUGH, MoveFileExW,
};
use windows::Win32::System::Com::CoTaskMemFree;
use windows::Win32::System::Registry::{
    HKEY, HKEY_LOCAL_MACHINE, KEY_ALL_ACCESS, KEY_WOW64_64KEY, REG_CREATE_KEY_DISPOSITION,
    REG_CREATED_NEW_KEY, REG_OPTION_NON_VOLATILE, RegCreateKeyExW, RegDeleteTreeW,
};
use windows::Win32::System::SystemInformation::GetSystemDirectoryW;
use windows::Win32::UI::Shell::{FOLDERID_ProgramFilesX64, KF_FLAG_DEFAULT, SHGetKnownFolderPath};
use windows::core::PCWSTR;

use crate::steps::{Machine, Step};

/// SYSTEM and administrators may do everything, normal users may only read.
const KEY_RULES: &str = "D:P(A;CI;KA;;;SY)(A;CI;KA;;;BA)(A;CI;KR;;;BU)";
const FOLDER_RULES: &str = "D:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1200a9;;;BU)";
/// The DLL is part of this program, so nothing beside it can be swapped. Empty in a debug build.
const DLL: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/kynthos_signin.dll"));

pub fn is_elevated() -> io::Result<bool> {
    let token = my_token()?;
    let mut elevation = TOKEN_ELEVATION::default();
    let mut size = 0u32;
    // SAFETY: the out buffer is a TOKEN_ELEVATION and its size is passed.
    unsafe {
        GetTokenInformation(
            handle(&token),
            TokenElevation,
            Some((&raw mut elevation).cast::<c_void>()),
            size_of::<TOKEN_ELEVATION>() as u32,
            &mut size,
        )
    }?;
    Ok(elevation.TokenIsElevated != 0)
}

/// Asks Windows, not the environment: a user can change %ProgramFiles% for their own programs.
pub fn program_folder() -> io::Result<PathBuf> {
    // SAFETY: plain values only. The text is ours to free, also on success only.
    let folder = unsafe {
        let text = SHGetKnownFolderPath(&FOLDERID_ProgramFilesX64, KF_FLAG_DEFAULT, None)?;
        let copy = text.to_string();
        CoTaskMemFree(Some(text.0.cast::<c_void>().cast_const()));
        copy.map_err(io::Error::other)?
    };
    Ok(Path::new(&folder).join("Kynthos"))
}

fn install_folder() -> io::Result<PathBuf> {
    Ok(program_folder()?.join("signin"))
}

/// A program of Windows by its full path, so that none beside us or in PATH can take its place.
pub fn system_program(name: &str) -> io::Result<PathBuf> {
    let mut buffer = [0u16; 260];
    // SAFETY: the buffer is writable and its size is known to the call.
    let length = unsafe { GetSystemDirectoryW(Some(&mut buffer)) } as usize;
    if length == 0 || length >= buffer.len() {
        return Err(io::Error::last_os_error());
    }
    let folder = String::from_utf16(&buffer[..length]).map_err(io::Error::other)?;
    Ok(Path::new(&folder).join(name))
}

fn wide_path(path: &Path) -> Vec<u16> {
    path.as_os_str().encode_wide().chain(Some(0)).collect()
}

/// Makes the folder, or puts the rules on one that is already there.
pub fn protected_folder(path: &Path, rules: &str) -> io::Result<()> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }
    let security = Security::from_sddl(rules)?;
    let name = wide_path(path);
    // SAFETY: the name ends in a zero, and the attributes and their descriptor outlive the call.
    match unsafe { CreateDirectoryW(PCWSTR(name.as_ptr()), Some(&security.attributes())) } {
        Ok(()) => Ok(()),
        Err(error) if error.code() == ERROR_ALREADY_EXISTS.to_hresult() => {
            // SAFETY: as above.
            unsafe {
                SetFileSecurityW(
                    PCWSTR(name.as_ptr()),
                    DACL_SECURITY_INFORMATION | PROTECTED_DACL_SECURITY_INFORMATION,
                    security.descriptor(),
                )
            }
            .ok()
            .map_err(io::Error::from)
        }
        Err(error) => Err(error.into()),
    }
}

/// Opens or makes a key. With rules it must be new: Windows ignores the rules for a key that is already there, so that
/// is an error here, and the caller deletes an old key first.
fn create_key(root: HKEY, path: &str, rules: Option<&str>) -> io::Result<Key> {
    let security = rules.map(Security::from_sddl).transpose()?;
    let attributes = security.as_ref().map(Security::attributes);
    let path = wide(path);
    let mut raw = HKEY::default();
    let mut found = REG_CREATE_KEY_DISPOSITION::default();
    // SAFETY: the path ends in a zero, the out pointers are valid, and the descriptor outlives the call.
    check(unsafe {
        RegCreateKeyExW(
            root,
            PCWSTR(path.as_ptr()),
            None,
            PCWSTR::null(),
            REG_OPTION_NON_VOLATILE,
            KEY_ALL_ACCESS | KEY_WOW64_64KEY,
            attributes.as_ref().map(std::ptr::from_ref),
            &mut raw,
            Some(&mut found),
        )
    })?;
    // SAFETY: the call above just opened this key, and nothing else closes it.
    let key = unsafe { Key::from_raw(raw) };
    if rules.is_some() && found != REG_CREATED_NEW_KEY {
        return Err(io::ErrorKind::AlreadyExists.into());
    }
    Ok(key)
}

/// Deletes a key and all below it. A key that is not there is fine.
fn delete_key(root: HKEY, path: &str) -> io::Result<()> {
    let path = wide(path);
    // SAFETY: the path ends in a zero. It is never empty, so the root itself is never touched.
    let result = unsafe { RegDeleteTreeW(root, PCWSTR(path.as_ptr())) };
    if result == ERROR_FILE_NOT_FOUND || result == ERROR_PATH_NOT_FOUND {
        return Ok(());
    }
    check(result)
}

fn at_restart(path: &Path) -> io::Result<()> {
    let path = wide_path(path);
    // SAFETY: the path ends in a zero. No target means "delete".
    unsafe {
        MoveFileExW(
            PCWSTR(path.as_ptr()),
            PCWSTR::null(),
            MOVEFILE_DELAY_UNTIL_REBOOT,
        )
    }?;
    Ok(())
}

/// Takes a file away. One that is still loaded is renamed now and deleted at the next restart.
/// True when a restart is needed.
pub fn delete_file(path: &Path) -> io::Result<bool> {
    match fs::remove_file(path) {
        Ok(()) => Ok(false),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(false),
        Err(first) => {
            let stamp = kynthos_signin_core::sys::now().wall;
            let aside = path.with_extension(format!("old-{stamp}"));
            fs::rename(path, &aside).map_err(|_| first)?;
            at_restart(&aside)?;
            Ok(true)
        }
    }
}

/// True when an older file is still loaded and goes away at the next restart.
pub fn put_file(folder: &Path, name: &str, bytes: &[u8]) -> io::Result<bool> {
    let (target, fresh) = (folder.join(name), folder.join(format!("{name}.new")));
    fs::write(&fresh, bytes)?;
    let restart_needed = delete_file(&target)?;
    let (from, to) = (wide_path(&fresh), wide_path(&target));
    // SAFETY: both paths end in a zero.
    unsafe {
        MoveFileExW(
            PCWSTR(from.as_ptr()),
            PCWSTR(to.as_ptr()),
            MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH,
        )
    }?;
    Ok(restart_needed)
}

/// What an installation needs to know. Not there when only removing.
pub struct Plan {
    config: Config,
    password: Secret,
    dll: &'static [u8],
}

impl Plan {
    pub fn new(config: Config, password: Secret) -> Plan {
        Plan {
            config,
            password,
            dll: DLL,
        }
    }
}

/// False in a debug build, which cannot install anything.
pub fn has_dll() -> bool {
    DLL.starts_with(b"MZ")
}

/// Puts the sign-in part of this very version in place. One from before the power-on service would refuse it.
pub fn renew_dll() -> io::Result<()> {
    let folder = install_folder()?;
    protected_folder(&folder, FOLDER_RULES)?;
    put_file(&folder, names::DLL_NAME, DLL)?;
    Key::open_to_write(names::CONFIG_KEY)?
        .set_string(names::VALUE_VERSION, env!("CARGO_PKG_VERSION"))
}

pub struct ThisPc {
    plan: Option<Plan>,
    folder: PathBuf,
    pub restart_needed: bool,
}

impl ThisPc {
    pub fn new(plan: Option<Plan>) -> io::Result<ThisPc> {
        Ok(ThisPc {
            plan,
            folder: install_folder()?,
            restart_needed: false,
        })
    }

    fn dll_path(&self) -> io::Result<String> {
        let path = self.folder.join(names::DLL_NAME);
        path.into_os_string()
            .into_string()
            .map_err(|_| io::Error::from(io::ErrorKind::InvalidData))
    }

    fn remove_files(&mut self) -> io::Result<()> {
        let entries = match fs::read_dir(&self.folder) {
            Ok(entries) => entries,
            Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(()),
            Err(error) => return Err(error),
        };
        // Only our own files, also half-written and renamed ones.
        let stem = names::DLL_NAME.trim_end_matches("dll");
        let mut later = false;
        for entry in entries {
            let entry = entry?;
            if entry.file_name().to_string_lossy().starts_with(stem) {
                later |= delete_file(&entry.path())?;
            }
        }
        if later {
            self.restart_needed = true;
            return at_restart(&self.folder);
        }
        fs::remove_dir(&self.folder)?;
        // Shared with other parts of Kynthos, so it only goes when it is empty.
        if let Some(parent) = self.folder.parent() {
            let _ = fs::remove_dir(parent);
        }
        Ok(())
    }
}

impl Machine for ThisPc {
    fn apply(&mut self, step: Step) -> io::Result<()> {
        let dll_path = self.dll_path()?;
        let plan = self
            .plan
            .as_ref()
            .ok_or_else(|| io::Error::from(io::ErrorKind::InvalidInput))?;
        match step {
            Step::WriteConfig => {
                // The power-on service stays set up when only the password is new.
                let service = reg::try_read_string(names::CONFIG_KEY, names::VALUE_SERVICE_PATH)?;
                let list = reg::try_read_string(names::CONFIG_KEY, names::VALUE_POWER_ON)?;
                // A fresh start also forgets that an old password was refused, and the open tries.
                delete_key(HKEY_LOCAL_MACHINE, names::CONFIG_KEY)?;
                let key = create_key(HKEY_LOCAL_MACHINE, names::CONFIG_KEY, Some(KEY_RULES))?;
                key.set_number(names::VALUE_PASSWORD_STORED, 0)?;
                key.set_string(names::VALUE_USER_SID, plan.config.user.as_str())?;
                key.set_string(names::VALUE_APP_PATH, plan.config.app.as_str())?;
                for (name, kept) in [
                    (names::VALUE_SERVICE_PATH, service),
                    (names::VALUE_POWER_ON, list),
                ] {
                    if let Some(kept) = kept {
                        key.set_string(name, &kept)?;
                    }
                }
                key.set_string(names::VALUE_DLL_PATH, &dll_path)?;
                key.set_string(names::VALUE_VERSION, env!("CARGO_PKG_VERSION"))?;
                create_key(HKEY_LOCAL_MACHINE, names::STATE_KEY, Some(KEY_RULES)).map(drop)
            }
            Step::CopyDll => {
                protected_folder(&self.folder, FOLDER_RULES)?;
                self.restart_needed |= put_file(&self.folder, names::DLL_NAME, plan.dll)?;
                Ok(())
            }
            Step::StorePassword => secret::store(&plan.password),
            Step::MarkReady => mark_password(1),
            Step::RegisterClass => {
                let class = create_key(HKEY_LOCAL_MACHINE, names::CLASS_KEY, None)?;
                class.set_string("", "Kynthos sign-in")?;
                let server = format!(r"{}\InprocServer32", names::CLASS_KEY);
                let server = create_key(HKEY_LOCAL_MACHINE, &server, None)?;
                server.set_string("", &dll_path)?;
                server.set_string("ThreadingModel", "Apartment")
            }
            Step::ListProvider => create_key(HKEY_LOCAL_MACHINE, names::PROVIDER_KEY, None)?
                .set_string("", "Kynthos sign-in"),
        }
    }

    fn undo(&mut self, step: Step) -> io::Result<()> {
        match step {
            Step::CopyDll => self.remove_files(),
            // An old installation may have no settings to mark. Then there is nothing to say either.
            Step::MarkReady if reg::exists(names::CONFIG_KEY) => mark_password(0),
            Step::MarkReady => Ok(()),
            Step::StorePassword => secret::delete(),
            Step::WriteConfig => delete_key(HKEY_LOCAL_MACHINE, names::CONFIG_KEY),
            Step::RegisterClass => delete_key(HKEY_LOCAL_MACHINE, names::CLASS_KEY),
            Step::ListProvider => delete_key(HKEY_LOCAL_MACHINE, names::PROVIDER_KEY),
        }
    }
}

fn mark_password(stored: u32) -> io::Result<()> {
    Key::open_to_write(names::CONFIG_KEY)?.set_number(names::VALUE_PASSWORD_STORED, stored)
}

/// Everything `status` can say. Only administrators can look at the stored password itself.
pub fn status() -> kynthos_signin_core::client::Status {
    let mut status = kynthos_signin_core::client::status();
    if is_elevated().unwrap_or(false)
        && let Ok(found) = secret::load()
    {
        let is_there = found.is_some();
        status.password_stored = is_there;
        status.partial |= status.installed != is_there;
        status.installed &= is_there;
    }
    status
}

/// Used by the tests below, and never with HKEY_LOCAL_MACHINE there.
#[cfg(test)]
mod tests {
    use super::*;
    use windows::Win32::System::Registry::{HKEY_CURRENT_USER, RRF_RT_REG_SZ, RegGetValueW};

    struct Scratch(PathBuf);

    impl Scratch {
        fn new(name: &str) -> Scratch {
            let path =
                std::env::temp_dir().join(format!("kynthos-signin-{}-{name}", std::process::id()));
            fs::create_dir_all(&path).unwrap();
            Scratch(path)
        }
    }

    impl Drop for Scratch {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn the_folder_is_the_real_program_files() {
        let folder = install_folder().unwrap();
        assert!(folder.is_absolute());
        assert!(
            folder.ends_with(r"Program Files\Kynthos\signin"),
            "{folder:?}"
        );
    }

    #[test]
    fn the_rules_are_valid() {
        assert!(Security::from_sddl(KEY_RULES).is_ok());
        assert!(Security::from_sddl(FOLDER_RULES).is_ok());
    }

    #[test]
    fn keys_come_and_go_below_the_current_user() {
        let path = format!(r"Software\KynthosSignInTest-{}", std::process::id());
        let below = format!(r"{path}\State");
        create_key(HKEY_CURRENT_USER, &path, None)
            .unwrap()
            .set_string("a", "b")
            .unwrap();
        create_key(HKEY_CURRENT_USER, &below, None).unwrap();
        let exists = |path: &str| {
            let (path, name) = (wide(path), wide("a"));
            // SAFETY: both texts end in a zero and nothing is written.
            unsafe {
                RegGetValueW(
                    HKEY_CURRENT_USER,
                    PCWSTR(path.as_ptr()),
                    PCWSTR(name.as_ptr()),
                    RRF_RT_REG_SZ,
                    None,
                    None,
                    None,
                )
            }
            .is_ok()
        };
        assert!(exists(&path));
        delete_key(HKEY_CURRENT_USER, &path).unwrap();
        assert!(!exists(&path));
        // The key itself is gone too, and deleting it again is fine.
        let raw = wide(&path);
        let mut key = HKEY::default();
        // SAFETY: the path ends in a zero and the out pointer is valid.
        let open = unsafe {
            windows::Win32::System::Registry::RegOpenKeyExW(
                HKEY_CURRENT_USER,
                PCWSTR(raw.as_ptr()),
                None,
                windows::Win32::System::Registry::KEY_READ,
                &mut key,
            )
        };
        assert_eq!(open, ERROR_FILE_NOT_FOUND);
        delete_key(HKEY_CURRENT_USER, &path).unwrap();
    }

    #[test]
    fn files_are_put_and_replaced() {
        let scratch = Scratch::new("files");
        let target = scratch.0.join("kynthos_signin.dll");
        assert!(!put_file(&scratch.0, "kynthos_signin.dll", b"MZ one").unwrap());
        assert!(!put_file(&scratch.0, "kynthos_signin.dll", b"MZ two").unwrap());
        assert_eq!(fs::read(&target).unwrap(), b"MZ two");
        assert_eq!(fs::read_dir(&scratch.0).unwrap().count(), 1);
        assert!(!delete_file(&target).unwrap());
        assert!(!delete_file(&target).unwrap());
    }

    #[test]
    fn our_files_go_and_others_stay() {
        let scratch = Scratch::new("remove");
        let folder = scratch.0.join("Kynthos").join("signin");
        fs::create_dir_all(&folder).unwrap();
        fs::write(folder.join("kynthos_signin.dll"), b"MZ").unwrap();
        fs::write(folder.join("kynthos_signin.dll.new"), b"MZ").unwrap();
        let other = scratch.0.join("Kynthos").join("fan-helper.exe");
        fs::write(&other, b"MZ").unwrap();
        let mut pc = ThisPc {
            plan: None,
            folder: folder.clone(),
            restart_needed: false,
        };
        pc.undo(Step::CopyDll).unwrap();
        assert!(!folder.exists() && other.exists() && !pc.restart_needed);
        pc.undo(Step::CopyDll).unwrap();
        assert!(pc.apply(Step::CopyDll).is_err());
    }

    #[test]
    fn a_debug_build_has_no_dll_and_a_release_build_has() {
        assert_eq!(has_dll(), !cfg!(debug_assertions));
    }

    #[test]
    fn rules_are_only_for_new_keys() {
        let path = format!(r"Software\KynthosSignInTest-{}-rules", std::process::id());
        create_key(HKEY_CURRENT_USER, &path, None).unwrap();
        let again = create_key(HKEY_CURRENT_USER, &path, Some("D:(A;;KA;;;WD)"));
        delete_key(HKEY_CURRENT_USER, &path).unwrap();
        assert_eq!(again.err().unwrap().kind(), io::ErrorKind::AlreadyExists);
        let fresh = create_key(HKEY_CURRENT_USER, &path, Some("D:(A;;KA;;;WD)"));
        delete_key(HKEY_CURRENT_USER, &path).unwrap();
        assert!(fresh.is_ok());
    }
}
