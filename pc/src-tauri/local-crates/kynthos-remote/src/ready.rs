//! The phone's Ready check and the "mute PC speakers while I play" switch (round 86).
//!
//! `GET /pc/ready` gathers what the Ready sheet shows: whether the streaming host answers, the
//! laptop's temperatures, graphics memory, battery and the newest saves backup. `GET` and `POST`
//! `/pc/audio` read and set whether the laptop's own speakers stay silent during a stream. That is
//! the host's `virtual_sink` setting: with a virtual sink the stream's sound goes there and the
//! speakers stay quiet; with none, the sound also plays on the laptop.
//!
//! `GET /pc/ready/speed` sends a short, capped download the phone or TV times to learn how fast the
//! link to this PC is. One at a time, at most [`SPEED_MAX_MB`] MB and [`SPEED_MAX_TIME`].

use crate::Shared;
use crate::pc_live;
use crate::routes::{ApiResult, apollo, internal};
use axum::{
    Json, Router,
    body::{Body, Bytes},
    extract::{Query, State},
    http::{StatusCode, header},
    response::{IntoResponse, Response},
    routing::get,
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::sync::{Arc, LazyLock};
use std::time::{Duration, Instant};
use tokio::sync::{OwnedSemaphorePermit, Semaphore};

const SPEED_CHUNK: usize = 64 * 1024;
const SPEED_DEFAULT_MB: u32 = 16;
const SPEED_MAX_MB: u32 = 24;
/// The download stops here even when the link is too slow to take it all.
const SPEED_MAX_TIME: Duration = Duration::from_secs(8);
static SPEED_SLOT: LazyLock<Arc<Semaphore>> = LazyLock::new(|| Arc::new(Semaphore::new(1)));
/// Bytes that do not compress, so nothing on the way can shrink the sample and flatter the link.
static SPEED_BYTES: LazyLock<Bytes> = LazyLock::new(|| {
    let mut x: u32 = 0x9e37_79b9;
    let mut out = Vec::with_capacity(SPEED_CHUNK);
    while out.len() < SPEED_CHUNK {
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        out.extend_from_slice(&x.to_le_bytes());
    }
    Bytes::from(out)
});

/// The virtual sink used when the host has none configured and none was remembered: the one
/// Steam's audio driver installs. A host's own `virtual_sink` (sunshine.conf) always wins.
const FALLBACK_SINK: &str = "Steam Streaming Speakers";
const SINK_KEY: &str = "virtual_sink";
/// The last non-empty sink the host had, kept in the app data `remote` folder while the switch is off.
const SINK_MEMORY_FILE: &str = "virtual-sink.txt";

pub fn routes() -> Router<Shared> {
    Router::new()
        .route("/pc/ready", get(ready))
        .route("/pc/ready/speed", get(speed))
        .route("/pc/audio", get(audio_state).post(set_audio))
}

#[derive(Deserialize)]
struct SpeedQuery {
    mb: Option<u32>,
}

/// The chunks of one sample. The permit lives inside the stream, so the slot frees when the
/// download ends or the phone hangs up.
fn sample(
    permit: OwnedSemaphorePermit,
    chunks: usize,
    limit: Duration,
) -> impl futures::Stream<Item = Result<Bytes, std::io::Error>> {
    let deadline = Instant::now() + limit;
    futures::stream::unfold((permit, chunks), move |(permit, left)| async move {
        if left == 0 || Instant::now() >= deadline {
            return None;
        }
        Some((Ok(SPEED_BYTES.clone()), (permit, left - 1)))
    })
}

async fn speed(Query(q): Query<SpeedQuery>) -> Response {
    let Ok(permit) = SPEED_SLOT.clone().try_acquire_owned() else {
        return (
            StatusCode::TOO_MANY_REQUESTS,
            "A speed test is already running",
        )
            .into_response();
    };
    let mb = q.mb.unwrap_or(SPEED_DEFAULT_MB).clamp(1, SPEED_MAX_MB);
    let chunks = mb as usize * 1024 * 1024 / SPEED_CHUNK;
    (
        [
            (header::CONTENT_TYPE, "application/octet-stream"),
            (header::CACHE_CONTROL, "no-store"),
        ],
        Body::from_stream(sample(permit, chunks, SPEED_MAX_TIME)),
    )
        .into_response()
}

#[derive(Serialize)]
struct Ready {
    host_answering: bool,
    cpu_celsius: Option<f32>,
    gpu_celsius: Option<f32>,
    gpu_memory_used_mb: Option<u32>,
    gpu_memory_total_mb: Option<u32>,
    battery_percent: Option<u8>,
    plugged_in: Option<bool>,
    /// Local time of the newest saves backup of any game, `YYYY-MM-DDTHH:MM:SS`.
    #[serde(skip_serializing_if = "Option::is_none")]
    last_backup: Option<String>,
}

async fn ready(State(state): State<Shared>) -> ApiResult<Ready> {
    let apollo = apollo(&state)?;
    let host_answering = apollo.status().await.reachable;
    let (sensors, memory) =
        tokio::task::spawn_blocking(|| (pc_live::read_sensors(), pc_live::gpu_memory_mb()))
            .await
            .map_err(internal)?;
    Ok(Json(Ready {
        host_answering,
        cpu_celsius: sensors.cpu_celsius,
        gpu_celsius: sensors.gpu_celsius,
        gpu_memory_used_mb: memory.map(|m| m.0),
        gpu_memory_total_mb: memory.map(|m| m.1),
        battery_percent: sensors.battery_percent,
        plugged_in: sensors.plugged_in,
        last_backup: apollo.latest_saves_backup(),
    }))
}

#[derive(Serialize)]
struct Audio {
    mute_while_streaming: bool,
}

/// The virtual sink the host config names, if any.
fn sink_of(config: &Value) -> Option<String> {
    config
        .get(SINK_KEY)
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|sink| !sink.is_empty())
        .map(str::to_string)
}

/// True when the host config names a virtual sink.
fn mutes_speakers(config: &Value) -> bool {
    sink_of(config).is_some()
}

/// The sink to switch on: the one the host has now, else the one it had before the switch was
/// turned off, else the Steam driver's name.
fn pick_sink(current: Option<&str>, remembered: Option<&str>) -> String {
    [current, remembered]
        .into_iter()
        .flatten()
        .map(str::trim)
        .find(|s| !s.is_empty())
        .unwrap_or(FALLBACK_SINK)
        .to_string()
}

fn sink_memory_path() -> Option<std::path::PathBuf> {
    Some(
        directories::BaseDirs::new()?
            .config_dir()
            .join(kynthos_paths::app_id())
            .join("remote")
            .join(SINK_MEMORY_FILE),
    )
}

fn read_remembered_sink() -> Option<String> {
    let text = std::fs::read_to_string(sink_memory_path()?).ok()?;
    text.lines().next().map(|l| l.trim().to_string())
}

fn remember_sink(name: &str) {
    let Some(path) = sink_memory_path() else {
        return;
    };
    if let Some(dir) = path.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    if let Err(e) = std::fs::write(&path, name) {
        tracing::warn!("could not remember the virtual sink name: {e}");
    }
}

async fn audio_state(State(state): State<Shared>) -> ApiResult<Audio> {
    let config = apollo(&state)?
        .host_config()
        .await
        .map_err(|e| crate::routes::hidden(StatusCode::BAD_GATEWAY, e))?;
    Ok(Json(Audio {
        mute_while_streaming: mutes_speakers(&config),
    }))
}

#[derive(Deserialize)]
struct SetAudio {
    mute_while_streaming: bool,
}

async fn set_audio(State(state): State<Shared>, Json(req): Json<SetAudio>) -> ApiResult<Audio> {
    let apollo = apollo(&state)?;
    let current = sink_of(&apollo.host_config().await.unwrap_or(Value::Null));
    let sink = if req.mute_while_streaming {
        pick_sink(current.as_deref(), read_remembered_sink().as_deref())
    } else {
        if let Some(name) = &current {
            remember_sink(name);
        }
        String::new()
    };
    apollo
        .patch_host_config(&json!({ SINK_KEY: sink }))
        .await
        .map_err(|e| crate::routes::hidden(StatusCode::BAD_GATEWAY, e))?;
    Ok(Json(Audio {
        mute_while_streaming: req.mute_while_streaming,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_named_virtual_sink_means_the_speakers_stay_silent() {
        assert!(mutes_speakers(
            &json!({ "virtual_sink": "Steam Streaming Speakers" })
        ));
    }

    #[test]
    fn the_hosts_own_sink_wins_then_the_remembered_one_then_the_steam_name() {
        assert_eq!(pick_sink(Some("CABLE Input"), Some("Old")), "CABLE Input");
        assert_eq!(pick_sink(None, Some(" Old ")), "Old");
        assert_eq!(pick_sink(None, Some("")), FALLBACK_SINK);
        assert_eq!(pick_sink(None, None), "Steam Streaming Speakers");
        assert_eq!(
            sink_of(&json!({ "virtual_sink": " CABLE Input " })).as_deref(),
            Some("CABLE Input")
        );
    }

    #[test]
    fn no_sink_or_an_empty_one_means_the_speakers_play_too() {
        assert!(!mutes_speakers(&json!({})));
        assert!(!mutes_speakers(&json!({ "virtual_sink": "" })));
        assert!(!mutes_speakers(&json!({ "virtual_sink": "  " })));
    }
}

#[cfg(test)]
mod speed_tests {
    use super::*;
    use futures::StreamExt;

    async fn read(response: Response) -> usize {
        let mut body = response.into_body().into_data_stream();
        let mut total = 0;
        while let Some(chunk) = body.next().await {
            total += chunk.expect("chunk").len();
        }
        total
    }

    // One test, because the slot is shared by the whole process.
    #[tokio::test]
    async fn the_sample_is_capped_and_only_one_runs_at_a_time() {
        let first = speed(Query(SpeedQuery { mb: Some(1) })).await;
        assert_eq!(first.status(), StatusCode::OK);
        let second = speed(Query(SpeedQuery { mb: Some(1) })).await;
        assert_eq!(second.status(), StatusCode::TOO_MANY_REQUESTS);
        assert_eq!(read(first).await, 1024 * 1024);
        let huge = speed(Query(SpeedQuery { mb: Some(9_999) })).await;
        assert_eq!(read(huge).await, SPEED_MAX_MB as usize * 1024 * 1024);
        let hung_up = speed(Query(SpeedQuery { mb: None })).await;
        drop(hung_up);
        let after = speed(Query(SpeedQuery { mb: Some(1) })).await;
        assert_eq!(after.status(), StatusCode::OK);
    }

    #[tokio::test]
    async fn the_sample_stops_at_its_time_limit() {
        let permit = Arc::new(Semaphore::new(1))
            .try_acquire_owned()
            .expect("free");
        let chunks: Vec<_> = sample(permit, 100, Duration::ZERO).collect().await;
        assert!(chunks.is_empty());
    }
}
