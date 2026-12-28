//! Small Windows helpers: text, handles, events, accounts, processes, clocks.

use std::ffi::c_void;
use std::io;
use std::os::windows::io::{AsRawHandle, FromRawHandle, OwnedHandle};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use windows::Win32::Foundation::{HANDLE, HLOCAL, LocalFree, WAIT_OBJECT_0};
use windows::Win32::Security::Authorization::{
    ConvertSidToStringSidW, ConvertStringSecurityDescriptorToSecurityDescriptorW,
    ConvertStringSidToSidW, SDDL_REVISION_1,
};
use windows::Win32::Security::{
    GetTokenInformation, LookupAccountSidW, PSECURITY_DESCRIPTOR, PSID, SECURITY_ATTRIBUTES,
    SID_NAME_USE, SidTypeUser, TOKEN_QUERY, TOKEN_USER, TokenUser,
};
use windows::Win32::System::RemoteDesktop::{
    ProcessIdToSessionId, WTSFreeMemory, WTSGetActiveConsoleSessionId, WTSQuerySessionInformationW,
    WTSUserName,
};
use windows::Win32::System::SystemInformation::GetTickCount64;
use windows::Win32::System::Threading::{
    CreateEventW, GetCurrentProcess, GetCurrentProcessId, OpenProcess, OpenProcessToken,
    PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION, QueryFullProcessImageNameW, SetEvent,
    WaitForSingleObject,
};
use windows::Win32::System::WindowsProgramming::GetComputerNameW;
use windows::core::{PCWSTR, PWSTR};

use crate::gate::Now;
use crate::ident::{AppPath, Sid};

/// UTF-16 text with the zero at the end that Windows wants.
pub fn wide(text: &str) -> Vec<u16> {
    text.encode_utf16().chain(Some(0)).collect()
}

pub fn handle(owned: &impl AsRawHandle) -> HANDLE {
    HANDLE(owned.as_raw_handle())
}

/// # Safety
/// `raw` must be an open handle that nothing else closes.
pub unsafe fn own(raw: HANDLE) -> OwnedHandle {
    // SAFETY: the caller promises that the handle is open and ours.
    unsafe { OwnedHandle::from_raw_handle(raw.0) }
}

/// An event that stays set until it is reset, or resets itself, depending on how it was made.
pub struct Event(OwnedHandle);

impl Event {
    fn new(manual_reset: bool) -> io::Result<Event> {
        // SAFETY: no name and no attributes, the returned handle is ours.
        let raw = unsafe { CreateEventW(None, manual_reset, false, PCWSTR::null()) }?;
        // SAFETY: the call above just made this handle.
        Ok(Event(unsafe { own(raw) }))
    }

    /// Stays set once signalled.
    pub fn latch() -> io::Result<Event> {
        Event::new(true)
    }

    /// Wakes one waiter, then resets itself.
    pub fn pulse() -> io::Result<Event> {
        Event::new(false)
    }

    pub fn signal(&self) {
        // SAFETY: the event is open as long as `self` lives. Setting it cannot fail for an open event.
        let _ = unsafe { SetEvent(handle(&self.0)) };
    }

    /// True when it was signalled in time.
    pub fn wait(&self, limit: Duration) -> bool {
        let limit = u32::try_from(limit.as_millis()).unwrap_or(u32::MAX - 1);
        // SAFETY: the event is open as long as `self` lives.
        unsafe { WaitForSingleObject(self.raw(), limit) == WAIT_OBJECT_0 }
    }

    /// For a latch: is it signalled already?
    pub fn is_set(&self) -> bool {
        self.wait(Duration::ZERO)
    }

    pub fn raw(&self) -> HANDLE {
        handle(&self.0)
    }
}

pub fn now() -> Now {
    let wall = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .ok()
        .and_then(|d| u64::try_from(d.as_millis()).ok())
        // A clock before 1970 makes every pass look too long, so it is refused.
        .unwrap_or(0);
    // SAFETY: takes nothing and cannot fail.
    let tick = unsafe { GetTickCount64() };
    Now { wall, tick }
}

/// Memory Windows gave us with LocalAlloc.
pub(crate) struct Local(pub(crate) *mut c_void);

impl Drop for Local {
    fn drop(&mut self) {
        // SAFETY: the pointer came from a Windows call that says to free it with LocalFree, once.
        unsafe { LocalFree(Some(HLOCAL(self.0))) };
    }
}

/// A security descriptor made from its text form.
pub struct Security {
    descriptor: Local,
}

impl Security {
    pub fn from_sddl(sddl: &str) -> io::Result<Security> {
        let sddl = wide(sddl);
        let mut descriptor = PSECURITY_DESCRIPTOR::default();
        // SAFETY: the text ends in a zero and the out pointer is valid.
        unsafe {
            ConvertStringSecurityDescriptorToSecurityDescriptorW(
                PCWSTR(sddl.as_ptr()),
                SDDL_REVISION_1,
                &mut descriptor,
                None,
            )
        }?;
        Ok(Security {
            descriptor: Local(descriptor.0),
        })
    }

    pub fn descriptor(&self) -> PSECURITY_DESCRIPTOR {
        PSECURITY_DESCRIPTOR(self.descriptor.0)
    }

    /// Only valid while `self` lives.
    pub fn attributes(&self) -> SECURITY_ATTRIBUTES {
        SECURITY_ATTRIBUTES {
            nLength: size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: self.descriptor.0,
            bInheritHandle: false.into(),
        }
    }
}

/// # Safety
/// `sid` must point to a valid SID.
pub unsafe fn sid_text(sid: PSID) -> io::Result<Sid> {
    let mut text = PWSTR::null();
    // SAFETY: the caller promises a valid SID, and the out pointer is valid.
    unsafe { ConvertSidToStringSidW(sid, &mut text) }?;
    let _free = Local(text.0.cast());
    // SAFETY: the call above gave us text that ends in a zero.
    let text = unsafe { text.to_string() }.map_err(io::Error::other)?;
    Sid::parse(&text).ok_or_else(|| io::Error::other("unexpected SID"))
}

/// The account a token belongs to.
pub fn token_user(token: &OwnedHandle) -> io::Result<Sid> {
    // TOKEN_USER with the largest possible SID behind it is below 100 bytes. u64 keeps it aligned.
    let mut buffer = [0u64; 32];
    let mut size = 0u32;
    // SAFETY: the buffer is writable and its real size is passed.
    unsafe {
        GetTokenInformation(
            handle(token),
            TokenUser,
            Some(buffer.as_mut_ptr().cast()),
            size_of_val(&buffer) as u32,
            &mut size,
        )
    }?;
    // SAFETY: the call filled in a TOKEN_USER, the buffer is aligned for it, and its SID points into the buffer.
    unsafe { sid_text((*buffer.as_ptr().cast::<TOKEN_USER>()).User.Sid) }
}

fn process_token(process: HANDLE) -> io::Result<OwnedHandle> {
    let mut token = HANDLE::default();
    // SAFETY: the process handle is open and the out pointer is valid.
    unsafe { OpenProcessToken(process, TOKEN_QUERY, &mut token) }?;
    // SAFETY: the call above just made this handle.
    Ok(unsafe { own(token) })
}

/// The token of this very program.
pub fn my_token() -> io::Result<OwnedHandle> {
    // SAFETY: the pseudo handle of our own process is always valid.
    process_token(unsafe { GetCurrentProcess() })
}

pub fn my_session() -> io::Result<u32> {
    let mut session = 0u32;
    // SAFETY: the out pointer is valid.
    unsafe { ProcessIdToSessionId(GetCurrentProcessId(), &mut session) }?;
    Ok(session)
}

/// The session on the PC's own screen and keyboard. `None` for the moment in which there is none.
pub fn console_session() -> Option<u32> {
    // SAFETY: takes nothing and only gives a number.
    let session = unsafe { WTSGetActiveConsoleSessionId() };
    (session != u32::MAX).then_some(session)
}

/// How long this PC has been on.
pub fn time_since_start() -> Duration {
    // SAFETY: takes nothing and only gives a number.
    Duration::from_millis(unsafe { GetTickCount64() })
}

/// True only when Windows clearly says that no account is signed in on this session.
pub fn nobody_signed_in(session: u32) -> bool {
    somebody_signed_in(session) == Some(false)
}

/// Whether an account is signed in on this session, locked ones included. `None` when Windows does not say. The sign-in
/// screen cannot be asked for this: Windows also calls a plain lock screen "logon".
pub fn somebody_signed_in(session: u32) -> Option<bool> {
    let mut text = PWSTR::null();
    let mut bytes = 0u32;
    // SAFETY: both out pointers are valid, and the text is freed below, once.
    let asked =
        unsafe { WTSQuerySessionInformationW(None, session, WTSUserName, &mut text, &mut bytes) };
    if asked.is_err() || text.is_null() {
        return None;
    }
    // SAFETY: on success the text is there and ends in a zero.
    let empty = unsafe { *text.0 } == 0;
    // SAFETY: the text came from the call above and is not used again.
    unsafe { WTSFreeMemory(text.0.cast()) };
    Some(!empty)
}

/// Who runs a process, and which program it is.
pub fn process_identity(process_id: u32) -> io::Result<(Sid, Option<AppPath>)> {
    // SAFETY: plain values only, the returned handle is ours.
    let raw = unsafe { OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, process_id) }?;
    // SAFETY: the call above just made this handle.
    let process = unsafe { own(raw) };
    let user = token_user(&process_token(handle(&process))?)?;

    let mut path = vec![0u16; 32_768];
    let mut length = path.len() as u32;
    // SAFETY: the buffer is writable and `length` is its size.
    unsafe {
        QueryFullProcessImageNameW(
            handle(&process),
            PROCESS_NAME_WIN32,
            PWSTR(path.as_mut_ptr()),
            &mut length,
        )
    }?;
    let path = String::from_utf16(&path[..length as usize]).ok();
    Ok((user, path.and_then(|p| AppPath::parse(&p))))
}

/// Name and home of an account, for example `MY-PC` and `Sam`.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Account {
    pub domain: String,
    pub name: String,
    pub is_user: bool,
}

pub fn lookup_account(sid: &Sid) -> io::Result<Account> {
    let text = wide(sid.as_str());
    let mut raw = PSID::default();
    // SAFETY: the text ends in a zero and the out pointer is valid.
    unsafe { ConvertStringSidToSidW(PCWSTR(text.as_ptr()), &mut raw) }?;
    let _free = Local(raw.0);
    let (mut name, mut domain) = ([0u16; 512], [0u16; 512]);
    let (mut name_len, mut domain_len) = (name.len() as u32, domain.len() as u32);
    let mut kind = SID_NAME_USE::default();
    // SAFETY: the SID is valid, both buffers are writable and their sizes are passed.
    unsafe {
        LookupAccountSidW(
            PCWSTR::null(),
            raw,
            Some(PWSTR(name.as_mut_ptr())),
            &mut name_len,
            Some(PWSTR(domain.as_mut_ptr())),
            &mut domain_len,
            &mut kind,
        )
    }?;
    Ok(Account {
        domain: String::from_utf16(&domain[..domain_len as usize]).map_err(io::Error::other)?,
        name: String::from_utf16(&name[..name_len as usize]).map_err(io::Error::other)?,
        is_user: kind == SidTypeUser,
    })
}

pub fn computer_name() -> io::Result<String> {
    let mut name = [0u16; 256];
    let mut length = name.len() as u32;
    // SAFETY: the buffer is writable and `length` is its size.
    unsafe { GetComputerNameW(Some(PWSTR(name.as_mut_ptr())), &mut length) }?;
    String::from_utf16(&name[..length as usize]).map_err(io::Error::other)
}

/// True when the account lives on this PC and not on a company network.
pub fn is_on_this_pc(account: &Account, computer: &str) -> bool {
    account.is_user && !account.name.is_empty() && account.domain.eq_ignore_ascii_case(computer)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn this_process_is_recognised() {
        let (user, app) = process_identity(std::process::id()).unwrap();
        assert_eq!(user, token_user(&my_token().unwrap()).unwrap());
        let me = std::env::current_exe().unwrap();
        assert!(
            app.unwrap()
                .is_same(&AppPath::parse(me.to_str().unwrap()).unwrap())
        );
    }

    #[test]
    fn accounts_have_names() {
        let system = lookup_account(&Sid::parse("S-1-5-18").unwrap()).unwrap();
        assert!(!is_on_this_pc(&system, &computer_name().unwrap()));
        assert!(lookup_account(&Sid::parse("S-1-5-21-1-2-3-1001").unwrap()).is_err());
    }

    #[test]
    fn only_users_of_this_pc_count() {
        let account = |domain: &str, name: &str, is_user| Account {
            domain: domain.into(),
            name: name.into(),
            is_user,
        };
        assert!(is_on_this_pc(&account("my-pc", "Sam", true), "MY-PC"));
        assert!(!is_on_this_pc(&account("WORK", "Sam", true), "MY-PC"));
        assert!(!is_on_this_pc(&account("MY-PC", "Users", false), "MY-PC"));
        assert!(!is_on_this_pc(&account("MY-PC", "", true), "MY-PC"));
    }

    #[test]
    fn nonsense_security_text_is_an_error() {
        assert!(Security::from_sddl("D:P(A;;GA;;;SY)").is_ok());
        assert!(Security::from_sddl("hello").is_err());
    }
}
