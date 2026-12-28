//! The named pipe between Kynthos and the sign-in screen. Nothing here waits without an end.

use std::io;
use std::os::windows::io::OwnedHandle;
use std::time::{Duration, Instant};

use windows::Win32::Foundation::{
    ERROR_BROKEN_PIPE, ERROR_FILE_NOT_FOUND, ERROR_IO_PENDING, ERROR_NO_DATA, ERROR_PIPE_BUSY,
    ERROR_PIPE_CONNECTED, ERROR_PIPE_NOT_CONNECTED, HANDLE, WAIT_OBJECT_0, WAIT_TIMEOUT,
};
use windows::Win32::Security::Authorization::{GetSecurityInfo, SE_KERNEL_OBJECT};
use windows::Win32::Security::{OWNER_SECURITY_INFORMATION, PSECURITY_DESCRIPTOR, PSID};
use windows::Win32::Storage::FileSystem::{
    CreateFileW, FILE_FLAG_FIRST_PIPE_INSTANCE, FILE_FLAG_OVERLAPPED, FILE_FLAGS_AND_ATTRIBUTES,
    FILE_SHARE_NONE, OPEN_EXISTING, PIPE_ACCESS_DUPLEX, ReadFile, SECURITY_IDENTIFICATION,
    SECURITY_SQOS_PRESENT, WriteFile,
};
use windows::Win32::System::IO::{CancelIoEx, GetOverlappedResult, OVERLAPPED};
use windows::Win32::System::Pipes::{
    ConnectNamedPipe, CreateNamedPipeW, DisconnectNamedPipe, GetNamedPipeClientProcessId,
    GetNamedPipeClientSessionId, PIPE_READMODE_BYTE, PIPE_REJECT_REMOTE_CLIENTS, PIPE_TYPE_BYTE,
    PIPE_WAIT,
};
use windows::Win32::System::Threading::{INFINITE, WaitForMultipleObjects};
use windows::core::PCWSTR;

use crate::config::Config;
use crate::ident::{AppPath, Sid};
use crate::names::{SERVICE_SID, SYSTEM_SID};
use crate::pass::{MAX_LINE, Refusal, Reply};
use crate::sys::{Event, Security, handle, own, process_identity, sid_text, wide};

/// Read and write, but not FILE_CREATE_PIPE_INSTANCE: the user may talk on the pipe, not serve it.
const CLIENT_ACCESS: u32 = 0x0012_019B;
const LINE_TIMEOUT: Duration = Duration::from_secs(2);
const GOODBYE_TIMEOUT: Duration = Duration::from_secs(1);
const RETRY: Duration = Duration::from_millis(200);

/// Who may open the pipe, from this PC only: SYSTEM, the set-up user, and the power-on service when it is set up.
pub fn pipe_sddl(config: &Config) -> String {
    let user = &config.user;
    let service = config
        .service
        .as_ref()
        .map(|_| format!("(A;;0x{CLIENT_ACCESS:08x};;;{SERVICE_SID})"))
        .unwrap_or_default();
    format!("O:SYG:SYD:P(A;;GA;;;SY)(A;;0x{CLIENT_ACCESS:08x};;;{user}){service}S:(ML;;NW;;;ME)")
}

/// How a wait ended when the operation itself did not finish.
enum Ended {
    Stopped,
    Poked,
    TimedOut,
    /// Waiting itself failed.
    Broken,
}

struct Waits<'a> {
    stop: Option<&'a Event>,
    poke: Option<&'a Event>,
    limit: Option<Duration>,
}

/// Runs one overlapped operation to its end and gives the number of bytes.
///
/// `start` gets the OVERLAPPED block. Whatever buffer it uses must live as long as this call. That is enough,
/// because this function never returns while Windows can still touch the block or the buffer.
fn run(
    file: &OwnedHandle,
    waits: &Waits<'_>,
    start: impl FnOnce(*mut OVERLAPPED) -> windows::core::Result<()>,
) -> io::Result<Result<u32, Ended>> {
    let done = Event::latch()?;
    let mut block = OVERLAPPED {
        hEvent: done.raw(),
        ..Default::default()
    };
    let block: *mut OVERLAPPED = &mut block;
    if let Err(error) = start(block)
        && error.code() != ERROR_IO_PENDING.to_hresult()
    {
        return Err(error.into());
    }

    // The same order as the answers below.
    let mut events: Vec<HANDLE> = vec![done.raw()];
    let mut answers = Vec::new();
    if let Some(stop) = waits.stop {
        events.push(stop.raw());
        answers.push(Ended::Stopped);
    }
    if let Some(poke) = waits.poke {
        events.push(poke.raw());
        answers.push(Ended::Poked);
    }
    let limit = waits.limit.map_or(INFINITE, |d| {
        u32::try_from(d.as_millis()).unwrap_or(INFINITE - 1)
    });
    // SAFETY: every handle in the list is borrowed from an Event that outlives the call.
    let woke = unsafe { WaitForMultipleObjects(&events, false, limit) };

    let ended = if woke == WAIT_OBJECT_0 {
        None
    } else {
        // SAFETY: cancels only this operation. If it just finished there is nothing to cancel, which is fine.
        let _ = unsafe { CancelIoEx(handle(file), Some(block)) };
        let which = woke.0.wrapping_sub(WAIT_OBJECT_0.0 + 1) as usize;
        Some(if woke == WAIT_TIMEOUT {
            Ended::TimedOut
        } else if which < answers.len() {
            answers.swap_remove(which)
        } else {
            Ended::Broken
        })
    };
    let mut bytes = 0u32;
    // SAFETY: the block belongs to this operation. Waiting here is short, because the operation is finished or was
    // cancelled, and it makes sure Windows is done with the block and the buffer.
    let result = unsafe { GetOverlappedResult(handle(file), block, &mut bytes, true) };
    match (result, ended) {
        (Ok(()), _) => Ok(Ok(bytes)),
        (Err(error), Some(Ended::Broken)) => Err(error.into()),
        (Err(_), Some(ended)) => Ok(Err(ended)),
        (Err(error), None) => Err(error.into()),
    }
}

fn finished(result: Result<u32, Ended>) -> io::Result<usize> {
    result
        .map(|bytes| bytes as usize)
        .map_err(|_| io::Error::from(io::ErrorKind::TimedOut))
}

fn read_some(
    file: &OwnedHandle,
    buffer: &mut [u8],
    stop: Option<&Event>,
    limit: Duration,
) -> io::Result<usize> {
    let waits = Waits {
        stop,
        poke: None,
        limit: Some(limit),
    };
    // SAFETY: the buffer is borrowed for this whole call, and `run` only returns once Windows is done with it.
    finished(run(file, &waits, |block| unsafe {
        ReadFile(handle(file), Some(buffer), None, Some(block))
    })?)
}

fn write_all(
    file: &OwnedHandle,
    mut bytes: &[u8],
    stop: Option<&Event>,
    limit: Duration,
) -> io::Result<()> {
    while !bytes.is_empty() {
        let waits = Waits {
            stop,
            poke: None,
            limit: Some(limit),
        };
        // SAFETY: the buffer is borrowed for this whole call, and `run` only returns once Windows is done with it.
        let sent = finished(run(file, &waits, |block| unsafe {
            WriteFile(handle(file), Some(bytes), None, Some(block))
        })?)?;
        if sent == 0 {
            return Err(io::ErrorKind::WriteZero.into());
        }
        bytes = &bytes[sent.min(bytes.len())..];
    }
    Ok(())
}

/// Reads up to and including the first line end. A longer line is an error.
fn read_line(file: &OwnedHandle, stop: Option<&Event>, limit: Duration) -> io::Result<Vec<u8>> {
    let end = Instant::now() + limit;
    let mut line = Vec::with_capacity(MAX_LINE);
    let mut part = [0u8; MAX_LINE];
    loop {
        let left = end.saturating_duration_since(Instant::now());
        let count = read_some(file, &mut part, stop, left)?;
        if count == 0 {
            return Err(io::ErrorKind::UnexpectedEof.into());
        }
        line.extend_from_slice(&part[..count]);
        if let Some(at) = line.iter().position(|b| *b == b'\n') {
            line.truncate(at + 1);
            return Ok(line);
        }
        if line.len() > MAX_LINE {
            return Err(io::ErrorKind::InvalidData.into());
        }
    }
}

/// What Windows says about the program at the other end.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Peer {
    pub user: Sid,
    pub app: Option<AppPath>,
    pub session: u32,
}

/// Services live in a Windows session of their own, away from every screen.
const SERVICE_SESSION: u32 = 0;

/// Only the installed Kynthos, run by the set-up user, on this very screen. Or the power-on service, but only while
/// `nobody_signed_in` says that no one is signed in on this screen.
pub fn check_peer(
    config: &Config,
    session: u32,
    peer: &Peer,
    nobody_signed_in: impl FnOnce() -> bool,
) -> Result<(), Refusal> {
    if peer.user.as_str() == SERVICE_SID {
        let known = config.service.as_ref();
        if !known.is_some_and(|path| peer.app.as_ref().is_some_and(|app| app.is_same(path))) {
            return Err(Refusal::WrongProgram);
        }
        if peer.session != SERVICE_SESSION || !nobody_signed_in() {
            return Err(Refusal::WrongSession);
        }
        return Ok(());
    }
    if peer.user != config.user {
        return Err(Refusal::WrongUser);
    }
    if peer.session != session {
        return Err(Refusal::WrongSession);
    }
    if !peer
        .app
        .as_ref()
        .is_some_and(|app| app.is_same(&config.app))
    {
        return Err(Refusal::WrongProgram);
    }
    Ok(())
}

/// Why [`Server::next`] came back.
#[derive(Debug, PartialEq, Eq)]
pub enum Step {
    Stopped,
    Poked,
    TimedOut,
    /// Somebody connected. True when their pass was accepted.
    Answered {
        accepted: bool,
    },
}

pub struct Server {
    pipe: OwnedHandle,
}

impl Server {
    /// Fails when the name is already taken, so nobody can sit in front of us unnoticed.
    pub fn create(name: &str, sddl: &str) -> io::Result<Server> {
        let name = wide(name);
        let security = Security::from_sddl(sddl)?;
        let attributes = security.attributes();
        // SAFETY: the name ends in a zero, and the attributes and their descriptor outlive the call.
        let raw = unsafe {
            CreateNamedPipeW(
                PCWSTR(name.as_ptr()),
                PIPE_ACCESS_DUPLEX | FILE_FLAG_FIRST_PIPE_INSTANCE | FILE_FLAG_OVERLAPPED,
                PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS,
                1,
                MAX_LINE as u32,
                MAX_LINE as u32,
                0,
                Some(&attributes),
            )
        };
        if raw.is_invalid() {
            return Err(io::Error::last_os_error());
        }
        // SAFETY: the call above just made this handle.
        let pipe = unsafe { own(raw) };
        Ok(Server { pipe })
    }

    /// Waits for one visitor, `stop`, `poke` or the time limit. `decide` gets the request line, but only from a
    /// visitor that `allow` let in.
    pub fn next(
        &self,
        stop: &Event,
        poke: &Event,
        limit: Option<Duration>,
        allow: &dyn Fn(&Peer) -> Result<(), Refusal>,
        decide: &mut dyn FnMut(&[u8]) -> Result<(), Refusal>,
    ) -> io::Result<Step> {
        let waits = Waits {
            stop: Some(stop),
            poke: Some(poke),
            limit,
        };
        let mut already = false;
        // SAFETY: the pipe is open and was made for overlapped use, and `run` keeps the block alive.
        let connected = run(&self.pipe, &waits, |block| unsafe {
            let result = ConnectNamedPipe(handle(&self.pipe), Some(block));
            already = matches!(&result, Err(e) if e.code() == ERROR_PIPE_CONNECTED.to_hresult());
            result
        });
        match connected {
            Ok(Ok(_)) => {}
            Ok(Err(Ended::Stopped)) => return Ok(Step::Stopped),
            Ok(Err(Ended::Poked)) => return Ok(Step::Poked),
            Ok(Err(Ended::TimedOut | Ended::Broken)) => return Ok(Step::TimedOut),
            Err(_) if already => {}
            Err(error) => {
                self.hang_up();
                // A visitor that left before we looked is nothing special.
                let left = error.raw_os_error() == Some(ERROR_NO_DATA.to_hresult().0);
                return if left {
                    Ok(Step::Answered { accepted: false })
                } else {
                    Err(error)
                };
            }
        }
        // Closing down: hang up without an answer. The visitor then looks for the next sign-in screen.
        let accepted = !stop.is_set() && self.talk(stop, allow, decide);
        self.hang_up();
        Ok(Step::Answered { accepted })
    }

    fn talk(
        &self,
        stop: &Event,
        allow: &dyn Fn(&Peer) -> Result<(), Refusal>,
        decide: &mut dyn FnMut(&[u8]) -> Result<(), Refusal>,
    ) -> bool {
        let result = match self.peer() {
            Err(_) => Err(Refusal::WrongProgram),
            Ok(peer) => {
                allow(&peer).and_then(|()| match read_line(&self.pipe, Some(stop), LINE_TIMEOUT) {
                    Ok(line) => decide(&line),
                    Err(_) => Err(Refusal::BadRequest),
                })
            }
        };
        if result.is_err() && stop.is_set() {
            return false;
        }
        let reply = Reply::from_result(result).encode();
        if write_all(&self.pipe, &reply, Some(stop), LINE_TIMEOUT).is_ok() {
            // Give the visitor a moment to read the answer. Hanging up first would throw it away.
            let end = Instant::now() + GOODBYE_TIMEOUT;
            let mut rest = [0u8; 64];
            loop {
                let left = end.saturating_duration_since(Instant::now());
                match read_some(&self.pipe, &mut rest, Some(stop), left) {
                    Ok(count) if count > 0 && !left.is_zero() => {}
                    _ => break,
                }
            }
        }
        result.is_ok()
    }

    fn hang_up(&self) {
        // SAFETY: the pipe is open. An error only says that nobody was connected.
        let _ = unsafe { DisconnectNamedPipe(handle(&self.pipe)) };
    }

    fn peer(&self) -> io::Result<Peer> {
        let (mut process, mut session) = (0u32, 0u32);
        // SAFETY: the pipe is open and both out pointers are valid.
        unsafe {
            GetNamedPipeClientProcessId(handle(&self.pipe), &mut process)?;
            GetNamedPipeClientSessionId(handle(&self.pipe), &mut session)?;
        }
        let (user, app) = process_identity(process)?;
        Ok(Peer { user, app, session })
    }
}

#[derive(Debug)]
pub enum CallError {
    /// No sign-in screen is listening.
    NobodyThere,
    /// Something is listening, but it is not Windows.
    Impostor,
    Io(io::Error),
}

impl From<io::Error> for CallError {
    fn from(error: io::Error) -> CallError {
        CallError::Io(error)
    }
}

/// Sends one line and reads the answer. Waits up to `patience` for the pipe to appear.
pub fn call(name: &str, line: &[u8], patience: Duration) -> Result<Reply, CallError> {
    let system = Sid::parse(SYSTEM_SID).ok_or(CallError::Impostor)?;
    call_owned_by(name, line, patience, &system)
}

/// Like [`call`], for a pipe that belongs to `owner`. Only tests use another owner than Windows.
pub fn call_owned_by(
    name: &str,
    line: &[u8],
    patience: Duration,
    owner: &Sid,
) -> Result<Reply, CallError> {
    let end = Instant::now() + patience;
    loop {
        let left = end.saturating_duration_since(Instant::now());
        match talk_once(name, line, left, owner) {
            // The sign-in screen changed over while we were talking. Sending the same pass again is safe: it can
            // only be used once.
            Err(CallError::Io(error)) if is_gone(&error) && Instant::now() < end => {
                std::thread::sleep(RETRY);
            }
            other => return other,
        }
    }
}

fn is_gone(error: &io::Error) -> bool {
    let code = error.raw_os_error();
    error.kind() == io::ErrorKind::UnexpectedEof
        || [ERROR_NO_DATA, ERROR_BROKEN_PIPE, ERROR_PIPE_NOT_CONNECTED]
            .iter()
            .any(|gone| code == Some(gone.to_hresult().0))
}

fn talk_once(name: &str, line: &[u8], patience: Duration, owner: &Sid) -> Result<Reply, CallError> {
    let pipe = connect(name, patience)?;
    if pipe_owner(&pipe)? != *owner {
        return Err(CallError::Impostor);
    }
    // A refused visitor may get the answer before the line was read, so a failed write is not the end.
    let sent = write_all(&pipe, line, None, LINE_TIMEOUT);
    let answer = match (read_line(&pipe, None, LINE_TIMEOUT * 2), sent) {
        (Ok(answer), _) => answer,
        (Err(_), Err(error)) | (Err(error), Ok(())) => return Err(error.into()),
    };
    Reply::parse(&answer).ok_or_else(|| CallError::Io(io::Error::from(io::ErrorKind::InvalidData)))
}

fn connect(name: &str, patience: Duration) -> Result<OwnedHandle, CallError> {
    let name = wide(name);
    let end = Instant::now() + patience;
    loop {
        // SECURITY_IDENTIFICATION: the other end may see who we are, but cannot act as us.
        let flags: FILE_FLAGS_AND_ATTRIBUTES =
            FILE_FLAG_OVERLAPPED | SECURITY_SQOS_PRESENT | SECURITY_IDENTIFICATION;
        // SAFETY: the name ends in a zero, and the returned handle is ours.
        let opened = unsafe {
            CreateFileW(
                PCWSTR(name.as_ptr()),
                CLIENT_ACCESS,
                FILE_SHARE_NONE,
                None,
                OPEN_EXISTING,
                flags,
                None,
            )
        };
        let error = match opened {
            // SAFETY: the call above just made this handle.
            Ok(raw) => return Ok(unsafe { own(raw) }),
            Err(error) => error,
        };
        let missing = error.code() == ERROR_FILE_NOT_FOUND.to_hresult();
        let busy = error.code() == ERROR_PIPE_BUSY.to_hresult();
        if !missing && !busy {
            return Err(CallError::Io(error.into()));
        }
        if Instant::now() >= end {
            return Err(if missing {
                CallError::NobodyThere
            } else {
                CallError::Io(error.into())
            });
        }
        std::thread::sleep(RETRY.min(end.saturating_duration_since(Instant::now())));
    }
}

/// Only SYSTEM can make a pipe that belongs to SYSTEM, so the owner proves who is listening.
fn pipe_owner(pipe: &OwnedHandle) -> io::Result<Sid> {
    let mut owner = PSID::default();
    let mut descriptor = PSECURITY_DESCRIPTOR::default();
    // SAFETY: the pipe is open and the out pointers are valid. `owner` points into `descriptor`.
    unsafe {
        GetSecurityInfo(
            handle(pipe),
            SE_KERNEL_OBJECT,
            OWNER_SECURITY_INFORMATION,
            Some(&mut owner),
            None,
            None,
            None,
            Some(&mut descriptor),
        )
    }
    .ok()?;
    let _free = crate::sys::Local(descriptor.0);
    // SAFETY: the call above gave us a valid SID, and `_free` keeps its memory until we are done.
    unsafe { sid_text(owner) }
}
