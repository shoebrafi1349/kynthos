//! Stream health (round-3-phone.html, "Stream health"): when a stream ends,
//! the phone or TV that played it sends a short report: how long, average
//! fps, frames dropped, round-trip time and why it ended. Each is appended
//! to `logs\streams\YYYY-MM.jsonl` on the PC, with the device's name, and
//! `GET /streams/reports` lists the recent ones, newest first.

use crate::Shared;
use crate::auth::PairedDevice;
use crate::routes::{ApiError, ApiResult, internal};
use axum::{
    Extension, Json, Router,
    extract::{Query, State},
    http::StatusCode,
    routing::{get, post},
};
use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use tokio::io::AsyncWriteExt;

/// Reports listed at most.
const MAX_LIST: usize = 50;
/// Dropped frames above this share make a stream "choppy".
const CHOPPY_DROPPED_PCT: f64 = 2.0;

/// What the device sends.
#[derive(Debug, Deserialize)]
pub struct StreamReportIn {
    pub app: String,
    #[serde(default)]
    pub orientation: Option<String>,
    pub seconds: i64,
    pub avg_fps: f64,
    pub dropped_pct: f64,
    #[serde(default)]
    pub rtt_ms: Option<i64>,
    /// "you" (ended on the device), "pc" (the PC ended it) or "lost".
    pub reason: String,
    /// Why it was lost, in words, when known.
    #[serde(default)]
    pub detail: Option<String>,
}

/// What is logged and listed.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StreamReport {
    pub ended_at: DateTime<Utc>,
    pub device: String,
    pub app: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub orientation: Option<String>,
    pub seconds: i64,
    pub avg_fps: f64,
    pub dropped_pct: f64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub rtt_ms: Option<i64>,
    pub reason: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub detail: Option<String>,
    /// "healthy", "choppy", "ended" (by the PC) or "dropped" (connection lost).
    pub verdict: String,
}

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/streams/report", post(report))
        .route("/streams/reports", get(reports))
}

fn dir() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id())
        .join("logs")
        .join("streams")
}

/// A month of reports never grows past this.
const MAX_FILE_BYTES: u64 = 4 * 1024 * 1024;

fn cut(text: String, max: usize) -> String {
    text.chars().take(max).collect()
}

fn verdict(r: &StreamReportIn) -> &'static str {
    match r.reason.as_str() {
        "lost" => "dropped",
        "pc" => "ended",
        _ if r.dropped_pct > CHOPPY_DROPPED_PCT => "choppy",
        _ => "healthy",
    }
}

fn build(r: StreamReportIn, device: &str, now: DateTime<Utc>) -> StreamReport {
    let verdict = verdict(&r).to_string();
    StreamReport {
        ended_at: now,
        device: device.to_string(),
        app: cut(r.app, 120),
        orientation: r.orientation.map(|o| cut(o, 20)),
        seconds: r.seconds.max(0),
        avg_fps: (r.avg_fps * 10.0).round() / 10.0,
        dropped_pct: (r.dropped_pct * 10.0).round() / 10.0,
        rtt_ms: r.rtt_ms,
        reason: r.reason,
        detail: r.detail.map(|d| cut(d, 300)),
        verdict,
    }
}

async fn report(
    device: Option<Extension<PairedDevice>>,
    Json(input): Json<StreamReportIn>,
) -> ApiResult<StreamReport> {
    if !matches!(input.reason.as_str(), "you" | "pc" | "lost") {
        return Err(ApiError(
            StatusCode::BAD_REQUEST,
            "reason must be you, pc or lost".into(),
        ));
    }
    let name = device.map_or_else(|| "Unknown device".to_string(), |d| d.0.name.clone());
    let now = Utc::now();
    let entry = build(input, &name, now);
    let dir = dir();
    tokio::fs::create_dir_all(&dir).await.map_err(internal)?;
    let file = dir.join(format!("{}.jsonl", now.format("%Y-%m")));
    if tokio::fs::metadata(&file)
        .await
        .is_ok_and(|m| m.len() > MAX_FILE_BYTES)
    {
        return Err(ApiError(
            StatusCode::TOO_MANY_REQUESTS,
            "There are too many stream reports this month.".into(),
        ));
    }
    let mut line = serde_json::to_string(&entry).map_err(internal)?;
    line.push('\n');
    let mut f = tokio::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(file)
        .await
        .map_err(internal)?;
    f.write_all(line.as_bytes()).await.map_err(internal)?;
    Ok(Json(entry))
}

#[derive(Deserialize)]
struct ListQuery {
    limit: Option<usize>,
}

/// The newest reports from the latest month files.
async fn reports(
    _state: State<Shared>,
    Query(q): Query<ListQuery>,
) -> ApiResult<Vec<StreamReport>> {
    let limit = q.limit.unwrap_or(20).clamp(1, MAX_LIST);
    let mut files: Vec<PathBuf> = match std::fs::read_dir(dir()) {
        Ok(rd) => rd
            .filter_map(|e| e.ok().map(|e| e.path()))
            .filter(|p| p.extension().is_some_and(|x| x == "jsonl"))
            .collect(),
        Err(_) => return Ok(Json(Vec::new())),
    };
    files.sort();
    let mut out: Vec<StreamReport> = Vec::new();
    for file in files.iter().rev() {
        let text = tokio::fs::read_to_string(file).await.map_err(internal)?;
        let mut month: Vec<StreamReport> = text
            .lines()
            .filter_map(|l| serde_json::from_str(l).ok())
            .collect();
        month.reverse();
        out.extend(month);
        if out.len() >= limit {
            break;
        }
    }
    out.truncate(limit);
    Ok(Json(out))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn input(reason: &str, dropped: f64) -> StreamReportIn {
        StreamReportIn {
            app: "Wukong".into(),
            orientation: None,
            seconds: 2520,
            avg_fps: 58.04,
            dropped_pct: dropped,
            rtt_ms: Some(9),
            reason: reason.into(),
            detail: None,
        }
    }

    #[test]
    fn verdicts_follow_the_reason_then_the_dropped_frames() {
        assert_eq!(verdict(&input("you", 0.3)), "healthy");
        assert_eq!(verdict(&input("you", 4.0)), "choppy");
        assert_eq!(verdict(&input("pc", 0.0)), "ended");
        assert_eq!(verdict(&input("lost", 0.0)), "dropped");
    }

    #[test]
    fn numbers_are_rounded_and_the_device_kept() {
        let r = build(input("you", 0.333), "TV", Utc::now());
        assert_eq!(
            (r.avg_fps, r.dropped_pct, r.device.as_str()),
            (58.0, 0.3, "TV")
        );
    }
}
