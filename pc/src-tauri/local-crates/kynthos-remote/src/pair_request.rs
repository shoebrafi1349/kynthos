//! `POST /pair/request` and `GET /pair/request/{id}`: a device asks the PC to allow it
//! ("Allow Galaxy S24?"). Memory only.
//!
//! The rules (docs/family-edition-http.md):
//! * Requests are accepted only while the person has "Connect a device" open on the PC (a pairing
//!   session, that is a live pairing code).
//! * Both sides show the same number (6 digits in the request flow, see `pair_number`); the person
//!   compares them and clicks Allow, or types the device's number on the PC. The PC decides the
//!   role (phone or TV), never the device.
//! * At most `MAX_WAITING` revealed requests wait at once, one per address, and each lives 2
//!   minutes from its reveal.
//! * The token stays available to polls with the right nonce until the request is purged (about
//!   10 minutes after it expired), so a dropped reply does not strand the device. A token that was
//!   approved but never fetched at all is withdrawn (the device is removed again) so the device
//!   can simply ask again.
//! * Pairing v2 (docs/pairing-v2-spec.md): the device sends only a commit to its nonce, the PC
//!   answers with `pcRandom`, and the device then reveals the nonce. A request is invisible to the
//!   person (no list entry, no event, no Allow) until the reveal checked out.
//! * Pairing v2.1: an unrevealed request lives 15 seconds, and abandoning requests costs strikes
//!   (see `pair_abuse`).

use crate::auth::{DeviceAccess, DeviceRole, PairedDevice};
use crate::pair_abuse::{
    AbuseLedger, MAX_UNREVEALED, MAX_UNREVEALED_PER_ADDRESS, Refusal, UNREVEALED_SECONDS,
    clean_display_name,
};
use crate::pair_codes::constant_time_eq;
use crate::pair_number::{
    clean_number, commit_hex, is_v2_number_shape, pairing_number, pairing_number_v2, valid_commit,
};
use crate::pair_state::{
    ClientIp, FromHome, LanFp, PairState, error_with_reason, home_only, parse_body,
    too_many_because,
};
use axum::{
    Json, Router,
    body::Bytes,
    extract::{FromRef, Path, Query, State},
    http::StatusCode,
    response::{IntoResponse, Response},
    routing::{get, post},
};
use chrono::{DateTime, Duration, Utc};
use rand::Rng;
use serde::{Deserialize, Serialize};
use std::net::IpAddr;

/// How long a revealed request waits for the person at the PC.
pub const REQUEST_SECONDS: i64 = 120;
/// Revealed requests waiting at once, over all devices.
pub const MAX_WAITING: usize = 5;
/// Approved requests are kept this long so a late poll still gets its token.
const KEEP_FINISHED_MINUTES: i64 = 10;
/// Requests that were not approved are forgotten this long after they ended.
const KEEP_UNAPPROVED_MINUTES: i64 = 2;
/// Source key for numbers typed on the PC itself (no network address), for the guess limiter.
const LOCAL_TYPING: IpAddr = IpAddr::V4(std::net::Ipv4Addr::UNSPECIFIED);
/// An approved request whose token was not fetched within this long is withdrawn.
const TOKEN_GRACE_SECONDS: i64 = 180;

/// Repeat polls get the token only this long after the approval.
fn token_window() -> Duration {
    Duration::seconds(TOKEN_GRACE_SECONDS)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ReqState {
    Pending,
    Approved,
    Denied,
    Expired,
}

impl ReqState {
    pub fn label(self) -> &'static str {
        match self {
            ReqState::Pending => "pending",
            ReqState::Approved => "approved",
            ReqState::Denied => "denied",
            ReqState::Expired => "expired",
        }
    }
}

#[derive(Debug, Clone)]
pub struct PairRequest {
    pub id: String,
    /// Empty until a v2 request is revealed.
    nonce: String,
    /// v2 only: the device's commit to its nonce.
    commit: Option<String>,
    /// v2 only: 16 random bytes (32 hex) the PC chose after it saw the commit.
    pc_random: String,
    /// False for a v2 request until its reveal checked out. Code-flow requests start revealed.
    revealed: bool,
    /// Certificate fingerprint of the listener the request came in on ("" when not TLS).
    fp: String,
    pub device_name: String,
    /// What the device says it is. Shown to the person; never decides the role.
    pub kind: DeviceRole,
    pub ip: IpAddr,
    /// The PC's pairing code this device typed or scanned (home network `/pair`).
    session_code: Option<String>,
    /// The role of that code (set by the PC when the code was made).
    forced_role: Option<DeviceRole>,
    /// The number both sides show.
    pub number: String,
    pub created: DateTime<Utc>,
    pub expires_at: DateTime<Utc>,
    pub state: ReqState,
    /// When the request stopped waiting (any end but approval); `None` while it waits.
    ended: Option<DateTime<Utc>>,
    /// Handed out to every poll with the right nonce, until the request is purged. A reply the
    /// device never received must not leave it stranded.
    token: Option<String>,
    /// A poll with the right nonce has seen the token at least once.
    token_fetched: bool,
    approved_at: Option<DateTime<Utc>>,
    device: Option<PairedDevice>,
    /// What the device says it is (`phone` or `tv`, the app variant). Only used to pick the
    /// first role; the PC role and the person's choice are not affected.
    variant: Option<String>,
    /// Asked while a guest code was open: it can only become a guest, until this moment.
    guest_until: Option<DateTime<Utc>>,
}

impl PairRequest {
    /// How the request arrived: with the PC's code, or by picking the PC.
    pub fn source(&self) -> &'static str {
        if self.session_code.is_some() {
            "code"
        } else {
            "request"
        }
    }

    /// The role that was fixed by the pairing code, if any.
    pub fn forced_role(&self) -> Option<DeviceRole> {
        self.forced_role
    }

    /// v2: the 32 hex characters the PC chose for this request (empty for the code flow).
    pub fn pc_random(&self) -> &str {
        &self.pc_random
    }

    /// `Tv` when the device reported the TV app variant. A TV app is a TV, so it never gets the
    /// phone role by default (the person's explicit choice still wins). A phone variant says
    /// nothing: the code, the session or the dialog decide.
    pub fn reported_tv_role(&self) -> Option<DeviceRole> {
        (self.variant.as_deref() == Some("tv")).then_some(DeviceRole::Tv)
    }

    /// The role the PC would give without an explicit choice, for the prompt.
    fn default_role(&self, suggested: DeviceRole) -> DeviceRole {
        self.reported_tv_role()
            .or(self.forced_role)
            .unwrap_or(suggested)
    }
    /// Whether the person may see it (always true for the code flow).
    pub fn is_revealed(&self) -> bool {
        self.revealed
    }
}

#[derive(Debug, PartialEq, Eq)]
pub enum RequestError {
    TooManyWaiting,
    NotFound,
    NotPending,
    Ambiguous,
    NumberMismatch,
    SessionClosed,
    /// A v2 request that has not revealed its nonce yet cannot be allowed.
    NotRevealed,
    /// No waiting device shows the number the person typed.
    NoMatch,
    /// Too many wrong numbers typed on the PC in a minute.
    TooManyGuesses,
    /// The device says it is a TV, but a phone was expected: the person has to choose.
    RoleNeeded,
    /// Three unfinished tries from this address: blocked, with the seconds to wait.
    Blocked(u64),
    /// The person just denied this address: paused, with the seconds to wait.
    Cooldown(u64),
    /// Too many new requests this minute: seconds to wait.
    TooFast(u64),
    /// A guest pass asked for from outside the home network.
    HomeOnly,
}

impl From<Refusal> for RequestError {
    fn from(r: Refusal) -> Self {
        match r {
            Refusal::Blocked(s) => RequestError::Blocked(s),
            Refusal::Cooldown(s) => RequestError::Cooldown(s),
            Refusal::TooFast(s) => RequestError::TooFast(s),
        }
    }
}

/// What `reveal` found.
#[derive(Debug)]
pub enum Reveal {
    /// First good reveal: the request is now visible.
    Revealed(PairRequest),
    /// A repeated reveal: nothing changed.
    Again(PairRequest),
    /// The nonce does not match the commit; the request is denied.
    Bad,
    /// Unknown id, or a request that is not in the commit state.
    NotFound,
    /// The nonce is right but all visible waiting places are taken.
    Full,
}

impl RequestError {
    /// Seconds to put in `Retry-After` when this refusal is sent as a 429.
    pub fn retry_after_secs(&self) -> u64 {
        match self {
            RequestError::Blocked(s) | RequestError::Cooldown(s) | RequestError::TooFast(s) => *s,
            _ => 30,
        }
    }

    pub fn message(&self) -> &'static str {
        match self {
            RequestError::RoleNeeded => {
                "This device says it is a TV. Choose whether it is a TV or a phone, then allow it."
            }
            RequestError::TooManyWaiting => "Too many devices are waiting. Try again in a moment.",
            RequestError::NotFound => "No device is waiting for that.",
            RequestError::NotPending => "That request is no longer waiting.",
            RequestError::Ambiguous => {
                "More than one device shows that number. Use Allow on the prompt instead."
            }
            RequestError::NoMatch => "No device is showing that number.",
            RequestError::TooManyGuesses => "Too many wrong numbers. Wait a minute and try again.",
            RequestError::Blocked(_) => {
                "Too many unfinished tries from this device. Wait a few minutes and try again."
            }
            RequestError::Cooldown(_) | RequestError::TooFast(_) => {
                "Too many tries. Wait a minute and try again."
            }
            RequestError::NumberMismatch => {
                "That is not the number Kynthos showed for this device. Look at the screen again."
            }
            RequestError::SessionClosed => {
                "Connect a device is not open in the Kynthos app any more. Open it again and ask the device to retry."
            }
            RequestError::HomeOnly => "A guest pass only works on the home Wi-Fi.",
            RequestError::NotRevealed => "That device has not finished asking yet.",
        }
    }
}

/// What a poll returns.
#[derive(Debug, Clone)]
pub struct PollView {
    pub state: ReqState,
    pub expires_in_seconds: i64,
    pub token: Option<String>,
    pub device: Option<PairedDevice>,
}

/// What the PC's screen shows for a waiting request.
#[derive(Debug, Clone, Serialize, specta::Type)]
#[serde(rename_all = "camelCase")]
pub struct PendingPairRequest {
    pub request_id: String,
    pub device_name: String,
    pub device_kind: String,
    pub from_ip: String,
    pub expires_at: String,
    /// The number to compare with the device: 6 digits, the only length the Allow screen takes.
    pub number: String,
    /// "request" (picked this PC) or "code" (typed or scanned the PC's code).
    pub source: String,
    /// The role the PC would give: the open session's, else "tv".
    pub role: String,
    /// When the guest pass would end; absent for a device that stays.
    pub guest_until: Option<String>,
}

/// Everything `create` needs.
pub struct NewRequest<'a> {
    pub now: DateTime<Utc>,
    pub ip: IpAddr,
    pub device_name: &'a str,
    pub kind: DeviceRole,
    pub nonce: &'a str,
    pub session: Option<(String, DeviceRole)>,
    /// Certificate fingerprint of the listener the request came in on ("" when not TLS).
    pub fp: &'a str,
    /// v2 request flow: the device's commit. `None` for the code flow (v1 number, no reveal).
    pub commit: Option<&'a str>,
}

#[derive(Debug, Default)]
pub struct PairRequests {
    items: Vec<PairRequest>,
    abuse: AbuseLedger,
    /// Devices that started pairing and did not finish, waiting to be announced to the screen.
    abandoned: Vec<(IpAddr, DateTime<Utc>)>,
}

fn random_hex(bytes: usize) -> String {
    let mut buf = vec![0u8; bytes];
    rand::rng().fill(&mut buf[..]);
    buf.iter().map(|b| format!("{b:02x}")).collect()
}

fn role_label(role: DeviceRole) -> &'static str {
    match role {
        DeviceRole::Phone => "phone",
        DeviceRole::Tv => "tv",
    }
}

impl PairRequests {
    /// Marks waiting requests that ran out as expired. Any v2 request that ran out, revealed (the
    /// person saw it and never answered) or not, is a strike against its address and an
    /// "abandoned" notice. A request that was approved or denied never gets here.
    fn expire_waiting(&mut self, now: DateTime<Utc>) {
        let mut ran_out = Vec::new();
        for r in &mut self.items {
            if r.state == ReqState::Pending && now > r.expires_at {
                r.state = ReqState::Expired;
                r.ended = Some(r.expires_at);
                if r.commit.is_some() {
                    ran_out.push((r.ip, r.expires_at));
                }
            }
        }
        for (ip, at) in ran_out {
            self.abuse.strike(ip, at);
            self.note_abandoned(ip, at);
        }
    }

    fn note_abandoned(&mut self, ip: IpAddr, at: DateTime<Utc>) {
        if self.abuse.should_notice(ip, at) {
            self.abandoned.push((ip, at));
        }
    }

    /// Addresses that started pairing and did not finish since the last call (once per address
    /// per ten minutes), with the time it was noticed.
    pub fn take_abandoned(&mut self) -> Vec<(IpAddr, DateTime<Utc>)> {
        std::mem::take(&mut self.abandoned)
    }

    /// Expires and forgets what is due; the timer calls this so notices do not wait for a request.
    pub fn housekeeping(&mut self, now: DateTime<Utc>) {
        self.tidy(now);
    }

    fn tidy(&mut self, now: DateTime<Utc>) {
        self.expire_waiting(now);
        // A token a poll already fetched is not kept past the repeat window. One nobody fetched
        // stays until `take_orphans` withdraws its device.
        for r in &mut self.items {
            let past = r.approved_at.is_some_and(|at| now - at > token_window());
            if past && r.token_fetched {
                r.token = None;
            }
        }
        let keep_approved = Duration::minutes(KEEP_FINISHED_MINUTES);
        let keep_other = Duration::minutes(KEEP_UNAPPROVED_MINUTES);
        self.items.retain(|r| {
            if r.state == ReqState::Pending {
                return true;
            }
            if r.approved_at.is_some() {
                return now - r.expires_at < keep_approved;
            }
            now - r.ended.unwrap_or(r.expires_at) < keep_other
        });
    }

    /// Revealed waiting requests (the visible places), not counting those from `except`.
    fn visible_waiting(&self, except: Option<IpAddr>) -> usize {
        self.items
            .iter()
            .filter(|r| r.state == ReqState::Pending && r.revealed && Some(r.ip) != except)
            .count()
    }

    /// Waiting requests that have not revealed yet: (all, from `ip`).
    fn unrevealed_waiting(&self, ip: IpAddr) -> (usize, usize) {
        let mut all = 0;
        let mut mine = 0;
        for r in &self.items {
            if r.state == ReqState::Pending && !r.revealed {
                all += 1;
                mine += usize::from(r.ip == ip);
            }
        }
        (all, mine)
    }

    /// The v2.1 gates for a new request flow request: strikes, pauses, create limits and the
    /// separate caps for unrevealed requests. Nothing is counted yet.
    fn admit_commit_request(&mut self, ip: IpAddr, now: DateTime<Utc>) -> Result<(), RequestError> {
        self.abuse.check_create(ip, now)?;
        let (all, mine) = self.unrevealed_waiting(ip);
        if all >= MAX_UNREVEALED || mine >= MAX_UNREVEALED_PER_ADDRESS {
            return Err(RequestError::TooManyWaiting);
        }
        Ok(())
    }

    /// An older waiting request from the same address is replaced (a strike when it was v2).
    fn replace_waiting_from(&mut self, ip: IpAddr, now: DateTime<Utc>) {
        let mut replaced = false;
        for r in &mut self.items {
            if r.state == ReqState::Pending && r.ip == ip {
                r.state = ReqState::Expired;
                r.ended = Some(now);
                replaced |= r.commit.is_some();
            }
        }
        if replaced {
            self.abuse.strike(ip, now);
            self.note_abandoned(ip, now);
        }
    }

    /// A new waiting request; an older waiting one from the same address expires.
    pub fn create(&mut self, new: NewRequest<'_>) -> Result<PairRequest, RequestError> {
        self.create_for(new, None)
    }

    /// A guest code was opened: every device already waiting can only become a guest too, also when
    /// the answer comes after the code ran out.
    pub fn only_guests(&mut self, until: DateTime<Utc>) {
        for req in &mut self.items {
            req.guest_until.get_or_insert(until);
        }
    }

    /// `create`, for a guest pass that ends at `guest_until` when one is being given out.
    pub fn create_for(
        &mut self,
        new: NewRequest<'_>,
        guest_until: Option<DateTime<Utc>>,
    ) -> Result<PairRequest, RequestError> {
        let now = new.now;
        let ip = new.ip;
        let is_v2 = new.commit.is_some();
        self.tidy(now);
        if is_v2 {
            self.admit_commit_request(ip, now)?;
        }
        if self.visible_waiting(Some(ip)) >= MAX_WAITING {
            return Err(RequestError::TooManyWaiting);
        }
        if is_v2 {
            self.abuse.record_create(ip, now);
        }
        self.replace_waiting_from(ip, now);
        let mut req = Self::build(new);
        req.guest_until = guest_until;
        self.items.push(req.clone());
        Ok(req)
    }

    fn build(new: NewRequest<'_>) -> PairRequest {
        let NewRequest {
            now,
            ip,
            device_name,
            kind,
            nonce,
            session,
            fp,
            commit,
        } = new;
        let name = clean_display_name(device_name);
        let (session_code, forced_role) = match session {
            Some((code, role)) => (Some(code), Some(role)),
            None => (None, None),
        };
        // v2: nothing is known yet that the person could compare; the reveal fills it in.
        let is_v2 = commit.is_some();
        let life = if is_v2 {
            UNREVEALED_SECONDS
        } else {
            REQUEST_SECONDS
        };
        PairRequest {
            id: random_hex(12),
            nonce: if is_v2 {
                String::new()
            } else {
                nonce.to_string()
            },
            commit: commit.map(str::to_string),
            pc_random: if is_v2 { random_hex(16) } else { String::new() },
            revealed: !is_v2,
            fp: fp.to_string(),
            device_name: if name.is_empty() {
                match kind {
                    DeviceRole::Phone => "Phone".into(),
                    DeviceRole::Tv => "TV".into(),
                }
            } else {
                name
            },
            kind,
            ip,
            number: if is_v2 {
                String::new()
            } else {
                // With a code the number also depends on this device's own secret, so somebody else
                // who saw the code cannot make a request that shows the same number.
                match session_code.as_deref() {
                    Some(code) => pairing_number_v2(fp, nonce, code),
                    None => pairing_number(fp, nonce),
                }
            },
            session_code,
            forced_role,
            created: now,
            expires_at: now + Duration::seconds(life),
            state: ReqState::Pending,
            ended: None,
            token: None,
            token_fetched: false,
            approved_at: None,
            device: None,
            variant: None,
            guest_until: None,
        }
    }

    /// The device's view; an approved request keeps returning its token to polls with the right
    /// nonce for `TOKEN_GRACE_SECONDS` after the approval (a lost reply can be retried), never
    /// after. `None`: unknown id or wrong nonce.
    pub fn poll(&mut self, id: &str, nonce: &str, now: DateTime<Utc>) -> Option<PollView> {
        self.tidy(now);
        let r = self.items.iter_mut().find(|r| r.id == id)?;
        // Before the reveal there is no nonce to compare: the poll just sees "pending".
        if r.revealed && !constant_time_eq(&r.nonce, nonce) {
            return None;
        }
        let in_window = r.approved_at.is_some_and(|at| now - at <= token_window());
        let token = if in_window { r.token.clone() } else { None };
        if token.is_some() {
            r.token_fetched = true;
        }
        Some(PollView {
            state: r.state,
            expires_in_seconds: (r.expires_at - now).num_seconds().max(0),
            token,
            device: r.device.clone(),
        })
    }

    /// The one waiting, revealed request-flow request whose v2.1 number is `typed` (spaces
    /// ignored). No match: `NoMatch`. Two matches (a collision): `Ambiguous`, so neither is
    /// approved and the person is sent to Allow on the prompt.
    pub fn find_by_number(
        &mut self,
        typed: &str,
        now: DateTime<Utc>,
    ) -> Result<String, RequestError> {
        self.tidy(now);
        let typed = clean_number(typed);
        if !is_v2_number_shape(&typed) {
            return Err(RequestError::NoMatch);
        }
        let mut hits = self.items.iter().filter(|r| {
            r.state == ReqState::Pending
                && r.revealed
                && r.commit.is_some()
                && constant_time_eq(&r.number, &typed)
        });
        let first = hits.next().ok_or(RequestError::NoMatch)?;
        if hits.next().is_some() {
            return Err(RequestError::Ambiguous);
        }
        Ok(first.id.clone())
    }

    /// A waiting request, for the prompt and for approval.
    pub fn pending(&mut self, id: &str, now: DateTime<Utc>) -> Result<PairRequest, RequestError> {
        self.tidy(now);
        let r = self
            .items
            .iter()
            .find(|r| r.id == id)
            .ok_or(RequestError::NotFound)?;
        if r.state != ReqState::Pending {
            return Err(RequestError::NotPending);
        }
        if !r.revealed {
            return Err(RequestError::NotRevealed);
        }
        Ok(r.clone())
    }

    /// Every waiting request the person may see (revealed ones), oldest first.
    pub fn waiting_list(&mut self, now: DateTime<Utc>) -> Vec<PairRequest> {
        self.tidy(now);
        self.items
            .iter()
            .filter(|r| r.state == ReqState::Pending && r.revealed)
            .cloned()
            .collect()
    }

    /// Step 2 of pairing v2. Checks the nonce against the commit in constant time; on a match
    /// the request becomes visible with its number, otherwise it is denied.
    pub fn reveal(&mut self, id: &str, nonce: &str, now: DateTime<Utc>) -> Reveal {
        self.tidy(now);
        let visible = self.visible_waiting(None);
        let Some(r) = self.items.iter_mut().find(|r| r.id == id) else {
            return Reveal::NotFound;
        };
        let Some(commit) = r.commit.clone() else {
            return Reveal::NotFound;
        };
        if r.revealed {
            return Reveal::Again(r.clone());
        }
        if r.state != ReqState::Pending {
            return Reveal::NotFound;
        }
        if !valid_reveal_nonce(nonce) || !constant_time_eq(&commit_hex(nonce), &commit) {
            r.state = ReqState::Denied;
            r.ended = Some(now);
            let ip = r.ip;
            self.abuse.strike(ip, now);
            self.note_abandoned(ip, now);
            return Reveal::Bad;
        }
        if visible >= MAX_WAITING {
            return Reveal::Full;
        }
        r.nonce = nonce.to_string();
        r.number = pairing_number_v2(&r.fp, nonce, &r.pc_random);
        r.revealed = true;
        // The person gets the full two minutes from the moment the request is shown.
        r.expires_at = now + Duration::seconds(REQUEST_SECONDS);
        Reveal::Revealed(r.clone())
    }

    /// Remembers the app variant the device reported with this request.
    pub fn set_variant(&mut self, id: &str, variant: Option<String>) {
        if let Some(r) = self.items.iter_mut().find(|r| r.id == id) {
            r.variant = variant;
        }
    }

    /// Drops the stored token of the request that approved `device_id` (the device was removed).
    pub fn forget_device(&mut self, device_id: &str) {
        for r in &mut self.items {
            if r.device.as_ref().is_some_and(|d| d.id == device_id) {
                r.token = None;
                r.device = None;
                r.state = ReqState::Expired;
            }
        }
    }

    /// Ends a request without blaming the device (the pairing session closed under it).
    pub fn deny(&mut self, id: &str, now: DateTime<Utc>) {
        if let Some(r) = self.items.iter_mut().find(|r| r.id == id) {
            r.state = ReqState::Denied;
            r.ended = Some(now);
        }
    }

    /// The person pressed Deny: a strike against the address and a 60 second pause for it.
    pub fn deny_by_person(&mut self, id: &str, now: DateTime<Utc>) {
        self.deny(id, now);
        let from = self.items.iter().find(|r| r.id == id);
        if let Some(ip) = from.filter(|r| r.commit.is_some()).map(|r| r.ip) {
            self.abuse.strike(ip, now);
            self.abuse.start_cooldown(ip, now);
        }
    }

    pub fn approve(&mut self, id: &str, device: PairedDevice, token: String, now: DateTime<Utc>) {
        let from = self.items.iter().find(|r| r.id == id);
        if let Some(ip) = from.filter(|r| r.commit.is_some()).map(|r| r.ip) {
            self.abuse.clear_strikes(ip);
        }
        if let Some(r) = self.items.iter_mut().find(|r| r.id == id) {
            r.state = ReqState::Approved;
            r.token = Some(token);
            r.token_fetched = false;
            r.device = Some(device);
            r.approved_at = Some(now);
        }
    }

    /// Ids of devices that were approved but never fetched their token within the grace time.
    /// Each is returned once (the token is dropped), so the caller can remove the device. A token
    /// that was fetched at least once is never an orphan, even though it stays available to
    /// repeated polls.
    pub fn take_orphans(&mut self, now: DateTime<Utc>) -> Vec<String> {
        let grace = Duration::seconds(TOKEN_GRACE_SECONDS);
        let mut out = Vec::new();
        for r in &mut self.items {
            let stale = r.approved_at.is_some_and(|at| now - at > grace);
            if r.state == ReqState::Approved && r.token.is_some() && !r.token_fetched && stale {
                r.token = None;
                r.state = ReqState::Expired;
                if let Some(d) = r.device.take() {
                    out.push(d.id);
                }
            }
        }
        out
    }
}

/// The time as text in India Standard Time (UTC+5:30), for the screen.
fn ist_iso(at: DateTime<Utc>) -> String {
    let ist = chrono::FixedOffset::east_opt(5 * 3600 + 1800).expect("a valid offset");
    at.with_timezone(&ist).to_rfc3339()
}

/// `session_guest` is the pass being given out right now: like in `decide_now`, whoever is allowed
/// while a guest code is open becomes a guest.
fn prompt(
    req: &PairRequest,
    session_role: Option<DeviceRole>,
    session_guest: Option<DateTime<Utc>>,
) -> PendingPairRequest {
    let guest_until = req.guest_until.or(session_guest);
    let role = if guest_until.is_some() {
        DeviceRole::Phone
    } else {
        req.default_role(session_role.unwrap_or(DeviceRole::Tv))
    };
    PendingPairRequest {
        guest_until: guest_until.map(|t| t.to_rfc3339()),
        request_id: req.id.clone(),
        device_name: req.device_name.clone(),
        device_kind: role_label(req.kind).into(),
        from_ip: req.ip.to_string(),
        expires_at: req.expires_at.to_rfc3339(),
        number: req.number.clone(),
        source: req.source().into(),
        role: role_label(role).into(),
    }
}

impl PairState {
    /// Withdraws devices that were approved but never got their token.
    pub async fn sweep_orphans(&self) {
        let ids = match self.requests.lock() {
            Ok(mut r) => {
                let now = Utc::now();
                r.housekeeping(now);
                r.take_orphans(now)
            }
            Err(_) => return,
        };
        for id in ids {
            if self.revoke_device(&id).await {
                tracing::info!("withdrew a device that never fetched its token");
            }
        }
        self.finish_leaving().await;
        self.flush_abandoned();
    }

    /// Removes what is left on the streaming host of devices that are gone or ran out.
    async fn finish_leaving(&self) {
        let now = Utc::now();
        let (ended, due) = {
            let mut devices = self.devices.lock().await;
            let ended = devices.end_guests(now);
            let due: Vec<(String, bool)> = devices
                .due_to_leave(now)
                .into_iter()
                .map(|name| {
                    let guest = devices.is_leaving_guest(&name);
                    (name, guest)
                })
                .collect();
            (ended, due)
        };
        for guest in ended {
            if let Ok(mut requests) = self.requests.lock() {
                requests.forget_device(&guest.id);
            }
            self.emit(
                "remote::guestEnded",
                serde_json::json!({
                    "deviceId": guest.id,
                    "name": guest.name,
                    "endedAt": guest.expires_at.map(|t| t.to_rfc3339()),
                }),
            );
        }
        for (name, guest) in due {
            match self.remove_host_client(&name, guest).await {
                Ok(_) => self.devices.lock().await.has_left(&name, Utc::now()),
                Err(e) => tracing::debug!("could not remove {name} from the host yet: {e:?}"),
            }
        }
    }

    /// Tells the PC's screen about devices that started pairing and did not finish
    /// (`remote::pairAbandoned`, at most once per address per ten minutes).
    pub fn flush_abandoned(&self) {
        let list = match self.requests.lock() {
            Ok(mut r) => r.take_abandoned(),
            Err(_) => return,
        };
        for (ip, at) in list {
            self.emit(
                "remote::pairAbandoned",
                serde_json::json!({ "address": ip.to_string(), "at": ist_iso(at) }),
            );
        }
    }

    /// Whether the person has "Connect a device" open (a pairing code is alive).
    pub async fn session_role(&self) -> Option<DeviceRole> {
        self.devices.lock().await.session_role(Utc::now())
    }

    /// Opens a guest code for a pass that ends at `until`; every other code is thrown away.
    pub async fn open_guest_code(
        &self,
        now: DateTime<Utc>,
        until: DateTime<Utc>,
    ) -> (String, DateTime<Utc>) {
        let mut devices = self.devices.lock().await;
        let opened = devices.new_code_via(
            now,
            DeviceRole::Phone,
            crate::pair_codes::Via::Guest { until },
        );
        if let Ok(mut requests) = self.requests.lock() {
            requests.only_guests(until);
        }
        opened
    }

    /// Whether a guest code is open.
    pub async fn guest_session(&self) -> bool {
        let devices = self.devices.lock().await;
        devices.guest_session(Utc::now()).is_some()
    }

    /// The waiting requests as the PC screen shows them.
    pub async fn waiting_requests(&self) -> Vec<PendingPairRequest> {
        let now = Utc::now();
        let (role, guest) = {
            let mut devices = self.devices.lock().await;
            (devices.session_role(now), devices.guest_session(now))
        };
        let list = match self.requests.lock() {
            Ok(mut r) => r
                .waiting_list(now)
                .iter()
                .map(|req| prompt(req, role, guest))
                .collect(),
            Err(_) => Vec::new(),
        };
        self.flush_abandoned();
        list
    }

    /// Tells the PC's screen about a new waiting request.
    async fn announce(&self, req: &PairRequest) {
        let role = self.session_role().await;
        let guest = self.devices.lock().await.guest_session(Utc::now());
        let p = prompt(req, role, guest);
        self.emit(
            "remote::pairRequest",
            serde_json::json!({
                "requestId": p.request_id,
                "deviceName": p.device_name,
                "deviceKind": p.device_kind,
                "fromIp": p.from_ip,
                "expiresAt": p.expires_at,
                "number": p.number,
                "source": p.source,
                "role": p.role,
                "guestUntil": p.guest_until,
            }),
        );
    }

    /// Makes a request for a device and tells the PC's screen. `Err` is the answer to send.
    pub async fn open_request(&self, new: NewRequest<'_>) -> Result<PairRequest, RequestError> {
        self.sweep_orphans().await;
        let guest = self.devices.lock().await.guest_session(new.now);
        let made = match self.requests.lock() {
            Ok(mut requests) => requests.create_for(new, guest),
            Err(_) => Err(RequestError::NotFound),
        };
        self.flush_abandoned();
        let created = made?;
        // A v2 request stays hidden until its reveal (see `reveal_request`).
        if created.is_revealed() {
            self.announce(&created).await;
        }
        Ok(created)
    }

    /// Pairing v2 step 2: checks the revealed nonce and, when it is right, shows the request to
    /// the person (the waiting list and the `remote::pairRequest` event).
    pub async fn reveal_request(&self, id: &str, nonce: &str) -> Reveal {
        self.sweep_orphans().await;
        let outcome = match self.requests.lock() {
            Ok(mut r) => r.reveal(id, nonce, Utc::now()),
            Err(_) => Reveal::NotFound,
        };
        self.flush_abandoned();
        if let Reveal::Revealed(req) = &outcome {
            self.announce(req).await;
        }
        outcome
    }

    /// The person at the PC allows or denies a waiting device.
    ///
    /// * `number`: the number the screen showed; when given it must equal the request's.
    /// * `role`: the person's choice. Without it the role is the pairing code's, else the open
    ///   session's, else TV (least access). The device's own claim never counts.
    ///
    /// Returns the new device when allowed.
    pub async fn decide_request(
        &self,
        id: &str,
        approve: bool,
        number: Option<&str>,
        role: Option<DeviceRole>,
    ) -> Result<Option<PairedDevice>, RequestError> {
        self.decide_request_with(id, approve, number, role, None)
            .await
    }

    /// `decide_request`, with what a phone may do afterwards. Without a choice a new phone can
    /// only play (`DeviceAccess::Player`): full control is always something the person picked.
    pub async fn decide_request_with(
        &self,
        id: &str,
        approve: bool,
        number: Option<&str>,
        role: Option<DeviceRole>,
        access: Option<DeviceAccess>,
    ) -> Result<Option<PairedDevice>, RequestError> {
        self.sweep_orphans().await;
        let access = access.unwrap_or(DeviceAccess::Player);
        let outcome = self.decide_now(id, approve, number, role, access).await;
        self.flush_abandoned();
        outcome
    }

    async fn decide_now(
        &self,
        id: &str,
        approve: bool,
        number: Option<&str>,
        role: Option<DeviceRole>,
        access: DeviceAccess,
    ) -> Result<Option<PairedDevice>, RequestError> {
        let now = Utc::now();
        // Order: devices, then requests (never the other way round).
        let mut devices = self.devices.lock().await;
        let mut requests = self.requests.lock().map_err(|_| RequestError::NotFound)?;
        let req = requests.pending(id, now)?;
        if !approve {
            requests.deny_by_person(id, now);
            return Ok(None);
        }
        if let Some(n) = number
            && !constant_time_eq(&clean_number(n), &req.number)
        {
            return Err(RequestError::NumberMismatch);
        }
        let session_role = devices.session_role(now);
        if session_role.is_none() {
            requests.deny(id, now);
            return Err(RequestError::SessionClosed);
        }
        // A guest pass is decided by the PC, never by the answer: whoever asked during a guest
        // session, or is allowed during one, only ever becomes a guest.
        let guest_until = req.guest_until.or(devices.guest_session(now));
        if guest_until.is_some_and(|end| end <= now) {
            requests.deny(id, now);
            return Err(RequestError::SessionClosed);
        }
        if guest_until.is_some() && (req.fp.is_empty() || !crate::pair_state::is_home_peer(req.ip))
        {
            requests.deny(id, now);
            return Err(RequestError::HomeOnly);
        }
        let role = if guest_until.is_some() {
            Some(DeviceRole::Phone)
        } else {
            role
        };
        let granted = role
            .or(req.forced_role)
            .or(session_role)
            .unwrap_or(DeviceRole::Tv);
        // A TV has rights a play-only phone does not, so the claim alone never makes one.
        if role.is_none() && granted == DeviceRole::Phone && req.reported_tv_role().is_some() {
            return Err(RequestError::RoleNeeded);
        }
        if let Some(code) = req.session_code.as_deref()
            && devices.redeem_code(code, now, Some(req.ip)).is_err()
        {
            requests.deny(id, now);
            return Err(RequestError::SessionClosed);
        }
        let via = if req.session_code.is_some() && req.fp.is_empty() {
            "tailscale"
        } else if req.session_code.is_some() {
            "lan"
        } else {
            "request"
        };
        let (mut device, token) = match guest_until {
            Some(until) => {
                // One code, one guest, also when the phone found the PC without typing it.
                devices.cancel_codes();
                devices.add_guest(&req.device_name, until, Some(req.ip), now)
            }
            None => devices.add_device(&req.device_name, granted, via, Some(req.ip), now),
        };
        if guest_until.is_none() && granted == DeviceRole::Phone && access != device.access {
            // A device whose limit could not be written down must not be let in without it.
            if !devices.set_access(&device.id, access) {
                devices.revoke(&device.id);
                requests.deny(id, now);
                return Err(RequestError::NotFound);
            }
            device.access = access;
        }
        requests.approve(id, device.clone(), token, now);
        drop(requests);
        drop(devices);
        self.emit(
            "remote::paired",
            serde_json::Value::String(device.name.clone()),
        );
        self.emit(
            "remote::deviceConnected",
            serde_json::json!({
                "deviceId": device.id,
                "name": device.name,
                "role": device.role,
            }),
        );
        Ok(Some(device))
    }

    /// The number a device shows (a TV with no camera), typed on the PC: allows the one waiting,
    /// revealed request whose v2.1 number it is. The typed number is the check, exactly as if
    /// the person had pressed Allow with the number the prompt showed.
    ///
    /// A number that matches nothing counts as a wrong guess (5 a minute, then a pause); two
    /// requests with the same number (a collision) are both left alone.
    pub async fn submit_number(
        &self,
        typed: &str,
        role: Option<DeviceRole>,
    ) -> Result<PairedDevice, RequestError> {
        self.sweep_orphans().await;
        let at = std::time::Instant::now();
        // Only the per-address limit applies: strangers' failures must not jam the person typing.
        if self.failures.check_for(LOCAL_TYPING, at, true).is_err() {
            return Err(RequestError::TooManyGuesses);
        }
        let found = match self.requests.lock() {
            Ok(mut r) => r.find_by_number(typed, Utc::now()),
            Err(_) => Err(RequestError::NotFound),
        };
        self.flush_abandoned();
        let id = match found {
            Ok(id) => id,
            Err(RequestError::NoMatch) => {
                self.failures.record(LOCAL_TYPING, at);
                return Err(RequestError::NoMatch);
            }
            Err(e) => return Err(e),
        };
        self.decide_request(&id, true, Some(typed), role)
            .await?
            .ok_or(RequestError::NotPending)
    }
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RequestBody {
    #[serde(default)]
    device_name: String,
    /// Sent by older apps. When present it wins over `variant`.
    #[serde(default)]
    device_kind: Option<String>,
    /// The app variant, `phone` or `tv`. Decides the device kind when `deviceKind` is absent
    /// (anything else is refused).
    #[serde(default)]
    variant: Option<String>,
    /// The v1 request flow sent the secret nonce here. Refused now (`updateRequired`).
    #[serde(default)]
    nonce: Option<String>,
    /// v2: 64 lowercase hex, `SHA-256("Kynthos commit v1\n" + nonce)`.
    #[serde(default)]
    commit: Option<String>,
    // v2.1: a `code` field in the body is ignored (serde skips unknown fields) and never stored.
}

#[derive(Debug, Deserialize)]
struct RevealBody {
    nonce: String,
}

fn bad(message: &str) -> Response {
    error_with_reason(StatusCode::BAD_REQUEST, message, "invalid")
}

fn nonce_chars_ok(n: &str) -> bool {
    n.bytes()
        .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

/// The code flow's polling nonce (`POST /pair` on the home network): 8 to 64 characters.
pub fn valid_nonce(n: &str) -> bool {
    (8..=64).contains(&n.len()) && nonce_chars_ok(n)
}

/// The request flow's nonce at the reveal (v2.1): 22 to 64 characters of `A-Z a-z 0-9 _ -`.
pub fn valid_reveal_nonce(n: &str) -> bool {
    (22..=64).contains(&n.len()) && nonce_chars_ok(n)
}

/// The 403 sent when no pairing session is open.
pub fn no_session() -> Response {
    error_with_reason(
        StatusCode::FORBIDDEN,
        "Open the Kynthos app on your PC and choose Connect a device first.",
        "noSession",
    )
}

/// The 200 answer for a request that now waits for the person.
pub fn pending_answer(id: &str) -> Response {
    Json(serde_json::json!({
        "requestId": id,
        "state": "pending",
        "expiresInSeconds": REQUEST_SECONDS,
        "numberVersion": 2,
    }))
    .into_response()
}

/// Answer for a request that could not be made.
pub fn creation_failed(e: &RequestError) -> Response {
    too_many_because(
        std::time::Duration::from_secs(e.retry_after_secs()),
        e.message(),
    )
}

/// The 400 for a device that still sends the v1 request flow (a bare `nonce`).
fn update_required() -> Response {
    error_with_reason(
        StatusCode::BAD_REQUEST,
        "Update Kynthos on this device to pair.",
        "updateRequired",
    )
}

/// 200 for step 1: the request waits for the reveal; `pcRandom` is the PC's contribution.
fn committed_answer(req: &PairRequest) -> Response {
    Json(serde_json::json!({
        "requestId": req.id,
        "state": "pending",
        "expiresInSeconds": REQUEST_SECONDS,
        "pcRandom": req.pc_random(),
    }))
    .into_response()
}

fn not_found() -> Response {
    (
        StatusCode::NOT_FOUND,
        Json(serde_json::json!({ "error": "No such request" })),
    )
        .into_response()
}

async fn create(
    State(p): State<PairState>,
    ClientIp(ip): ClientIp,
    LanFp(fp): LanFp,
    FromHome(home): FromHome,
    raw: Bytes,
) -> Response {
    // The limiter counts the request before the body is looked at.
    if let Err(r) = p.rate_check(ip) {
        return r;
    }
    let body: RequestBody = match parse_body(&raw) {
        Ok(b) => b,
        Err(r) => return r,
    };
    let Some(commit) = body.commit.as_deref() else {
        return if body.nonce.is_some() {
            update_required()
        } else {
            bad("commit is required")
        };
    };
    let variant = clean_variant(body.variant.as_deref());
    let kind_text = body.device_kind.as_deref().or(variant.as_deref());
    let kind = match kind_text {
        Some("phone") => DeviceRole::Phone,
        Some("tv") => DeviceRole::Tv,
        _ => return bad("variant must be phone or tv"),
    };
    if !valid_commit(commit) {
        return bad("commit must be 64 lowercase hex characters");
    }
    if p.session_role().await.is_none() {
        return no_session();
    }
    if !home && p.guest_session().await {
        return home_only();
    }
    let fp = fp.unwrap_or_default();
    let made = p
        .open_request(NewRequest {
            now: Utc::now(),
            ip,
            device_name: &body.device_name,
            kind,
            nonce: "",
            session: None,
            fp: &fp,
            commit: Some(commit),
        })
        .await;
    if let Ok(req) = &made {
        p.set_request_variant(&req.id, variant);
    }
    match made {
        Ok(req) => committed_answer(&req),
        Err(e) => creation_failed(&e),
    }
}

/// Step 2: the device reveals its nonce after it has seen `pcRandom`.
async fn reveal(
    State(p): State<PairState>,
    ClientIp(ip): ClientIp,
    Path(id): Path<String>,
    raw: Bytes,
) -> Response {
    if let Err(r) = p.rate_check(ip) {
        return r;
    }
    let body: RevealBody = match parse_body(&raw) {
        Ok(b) => b,
        Err(r) => return r,
    };
    match p.reveal_request(&id, &body.nonce).await {
        Reveal::Revealed(req) | Reveal::Again(req) => Json(serde_json::json!({
            "state": req.state.label(),
            "expiresInSeconds": (req.expires_at - Utc::now()).num_seconds().max(0),
        }))
        .into_response(),
        Reveal::Bad => error_with_reason(
            StatusCode::FORBIDDEN,
            "That did not match what this device sent first. Start pairing again.",
            "badReveal",
        ),
        Reveal::NotFound => not_found(),
        Reveal::Full => creation_failed(&RequestError::TooManyWaiting),
    }
}

#[derive(Debug, Deserialize)]
struct PollQuery {
    #[serde(default)]
    nonce: String,
}

async fn poll(
    State(p): State<PairState>,
    ClientIp(ip): ClientIp,
    Path(id): Path<String>,
    Query(q): Query<PollQuery>,
) -> Response {
    if let Err(r) = p.rate_check(ip) {
        return r;
    }
    let view = p
        .requests
        .lock()
        .ok()
        .and_then(|mut r| r.poll(&id, &q.nonce, Utc::now()));
    let Some(view) = view else {
        return not_found();
    };
    let mut out = serde_json::json!({ "state": view.state.label() });
    match view.state {
        ReqState::Pending => out["expiresInSeconds"] = view.expires_in_seconds.into(),
        ReqState::Approved => {
            if let (Some(token), Some(device)) = (view.token, view.device) {
                out["token"] = token.into();
                out["role"] = serde_json::to_value(device.role).unwrap_or_default();
                out["deviceId"] = device.id.clone().into();
                out["hostId"] = p.info.host_id.clone().into();
                out["hostName"] = p.info.host_name.clone().into();
                crate::identity::merge_identity(&mut out, &p);
                if device.is_guest() {
                    out["endpoints"] = serde_json::json!(crate::identity::home_endpoints(&p));
                    out["guestUntil"] =
                        serde_json::json!(device.expires_at.map(|t| t.to_rfc3339()));
                }
            }
        }
        ReqState::Denied | ReqState::Expired => {}
    }
    Json(out).into_response()
}

/// Public routes (no token).
pub fn routes<S>() -> Router<S>
where
    PairState: FromRef<S>,
    S: Clone + Send + Sync + 'static,
{
    Router::new()
        .route("/pair/request", post(create))
        .route("/pair/request/{id}", get(poll))
        .route("/pair/request/{id}/reveal", post(reveal))
}

/// `tv` or `phone` as a device reports its app variant; anything else is unknown (`None`).
pub fn clean_variant(raw: Option<&str>) -> Option<String> {
    raw.map(|v| v.trim().to_ascii_lowercase())
        .filter(|v| v == "tv" || v == "phone")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn now() -> DateTime<Utc> {
        DateTime::parse_from_rfc3339("2026-10-09T10:00:00Z")
            .unwrap()
            .with_timezone(&Utc)
    }

    fn ip(n: u8) -> IpAddr {
        IpAddr::from([192, 168, 1, n])
    }

    fn make(
        r: &mut PairRequests,
        at: DateTime<Utc>,
        n: u8,
        kind: DeviceRole,
        nonce: &str,
    ) -> Result<PairRequest, RequestError> {
        r.create(NewRequest {
            now: at,
            ip: ip(n),
            device_name: "TV",
            kind,
            nonce,
            session: None,
            fp: "",
            commit: None,
        })
    }

    const FP: &str = "6da8bcdb0d45a214cae0e8a88c2987ad48dec134bf04dffb9c05f1354c02b0b4";

    /// The v2.1 vector nonces (docs/pairing-v2-spec.md).
    const K: &str = "k3J9x2Qw7Lm1Rt5Yp8Vb4Nc6";
    const L: &str = "Zq81_mP4-aa7Xw0LkN3d2Rtv";

    fn secs(n: i64) -> Duration {
        Duration::seconds(n)
    }

    fn try_v2(
        r: &mut PairRequests,
        at: DateTime<Utc>,
        n: u8,
        nonce: &str,
    ) -> Result<PairRequest, RequestError> {
        let commit = commit_hex(nonce);
        r.create(NewRequest {
            now: at,
            ip: ip(n),
            device_name: "S24",
            kind: DeviceRole::Phone,
            nonce: "",
            session: None,
            fp: FP,
            commit: Some(&commit),
        })
    }

    fn make_v2(r: &mut PairRequests, n: u8, nonce: &str) -> PairRequest {
        try_v2(r, now(), n, nonce).unwrap()
    }

    fn revealed_v2(r: &mut PairRequests, at: DateTime<Utc>, n: u8, nonce: &str) -> PairRequest {
        let a = try_v2(r, at, n, nonce).unwrap();
        let Reveal::Revealed(shown) = r.reveal(&a.id, nonce, at) else {
            panic!("a right nonce reveals");
        };
        shown
    }

    #[test]
    fn a_v2_request_is_hidden_until_its_nonce_is_revealed() {
        let mut r = PairRequests::default();
        let a = make_v2(&mut r, 5, K);
        assert_eq!(a.pc_random().len(), 32);
        assert!(a.number.is_empty());
        assert!(r.waiting_list(now()).is_empty());
        assert_eq!(
            r.pending(&a.id, now()).unwrap_err(),
            RequestError::NotRevealed
        );
        assert_eq!(
            r.find_by_number("317076", now()),
            Err(RequestError::NoMatch)
        );
        let Reveal::Revealed(shown) = r.reveal(&a.id, K, now()) else {
            panic!("a right nonce reveals");
        };
        assert_eq!(shown.number, pairing_number_v2(FP, K, a.pc_random()));
        assert_eq!(shown.number.len(), 6);
        assert_eq!(r.waiting_list(now()).len(), 1);
        assert!(r.pending(&a.id, now()).is_ok());
    }

    #[test]
    fn a_wrong_reveal_denies_and_a_second_reveal_changes_nothing() {
        let mut r = PairRequests::default();
        let bad = make_v2(&mut r, 5, K);
        assert!(matches!(r.reveal(&bad.id, L, now()), Reveal::Bad));
        assert_eq!(
            r.pending(&bad.id, now()).unwrap_err(),
            RequestError::NotPending
        );
        let good = make_v2(&mut r, 6, K);
        assert!(matches!(r.reveal(&good.id, K, now()), Reveal::Revealed(_)));
        let Reveal::Again(again) = r.reveal(&good.id, K, now()) else {
            panic!("a repeat answers Again");
        };
        assert_eq!(again.state, ReqState::Pending);
        assert!(matches!(r.reveal("nope", K, now()), Reveal::NotFound));
        // A code-flow request has no commit state.
        let v1 = make(&mut r, now(), 7, DeviceRole::Tv, "nonce-aaaa").unwrap();
        assert!(matches!(
            r.reveal(&v1.id, "nonce-aaaa", now()),
            Reveal::NotFound
        ));
    }

    #[test]
    fn a_nonce_shorter_than_22_characters_is_a_bad_reveal_even_when_it_matches_the_commit() {
        let mut r = PairRequests::default();
        let short = "k3J9x2Qw7Lm1";
        let a = make_v2(&mut r, 5, short);
        assert!(matches!(r.reveal(&a.id, short, now()), Reveal::Bad));
        let b = make_v2(&mut r, 6, "Zq81_mP4-aa7Xw0LkN3d2R");
        assert!(matches!(
            r.reveal(&b.id, "Zq81_mP4-aa7Xw0LkN3d2R", now()),
            Reveal::Revealed(_)
        ));
        assert!(!valid_reveal_nonce("a".repeat(21).as_str()));
        assert!(valid_reveal_nonce("a".repeat(22).as_str()));
        assert!(valid_reveal_nonce("a".repeat(64).as_str()));
        assert!(!valid_reveal_nonce("a".repeat(65).as_str()));
        assert!(!valid_reveal_nonce(&format!("{}!", "a".repeat(22))));
    }

    #[test]
    fn a_poll_before_the_reveal_never_compares_the_nonce() {
        let mut r = PairRequests::default();
        let a = make_v2(&mut r, 5, K);
        let early = r.poll(&a.id, "anything-at-all", now()).unwrap();
        assert_eq!(early.state, ReqState::Pending);
        assert!(early.token.is_none());
        r.reveal(&a.id, K, now());
        assert!(r.poll(&a.id, "anything-at-all", now()).is_none());
        assert!(r.poll(&a.id, K, now()).is_some());
    }

    #[test]
    fn an_unrevealed_request_lives_15_seconds_and_a_reveal_gives_two_minutes() {
        let mut r = PairRequests::default();
        let a = make_v2(&mut r, 5, K);
        assert_eq!(a.expires_at, now() + secs(15));
        let late = now() + secs(16);
        assert_eq!(r.poll(&a.id, K, late).unwrap().state, ReqState::Expired);
        assert!(matches!(r.reveal(&a.id, K, late), Reveal::NotFound));
        let b = revealed_v2(&mut r, now() + secs(10), 6, K);
        assert_eq!(b.expires_at, now() + secs(10) + secs(REQUEST_SECONDS));
        let state = r.poll(&b.id, K, now() + secs(100)).unwrap().state;
        assert_eq!(state, ReqState::Pending, "alive well past the 15 seconds");
    }

    #[test]
    fn unrevealed_requests_do_not_use_the_five_visible_places() {
        let mut r = PairRequests::default();
        for n in 0..5u8 {
            make_v2(&mut r, n, K);
        }
        assert!(r.waiting_list(now()).is_empty());
        assert!(
            try_v2(&mut r, now(), 6, K).is_ok(),
            "a sixth may still start"
        );
        // Only 5 may be shown at once: with 5 revealed, the next create is refused.
        let mut shown = PairRequests::default();
        for n in 0..5u8 {
            revealed_v2(&mut shown, now() + secs(n as i64 * 20), n, K);
        }
        let err = try_v2(&mut shown, now() + secs(100), 9, K).unwrap_err();
        assert_eq!(err, RequestError::TooManyWaiting);
    }

    #[test]
    fn an_unrevealed_request_that_runs_out_is_a_strike_and_three_block_for_five_minutes() {
        let mut r = PairRequests::default();
        // One request every 70 seconds, none revealed: each runs out after 15 seconds.
        for k in 0..3i64 {
            try_v2(&mut r, now() + secs(70 * k), 5, K).unwrap();
        }
        let fourth = now() + secs(210);
        assert_eq!(
            r.abuse.strike_count(ip(5), now() + secs(190)),
            2,
            "two ran out so far"
        );
        let err = try_v2(&mut r, fourth, 5, K).unwrap_err();
        assert!(matches!(err, RequestError::Blocked(_)), "{err:?}");
        assert_eq!(
            err.message(),
            "Too many unfinished tries from this device. Wait a few minutes and try again."
        );
        assert!(
            try_v2(&mut r, fourth, 6, K).is_ok(),
            "another address is fine"
        );
        // The block lasts 5 minutes from the third strike (at 155 s).
        assert!(try_v2(&mut r, now() + secs(155 + 290), 5, K).is_err());
        assert!(try_v2(&mut r, now() + secs(155 + 310), 5, K).is_ok());
    }

    #[test]
    fn a_revealed_request_nobody_answers_is_a_strike_when_it_runs_out() {
        let mut r = PairRequests::default();
        revealed_v2(&mut r, now(), 5, K);
        let after = now() + secs(REQUEST_SECONDS + 1);
        r.housekeeping(after);
        assert_eq!(r.abuse.strike_count(ip(5), after), 1);
        // Counted once, not again on the next sweep.
        r.housekeeping(after + secs(5));
        assert_eq!(r.abuse.strike_count(ip(5), after + secs(5)), 1);
    }

    #[test]
    fn a_revealed_request_the_person_denied_or_allowed_is_not_also_a_run_out_strike() {
        let mut r = PairRequests::default();
        let shown = revealed_v2(&mut r, now(), 6, K);
        r.deny(&shown.id, now() + secs(1));
        let after = now() + secs(REQUEST_SECONDS + 1);
        r.housekeeping(after);
        assert_eq!(r.abuse.strike_count(ip(6), after), 0);
    }

    #[test]
    fn a_revealed_request_that_is_replaced_still_counts_one_strike() {
        let mut r = PairRequests::default();
        revealed_v2(&mut r, now(), 7, K);
        revealed_v2(&mut r, now() + secs(1), 7, L);
        assert_eq!(r.abuse.strike_count(ip(7), now() + secs(2)), 1);
    }

    #[test]
    fn replacing_a_request_is_a_strike_and_an_allowed_one_clears_them() {
        let mut r = PairRequests::default();
        revealed_v2(&mut r, now(), 5, K);
        let second = revealed_v2(&mut r, now() + secs(1), 5, K);
        assert_eq!(r.abuse.strike_count(ip(5), now() + secs(2)), 1);
        let device = PairedDevice {
            id: "dev1".into(),
            name: "S24".into(),
            role: DeviceRole::Phone,
            paired_at: now(),
            last_seen: None,
            app_version: None,
            created_via: None,
            last_ip: None,
            token_hash: String::new(),
            host_client_name: None,
            host_pair_tries: 0,
            guest: false,
            expires_at: None,
            access: Default::default(),
            relay: Default::default(),
        };
        r.approve(&second.id, device, "tok".into(), now() + secs(3));
        assert_eq!(r.abuse.strike_count(ip(5), now() + secs(4)), 0);
    }

    #[test]
    fn three_creates_a_minute_per_address_and_six_overall() {
        let mut r = PairRequests::default();
        for k in 0..3i64 {
            try_v2(&mut r, now() + secs(k), 5, K).unwrap();
        }
        let err = try_v2(&mut r, now() + secs(4), 5, K).unwrap_err();
        assert!(matches!(err, RequestError::TooFast(_)), "{err:?}");
        assert_eq!(
            err.message(),
            "Too many tries. Wait a minute and try again."
        );
        // Three more from other addresses make six; the seventh, from a new one, waits.
        for n in 6..9u8 {
            try_v2(&mut r, now() + secs(5), n, K).unwrap();
        }
        let err = try_v2(&mut r, now() + secs(6), 50, K).unwrap_err();
        assert!(matches!(err, RequestError::TooFast(_)), "{err:?}");
        assert!(try_v2(&mut r, now() + secs(70), 50, K).is_ok());
    }

    #[test]
    fn after_a_deny_the_same_address_waits_sixty_seconds() {
        let mut r = PairRequests::default();
        let a = revealed_v2(&mut r, now(), 5, K);
        r.deny_by_person(&a.id, now() + secs(10));
        let err = try_v2(&mut r, now() + secs(30), 5, K).unwrap_err();
        assert!(matches!(err, RequestError::Cooldown(_)), "{err:?}");
        assert!(try_v2(&mut r, now() + secs(30), 6, K).is_ok());
        assert!(try_v2(&mut r, now() + secs(71), 5, K).is_ok());
    }

    #[test]
    fn a_typed_number_approves_only_the_one_waiting_revealed_request_that_shows_it() {
        let mut r = PairRequests::default();
        let hidden = make_v2(&mut r, 4, L);
        let a = revealed_v2(&mut r, now(), 5, K);
        let typed = format!("{} {}", &a.number[..3], &a.number[3..]);
        assert_eq!(r.find_by_number(&typed, now()).unwrap(), a.id);
        assert_eq!(r.find_by_number(&a.number, now()).unwrap(), a.id);
        let other = if a.number == "000000" {
            "111111"
        } else {
            "000000"
        };
        assert_eq!(r.find_by_number(other, now()), Err(RequestError::NoMatch));
        assert_eq!(r.find_by_number("2936", now()), Err(RequestError::NoMatch));
        assert_eq!(r.find_by_number("", now()), Err(RequestError::NoMatch));
        // A request that has not revealed shows nothing yet, whatever its eventual number.
        let eventual = pairing_number_v2(FP, L, hidden.pc_random());
        assert_eq!(
            r.find_by_number(&eventual, now()),
            Err(RequestError::NoMatch)
        );
        // A collision (two requests that show the same number) approves neither.
        let b = revealed_v2(&mut r, now(), 6, L);
        for item in r.items.iter_mut().filter(|i| i.id == a.id || i.id == b.id) {
            item.number = "123456".into();
        }
        assert_eq!(
            r.find_by_number("123456", now()),
            Err(RequestError::Ambiguous)
        );
    }

    #[test]
    fn a_code_flow_request_is_never_found_by_a_typed_number() {
        let mut r = PairRequests::default();
        let v1 = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-aaaa").unwrap();
        assert_eq!(v1.number.len(), 4);
        assert_eq!(
            r.find_by_number(&v1.number, now()),
            Err(RequestError::NoMatch)
        );
    }

    #[test]
    fn abandoned_notices_come_once_per_address_per_ten_minutes() {
        let mut r = PairRequests::default();
        try_v2(&mut r, now(), 5, K).unwrap();
        r.housekeeping(now() + secs(20));
        let first = r.take_abandoned();
        assert_eq!(first.len(), 1);
        assert_eq!(first[0].0, ip(5));
        assert!(r.take_abandoned().is_empty());
        try_v2(&mut r, now() + secs(100), 5, K).unwrap();
        r.housekeeping(now() + secs(130));
        assert!(
            r.take_abandoned().is_empty(),
            "same address inside ten minutes"
        );
        try_v2(&mut r, now() + secs(700), 5, K).unwrap();
        r.housekeeping(now() + secs(730));
        assert_eq!(r.take_abandoned().len(), 1);
    }

    #[test]
    fn requests_that_were_not_approved_are_forgotten_after_two_minutes() {
        let mut r = PairRequests::default();
        let a = revealed_v2(&mut r, now(), 5, K);
        r.deny(&a.id, now() + secs(1));
        assert!(r.poll(&a.id, K, now() + secs(100)).is_some());
        assert!(r.poll(&a.id, K, now() + secs(1 + 121)).is_none());
        let b = revealed_v2(&mut r, now(), 6, L);
        let device = PairedDevice {
            id: "dev2".into(),
            name: "S24".into(),
            role: DeviceRole::Phone,
            paired_at: now(),
            last_seen: None,
            app_version: None,
            created_via: None,
            last_ip: None,
            token_hash: String::new(),
            host_client_name: None,
            host_pair_tries: 0,
            guest: false,
            expires_at: None,
            access: Default::default(),
            relay: Default::default(),
        };
        r.approve(&b.id, device, "tok".into(), now() + secs(5));
        let view = r
            .poll(&b.id, L, now() + secs(REQUEST_SECONDS + 300))
            .unwrap();
        assert_eq!(
            view.state,
            ReqState::Approved,
            "approved ones keep their retention"
        );
    }

    #[test]
    fn device_names_lose_control_and_direction_override_characters() {
        let mut r = PairRequests::default();
        let commit = commit_hex(K);
        let a = r
            .create(NewRequest {
                now: now(),
                ip: ip(5),
                device_name: "  Sam\u{202E}'s\u{2066} TV\u{200F}\u{0007}\n",
                kind: DeviceRole::Tv,
                nonce: "",
                session: None,
                fp: FP,
                commit: Some(&commit),
            })
            .unwrap();
        assert_eq!(a.device_name, "Sam's TV");
        let empty = r
            .create(NewRequest {
                now: now(),
                ip: ip(6),
                device_name: "\u{202E}\u{202C}",
                kind: DeviceRole::Phone,
                nonce: "",
                session: None,
                fp: FP,
                commit: Some(&commit),
            })
            .unwrap();
        assert_eq!(empty.device_name, "Phone");
    }

    #[test]
    fn a_right_reveal_with_five_places_taken_is_refused_not_revealed() {
        let mut r = PairRequests::default();
        let waiting = try_v2(&mut r, now(), 9, K).unwrap();
        for n in 0..5u8 {
            let at = now() + secs(n as i64);
            let a = try_v2(&mut r, at, n, L).unwrap();
            assert!(matches!(r.reveal(&a.id, L, at), Reveal::Revealed(_)));
        }
        assert!(matches!(
            r.reveal(&waiting.id, K, now() + secs(6)),
            Reveal::Full
        ));
        assert_eq!(r.waiting_list(now() + secs(6)).len(), 5);
    }

    #[test]
    fn a_new_request_from_the_same_address_replaces_the_old_one() {
        let mut r = PairRequests::default();
        let a = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-aaaa").unwrap();
        let b = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-bbbb").unwrap();
        assert_eq!(
            r.poll(&a.id, "nonce-aaaa", now()).unwrap().state,
            ReqState::Expired
        );
        assert_eq!(
            r.poll(&b.id, "nonce-bbbb", now()).unwrap().state,
            ReqState::Pending
        );
    }

    #[test]
    fn a_wrong_nonce_sees_nothing() {
        let mut r = PairRequests::default();
        let a = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-aaaa").unwrap();
        assert!(r.poll(&a.id, "nonce-zzzz", now()).is_none());
        assert!(r.poll("missing", "nonce-aaaa", now()).is_none());
    }

    #[test]
    fn requests_expire_after_two_minutes() {
        let mut r = PairRequests::default();
        let a = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-aaaa").unwrap();
        let later = now() + Duration::seconds(REQUEST_SECONDS + 1);
        assert_eq!(
            r.poll(&a.id, "nonce-aaaa", later).unwrap().state,
            ReqState::Expired
        );
        assert_eq!(
            r.pending(&a.id, later).unwrap_err(),
            RequestError::NotPending
        );
    }

    #[test]
    fn at_most_five_wait_at_once() {
        let mut r = PairRequests::default();
        for n in 0..MAX_WAITING as u8 {
            make(&mut r, now(), n, DeviceRole::Phone, "nonce-aaaa").unwrap();
        }
        assert_eq!(
            make(&mut r, now(), 200, DeviceRole::Phone, "nonce-aaaa").unwrap_err(),
            RequestError::TooManyWaiting
        );
    }

    #[test]
    fn the_number_comes_from_the_certificate_and_the_nonce_or_the_code() {
        let mut r = PairRequests::default();
        let by_nonce = r
            .create(NewRequest {
                now: now(),
                ip: ip(5),
                device_name: "S24",
                kind: DeviceRole::Phone,
                nonce: "nonce-aaaa",
                session: None,
                fp: "ab",
                commit: None,
            })
            .unwrap();
        assert_eq!(by_nonce.number, pairing_number("ab", "nonce-aaaa"));
        assert_eq!(by_nonce.source(), "request");
        let by_code = r
            .create(NewRequest {
                now: now(),
                ip: ip(6),
                device_name: "S24",
                kind: DeviceRole::Phone,
                nonce: "nonce-bbbb",
                session: Some(("482917".into(), DeviceRole::Tv)),
                fp: "ab",
                commit: None,
            })
            .unwrap();
        assert_eq!(
            by_code.number,
            pairing_number_v2("ab", "nonce-bbbb", "482917")
        );
        assert_eq!(by_code.source(), "code");
        assert_eq!(by_code.forced_role(), Some(DeviceRole::Tv));
    }

    #[test]
    fn an_approved_token_that_is_never_fetched_is_withdrawn_once() {
        let mut r = PairRequests::default();
        let a = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-aaaa").unwrap();
        let device = PairedDevice {
            id: "dev1".into(),
            name: "TV".into(),
            role: DeviceRole::Tv,
            paired_at: now(),
            last_seen: None,
            app_version: None,
            created_via: None,
            last_ip: None,
            token_hash: String::new(),
            host_client_name: None,
            host_pair_tries: 0,
            guest: false,
            expires_at: None,
            access: Default::default(),
            relay: Default::default(),
        };
        r.approve(&a.id, device, "tok".into(), now());
        assert!(r.take_orphans(now() + Duration::seconds(60)).is_empty());
        let late = now() + Duration::seconds(TOKEN_GRACE_SECONDS + 1);
        assert_eq!(r.take_orphans(late), vec!["dev1".to_string()]);
        assert!(r.take_orphans(late).is_empty());
    }

    fn tv_device() -> PairedDevice {
        PairedDevice {
            id: "dev1".into(),
            name: "TV".into(),
            role: DeviceRole::Tv,
            paired_at: now(),
            last_seen: None,
            app_version: None,
            created_via: None,
            last_ip: None,
            token_hash: String::new(),
            host_client_name: None,
            host_pair_tries: 0,
            guest: false,
            expires_at: None,
            access: Default::default(),
            relay: Default::default(),
        }
    }

    #[test]
    fn a_second_poll_with_the_right_nonce_still_gets_the_token() {
        let mut r = PairRequests::default();
        let a = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-aaaa").unwrap();
        r.approve(&a.id, tv_device(), "tok".into(), now());
        let later = now() + Duration::seconds(30);
        let first = r.poll(&a.id, "nonce-aaaa", later).unwrap();
        let second = r.poll(&a.id, "nonce-aaaa", later).unwrap();
        assert_eq!(first.token.as_deref(), Some("tok"));
        assert_eq!(second.token.as_deref(), Some("tok"));
        assert_eq!(second.state, ReqState::Approved);
    }

    #[test]
    fn a_wrong_nonce_never_gets_the_token_even_after_approval() {
        let mut r = PairRequests::default();
        let a = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-aaaa").unwrap();
        r.approve(&a.id, tv_device(), "tok".into(), now());
        assert!(r.poll(&a.id, "nonce-zzzz", now()).is_none());
        assert!(r.poll(&a.id, "nonce-aaaa", now()).unwrap().token.is_some());
        assert!(r.poll(&a.id, "nonce-zzzz", now()).is_none());
    }

    #[test]
    fn the_token_is_gone_once_the_request_is_purged() {
        let mut r = PairRequests::default();
        let a = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-aaaa").unwrap();
        r.approve(&a.id, tv_device(), "tok".into(), now());
        assert!(r.poll(&a.id, "nonce-aaaa", now()).unwrap().token.is_some());
        let before = now() + Duration::seconds(REQUEST_SECONDS) + Duration::minutes(9);
        let view = r.poll(&a.id, "nonce-aaaa", before).unwrap();
        assert!(view.token.is_none());
        assert_eq!(view.state, ReqState::Approved);
        let purged = now() + Duration::seconds(REQUEST_SECONDS) + Duration::minutes(11);
        assert!(r.poll(&a.id, "nonce-aaaa", purged).is_none());
    }

    #[test]
    fn a_token_fetched_once_is_not_an_orphan_but_a_never_fetched_one_is() {
        let mut r = PairRequests::default();
        let a = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-aaaa").unwrap();
        r.approve(&a.id, tv_device(), "tok".into(), now());
        r.poll(&a.id, "nonce-aaaa", now() + Duration::seconds(5));
        let late = now() + Duration::seconds(TOKEN_GRACE_SECONDS + 1);
        assert!(r.take_orphans(late).is_empty());
        assert!(r.poll(&a.id, "nonce-aaaa", late).unwrap().token.is_none());
    }

    #[test]
    fn repeat_polls_get_the_token_only_inside_the_window() {
        let mut r = PairRequests::default();
        let a = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-aaaa").unwrap();
        r.approve(&a.id, tv_device(), "tok".into(), now());
        let inside = now() + Duration::seconds(TOKEN_GRACE_SECONDS - 1);
        assert!(r.poll(&a.id, "nonce-aaaa", inside).unwrap().token.is_some());
        assert!(r.poll(&a.id, "nonce-aaaa", inside).unwrap().token.is_some());
        let after = now() + Duration::seconds(TOKEN_GRACE_SECONDS + 1);
        assert!(r.poll(&a.id, "nonce-aaaa", after).unwrap().token.is_none());
        assert!(r.poll(&a.id, "nonce-zzzz", after).is_none());
    }

    #[test]
    fn removing_the_device_clears_the_stored_token() {
        let mut r = PairRequests::default();
        let a = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-aaaa").unwrap();
        r.approve(&a.id, tv_device(), "tok".into(), now());
        r.forget_device("dev1");
        let view = r.poll(&a.id, "nonce-aaaa", now()).unwrap();
        assert!(view.token.is_none());
        assert_ne!(view.state, ReqState::Approved);
    }

    #[test]
    fn a_fetched_token_is_never_an_orphan() {
        let mut r = PairRequests::default();
        let a = make(&mut r, now(), 5, DeviceRole::Tv, "nonce-aaaa").unwrap();
        let device = tv_device();
        r.approve(&a.id, device, "tok".into(), now());
        assert_eq!(
            r.poll(&a.id, "nonce-aaaa", now()).unwrap().token.as_deref(),
            Some("tok")
        );
        let late = now() + Duration::seconds(TOKEN_GRACE_SECONDS * 3);
        assert!(r.take_orphans(late).is_empty());
    }
}
