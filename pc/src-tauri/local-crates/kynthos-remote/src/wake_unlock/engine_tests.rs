//! The rules, with a pretend PC. Nothing here touches Windows.

use super::engine::{AttemptState, Engine, THIS_PC, WAKE_WINDOW};
use super::machine::{Machine, SignIn};
use super::proof::{Purpose, check_number, message, parse_public_key, test_key::TestKey};
use super::store::{Files, MAX_BAD_PROOFS};
use crate::auth::{DeviceRole, DeviceStore, PairedDevice};
use chrono::Utc;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

#[derive(Default)]
struct Pretend {
    sign_in: SignIn,
    locked: Option<bool>,
    since_wake: Option<Duration>,
    passes: usize,
    refuses: Option<String>,
    waited: Duration,
    /// After this much waiting the PC does `then`.
    after: Duration,
    then: Option<Then>,
    ignores_lock: bool,
}

#[derive(Clone)]
enum Then {
    Unlock { written: bool },
    Say(&'static str),
}

#[derive(Default)]
struct FakePc(Mutex<Pretend>);

impl FakePc {
    fn set(&self) -> MutexGuard<'_, Pretend> {
        self.0.lock().unwrap()
    }
}

impl Machine for FakePc {
    fn sign_in(&self) -> SignIn {
        self.set().sign_in.clone()
    }
    fn send_pass(&self) -> Result<(), String> {
        let mut pc = self.set();
        pc.passes += 1;
        pc.refuses.clone().map_or(Ok(()), Err)
    }
    fn locked(&self) -> Option<bool> {
        self.set().locked
    }
    fn lock(&self) -> Result<(), String> {
        let mut pc = self.set();
        if !pc.ignores_lock {
            pc.locked = Some(true);
        }
        Ok(())
    }
    fn since_wake(&self) -> Option<Duration> {
        self.set().since_wake
    }
    fn folder_problem(&self) -> Option<String> {
        None
    }
    fn wait(&self, time: Duration) {
        let mut pc = self.set();
        pc.waited += time;
        if pc.waited < pc.after {
            return;
        }
        let answer = match pc.then.take() {
            Some(Then::Unlock { written }) => {
                pc.locked = Some(false);
                written.then_some("signed_in")
            }
            Some(Then::Say(text)) => Some(text),
            None => None,
        };
        if let Some(text) = answer {
            pc.sign_in.last_result = Some(text.into());
            pc.sign_in.last_result_at = Some(2);
        }
    }
}

struct Scene {
    pc: Arc<FakePc>,
    engine: Engine,
    phone: PairedDevice,
    key: TestKey,
    now: Instant,
}

fn device(name: &str, role: DeviceRole) -> PairedDevice {
    DeviceStore::default()
        .add_device(name, role, "local", None, Utc::now())
        .0
}

/// Set up, locked, just woken, and the phone sent its key.
fn scene() -> Scene {
    let pc = Arc::new(FakePc::default());
    {
        let mut p = pc.set();
        p.sign_in.installed = true;
        p.sign_in.last_result = Some("signed_in".into());
        p.sign_in.last_result_at = Some(1);
        p.locked = Some(true);
        p.since_wake = Some(Duration::from_secs(5));
    }
    let engine = Engine::new("pc1".into(), pc.clone(), Files::default());
    let s = Scene {
        pc,
        engine,
        phone: device("Test phone", DeviceRole::Phone),
        key: TestKey::new(),
        now: Instant::now(),
    };
    s.engine
        .register_key(&s.phone, &s.key.public_hex(), s.now)
        .unwrap();
    s
}

impl Scene {
    fn number(&self) -> String {
        check_number(&parse_public_key(&self.key.public_hex()).unwrap())
    }
    fn allow(&self) {
        self.engine
            .set_allowed(&self.phone, true, Some(&self.number()))
            .unwrap();
    }
    fn signed(&self, purpose: Purpose) -> (String, String) {
        let c = self
            .engine
            .challenge(&self.phone, purpose, self.now)
            .unwrap();
        let text = message("pc1", &c.phone_id, purpose, &c.challenge);
        let signature = self.key.sign(&text);
        (c.challenge, signature)
    }
    /// The whole way; the state it ended in, or the code it was refused with.
    fn unlock(&self, purpose: Purpose) -> Result<AttemptState, &'static str> {
        let (challenge, signature) = self.signed(purpose);
        let (attempt, purpose) = self
            .engine
            .accept(&self.phone, &challenge, &signature, self.now)
            .map_err(|r| r.code)?;
        self.engine.run(&attempt, purpose, &self.phone.name);
        Ok(self
            .engine
            .phone_view(&self.phone)
            .attempt
            .map(|a| a.state)
            .unwrap())
    }
    fn passes(&self) -> usize {
        self.pc.set().passes
    }
    fn last_log(&self) -> String {
        self.engine.log()[0].text.clone()
    }
}

#[test]
fn a_phone_starts_switched_off_and_needs_the_owner() {
    let s = scene();
    let refused = |r: Result<_, super::engine::Refusal>| r.err().map(|r| r.code);
    assert_eq!(
        refused(s.engine.challenge(&s.phone, Purpose::Press, s.now)),
        Some("not_allowed")
    );
    // A token without the key's signature does not help either.
    assert!(s.engine.accept(&s.phone, "00", "00", s.now).is_err());
    assert_eq!(s.passes(), 0);
    s.allow();
    s.pc.set().then = Some(Then::Unlock { written: true });
    assert_eq!(s.unlock(Purpose::Press), Ok(AttemptState::Unlocked));
    assert_eq!(s.passes(), 1);
    assert_eq!(s.last_log(), "Unlocked from Test phone");
}

#[test]
fn the_owner_allows_the_key_on_the_screen_and_no_other() {
    let s = scene();
    let old = s.number();
    let thief = TestKey::new();
    s.engine
        .register_key(&s.phone, &thief.public_hex(), s.now)
        .unwrap();
    assert!(s.engine.set_allowed(&s.phone, true, Some(&old)).is_err());
    assert!(s.engine.set_allowed(&s.phone, true, None).is_err());
    let fresh = device("No key yet", DeviceRole::Phone);
    assert!(s.engine.set_allowed(&fresh, true, None).is_err());
}

#[test]
fn a_new_key_switches_the_phone_off() {
    let s = scene();
    s.allow();
    s.engine
        .register_key(&s.phone, &s.key.public_hex(), s.now)
        .unwrap();
    assert!(s.engine.phone_view(&s.phone).allowed, "the same key again");
    s.engine
        .register_key(&s.phone, &TestKey::new().public_hex(), s.now)
        .unwrap();
    assert!(!s.engine.phone_view(&s.phone).allowed);
    assert!(s.last_log().contains("switched off"));
}

#[test]
fn a_tv_never_unlocks_or_locks_here() {
    let s = scene();
    let tv = device("TV", DeviceRole::Tv);
    assert!(
        s.engine
            .register_key(&tv, &s.key.public_hex(), s.now)
            .is_err()
    );
    assert!(s.engine.set_allowed(&tv, true, None).is_err());
    assert!(s.engine.lock_from_phone(&tv).is_err());
    assert!(!s.engine.note_wake(&tv, false, s.now));
    // A phone that became a TV loses it, even before its record is dropped.
    s.allow();
    let turned = PairedDevice {
        role: DeviceRole::Tv,
        ..s.phone.clone()
    };
    assert!(s.engine.challenge(&turned, Purpose::Press, s.now).is_err());
    assert!(s.engine.pc_view(&[turned]).phones.is_empty());
}

#[test]
fn a_wake_counts_for_two_minutes_only() {
    let s = scene();
    s.allow();
    for (since, ok) in [
        (Some(WAKE_WINDOW), true),
        (Some(WAKE_WINDOW + Duration::from_secs(1)), false),
        (None, false),
    ] {
        {
            let mut pc = s.pc.set();
            pc.since_wake = since;
            pc.locked = Some(true);
            pc.then = Some(Then::Unlock { written: true });
        }
        let passes = s.passes();
        let got = s.unlock(Purpose::Wake);
        if ok {
            assert_eq!(got, Ok(AttemptState::Unlocked));
            assert_eq!(s.last_log(), "Woken and unlocked from Test phone");
        } else {
            assert_eq!(got, Err("too_late"));
            assert_eq!(s.passes(), passes);
            assert_eq!(s.last_log(), "Pass expired: not unlocked");
        }
    }
    // Pressing Unlock with a new fingerprint still works.
    s.pc.set().locked = Some(true);
    assert_eq!(s.unlock(Purpose::Press), Ok(AttemptState::Unlocked));
}

#[test]
fn a_signature_works_once() {
    let s = scene();
    s.allow();
    let (challenge, signature) = s.signed(Purpose::Press);
    s.pc.set().then = Some(Then::Unlock { written: true });
    let (attempt, purpose) = s
        .engine
        .accept(&s.phone, &challenge, &signature, s.now)
        .unwrap();
    s.engine.run(&attempt, purpose, "Test phone");
    s.pc.set().locked = Some(true);
    let again = s.engine.accept(&s.phone, &challenge, &signature, s.now);
    assert_eq!(again.unwrap_err().code, "challenge_expired");
    assert_eq!(s.passes(), 1);
}

#[test]
fn a_press_signature_is_no_wake_signature() {
    let s = scene();
    s.allow();
    let c = s.engine.challenge(&s.phone, Purpose::Wake, s.now).unwrap();
    let wrong = s
        .key
        .sign(&message("pc1", &c.phone_id, Purpose::Press, &c.challenge));
    let r = s.engine.accept(&s.phone, &c.challenge, &wrong, s.now);
    assert_eq!(r.unwrap_err().code, "bad_proof");
}

#[test]
fn wrong_proofs_switch_the_phone_off_until_the_owner_allows_it() {
    let s = scene();
    s.allow();
    for n in 1..=MAX_BAD_PROOFS {
        let c = s.engine.challenge(&s.phone, Purpose::Press, s.now).unwrap();
        let r = s.engine.accept(&s.phone, &c.challenge, "3000", s.now);
        let want = if n < MAX_BAD_PROOFS {
            "bad_proof"
        } else {
            "stopped"
        };
        assert_eq!(r.unwrap_err().code, want);
    }
    let blocked = s.engine.challenge(&s.phone, Purpose::Press, s.now);
    assert_eq!(blocked.unwrap_err().code, "stopped");
    // A new key does not lift it.
    s.engine
        .register_key(&s.phone, &TestKey::new().public_hex(), s.now)
        .unwrap();
    assert!(s.engine.phone_view(&s.phone).stopped);
    s.engine
        .register_key(&s.phone, &s.key.public_hex(), s.now)
        .unwrap();
    s.allow();
    assert!(!s.engine.phone_view(&s.phone).stopped);
    assert_eq!(s.passes(), 0);
}

#[test]
fn asking_too_often_is_refused_for_a_while() {
    let s = scene();
    s.allow();
    let mut asked = 0;
    let refused = loop {
        match s.engine.challenge(&s.phone, Purpose::Press, s.now) {
            Ok(_) => asked += 1,
            Err(r) => break r.code,
        }
        assert!(asked < 100);
    };
    assert_eq!(refused, "too_often");
    let later = s.now + Duration::from_secs(61);
    assert!(s.engine.challenge(&s.phone, Purpose::Press, later).is_ok());
}

#[test]
fn without_setup_or_with_an_old_password_nothing_is_sent() {
    let s = scene();
    s.allow();
    s.pc.set().sign_in.needs_new_password = true;
    let r = s.engine.challenge(&s.phone, Purpose::Press, s.now);
    assert_eq!(r.unwrap_err().code, "needs_new_password");
    s.pc.set().sign_in.installed = false;
    let r = s.engine.challenge(&s.phone, Purpose::Press, s.now);
    assert_eq!(r.unwrap_err().code, "not_set_up");
    assert!(
        s.engine
            .set_allowed(&s.phone, true, Some(&s.number()))
            .is_err()
    );
}

#[test]
fn the_session_decides_what_is_reported() {
    // Windows unlocked, but nothing was written down.
    let s = scene();
    s.allow();
    s.pc.set().then = Some(Then::Unlock { written: false });
    assert_eq!(s.unlock(Purpose::Press), Ok(AttemptState::Unlocked));

    // "Signed in" was written, but the session stays locked: that is no unlock.
    let s = scene();
    s.allow();
    s.pc.set().then = Some(Then::Say("signed_in"));
    assert_eq!(s.unlock(Purpose::Press), Ok(AttemptState::Expired));

    let s = scene();
    s.allow();
    s.pc.set().then = Some(Then::Say("password_rejected 0xC000006A"));
    assert_eq!(s.unlock(Purpose::Press), Ok(AttemptState::Failed));
    let message = s.engine.phone_view(&s.phone).attempt.unwrap().message;
    assert!(message.contains("password"), "{message}");
}

#[test]
fn a_refused_pass_is_not_sent_again() {
    let s = scene();
    s.allow();
    s.pc.set().refuses = Some("The PC is not at the lock screen.".into());
    assert_eq!(s.unlock(Purpose::Press), Ok(AttemptState::Failed));
    assert_eq!(s.passes(), 1);
    assert_eq!(
        s.engine.log()[0].detail,
        "The PC is not at the lock screen."
    );
}

#[test]
fn an_old_result_is_not_taken_for_this_one() {
    let s = scene();
    s.allow();
    s.pc.set().sign_in.last_result = Some("failed 0xC0000234".into());
    s.pc.set().then = Some(Then::Unlock { written: true });
    s.pc.set().after = Duration::from_secs(20);
    assert_eq!(s.unlock(Purpose::Press), Ok(AttemptState::Unlocked));
}

#[test]
fn an_unlocked_pc_needs_no_pass() {
    let s = scene();
    s.allow();
    s.pc.set().locked = Some(false);
    assert_eq!(s.unlock(Purpose::Press), Ok(AttemptState::Unlocked));
    assert_eq!(s.passes(), 0);
}

#[test]
fn one_try_at_a_time() {
    let s = scene();
    s.allow();
    let (challenge, signature) = s.signed(Purpose::Press);
    s.engine
        .accept(&s.phone, &challenge, &signature, s.now)
        .unwrap();
    assert_eq!(s.unlock(Purpose::Press), Err("busy"));
}

#[test]
fn a_plain_wake_is_written_down_once_and_only_after_a_real_wake() {
    let s = scene();
    assert!(s.engine.note_wake(&s.phone, false, s.now));
    assert!(!s.engine.note_wake(&s.phone, false, s.now));
    assert_eq!(s.last_log(), "Woken from Test phone (not unlocked)");
    s.pc.set().since_wake = None;
    let later = s.now + Duration::from_secs(3600);
    assert!(!s.engine.note_wake(&s.phone, true, later));
    s.pc.set().since_wake = Some(Duration::from_secs(3));
    assert!(s.engine.note_wake(&s.phone, true, later));
    assert_eq!(s.passes(), 0);
}

#[test]
fn lock_now_is_reported_only_when_the_pc_is_locked() {
    let s = scene();
    s.pc.set().locked = Some(false);
    assert_eq!(
        s.engine.lock_from_phone(&s.phone).unwrap_err().code,
        "not_allowed"
    );
    assert_eq!(s.pc.set().locked, Some(false));
    s.allow();
    s.engine.lock_from_phone(&s.phone).unwrap();
    assert_eq!(s.last_log(), "Locked now from Test phone");
    {
        let mut pc = s.pc.set();
        pc.locked = Some(false);
        pc.ignores_lock = true;
    }
    assert!(s.engine.lock_now(THIS_PC).is_err());
    assert_eq!(s.last_log(), "Locked now from Test phone");
}

#[test]
fn removing_it_switches_every_phone_off() {
    let s = scene();
    s.allow();
    s.engine.switch_all_off().unwrap();
    assert!(!s.engine.phone_view(&s.phone).allowed);
    s.allow();
    s.engine.forget(&s.phone.id);
    assert!(!s.engine.phone_view(&s.phone).has_key);
}
