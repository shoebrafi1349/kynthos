//! Travel mode: one switch that makes the PC gentler on a train or other shaky power.
//!
//! ON applies together: the streaming host's frame limit (30 fps), a lighter NVENC
//! encoder, the Balanced Windows power plan and "never sleep on mains". Each previous
//! value is remembered in `travel-mode.json`; OFF puts back exactly those values.
//!
//! The file is a journal: it is written BEFORE the first change, with the previous values
//! and the steps still to apply, and updated after each step. A crash at any moment leaves
//! a file that OFF (or a second ON) can finish. Everything outside the logic (host config,
//! powercfg, the file) sits behind small traits so the round trip is tested with fakes.

use crate::error::ApolloError;
use crate::service::ApolloService;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use specta::Type;
use std::collections::BTreeMap;
use std::path::PathBuf;
use std::time::Duration;

/// Windows' Balanced power plan.
const BALANCED_GUID: &str = "381b4222-f694-41f0-9685-ff5bb260df2e";
const STATE_FILE: &str = "travel-mode.json";
const UNCHANGED: &str = "unchanged";
const COULD_NOT_READ: &str = "could not read";
const DEFAULT_VALUE: &str = "default";
const NOT_CHANGED: &str = "not changed";
const NEVER: &str = "never";
const POWERCFG_TIMEOUT: Duration = Duration::from_secs(10);
/// Smallest sleep timeout (seconds) a real setting can have besides 0 (never).
const MIN_SLEEP_SECONDS: u32 = 60;
/// The host's own default for the frame limiter switch when its config omits the key.
const FRAME_LIMITER_DEFAULT: &str = "disabled";

const MSG_POWER: &str = "Could not change the Windows power plan.";
const MSG_HOST_UNREACHABLE: &str = "Could not reach the streaming host.";
const MSG_HOST_SLOW: &str = "The streaming host did not answer in time.";
const MSG_HOST_REJECTED: &str = "The streaming host did not accept the change.";
const MSG_SAVE: &str = "Could not save the travel settings.";
const MSG_NO_FOLDER: &str = "Could not find the settings folder.";
const NOTE_HOST_GONE: &str = "The streaming host could not be reached, so its settings were not \
                              put back. Check them in the host's web page if streaming looks different.";
const NOTE_CORRUPT: &str = "The saved travel settings could not be read, so nothing was restored.";

#[derive(Debug, Clone, Serialize, Deserialize, Type, PartialEq)]
pub struct TravelEffect {
    pub label: String,
    pub from: String,
    pub to: String,
}

#[derive(Debug, Clone, Serialize, Type, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct TravelModeState {
    pub enabled: bool,
    pub since_iso: Option<String>,
    pub effects: Vec<TravelEffect>,
    /// A plain-words remark about the last switch (for example a part that could not be put back).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub note: Option<String>,
}

/// One change travel mode makes. The order here is the order they are applied.
#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "snake_case")]
pub(crate) enum Step {
    Host,
    Standby,
    Scheme,
}

/// The journal. A field set to `None` (or an empty map) is a restore step that is done or
/// not needed, so a retry never repeats it.
#[derive(Debug, Clone, Serialize, Deserialize, Default, PartialEq)]
pub(crate) struct Saved {
    since_iso: String,
    effects: Vec<TravelEffect>,
    /// Host keys travel mode changes, with the values they had before.
    host: BTreeMap<String, Value>,
    /// The new values for those keys (so a resumed ON can apply them).
    #[serde(default)]
    host_to: BTreeMap<String, Value>,
    /// Power scheme GUID to switch back to.
    scheme: Option<String>,
    /// AC sleep timeout (seconds) the Balanced plan had before.
    standby_seconds: Option<u32>,
    /// Steps of turning ON that are not done yet.
    #[serde(default)]
    pending: Vec<Step>,
}

impl Saved {
    fn clear_step(&mut self, step: Step) {
        match step {
            Step::Host => {
                self.host.clear();
                self.host_to.clear();
            }
            Step::Standby => self.standby_seconds = None,
            Step::Scheme => self.scheme = None,
        }
    }

    /// A file edited by hand must not push anything odd into powercfg.
    fn is_valid(&self) -> bool {
        self.scheme.as_deref().is_none_or(is_guid)
    }
}

/// Why a host call failed. The text is for the log only.
#[derive(Debug, Clone, PartialEq)]
pub(crate) enum HostError {
    /// Nothing is listening (not installed, stopped, no login saved).
    Unreachable(String),
    /// No answer in time: the host may or may not have applied the change.
    Timeout(String),
    /// The host answered and refused.
    Rejected(String),
}

pub(crate) trait HostConfig {
    async fn get(&self) -> Result<Value, HostError>;
    async fn patch(&self, changes: &Value) -> Result<(), HostError>;
}

pub(crate) trait PowerPlan {
    /// GUID of the active scheme.
    async fn active_scheme(&self) -> Result<String, String>;
    async fn set_scheme(&self, guid: &str) -> Result<(), String>;
    /// `Ok(None)` when the output cannot be read reliably.
    async fn ac_standby_seconds(&self, guid: &str) -> Result<Option<u32>, String>;
    async fn set_ac_standby_seconds(&self, guid: &str, seconds: u32) -> Result<(), String>;
}

pub(crate) trait StateStore {
    fn load(&self) -> Result<Option<Saved>, String>;
    fn save(&self, saved: &Saved) -> Result<(), String>;
    fn clear(&self) -> Result<(), String>;
    /// Moves an unreadable file out of the way (kept as `.corrupt`).
    fn quarantine(&self) -> Result<(), String>;
}

/// What went wrong in one step. Technical detail goes to the log; people get plain words.
#[derive(Debug, Clone, PartialEq)]
enum Fail {
    Host(HostError),
    Power(String),
    Store(String),
}

impl Fail {
    fn plain(&self) -> String {
        match self {
            Self::Host(HostError::Unreachable(d)) => log_and(d, MSG_HOST_UNREACHABLE),
            Self::Host(HostError::Timeout(d)) => log_and(d, MSG_HOST_SLOW),
            Self::Host(HostError::Rejected(d)) => log_and(d, MSG_HOST_REJECTED),
            Self::Power(d) => log_and(d, MSG_POWER),
            Self::Store(d) => log_and(d, MSG_SAVE),
        }
    }
}

fn log_and(detail: &str, plain: &str) -> String {
    tracing::warn!("travel mode: {detail}");
    plain.to_string()
}

fn join_plain(fails: &[Fail]) -> String {
    let mut seen: Vec<String> = Vec::new();
    for message in fails.iter().map(Fail::plain) {
        if !seen.contains(&message) {
            seen.push(message);
        }
    }
    seen.join(" ")
}

// ---------------------------------------------------------------- host plan

/// A host value in the same JSON type as `like` (number stays number, text stays text).
fn same_type(like: &Value, n: i64) -> Value {
    if like.is_string() {
        json!(n.to_string())
    } else {
        json!(n)
    }
}

fn text(v: &Value) -> String {
    v.as_str().map_or_else(|| v.to_string(), str::to_string)
}

struct Want {
    key: &'static str,
    current: Value,
    new: Value,
}

/// Host keys travel mode wants, with the current value and the new one. A key the host
/// does not list is skipped (its type is unknown), except the frame limiter switch: the
/// host omits it while at its default, and a PATCH may add it.
fn wanted(cfg: &Value) -> Vec<Want> {
    let spec: [(&str, Option<i64>, &str, Option<&str>); 5] = [
        (
            "frame_limiter_enable",
            None,
            "enabled",
            Some(FRAME_LIMITER_DEFAULT),
        ),
        ("frame_limiter_fps_limit", Some(30), "", None),
        ("nvenc_preset", Some(1), "", None),
        ("nvenc_twopass", None, "disabled", None),
        ("nvenc_spatial_aq", None, "disabled", None),
    ];
    spec.iter()
        .filter_map(|(key, num, word, absent)| {
            let current = cfg
                .get(*key)
                .filter(|v| !v.is_null())
                .cloned()
                .or_else(|| absent.map(|d| json!(d)))?;
            let new = num.map_or_else(|| json!(word), |n| same_type(&current, n));
            Some(Want { key, current, new })
        })
        .collect()
}

struct HostPlan {
    changes: BTreeMap<String, Value>,
    previous: BTreeMap<String, Value>,
    effects: Vec<TravelEffect>,
}

fn effect(label: &str, from: String, to: String) -> TravelEffect {
    TravelEffect {
        label: label.into(),
        from,
        to,
    }
}

fn host_plan(cfg: &Value) -> HostPlan {
    let mut changes = BTreeMap::new();
    let mut previous = BTreeMap::new();
    for want in wanted(cfg) {
        if text(&want.current) != text(&want.new) {
            previous.insert(want.key.to_string(), want.current);
            changes.insert(want.key.to_string(), want.new);
        }
    }
    HostPlan {
        changes,
        previous,
        effects: vec![frame_effect(cfg), encoder_effect(cfg)],
    }
}

fn frame_effect(cfg: &Value) -> TravelEffect {
    let Some(limit) = cfg.get("frame_limiter_fps_limit").filter(|v| !v.is_null()) else {
        return effect("Frame limit", DEFAULT_VALUE.into(), NOT_CHANGED.into());
    };
    let off = cfg.get("frame_limiter_enable").map(text).as_deref() == Some("disabled");
    let from = if off || text(limit) == "0" {
        "no limit".to_string()
    } else {
        format!("{} fps", text(limit))
    };
    effect("Frame limit", from, "30 fps".into())
}

/// "preset 4, two-pass quarter_res, spatial AQ enabled" from the keys the host lists.
fn encoder_summary(get: impl Fn(&str) -> Option<String>) -> Option<String> {
    let parts: Vec<String> = [
        ("nvenc_preset", "preset"),
        ("nvenc_twopass", "two-pass"),
        ("nvenc_spatial_aq", "spatial AQ"),
    ]
    .iter()
    .filter_map(|(key, label)| get(key).map(|v| format!("{label} {v}")))
    .collect();
    (!parts.is_empty()).then(|| parts.join(", "))
}

fn encoder_effect(cfg: &Value) -> TravelEffect {
    let read = |k: &str| cfg.get(k).filter(|v| !v.is_null()).map(text);
    let from = encoder_summary(read);
    let to = wanted(cfg)
        .into_iter()
        .filter(|w| w.key.starts_with("nvenc_"))
        .map(|w| (w.key, text(&w.new)))
        .collect::<BTreeMap<_, _>>();
    match (from, encoder_summary(|k| to.get(k).cloned())) {
        (Some(from), Some(to)) => effect("Encoder", from, to),
        _ => effect("Encoder", DEFAULT_VALUE.into(), NOT_CHANGED.into()),
    }
}

// ---------------------------------------------------------------- powercfg output

/// Whether `w` is exactly one GUID (8-4-4-4-12 hex).
fn is_guid(w: &str) -> bool {
    let parts: Vec<&str> = w.split('-').collect();
    parts.iter().map(|p| p.len()).eq([8, 4, 4, 4, 12])
        && parts
            .iter()
            .all(|p| p.chars().all(|c| c.is_ascii_hexdigit()))
}

/// The first GUID in `s`.
fn find_guid(s: &str) -> Option<String> {
    s.split(|c: char| !(c.is_ascii_hexdigit() || c == '-'))
        .find(|w| is_guid(w))
        .map(str::to_lowercase)
}

/// `powercfg /getactivescheme`: "Power Scheme GUID: <guid>  (Balanced)". Only the GUID is
/// used: the name comes in the console's code page and is not shown.
fn parse_scheme(out: &str) -> Option<String> {
    find_guid(out)
}

/// `powercfg /query <guid> SUB_SLEEP STANDBYIDLE` ends with the lines Minimum, Maximum,
/// increment, then Current AC and Current DC (hex seconds). The labels are translated by
/// Windows, so only that order is relied on: the AC value counts only when two values
/// follow the increment after the Maximum (0xffffffff). A machine with no DC line (a
/// desktop) or an unexpected layout gives `None`, never a guess.
fn parse_ac_standby(out: &str) -> Option<u32> {
    let values: Vec<u32> = out
        .lines()
        .filter_map(|line| {
            let hex = line.trim().rsplit_once("0x")?.1;
            (hex.len() == 8).then(|| u32::from_str_radix(hex, 16).ok())?
        })
        .collect();
    let max_at = values.iter().position(|v| *v == u32::MAX)?;
    let after = &values[max_at + 1..];
    let ac = *after.get(after.len().checked_sub(2).filter(|_| after.len() >= 3)?)?;
    (ac == 0 || ac >= MIN_SLEEP_SECONDS).then_some(ac)
}

fn scheme_label(guid: &str) -> String {
    if guid == BALANCED_GUID {
        "Balanced".into()
    } else {
        "your previous plan".into()
    }
}

fn standby_label(seconds: u32) -> String {
    match seconds {
        0 => NEVER.into(),
        s if s.is_multiple_of(60) => format!("after {} min", s / 60),
        s => format!("after {s} s"),
    }
}

// ---------------------------------------------------------------- logic

pub(crate) struct Travel<'a, H, P, S> {
    pub host: &'a H,
    pub power: &'a P,
    pub store: &'a S,
    pub now_iso: String,
}

impl<H: HostConfig, P: PowerPlan, S: StateStore> Travel<'_, H, P, S> {
    pub async fn get(&self) -> TravelModeState {
        match self.store.load() {
            Ok(Some(saved)) => on_state(saved),
            Ok(None) => off_state(),
            Err(e) => {
                tracing::warn!("travel mode state unreadable: {e}");
                off_state()
            }
        }
    }

    pub async fn set(&self, enabled: bool) -> Result<TravelModeState, String> {
        match self.store.load() {
            Ok(saved) => self.set_known(enabled, saved).await,
            Err(detail) => self.set_unreadable(enabled, &detail).await,
        }
    }

    async fn set_known(
        &self,
        enabled: bool,
        saved: Option<Saved>,
    ) -> Result<TravelModeState, String> {
        match (enabled, saved) {
            (true, Some(saved)) if saved.pending.is_empty() => Ok(on_state(saved)),
            (true, Some(saved)) => self.apply_pending(saved).await,
            (true, None) => self.turn_on().await,
            (false, Some(saved)) => self.turn_off(saved).await,
            (false, None) => Ok(off_state()),
        }
    }

    async fn set_unreadable(&self, enabled: bool, detail: &str) -> Result<TravelModeState, String> {
        tracing::warn!("travel mode state unreadable: {detail}");
        if enabled {
            self.store
                .quarantine()
                .map_err(|e| Fail::Store(e).plain())?;
            return self.turn_on().await;
        }
        self.store.clear().map_err(|e| Fail::Store(e).plain())?;
        Ok(TravelModeState {
            note: Some(NOTE_CORRUPT.into()),
            ..off_state()
        })
    }

    async fn turn_on(&self) -> Result<TravelModeState, String> {
        let saved = self.plan().await.map_err(|f| f.plain())?;
        self.store
            .save(&saved)
            .map_err(|e| Fail::Store(e).plain())?;
        self.apply_pending(saved).await
    }

    /// Reads every previous value and decides the steps. Changes nothing.
    async fn plan(&self) -> Result<Saved, Fail> {
        let cfg = self.host.get().await.map_err(Fail::Host)?;
        let host = host_plan(&cfg);
        let active = self.power.active_scheme().await.map_err(Fail::Power)?;
        let standby = self.read_standby().await;
        let mut effects = host.effects;
        effects.push(effect(
            "Power plan",
            scheme_label(&active),
            "Balanced".into(),
        ));
        effects.push(sleep_effect(standby));
        let mut saved = Saved {
            since_iso: self.now_iso.clone(),
            effects,
            ..Saved::default()
        };
        if !host.previous.is_empty() {
            saved.host = host.previous;
            saved.host_to = host.changes;
            saved.pending.push(Step::Host);
        }
        if let Some(seconds) = standby.filter(|s| *s != 0) {
            saved.standby_seconds = Some(seconds);
            saved.pending.push(Step::Standby);
        }
        if active != BALANCED_GUID {
            saved.scheme = Some(active);
            saved.pending.push(Step::Scheme);
        }
        Ok(saved)
    }

    /// The Balanced plan's AC sleep timeout; a failed or unclear read means "skip it".
    async fn read_standby(&self) -> Option<u32> {
        match self.power.ac_standby_seconds(BALANCED_GUID).await {
            Ok(value) => value,
            Err(e) => {
                tracing::warn!("travel mode: sleep setting not read: {e}");
                None
            }
        }
    }

    async fn apply_pending(&self, mut saved: Saved) -> Result<TravelModeState, String> {
        for step in saved.pending.clone() {
            if let Err(fail) = self.run_step(&mut saved, step).await {
                return Err(self.roll_back(saved, step, &fail).await);
            }
        }
        Ok(on_state(saved))
    }

    async fn run_step(&self, saved: &mut Saved, step: Step) -> Result<(), Fail> {
        match step {
            Step::Host => {
                let changes = json!(saved.host_to);
                self.host.patch(&changes).await.map_err(Fail::Host)?;
            }
            Step::Standby => self
                .power
                .set_ac_standby_seconds(BALANCED_GUID, 0)
                .await
                .map_err(Fail::Power)?,
            Step::Scheme => self
                .power
                .set_scheme(BALANCED_GUID)
                .await
                .map_err(Fail::Power)?,
        }
        saved.pending.retain(|s| *s != step);
        self.store.save(saved).map_err(Fail::Store)
    }

    /// Undoes what a failed ON applied. Steps never tried have nothing to undo; the failed
    /// one stays undoable unless the host plainly refused it. Returns the error to show.
    async fn roll_back(&self, mut saved: Saved, failed: Step, fail: &Fail) -> String {
        let untried: Vec<Step> = saved
            .pending
            .iter()
            .copied()
            .filter(|s| *s != failed)
            .collect();
        for step in untried {
            saved.clear_step(step);
        }
        if failed == Step::Host && matches!(fail, Fail::Host(HostError::Rejected(_))) {
            saved.clear_step(Step::Host);
        }
        saved.pending.clear();
        let restored = self.restore(&mut saved).await;
        self.finish_journal(&saved, restored.errors.is_empty());
        fail.plain()
    }

    /// Deletes the file when everything is restored, else keeps what is left in it.
    fn finish_journal(&self, saved: &Saved, done: bool) {
        let result = if done {
            self.store.clear()
        } else {
            self.store.save(saved)
        };
        if let Err(e) = result {
            tracing::warn!("travel mode: journal not updated: {e}");
        }
    }

    async fn turn_off(&self, mut saved: Saved) -> Result<TravelModeState, String> {
        let restored = self.restore(&mut saved).await;
        if restored.errors.is_empty() {
            self.store.clear().map_err(|e| Fail::Store(e).plain())?;
            return Ok(TravelModeState {
                note: restored.note,
                ..off_state()
            });
        }
        self.finish_journal(&saved, false);
        Err(join_plain(&restored.errors))
    }

    /// Puts back what is still remembered; each part is tried on its own and cleared once done.
    async fn restore(&self, saved: &mut Saved) -> Restored {
        let mut out = Restored::default();
        self.restore_host(saved, &mut out).await;
        self.restore_standby(saved, &mut out).await;
        self.restore_scheme(saved, &mut out).await;
        out
    }

    async fn restore_host(&self, saved: &mut Saved, out: &mut Restored) {
        if saved.host.is_empty() {
            return;
        }
        match self.host.patch(&json!(saved.host)).await {
            Ok(()) => saved.clear_step(Step::Host),
            Err(HostError::Unreachable(detail)) => {
                // No host to put anything back on: drop that part and say so.
                tracing::warn!("travel mode: host unreachable while restoring: {detail}");
                saved.clear_step(Step::Host);
                out.note = Some(NOTE_HOST_GONE.into());
            }
            Err(other) => out.errors.push(Fail::Host(other)),
        }
    }

    async fn restore_standby(&self, saved: &mut Saved, out: &mut Restored) {
        let Some(seconds) = saved.standby_seconds else {
            return;
        };
        match self
            .power
            .set_ac_standby_seconds(BALANCED_GUID, seconds)
            .await
        {
            Ok(()) => saved.clear_step(Step::Standby),
            Err(e) => out.errors.push(Fail::Power(e)),
        }
    }

    async fn restore_scheme(&self, saved: &mut Saved, out: &mut Restored) {
        let Some(guid) = saved.scheme.clone() else {
            return;
        };
        let first = self.power.set_scheme(&guid).await;
        let Err(error) = first else {
            return saved.clear_step(Step::Scheme);
        };
        // The old plan may have been deleted meanwhile: Balanced always exists.
        tracing::warn!("travel mode: old power plan not restored ({error}); using Balanced");
        let fallback = guid != BALANCED_GUID && self.power.set_scheme(BALANCED_GUID).await.is_ok();
        if fallback {
            saved.clear_step(Step::Scheme);
        } else {
            out.errors.push(Fail::Power(error));
        }
    }
}

#[derive(Default)]
struct Restored {
    errors: Vec<Fail>,
    note: Option<String>,
}

fn sleep_effect(standby: Option<u32>) -> TravelEffect {
    let label = "Sleep on mains";
    match standby {
        None => effect(label, UNCHANGED.into(), COULD_NOT_READ.into()),
        Some(seconds) => effect(label, standby_label(seconds), NEVER.into()),
    }
}

fn on_state(saved: Saved) -> TravelModeState {
    TravelModeState {
        enabled: true,
        since_iso: Some(saved.since_iso),
        effects: saved.effects,
        note: None,
    }
}

fn off_state() -> TravelModeState {
    TravelModeState {
        enabled: false,
        since_iso: None,
        effects: Vec::new(),
        note: None,
    }
}

// ---------------------------------------------------------------- real machine

/// The host connection is made only when a call needs it, so reading the state is free.
struct LiveHost<'a>(&'a ApolloService);

fn host_error(e: ApolloError) -> HostError {
    let detail = e.to_string();
    match &e {
        ApolloError::Network(r) if r.is_timeout() => HostError::Timeout(detail),
        ApolloError::Network(r) if r.is_connect() => HostError::Unreachable(detail),
        ApolloError::MissingCredential(_) | ApolloError::Keyring(_) => {
            HostError::Unreachable(detail)
        }
        _ => HostError::Rejected(detail),
    }
}

impl HostConfig for LiveHost<'_> {
    async fn get(&self) -> Result<Value, HostError> {
        let client = self.0.client().await.map_err(host_error)?;
        client.config().await.map_err(host_error)
    }

    async fn patch(&self, changes: &Value) -> Result<(), HostError> {
        let client = self.0.client().await.map_err(host_error)?;
        client.patch_config(changes).await.map_err(host_error)
    }
}

struct Powercfg;

fn powercfg(args: &[String]) -> Result<String, String> {
    let root = std::env::var("SystemRoot").unwrap_or_else(|_| "C:\\Windows".into());
    let mut cmd = std::process::Command::new(PathBuf::from(root).join("System32/powercfg.exe"));
    cmd.args(args);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    let out = cmd
        .output()
        .map_err(|e| format!("powercfg did not start: {e}"))?;
    if out.status.success() {
        Ok(String::from_utf8_lossy(&out.stdout).into_owned())
    } else {
        Err(format!(
            "powercfg {} failed",
            args.first().map_or("", String::as_str)
        ))
    }
}

/// Runs blocking work off the async threads; a call that takes too long is a failure.
async fn run_blocking<T: Send + 'static>(
    limit: Duration,
    work: impl FnOnce() -> Result<T, String> + Send + 'static,
) -> Result<T, String> {
    match tokio::time::timeout(limit, tokio::task::spawn_blocking(work)).await {
        Ok(Ok(result)) => result,
        Ok(Err(e)) => Err(format!("power call did not finish: {e}")),
        Err(_) => Err("power call timed out".into()),
    }
}

async fn powercfg_async(args: &[&str]) -> Result<String, String> {
    let owned: Vec<String> = args.iter().map(ToString::to_string).collect();
    run_blocking(POWERCFG_TIMEOUT, move || powercfg(&owned)).await
}

/// Nothing but a real GUID may reach powercfg as a scheme.
fn checked_guid(guid: &str) -> Result<(), String> {
    if is_guid(guid) {
        Ok(())
    } else {
        Err("not a power plan id".into())
    }
}

impl PowerPlan for Powercfg {
    async fn active_scheme(&self) -> Result<String, String> {
        let out = powercfg_async(&["/getactivescheme"]).await?;
        parse_scheme(&out).ok_or_else(|| "could not read the active power plan".to_string())
    }

    async fn set_scheme(&self, guid: &str) -> Result<(), String> {
        checked_guid(guid)?;
        powercfg_async(&["/setactive", guid]).await.map(drop)
    }

    async fn ac_standby_seconds(&self, guid: &str) -> Result<Option<u32>, String> {
        checked_guid(guid)?;
        let out = powercfg_async(&["/query", guid, "SUB_SLEEP", "STANDBYIDLE"]).await?;
        Ok(parse_ac_standby(&out))
    }

    /// Writes onto the named plan, never "the current one". Windows only applies a changed
    /// value of the ACTIVE plan after it is activated again, so that case re-activates it.
    async fn set_ac_standby_seconds(&self, guid: &str, seconds: u32) -> Result<(), String> {
        checked_guid(guid)?;
        let value = seconds.to_string();
        powercfg_async(&["/setacvalueindex", guid, "SUB_SLEEP", "STANDBYIDLE", &value]).await?;
        let is_active = self
            .active_scheme()
            .await
            .is_ok_and(|a| a.eq_ignore_ascii_case(guid));
        if is_active {
            powercfg_async(&["/setactive", guid]).await?;
        }
        Ok(())
    }
}

struct FileStore(PathBuf);

fn state_path() -> Option<PathBuf> {
    Some(
        directories::BaseDirs::new()?
            .config_dir()
            .join(kynthos_paths::app_id())
            .join(STATE_FILE),
    )
}

impl StateStore for FileStore {
    fn load(&self) -> Result<Option<Saved>, String> {
        let bytes = match std::fs::read(&self.0) {
            Ok(bytes) => bytes,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
            Err(e) => return Err(format!("travel-mode.json could not be read: {e}")),
        };
        let saved: Saved = serde_json::from_slice(&bytes)
            .map_err(|e| format!("travel-mode.json is unreadable: {e}"))?;
        if saved.is_valid() {
            Ok(Some(saved))
        } else {
            Err("travel-mode.json holds an invalid power plan id".into())
        }
    }

    /// Writes a `.new` sibling first, then swaps it in.
    fn save(&self, saved: &Saved) -> Result<(), String> {
        let write = || -> std::io::Result<()> {
            if let Some(dir) = self.0.parent() {
                std::fs::create_dir_all(dir)?;
            }
            let tmp = self.0.with_extension("json.new");
            std::fs::write(&tmp, serde_json::to_vec_pretty(saved)?)?;
            std::fs::rename(tmp, &self.0)
        };
        write().map_err(|e| format!("travel-mode.json could not be saved: {e}"))
    }

    fn clear(&self) -> Result<(), String> {
        match std::fs::remove_file(&self.0) {
            Ok(()) => Ok(()),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
            Err(e) => Err(format!("travel-mode.json could not be removed: {e}")),
        }
    }

    fn quarantine(&self) -> Result<(), String> {
        std::fs::rename(&self.0, self.0.with_extension("json.corrupt"))
            .map_err(|e| format!("travel-mode.json could not be moved aside: {e}"))
    }
}

fn now_iso() -> String {
    crate::ist::iso_string(chrono::Utc::now())
}

fn file_store() -> Result<FileStore, String> {
    state_path()
        .map(FileStore)
        .ok_or_else(|| MSG_NO_FOLDER.to_string())
}

/// Two switches at once would read each other's half-done values as "previous".
static SET_LOCK: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());

/// Whether travel mode is on, since when, and what it changed. The Tauri command
/// `travel_mode_get` (in `commands.rs`, where the command collector finds it) calls this.
pub async fn get_state(svc: &ApolloService) -> Result<TravelModeState, String> {
    let Ok(store) = file_store() else {
        return Ok(off_state());
    };
    let host = LiveHost(svc);
    let travel = Travel {
        host: &host,
        power: &Powercfg,
        store: &store,
        now_iso: now_iso(),
    };
    Ok(travel.get().await)
}

/// Turns travel mode on or off. Off puts back exactly what was remembered. The Tauri command
/// `travel_mode_set` (in `commands.rs`) calls this.
pub async fn set_enabled(svc: &ApolloService, enabled: bool) -> Result<TravelModeState, String> {
    let _one_at_a_time = SET_LOCK.lock().await;
    let store = file_store()?;
    let host = LiveHost(svc);
    let travel = Travel {
        host: &host,
        power: &Powercfg,
        store: &store,
        now_iso: now_iso(),
    };
    travel.set(enabled).await
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::{Arc, Mutex};

    #[derive(Clone, Default)]
    struct FakeStore {
        saved: Arc<Mutex<Option<Saved>>>,
        corrupt: Arc<Mutex<bool>>,
        quarantined: Arc<Mutex<bool>>,
        /// Fail the Nth save (1-based) when set.
        fail_save_at: Arc<Mutex<Option<usize>>>,
        saves: Arc<Mutex<usize>>,
    }

    impl StateStore for FakeStore {
        fn load(&self) -> Result<Option<Saved>, String> {
            if *self.corrupt.lock().unwrap() {
                return Err("garbage".into());
            }
            Ok(self.saved.lock().unwrap().clone())
        }

        fn save(&self, saved: &Saved) -> Result<(), String> {
            let n = {
                let mut saves = self.saves.lock().unwrap();
                *saves += 1;
                *saves
            };
            if *self.fail_save_at.lock().unwrap() == Some(n) {
                return Err("disk full".into());
            }
            *self.saved.lock().unwrap() = Some(saved.clone());
            Ok(())
        }

        fn clear(&self) -> Result<(), String> {
            *self.saved.lock().unwrap() = None;
            *self.corrupt.lock().unwrap() = false;
            Ok(())
        }

        fn quarantine(&self) -> Result<(), String> {
            *self.corrupt.lock().unwrap() = false;
            *self.quarantined.lock().unwrap() = true;
            Ok(())
        }
    }

    struct FakeHost {
        cfg: Mutex<Value>,
        failure: Mutex<Option<HostError>>,
        patches: Mutex<usize>,
        /// Whether the journal existed at each patch (to prove "journal first").
        journal_seen: Mutex<Vec<bool>>,
        store: Option<FakeStore>,
    }

    impl FakeHost {
        fn new(cfg: Value) -> Self {
            Self {
                cfg: Mutex::new(cfg),
                failure: Mutex::new(None),
                patches: Mutex::new(0),
                journal_seen: Mutex::new(Vec::new()),
                store: None,
            }
        }

        fn fail_with(&self, e: Option<HostError>) {
            *self.failure.lock().unwrap() = e;
        }
    }

    impl HostConfig for FakeHost {
        async fn get(&self) -> Result<Value, HostError> {
            if let Some(e @ HostError::Unreachable(_)) = self.failure.lock().unwrap().clone() {
                return Err(e);
            }
            Ok(self.cfg.lock().unwrap().clone())
        }

        async fn patch(&self, changes: &Value) -> Result<(), HostError> {
            if let Some(store) = &self.store {
                let seen = store.saved.lock().unwrap().is_some();
                self.journal_seen.lock().unwrap().push(seen);
            }
            if let Some(e) = self.failure.lock().unwrap().clone() {
                return Err(e);
            }
            *self.patches.lock().unwrap() += 1;
            let mut cfg = self.cfg.lock().unwrap();
            for (k, v) in changes.as_object().unwrap() {
                cfg[k] = v.clone();
            }
            Ok(())
        }
    }

    struct FakePower {
        scheme: Mutex<String>,
        standby: Mutex<Option<u32>>,
        readable: bool,
        bad_schemes: Mutex<Vec<String>>,
        fail_standby_write: Mutex<bool>,
        calls: Mutex<Vec<String>>,
    }

    impl FakePower {
        fn new(scheme: &str, standby: u32, readable: bool) -> Self {
            Self {
                scheme: Mutex::new(scheme.into()),
                standby: Mutex::new(Some(standby)),
                readable,
                bad_schemes: Mutex::new(Vec::new()),
                fail_standby_write: Mutex::new(false),
                calls: Mutex::new(Vec::new()),
            }
        }
    }

    impl PowerPlan for FakePower {
        async fn active_scheme(&self) -> Result<String, String> {
            Ok(self.scheme.lock().unwrap().clone())
        }

        async fn set_scheme(&self, guid: &str) -> Result<(), String> {
            if self.bad_schemes.lock().unwrap().iter().any(|g| g == guid) {
                return Err("denied".into());
            }
            self.calls.lock().unwrap().push(format!("scheme {guid}"));
            *self.scheme.lock().unwrap() = guid.into();
            Ok(())
        }

        async fn ac_standby_seconds(&self, guid: &str) -> Result<Option<u32>, String> {
            assert_eq!(guid, BALANCED_GUID, "sleep is read from the explicit plan");
            Ok(if self.readable {
                *self.standby.lock().unwrap()
            } else {
                None
            })
        }

        async fn set_ac_standby_seconds(&self, guid: &str, seconds: u32) -> Result<(), String> {
            assert_eq!(guid, BALANCED_GUID, "sleep is written to the explicit plan");
            if *self.fail_standby_write.lock().unwrap() {
                return Err("denied".into());
            }
            self.calls
                .lock()
                .unwrap()
                .push(format!("standby {seconds}"));
            *self.standby.lock().unwrap() = Some(seconds);
            Ok(())
        }
    }

    fn host_cfg() -> Value {
        json!({
            "frame_limiter_enable": "disabled", "frame_limiter_fps_limit": 0,
            "nvenc_preset": 4, "nvenc_twopass": "quarter_res", "nvenc_spatial_aq": "enabled",
            "other": "keep"
        })
    }

    const OTHER_GUID: &str = "8c5e7fda-e8bf-4a96-9a85-a6e23a8c635c";

    fn rig(standby: u32, readable: bool) -> (FakeHost, FakePower, FakeStore) {
        (
            FakeHost::new(host_cfg()),
            FakePower::new(OTHER_GUID, standby, readable),
            FakeStore::default(),
        )
    }

    fn travel<'a>(
        h: &'a FakeHost,
        p: &'a FakePower,
        s: &'a FakeStore,
    ) -> Travel<'a, FakeHost, FakePower, FakeStore> {
        Travel {
            host: h,
            power: p,
            store: s,
            now_iso: "2026-10-24T09:00:00+05:30".into(),
        }
    }

    const QUERY_HEAD: &str = "  Power Setting GUID: 29f6c1db-86da-48c5-9fdb-f2b67b1f44da  (Sleep after)\n\
        Minimum Possible Setting: 0x00000000\n    Maximum Possible Setting: 0xffffffff\n\
        Possible Settings increment: 0x00000001\n    Possible Settings units: Seconds\n";

    #[test]
    fn reads_scheme_from_powercfg_output() {
        let scheme =
            parse_scheme("Power Scheme GUID: 381B4222-F694-41F0-9685-FF5BB260DF2E  (Balanced)\n");
        assert_eq!(scheme.as_deref(), Some(BALANCED_GUID));
        assert_eq!(parse_scheme("nothing here"), None);
    }

    #[test]
    fn reads_ac_standby_in_the_normal_layout() {
        let query = format!(
            "{QUERY_HEAD}Current AC Power Setting Index: 0x00000708\n    Current DC Power Setting Index: 0x00000258\n"
        );
        assert_eq!(parse_ac_standby(&query), Some(1800));
        assert_eq!(parse_ac_standby("garbage"), None);
    }

    #[test]
    fn ac_standby_without_a_dc_line_is_not_guessed() {
        // A desktop prints no DC line: the old parser took the increment (1 second).
        let query = format!("{QUERY_HEAD}Current AC Power Setting Index: 0x00000708\n");
        assert_eq!(parse_ac_standby(&query), None);
    }

    #[test]
    fn ac_standby_with_only_an_increment_line_is_not_guessed() {
        let query = format!("{QUERY_HEAD}Current AC Power Setting Index: 0x00000001\n");
        assert_eq!(parse_ac_standby(&query), None);
        let tiny = format!(
            "{QUERY_HEAD}Current AC Power Setting Index: 0x00000005\nCurrent DC Power Setting Index: 0x00000258\n"
        );
        assert_eq!(
            parse_ac_standby(&tiny),
            None,
            "1..59 seconds is implausible"
        );
        let never = format!(
            "{QUERY_HEAD}Current AC Power Setting Index: 0x00000000\nCurrent DC Power Setting Index: 0x00000258\n"
        );
        assert_eq!(parse_ac_standby(&never), Some(0));
    }

    #[test]
    fn only_a_whole_guid_passes_the_guid_check() {
        assert!(is_guid(OTHER_GUID));
        assert!(!is_guid("8c5e7fda-e8bf-4a96-9a85-a6e23a8c635c /setactive"));
        assert!(!is_guid("--help"));
        assert!(!is_guid(""));
        assert!(checked_guid("SCHEME_CURRENT").is_err());
    }

    #[test]
    fn host_plan_changes_only_differing_keys_and_keeps_types() {
        let plan = host_plan(&json!({
            "frame_limiter_enable": "enabled", "frame_limiter_fps_limit": "30",
            "nvenc_preset": "4", "nvenc_twopass": "disabled", "nvenc_spatial_aq": "enabled"
        }));
        assert_eq!(
            json!(plan.changes),
            json!({ "nvenc_preset": "1", "nvenc_spatial_aq": "disabled" })
        );
        assert_eq!(plan.previous["nvenc_preset"], json!("4"));
        assert_eq!(
            plan.effects[0],
            effect("Frame limit", "30 fps".into(), "30 fps".into())
        );
    }

    #[test]
    fn host_plan_with_unlisted_keys_still_enables_the_limiter_and_says_what_it_skipped() {
        let plan = host_plan(&json!({ "other": 1 }));
        assert_eq!(
            json!(plan.changes),
            json!({ "frame_limiter_enable": "enabled" })
        );
        assert_eq!(plan.previous["frame_limiter_enable"], json!("disabled"));
        assert_eq!(
            plan.effects[0],
            effect("Frame limit", DEFAULT_VALUE.into(), NOT_CHANGED.into())
        );
        assert_eq!(
            plan.effects[1],
            effect("Encoder", DEFAULT_VALUE.into(), NOT_CHANGED.into())
        );
    }

    #[tokio::test]
    async fn absent_limiter_key_is_set_on_and_put_back_off() {
        let h = FakeHost::new(json!({ "frame_limiter_fps_limit": 0, "nvenc_preset": 4 }));
        let (_, p, s) = rig(1800, true);
        let t = travel(&h, &p, &s);
        t.set(true).await.unwrap();
        assert_eq!(
            h.cfg.lock().unwrap()["frame_limiter_enable"],
            json!("enabled")
        );
        t.set(false).await.unwrap();
        assert_eq!(
            h.cfg.lock().unwrap()["frame_limiter_enable"],
            json!("disabled")
        );
        assert_eq!(h.cfg.lock().unwrap()["nvenc_preset"], json!(4));
    }

    #[tokio::test]
    async fn on_then_off_restores_exactly_what_was_there() {
        let (h, p, s) = rig(1800, true);
        let t = travel(&h, &p, &s);
        let on = t.set(true).await.unwrap();
        assert!(on.enabled && on.since_iso.as_deref() == Some("2026-10-24T09:00:00+05:30"));
        let cfg = h.cfg.lock().unwrap().clone();
        assert_eq!(cfg["frame_limiter_fps_limit"], json!(30));
        assert_eq!(cfg["frame_limiter_enable"], json!("enabled"));
        assert_eq!(
            (cfg["nvenc_preset"].clone(), cfg["nvenc_twopass"].clone()),
            (json!(1), json!("disabled"))
        );
        assert_eq!(*p.scheme.lock().unwrap(), BALANCED_GUID);
        assert_eq!(*p.standby.lock().unwrap(), Some(0));
        let labels: Vec<_> = on.effects.iter().map(|e| e.label.as_str()).collect();
        assert_eq!(
            labels,
            ["Frame limit", "Encoder", "Power plan", "Sleep on mains"]
        );
        assert_eq!(
            on.effects[2],
            effect("Power plan", "your previous plan".into(), "Balanced".into())
        );
        assert_eq!(on.effects[3].from, "after 30 min");

        assert_eq!(
            t.set(true).await.unwrap(),
            on,
            "ON when ON returns the state"
        );
        assert_eq!(*h.patches.lock().unwrap(), 1);
        assert_eq!(t.get().await, on);

        let off = t.set(false).await.unwrap();
        assert!(!off.enabled && off.effects.is_empty() && off.note.is_none());
        assert_eq!(*h.cfg.lock().unwrap(), host_cfg());
        assert_eq!(*p.scheme.lock().unwrap(), OTHER_GUID);
        assert_eq!(*p.standby.lock().unwrap(), Some(1800));
        assert!(s.saved.lock().unwrap().is_none());
        assert_eq!(t.set(false).await.unwrap(), off, "OFF when OFF is a no-op");
    }

    #[tokio::test]
    async fn the_journal_exists_before_the_first_change() {
        let (mut h, p, s) = rig(1800, true);
        h.store = Some(s.clone());
        travel(&h, &p, &s).set(true).await.unwrap();
        assert_eq!(*h.journal_seen.lock().unwrap(), [true]);
    }

    #[tokio::test]
    async fn journal_records_previous_values_and_pending_steps() {
        let (h, p, s) = rig(1800, true);
        *s.fail_save_at.lock().unwrap() = Some(2); // the save after the first step
        let _ = travel(&h, &p, &s).set(true).await;
        // The first save (before any change) held everything needed to undo.
        // After the failure the rollback finished, so the file is gone and the machine is as before.
        assert!(s.saved.lock().unwrap().is_none());
        assert_eq!(*h.cfg.lock().unwrap(), host_cfg());
        assert_eq!(*p.scheme.lock().unwrap(), OTHER_GUID);
        assert_eq!(*p.standby.lock().unwrap(), Some(1800));
    }

    #[tokio::test]
    async fn crash_after_the_host_change_leaves_a_journal_off_can_finish() {
        let (h, p, s) = rig(1800, true);
        // Simulate the crash: the journal as written first, then only the host step done.
        let t = travel(&h, &p, &s);
        let mut saved = t.plan().await.map_err(|f| f.plain()).unwrap();
        s.save(&saved).unwrap();
        h.patch(&json!(saved.host_to)).await.unwrap();
        saved.pending.retain(|st| *st != Step::Host);
        s.save(&saved).unwrap();
        assert!(t.get().await.enabled);

        let off = t.set(false).await.unwrap();
        assert!(!off.enabled);
        assert_eq!(*h.cfg.lock().unwrap(), host_cfg());
        assert_eq!(*p.scheme.lock().unwrap(), OTHER_GUID);
        assert_eq!(*p.standby.lock().unwrap(), Some(1800));
        assert!(s.saved.lock().unwrap().is_none());
    }

    #[tokio::test]
    async fn a_second_on_finishes_the_steps_a_crash_left() {
        let (h, p, s) = rig(1800, true);
        let t = travel(&h, &p, &s);
        let saved = t.plan().await.map_err(|f| f.plain()).unwrap();
        s.save(&saved).unwrap();
        let on = t.set(true).await.unwrap();
        assert!(on.enabled);
        assert_eq!(*p.scheme.lock().unwrap(), BALANCED_GUID);
        assert_eq!(*p.standby.lock().unwrap(), Some(0));
        assert!(s.saved.lock().unwrap().as_ref().unwrap().pending.is_empty());
    }

    #[tokio::test]
    async fn timed_out_patch_is_still_restorable() {
        let (h, p, s) = rig(1800, true);
        h.fail_with(Some(HostError::Timeout("slow".into())));
        let err = travel(&h, &p, &s).set(true).await.unwrap_err();
        assert_eq!(err, MSG_HOST_SLOW);
        // The rollback could not reach the host either, so the host part is kept for OFF.
        let kept = s.saved.lock().unwrap().clone().unwrap();
        assert_eq!(kept.host["nvenc_preset"], json!(4));
        h.fail_with(None);
        travel(&h, &p, &s).set(false).await.unwrap();
        assert_eq!(*h.cfg.lock().unwrap(), host_cfg());
        assert!(s.saved.lock().unwrap().is_none());
    }

    #[tokio::test]
    async fn unreadable_sleep_setting_is_skipped_and_said_so() {
        let (h, p, s) = rig(1800, false);
        let on = travel(&h, &p, &s).set(true).await.unwrap();
        assert_eq!(
            on.effects[3],
            effect("Sleep on mains", UNCHANGED.into(), COULD_NOT_READ.into())
        );
        assert_eq!(*p.standby.lock().unwrap(), Some(1800));
        travel(&h, &p, &s).set(false).await.unwrap();
        assert!(
            !p.calls
                .lock()
                .unwrap()
                .iter()
                .any(|c| c.starts_with("standby"))
        );
    }

    #[tokio::test]
    async fn failed_restore_keeps_exactly_the_remaining_steps() {
        let (h, p, s) = rig(1800, true);
        let t = travel(&h, &p, &s);
        t.set(true).await.unwrap();
        h.fail_with(Some(HostError::Rejected("nope".into())));
        let err = t.set(false).await.unwrap_err();
        assert_eq!(
            err, MSG_HOST_REJECTED,
            "plain words, never the technical text"
        );
        let kept = s.saved.lock().unwrap().clone().unwrap();
        assert!(!kept.host.is_empty());
        assert_eq!(
            (kept.scheme, kept.standby_seconds),
            (None, None),
            "finished parts are not repeated"
        );
        assert_eq!(*p.scheme.lock().unwrap(), OTHER_GUID);
        h.fail_with(None);
        let calls_before = p.calls.lock().unwrap().len();
        t.set(false).await.unwrap();
        assert_eq!(p.calls.lock().unwrap().len(), calls_before);
        assert_eq!(*h.cfg.lock().unwrap(), host_cfg());
        assert!(s.saved.lock().unwrap().is_none());
    }

    #[tokio::test]
    async fn failed_turn_on_rolls_back_and_leaves_no_file() {
        let (h, p, s) = rig(1800, true);
        p.bad_schemes.lock().unwrap().push(BALANCED_GUID.into());
        let err = travel(&h, &p, &s).set(true).await.unwrap_err();
        assert_eq!(err, MSG_POWER);
        assert_eq!(*h.cfg.lock().unwrap(), host_cfg());
        assert_eq!(*p.standby.lock().unwrap(), Some(1800));
        assert!(s.saved.lock().unwrap().is_none());
    }

    #[tokio::test]
    async fn failed_rollback_keeps_the_file_with_the_remaining_steps() {
        let (h, p, s) = rig(1800, true);
        p.bad_schemes.lock().unwrap().push(BALANCED_GUID.into());
        // Restoring the sleep value is refused too.
        let t = travel(&h, &p, &s);
        let saved = t.plan().await.map_err(|f| f.plain()).unwrap();
        s.save(&saved).unwrap();
        *p.fail_standby_write.lock().unwrap() = true;
        // ON: host applied, then standby write fails -> rollback of standby fails too.
        let err = t.set(true).await.unwrap_err();
        assert_eq!(err, MSG_POWER);
        let kept = s.saved.lock().unwrap().clone().unwrap();
        assert!(kept.host.is_empty(), "the host part was put back");
        assert_eq!(kept.standby_seconds, Some(1800));
        assert_eq!(kept.scheme, None, "never reached, nothing to undo");
        assert_eq!(*h.cfg.lock().unwrap(), host_cfg());
    }

    #[tokio::test]
    async fn failed_save_after_a_step_rolls_that_step_back() {
        let (h, p, s) = rig(1800, true);
        *s.fail_save_at.lock().unwrap() = Some(3); // journal, host done, standby done -> fails
        let err = travel(&h, &p, &s).set(true).await.unwrap_err();
        assert_eq!(err, MSG_SAVE);
        assert_eq!(*h.cfg.lock().unwrap(), host_cfg());
        assert_eq!(*p.standby.lock().unwrap(), Some(1800));
        assert_eq!(*p.scheme.lock().unwrap(), OTHER_GUID);
        assert!(s.saved.lock().unwrap().is_none());
    }

    #[tokio::test]
    async fn missing_old_plan_falls_back_to_balanced_and_finishes() {
        let (h, p, s) = rig(1800, true);
        let t = travel(&h, &p, &s);
        t.set(true).await.unwrap();
        p.bad_schemes.lock().unwrap().push(OTHER_GUID.into());
        let off = t.set(false).await.unwrap();
        assert!(!off.enabled);
        assert_eq!(*p.scheme.lock().unwrap(), BALANCED_GUID);
        assert!(s.saved.lock().unwrap().is_none());
    }

    #[tokio::test]
    async fn unreachable_host_on_off_restores_power_and_finishes_with_a_note() {
        let (h, p, s) = rig(1800, true);
        let t = travel(&h, &p, &s);
        t.set(true).await.unwrap();
        h.fail_with(Some(HostError::Unreachable("refused".into())));
        let off = t.set(false).await.unwrap();
        assert!(!off.enabled);
        assert_eq!(off.note.as_deref(), Some(NOTE_HOST_GONE));
        assert_eq!(*p.scheme.lock().unwrap(), OTHER_GUID);
        assert_eq!(*p.standby.lock().unwrap(), Some(1800));
        assert!(s.saved.lock().unwrap().is_none());
    }

    #[tokio::test]
    async fn host_unreachable_when_turning_on_changes_nothing() {
        let (h, p, s) = rig(1800, true);
        h.fail_with(Some(HostError::Unreachable("refused".into())));
        let err = travel(&h, &p, &s).set(true).await.unwrap_err();
        assert_eq!(err, MSG_HOST_UNREACHABLE);
        assert!(s.saved.lock().unwrap().is_none());
        assert_eq!(*p.scheme.lock().unwrap(), OTHER_GUID);
    }

    #[tokio::test]
    async fn corrupt_file_reads_as_off_and_off_clears_it_with_a_note() {
        let (h, p, s) = rig(1800, true);
        *s.corrupt.lock().unwrap() = true;
        let t = travel(&h, &p, &s);
        assert_eq!(t.get().await, off_state());
        let off = t.set(false).await.unwrap();
        assert_eq!(off.note.as_deref(), Some(NOTE_CORRUPT));
        assert!(!*s.corrupt.lock().unwrap());
    }

    #[tokio::test]
    async fn corrupt_file_is_set_aside_when_turning_on() {
        let (h, p, s) = rig(1800, true);
        *s.corrupt.lock().unwrap() = true;
        let on = travel(&h, &p, &s).set(true).await.unwrap();
        assert!(on.enabled);
        assert!(*s.quarantined.lock().unwrap());
    }

    #[tokio::test]
    async fn slow_blocking_call_is_a_failure() {
        let slow = run_blocking(Duration::from_millis(50), || {
            std::thread::sleep(Duration::from_millis(500));
            Ok(1)
        })
        .await;
        assert_eq!(slow, Err("power call timed out".to_string()));
        let fast = run_blocking(Duration::from_secs(5), || Ok(2)).await;
        assert_eq!(fast, Ok(2));
    }

    #[test]
    fn file_store_round_trips_clears_and_sets_a_bad_file_aside() {
        let dir = std::env::temp_dir().join(format!("kynthos-travel-test-{}", std::process::id()));
        let store = FileStore(dir.join(STATE_FILE));
        assert_eq!(store.load().unwrap(), None);
        let saved = Saved {
            since_iso: "x".into(),
            scheme: Some(OTHER_GUID.into()),
            ..Saved::default()
        };
        store.save(&saved).unwrap();
        assert_eq!(store.load().unwrap(), Some(saved));
        assert!(!dir.join("travel-mode.json.new").exists());
        store.clear().unwrap();
        store.clear().unwrap();
        assert_eq!(store.load().unwrap(), None);

        std::fs::write(dir.join(STATE_FILE), b"not json").unwrap();
        assert!(store.load().is_err());
        store.quarantine().unwrap();
        assert!(dir.join("travel-mode.json.corrupt").exists());
        assert_eq!(store.load().unwrap(), None);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn a_tampered_plan_id_makes_the_file_unreadable() {
        let dir = std::env::temp_dir().join(format!("kynthos-travel-guid-{}", std::process::id()));
        let store = FileStore(dir.join(STATE_FILE));
        let evil = Saved {
            since_iso: "x".into(),
            scheme: Some("/setactive evil".into()),
            ..Saved::default()
        };
        store.save(&evil).unwrap();
        assert!(store.load().is_err());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn state_serializes_camel_case_and_skips_an_empty_note() {
        let v = serde_json::to_value(off_state()).unwrap();
        assert_eq!(
            v,
            json!({ "enabled": false, "sinceIso": null, "effects": [] })
        );
        let noted = TravelModeState {
            note: Some("hi".into()),
            ..off_state()
        };
        assert_eq!(serde_json::to_value(noted).unwrap()["note"], json!("hi"));
    }
}
