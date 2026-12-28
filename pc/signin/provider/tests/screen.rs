//! The whole DLL against a pretend sign-in screen and a pretend PC, inside this process.
//! Nothing is installed, no real password is read, and nothing is sent to Windows sign-in.

#![allow(clippy::unwrap_used)]

use std::ffi::c_void;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use std::{io, thread};

use kynthos_signin::host::Host;
use kynthos_signin::provider::Provider;
use kynthos_signin::{DllCanUnloadNow, DllGetClassObject};
use kynthos_signin_core::attempts::Attempts;
use kynthos_signin_core::config::Config;
use kynthos_signin_core::gate::{Gate, Now};
use kynthos_signin_core::ident::{AppPath, Sid};
use kynthos_signin_core::names::CLSID;
use kynthos_signin_core::outcome::Outcome;
use kynthos_signin_core::pass::{self, Pass, Refusal};
use kynthos_signin_core::pipe::{CallError, call_owned_by};
use kynthos_signin_core::secret::Secret;
use kynthos_signin_core::sys::{self, Account};
use windows::Win32::Foundation::{
    CLASS_E_CLASSNOTAVAILABLE, E_NOTIMPL, NTSTATUS, PROPERTYKEY, S_FALSE, STATUS_SUCCESS,
};
use windows::Win32::System::Com::StructuredStorage::PROPVARIANT;
use windows::Win32::System::Com::{
    COINIT, COINIT_APARTMENTTHREADED, COINIT_MULTITHREADED, COWAIT_DISPATCH_CALLS, CoInitializeEx,
    CoTaskMemAlloc, CoTaskMemFree, CoUninitialize, CoWaitForMultipleHandles, IClassFactory,
};
use windows::Win32::System::Threading::GetCurrentThreadId;
use windows::Win32::UI::Shell::*;
use windows::core::{BOOL, Error, GUID, HRESULT, Interface, PWSTR, Result, implement};
use zeroize::Zeroizing;

const STATUS_LOGON_FAILURE: NTSTATUS = NTSTATUS(0xC000_006Du32.cast_signed());
const PASSWORD: &str = "only for this test";

fn me() -> Sid {
    sys::token_user(&sys::my_token().unwrap()).unwrap()
}

struct PretendPc {
    pipe: String,
    config: Option<Config>,
    password: Mutex<Option<&'static str>>,
    rejected: AtomicBool,
    attempts: Mutex<Attempts>,
    /// The registry cannot be written.
    read_only: AtomicBool,
    broken: AtomicBool,
    skip_ms: AtomicU32,
    records: Mutex<Vec<Outcome>>,
    notes: AtomicU32,
}

impl PretendPc {
    fn new() -> PretendPc {
        static NEXT: AtomicU32 = AtomicU32::new(0);
        let id = NEXT.fetch_add(1, Ordering::Relaxed);
        let app = std::env::current_exe().unwrap();
        PretendPc {
            pipe: format!(
                r"\\.\pipe\Kynthos.SignIn.screen.{}.{id}",
                std::process::id()
            ),
            config: Some(Config {
                user: me(),
                app: AppPath::parse(app.to_str().unwrap()).unwrap(),
                service: None,
            }),
            password: Mutex::new(Some(PASSWORD)),
            rejected: AtomicBool::new(false),
            attempts: Mutex::new(Attempts::default()),
            read_only: AtomicBool::new(false),
            broken: AtomicBool::new(false),
            skip_ms: AtomicU32::new(0),
            records: Mutex::new(Vec::new()),
            notes: AtomicU32::new(0),
        }
    }

    fn check_writable(&self) -> io::Result<()> {
        if self.read_only.load(Ordering::SeqCst) {
            return Err(io::ErrorKind::PermissionDenied.into());
        }
        Ok(())
    }

    fn open_attempts(&self) -> u32 {
        self.attempts.lock().unwrap().open(self.now().wall)
    }

    fn send(&self, id: u8) -> std::result::Result<(), Refusal> {
        let line = pass::encode(&Pass {
            nonce: [id; 32],
            expires_ms: self.now().wall + 60_000,
        });
        call_owned_by(&self.pipe, &line, Duration::from_secs(3), &me())
            .unwrap()
            .into_result()
    }
}

impl Host for PretendPc {
    fn config(&self) -> Option<Config> {
        self.config.clone()
    }
    fn password_rejected(&self) -> io::Result<bool> {
        Ok(self.rejected.load(Ordering::SeqCst))
    }
    fn attempts(&self) -> io::Result<Attempts> {
        Ok(*self.attempts.lock().unwrap())
    }
    fn set_attempts(&self, attempts: Attempts) -> io::Result<()> {
        self.check_writable()?;
        *self.attempts.lock().unwrap() = attempts;
        Ok(())
    }
    fn password(&self) -> io::Result<Option<Secret>> {
        let text = *self.password.lock().unwrap();
        Ok(text.map(|t| Zeroizing::new(t.encode_utf16().collect())))
    }
    fn protect(&self, password: &Secret) -> Result<Secret> {
        Ok(password.clone())
    }
    fn account(&self, _user: &Sid) -> io::Result<Account> {
        Ok(Account {
            domain: "MY-PC".into(),
            name: "Sam".into(),
            is_user: true,
        })
    }
    fn sign_in_package(&self) -> Result<u32> {
        assert!(!self.broken.load(Ordering::SeqCst), "a planned panic");
        Ok(42)
    }
    fn session(&self) -> io::Result<u32> {
        sys::my_session()
    }
    fn pipe_name(&self, _session: u32) -> String {
        self.pipe.clone()
    }
    fn pipe_rules(&self, config: &Config) -> String {
        format!("D:P(A;;GA;;;{})", config.user)
    }
    fn nobody_signed_in(&self, session: u32) -> bool {
        sys::nobody_signed_in(session)
    }
    fn now(&self) -> Now {
        let mut now = sys::now();
        now.tick += u64::from(self.skip_ms.load(Ordering::SeqCst));
        now
    }
    fn record(&self, outcome: Outcome, _status: i32) -> io::Result<()> {
        if outcome == Outcome::SignedIn {
            self.set_attempts(Attempts::default())?;
        }
        self.check_writable()?;
        self.records.lock().unwrap().push(outcome);
        Ok(())
    }
    fn note(&self, _what: &str, _code: i32) -> io::Result<()> {
        self.notes.fetch_add(1, Ordering::SeqCst);
        self.check_writable()
    }
}

#[derive(Default)]
struct Calls {
    count: AtomicU32,
    thread: AtomicU32,
    context: AtomicU32,
}

/// Not agile, like an object of LogonUI: COM must carry calls to the thread it lives on.
#[implement(ICredentialProviderEvents, Agile = false)]
struct Events(Arc<Calls>);

impl ICredentialProviderEvents_Impl for Events_Impl {
    fn CredentialsChanged(&self, context: usize) -> Result<()> {
        // SAFETY: takes nothing and cannot fail.
        let thread = unsafe { GetCurrentThreadId() };
        self.0.thread.store(thread, Ordering::SeqCst);
        self.0.context.store(context as u32, Ordering::SeqCst);
        self.0.count.fetch_add(1, Ordering::SeqCst);
        Ok(())
    }
}

fn com_copy(text: &str) -> PWSTR {
    let text = sys::wide(text);
    // SAFETY: the block is as long as the text copied into it.
    unsafe {
        let block = CoTaskMemAlloc(size_of_val(text.as_slice())).cast::<u16>();
        assert!(!block.is_null());
        block.copy_from_nonoverlapping(text.as_ptr(), text.len());
        PWSTR(block)
    }
}

/// Reads and frees text the DLL gave us, like LogonUI does.
fn take_text(text: PWSTR) -> String {
    // SAFETY: the DLL gives text that ends in a zero, in memory that is ours to free.
    unsafe {
        let copy = text.to_string().unwrap();
        CoTaskMemFree(Some(text.0.cast::<c_void>().cast_const()));
        copy
    }
}

#[implement(ICredentialProviderUser)]
struct User(Sid);

impl ICredentialProviderUser_Impl for User_Impl {
    fn GetSid(&self) -> Result<PWSTR> {
        Ok(com_copy(self.0.as_str()))
    }
    fn GetProviderID(&self) -> Result<GUID> {
        Err(E_NOTIMPL.into())
    }
    fn GetStringValue(&self, _: *const PROPERTYKEY) -> Result<PWSTR> {
        Err(E_NOTIMPL.into())
    }
    fn GetValue(&self, _: *const PROPERTYKEY) -> Result<PROPVARIANT> {
        Err(E_NOTIMPL.into())
    }
}

#[implement(ICredentialProviderUserArray)]
struct Users(Vec<Sid>);

impl ICredentialProviderUserArray_Impl for Users_Impl {
    fn SetProviderFilter(&self, _: *const GUID) -> Result<()> {
        Ok(())
    }
    fn GetAccountOptions(&self) -> Result<CREDENTIAL_PROVIDER_ACCOUNT_OPTIONS> {
        Ok(CPAO_NONE)
    }
    fn GetCount(&self) -> Result<u32> {
        Ok(self.0.len() as u32)
    }
    fn GetAt(&self, index: u32) -> Result<ICredentialProviderUser> {
        let sid = self.0.get(index as usize).cloned();
        sid.map(|sid| User(sid).into())
            .ok_or_else(|| Error::from_hresult(E_NOTIMPL))
    }
}

/// COM for one test thread.
struct Com;

impl Com {
    fn start(kind: COINIT) -> Com {
        // SAFETY: matched by the drop below, on the same thread.
        unsafe { CoInitializeEx(None, kind) }.ok().unwrap();
        Com
    }
}

impl Drop for Com {
    fn drop(&mut self) {
        // SAFETY: matches CoInitializeEx in `start`.
        unsafe { CoUninitialize() };
    }
}

struct Screen {
    pc: Arc<PretendPc>,
    provider: ICredentialProvider,
    calls: Arc<Calls>,
    _com: Com,
}

type Tiles = (u32, u32, bool);
const NO_TILE: Tiles = (0, CREDENTIAL_PROVIDER_NO_DEFAULT, false);
const ONE_TILE: Tiles = (1, 0, true);

impl Screen {
    fn new(pc: PretendPc, com: COINIT) -> Screen {
        let com = Com::start(com);
        let pc = Arc::new(pc);
        let gate: &'static Mutex<Gate> = Box::leak(Box::new(Mutex::new(Gate::new())));
        let provider: ICredentialProvider = Provider::new(pc.clone(), gate).into();
        let calls = Arc::new(Calls::default());
        let screen = Screen {
            pc,
            provider,
            calls,
            _com: com,
        };
        // SAFETY: a plain COM call.
        unsafe { screen.provider.SetUsageScenario(CPUS_UNLOCK_WORKSTATION, 0) }.unwrap();
        screen
    }

    fn locked() -> Screen {
        let screen = Screen::new(PretendPc::new(), COINIT_APARTMENTTHREADED);
        screen.advise();
        screen
    }

    fn advise(&self) {
        let events: ICredentialProviderEvents = Events(self.calls.clone()).into();
        // SAFETY: a plain COM call.
        unsafe { self.provider.Advise(&events, 77) }.unwrap();
    }

    fn unadvise(&self) {
        // SAFETY: a plain COM call.
        unsafe { self.provider.UnAdvise() }.unwrap();
    }

    fn tiles(&self) -> Tiles {
        let (mut count, mut default, mut auto) = (9, 9, BOOL(9));
        // SAFETY: all three pointers are valid.
        unsafe {
            self.provider
                .GetCredentialCount(&mut count, &mut default, &mut auto)
        }
        .unwrap();
        (count, default, auto.as_bool())
    }

    fn tile(&self) -> ICredentialProviderCredential {
        // SAFETY: a plain COM call.
        unsafe { self.provider.GetCredentialAt(0) }.unwrap()
    }

    /// Waits until LogonUI was told about a change `count` times.
    fn told(&self, count: u32) {
        let end = Instant::now() + Duration::from_secs(5);
        while self.calls.count.load(Ordering::SeqCst) < count {
            assert!(Instant::now() < end, "LogonUI was not told");
            let_calls_in(5);
        }
    }
}

/// Waits like a window thread does: COM calls from other threads run meanwhile.
fn let_calls_in(ms: u32) {
    let never = sys::Event::latch().unwrap();
    // SAFETY: the event outlives the call, which ends with a time-out.
    let _ = unsafe { CoWaitForMultipleHandles(COWAIT_DISPATCH_CALLS.0 as u32, ms, &[never.raw()]) };
}

/// What the DLL hands to Windows, as bytes.
fn submit(tile: &ICredentialProviderCredential) -> Option<(u32, Vec<u8>)> {
    let mut response = CPGSR_NO_CREDENTIAL_FINISHED;
    let mut out = CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION::default();
    let mut text = PWSTR::null();
    let mut icon = CPSI_NONE;
    // SAFETY: all pointers are valid.
    unsafe { tile.GetSerialization(&mut response, &mut out, &mut text, &mut icon) }.unwrap();
    assert!(text.is_null());
    if response != CPGSR_RETURN_CREDENTIAL_FINISHED {
        assert!(out.rgbSerialization.is_null());
        return None;
    }
    assert_eq!(out.clsidCredentialProvider, CLSID);
    // SAFETY: the DLL gives `cbSerialization` bytes that are ours to free.
    let bytes = unsafe {
        let bytes =
            std::slice::from_raw_parts(out.rgbSerialization, out.cbSerialization as usize).to_vec();
        CoTaskMemFree(Some(out.rgbSerialization.cast::<c_void>().cast_const()));
        bytes
    };
    Some((out.ulAuthenticationPackage, bytes))
}

fn report(tile: &ICredentialProviderCredential, status: NTSTATUS) -> Option<String> {
    let mut text = PWSTR::null();
    let mut icon = CPSI_NONE;
    // SAFETY: both pointers are valid.
    unsafe { tile.ReportResult(status, STATUS_SUCCESS, &mut text, &mut icon) }.unwrap();
    (!text.is_null()).then(|| take_text(text))
}

fn holds(block: &[u8], text: &str) -> bool {
    let bytes: Vec<u8> = text.encode_utf16().flat_map(u16::to_le_bytes).collect();
    block.windows(bytes.len()).any(|part| part == bytes)
}

#[test]
fn a_pass_unlocks_once() {
    let screen = Screen::locked();
    assert_eq!(screen.tiles(), NO_TILE);
    // SAFETY: a plain COM call.
    assert!(unsafe { screen.provider.GetCredentialAt(0) }.is_err());

    assert_eq!(screen.pc.send(1), Ok(()));
    screen.told(1);
    assert_eq!(screen.calls.context.load(Ordering::SeqCst), 77);
    assert_eq!(screen.tiles(), ONE_TILE);

    let tile = screen.tile();
    // SAFETY: a plain COM call.
    assert!(unsafe { tile.SetSelected() }.unwrap().as_bool());
    let (package, block) = submit(&tile).unwrap();
    assert_eq!(package, 42);
    assert_eq!(block[..4], 7i32.to_le_bytes());
    assert!(holds(&block, "MY-PC") && holds(&block, "Sam") && holds(&block, PASSWORD));

    // Used up at once, also when LogonUI asks again before the result is in.
    assert_eq!(screen.tiles(), NO_TILE);
    assert!(submit(&tile).is_none());
    // SAFETY: a plain COM call.
    assert!(!unsafe { tile.SetSelected() }.unwrap().as_bool());
    assert_eq!(report(&tile, STATUS_SUCCESS), None);
    assert_eq!(*screen.pc.records.lock().unwrap(), [Outcome::SignedIn]);
}

#[test]
fn a_changed_password_stops_everything() {
    let screen = Screen::locked();
    assert_eq!(screen.pc.send(1), Ok(()));
    screen.told(1);
    let tile = screen.tile();
    assert!(submit(&tile).is_some());
    let text = report(&tile, STATUS_LOGON_FAILURE).unwrap();
    assert!(text.contains("PIN or password"));
    // One call for the pass, one for the failure.
    screen.told(2);
    assert_eq!(screen.tiles(), NO_TILE);
    assert_eq!(screen.pc.send(2), Err(Refusal::PasswordRejected));
    assert_eq!(
        *screen.pc.records.lock().unwrap(),
        [Outcome::PasswordRejected]
    );

    // Still so when LogonUI starts the provider again.
    screen.unadvise();
    screen.advise();
    assert_eq!(screen.pc.send(3), Err(Refusal::PasswordRejected));
    assert_eq!(screen.tiles(), NO_TILE);
}

#[test]
fn a_rejected_password_is_remembered_after_a_restart() {
    let pc = PretendPc::new();
    pc.rejected.store(true, Ordering::SeqCst);
    let screen = Screen::new(pc, COINIT_APARTMENTTHREADED);
    screen.advise();
    assert_eq!(screen.pc.send(1), Err(Refusal::PasswordRejected));
}

#[test]
fn an_unused_pass_runs_out() {
    let screen = Screen::locked();
    assert_eq!(screen.pc.send(1), Ok(()));
    screen.told(1);
    let tile = screen.tile();
    screen.pc.skip_ms.store(120_000, Ordering::SeqCst);
    // Not offered any more, even before the background thread has noticed.
    assert_eq!(screen.tiles(), NO_TILE);
    assert!(submit(&tile).is_none());
}

#[test]
fn leaving_the_screen_wipes_the_pass_and_ends_the_pipe() {
    let screen = Screen::locked();
    assert_eq!(screen.pc.send(1), Ok(()));
    let tile = screen.tile();
    let start = Instant::now();
    screen.unadvise();
    assert!(start.elapsed() < Duration::from_millis(100));
    assert_eq!(screen.tiles(), NO_TILE);
    assert!(submit(&tile).is_none());
    let_calls_in(200);
    let gone = call_owned_by(&screen.pc.pipe, b"{}\n", Duration::ZERO, &me());
    assert!(matches!(gone, Err(CallError::NobodyThere)));
    // And back again, with the pipe under the same name.
    screen.advise();
    assert_eq!(screen.tiles(), NO_TILE);
    assert_eq!(screen.pc.send(1), Err(Refusal::AlreadyUsed));
    assert_eq!(screen.pc.send(2), Ok(()));
}

#[test]
fn a_missing_password_is_told_to_kynthos() {
    let screen = Screen::locked();
    *screen.pc.password.lock().unwrap() = None;
    assert_eq!(screen.pc.send(1), Err(Refusal::PasswordMissing));
    assert_eq!(screen.tiles(), NO_TILE);
}

#[test]
fn a_panic_inside_never_gets_out() {
    let screen = Screen::locked();
    assert_eq!(screen.pc.send(1), Ok(()));
    screen.told(1);
    screen.pc.broken.store(true, Ordering::SeqCst);
    assert!(submit(&screen.tile()).is_none());
    screen.told(2);
    assert_eq!(screen.tiles(), NO_TILE);
    assert_eq!(screen.pc.notes.load(Ordering::SeqCst), 1);
    // No password was tried, so a new pass is fine.
    assert_eq!(screen.pc.open_attempts(), 0);
    screen.pc.broken.store(false, Ordering::SeqCst);
    assert_eq!(screen.pc.send(2), Ok(()));
}

#[test]
fn only_a_listed_user_gets_a_tile() {
    for (sids, answer) in [
        (
            vec!["S-1-5-21-1-2-3-1001".to_owned()],
            Err(Refusal::NotOnScreen),
        ),
        (vec![], Err(Refusal::NotOnScreen)),
        (
            vec!["S-1-5-21-1-2-3-1001".to_owned(), me().to_string()],
            Ok(()),
        ),
    ] {
        let screen = Screen::new(PretendPc::new(), COINIT_APARTMENTTHREADED);
        let users: ICredentialProviderUserArray =
            Users(sids.iter().map(|s| Sid::parse(s).unwrap()).collect()).into();
        let wants: ICredentialProviderSetUserArray = screen.provider.cast().unwrap();
        // SAFETY: a plain COM call.
        unsafe { wants.SetUserArray(&users) }.unwrap();
        screen.advise();
        assert_eq!(screen.pc.send(1), answer);
        assert_eq!(screen.tiles().0, u32::from(answer.is_ok()));
    }
}

#[test]
fn without_a_config_nothing_happens() {
    let mut pc = PretendPc::new();
    pc.config = None;
    let screen = Screen::new(pc, COINIT_APARTMENTTHREADED);
    screen.advise();
    assert_eq!(screen.tiles(), NO_TILE);
    let nobody = call_owned_by(&screen.pc.pipe, b"{}\n", Duration::from_millis(300), &me());
    assert!(matches!(nobody, Err(CallError::NobodyThere)));
}

#[test]
fn other_scenarios_are_not_ours() {
    let screen = Screen::new(PretendPc::new(), COINIT_APARTMENTTHREADED);
    for scenario in [CPUS_CREDUI, CPUS_CHANGE_PASSWORD, CPUS_PLAP, CPUS_INVALID] {
        // SAFETY: a plain COM call.
        let answer = unsafe { screen.provider.SetUsageScenario(scenario, 0) };
        assert_eq!(answer.unwrap_err().code(), E_NOTIMPL);
    }
    // SAFETY: a plain COM call.
    unsafe { screen.provider.SetUsageScenario(CPUS_LOGON, 0) }.unwrap();
    screen.advise();
    assert_eq!(screen.pc.send(1), Ok(()));
    let (_, block) = submit(&screen.tile()).unwrap();
    assert_eq!(block[..4], 2i32.to_le_bytes());
}

#[test]
fn the_tile_describes_itself() {
    let screen = Screen::locked();
    assert_eq!(screen.pc.send(1), Ok(()));
    let tile = screen.tile();
    // SAFETY: plain COM calls with valid pointers. The descriptor and its text are ours to free.
    unsafe {
        let count = screen.provider.GetFieldDescriptorCount().unwrap();
        assert_eq!(count, 4);
        for index in 0..count {
            let field = screen.provider.GetFieldDescriptorAt(index).unwrap();
            assert_eq!((*field).dwFieldID, index);
            assert!(!take_text((*field).pszLabel).is_empty());
            CoTaskMemFree(Some(field.cast::<c_void>().cast_const()));
            assert!(!take_text(tile.GetStringValue(index).unwrap()).is_empty());
            let (mut state, mut interactive) = Default::default();
            tile.GetFieldState(index, &mut state, &mut interactive)
                .unwrap();
        }
        assert!(screen.provider.GetFieldDescriptorAt(count).is_err());
        assert!(tile.GetStringValue(count).is_err());
        assert_eq!(tile.GetSubmitButtonValue(3).unwrap(), 1);
        let named: ICredentialProviderCredential2 = tile.cast().unwrap();
        assert_eq!(take_text(named.GetUserSid().unwrap()), me().to_string());
    }
}

/// COM has to bring our call to the thread LogonUI made the provider on.
#[test]
fn the_change_call_arrives_on_the_thread_of_the_screen() {
    let screen = Screen::locked();
    assert_eq!(screen.pc.send(1), Ok(()));
    screen.told(1);
    // SAFETY: takes nothing and cannot fail.
    let here = unsafe { GetCurrentThreadId() };
    assert_eq!(screen.calls.thread.load(Ordering::SeqCst), here);
}

/// The owner signs in with the PIN while our call is on its way. LogonUI must not hear from us any more.
#[test]
fn nothing_reaches_the_screen_after_unadvise() {
    let screen = Screen::locked();
    for id in 0..5 {
        assert_eq!(screen.pc.send(id), Ok(()));
        // Long enough for the call to be sent and to wait for this thread, except in the first round.
        thread::sleep(Duration::from_millis(u64::from(id) * 20));
        screen.unadvise();
        let_calls_in(60);
        assert_eq!(screen.calls.count.load(Ordering::SeqCst), 0);
        screen.advise();
    }
    // It still works for the screen that is there now.
    assert_eq!(screen.pc.send(9), Ok(()));
    screen.told(1);
}

#[test]
fn without_a_window_thread_there_is_no_tile() {
    let screen = Screen::new(PretendPc::new(), COINIT_MULTITHREADED);
    let events: ICredentialProviderEvents = Events(screen.calls.clone()).into();
    // SAFETY: a plain COM call.
    assert!(unsafe { screen.provider.Advise(&events, 77) }.is_err());
    assert_eq!(screen.tiles(), NO_TILE);
    let nobody = call_owned_by(&screen.pc.pipe, b"{}\n", Duration::from_millis(300), &me());
    assert!(matches!(nobody, Err(CallError::NobodyThere)));
}

#[test]
fn a_try_is_marked_before_windows_gets_the_password() {
    let screen = Screen::locked();
    assert_eq!(screen.pc.send(1), Ok(()));
    let tile = screen.tile();
    assert_eq!(screen.pc.open_attempts(), 0);
    assert!(submit(&tile).is_some());
    assert_eq!(screen.pc.open_attempts(), 1);
    assert_eq!(report(&tile, STATUS_SUCCESS), None);
    assert_eq!(screen.pc.open_attempts(), 0);
}

#[test]
fn without_the_mark_nothing_is_handed_over() {
    let screen = Screen::locked();
    assert_eq!(screen.pc.send(1), Ok(()));
    screen.told(1);
    screen.pc.read_only.store(true, Ordering::SeqCst);
    assert!(submit(&screen.tile()).is_none());
    screen.told(2);
    assert_eq!(screen.tiles(), NO_TILE);
    assert_eq!(screen.pc.notes.load(Ordering::SeqCst), 1);
}

#[test]
fn a_success_that_cannot_be_written_down_stops_this_screen() {
    let screen = Screen::locked();
    assert_eq!(screen.pc.send(1), Ok(()));
    // Lets the background thread finish its call, like LogonUI does.
    screen.told(1);
    let tile = screen.tile();
    assert!(submit(&tile).is_some());
    screen.pc.read_only.store(true, Ordering::SeqCst);
    assert_eq!(report(&tile, STATUS_SUCCESS), None);
    assert_eq!(screen.pc.send(2), Err(Refusal::BlockedForNow));
    assert_eq!(screen.pc.open_attempts(), 1);
}

/// Every lock screen is a new process, and the result never comes.
#[test]
fn tries_without_a_result_stop_after_three_screens() {
    let mut pc = PretendPc::new();
    for count in 1..=3 {
        let screen = Screen::new(pc, COINIT_APARTMENTTHREADED);
        screen.advise();
        assert_eq!(screen.pc.send(count), Ok(()));
        assert!(submit(&screen.tile()).is_some());
        screen.unadvise();
        pc = PretendPc::new();
        *pc.attempts.lock().unwrap() = *screen.pc.attempts.lock().unwrap();
        assert_eq!(pc.open_attempts(), u32::from(count));
    }
    let screen = Screen::new(pc, COINIT_APARTMENTTHREADED);
    screen.advise();
    assert_eq!(screen.pc.send(4), Err(Refusal::TooManyTries));
    assert_eq!(screen.tiles(), NO_TILE);
}

/// The real entry point, with the real PC behind it. This program may not serve the real pipe, so it stays quiet.
#[test]
fn windows_can_load_it() {
    let _com = Com::start(COINIT_MULTITHREADED);
    let get = |class: &GUID| -> (HRESULT, *mut c_void) {
        let mut object = std::ptr::null_mut();
        // SAFETY: all pointers are valid.
        let result = unsafe { DllGetClassObject(class, &IClassFactory::IID, &mut object) };
        (result, object)
    };
    assert_eq!(get(&GUID::zeroed()).0, CLASS_E_CLASSNOTAVAILABLE);
    let (result, object) = get(&CLSID);
    assert!(result.is_ok());
    // SAFETY: the call above gave us one reference to a class factory.
    let factory = unsafe { IClassFactory::from_raw(object) };
    // SAFETY: plain COM calls with valid pointers.
    unsafe {
        let provider: ICredentialProvider = factory.CreateInstance(None).unwrap();
        provider
            .SetUsageScenario(CPUS_UNLOCK_WORKSTATION, 0)
            .unwrap();
        let (mut count, mut default, mut auto) = (9, 9, BOOL(9));
        provider
            .GetCredentialCount(&mut count, &mut default, &mut auto)
            .unwrap();
        assert_eq!((count, default, auto.as_bool()), NO_TILE);
        assert!(
            provider
                .Advise(Option::<&ICredentialProviderEvents>::None, 0)
                .is_err()
        );
    }
    assert_eq!(DllCanUnloadNow(), S_FALSE);
}
