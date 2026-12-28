//! The rules of Wake and unlock: who may ask, when it counts, and what really happened.

use super::machine::{Machine, PowerOnPhone, SignIn};
use super::proof::{self, CHALLENGE_LIFE, Challenges, Purpose};
use super::store::{Files, LogEntry, LogKind, MAX_BAD_PROOFS, Phone, Phones, push_log};
use crate::auth::{DeviceRole, PairedDevice};
use crate::playtime::model::format_local;
use axum::http::StatusCode;
use chrono::Local;
use serde::Serialize;
use specta::Type;
use std::collections::HashMap;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

/// How long after a wake the phone that sent it may unlock.
pub const WAKE_WINDOW: Duration = Duration::from_secs(120);
/// How long Kynthos watches for the unlock. Windows forgets the pass after 120 seconds.
const WATCH_FOR: Duration = Duration::from_secs(122);
const LOOK_EVERY: Duration = Duration::from_millis(250);
/// After this long the phone suggests pressing a key on the PC.
const KEY_HINT_AFTER: Duration = Duration::from_secs(8);
/// How long to wait for the lock screen after Lock now.
const LOCK_WITHIN: Duration = Duration::from_secs(4);
/// At most this many requests that lead to an unlock, per phone and minute.
const MAX_ASKS: usize = 10;
const ASKS_WITHIN: Duration = Duration::from_secs(60);

pub const THIS_PC: &str = "This PC";

/// Why something was not done: a short code for the app and a plain sentence for the person.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Refusal {
    pub status: StatusCode,
    pub code: &'static str,
    pub text: String,
}

fn refuse(status: StatusCode, code: &'static str, text: impl Into<String>) -> Refusal {
    Refusal {
        status,
        code,
        text: text.into(),
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum AttemptState {
    SigningIn,
    Unlocked,
    /// Windows or the sign-in part said no.
    Failed,
    /// Nothing happened before the pass ran out.
    Expired,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Attempt {
    pub id: u64,
    pub state: AttemptState,
    /// Plain words for the person; empty while all is well.
    pub message: String,
    #[serde(skip)]
    phone_id: String,
}

/// What a phone sees.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PhoneView {
    pub set_up: bool,
    pub needs_new_password: bool,
    pub allowed: bool,
    /// Switched off after too many wrong tries.
    pub stopped: bool,
    pub has_key: bool,
    /// `null` when Windows does not say.
    pub locked: Option<bool>,
    /// This phone's last try since Kynthos started.
    pub attempt: Option<Attempt>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ChallengeView {
    pub challenge: String,
    pub phone_id: String,
    pub expires_in_seconds: u64,
}

/// One phone on the PC's own page.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct PhoneRow {
    pub id: String,
    pub name: String,
    pub paired_at: String,
    pub allowed: bool,
    pub stopped: bool,
    /// The number both screens show; `null` until the phone sent its key.
    pub check_number: Option<String>,
    /// Also does the first sign-in after a start.
    pub power_on: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct PcView {
    pub set_up: bool,
    pub partial: bool,
    pub needs_new_password: bool,
    /// Why it cannot be turned on in the folder Kynthos is in, in plain words.
    pub folder_problem: Option<String>,
    pub phones: Vec<PhoneRow>,
    /// After power-on, also away from home.
    pub power_on_away: bool,
    /// Phones that can still do the first sign-in but should not.
    pub power_on_left: Vec<String>,
    pub log: Vec<LogEntry>,
}

#[derive(Default)]
struct Inner {
    phones: Phones,
    log: Vec<LogEntry>,
    challenges: Challenges,
    asks: HashMap<String, Vec<Instant>>,
    wakes_logged: HashMap<String, Instant>,
    attempt: Option<Attempt>,
    attempts: u64,
}

pub struct Engine {
    pc_id: String,
    machine: Arc<dyn Machine>,
    files: Files,
    inner: Mutex<Inner>,
}

impl Engine {
    pub fn new(pc_id: String, machine: Arc<dyn Machine>, files: Files) -> Self {
        let (phones, log) = files.load();
        Self {
            pc_id,
            machine,
            files,
            inner: Mutex::new(Inner {
                phones,
                log,
                ..Inner::default()
            }),
        }
    }

    fn lock_inner(&self) -> MutexGuard<'_, Inner> {
        self.inner.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn sign_in(&self) -> SignIn {
        self.machine.sign_in()
    }

    pub fn folder_problem(&self) -> Option<String> {
        self.machine.folder_problem()
    }

    fn write_log(&self, inner: &mut Inner, device: &str, kind: LogKind, text: &str, detail: &str) {
        push_log(
            &mut inner.log,
            LogEntry {
                at: format_local(Local::now()),
                device: device.to_string(),
                text: text.to_string(),
                kind,
                detail: detail.to_string(),
            },
        );
        // The file says why by itself (`store::save`); an unlock must not depend on the log.
        let _ = self.files.save_log(&inner.log);
    }

    pub fn log(&self) -> Vec<LogEntry> {
        let events = self.machine.sign_in().power_on.unwrap_or_default().events;
        with_events(&self.lock_inner().log, events)
    }

    // ------------------------------------------------------------ the phone

    pub fn phone_view(&self, device: &PairedDevice) -> PhoneView {
        let sign_in = self.machine.sign_in();
        let locked = self.machine.locked();
        let inner = self.lock_inner();
        let phone = inner.phones.get(&device.id).cloned().unwrap_or_default();
        PhoneView {
            set_up: sign_in.installed,
            needs_new_password: sign_in.needs_new_password,
            allowed: phone.allowed && phone.key.is_some(),
            stopped: phone.stopped,
            has_key: phone.key.is_some(),
            locked,
            attempt: inner.attempt.clone().filter(|a| a.phone_id == device.id),
        }
    }

    /// Counts one ask of this phone; false when it asks too often.
    fn may_ask(inner: &mut Inner, phone_id: &str, now: Instant) -> bool {
        let asks = inner.asks.entry(phone_id.to_string()).or_default();
        asks.retain(|t| now.saturating_duration_since(*t) < ASKS_WITHIN);
        if asks.len() >= MAX_ASKS {
            return false;
        }
        asks.push(now);
        true
    }

    /// Keeps the phone's public key. It is worth nothing until the owner turns the phone's switch on
    /// here, and a different key turns that switch off again.
    pub fn register_key(
        &self,
        device: &PairedDevice,
        key_hex: &str,
        now: Instant,
    ) -> Result<(), Refusal> {
        phones_only(device)?;
        let key = proof::parse_public_key(key_hex).ok_or_else(|| {
            refuse(
                StatusCode::BAD_REQUEST,
                "bad_key",
                "The PC did not understand this phone's key.",
            )
        })?;
        let mut inner = self.lock_inner();
        if inner.phones.get(&device.id).and_then(|p| p.key.as_ref()) == Some(&key) {
            return Ok(());
        }
        if !Self::may_ask(&mut inner, &device.id, now) {
            return Err(too_often());
        }
        let was_allowed = inner.phones.get(&device.id).is_some_and(|p| p.allowed);
        // A phone that was stopped stays stopped: only the owner's switch on this PC ends that.
        let stopped = inner.phones.get(&device.id).is_some_and(|p| p.stopped);
        inner.phones.insert(
            device.id.clone(),
            Phone {
                key: Some(key),
                stopped,
                ..Phone::default()
            },
        );
        if was_allowed {
            self.write_log(
                &mut inner,
                &device.name,
                LogKind::Warn,
                &format!("{} has a new key and was switched off", device.name),
                "This happens when its fingerprints change. Allow it again on the PC.",
            );
        }
        self.files.save_phones(&inner.phones).map_err(not_saved)
    }

    /// The checks that come before any proof.
    fn may_unlock(
        &self,
        inner: &Inner,
        device: &PairedDevice,
        sign_in: &SignIn,
    ) -> Result<String, Refusal> {
        phones_only(device)?;
        if !sign_in.installed {
            return Err(refuse(
                StatusCode::CONFLICT,
                "not_set_up",
                "Unlock is not set up on this PC.",
            ));
        }
        if sign_in.needs_new_password {
            return Err(refuse(
                StatusCode::CONFLICT,
                "needs_new_password",
                "The Windows password changed. Set up Wake and unlock again on the PC.",
            ));
        }
        let phone = inner.phones.get(&device.id);
        if phone.is_some_and(|p| p.stopped) {
            return Err(refuse(
                StatusCode::FORBIDDEN,
                "stopped",
                "Too many wrong tries, so unlocking from this phone was turned off. Allow it again on the PC.",
            ));
        }
        phone
            .filter(|p| p.allowed)
            .and_then(|p| p.key.clone())
            .ok_or_else(|| {
                refuse(
                    StatusCode::FORBIDDEN,
                    "not_allowed",
                    "This phone is not allowed to unlock.",
                )
            })
    }

    pub fn challenge(
        &self,
        device: &PairedDevice,
        purpose: Purpose,
        now: Instant,
    ) -> Result<ChallengeView, Refusal> {
        let sign_in = self.machine.sign_in();
        let mut inner = self.lock_inner();
        self.may_unlock(&inner, device, &sign_in)?;
        if !Self::may_ask(&mut inner, &device.id, now) {
            return Err(too_often());
        }
        Ok(ChallengeView {
            challenge: inner.challenges.issue(&device.id, purpose, now),
            phone_id: device.id.clone(),
            expires_in_seconds: CHALLENGE_LIFE.as_secs(),
        })
    }

    /// Checks a signed challenge. `Ok` starts a try that the caller must hand to [`Engine::run`].
    pub fn accept(
        &self,
        device: &PairedDevice,
        challenge: &str,
        signature_hex: &str,
        now: Instant,
    ) -> Result<(Attempt, Purpose), Refusal> {
        let sign_in = self.machine.sign_in();
        let mut inner = self.lock_inner();
        let key = self.may_unlock(&inner, device, &sign_in)?;
        let Some(purpose) = inner.challenges.take(&device.id, challenge, now) else {
            return Err(refuse(
                StatusCode::CONFLICT,
                "challenge_expired",
                "That took too long. Try again.",
            ));
        };
        let text = proof::message(&self.pc_id, &device.id, purpose, challenge);
        if !proof::verify(&key, &text, signature_hex) {
            return Err(self.count_bad_proof(&mut inner, device));
        }
        if let Some(phone) = inner.phones.get_mut(&device.id)
            && phone.bad_proofs > 0
        {
            phone.bad_proofs = 0;
            self.files.save_phones(&inner.phones).map_err(not_saved)?;
        }
        if inner
            .attempt
            .as_ref()
            .is_some_and(|a| a.state == AttemptState::SigningIn)
        {
            return Err(refuse(
                StatusCode::CONFLICT,
                "busy",
                "The PC is already signing in.",
            ));
        }
        if purpose == Purpose::Wake
            && self
                .machine
                .since_wake()
                .is_none_or(|ago| ago > WAKE_WINDOW)
        {
            self.write_log(
                &mut inner,
                &device.name,
                LogKind::Bad,
                "Pass expired: not unlocked",
                "The phone asked more than 2 minutes after the PC woke up, so Windows stayed locked.",
            );
            return Err(refuse(
                StatusCode::CONFLICT,
                "too_late",
                "The PC woke up more than 2 minutes ago. Press Unlock to try again.",
            ));
        }
        inner.attempts += 1;
        let already = self.machine.locked() == Some(false);
        let attempt = Attempt {
            id: inner.attempts,
            state: if already {
                AttemptState::Unlocked
            } else {
                AttemptState::SigningIn
            },
            message: if already {
                "The PC was already unlocked.".into()
            } else {
                String::new()
            },
            phone_id: device.id.clone(),
        };
        inner.attempt = Some(attempt.clone());
        Ok((attempt, purpose))
    }

    fn count_bad_proof(&self, inner: &mut Inner, device: &PairedDevice) -> Refusal {
        let stopped = {
            let phone = inner.phones.entry(device.id.clone()).or_default();
            phone.bad_proofs += 1;
            if phone.bad_proofs >= MAX_BAD_PROOFS {
                phone.allowed = false;
                phone.stopped = true;
            }
            phone.stopped
        };
        // In memory it already counts; a failed save is logged by the store.
        let _ = self.files.save_phones(&inner.phones);
        let detail = if stopped {
            "Too many wrong tries: this phone was switched off. Allow it again on the PC."
        } else {
            "The proof from this phone was not right."
        };
        self.write_log(
            inner,
            &device.name,
            LogKind::Bad,
            &format!("Unlock refused for {}", device.name),
            detail,
        );
        refuse(
            StatusCode::FORBIDDEN,
            if stopped { "stopped" } else { "bad_proof" },
            if stopped {
                "Too many wrong tries, so unlocking from this phone was turned off. Allow it again on the PC."
            } else {
                "The PC could not confirm this phone. Try again."
            },
        )
    }

    fn set_attempt(&self, id: u64, state: AttemptState, message: &str) {
        let mut inner = self.lock_inner();
        if let Some(attempt) = inner.attempt.as_mut().filter(|a| a.id == id) {
            attempt.state = state;
            attempt.message = message.to_string();
        }
    }

    /// Sends one pass and watches what Windows does with it. Blocks for up to two minutes. There is no
    /// second try: the person asks again.
    pub fn run(&self, attempt: &Attempt, purpose: Purpose, device_name: &str) {
        if attempt.state != AttemptState::SigningIn {
            return;
        }
        let (state, message) = self.send_and_watch(attempt.id);
        let woken = purpose == Purpose::Wake;
        let (kind, text) = match (state, woken) {
            (AttemptState::Unlocked, true) => (
                LogKind::Ok,
                format!("Woken and unlocked from {device_name}"),
            ),
            (AttemptState::Unlocked, false) => {
                (LogKind::Ok, format!("Unlocked from {device_name}"))
            }
            (AttemptState::Expired, _) => (LogKind::Bad, "Pass expired: not unlocked".to_string()),
            _ => (
                LogKind::Bad,
                format!("Not unlocked: {device_name} asked, Windows stayed locked"),
            ),
        };
        self.set_attempt(attempt.id, state, &message);
        self.write_log(&mut self.lock_inner(), device_name, kind, &text, &message);
    }

    fn send_and_watch(&self, id: u64) -> (AttemptState, String) {
        let before = self.machine.sign_in().last_result_at;
        if let Err(why) = self.machine.send_pass() {
            return (AttemptState::Failed, why);
        }
        let mut waited = Duration::ZERO;
        let mut hinted = false;
        while waited < WATCH_FOR {
            let now = self.machine.sign_in();
            let answer = now
                .last_result
                .filter(|_| now.last_result_at.is_some() && now.last_result_at != before);
            // The session is the truth. The written result only adds why.
            if self.machine.locked() == Some(false) {
                let detail = if answer.as_deref() == Some("signed_in") {
                    "One-time pass used and removed."
                } else {
                    "Windows unlocked while the one-time pass was waiting."
                };
                return (AttemptState::Unlocked, detail.into());
            }
            match answer.as_deref() {
                Some("signed_in") | None => {}
                Some(no) if no.starts_with("password_rejected") => {
                    return (
                        AttemptState::Failed,
                        "Windows did not take the saved password. Set up Wake and unlock again on the PC."
                            .into(),
                    );
                }
                Some(_) => {
                    return (
                        AttemptState::Failed,
                        "Windows did not let this account sign in. Sign in on the PC once.".into(),
                    );
                }
            }
            if !hinted && waited >= KEY_HINT_AFTER {
                hinted = true;
                self.set_attempt(
                    id,
                    AttemptState::SigningIn,
                    "Still waiting for Windows. Press any key on the PC if you are near it.",
                );
            }
            self.machine.wait(LOOK_EVERY);
            waited += LOOK_EVERY;
        }
        (
            AttemptState::Expired,
            "Took longer than 2 minutes, so Windows stayed locked.".into(),
        )
    }

    /// The phone says it woke the PC without unlocking it. Written down only when the PC really just
    /// woke up, and once per wake.
    pub fn note_wake(&self, device: &PairedDevice, got_home: bool, now: Instant) -> bool {
        if device.role != DeviceRole::Phone {
            return false;
        }
        let Some(ago) = self.machine.since_wake().filter(|ago| *ago <= WAKE_WINDOW) else {
            return false;
        };
        let mut inner = self.lock_inner();
        let this_wake = now.checked_sub(ago).unwrap_or(now);
        if inner
            .wakes_logged
            .get(&device.id)
            .is_some_and(|logged| *logged >= this_wake)
        {
            return false;
        }
        inner.wakes_logged.insert(device.id.clone(), now);
        let detail = if got_home {
            "The phone got home. The Windows lock screen stayed up."
        } else {
            "Plain Wake was used. The Windows lock screen stayed up."
        };
        self.write_log(
            &mut inner,
            &device.name,
            LogKind::Warn,
            &format!("Woken from {} (not unlocked)", device.name),
            detail,
        );
        true
    }

    /// Lock now from a phone that may unlock.
    pub fn lock_from_phone(&self, device: &PairedDevice) -> Result<(), Refusal> {
        phones_only(device)?;
        let allowed = self
            .lock_inner()
            .phones
            .get(&device.id)
            .is_some_and(|p| p.allowed);
        if !allowed {
            return Err(refuse(
                StatusCode::FORBIDDEN,
                "not_allowed",
                "Allow this phone on the PC first: Setup and health, Wake and unlock.",
            ));
        }
        self.lock_now(&device.name)
            .map_err(|text| refuse(StatusCode::INTERNAL_SERVER_ERROR, "not_locked", text))
    }

    /// Locks the PC and says so only once Windows really is locked. Blocks for up to four seconds.
    pub fn lock_now(&self, who: &str) -> Result<(), String> {
        self.machine.lock()?;
        let mut waited = Duration::ZERO;
        while self.machine.locked() != Some(true) {
            if waited >= LOCK_WITHIN {
                return Err("The PC did not lock. Try again.".into());
            }
            self.machine.wait(LOOK_EVERY);
            waited += LOOK_EVERY;
        }
        let (text, detail) = if who == THIS_PC {
            (
                "Locked now from this PC".to_string(),
                "Lock now was used in the PC app.",
            )
        } else {
            (
                format!("Locked now from {who}"),
                "Lock now was used on the phone.",
            )
        };
        self.write_log(&mut self.lock_inner(), who, LogKind::Warn, &text, detail);
        Ok(())
    }

    // ------------------------------------------------------------ this PC

    pub fn pc_view(&self, devices: &[PairedDevice]) -> PcView {
        let sign_in = self.machine.sign_in();
        let folder_problem = if sign_in.installed {
            None
        } else {
            self.machine.folder_problem()
        };
        let inner = self.lock_inner();
        let list = sign_in.power_on.unwrap_or_default();
        let listed = |id: &str| list.phones.iter().any(|p| p.id == id);
        let wanted = |p: &PowerOnPhone| {
            let paired = devices
                .iter()
                .any(|d| d.id == p.id && d.role == DeviceRole::Phone);
            let phone = inner.phones.get(&p.id).filter(|phone| phone.allowed);
            let key = phone.and_then(|phone| phone.key.as_deref());
            paired && key.is_some_and(|key| proof::check_number(key) == p.number)
        };
        PcView {
            set_up: sign_in.installed,
            partial: sign_in.partial,
            needs_new_password: sign_in.needs_new_password,
            folder_problem,
            phones: devices
                .iter()
                .filter(|d| d.role == DeviceRole::Phone && !d.is_guest())
                .map(|d| {
                    let phone = inner.phones.get(&d.id).cloned().unwrap_or_default();
                    PhoneRow {
                        id: d.id.clone(),
                        name: d.name.clone(),
                        paired_at: format_local(d.paired_at.with_timezone(&Local)),
                        allowed: phone.allowed,
                        stopped: phone.stopped,
                        check_number: phone.key.as_deref().map(proof::check_number),
                        power_on: listed(&d.id),
                    }
                })
                .collect(),
            power_on_away: list.away,
            power_on_left: list
                .phones
                .iter()
                .filter(|p| !wanted(p))
                .map(|p| p.name.clone())
                .collect(),
            log: with_events(&inner.log, list.events),
        }
    }

    /// The owner's switch. `check_number` is the one on the owner's screen: when the phone's key
    /// changed meanwhile, nothing is allowed.
    pub fn set_allowed(
        &self,
        device: &PairedDevice,
        allowed: bool,
        check_number: Option<&str>,
    ) -> Result<(), String> {
        if !allowed {
            return self.switch_off(|id| id == device.id);
        }
        if device.is_guest() {
            return Err("A guest pass can never unlock this PC.".into());
        }
        if device.role != DeviceRole::Phone {
            return Err("Only a phone can unlock this PC.".into());
        }
        if !self.machine.sign_in().installed {
            return Err("Turn on Wake and unlock first.".into());
        }
        let mut inner = self.lock_inner();
        let before = inner.phones.get(&device.id).cloned().unwrap_or_default();
        let Some(key) = before.key.clone() else {
            return Err(format!(
                "Tap Wake and unlock on {} once, then turn this on.",
                device.name
            ));
        };
        if check_number != Some(proof::check_number(&key).as_str()) {
            return Err("The check number of this phone just changed. Compare it again.".into());
        }
        inner.phones.insert(
            device.id.clone(),
            Phone {
                allowed: true,
                key: Some(key),
                ..Phone::default()
            },
        );
        self.files.save_phones(&inner.phones).inspect_err(|_| {
            inner.phones.insert(device.id.clone(), before);
        })
    }

    fn switch_off(&self, which: impl Fn(&str) -> bool) -> Result<(), String> {
        let mut inner = self.lock_inner();
        for (_, phone) in inner.phones.iter_mut().filter(|(id, _)| which(id)) {
            phone.allowed = false;
        }
        self.files.save_phones(&inner.phones)
    }

    /// Before Wake and unlock is removed: no phone keeps its switch.
    pub fn switch_all_off(&self) -> Result<(), String> {
        self.switch_off(|_| true)
    }

    /// The key of a phone that may unlock now.
    pub fn allowed_key(&self, device_id: &str) -> Option<String> {
        let inner = self.lock_inner();
        let phone = inner.phones.get(device_id).filter(|p| p.allowed)?;
        phone.key.clone()
    }

    /// The device was removed, or is a TV now.
    pub fn forget(&self, device_id: &str) {
        let mut inner = self.lock_inner();
        if inner.phones.remove(device_id).is_some() {
            // Logged by the store; the id is never given to another device.
            let _ = self.files.save_phones(&inner.phones);
        }
    }
}

/// Both lists in one, newest first.
fn with_events(log: &[LogEntry], events: Vec<LogEntry>) -> Vec<LogEntry> {
    let mut all = events;
    all.extend_from_slice(log);
    all.sort_by_key(|e| std::cmp::Reverse(chrono::DateTime::parse_from_rfc3339(&e.at).ok()));
    all.truncate(super::store::LOG_MAX);
    all
}

fn phones_only(device: &PairedDevice) -> Result<(), Refusal> {
    if device.role == DeviceRole::Phone && !device.is_guest() {
        return Ok(());
    }
    Err(refuse(
        StatusCode::FORBIDDEN,
        "phones_only",
        "Only a phone can unlock this PC.",
    ))
}

fn too_often() -> Refusal {
    refuse(
        StatusCode::TOO_MANY_REQUESTS,
        "too_often",
        "Too many tries. Wait a minute and try again.",
    )
}

fn not_saved(text: String) -> Refusal {
    refuse(StatusCode::INTERNAL_SERVER_ERROR, "not_saved", text)
}
