//! Who may ask, and what really happened. The same proof as in Kynthos, with a list only administrators can change.

use crate::store::{Store, WrongTries};
use kynthos_signin_core::events::{Event, Kind};
use kynthos_signin_core::trust::{Trust, TrustedPhone};
use kynthos_unlock::proof::{self, CHALLENGE_LIFE, Challenges, Purpose};
use serde::Serialize;
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{Duration, Instant};

/// The same as in Kynthos.
pub const MAX_WRONG_TRIES: u32 = 5;
/// Challenges for one phone within [`ASKS_WITHIN`].
const MAX_ASKS: usize = 10;
const ASKS_WITHIN: Duration = Duration::from_secs(60);
const WATCH_FOR: Duration = Duration::from_secs(120);
const LOOK_EVERY: Duration = Duration::from_millis(500);

/// The few things asked of Windows. Tests never touch the sign-in screen.
pub trait Pc: Send + Sync {
    /// `None` while Windows does not say, for example early in a start.
    fn somebody_signed_in(&self) -> Option<bool>;
    fn needs_new_password(&self) -> bool;
    /// The last result of the sign-in part, and when.
    fn last_result(&self) -> (Option<String>, Option<u64>);
    fn send_pass(&self) -> Result<(), String>;
    fn wait(&self, time: Duration);
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum AttemptState {
    SigningIn,
    Unlocked,
    Expired,
    Failed,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct Attempt {
    pub id: u64,
    pub state: AttemptState,
    pub message: String,
    #[serde(skip)]
    phone_id: String,
}

/// Field for field what Kynthos answers, plus `poweredOn`.
#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct View {
    pub set_up: bool,
    pub needs_new_password: bool,
    pub allowed: bool,
    pub stopped: bool,
    pub has_key: bool,
    pub locked: Option<bool>,
    pub attempt: Option<Attempt>,
    /// Nobody has signed in since the PC started.
    pub powered_on: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ChallengeView {
    pub challenge: String,
    pub phone_id: String,
    pub expires_in_seconds: u64,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Refusal {
    pub status: u16,
    pub code: &'static str,
    pub text: &'static str,
}

const fn refuse(status: u16, code: &'static str, text: &'static str) -> Refusal {
    Refusal { status, code, text }
}

const STOPPED: Refusal = refuse(
    403,
    "stopped",
    "Too many wrong tries, so unlocking from this phone was turned off. Allow it again on the PC.",
);
const SIGNED_IN: Refusal = refuse(
    409,
    "signed_in",
    "Somebody is signed in on the PC already. Try again in a moment.",
);

struct Inner {
    challenges: Challenges,
    asks: HashMap<String, Vec<Instant>>,
    wrong: WrongTries,
    attempt: Option<Attempt>,
    attempts: u64,
}

pub struct Rules {
    pub trust: Trust,
    pc: Arc<dyn Pc>,
    store: Store,
    inner: Mutex<Inner>,
}

impl Rules {
    pub fn new(trust: Trust, pc: Arc<dyn Pc>, store: Store) -> std::io::Result<Rules> {
        let wrong = store.load()?;
        Ok(Rules {
            trust,
            pc,
            store,
            inner: Mutex::new(Inner {
                challenges: Challenges::default(),
                asks: HashMap::new(),
                wrong,
                attempt: None,
                attempts: 0,
            }),
        })
    }

    fn lock(&self) -> MutexGuard<'_, Inner> {
        self.inner.lock().unwrap_or_else(PoisonError::into_inner)
    }

    pub fn somebody_signed_in(&self) -> Option<bool> {
        self.pc.somebody_signed_in()
    }

    /// The phone a token belongs to. Only hashes are compared, so the time says nothing useful about a token.
    pub fn phone_of(&self, token: &str) -> Option<&TrustedPhone> {
        let hash = proof::to_hex(&Sha256::digest(token.as_bytes()));
        let same = |phone: &&TrustedPhone| phone.token_hash.eq_ignore_ascii_case(&hash);
        self.trust.phones.iter().find(same)
    }

    /// For the owner, who reads it in Kynthos. A full disk must not stop a sign-in.
    fn note(&self, phone: &TrustedPhone, kind: Kind, detail: &str) {
        let _ = self.store.note(Event::now(&phone.name, kind, detail));
    }

    fn is_stopped(inner: &Inner, phone: &TrustedPhone) -> bool {
        let wrong = inner.wrong.0.get(&phone.key);
        wrong.is_some_and(|n| *n >= MAX_WRONG_TRIES)
    }

    pub fn view(&self, phone: &TrustedPhone) -> View {
        let locked = self.pc.somebody_signed_in().map(|somebody| !somebody);
        let needs_new_password = self.pc.needs_new_password();
        let inner = self.lock();
        let stopped = Self::is_stopped(&inner, phone);
        View {
            set_up: true,
            needs_new_password,
            allowed: !stopped,
            stopped,
            has_key: true,
            locked,
            attempt: inner
                .attempt
                .clone()
                .filter(|attempt| attempt.phone_id == phone.id),
            powered_on: locked == Some(true),
        }
    }

    /// Only compares. A new key has to be allowed in Kynthos first, after signing in.
    pub fn knows_key(&self, phone: &TrustedPhone, key: &str) -> View {
        let same = proof::parse_public_key(key).is_some_and(|k| k.eq_ignore_ascii_case(&phone.key));
        let mut view = self.view(phone);
        view.allowed &= same;
        view.has_key = same;
        view
    }

    fn may_ask(&self, inner: &Inner, phone: &TrustedPhone) -> Result<(), Refusal> {
        if Self::is_stopped(inner, phone) {
            return Err(STOPPED);
        }
        match self.pc.somebody_signed_in() {
            Some(false) => {}
            Some(true) => return Err(SIGNED_IN),
            None => {
                return Err(refuse(
                    409,
                    "not_ready",
                    "The PC is still starting. Try again in a moment.",
                ));
            }
        }
        if self.pc.needs_new_password() {
            return Err(refuse(
                409,
                "needs_new_password",
                "The Windows password changed. Set up Wake and unlock again on the PC.",
            ));
        }
        Ok(())
    }

    pub fn challenge(
        &self,
        phone: &TrustedPhone,
        purpose: Purpose,
        now: Instant,
    ) -> Result<ChallengeView, Refusal> {
        let mut inner = self.lock();
        self.may_ask(&inner, phone)?;
        let asks = inner.asks.entry(phone.id.clone()).or_default();
        asks.retain(|at| now.saturating_duration_since(*at) < ASKS_WITHIN);
        if asks.len() >= MAX_ASKS {
            return Err(refuse(429, "too_often", "Too many tries. Wait a minute."));
        }
        asks.push(now);
        Ok(ChallengeView {
            challenge: inner.challenges.issue(&phone.id, purpose, now),
            phone_id: phone.id.clone(),
            expires_in_seconds: CHALLENGE_LIFE.as_secs(),
        })
    }

    /// Checks a signed challenge. `Ok` starts a try that the caller must hand to [`Rules::run`].
    pub fn accept(
        &self,
        phone: &TrustedPhone,
        challenge: &str,
        signature: &str,
        now: Instant,
    ) -> Result<Attempt, Refusal> {
        let mut inner = self.lock();
        self.may_ask(&inner, phone)?;
        let Some(purpose) = inner.challenges.take(&phone.id, challenge, now) else {
            let text = "That took too long. Try again.";
            return Err(refuse(409, "challenge_expired", text));
        };
        let text = proof::message(&self.trust.pc_id, &phone.id, purpose, challenge);
        if !proof::verify(&phone.key, &text, signature) {
            *inner.wrong.0.entry(phone.key.clone()).or_default() += 1;
            // In memory it counts already, also when the disk says no.
            let _ = self.store.save(&inner.wrong);
            let stopped = Self::is_stopped(&inner, phone);
            self.note(
                phone,
                if stopped {
                    Kind::Stopped
                } else {
                    Kind::WrongProof
                },
                "",
            );
            return Err(if stopped {
                STOPPED
            } else {
                let text = "The PC could not confirm this phone. Try again.";
                refuse(403, "bad_proof", text)
            });
        }
        if inner.wrong.0.remove(&phone.key).is_some() {
            let _ = self.store.save(&inner.wrong);
        }
        let running = inner.attempt.as_ref();
        if running.is_some_and(|a| a.state == AttemptState::SigningIn) {
            return Err(refuse(409, "busy", "The PC is already signing in."));
        }
        inner.attempts += 1;
        let attempt = Attempt {
            id: inner.attempts,
            state: AttemptState::SigningIn,
            message: String::new(),
            phone_id: phone.id.clone(),
        };
        inner.attempt = Some(attempt.clone());
        Ok(attempt)
    }

    /// Sends one pass and watches what Windows does with it, for two minutes at most. There is no second try.
    pub fn run(&self, attempt: &Attempt) {
        let (state, message) = self.send_and_watch();
        if let Some(phone) = self.trust.phones.iter().find(|p| p.id == attempt.phone_id) {
            let kind = if state == AttemptState::Unlocked {
                Kind::SignedIn
            } else {
                Kind::Failed
            };
            self.note(phone, kind, &message);
        }
        let mut inner = self.lock();
        if let Some(open) = inner.attempt.as_mut().filter(|a| a.id == attempt.id) {
            open.state = state;
            open.message = message.to_owned();
        }
    }

    fn send_and_watch(&self) -> (AttemptState, String) {
        let before = self.pc.last_result().1;
        if let Err(why) = self.pc.send_pass() {
            return (AttemptState::Failed, why);
        }
        let mut waited = Duration::ZERO;
        while waited < WATCH_FOR {
            // The session is the truth. The written result only adds why.
            if self.pc.somebody_signed_in() == Some(true) {
                return (AttemptState::Unlocked, String::new());
            }
            let (result, at) = self.pc.last_result();
            if at.is_some() && at != before && result.as_deref().is_some_and(|r| r != "signed_in") {
                let text = if self.pc.needs_new_password() {
                    "Windows did not take the saved password. Set up Wake and unlock again on the PC."
                } else {
                    "Windows did not let this account sign in. Sign in on the PC once."
                };
                return (AttemptState::Failed, text.into());
            }
            self.pc.wait(LOOK_EVERY);
            waited += LOOK_EVERY;
        }
        let text = "Took longer than 2 minutes, so nobody was signed in.";
        (AttemptState::Expired, text.into())
    }
}
