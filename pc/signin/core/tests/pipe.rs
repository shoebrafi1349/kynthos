//! The pass channel end to end, inside this process and under test names. Nothing is installed.

#![allow(clippy::unwrap_used)]

use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use kynthos_signin_core::config::Config;
use kynthos_signin_core::gate::{Gate, Opening};
use kynthos_signin_core::ident::{AppPath, Sid};
use kynthos_signin_core::names::SERVICE_SID;
use kynthos_signin_core::pass::{self, Pass, Refusal, Reply};
use kynthos_signin_core::pipe::{
    CallError, Peer, Server, Step, call, call_owned_by, check_peer, pipe_sddl,
};
use kynthos_signin_core::sys::{self, Event};

const QUICK: Duration = Duration::from_secs(3);

fn me() -> Sid {
    sys::token_user(&sys::my_token().unwrap()).unwrap()
}

fn my_app() -> AppPath {
    AppPath::parse(std::env::current_exe().unwrap().to_str().unwrap()).unwrap()
}

fn test_name() -> String {
    static NEXT: AtomicU32 = AtomicU32::new(0);
    let id = NEXT.fetch_add(1, Ordering::Relaxed);
    format!(r"\\.\pipe\Kynthos.SignIn.test.{}.{id}", std::process::id())
}

fn config_of(user: &Sid) -> Config {
    Config {
        user: user.clone(),
        app: my_app(),
        service: None,
    }
}

/// The real rules, but the pipe belongs to us, because a normal program cannot give it to SYSTEM.
fn test_sddl(user: &Sid) -> String {
    let sddl = pipe_sddl(&config_of(user));
    let ours = format!("O:{user}G:{user}(A;;GA;;;{user})");
    let (dacl, rest) = sddl.split_once("D:P").map(|(_, r)| ("D:P", r)).unwrap();
    let (owner, allow) = ours.split_once('(').unwrap();
    format!("{owner}{dacl}({allow}{rest}")
}

struct Screen {
    name: String,
    gate: Arc<Mutex<Gate>>,
    opening: Opening,
    stop: Arc<Event>,
    poke: Arc<Event>,
    worker: Option<JoinHandle<Vec<Step>>>,
}

impl Screen {
    fn start(config: Config, session: u32) -> Screen {
        let name = test_name();
        let gate = Arc::new(Mutex::new(Gate::new()));
        let opening = gate.lock().unwrap().open();
        let (stop, poke) = (
            Arc::new(Event::latch().unwrap()),
            Arc::new(Event::pulse().unwrap()),
        );
        let server = Server::create(&name, &test_sddl(&me())).unwrap();
        let worker = std::thread::spawn({
            let (gate, stop, poke) = (gate.clone(), stop.clone(), poke.clone());
            move || {
                let mut steps = Vec::new();
                loop {
                    let step = server
                        .next(
                            &stop,
                            &poke,
                            None,
                            &|peer| check_peer(&config, session, peer, || false),
                            &mut |line| {
                                let pass = pass::parse(line)?;
                                gate.lock().unwrap().accept(opening, &pass, sys::now())
                            },
                        )
                        .unwrap();
                    let last = step == Step::Stopped;
                    steps.push(step);
                    if last {
                        return steps;
                    }
                }
            }
        });
        Screen {
            name,
            gate,
            opening,
            stop,
            poke,
            worker: Some(worker),
        }
    }

    fn normal() -> Screen {
        Screen::start(
            Config {
                user: me(),
                app: my_app(),
                service: None,
            },
            sys::my_session().unwrap(),
        )
    }

    fn send(&self, line: &[u8]) -> Result<(), Refusal> {
        call_owned_by(&self.name, line, QUICK, &me())
            .unwrap()
            .into_result()
    }

    fn finish(mut self) -> Vec<Step> {
        self.stop.signal();
        self.worker.take().unwrap().join().unwrap()
    }
}

fn pass(id: u8, life_ms: i64) -> Vec<u8> {
    pass::encode(&Pass {
        nonce: [id; 32],
        expires_ms: sys::now().wall.saturating_add_signed(life_ms),
    })
}

#[test]
fn a_good_pass_is_taken_once() {
    let screen = Screen::normal();
    assert_eq!(screen.send(&pass(1, 60_000)), Ok(()));
    // Held now, so a second one has to wait, also the very same one.
    assert_eq!(screen.send(&pass(2, 60_000)), Err(Refusal::Busy));
    screen.gate.lock().unwrap().expire(screen.opening, u64::MAX);
    assert_eq!(screen.send(&pass(1, 60_000)), Err(Refusal::AlreadyUsed));
    assert_eq!(screen.send(&pass(3, 60_000)), Ok(()));
    let accepted: Vec<bool> = screen
        .finish()
        .into_iter()
        .filter_map(|s| match s {
            Step::Answered { accepted } => Some(accepted),
            _ => None,
        })
        .collect();
    assert_eq!(accepted, [true, false, false, true]);
}

#[test]
fn an_old_pass_is_refused() {
    let screen = Screen::normal();
    assert_eq!(screen.send(&pass(1, -1)), Err(Refusal::Expired));
    assert_eq!(screen.send(&pass(1, 600_000)), Err(Refusal::TooFarAhead));
}

#[test]
fn nonsense_is_refused_and_the_next_visitor_is_served() {
    let screen = Screen::normal();
    assert_eq!(screen.send(b"open sesame\n"), Err(Refusal::BadRequest));
    // Never ends its line, so the server gives up on it.
    assert_eq!(screen.send(b"{"), Err(Refusal::BadRequest));
    assert_eq!(screen.send(&pass(1, 60_000)), Ok(()));
}

#[test]
fn another_user_is_refused() {
    let screen = Screen::start(
        Config {
            user: Sid::parse("S-1-5-21-1-2-3-1001").unwrap(),
            app: my_app(),
            service: None,
        },
        sys::my_session().unwrap(),
    );
    assert_eq!(screen.send(&pass(1, 60_000)), Err(Refusal::WrongUser));
}

#[test]
fn another_program_is_refused() {
    let screen = Screen::start(
        Config {
            user: me(),
            app: AppPath::parse(r"C:\Software\Kynthos\Kynthos.exe").unwrap(),
            service: None,
        },
        sys::my_session().unwrap(),
    );
    assert_eq!(screen.send(&pass(1, 60_000)), Err(Refusal::WrongProgram));
}

#[test]
fn another_session_is_refused() {
    let screen = Screen::start(
        Config {
            user: me(),
            app: my_app(),
            service: None,
        },
        sys::my_session().unwrap() + 1,
    );
    assert_eq!(screen.send(&pass(1, 60_000)), Err(Refusal::WrongSession));
}

#[test]
fn a_silent_visitor_does_not_block_the_end() {
    let screen = Screen::normal();
    let silent = std::fs::OpenOptions::new()
        .read(true)
        .write(true)
        .open(&screen.name)
        .unwrap();
    std::thread::sleep(Duration::from_millis(100));
    let start = Instant::now();
    screen.finish();
    assert!(start.elapsed() < Duration::from_secs(1));
    drop(silent);
}

#[test]
fn a_visitor_that_leaves_at_once_does_no_harm() {
    let screen = Screen::normal();
    for _ in 0..3 {
        drop(std::fs::File::open(&screen.name));
    }
    assert_eq!(screen.send(&pass(1, 60_000)), Ok(()));
}

#[test]
fn poke_and_time_limit_wake_the_server() {
    let screen = Screen::normal();
    screen.poke.signal();
    std::thread::sleep(Duration::from_millis(100));
    assert_eq!(screen.finish(), [Step::Poked, Step::Stopped]);

    let server = Server::create(&test_name(), &test_sddl(&me())).unwrap();
    let (stop, poke) = (Event::latch().unwrap(), Event::pulse().unwrap());
    let step = server.next(
        &stop,
        &poke,
        Some(Duration::from_millis(20)),
        &|_| Ok(()),
        &mut |_| Ok(()),
    );
    assert_eq!(step.unwrap(), Step::TimedOut);
}

#[test]
fn the_name_can_be_taken_only_once() {
    let name = test_name();
    let first = Server::create(&name, &test_sddl(&me())).unwrap();
    assert!(Server::create(&name, &test_sddl(&me())).is_err());
    drop(first);
    assert!(Server::create(&name, &test_sddl(&me())).is_ok());
}

#[test]
fn the_client_does_not_trust_a_pipe_of_a_normal_program() {
    let screen = Screen::normal();
    let result = call(&screen.name, &pass(1, 60_000), QUICK);
    assert!(matches!(result, Err(CallError::Impostor)));
    assert!(!screen.gate.lock().unwrap().expire(screen.opening, u64::MAX));
}

#[test]
fn without_a_lock_screen_there_is_nobody() {
    let result = call(&test_name(), &pass(1, 60_000), Duration::from_millis(300));
    assert!(matches!(result, Err(CallError::NobodyThere)));
}

#[test]
fn the_real_access_rules_are_valid() {
    let sddl = pipe_sddl(&config_of(&me()));
    assert!(sys::Security::from_sddl(&sddl).is_ok());
    // Nobody but SYSTEM and the one user is named.
    assert_eq!(sddl.matches("(A;").count(), 2);
    // The power-on service only when it is set up.
    let with_service = pipe_sddl(&with_service());
    assert!(sys::Security::from_sddl(&with_service).is_ok());
    assert_eq!(with_service.matches("(A;").count(), 3);
    assert!(with_service.contains(SERVICE_SID) && !sddl.contains(SERVICE_SID));
    assert!(Reply::from_result(Ok(())).ok);
}

#[test]
fn a_change_of_screen_in_the_middle_is_survived() {
    let name = test_name();
    let rules = test_sddl(&me());
    let first = Server::create(&name, &rules).unwrap();
    let caller = std::thread::spawn({
        let name = name.clone();
        move || call_owned_by(&name, &pass(1, 60_000), QUICK, &me())
    });
    // The first screen is already closing when the visitor comes.
    let (stop, poke) = (Event::latch().unwrap(), Event::pulse().unwrap());
    std::thread::sleep(Duration::from_millis(100));
    stop.signal();
    let step = first.next(&stop, &poke, None, &|_| Ok(()), &mut |_| Ok(()));
    assert!(matches!(
        step.unwrap(),
        Step::Stopped | Step::Answered { accepted: false }
    ));
    drop(first);
    let second = Server::create(&name, &rules).unwrap();
    let stop = Event::latch().unwrap();
    let step = second.next(&stop, &poke, Some(QUICK), &|_| Ok(()), &mut |_| Ok(()));
    assert_eq!(step.unwrap(), Step::Answered { accepted: true });
    assert!(caller.join().unwrap().unwrap().ok);
}

const SERVICE: &str = r"C:\Program Files\Kynthos\signin\kynthos-wake.exe";

fn with_service() -> Config {
    Config {
        service: AppPath::parse(SERVICE),
        ..config_of(&me())
    }
}

fn the_service() -> Peer {
    Peer {
        user: Sid::parse(SERVICE_SID).unwrap(),
        app: AppPath::parse(SERVICE),
        session: 0,
    }
}

#[test]
fn the_service_may_ask_only_while_nobody_is_signed_in() {
    let (config, service) = (with_service(), the_service());
    assert_eq!(check_peer(&config, 1, &service, || true), Ok(()));
    let late = check_peer(&config, 1, &service, || false);
    assert_eq!(late, Err(Refusal::WrongSession));
}

#[test]
fn a_service_that_is_not_ours_is_refused() {
    let service = the_service();
    let not_set_up = check_peer(&config_of(&me()), 1, &service, || true);
    assert_eq!(not_set_up, Err(Refusal::WrongProgram));
    for app in [
        None,
        AppPath::parse(r"C:\Windows\System32\svchost.exe"),
        Some(my_app()),
    ] {
        let other = Peer {
            app,
            ..the_service()
        };
        let answer = check_peer(&with_service(), 1, &other, || true);
        assert_eq!(answer, Err(Refusal::WrongProgram));
    }
    let on_a_screen = Peer {
        session: 1,
        ..the_service()
    };
    let answer = check_peer(&with_service(), 1, &on_a_screen, || true);
    assert_eq!(answer, Err(Refusal::WrongSession));
}

/// An empty screen is no way in for anybody else, also not with the service's own program.
#[test]
fn an_empty_screen_opens_nothing_for_others() {
    for user in ["S-1-5-18", "S-1-5-19", "S-1-5-20", "S-1-5-21-1-2-3-1001"] {
        let other = Peer {
            user: Sid::parse(user).unwrap(),
            ..the_service()
        };
        let answer = check_peer(&with_service(), 1, &other, || true);
        assert_eq!(answer, Err(Refusal::WrongUser), "{user}");
    }
    let me_from_a_service = Peer {
        user: me(),
        app: Some(my_app()),
        session: 0,
    };
    let answer = check_peer(&with_service(), 1, &me_from_a_service, || true);
    assert_eq!(answer, Err(Refusal::WrongSession));
}

#[test]
fn somebody_is_signed_in_here() {
    assert!(!sys::nobody_signed_in(sys::my_session().unwrap()));
    // A session that does not exist is not an empty one.
    assert!(!sys::nobody_signed_in(54_321));
}
