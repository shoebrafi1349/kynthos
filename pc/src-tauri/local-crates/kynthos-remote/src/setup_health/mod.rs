//! Setup and health (round 98, approved 2026-12-16): nine checks of what Kynthos needs on this PC,
//! each with a status, a plain summary, what it is for, setup steps, official links and, where it
//! is safe, a Fix. The PC app shows them on its Setup and health page (Tauri commands below) and
//! the phone reads the same list from the remote API:
//!
//! - `GET  /pc/setup-health`        the report (reused for `CACHE_FOR`, then checked again)
//! - `POST /pc/setup-health/check`  `{"id"?: "host"}`: check one item (or all) now; answers the report
//! - `POST /pc/setup-health/fix`    `{"id": "firewall"}`: `200` report, `202 {"state":"waitingOnPc",
//!   "message"}` when Windows asks for permission on the PC, `409 {"error":"failed","message"}`,
//!   `400` for an unknown id or an item without a Fix.
//!
//! The checks live in `net` (host, firewall, tailscale) and `pc` (wol, lights, temps, art, unlock,
//! updates). Every check is read only; only `fix` changes anything.

pub mod net;
pub mod pc;

use crate::Shared;
use axum::{
    Json, Router,
    http::StatusCode,
    response::{IntoResponse, Response},
    routing::{get, post},
};
use serde::{Deserialize, Serialize};
use serde_json::json;
use specta::{Type, specta};
use std::collections::BTreeMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};

/// The items in the order both apps show them.
pub const IDS: [&str; 9] = [
    "host",
    "firewall",
    "tailscale",
    "wol",
    "lights",
    "temps",
    "art",
    "unlock",
    "updates",
];

/// How long a report is reused before a GET checks again.
const CACHE_FOR: Duration = Duration::from_secs(60);
/// The longest one check may take before it is reported as not answering.
const CHECK_TIMEOUT: Duration = Duration::from_secs(20);

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum Status {
    /// Set up and working.
    Ready,
    /// Not set up yet, and Kynthos needs it (or the person asked for it).
    Needs,
    /// Set up but not working right now.
    Problem,
    /// Not set up, and Kynthos works fine without it.
    Optional,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct Link {
    pub label: String,
    pub url: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct FixInfo {
    /// The button text, for example "Fix the firewall rule".
    pub label: String,
    /// True when Windows will ask for permission on the PC.
    pub admin: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct Item {
    pub id: String,
    pub title: String,
    pub status: Status,
    /// True when Kynthos works without it (shown under "Optional extras").
    pub optional: bool,
    /// One plain sentence: what Kynthos found.
    pub summary: String,
    /// One plain sentence: what it is for.
    pub purpose: String,
    /// Plain setup steps for a person (shown when the row is opened).
    pub steps: Vec<String>,
    /// Official pages only.
    pub links: Vec<Link>,
    /// What Fix does, or `None` when there is no safe automatic fix.
    pub fix: Option<FixInfo>,
    /// Extra facts the pages may show, for example `{"version": "2.18.9"}`.
    pub detail: BTreeMap<String, String>,
}

impl Item {
    /// An item with its fixed texts and no findings yet.
    pub fn new(id: &str, title: &str, purpose: &str, optional: bool) -> Self {
        Item {
            id: id.into(),
            title: title.into(),
            status: Status::Optional,
            optional,
            summary: String::new(),
            purpose: purpose.into(),
            steps: Vec::new(),
            links: Vec::new(),
            fix: None,
            detail: BTreeMap::new(),
        }
    }

    pub fn status(mut self, status: Status, summary: impl Into<String>) -> Self {
        self.status = status;
        self.summary = summary.into();
        self
    }

    pub fn step(mut self, text: impl Into<String>) -> Self {
        self.steps.push(text.into());
        self
    }

    pub fn link(mut self, label: &str, url: &str) -> Self {
        self.links.push(Link {
            label: label.into(),
            url: url.into(),
        });
        self
    }

    pub fn fix(mut self, label: &str, admin: bool) -> Self {
        self.fix = Some(FixInfo {
            label: label.into(),
            admin,
        });
        self
    }

    pub fn detail(mut self, key: &str, value: impl Into<String>) -> Self {
        self.detail.insert(key.into(), value.into());
        self
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct Report {
    /// Local time of the newest check, "18:42".
    pub checked_at: String,
    pub ready: u32,
    pub total: u32,
    pub items: Vec<Item>,
}

/// What a Fix did.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum FixResult {
    /// Finished; check again to see the new state.
    Done,
    /// Windows is asking for permission on the PC (or the person must finish something there).
    WaitingOnPc(String),
    /// It did not work; a plain sentence why.
    Failed(String),
}

/// The Tauri answer to a Fix: `state` is "done", "waitingOnPc" or "failed".
#[derive(Debug, Clone, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct FixReply {
    pub state: String,
    pub message: String,
    pub report: Report,
}

// ------------------------------------------------------------------ checks

/// The name a person sees for a check, also when it never got to answer.
fn title_of(id: &str) -> &str {
    match id {
        "host" => net::HOST_TITLE,
        "firewall" => net::FIREWALL_TITLE,
        "tailscale" => net::TAILSCALE_TITLE,
        "wol" => pc::WOL_TITLE,
        "lights" => pc::LIGHTS_TITLE,
        "temps" => pc::TEMPS_TITLE,
        "art" => pc::ART_TITLE,
        "unlock" => pc::UNLOCK_TITLE,
        "updates" => pc::UPDATES_TITLE,
        other => other,
    }
}

/// Runs one check, with a time limit.
async fn check_one(id: &str) -> Item {
    let run = async {
        match id {
            "host" | "firewall" | "tailscale" => net::check(id).await,
            _ => pc::check(id).await,
        }
    };
    match tokio::time::timeout(CHECK_TIMEOUT, run).await {
        Ok(item) => item,
        Err(_) => Item::new(id, title_of(id), "", false).status(
            Status::Problem,
            "This check did not answer in time. Press Check to try again.",
        ),
    }
}

async fn fix_one(id: &str) -> FixResult {
    match id {
        "host" | "firewall" | "tailscale" => net::fix(id).await,
        _ => pc::fix(id).await,
    }
}

fn now_hhmm() -> String {
    chrono::Local::now().format("%H:%M").to_string()
}

/// Builds the report from items in `IDS` order.
pub fn summarize(items: Vec<Item>, checked_at: String) -> Report {
    let ready = items.iter().filter(|i| i.status == Status::Ready).count() as u32;
    Report {
        checked_at,
        ready,
        total: items.len() as u32,
        items,
    }
}

static CACHE: Mutex<Option<(Instant, Report)>> = Mutex::new(None);

fn cached() -> Option<Report> {
    let guard = CACHE.lock().unwrap_or_else(|e| e.into_inner());
    guard
        .as_ref()
        .filter(|(at, _)| at.elapsed() < CACHE_FOR)
        .map(|(_, r)| r.clone())
}

fn store(report: &Report) {
    let mut guard = CACHE.lock().unwrap_or_else(|e| e.into_inner());
    *guard = Some((Instant::now(), report.clone()));
    drop(guard);
    // Nobody listening is fine (Activity may not have started).
    let _ = fresh_reports().send(report.clone());
}

static FRESH: std::sync::OnceLock<tokio::sync::broadcast::Sender<Report>> =
    std::sync::OnceLock::new();

fn fresh_reports() -> &'static tokio::sync::broadcast::Sender<Report> {
    FRESH.get_or_init(|| tokio::sync::broadcast::channel(4).0)
}

/// Every freshly produced report (from any caller), so Activity needs no checks of its own.
pub fn subscribe_fresh() -> tokio::sync::broadcast::Receiver<Report> {
    fresh_reports().subscribe()
}

/// The report: the cached one while fresh (unless `force`), else every check run at once.
pub async fn report(force: bool) -> Report {
    if !force && let Some(r) = cached() {
        return r;
    }
    let tasks: Vec<_> = IDS
        .iter()
        .map(|id| tokio::spawn(async move { check_one(id).await }))
        .collect();
    let mut items = Vec::with_capacity(IDS.len());
    for (task, id) in tasks.into_iter().zip(IDS) {
        items.push(task.await.unwrap_or_else(|_| {
            Item::new(id, title_of(id), "", false)
                .status(Status::Problem, "This check stopped unexpectedly.")
        }));
    }
    let r = summarize(items, now_hhmm());
    store(&r);
    r
}

/// Checks one item again and puts it into the report.
pub async fn recheck(id: &str) -> Report {
    let mut r = report(false).await;
    let item = check_one(id).await;
    if let Some(slot) = r.items.iter_mut().find(|i| i.id == id) {
        *slot = item;
    }
    let r = summarize(r.items, now_hhmm());
    store(&r);
    r
}

fn known(id: &str) -> bool {
    IDS.contains(&id)
}

/// Runs a Fix after checking that the item offers one right now.
pub async fn run_fix(id: &str) -> Result<FixResult, String> {
    if !known(id) {
        return Err(format!("There is no setup item called \"{id}\"."));
    }
    let current = check_one(id).await;
    if current.fix.is_none() {
        return Err(format!(
            "{} has nothing to fix automatically right now.",
            current.title
        ));
    }
    Ok(fix_one(id).await)
}

// ------------------------------------------------------------------ remote API

#[derive(Deserialize, Default)]
struct CheckBody {
    id: Option<String>,
}

#[derive(Deserialize)]
struct FixBody {
    id: String,
}

async fn get_report() -> Response {
    Json(report(false).await).into_response()
}

async fn post_check(body: Option<Json<CheckBody>>) -> Response {
    let id = body.and_then(|Json(b)| b.id);
    match id {
        Some(id) if !known(&id) => bad_request(&format!("There is no setup item called \"{id}\".")),
        Some(id) => Json(recheck(&id).await).into_response(),
        None => Json(report(true).await).into_response(),
    }
}

/// What the phone hears while a Fix that needs Windows' permission runs on the PC.
const PRESS_YES: &str =
    "Windows is asking for permission on the PC. Press Yes there, then check again.";

/// The phone's Fix. A Fix that raises a Windows prompt runs in the background (the prompt may
/// wait for someone to walk to the PC), so the phone hears `202 waitingOnPc` at once and checks
/// again; the cache is refreshed when the Fix ends.
async fn post_fix(Json(body): Json<FixBody>) -> Response {
    if !known(&body.id) {
        return bad_request(&format!("There is no setup item called \"{}\".", body.id));
    }
    let current = check_one(&body.id).await;
    match &current.fix {
        None => {
            return bad_request(&format!(
                "{} has nothing to fix automatically right now.",
                current.title
            ));
        }
        Some(f) if f.admin => {
            let id = body.id.clone();
            tokio::spawn(async move {
                let result = fix_one(&id).await;
                if let FixResult::Failed(m) = &result {
                    tracing::warn!("setup and health: the {id} fix did not work: {m}");
                }
                recheck(&id).await;
            });
            return waiting(PRESS_YES);
        }
        Some(_) => {}
    }
    match fix_one(&body.id).await {
        FixResult::Done => Json(recheck(&body.id).await).into_response(),
        FixResult::WaitingOnPc(message) => waiting(&message),
        FixResult::Failed(message) => (
            StatusCode::CONFLICT,
            Json(json!({ "error": "failed", "message": message })),
        )
            .into_response(),
    }
}

fn waiting(message: &str) -> Response {
    (
        StatusCode::ACCEPTED,
        Json(json!({ "state": "waitingOnPc", "message": message })),
    )
        .into_response()
}

fn bad_request(message: &str) -> Response {
    (
        StatusCode::BAD_REQUEST,
        Json(json!({ "error": "badRequest", "message": message })),
    )
        .into_response()
}

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/pc/setup-health", get(get_report))
        .route("/pc/setup-health/check", post(post_check))
        .route("/pc/setup-health/fix", post(post_fix))
}

// ------------------------------------------------------------------ PC app commands

/// The Setup and health report (cached for a minute).
#[tauri::command]
#[specta]
pub async fn setup_health_list() -> Result<Report, String> {
    Ok(report(false).await)
}

/// Checks one item (or every item when `id` is empty) now.
#[tauri::command]
#[specta]
pub async fn setup_health_check(id: Option<String>) -> Result<Report, String> {
    match id {
        Some(id) if !known(&id) => Err(format!("There is no setup item called \"{id}\".")),
        Some(id) => Ok(recheck(&id).await),
        None => Ok(report(true).await),
    }
}

/// Runs one item's Fix. Windows may ask for permission on this PC first.
#[tauri::command]
#[specta]
pub async fn setup_health_fix(id: String) -> Result<FixReply, String> {
    let (state, message) = match run_fix(&id).await? {
        FixResult::Done => ("done", String::new()),
        FixResult::WaitingOnPc(m) => ("waitingOnPc", m),
        FixResult::Failed(m) => ("failed", m),
    };
    Ok(FixReply {
        state: state.into(),
        message,
        report: recheck(&id).await,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_check_has_a_name_for_people() {
        for id in IDS {
            assert_ne!(title_of(id), id, "{id} would show its own id");
        }
    }

    #[test]
    fn the_summary_counts_ready_items() {
        let items = vec![
            Item::new("host", "Streaming host", "", false).status(Status::Ready, "ok"),
            Item::new("firewall", "Firewall", "", false).status(Status::Problem, "no"),
            Item::new("art", "Game art", "", true).status(Status::Optional, "-"),
        ];
        let r = summarize(items, "18:42".into());
        assert_eq!((r.ready, r.total), (1, 3));
        assert_eq!(r.checked_at, "18:42");
    }

    #[test]
    fn the_report_serialises_in_the_shape_the_phone_reads() {
        let item = Item::new(
            "firewall",
            "Firewall",
            "Lets your phone reach this PC.",
            false,
        )
        .status(Status::Needs, "No Kynthos rule yet.")
        .step("Press Fix.")
        .link("Windows Firewall help", "https://support.microsoft.com/")
        .fix("Fix the firewall rule", true)
        .detail("rule", "Kynthos");
        let v = serde_json::to_value(summarize(vec![item], "09:05".into())).unwrap();
        let i = &v["items"][0];
        assert_eq!(i["status"], "needs");
        assert_eq!(i["optional"], false);
        assert_eq!(i["fix"]["label"], "Fix the firewall rule");
        assert_eq!(i["fix"]["admin"], true);
        assert_eq!(i["links"][0]["url"], "https://support.microsoft.com/");
        assert_eq!(i["detail"]["rule"], "Kynthos");
        assert_eq!(v["ready"], 0);
    }

    #[test]
    fn every_id_is_known_and_nothing_else_is() {
        for id in IDS {
            assert!(known(id));
        }
        assert!(!known("fans"));
        assert!(!known(""));
    }
}
