//! The event channel from phones to the TV (`docs/pc-services-spec.md`, section 1). The TV only
//! pulls from the PC, so what a phone sends (a drawing stroke, a message, text to type, an answer)
//! waits here, in memory only, until the TV asks for it. Nothing is written to disk.
//!
//! `POST /tv/event` is for phones, `GET /tv/events?after=<id>` for the TV (held up to 20 seconds
//! until something arrives). Photos for the slideshow go up one by one with `POST /tv/photo`
//! (JPEG or PNG, up to 2 MB), then a `photos.show` event names them and the TV fetches each from
//! `GET /tv/event/photo/<id>`. A TV that was never paired reaches none of these: all sit behind the
//! normal token check.

use crate::devices::{DeviceAccess, DeviceRole, PairedDevice};
use crate::error::{ApiError, ApiResult};
use axum::{
    Extension, Json, Router,
    body::Bytes,
    extract::{DefaultBodyLimit, Path, Query, State},
    http::{StatusCode, header},
    response::{IntoResponse, Response},
    routing::{get, post},
};
use chrono::{DateTime, Duration, Utc};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, HashMap, VecDeque};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use tokio::sync::Notify;

/// How long an event waits for the TV.
const EVENT_LIFE: Duration = Duration::seconds(60);
/// Drawing strokes are worth less the older they get.
const STROKE_LIFE: Duration = Duration::seconds(10);
/// Family wall and screensaver changes are saved state, not a passing message: they wait for a TV that is
/// asleep or whose helper is restarting. (2026-11-13: a note sent while the TV was not reading was dropped
/// after 60 s, though the phone had said it was sent.)
const WALL_LIFE: Duration = Duration::days(7);
/// Events kept for the TV; the oldest are dropped first.
const MAX_QUEUE: usize = 200;
/// Longest message, answer-free text or typed text, in characters.
const MAX_TEXT_CHARS: usize = 200;
/// Longest answer card text, in characters.
const MAX_ANSWER_CHARS: usize = 600;
/// Largest stroke batch, as JSON.
const MAX_STROKE_BYTES: usize = 2048;
/// Stroke batches one phone may send in one second.
const MAX_STROKES_PER_SECOND: usize = 30;
/// Other events (messages, answers, typed text, board clear and close) one phone may send in
/// one second. (Round 67: the Wall Studio previews live at 3 a second and still sends a save, a note or a
/// setting on top, so the old limit of 5 left no headroom.)
const MAX_OTHER_PER_SECOND: usize = 12;
/// Reads the TV may hold open at once; more are turned away.
const MAX_HELD_READS: usize = 4;
/// Largest request body for these routes (a layout is up to 16 KB, plus the envelope).
const MAX_BODY_BYTES: usize = 20 * 1024;
/// Largest photo, as sent (the phone shrinks it to 1920 pixels first).
const MAX_PHOTO_BYTES: usize = 2 * 1024 * 1024;
/// Photos kept at once (and so the most one slideshow can hold); the oldest go first.
const MAX_PHOTOS: usize = 20;
/// How long a photo waits for the TV.
const PHOTO_LIFE: Duration = Duration::minutes(10);
/// Photos one phone may send in one second.
const MAX_UPLOADS_PER_SECOND: usize = 10;
/// How long the TV's read is held when nothing is waiting.
const LONG_POLL: std::time::Duration = std::time::Duration::from_secs(20);
/// How long a phone watching for `remote.edge` waits before asking again.
const EDGE_LONG_POLL: std::time::Duration = std::time::Duration::from_secs(15);

const TEXT_KINDS: &[&str] = &["message.show", "type.text"];
const NO_DATA_KINDS: &[&str] = &["board.close", "screensaver.preview"];
/// What a phone may ask the TV's Kynthos to do for it (`tv.tool`): open the TV's Settings or Developer
/// options, switch wireless debugging. The TV checks it again and does only these.
const TV_TOOLS: &[&str] = &["settings", "devopts", "adb_on", "adb_off"];
/// Where a phone may send the TV's picture (`tv.input`, round 66): the TV's first HDMI input, or back to
/// the Kynthos home. The TV checks it again and does only these.
const TV_INPUT_TARGETS: &[&str] = &["hdmi1", "kynthos"];
/// Longest custom name for HDMI 1, in characters.
const MAX_INPUT_NAME_CHARS: usize = 24;
/// Longest TV input id (Android pass-through input ids look like `com.vendor/.Service/HW5`).
const MAX_INPUT_ID_CHARS: usize = 100;
/// The Family home wallpaper types a phone may choose.
const WALLPAPER_TYPES: &[&str] = &["wash", "photo", "game"];
/// The colour wash palettes (matched without regard to case).
const WALLPAPER_PALETTES: &[&str] = &[
    "ember", "neon", "aurora", "dusk", "ocean", "rose", "forest", "sunset",
];
/// Longest backdrop game key on `board.clear`, in characters.
const MAX_BG_CHARS: usize = 200;

/// The Family wall and screensaver messages a phone may send (round 58). The TV applies them and
/// checks every field again; here only their shape and size are limited.
const WALL_KINDS: &[&str] = &[
    "wall.note.add",
    "wall.note.edit",
    "wall.layout.undo",
    "wall.note.remove",
    "wall.reminder.add",
    "wall.reminder.remove",
    "wall.pin",
    "wall.unpin",
    "wall.album.add",
    "wall.album.remove",
    "screensaver.set",
];
/// Round 65: a saved wall layout, a live preview of one (not kept, the TV shows it for about two
/// minutes) and the TV's settings. Bigger than the other wall messages, so they have their own caps.
const LAYOUT_KINDS: &[&str] = &["wall.layout.set", "wall.layout.preview"];
const SETTINGS_KIND: &str = "tv.settings.set";
/// Round 82: the phone's alarm messages for the TV (set, delete, snooze, dismiss, preview). The TV applies
/// them and checks every field again; here only the shape and size are limited.
const ALARM_KINDS: &[&str] = &[
    "alarm.set",
    "alarm.delete",
    "alarm.snooze",
    "alarm.dismiss",
    "alarm.preview",
];
/// An alarm message, as JSON text, may be this long.
const MAX_ALARM_EVENT_BYTES: usize = 4 * 1024;
/// A layout, as JSON text, may be this long.
const MAX_LAYOUT_BYTES: usize = 16 * 1024;
/// Most widgets in one layout.
const MAX_LAYOUT_WIDGETS: usize = 40;
/// A `tv.settings.set` message, as JSON text, and the most keys it may carry.
const MAX_SETTINGS_BYTES: usize = 2 * 1024;
const MAX_SETTINGS_KEYS: usize = 40;
/// Round 65: small one-off jobs a phone asks of the TV's Kynthos (`tv.op`), each with its own shape and size
/// cap here; the TV checks them again. `rows` sets the home rows' order and visibility, `unhide` shows a hidden
/// app or game again, `backup` and `restore` run the layout backup to and from the PC, `update` makes the TV
/// check for its own update, `quality` sets or clears one game's stream quality.
const TV_OP_KIND: &str = "tv.op";
const TV_OPS: &[&str] = &["rows", "unhide", "backup", "restore", "update", "quality"];
/// A `tv.op`, as JSON text, may be this long.
const MAX_TV_OP_BYTES: usize = 2 * 1024;
/// Most rows in a `rows` op, and the longest row id, game key or app package, in characters.
const MAX_OP_ROWS: usize = 20;
const MAX_OP_REF_CHARS: usize = 120;
/// The stream bitrates a `quality` op may set, in kb/s (0 clears the game's own choice).
const QUALITY_KBPS: &[u64] = &[0, 8_000, 15_000, 20_000];
/// How long a layout preview stays readable.
const PREVIEW_LIFE: Duration = Duration::minutes(2);
/// Away mode (the hub relay): a phone presses a TV remote key (live, a dead key is worthless after two
/// seconds) or opens an app on the TV by link (like the old Supabase relay's `remote.key` and `app.open`).
/// The TV applies them with its accessibility service and checks everything again.
const KEY_KINDS: &[&str] = &["remote.key", "app.open"];
/// The keys a phone may press.
const REMOTE_KEYS: &[&str] = &[
    "UP",
    "DOWN",
    "LEFT",
    "RIGHT",
    "OK",
    "BACK",
    "HOME",
    "MUTE",
    "VOLUME_UP",
    "VOLUME_DOWN",
    "POWER",
    "PLAY_PAUSE",
];
const REMOTE_ACTS: &[&str] = &["press", "down", "up"];
/// How long a `remote.key` stays readable: a late key press is dropped, never replayed.
const KEY_LIFE: Duration = Duration::seconds(2);
/// Longest app link in `app.open`, in characters.
const MAX_APP_LINK_CHARS: usize = 200;
/// Round 63: a phone starts or ends the TV's stream of a game (Play on TV, Move to TV, Play here).
const STREAM_KINDS: &[&str] = &["stream.start", "stream.stop"];
/// Why a `stream.start` was sent.
const STREAM_REASONS: &[&str] = &["play", "move"];
/// Longest app id, game name and phone name in a stream event, in characters.
const MAX_STREAM_ID_CHARS: usize = 100;
const MAX_STREAM_NAME_CHARS: usize = 200;
const MAX_STREAM_FROM_CHARS: usize = 60;
/// Round 67: the TV's thumbnails of album photos and saved sketches, for the phone's pickers. The TV puts
/// them (`PUT /tv/thumb/{kind}/{ref}`), phones read them, memory only.
const THUMB_KINDS: &[&str] = &["album", "sketch", "app"];
/// Largest thumbnail as sent (the TV makes them 320 pixels on the long side).
const MAX_THUMB_BYTES: usize = 40 * 1024;
/// Thumbnails kept at once; the oldest go first.
const MAX_THUMBS: usize = 300;
/// Longest thumbnail ref, in characters.
const MAX_THUMB_REF_CHARS: usize = 80;
/// Thumbnail uploads the TV may make in one second.
const MAX_THUMB_UPLOADS_PER_SECOND: usize = 20;
/// Longest edited sticky note text, in characters (the TV keeps notes at 80).
const MAX_NOTE_CHARS: usize = 80;
/// A wall message's data, as JSON text, may be this long.
const MAX_WALL_EVENT_BYTES: usize = 1024;
/// Longest single text in a wall message or snapshot (notes are 80 characters, names 30).
const MAX_WALL_TEXT_CHARS: usize = 200;
/// The TV's wall snapshot, as JSON text: notes, dates, pins and settings, never picture bytes.
const MAX_WALL_SNAPSHOT_BYTES: usize = 64 * 1024;
/// The TV's live state (volume, now playing, what is on screen) as JSON text; kept in memory only.
const MAX_TV_STATE_BYTES: usize = 8 * 1024;

/// One picture waiting for the TV.
struct Photo {
    bytes: Bytes,
    content_type: &'static str,
    at: DateTime<Utc>,
}

/// JPEG or PNG by its first bytes; anything else is not a picture this channel carries.
fn picture_type(bytes: &[u8]) -> Option<&'static str> {
    if bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
        Some("image/jpeg")
    } else if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        Some("image/png")
    } else {
        None
    }
}

#[derive(Debug, Clone, Serialize)]
pub struct TvEvent {
    pub id: u64,
    pub kind: String,
    pub data: Value,
    #[serde(skip)]
    at: DateTime<Utc>,
    /// The name of the phone that sent it (round 67: the screensaver's "<name> is drawing").
    #[serde(rename = "from", skip_serializing_if = "Option::is_none")]
    pub by: Option<String>,
}

impl TvEvent {
    fn life(&self) -> Duration {
        if self.kind == "board.stroke" {
            STROKE_LIFE
        } else if self.kind == "remote.key" {
            KEY_LIFE
        } else if self.kind == "wall.layout.preview" {
            PREVIEW_LIFE
        } else if self.kind.starts_with("wall.")
            || self.kind.starts_with("alarm.")
            || self.kind == "screensaver.set"
            || self.kind == SETTINGS_KIND
        {
            WALL_LIFE
        } else {
            EVENT_LIFE
        }
    }
}

#[derive(Debug, Deserialize)]
pub struct TvEventInput {
    pub kind: String,
    #[serde(default)]
    pub data: Value,
}

#[derive(Debug, PartialEq, Eq)]
pub enum Refused {
    UnknownKind,
    BadData(&'static str),
    TooBig,
    TooFast,
}

impl Refused {
    fn into_error(self) -> ApiError {
        let (status, text) = match self {
            Refused::UnknownKind => (StatusCode::BAD_REQUEST, "Unknown event"),
            Refused::BadData(why) => (StatusCode::BAD_REQUEST, why),
            Refused::TooBig => (StatusCode::PAYLOAD_TOO_LARGE, "That is too big to send"),
            Refused::TooFast => (StatusCode::TOO_MANY_REQUESTS, "Sending too fast"),
        };
        ApiError(status, text.to_string())
    }
}

/// The thumbnail ref rule: plain file-name characters only, 1 to 80, no leading dot.
fn thumb_ref_ok(r: &str) -> bool {
    !r.is_empty()
        && r.chars().count() <= MAX_THUMB_REF_CHARS
        && !r.starts_with('.')
        && r.chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-'))
}

/// The TV's thumbnails, newest last. In memory only.
#[derive(Default)]
struct Thumbs {
    /// `(kind, ref)` in the order they were stored; the front goes first when full.
    order: VecDeque<(String, String)>,
    pics: HashMap<(String, String), Bytes>,
    /// When the TV last uploaded, for the per-second limit.
    sent: VecDeque<DateTime<Utc>>,
}

impl Thumbs {
    fn check(kind: &str, r: &str) -> Result<(), Refused> {
        if !THUMB_KINDS.contains(&kind) {
            return Err(Refused::BadData("That is not a kind of thumbnail"));
        }
        if !thumb_ref_ok(r) {
            return Err(Refused::BadData("That thumbnail name is not plain"));
        }
        Ok(())
    }

    fn put(
        &mut self,
        kind: &str,
        r: &str,
        bytes: Bytes,
        now: DateTime<Utc>,
    ) -> Result<(), Refused> {
        Self::check(kind, r)?;
        if bytes.len() > MAX_THUMB_BYTES {
            return Err(Refused::TooBig);
        }
        if !bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
            return Err(Refused::BadData("Thumbnails are JPEG pictures"));
        }
        while self
            .sent
            .front()
            .is_some_and(|t| now - *t >= Duration::seconds(1))
        {
            self.sent.pop_front();
        }
        if self.sent.len() >= MAX_THUMB_UPLOADS_PER_SECOND {
            return Err(Refused::TooFast);
        }
        self.sent.push_back(now);
        let key = (kind.to_string(), r.to_string());
        if self.pics.insert(key.clone(), bytes).is_some() {
            self.order.retain(|k| *k != key);
        }
        self.order.push_back(key);
        while self.order.len() > MAX_THUMBS {
            if let Some(old) = self.order.pop_front() {
                self.pics.remove(&old);
            }
        }
        Ok(())
    }

    fn get(&self, kind: &str, r: &str) -> Option<Bytes> {
        self.pics.get(&(kind.to_string(), r.to_string())).cloned()
    }

    fn remove(&mut self, kind: &str, r: &str) -> Result<bool, Refused> {
        Self::check(kind, r)?;
        let key = (kind.to_string(), r.to_string());
        self.order.retain(|k| *k != key);
        Ok(self.pics.remove(&key).is_some())
    }
}

/// The queue, with the time passed in so the rules can be tested.
#[derive(Default)]
struct Queue {
    events: VecDeque<TvEvent>,
    last_id: u64,
    /// When each phone last sent strokes, for the per-second limit.
    strokes: HashMap<String, VecDeque<DateTime<Utc>>>,
    /// The same for every other kind of event.
    others: HashMap<String, VecDeque<DateTime<Utc>>>,
    /// The same for photo uploads.
    uploads: HashMap<String, VecDeque<DateTime<Utc>>>,
    photos: BTreeMap<u64, Photo>,
    last_photo: u64,
}

/// A phone's name as the TV may show it: no control characters, at most 30 characters.
fn clean_sender(name: &str) -> String {
    name.chars()
        .filter(|c| !c.is_control())
        .take(30)
        .collect::<String>()
        .trim()
        .to_string()
}

fn text_of(data: &Value, limit: usize) -> Result<String, Refused> {
    let text = data
        .get("text")
        .and_then(Value::as_str)
        .ok_or(Refused::BadData("Text is missing"))?;
    if text.trim().is_empty() {
        return Err(Refused::BadData("Text is empty"));
    }
    if text.chars().count() > limit {
        return Err(Refused::TooBig);
    }
    if text.chars().any(char::is_control) {
        return Err(Refused::BadData("Text has characters that cannot be shown"));
    }
    Ok(text.to_string())
}

/// The optional backdrop game key of `board.clear`: `Null` when there is none, otherwise
/// `{"bg": "..."}`. Anything else in `data` is dropped.
fn board_clear_data(data: &Value) -> Result<Value, Refused> {
    let Some(bg) = data.get("bg").filter(|v| !v.is_null()) else {
        return Ok(Value::Null);
    };
    let bg = bg
        .as_str()
        .ok_or(Refused::BadData("The backdrop is text"))?;
    if bg.chars().count() > MAX_BG_CHARS {
        return Err(Refused::TooBig);
    }
    if bg.chars().any(char::is_control) {
        return Err(Refused::BadData("Text has characters that cannot be shown"));
    }
    if bg.trim().is_empty() {
        return Ok(Value::Null);
    }
    Ok(serde_json::json!({ "bg": bg }))
}

/// `board.visibility` (round 53): whether the TV shows its one sketch, and for how long, set from
/// the phone's Sketches screen. `mode` is `always`, `off`, `until` (with `until`, ms since the epoch)
/// or `window` (with `from` and `until`, `from` before `until`). Anything else is refused.
fn board_visibility_data(data: &Value) -> Result<Value, Refused> {
    let mode = data
        .get("mode")
        .and_then(Value::as_str)
        .ok_or(Refused::BadData("The sketch setting needs a mode"))?;
    let millis = |key: &str| data.get(key).and_then(Value::as_i64).filter(|v| *v > 0);
    match mode {
        "always" | "off" => Ok(serde_json::json!({ "mode": mode })),
        "until" => {
            let until = millis("until").ok_or(Refused::BadData("An end time is needed"))?;
            Ok(serde_json::json!({ "mode": mode, "until": until }))
        }
        "window" => {
            let from = millis("from").ok_or(Refused::BadData("A start time is needed"))?;
            let until = millis("until").ok_or(Refused::BadData("An end time is needed"))?;
            if from >= until {
                return Err(Refused::BadData("The end is before the start"));
            }
            Ok(serde_json::json!({ "mode": mode, "from": from, "until": until }))
        }
        _ => Err(Refused::BadData("Unknown sketch setting")),
    }
}

/// Counts one more send by `from` in the last second, refusing it past `limit`.
/// Walks every string in `value`: none longer than the wall limit, none with control characters.
/// `tv.input` (round 66): `to` switches the picture (`hdmi1` or `kynthos`), `name` renames HDMI 1 (a short
/// plain text, empty to go back to the plain name). At least one of them; anything else is dropped.
fn tv_input_data(data: &Value) -> Result<Value, Refused> {
    let mut out = serde_json::Map::new();
    if let Some(to) = data.get("to").filter(|v| !v.is_null()) {
        let to = to.as_str().unwrap_or("");
        if TV_INPUT_TARGETS.contains(&to) {
            out.insert("to".into(), Value::String(to.into()));
        } else {
            // Round 67: any other input the TV lists (HDMI 2...): `to` and `id` both name its id. The TV checks
            // the id against its own list before tuning.
            let id = data.get("id").and_then(Value::as_str).unwrap_or("");
            let plain = !to.is_empty()
                && to.chars().count() <= MAX_INPUT_ID_CHARS
                && !to.chars().any(char::is_control);
            if !plain || id != to {
                return Err(Refused::BadData("That is not a TV input"));
            }
            out.insert("to".into(), Value::String(to.into()));
            out.insert("id".into(), Value::String(to.into()));
        }
    }
    if let Some(name) = data.get("name").filter(|v| !v.is_null()) {
        let name = name
            .as_str()
            .ok_or(Refused::BadData("That input name is not readable"))?;
        if name.chars().count() > MAX_INPUT_NAME_CHARS || name.chars().any(char::is_control) {
            return Err(Refused::BadData("That input name is not plain text"));
        }
        out.insert("name".into(), Value::String(name.trim().into()));
    }
    if out.is_empty() {
        return Err(Refused::BadData("That is not a TV input"));
    }
    Ok(Value::Object(out))
}

fn wall_texts_ok(value: &Value) -> bool {
    match value {
        Value::String(t) => {
            t.chars().count() <= MAX_WALL_TEXT_CHARS && !t.chars().any(char::is_control)
        }
        Value::Array(items) => items.iter().all(wall_texts_ok),
        Value::Object(map) => map.values().all(wall_texts_ok),
        _ => true,
    }
}

/// An optional plain text field of a stream event: `None` when absent, an error when long or not plain.
fn stream_text(data: &Value, key: &str, limit: usize) -> Result<Option<String>, Refused> {
    let Some(v) = data.get(key).filter(|v| !v.is_null()) else {
        return Ok(None);
    };
    let t = v
        .as_str()
        .ok_or(Refused::BadData("That stream text is not readable"))?;
    if t.chars().count() > limit {
        return Err(Refused::TooBig);
    }
    if t.chars().any(char::is_control) {
        return Err(Refused::BadData("That stream text is not plain"));
    }
    Ok(Some(t.trim().to_string()).filter(|t| !t.is_empty()))
}

/// `remote.key` keeps `{key, act, seq}` (a known key, press or down or up, a counter), `app.open` keeps
/// `{link}`; anything else in `data` is dropped.
fn key_event_data(kind: &str, data: &Value) -> Result<Value, Refused> {
    if kind == "app.open" {
        let link = stream_text(data, "link", MAX_APP_LINK_CHARS)?
            .filter(|l| !l.is_empty())
            .ok_or(Refused::BadData("The app link is missing"))?;
        return Ok(serde_json::json!({ "link": link }));
    }
    let key = data.get("key").and_then(Value::as_str).unwrap_or("");
    if !REMOTE_KEYS.contains(&key) {
        return Err(Refused::BadData("That is not a remote key"));
    }
    let act = data.get("act").and_then(Value::as_str).unwrap_or("press");
    if !REMOTE_ACTS.contains(&act) {
        return Err(Refused::BadData("That is not a key action"));
    }
    let seq = data.get("seq").and_then(Value::as_u64).unwrap_or(0);
    Ok(serde_json::json!({ "key": key, "act": act, "seq": seq }))
}

/// `stream.start` keeps only `{app_uuid, name, reason, from?}` (anything else is dropped);
/// `stream.stop` carries nothing.
fn stream_event_data(kind: &str, data: &Value) -> Result<Value, Refused> {
    if kind == "stream.stop" {
        return Ok(Value::Null);
    }
    let app_uuid = stream_text(data, "app_uuid", MAX_STREAM_ID_CHARS)?
        .ok_or(Refused::BadData("The game is missing"))?;
    let name = stream_text(data, "name", MAX_STREAM_NAME_CHARS)?
        .ok_or(Refused::BadData("The game's name is missing"))?;
    let reason = stream_text(data, "reason", MAX_STREAM_ID_CHARS)?.unwrap_or_default();
    if !STREAM_REASONS.contains(&reason.as_str()) {
        return Err(Refused::BadData("Unknown reason to start a stream"));
    }
    let mut out = serde_json::json!({ "app_uuid": app_uuid, "name": name, "reason": reason });
    if let Some(from) = stream_text(data, "from", MAX_STREAM_FROM_CHARS)? {
        out["from"] = Value::String(from);
    }
    Ok(out)
}

/// A wall or screensaver message: a small JSON object with only short plain texts.
fn wall_event_data(data: &Value) -> Result<Value, Refused> {
    if !data.is_object() {
        return Err(Refused::BadData("That wall change is not readable"));
    }
    if data.to_string().len() > MAX_WALL_EVENT_BYTES {
        return Err(Refused::TooBig);
    }
    if !wall_texts_ok(data) {
        return Err(Refused::BadData("That wall text is too long or not plain"));
    }
    Ok(data.clone())
}

/// An alarm message: a small JSON object. `alarm.set` carries a time `t` as `HH:MM`; the texts are short and plain.
fn alarm_event_data(kind: &str, data: &Value) -> Result<Value, Refused> {
    if !data.is_object() {
        return Err(Refused::BadData("That alarm is not readable"));
    }
    if data.to_string().len() > MAX_ALARM_EVENT_BYTES {
        return Err(Refused::TooBig);
    }
    if !wall_texts_ok(data) {
        return Err(Refused::BadData("That alarm text is too long or not plain"));
    }
    if kind == "alarm.set" && !alarm_time_ok(data.get("t").and_then(Value::as_str)) {
        return Err(Refused::BadData("That alarm time is not valid"));
    }
    Ok(data.clone())
}

/// `HH:MM`, 00:00 to 23:59.
fn alarm_time_ok(t: Option<&str>) -> bool {
    let Some((hour, minute)) = t.and_then(|t| t.split_once(':')) else {
        return false;
    };
    if hour.len() != 2 || minute.len() != 2 {
        return false;
    }
    matches!((hour.parse::<u32>(), minute.parse::<u32>()), (Ok(h), Ok(m)) if h < 24 && m < 60)
}

/// `wall.note.edit`: `{id, text}`, a note id and the new text (at most 80 characters, plain).
fn note_edit_data(data: &Value) -> Result<Value, Refused> {
    let id = data
        .get("id")
        .and_then(Value::as_u64)
        .ok_or(Refused::BadData("The note is missing"))?;
    let text = text_of(data, MAX_NOTE_CHARS)?;
    Ok(serde_json::json!({ "id": id, "text": text }))
}

/// `wall.layout.*`: an object with at most [`MAX_LAYOUT_WIDGETS`] widgets (an array under
/// `widgets`), at most [`MAX_LAYOUT_BYTES`] as JSON, every text short and plain. The TV checks and
/// clamps every field again.
fn layout_event_data(data: &Value) -> Result<Value, Refused> {
    if !data.is_object() {
        return Err(Refused::BadData("That layout is not readable"));
    }
    if data.to_string().len() > MAX_LAYOUT_BYTES {
        return Err(Refused::TooBig);
    }
    match data.get("widgets") {
        None | Some(Value::Null) => {}
        Some(Value::Array(items)) => {
            if items.len() > MAX_LAYOUT_WIDGETS {
                return Err(Refused::TooBig);
            }
            if !items.iter().all(Value::is_object) {
                return Err(Refused::BadData("A widget is not readable"));
            }
        }
        Some(_) => return Err(Refused::BadData("The widgets are not a list")),
    }
    if !wall_texts_ok(data) {
        return Err(Refused::BadData("That layout has a text that is too long"));
    }
    Ok(data.clone())
}

/// A plain, short text: not empty, at most `limit` characters, no control characters.
fn op_text(v: Option<&Value>, limit: usize) -> Result<String, Refused> {
    let t = v
        .and_then(Value::as_str)
        .ok_or(Refused::BadData("That job is missing a name"))?;
    if t.is_empty() || t.chars().count() > limit || t.chars().any(char::is_control) {
        return Err(Refused::BadData(
            "That job has a name that is too long or not plain",
        ));
    }
    Ok(t.to_string())
}

/// `tv.op`: `{"op": one of TV_OPS, ...}`. Only the fields of that op are kept; everything else is dropped.
fn tv_op_data(data: &Value) -> Result<Value, Refused> {
    if data.to_string().len() > MAX_TV_OP_BYTES {
        return Err(Refused::TooBig);
    }
    let op = data
        .get("op")
        .and_then(Value::as_str)
        .filter(|o| TV_OPS.contains(o))
        .ok_or(Refused::BadData("That is not a TV job"))?;
    match op {
        "rows" => {
            let rows = data
                .get("rows")
                .and_then(Value::as_array)
                .ok_or(Refused::BadData("The rows are missing"))?;
            if rows.len() > MAX_OP_ROWS {
                return Err(Refused::TooBig);
            }
            let mut kept = Vec::new();
            for r in rows {
                let id = op_text(r.get("id"), MAX_OP_REF_CHARS)?;
                let visible = r
                    .get("visible")
                    .and_then(Value::as_bool)
                    .ok_or(Refused::BadData("A row must say if it is shown"))?;
                kept.push(serde_json::json!({ "id": id, "visible": visible }));
            }
            Ok(serde_json::json!({ "op": op, "rows": kept }))
        }
        "unhide" => {
            let kind = data.get("kind").and_then(Value::as_str).unwrap_or("");
            if kind != "app" && kind != "game" {
                return Err(Refused::BadData("Unhide an app or a game"));
            }
            let r = op_text(data.get("ref"), MAX_OP_REF_CHARS)?;
            Ok(serde_json::json!({ "op": op, "kind": kind, "ref": r }))
        }
        "quality" => {
            let key = op_text(data.get("key"), MAX_OP_REF_CHARS)?;
            let kbps = data
                .get("kbps")
                .and_then(Value::as_u64)
                .filter(|k| QUALITY_KBPS.contains(k))
                .ok_or(Refused::BadData("That quality is not one of the choices"))?;
            Ok(serde_json::json!({ "op": op, "key": key, "kbps": kbps }))
        }
        _ => Ok(serde_json::json!({ "op": op })),
    }
}

/// `tv.settings.set`: a small flat object of setting keys (the TV applies only the keys it knows).
fn settings_event_data(data: &Value) -> Result<Value, Refused> {
    let Some(map) = data.as_object() else {
        return Err(Refused::BadData("Those settings are not readable"));
    };
    if map.len() > MAX_SETTINGS_KEYS || data.to_string().len() > MAX_SETTINGS_BYTES {
        return Err(Refused::TooBig);
    }
    if !wall_texts_ok(data) {
        return Err(Refused::BadData("A setting is too long or not plain"));
    }
    Ok(data.clone())
}

/// The TV's wall snapshot: an object, small, with short plain texts (pictures are named, never inline).
fn wall_snapshot(data: &Value) -> Result<(), Refused> {
    if !data.is_object() {
        return Err(Refused::BadData("That wall is not readable"));
    }
    if data.to_string().len() > MAX_WALL_SNAPSHOT_BYTES {
        return Err(Refused::TooBig);
    }
    if !wall_texts_ok(data) {
        return Err(Refused::BadData("That wall has a text that is too long"));
    }
    Ok(())
}

/// The TV's live state: a small object of short plain texts and numbers.
fn tv_state_snapshot(data: &Value) -> Result<(), Refused> {
    if !data.is_object() {
        return Err(Refused::BadData("That TV state is not readable"));
    }
    if data.to_string().len() > MAX_TV_STATE_BYTES {
        return Err(Refused::TooBig);
    }
    if !wall_texts_ok(data) {
        return Err(Refused::BadData(
            "That TV state has a text that is too long",
        ));
    }
    Ok(())
}

fn allow_one(
    sent: &mut HashMap<String, VecDeque<DateTime<Utc>>>,
    from: &str,
    limit: usize,
    now: DateTime<Utc>,
) -> Result<(), Refused> {
    let recent = sent.entry(from.to_string()).or_default();
    while recent
        .front()
        .is_some_and(|t| now - *t >= Duration::seconds(1))
    {
        recent.pop_front();
    }
    if recent.len() >= limit {
        return Err(Refused::TooFast);
    }
    recent.push_back(now);
    Ok(())
}

/// The first event id after a start: milliseconds since 1970, so ids keep rising across restarts.
/// Ids used to start at 1 each time; a TV whose cursor was still below the new last id then
/// silently skipped every event up to its old cursor (switch-input taps lost, 2026-11-14).
fn restart_safe_start(now: DateTime<Utc>) -> u64 {
    u64::try_from(now.timestamp_millis()).unwrap_or(0)
}

impl Queue {
    /// An empty queue whose next event id follows `last_id`.
    fn starting_at(last_id: u64) -> Self {
        Self {
            last_id,
            ..Self::default()
        }
    }

    fn expire(&mut self, now: DateTime<Utc>) {
        self.events.retain(|e| now - e.at < e.life());
        for sent in [&mut self.strokes, &mut self.others, &mut self.uploads] {
            sent.retain(|_, at| at.back().is_some_and(|t| now - *t < Duration::seconds(1)));
        }
        self.photos.retain(|_, p| now - p.at < PHOTO_LIFE);
    }

    /// Tests only: real senders go through `push_named` so events carry the phone's name.
    #[cfg(test)]
    fn push(
        &mut self,
        from: &str,
        input: TvEventInput,
        now: DateTime<Utc>,
    ) -> Result<u64, Refused> {
        self.push_named(from, None, input, now)
    }

    fn push_named(
        &mut self,
        from: &str,
        by: Option<&str>,
        input: TvEventInput,
        now: DateTime<Utc>,
    ) -> Result<u64, Refused> {
        let kind = input.kind.as_str();
        // Only plain text is ever kept for the text kinds: anything else in `data` is dropped.
        let data = if TEXT_KINDS.contains(&kind) {
            serde_json::json!({ "text": text_of(&input.data, MAX_TEXT_CHARS)? })
        } else if kind == "answer.show" {
            serde_json::json!({ "text": text_of(&input.data, MAX_ANSWER_CHARS)? })
        } else if kind == "board.clear" {
            board_clear_data(&input.data)?
        } else if kind == "board.visibility" {
            board_visibility_data(&input.data)?
        } else if NO_DATA_KINDS.contains(&kind) {
            Value::Null
        } else if kind == "board.stroke" {
            self.check_stroke(from, &input.data, now)?;
            input.data
        } else if kind == "tv.tool" {
            let tool = input.data.get("tool").and_then(Value::as_str).unwrap_or("");
            if !TV_TOOLS.contains(&tool) {
                return Err(Refused::BadData("That is not a TV tool"));
            }
            serde_json::json!({ "tool": tool })
        } else if kind == "tv.input" {
            tv_input_data(&input.data)?
        } else if kind == "board.picture" {
            self.expire(now);
            self.picture_data(&input.data)?
        } else if kind == "photos.show" {
            self.expire(now);
            self.photo_list(&input.data)?
        } else if kind == "wallpaper.set" {
            self.expire(now);
            self.wallpaper_data(&input.data)?
        } else if LAYOUT_KINDS.contains(&kind) {
            if kind == "wall.layout.preview" {
                // Only the newest preview matters; older ones would just make the TV flicker.
                self.events.retain(|e| e.kind != "wall.layout.preview");
            }
            layout_event_data(&input.data)?
        } else if kind == SETTINGS_KIND {
            settings_event_data(&input.data)?
        } else if kind == TV_OP_KIND {
            tv_op_data(&input.data)?
        } else if kind == "wall.note.edit" {
            note_edit_data(&input.data)?
        } else if ALARM_KINDS.contains(&kind) {
            alarm_event_data(kind, &input.data)?
        } else if WALL_KINDS.contains(&kind) {
            wall_event_data(&input.data)?
        } else if STREAM_KINDS.contains(&kind) {
            stream_event_data(kind, &input.data)?
        } else if KEY_KINDS.contains(&kind) {
            if kind == "remote.key" {
                // A held key is resent about twice a second and a tap burst is quick: same budget as strokes.
                allow_one(&mut self.strokes, from, MAX_STROKES_PER_SECOND, now)?;
            }
            key_event_data(kind, &input.data)?
        } else {
            return Err(Refused::UnknownKind);
        };
        if kind != "board.stroke" && kind != "remote.key" {
            allow_one(&mut self.others, from, MAX_OTHER_PER_SECOND, now)?;
        }
        self.expire(now);
        self.last_id += 1;
        self.events.push_back(TvEvent {
            id: self.last_id,
            kind: input.kind,
            data,
            at: now,
            by: by.map(clean_sender).filter(|n| !n.is_empty()),
        });
        // Drawing strokes and key presses go first, so a burst cannot push out a message or an answer.
        while self.events.len() > MAX_QUEUE {
            let stroke = self
                .events
                .iter()
                .position(|e| e.kind == "board.stroke" || e.kind == "remote.key");
            self.events.remove(stroke.unwrap_or(0));
        }
        Ok(self.last_id)
    }

    /// The wallpaper choice: a type, an optional palette, dim and blur from 0 to 1, and for a photo
    /// the id of a photo still waiting here. Anything else in `data` is dropped.
    fn wallpaper_data(&self, data: &Value) -> Result<Value, Refused> {
        let kind = data.get("type").and_then(Value::as_str).unwrap_or("wash");
        if !WALLPAPER_TYPES.contains(&kind) {
            return Err(Refused::BadData("Unknown wallpaper type"));
        }
        let unit = |name: &str, default: f64| -> Result<f64, Refused> {
            match data.get(name) {
                None | Some(Value::Null) => Ok(default),
                Some(v) => v
                    .as_f64()
                    .filter(|x| (0.0..=1.0).contains(x))
                    .ok_or(Refused::BadData("Dim and blur are between 0 and 1")),
            }
        };
        let mut out = serde_json::json!({
            "type": kind,
            "dim": unit("dim", 0.45)?,
            "blur": unit("blur", 0.3)?,
        });
        if kind == "wash"
            && let Some(p) = data.get("palette").filter(|p| !p.is_null())
        {
            let name = p
                .as_str()
                .filter(|s| WALLPAPER_PALETTES.contains(&s.to_ascii_lowercase().as_str()))
                .ok_or(Refused::BadData("Unknown palette"))?;
            out["palette"] = Value::String(name.to_string());
        }
        if kind == "photo" {
            let id = data
                .get("photoId")
                .or_else(|| data.get("id"))
                .and_then(Value::as_u64)
                .ok_or(Refused::BadData("The photo is missing"))?;
            if !self.photos.contains_key(&id) {
                return Err(Refused::BadData("The photo is no longer here"));
            }
            out["photoId"] = Value::from(id);
            out["id"] = Value::from(id);
        }
        Ok(out)
    }

    /// `board.picture` (round 57, "Show a picture"): the id of one photo still waiting here, shown on the
    /// Family home's sketch card as it is.
    fn picture_data(&self, data: &Value) -> Result<Value, Refused> {
        let id = data
            .get("id")
            .and_then(Value::as_u64)
            .ok_or(Refused::BadData("The picture is missing"))?;
        if !self.photos.contains_key(&id) {
            return Err(Refused::BadData("The picture is no longer here"));
        }
        Ok(serde_json::json!({ "id": id }))
    }

    /// The slideshow's photos: 1 to 20 distinct ids, all of photos still waiting here.
    fn photo_list(&self, data: &Value) -> Result<Value, Refused> {
        let ids = data
            .get("ids")
            .and_then(Value::as_array)
            .ok_or(Refused::BadData("Photos are missing"))?;
        if ids.is_empty() || ids.len() > MAX_PHOTOS {
            return Err(Refused::BadData("Send between 1 and 20 photos"));
        }
        let mut seen: Vec<u64> = Vec::with_capacity(ids.len());
        for id in ids {
            let id = id
                .as_u64()
                .ok_or(Refused::BadData("Photo ids are numbers"))?;
            if !self.photos.contains_key(&id) {
                return Err(Refused::BadData("A photo is no longer here"));
            }
            if !seen.contains(&id) {
                seen.push(id);
            }
        }
        Ok(serde_json::json!({ "ids": seen }))
    }

    fn add_photo(&mut self, from: &str, bytes: Bytes, now: DateTime<Utc>) -> Result<u64, Refused> {
        if bytes.len() > MAX_PHOTO_BYTES {
            return Err(Refused::TooBig);
        }
        let content_type =
            picture_type(&bytes).ok_or(Refused::BadData("Only JPEG or PNG pictures"))?;
        self.expire(now);
        allow_one(&mut self.uploads, from, MAX_UPLOADS_PER_SECOND, now)?;
        self.last_photo += 1;
        self.photos.insert(
            self.last_photo,
            Photo {
                bytes,
                content_type,
                at: now,
            },
        );
        while self.photos.len() > MAX_PHOTOS {
            self.photos.pop_first();
        }
        Ok(self.last_photo)
    }

    fn photo(&mut self, id: u64, now: DateTime<Utc>) -> Option<(Bytes, &'static str)> {
        self.expire(now);
        self.photos
            .get(&id)
            .map(|p| (p.bytes.clone(), p.content_type))
    }

    fn check_stroke(
        &mut self,
        from: &str,
        data: &Value,
        now: DateTime<Utc>,
    ) -> Result<(), Refused> {
        if !data.is_object() && !data.is_array() {
            return Err(Refused::BadData("Stroke data is missing"));
        }
        if data.to_string().len() > MAX_STROKE_BYTES {
            return Err(Refused::TooBig);
        }
        allow_one(&mut self.strokes, from, MAX_STROKES_PER_SECOND, now)
    }

    fn after(&mut self, after: u64, now: DateTime<Utc>) -> Vec<TvEvent> {
        self.expire(now);
        // Ids start again at 1 when the PC app restarts, so a TV holding a higher cursor
        // would wait for ever: a cursor ahead of the newest id means "from the start".
        let after = if after > self.last_id { 0 } else { after };
        self.events
            .iter()
            .filter(|e| e.id > after)
            .cloned()
            .collect()
    }
}

/// Shared by the routes: the queue plus a signal that wakes a held read.
#[derive(Default)]
pub struct TvChannel {
    queue: Mutex<Queue>,
    /// The wall the TV last pushed, with when; also saved to `wall_path` so it survives a restart.
    wall: Mutex<Option<(Value, DateTime<Utc>)>>,
    wall_path: Option<std::path::PathBuf>,
    /// The TV's live state (volume, track, screen), in memory only and gone with a restart.
    state: Mutex<Option<(Value, DateTime<Utc>)>>,
    /// Round 67: small pictures of album photos and saved sketches, for the phone's pickers.
    thumbs: Mutex<Thumbs>,
    wake: Notify,
    held: AtomicUsize,
    /// The newest `remote.edge` from the TV (round 62), for phones that are watching the remote.
    edge: Mutex<Edge>,
    edge_wake: Notify,
    edge_held: AtomicUsize,
}

/// Directions a `remote.edge` may name.
const EDGE_DIRS: &[&str] = &["up", "down", "left", "right"];
/// A `remote.edge` older than this is not worth a bump any more.
const EDGE_LIFE: Duration = Duration::seconds(2);
/// Edges closer together than this are one (key repeat at the end of a row).
const EDGE_GAP: Duration = Duration::milliseconds(120);
/// Phones watching the TV remote at once.
const MAX_EDGE_WATCHERS: usize = 4;

/// The last end-of-row bump: a counter, its direction and when.
#[derive(Default)]
struct Edge {
    seq: u64,
    dir: &'static str,
    at: Option<DateTime<Utc>>,
}

impl Edge {
    /// Notes an edge from the TV. `Ok(false)` when it came too soon after the last one to count.
    fn push(&mut self, data: &Value, now: DateTime<Utc>) -> Result<bool, Refused> {
        let dir = data
            .get("dir")
            .and_then(Value::as_str)
            .and_then(|d| EDGE_DIRS.iter().find(|k| **k == d))
            .ok_or(Refused::BadData("That direction is not known"))?;
        if self.at.is_some_and(|t| now - t < EDGE_GAP) {
            return Ok(false);
        }
        self.seq += 1;
        self.dir = dir;
        self.at = Some(now);
        Ok(true)
    }

    /// The edge after `after` if it is still fresh. A cursor ahead of `seq` (the PC app restarted) counts as 0.
    fn since(&self, after: u64, now: DateTime<Utc>) -> Option<(u64, &'static str)> {
        let after = if after > self.seq { 0 } else { after };
        let fresh = self.at.is_some_and(|t| now - t < EDGE_LIFE);
        (self.seq > after && fresh).then_some((self.seq, self.dir))
    }
}

/// One held read; gives up its place when dropped.
struct HeldRead<'a>(&'a AtomicUsize);

impl Drop for HeldRead<'_> {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

/// What `tv-wall.json` holds.
#[derive(Serialize, Deserialize)]
struct StoredWall {
    wall: Value,
    at: DateTime<Utc>,
}

impl TvChannel {
    /// A channel that loads the saved wall from `path` and saves each accepted snapshot there.
    /// A missing file is fine; an unreadable or oversized one is ignored with a log line.
    pub fn with_wall_file(path: std::path::PathBuf) -> Self {
        let wall = match std::fs::read(&path) {
            Ok(bytes) => match serde_json::from_slice::<StoredWall>(&bytes) {
                Ok(s) if wall_snapshot(&s.wall).is_ok() => Some((s.wall, s.at)),
                _ => {
                    tracing::warn!("ignoring unreadable TV wall file {}", path.display());
                    None
                }
            },
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => None,
            Err(e) => {
                tracing::warn!("cannot read TV wall file {}: {e}", path.display());
                None
            }
        };
        Self {
            wall: Mutex::new(wall),
            wall_path: Some(path),
            queue: Mutex::new(Queue::starting_at(restart_safe_start(Utc::now()))),
            ..Self::default()
        }
    }

    fn save_wall(&self, wall: &Value, at: DateTime<Utc>) -> std::io::Result<()> {
        let Some(path) = &self.wall_path else {
            return Ok(());
        };
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let bytes = serde_json::to_vec(&serde_json::json!({ "wall": wall, "at": at }))?;
        let tmp = path.with_extension("json.tmp");
        std::fs::write(&tmp, bytes)?;
        std::fs::rename(&tmp, path)
    }

    fn send(&self, from: &str, by: Option<&str>, input: TvEventInput) -> Result<u64, Refused> {
        let id = self
            .queue
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .push_named(from, by, input, Utc::now())?;
        self.wake.notify_waiters();
        Ok(id)
    }

    fn add_photo(&self, from: &str, bytes: Bytes) -> Result<u64, Refused> {
        self.queue
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .add_photo(from, bytes, Utc::now())
    }

    fn photo(&self, id: u64) -> Option<(Bytes, &'static str)> {
        self.queue
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .photo(id, Utc::now())
    }

    fn put_thumb(&self, kind: &str, r: &str, bytes: Bytes) -> Result<(), Refused> {
        self.thumbs
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .put(kind, r, bytes, Utc::now())
    }

    fn thumb(&self, kind: &str, r: &str) -> Option<Bytes> {
        self.thumbs
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(kind, r)
    }

    fn delete_thumb(&self, kind: &str, r: &str) -> Result<bool, Refused> {
        self.thumbs
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .remove(kind, r)
    }

    pub fn set_wall(&self, wall: Value) -> Result<(), Refused> {
        wall_snapshot(&wall)?;
        let at = Utc::now();
        if let Err(e) = self.save_wall(&wall, at) {
            tracing::warn!("cannot save the TV wall: {e}");
        }
        *self.wall.lock().unwrap_or_else(|e| e.into_inner()) = Some((wall, at));
        Ok(())
    }

    /// Whether a wall has been shared or saved yet.
    pub fn has_wall(&self) -> bool {
        self.wall
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .is_some()
    }

    pub fn wall(&self) -> Value {
        match &*self.wall.lock().unwrap_or_else(|e| e.into_inner()) {
            Some((wall, at)) => serde_json::json!({ "wall": wall, "at": at.to_rfc3339() }),
            None => serde_json::json!({ "wall": null, "at": null }),
        }
    }

    fn set_state(&self, state: Value) -> Result<(), Refused> {
        tv_state_snapshot(&state)?;
        *self.state.lock().unwrap_or_else(|e| e.into_inner()) = Some((state, Utc::now()));
        Ok(())
    }

    fn state(&self) -> Value {
        match &*self.state.lock().unwrap_or_else(|e| e.into_inner()) {
            Some((state, at)) => serde_json::json!({ "state": state, "at": at.to_rfc3339() }),
            None => serde_json::json!({ "state": null, "at": null }),
        }
    }

    fn hold(&self) -> Option<HeldRead<'_>> {
        let before = self.held.fetch_add(1, Ordering::SeqCst);
        let place = HeldRead(&self.held);
        (before < MAX_HELD_READS).then_some(place)
    }

    fn read(&self, after: u64) -> Vec<TvEvent> {
        self.queue
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .after(after, Utc::now())
    }
}

// ---------------------------------------------------------------- Routes

pub fn routes() -> Router<Arc<TvChannel>> {
    let events = Router::new()
        .route("/tv/event", post(send))
        .route("/tv/events", get(read))
        .layer(DefaultBodyLimit::max(MAX_BODY_BYTES));
    let photos = Router::new()
        .route("/tv/photo", post(upload_photo))
        .route("/tv/event/photo/{id}", get(fetch_photo))
        // A little over the photo limit, so the handler can answer "too big" in plain words.
        .layer(DefaultBodyLimit::max(MAX_PHOTO_BYTES + 1024));
    // The wall snapshot: the TV puts it after every change and on boot, phones read it.
    let wall = Router::new()
        .route("/tv/wall", get(read_wall).put(put_wall))
        .layer(DefaultBodyLimit::max(MAX_WALL_SNAPSHOT_BYTES + 1024));
    // The TV's live state (volume, now playing): the TV puts it when it changes, phones read it.
    let state = Router::new()
        .route("/tv/state", get(read_state).put(put_state))
        .layer(DefaultBodyLimit::max(MAX_TV_STATE_BYTES + 1024));
    // Round 67: thumbnails of the TV's album photos and saved sketches. The TV puts and deletes them,
    // any paired device reads them.
    let thumbs = Router::new()
        .route(
            "/tv/thumb/{kind}/{name}",
            get(read_thumb).put(put_thumb).delete(delete_thumb),
        )
        .layer(DefaultBodyLimit::max(MAX_THUMB_BYTES + 1024));
    let edge = Router::new()
        .route("/tv/edge", get(read_edge).post(send_edge))
        .layer(DefaultBodyLimit::max(256));
    events
        .merge(photos)
        .merge(wall)
        .merge(state)
        .merge(thumbs)
        .merge(edge)
}

#[derive(Deserialize)]
struct EdgeQuery {
    #[serde(default)]
    after: u64,
}

/// The TV says its D-pad hit the end of a row: `{"dir": "left"}`; the PC forwards it as `remote.edge`.
async fn send_edge(
    State(tv): State<Arc<TvChannel>>,
    device: Option<Extension<PairedDevice>>,
    Json(data): Json<Value>,
) -> ApiResult<Value> {
    if role_of(&device) != Some(DeviceRole::Tv) {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Only the TV can say that".into(),
        ));
    }
    let kept = tv
        .edge
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .push(&data, Utc::now())
        .map_err(Refused::into_error)?;
    if kept {
        tv.edge_wake.notify_waiters();
    }
    Ok(Json(serde_json::json!({ "ok": true })))
}

/// A phone holds up to 15 seconds for the next `remote.edge`: `{"kind":"remote.edge","seq":n,"dir":"left"}`,
/// or `{"seq":n,"kind":null}` when nothing came.
async fn read_edge(
    State(tv): State<Arc<TvChannel>>,
    device: Option<Extension<PairedDevice>>,
    Query(q): Query<EdgeQuery>,
) -> ApiResult<Value> {
    if role_of(&device) != Some(DeviceRole::Phone) {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Only a phone can read these".into(),
        ));
    }
    let before = tv.edge_held.fetch_add(1, Ordering::SeqCst);
    let _place = HeldRead(&tv.edge_held);
    if before >= MAX_EDGE_WATCHERS {
        return Err(Refused::TooFast.into_error());
    }
    let deadline = tokio::time::Instant::now() + EDGE_LONG_POLL;
    loop {
        let woken = tv.edge_wake.notified();
        tokio::pin!(woken);
        woken.as_mut().enable();
        let (seq, found) = {
            let e = tv.edge.lock().unwrap_or_else(|e| e.into_inner());
            (e.seq, e.since(q.after, Utc::now()))
        };
        if let Some((seq, dir)) = found {
            return Ok(Json(
                serde_json::json!({ "kind": "remote.edge", "seq": seq, "dir": dir }),
            ));
        }
        if tokio::time::timeout_at(deadline, woken).await.is_err() {
            return Ok(Json(serde_json::json!({ "kind": null, "seq": seq })));
        }
    }
}

async fn put_wall(
    State(tv): State<Arc<TvChannel>>,
    device: Option<Extension<PairedDevice>>,
    Json(wall): Json<Value>,
) -> ApiResult<Value> {
    if role_of(&device) != Some(DeviceRole::Tv) {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Only the TV can share its wall".into(),
        ));
    }
    tv.set_wall(wall).map_err(Refused::into_error)?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

async fn put_state(
    State(tv): State<Arc<TvChannel>>,
    device: Option<Extension<PairedDevice>>,
    Json(body): Json<Value>,
) -> ApiResult<Value> {
    if role_of(&device) != Some(DeviceRole::Tv) {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Only the TV can share its state".into(),
        ));
    }
    tv.set_state(body).map_err(Refused::into_error)?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

async fn read_state(State(tv): State<Arc<TvChannel>>) -> ApiResult<Value> {
    Ok(Json(tv.state()))
}

async fn read_wall(State(tv): State<Arc<TvChannel>>) -> ApiResult<Value> {
    Ok(Json(tv.wall()))
}

async fn upload_photo(
    State(tv): State<Arc<TvChannel>>,
    device: Option<Extension<PairedDevice>>,
    body: Bytes,
) -> ApiResult<Value> {
    let Some(device) = device.filter(|d| d.0.role == DeviceRole::Phone) else {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Only a phone can send to the TV".into(),
        ));
    };
    let id = tv
        .add_photo(&device.0.id, body)
        .map_err(Refused::into_error)?;
    Ok(Json(serde_json::json!({ "id": id })))
}

async fn fetch_photo(
    State(tv): State<Arc<TvChannel>>,
    device: Option<Extension<PairedDevice>>,
    Path(id): Path<u64>,
) -> Result<Response, ApiError> {
    if role_of(&device) != Some(DeviceRole::Tv) {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Only the TV can read these".into(),
        ));
    }
    let (bytes, content_type) = tv
        .photo(id)
        .ok_or_else(|| ApiError(StatusCode::NOT_FOUND, "That photo is gone".into()))?;
    Ok((
        [
            (header::CONTENT_TYPE, content_type),
            (header::CACHE_CONTROL, "no-store"),
            (header::X_CONTENT_TYPE_OPTIONS, "nosniff"),
        ],
        bytes,
    )
        .into_response())
}

async fn put_thumb(
    State(tv): State<Arc<TvChannel>>,
    device: Option<Extension<PairedDevice>>,
    Path((kind, name)): Path<(String, String)>,
    body: Bytes,
) -> ApiResult<Value> {
    if role_of(&device) != Some(DeviceRole::Tv) {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Only the TV can share thumbnails".into(),
        ));
    }
    tv.put_thumb(&kind, &name, body)
        .map_err(Refused::into_error)?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

async fn delete_thumb(
    State(tv): State<Arc<TvChannel>>,
    device: Option<Extension<PairedDevice>>,
    Path((kind, name)): Path<(String, String)>,
) -> ApiResult<Value> {
    if role_of(&device) != Some(DeviceRole::Tv) {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Only the TV can remove thumbnails".into(),
        ));
    }
    let removed = tv.delete_thumb(&kind, &name).map_err(Refused::into_error)?;
    Ok(Json(serde_json::json!({ "ok": true, "removed": removed })))
}

async fn read_thumb(
    State(tv): State<Arc<TvChannel>>,
    device: Option<Extension<PairedDevice>>,
    Path((kind, name)): Path<(String, String)>,
) -> Result<Response, ApiError> {
    if device.is_none() {
        return Err(ApiError(StatusCode::FORBIDDEN, "Not paired".into()));
    }
    Thumbs::check(&kind, &name).map_err(Refused::into_error)?;
    let bytes = tv
        .thumb(&kind, &name)
        .ok_or_else(|| ApiError(StatusCode::NOT_FOUND, "No thumbnail for that".into()))?;
    Ok((
        [
            (header::CONTENT_TYPE, "image/jpeg"),
            (header::CACHE_CONTROL, "private, max-age=300"),
            (header::X_CONTENT_TYPE_OPTIONS, "nosniff"),
        ],
        bytes,
    )
        .into_response())
}

fn role_of(device: &Option<Extension<PairedDevice>>) -> Option<DeviceRole> {
    device.as_ref().map(|d| d.0.role)
}

/// What a phone that may only play can send to the TV: the remote, typing, and its own stream.
const PLAYER_KINDS: &[&str] = &["remote.key", "type.text", "stream.start", "stream.stop"];

async fn send(
    State(tv): State<Arc<TvChannel>>,
    device: Option<Extension<PairedDevice>>,
    Json(input): Json<TvEventInput>,
) -> ApiResult<Value> {
    let Some(device) = device.filter(|d| d.0.role == DeviceRole::Phone) else {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Only a phone can send to the TV".into(),
        ));
    };
    if device.0.access == DeviceAccess::Player && !PLAYER_KINDS.contains(&input.kind.as_str()) {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "This phone may only play. You can change that on the PC, under Devices.".into(),
        ));
    }
    let id = tv
        .send(&device.0.id, Some(&device.0.name), input)
        .map_err(Refused::into_error)?;
    Ok(Json(serde_json::json!({ "id": id })))
}

#[derive(Deserialize)]
struct ReadQuery {
    #[serde(default)]
    after: u64,
}

async fn read(
    State(tv): State<Arc<TvChannel>>,
    device: Option<Extension<PairedDevice>>,
    Query(q): Query<ReadQuery>,
) -> ApiResult<Vec<TvEvent>> {
    if role_of(&device) != Some(DeviceRole::Tv) {
        return Err(ApiError(
            StatusCode::FORBIDDEN,
            "Only the TV can read these".into(),
        ));
    }
    let Some(_place) = tv.hold() else {
        return Err(Refused::TooFast.into_error());
    };
    let deadline = tokio::time::Instant::now() + LONG_POLL;
    loop {
        // Ask to be woken before looking, so an event sent in between is not missed.
        let woken = tv.wake.notified();
        tokio::pin!(woken);
        woken.as_mut().enable();
        let found = tv.read(q.after);
        if !found.is_empty() {
            return Ok(Json(found));
        }
        if tokio::time::timeout_at(deadline, woken).await.is_err() {
            return Ok(Json(Vec::new()));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn at(secs: i64) -> DateTime<Utc> {
        DateTime::from_timestamp(1_800_000_000 + secs, 0).unwrap()
    }

    fn input(kind: &str, data: Value) -> TvEventInput {
        TvEventInput {
            kind: kind.to_string(),
            data,
        }
    }

    #[test]
    fn after_a_restart_new_events_still_reach_a_tv_with_an_old_cursor() {
        // Before: the hub had handed out ids up to 5 and the TV's cursor is 5.
        let tv_cursor = 5;
        // The hub restarts later and starts from the clock, not from 0.
        let mut q = Queue::starting_at(restart_safe_start(at(60)));
        let id = q
            .push("p1", input("tv.input", json!({ "to": "kynthos" })), at(61))
            .unwrap();
        assert!(
            id > tv_cursor,
            "a new id must be above any id from before the restart"
        );
        let got = q.after(tv_cursor, at(61));
        assert_eq!(
            got.len(),
            1,
            "the TV must receive the event sent after the restart"
        );
        assert_eq!(got[0].kind, "tv.input");
    }

    #[test]
    fn a_restart_later_starts_higher_than_an_earlier_one() {
        assert!(restart_safe_start(at(10)) > restart_safe_start(at(0)));
    }

    #[test]
    fn a_remote_key_keeps_only_a_known_key_and_expires_after_two_seconds() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input(
                "remote.key",
                json!({ "key": "UP", "act": "down", "seq": 7, "x": 1 }),
            ),
            at(0),
        )
        .unwrap();
        q.push("p1", input("remote.key", json!({ "key": "OK" })), at(0))
            .unwrap();
        for bad in [
            json!({ "key": "REBOOT" }),
            json!({ "key": "up" }),
            json!({ "key": "UP", "act": "hold" }),
            json!({}),
        ] {
            assert!(q.push("p1", input("remote.key", bad), at(0)).is_err());
        }
        let got = q.after(0, at(1));
        assert_eq!(got[0].data, json!({ "key": "UP", "act": "down", "seq": 7 }));
        assert_eq!(
            got[1].data,
            json!({ "key": "OK", "act": "press", "seq": 0 })
        );
        assert!(
            q.after(0, at(3)).is_empty(),
            "a late key is dropped, never replayed"
        );
    }

    #[test]
    fn keys_have_their_own_budget_and_never_use_up_the_other_events() {
        let mut q = Queue::default();
        for _ in 0..MAX_STROKES_PER_SECOND {
            q.push("p1", input("remote.key", json!({ "key": "DOWN" })), at(0))
                .unwrap();
        }
        assert_eq!(
            q.push("p1", input("remote.key", json!({ "key": "DOWN" })), at(0)),
            Err(Refused::TooFast)
        );
        // Messages still go through: keys do not count against the five a second for the rest.
        q.push("p1", input("message.show", json!({ "text": "hi" })), at(0))
            .unwrap();
    }

    #[test]
    fn app_open_keeps_one_plain_link_and_drops_the_rest() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input(
                "app.open",
                json!({ "link": "https://www.youtube.com/", "x": 1 }),
            ),
            at(0),
        )
        .unwrap();
        assert!(q.push("p1", input("app.open", json!({})), at(1)).is_err());
        assert!(
            q.push("p1", input("app.open", json!({ "link": "" })), at(1))
                .is_err()
        );
        let long = "a".repeat(MAX_APP_LINK_CHARS + 1);
        assert!(
            q.push("p1", input("app.open", json!({ "link": long })), at(1))
                .is_err()
        );
        assert_eq!(
            q.after(0, at(2))[0].data,
            json!({ "link": "https://www.youtube.com/" })
        );
    }

    #[test]
    fn tv_tools_pictures_and_previews_keep_only_what_they_name() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input("tv.tool", json!({ "tool": "devopts", "x": 1 })),
            at(0),
        )
        .unwrap();
        assert_eq!(
            q.push("p1", input("tv.tool", json!({ "tool": "reboot" })), at(0)),
            Err(Refused::BadData("That is not a TV tool"))
        );
        assert!(q.push("p1", input("tv.tool", json!({})), at(0)).is_err());
        q.push("p1", input("screensaver.preview", json!({ "x": 1 })), at(0))
            .unwrap();
        let id = q.add_photo("p1", Bytes::from_static(JPEG), at(0)).unwrap();
        q.push(
            "p1",
            input("board.picture", json!({ "id": id, "x": 1 })),
            at(1),
        )
        .unwrap();
        assert!(
            q.push("p1", input("board.picture", json!({ "id": id + 9 })), at(1))
                .is_err()
        );
        let got = q.after(0, at(1));
        assert_eq!(got[0].data, json!({ "tool": "devopts" }));
        assert_eq!(got[1].data, Value::Null);
        assert_eq!(got[2].data, json!({ "id": id }));
    }

    #[test]
    fn tv_input_keeps_only_a_known_target() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input("tv.input", json!({ "to": "hdmi1", "x": 1 })),
            at(0),
        )
        .unwrap();
        q.push("p1", input("tv.input", json!({ "to": "kynthos" })), at(1))
            .unwrap();
        for bad in [
            json!({ "to": "hdmi2" }),
            json!({ "to": 1 }),
            json!({}),
            json!("hdmi1"),
        ] {
            assert_eq!(
                q.push("p1", input("tv.input", bad), at(2)),
                Err(Refused::BadData("That is not a TV input"))
            );
        }
        let got = q.after(0, at(2));
        assert_eq!(got[0].data, json!({ "to": "hdmi1" }));
        assert_eq!(got[1].data, json!({ "to": "kynthos" }));
    }

    #[test]
    fn tv_input_may_name_another_input_by_its_id() {
        let mut q = Queue::default();
        let id = "com.mtk.tv/.hdmi.HDMIInputService/HW6";
        q.push(
            "p1",
            input("tv.input", json!({ "to": id, "id": id })),
            at(0),
        )
        .unwrap();
        for bad in [
            json!({ "to": id }),
            json!({ "to": id, "id": "other" }),
            json!({ "to": "x".repeat(101), "id": "x".repeat(101) }),
        ] {
            assert!(q.push("p1", input("tv.input", bad), at(1)).is_err());
        }
        assert_eq!(q.after(0, at(1))[0].data, json!({ "to": id, "id": id }));
    }

    #[test]
    fn tv_input_can_rename_hdmi_1_with_a_short_plain_name() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input("tv.input", json!({ "name": " Set-top box ", "x": 1 })),
            at(0),
        )
        .unwrap();
        q.push("p1", input("tv.input", json!({ "name": "" })), at(1))
            .unwrap();
        let long = "x".repeat(25);
        for bad in [
            json!({ "name": long }),
            json!({ "name": "a
b" }),
            json!({ "name": 4 }),
        ] {
            assert!(q.push("p1", input("tv.input", bad), at(2)).is_err());
        }
        let got = q.after(0, at(2));
        assert_eq!(got[0].data, json!({ "name": "Set-top box" }));
        assert_eq!(got[1].data, json!({ "name": "" }));
    }

    #[test]
    fn an_edge_keeps_a_known_direction_and_goes_stale() {
        let mut e = Edge::default();
        assert_eq!(e.push(&json!({ "dir": "left", "x": 1 }), at(0)), Ok(true));
        assert_eq!(e.since(0, at(1)), Some((1, "left")));
        assert_eq!(e.since(1, at(1)), None);
        assert_eq!(e.since(0, at(3)), None);
        // The PC app restarted: a phone cursor ahead of the counter starts again.
        assert_eq!(e.since(9, at(1)), Some((1, "left")));
    }

    #[test]
    fn an_edge_refuses_unknown_directions_and_merges_key_repeat() {
        let mut e = Edge::default();
        assert!(e.push(&json!({ "dir": "sideways" }), at(0)).is_err());
        assert!(e.push(&json!({}), at(0)).is_err());
        assert_eq!(e.push(&json!({ "dir": "up" }), at(0)), Ok(true));
        let soon = at(0) + Duration::milliseconds(50);
        assert_eq!(e.push(&json!({ "dir": "down" }), soon), Ok(false));
        assert_eq!(e.since(0, soon), Some((1, "up")));
        assert_eq!(e.push(&json!({ "dir": "down" }), at(1)), Ok(true));
    }

    #[test]
    fn wallpaper_wash_keeps_a_known_palette_and_clamps_nothing_silently() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input(
                "wallpaper.set",
                json!({ "type": "wash", "palette": "Neon", "dim": 0.5, "blur": 0.2, "extra": 1 }),
            ),
            at(0),
        )
        .unwrap();
        let got = q.after(0, at(1));
        assert_eq!(
            got[0].data,
            json!({ "type": "wash", "dim": 0.5, "blur": 0.2, "palette": "Neon" })
        );
    }

    #[test]
    fn wallpaper_refuses_unknown_types_palettes_and_out_of_range_values() {
        let mut q = Queue::default();
        for bad in [
            json!({ "type": "video" }),
            json!({ "type": "wash", "palette": "plaid" }),
            json!({ "type": "wash", "dim": 1.5 }),
            json!({ "type": "wash", "blur": -0.1 }),
            json!({ "type": "photo" }),
            json!({ "type": "photo", "photoId": 99 }),
        ] {
            assert!(q.push("p1", input("wallpaper.set", bad), at(0)).is_err());
        }
    }

    #[test]
    fn wallpaper_game_art_needs_no_palette_or_photo() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input("wallpaper.set", json!({ "type": "game", "dim": 0.4 })),
            at(0),
        )
        .unwrap();
        assert_eq!(q.after(0, at(1))[0].data["type"], "game");
    }

    #[test]
    fn keeps_a_message_and_gives_it_an_id() {
        let mut q = Queue::default();
        let id = q
            .push(
                "p1",
                input("message.show", json!({ "text": "Dinner is ready" })),
                at(0),
            )
            .unwrap();
        let got = q.after(0, at(1));
        assert_eq!(got.len(), 1);
        assert_eq!(got[0].id, id);
        assert_eq!(got[0].data, json!({ "text": "Dinner is ready" }));
    }

    #[test]
    fn only_returns_events_after_the_given_id() {
        let mut q = Queue::default();
        let first = q
            .push("p1", input("board.clear", Value::Null), at(0))
            .unwrap();
        q.push("p1", input("board.close", Value::Null), at(1))
            .unwrap();
        let got = q.after(first, at(2));
        assert_eq!(got.len(), 1);
        assert_eq!(got[0].kind, "board.close");
    }

    #[test]
    fn board_visibility_keeps_only_a_known_mode_and_its_times() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input("board.visibility", json!({ "mode": "always", "x": 1 })),
            at(0),
        )
        .unwrap();
        q.push(
            "p1",
            input(
                "board.visibility",
                json!({ "mode": "until", "until": 1_762_700_000_000_i64 }),
            ),
            at(1),
        )
        .unwrap();
        q.push(
            "p1",
            input(
                "board.visibility",
                json!({ "mode": "window", "from": 10, "until": 20 }),
            ),
            at(2),
        )
        .unwrap();
        let got = q.after(0, at(3));
        assert_eq!(got[0].data, json!({ "mode": "always" }));
        assert_eq!(
            got[1].data,
            json!({ "mode": "until", "until": 1_762_700_000_000_i64 })
        );
        assert_eq!(
            got[2].data,
            json!({ "mode": "window", "from": 10, "until": 20 })
        );
    }

    #[test]
    fn board_visibility_refuses_unknown_modes_and_bad_times() {
        let mut q = Queue::default();
        for bad in [
            json!({ "mode": "sometimes" }),
            json!({}),
            json!({ "mode": "until" }),
            json!({ "mode": "until", "until": -5 }),
            json!({ "mode": "window", "from": 20, "until": 10 }),
            json!({ "mode": "window", "until": 10 }),
        ] {
            assert!(
                matches!(
                    q.push("p1", input("board.visibility", bad.clone()), at(0)),
                    Err(Refused::BadData(_))
                ),
                "{bad}"
            );
        }
    }

    #[test]
    fn board_clear_keeps_only_a_short_plain_backdrop_key() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input("board.clear", json!({ "bg": "sekiro", "x": 1 })),
            at(0),
        )
        .unwrap();
        q.push("p1", input("board.clear", json!({ "x": 1 })), at(1))
            .unwrap();
        q.push("p1", input("board.clear", Value::Null), at(2))
            .unwrap();
        let got = q.after(0, at(3));
        assert_eq!(got[0].data, json!({ "bg": "sekiro" }));
        assert_eq!(got[1].data, Value::Null);
        assert_eq!(got[2].data, Value::Null);
    }

    #[test]
    fn board_clear_refuses_a_long_or_control_character_backdrop() {
        let mut q = Queue::default();
        let long = "a".repeat(MAX_BG_CHARS + 1);
        assert_eq!(
            q.push("p1", input("board.clear", json!({ "bg": long })), at(0)),
            Err(Refused::TooBig)
        );
        let ok = "a".repeat(MAX_BG_CHARS);
        assert!(
            q.push("p1", input("board.clear", json!({ "bg": ok })), at(0))
                .is_ok()
        );
        assert!(matches!(
            q.push(
                "p1",
                input("board.clear", json!({ "bg": "a\u{1b}b" })),
                at(1)
            ),
            Err(Refused::BadData(_))
        ));
        assert!(matches!(
            q.push("p1", input("board.clear", json!({ "bg": 5 })), at(1)),
            Err(Refused::BadData(_))
        ));
    }

    #[test]
    fn board_close_stays_without_data() {
        let mut q = Queue::default();
        q.push("p1", input("board.close", json!({ "bg": "x" })), at(0))
            .unwrap();
        assert_eq!(q.after(0, at(1))[0].data, Value::Null);
    }

    #[test]
    fn rejects_an_unknown_kind() {
        let mut q = Queue::default();
        let r = q.push("p1", input("run.command", json!({ "text": "calc" })), at(0));
        assert_eq!(r, Err(Refused::UnknownKind));
    }

    const JPEG: &[u8] = &[0xFF, 0xD8, 0xFF, 0xE0, 1, 2, 3];
    const PNG: &[u8] = b"\x89PNG\r\n\x1a\n....";

    #[test]
    fn keeps_a_photo_and_serves_it_with_its_type() {
        let mut q = Queue::default();
        let id = q.add_photo("p1", Bytes::from_static(JPEG), at(0)).unwrap();
        let (bytes, kind) = q.photo(id, at(1)).unwrap();
        assert_eq!(&bytes[..], JPEG);
        assert_eq!(kind, "image/jpeg");
        let png = q.add_photo("p1", Bytes::from_static(PNG), at(1)).unwrap();
        assert_eq!(q.photo(png, at(1)).unwrap().1, "image/png");
    }

    #[test]
    fn refuses_anything_that_is_not_a_jpeg_or_png() {
        let mut q = Queue::default();
        for bad in [
            &b"<svg onload=alert(1)>"[..],
            b"GIF89a....",
            b"",
            b"MZ\x90\x00",
        ] {
            assert!(matches!(
                q.add_photo("p1", Bytes::copy_from_slice(bad), at(0)),
                Err(Refused::BadData(_))
            ));
        }
    }

    #[test]
    fn refuses_a_photo_over_two_megabytes() {
        let mut q = Queue::default();
        let mut big = JPEG.to_vec();
        big.resize(MAX_PHOTO_BYTES + 1, 0);
        assert_eq!(
            q.add_photo("p1", Bytes::from(big), at(0)),
            Err(Refused::TooBig)
        );
        let mut ok = JPEG.to_vec();
        ok.resize(MAX_PHOTO_BYTES, 0);
        assert!(q.add_photo("p1", Bytes::from(ok), at(0)).is_ok());
    }

    #[test]
    fn keeps_twenty_photos_and_drops_the_oldest() {
        let mut q = Queue::default();
        let mut first = 0;
        for i in 0..(MAX_PHOTOS + 3) {
            let from = format!("p{i}");
            let id = q.add_photo(&from, Bytes::from_static(JPEG), at(0)).unwrap();
            if i == 0 {
                first = id;
            }
        }
        assert!(q.photo(first, at(0)).is_none());
        assert!(q.photo(first + 3, at(0)).is_some());
        assert_eq!(q.photos.len(), MAX_PHOTOS);
    }

    #[test]
    fn photos_expire_after_ten_minutes() {
        let mut q = Queue::default();
        let id = q.add_photo("p1", Bytes::from_static(JPEG), at(0)).unwrap();
        assert!(q.photo(id, at(599)).is_some());
        assert!(q.photo(id, at(600)).is_none());
    }

    #[test]
    fn limits_uploads_per_phone_per_second() {
        let mut q = Queue::default();
        for _ in 0..MAX_UPLOADS_PER_SECOND {
            q.add_photo("p1", Bytes::from_static(JPEG), at(0)).unwrap();
        }
        assert_eq!(
            q.add_photo("p1", Bytes::from_static(JPEG), at(0)),
            Err(Refused::TooFast)
        );
        assert!(q.add_photo("p2", Bytes::from_static(JPEG), at(0)).is_ok());
    }

    #[test]
    fn a_slideshow_may_only_name_photos_that_are_here() {
        let mut q = Queue::default();
        let a = q.add_photo("p1", Bytes::from_static(JPEG), at(0)).unwrap();
        let b = q.add_photo("p1", Bytes::from_static(PNG), at(0)).unwrap();
        q.push(
            "p1",
            input("photos.show", json!({ "ids": [a, b, a] })),
            at(1),
        )
        .unwrap();
        // Repeats are dropped and nothing else of `data` is kept.
        assert_eq!(q.after(0, at(1))[0].data, json!({ "ids": [a, b] }));
        for bad in [
            json!({ "ids": [999] }),
            json!({ "ids": [] }),
            json!({ "ids": ["1"] }),
            json!({ "photos": [1] }),
            json!({ "ids": (1..=21).collect::<Vec<u64>>() }),
        ] {
            assert!(matches!(
                q.push("p2", input("photos.show", bad), at(1)),
                Err(Refused::BadData(_))
            ));
        }
    }

    #[test]
    fn refuses_text_over_the_limit_and_empty_text() {
        let mut q = Queue::default();
        let long = "x".repeat(MAX_TEXT_CHARS + 1);
        assert_eq!(
            q.push("p1", input("message.show", json!({ "text": long })), at(0)),
            Err(Refused::TooBig)
        );
        assert_eq!(
            q.push("p1", input("type.text", json!({ "text": "  " })), at(0)),
            Err(Refused::BadData("Text is empty"))
        );
        assert_eq!(
            q.push("p1", input("type.text", json!({ "wrong": 1 })), at(0)),
            Err(Refused::BadData("Text is missing"))
        );
    }

    #[test]
    fn counts_characters_not_bytes() {
        let mut q = Queue::default();
        let text = "é".repeat(MAX_TEXT_CHARS);
        assert!(
            q.push("p1", input("message.show", json!({ "text": text })), at(0))
                .is_ok()
        );
    }

    #[test]
    fn answers_may_be_longer_than_messages() {
        let mut q = Queue::default();
        let text = "a".repeat(MAX_ANSWER_CHARS);
        assert!(
            q.push("p1", input("answer.show", json!({ "text": text })), at(0))
                .is_ok()
        );
        let over = "a".repeat(MAX_ANSWER_CHARS + 1);
        assert_eq!(
            q.push("p1", input("answer.show", json!({ "text": over })), at(0)),
            Err(Refused::TooBig)
        );
    }

    #[test]
    fn drops_extra_fields_from_text_events() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input(
                "message.show",
                json!({ "text": "hi", "html": "<b>x</b>", "link": "http://x" }),
            ),
            at(0),
        )
        .unwrap();
        assert_eq!(q.after(0, at(0))[0].data, json!({ "text": "hi" }));
    }

    #[test]
    fn refuses_a_stroke_batch_over_two_kilobytes() {
        let mut q = Queue::default();
        let big = json!({ "points": "x".repeat(MAX_STROKE_BYTES) });
        assert_eq!(
            q.push("p1", input("board.stroke", big), at(0)),
            Err(Refused::TooBig)
        );
    }

    #[test]
    fn limits_strokes_per_phone_per_second() {
        let mut q = Queue::default();
        for _ in 0..MAX_STROKES_PER_SECOND {
            q.push("p1", input("board.stroke", json!({ "p": [1, 2] })), at(0))
                .unwrap();
        }
        assert_eq!(
            q.push("p1", input("board.stroke", json!({ "p": [1, 2] })), at(0)),
            Err(Refused::TooFast)
        );
        // Another phone has its own allowance, and the first one recovers a second later.
        assert!(
            q.push("p2", input("board.stroke", json!({ "p": [1] })), at(0))
                .is_ok()
        );
        assert!(
            q.push("p1", input("board.stroke", json!({ "p": [1] })), at(1))
                .is_ok()
        );
    }

    #[test]
    fn events_expire_and_strokes_expire_sooner() {
        let mut q = Queue::default();
        q.push("p1", input("message.show", json!({ "text": "hi" })), at(0))
            .unwrap();
        q.push("p1", input("board.stroke", json!({ "p": [1] })), at(0))
            .unwrap();
        assert_eq!(q.after(0, at(9)).len(), 2);
        let after_ten = q.after(0, at(10));
        assert_eq!(after_ten.len(), 1);
        assert_eq!(after_ten[0].kind, "message.show");
        assert!(q.after(0, at(60)).is_empty());
    }

    #[test]
    fn wall_changes_wait_for_a_tv_that_is_not_reading() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input(
                "wall.note.add",
                json!({ "text": "Dinner at 8", "by": "S24" }),
            ),
            at(0),
        )
        .unwrap();
        q.push("p1", input("message.show", json!({ "text": "hi" })), at(1))
            .unwrap();
        let later = q.after(0, at(3600));
        assert_eq!(later.len(), 1);
        assert_eq!(later[0].kind, "wall.note.add");
    }

    #[test]
    fn a_cursor_ahead_of_the_newest_event_starts_from_the_beginning() {
        // The PC app restarted: ids began again, but the TV still holds the old cursor.
        let mut q = Queue::default();
        q.push("p1", input("board.clear", Value::Null), at(0))
            .unwrap();
        assert_eq!(q.after(500, at(1)).len(), 1);
    }

    #[test]
    fn refuses_control_characters_in_text() {
        let mut q = Queue::default();
        for text in ["a\u{1b}[31mred", "line\nbreak", "tab\there"] {
            assert!(matches!(
                q.push("p1", input("type.text", json!({ "text": text })), at(0)),
                Err(Refused::BadData(_))
            ));
        }
    }

    #[test]
    fn limits_other_events_per_phone_per_second() {
        let mut q = Queue::default();
        for _ in 0..MAX_OTHER_PER_SECOND {
            q.push("p1", input("board.clear", Value::Null), at(0))
                .unwrap();
        }
        assert_eq!(
            q.push("p1", input("message.show", json!({ "text": "x" })), at(0)),
            Err(Refused::TooFast)
        );
        assert!(
            q.push("p2", input("board.clear", Value::Null), at(0))
                .is_ok()
        );
        assert!(
            q.push("p1", input("board.clear", Value::Null), at(1))
                .is_ok()
        );
    }

    #[test]
    fn a_burst_of_strokes_does_not_push_out_a_message() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input("message.show", json!({ "text": "Dinner" })),
            at(0),
        )
        .unwrap();
        // 300 strokes from ten phones, more than the queue holds.
        for i in 0..300 {
            let phone = format!("p{}", i % 10 + 2);
            q.push(&phone, input("board.stroke", json!({ "p": [1] })), at(0))
                .unwrap();
        }
        let kinds: Vec<String> = q.after(0, at(1)).into_iter().map(|e| e.kind).collect();
        assert!(kinds.contains(&"message.show".to_string()));
        assert!(kinds.len() <= MAX_QUEUE);
    }

    #[test]
    fn turns_away_reads_beyond_the_hold_limit() {
        let channel = TvChannel::default();
        let held: Vec<_> = (0..MAX_HELD_READS).map(|_| channel.hold()).collect();
        assert!(held.iter().all(Option::is_some));
        assert!(channel.hold().is_none());
        drop(held);
        assert!(channel.hold().is_some());
    }

    #[test]
    fn keeps_at_most_two_hundred_events() {
        let mut q = Queue::default();
        for i in 0..(MAX_QUEUE + 25) {
            let phone = format!("p{i}");
            q.push(&phone, input("board.clear", Value::Null), at(0))
                .unwrap();
        }
        let all = q.after(0, at(0));
        assert_eq!(all.len(), MAX_QUEUE);
        assert_eq!(all[0].id, 26);
    }

    #[test]
    fn a_held_read_wakes_when_an_event_is_sent() {
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        rt.block_on(async {
            let channel = std::sync::Arc::new(TvChannel::default());
            let sender = channel.clone();
            let waiter = tokio::spawn({
                let channel = channel.clone();
                async move {
                    let woken = channel.wake.notified();
                    tokio::pin!(woken);
                    woken.as_mut().enable();
                    if channel.read(0).is_empty() {
                        woken.await;
                    }
                    channel.read(0)
                }
            });
            tokio::task::yield_now().await;
            sender
                .send("p1", None, input("message.show", json!({ "text": "hi" })))
                .unwrap();
            let got = tokio::time::timeout(std::time::Duration::from_secs(2), waiter)
                .await
                .unwrap()
                .unwrap();
            assert_eq!(got.len(), 1);
        });
    }

    #[test]
    fn keeps_wall_and_screensaver_messages_and_nothing_else() {
        for (i, kind) in WALL_KINDS.iter().enumerate() {
            let mut q = Queue::default();
            assert!(
                q.push(
                    "p1",
                    input(kind, json!({ "text": "hi", "id": 1 })),
                    at(i as i64),
                )
                .is_ok()
            );
        }
        let mut q = Queue::default();
        assert_eq!(
            q.push("p1", input("wall.nope", json!({})), at(0)),
            Err(Refused::UnknownKind)
        );
    }

    #[test]
    fn refuses_wall_messages_that_are_not_small_plain_objects() {
        let mut q = Queue::default();
        let long = "a".repeat(MAX_WALL_TEXT_CHARS + 1);
        assert!(matches!(
            q.push("p1", input("wall.note.add", json!("text")), at(0)),
            Err(Refused::BadData(_))
        ));
        assert!(matches!(
            q.push("p2", input("wall.note.add", json!({ "text": long })), at(0)),
            Err(Refused::BadData(_))
        ));
        assert!(matches!(
            q.push(
                "p3",
                input("wall.note.add", json!({ "text": "a\nb" })),
                at(0)
            ),
            Err(Refused::BadData(_))
        ));
        let big = json!({ "x": vec!["a".repeat(150); 10] });
        assert_eq!(
            q.push("p4", input("screensaver.set", big), at(0)),
            Err(Refused::TooBig)
        );
    }

    fn layout_with(widgets: usize) -> Value {
        let ws: Vec<Value> = (0..widgets)
            .map(|i| json!({ "id": format!("w{i}"), "type": "clock", "x": 1, "y": 2, "w": 3, "h": 4 }))
            .collect();
        json!({ "v": 1, "bg": "lamp", "widgets": ws })
    }

    #[test]
    fn keeps_a_layout_up_to_forty_widgets_and_sixteen_kilobytes() {
        let mut q = Queue::default();
        assert!(
            q.push("p1", input("wall.layout.set", layout_with(40)), at(0))
                .is_ok()
        );
        assert_eq!(
            q.push("p2", input("wall.layout.set", layout_with(41)), at(0)),
            Err(Refused::TooBig)
        );
        let fat = json!({ "v": 1, "widgets": [], "pad": vec!["a".repeat(150); 120] });
        assert_eq!(
            q.push("p3", input("wall.layout.set", fat), at(0)),
            Err(Refused::TooBig)
        );
        assert!(matches!(
            q.push("p4", input("wall.layout.set", json!("x")), at(0)),
            Err(Refused::BadData(_))
        ));
        assert!(matches!(
            q.push(
                "p5",
                input("wall.layout.set", json!({ "widgets": 3 })),
                at(0)
            ),
            Err(Refused::BadData(_))
        ));
        assert!(matches!(
            q.push(
                "p6",
                input("wall.layout.set", json!({ "widgets": [1] })),
                at(0)
            ),
            Err(Refused::BadData(_))
        ));
    }

    #[test]
    fn a_layout_preview_replaces_the_last_one_and_expires_after_two_minutes() {
        let mut q = Queue::default();
        q.push("p1", input("wall.layout.preview", layout_with(2)), at(0))
            .unwrap();
        q.push("p1", input("wall.layout.preview", layout_with(3)), at(1))
            .unwrap();
        let previews = q
            .events
            .iter()
            .filter(|e| e.kind == "wall.layout.preview")
            .count();
        assert_eq!(previews, 1);
        let e = q.events.back().unwrap();
        assert_eq!(e.life(), Duration::minutes(2));
        let saved = TvEvent {
            id: 9,
            kind: "wall.layout.set".into(),
            data: json!({}),
            at: at(0),
            by: None,
        };
        assert_eq!(saved.life(), WALL_LIFE);
    }

    #[test]
    fn keeps_a_tv_op_with_only_its_own_fields() {
        let mut q = Queue::default();
        let rows = json!({ "op": "rows", "rows": [
            { "id": "favorites", "visible": true, "extra": 1 }, { "id": "row-2", "visible": false }], "x": 1 });
        q.push("p1", input("tv.op", rows), at(0)).unwrap();
        let kept = &q.events.back().unwrap().data;
        assert_eq!(
            kept["rows"][0],
            json!({ "id": "favorites", "visible": true })
        );
        assert!(kept.get("x").is_none());
        q.push(
            "p1",
            input(
                "tv.op",
                json!({ "op": "unhide", "kind": "game", "ref": "elden-ring", "z": 1 }),
            ),
            at(1),
        )
        .unwrap();
        assert_eq!(
            q.events.back().unwrap().data,
            json!({ "op": "unhide", "kind": "game", "ref": "elden-ring" })
        );
        for op in ["backup", "restore", "update"] {
            q.push(
                "p2",
                input("tv.op", json!({ "op": op, "junk": true })),
                at(2),
            )
            .unwrap();
            assert_eq!(q.events.back().unwrap().data, json!({ "op": op }));
        }
        q.push(
            "p3",
            input(
                "tv.op",
                json!({ "op": "quality", "key": "uuid-1", "kbps": 15000 }),
            ),
            at(3),
        )
        .unwrap();
        assert_eq!(q.events.back().unwrap().data["kbps"], 15000);
    }

    #[test]
    fn refuses_tv_ops_that_are_unknown_too_big_or_badly_shaped() {
        let mut q = Queue::default();
        let bad = |q: &mut Queue, who: &str, v: Value| q.push(who, input("tv.op", v), at(0));
        assert!(matches!(
            bad(&mut q, "a", json!({ "op": "reboot" })),
            Err(Refused::BadData(_))
        ));
        assert!(matches!(
            bad(&mut q, "b", json!({})),
            Err(Refused::BadData(_))
        ));
        assert!(matches!(
            bad(
                &mut q,
                "c",
                json!({ "op": "unhide", "kind": "tv", "ref": "x" })
            ),
            Err(Refused::BadData(_))
        ));
        assert!(matches!(
            bad(
                &mut q,
                "d",
                json!({ "op": "unhide", "kind": "app", "ref": "a
b" })
            ),
            Err(Refused::BadData(_))
        ));
        assert!(matches!(
            bad(
                &mut q,
                "e",
                json!({ "op": "quality", "key": "k", "kbps": 12345 })
            ),
            Err(Refused::BadData(_))
        ));
        assert!(matches!(
            bad(
                &mut q,
                "f",
                json!({ "op": "rows", "rows": [{ "id": "a" }] })
            ),
            Err(Refused::BadData(_))
        ));
        let many: Vec<Value> = (0..21)
            .map(|i| json!({ "id": format!("r{i}"), "visible": true }))
            .collect();
        assert_eq!(
            bad(&mut q, "g", json!({ "op": "rows", "rows": many })),
            Err(Refused::TooBig)
        );
        let long = "a".repeat(MAX_OP_REF_CHARS + 1);
        assert!(matches!(
            bad(
                &mut q,
                "h",
                json!({ "op": "unhide", "kind": "app", "ref": long })
            ),
            Err(Refused::BadData(_))
        ));
        let fat = json!({ "op": "backup", "pad": "a".repeat(3000) });
        assert_eq!(bad(&mut q, "i", fat), Err(Refused::TooBig));
    }

    #[test]
    fn keeps_tv_settings_that_are_small_plain_objects() {
        let mut q = Queue::default();
        assert!(
            q.push(
                "p1",
                input("tv.settings.set", json!({ "h24": true, "pair": "hand" })),
                at(0)
            )
            .is_ok()
        );
        assert!(matches!(
            q.push("p1", input("tv.settings.set", json!([1])), at(1)),
            Err(Refused::BadData(_))
        ));
        let many: serde_json::Map<String, Value> =
            (0..41).map(|i| (format!("k{i}"), json!(1))).collect();
        assert_eq!(
            q.push("p2", input("tv.settings.set", Value::Object(many)), at(0)),
            Err(Refused::TooBig)
        );
        assert!(matches!(
            q.push(
                "p3",
                input(
                    "tv.settings.set",
                    json!({ "a": "x
y" })
                ),
                at(0)
            ),
            Err(Refused::BadData(_))
        ));
        let long = "a".repeat(MAX_WALL_TEXT_CHARS + 1);
        assert!(
            q.push(
                "p4",
                input("tv.settings.set", json!({ "text": long })),
                at(0)
            )
            .is_err()
        );
    }

    #[test]
    fn keeps_a_stream_start_with_only_its_known_fields() {
        let mut q = Queue::default();
        let data = json!({
            "app_uuid": "abc-1", "name": "Elden Ring", "reason": "move",
            "from": "Example Phone", "extra": "dropped"
        });
        q.push("p1", input("stream.start", data), at(0)).unwrap();
        let kept = &q.events.back().unwrap().data;
        assert_eq!(kept["app_uuid"], "abc-1");
        assert_eq!(kept["reason"], "move");
        assert_eq!(kept["from"], "Example Phone");
        assert!(kept.get("extra").is_none());
        let play = json!({ "app_uuid": "abc-1", "name": "Elden Ring", "reason": "play" });
        q.push("p1", input("stream.start", play), at(1)).unwrap();
        assert!(q.events.back().unwrap().data.get("from").is_none());
    }

    #[test]
    fn refuses_a_stream_start_without_a_game_or_a_known_reason() {
        let mut q = Queue::default();
        let ok = json!({ "app_uuid": "a", "name": "G", "reason": "play" });
        let bad = [
            json!("text"),
            json!({ "name": "G", "reason": "play" }),
            json!({ "app_uuid": "a", "reason": "play" }),
            json!({ "app_uuid": "a", "name": "G", "reason": "other" }),
            json!({ "app_uuid": "a", "name": "G" }),
            json!({ "app_uuid": "a", "name": "G\nH", "reason": "play" }),
        ];
        for (i, d) in bad.into_iter().enumerate() {
            assert!(matches!(
                q.push("p1", input("stream.start", d), at(i as i64 * 2)),
                Err(Refused::BadData(_))
            ));
        }
        let long = "a".repeat(MAX_STREAM_NAME_CHARS + 1);
        assert_eq!(
            q.push(
                "p1",
                input(
                    "stream.start",
                    json!({ "app_uuid": "a", "name": long, "reason": "play" })
                ),
                at(20)
            ),
            Err(Refused::TooBig)
        );
        assert!(q.push("p1", input("stream.start", ok), at(21)).is_ok());
    }

    #[test]
    fn a_stream_stop_carries_no_data() {
        let mut q = Queue::default();
        q.push("p1", input("stream.stop", json!({ "x": 1 })), at(0))
            .unwrap();
        assert!(q.events.back().unwrap().data.is_null());
    }

    #[test]
    fn the_tv_wall_is_kept_and_read_back() {
        let ch = TvChannel::default();
        assert!(ch.wall()["wall"].is_null());
        ch.set_wall(json!({ "notes": [{ "text": "Dinner at 8", "by": "Alex" }] }))
            .unwrap();
        assert_eq!(ch.wall()["wall"]["notes"][0]["by"], "Alex");
        assert!(ch.wall()["at"].is_string());
    }

    #[test]
    fn a_wall_snapshot_refuses_inline_pictures_and_huge_bodies() {
        let ch = TvChannel::default();
        let inline = json!({ "album": [{ "ref": "a".repeat(5000) }] });
        assert!(matches!(ch.set_wall(inline), Err(Refused::BadData(_))));
        let huge = json!({ "notes": vec!["a".repeat(190); 400] });
        assert_eq!(ch.set_wall(huge), Err(Refused::TooBig));
        assert!(matches!(ch.set_wall(json!([1])), Err(Refused::BadData(_))));
        assert!(ch.wall()["wall"].is_null());
    }

    #[test]
    fn the_tv_state_is_kept_in_memory_and_read_back() {
        let ch = TvChannel::default();
        assert!(ch.state()["state"].is_null());
        ch.set_state(json!({ "volume": 18, "title": "Daisy", "artist": "Ashnikko", "screen": "Family home" }))
            .unwrap();
        assert_eq!(ch.state()["state"]["volume"], 18);
        assert_eq!(ch.state()["state"]["artist"], "Ashnikko");
        assert!(ch.state()["at"].is_string());
    }

    #[test]
    fn a_tv_state_refuses_non_objects_long_texts_and_huge_bodies() {
        let ch = TvChannel::default();
        assert!(matches!(ch.set_state(json!([1])), Err(Refused::BadData(_))));
        let long = json!({ "title": "a".repeat(300) });
        assert!(matches!(ch.set_state(long), Err(Refused::BadData(_))));
        let huge = json!({ "apps": vec!["a".repeat(190); 60] });
        assert_eq!(ch.set_state(huge), Err(Refused::TooBig));
        assert!(ch.state()["state"].is_null());
    }

    fn jpeg(len: usize) -> Bytes {
        let mut v = vec![0xFF, 0xD8, 0xFF, 0xE0];
        v.resize(len, 7);
        Bytes::from(v)
    }

    #[test]
    fn an_event_carries_the_name_of_the_phone_that_sent_it() {
        let mut q = Queue::default();
        q.push_named(
            "p1",
            Some(
                "Alex
 Phone",
            ),
            input("board.clear", Value::Null),
            at(0),
        )
        .unwrap();
        q.push("p1", input("board.clear", Value::Null), at(1))
            .unwrap();
        let got = q.after(0, at(1));
        assert_eq!(got[0].by.as_deref(), Some("Alex Phone"));
        assert_eq!(got[1].by, None);
        let json = serde_json::to_value(&got[0]).unwrap();
        assert_eq!(json["from"], "Alex Phone");
        assert!(serde_json::to_value(&got[1]).unwrap().get("from").is_none());
    }

    #[test]
    fn a_note_edit_keeps_an_id_and_a_short_text() {
        let mut q = Queue::default();
        q.push(
            "p1",
            input("wall.note.edit", json!({ "id": 3, "text": "Milk", "x": 1 })),
            at(0),
        )
        .unwrap();
        let e = q.after(0, at(0));
        assert_eq!(e[0].data, json!({ "id": 3, "text": "Milk" }));
        for bad in [
            json!({ "text": "no id" }),
            json!({ "id": "3", "text": "x" }),
            json!({ "id": 3, "text": "" }),
            json!({ "id": 3, "text": "a".repeat(81) }),
        ] {
            assert!(q.push("p1", input("wall.note.edit", bad), at(5)).is_err());
        }
    }

    #[test]
    fn a_thumbnail_is_kept_read_back_and_removed() {
        let mut t = Thumbs::default();
        t.put("album", "1.jpg", jpeg(100), at(0)).unwrap();
        t.put("app", "com.google.android.youtube.tv", jpeg(50), at(0))
            .unwrap();
        assert_eq!(
            t.get("app", "com.google.android.youtube.tv").unwrap().len(),
            50
        );
        assert!(t.get("album", "com.google.android.youtube.tv").is_none());
        assert_eq!(t.remove("app", "com.google.android.youtube.tv"), Ok(true));
        assert_eq!(t.order.len(), 1);
        assert_eq!(t.get("album", "1.jpg").unwrap().len(), 100);
        assert!(t.get("sketch", "1.jpg").is_none());
        t.put("album", "1.jpg", jpeg(120), at(0)).unwrap();
        assert_eq!(t.get("album", "1.jpg").unwrap().len(), 120);
        assert_eq!(t.order.len(), 1);
        assert_eq!(t.remove("album", "1.jpg"), Ok(true));
        assert_eq!(t.remove("album", "1.jpg"), Ok(false));
        assert!(t.get("album", "1.jpg").is_none());
    }

    #[test]
    fn a_thumbnail_refuses_bad_kinds_refs_types_and_sizes() {
        let mut t = Thumbs::default();
        let long = "a".repeat(81);
        for r in ["", ".hidden", "a/b", "a b", "..", "x?y", long.as_str()] {
            assert!(
                matches!(t.put("album", r, jpeg(10), at(0)), Err(Refused::BadData(_))),
                "{r}"
            );
        }
        assert!(matches!(
            t.put("game", "a.jpg", jpeg(10), at(0)),
            Err(Refused::BadData(_))
        ));
        let png = Bytes::from_static(b"\x89PNG\r\n\x1a\n");
        assert!(matches!(
            t.put("album", "a.png", png, at(0)),
            Err(Refused::BadData(_))
        ));
        assert_eq!(
            t.put("album", "a.jpg", jpeg(MAX_THUMB_BYTES + 1), at(0)),
            Err(Refused::TooBig)
        );
        assert!(
            t.put("album", "a.jpg", jpeg(MAX_THUMB_BYTES), at(0))
                .is_ok()
        );
    }

    #[test]
    fn thumbnails_keep_the_newest_three_hundred_and_limit_uploads_per_second() {
        let mut t = Thumbs::default();
        for i in 0..(MAX_THUMBS + 5) {
            let now = at((i / MAX_THUMB_UPLOADS_PER_SECOND) as i64);
            t.put("album", &format!("{i}.jpg"), jpeg(10), now).unwrap();
        }
        assert_eq!(t.pics.len(), MAX_THUMBS);
        assert!(t.get("album", "0.jpg").is_none());
        assert!(t.get("album", "304.jpg").is_some());
        let mut f = Thumbs::default();
        for i in 0..MAX_THUMB_UPLOADS_PER_SECOND {
            f.put("sketch", &format!("{i}.jpg"), jpeg(10), at(0))
                .unwrap();
        }
        assert_eq!(
            f.put("sketch", "x.jpg", jpeg(10), at(0)),
            Err(Refused::TooFast)
        );
        assert!(f.put("sketch", "x.jpg", jpeg(10), at(1)).is_ok());
    }

    #[test]
    fn a_preview_rate_of_three_a_second_leaves_room_for_a_save() {
        let mut q = Queue::default();
        let layout = json!({ "widgets": [] });
        for _ in 0..3 {
            q.push("p1", input("wall.layout.preview", layout.clone()), at(0))
                .unwrap();
        }
        q.push("p1", input("wall.layout.set", layout), at(0))
            .unwrap();
        q.push("p1", input("tv.settings.set", json!({ "a": 1 })), at(0))
            .unwrap();
        q.push(
            "p1",
            input("wall.note.edit", json!({ "id": 1, "text": "x" })),
            at(0),
        )
        .unwrap();
    }

    fn wall_test_path(name: &str) -> std::path::PathBuf {
        std::env::temp_dir()
            .join(format!(
                "kynthos-wall-test-{name}-{}-{}",
                std::process::id(),
                Utc::now().timestamp_nanos_opt().unwrap_or_default()
            ))
            .join("tv-wall.json")
    }

    #[test]
    fn a_saved_wall_comes_back_after_a_restart() {
        let path = wall_test_path("reload");
        let ch = TvChannel::with_wall_file(path.clone());
        assert!(ch.wall()["wall"].is_null());
        ch.set_wall(json!({ "notes": [{ "text": "Dinner at 8", "by": "Alex" }] }))
            .unwrap();
        assert!(path.exists());
        assert!(!path.with_extension("json.tmp").exists());
        let again = TvChannel::with_wall_file(path);
        assert_eq!(again.wall()["wall"]["notes"][0]["by"], "Alex");
        assert_eq!(again.wall()["at"], ch.wall()["at"]);
    }

    #[test]
    fn a_corrupt_wall_file_is_ignored() {
        let path = wall_test_path("corrupt");
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(&path, b"{ not json").unwrap();
        let ch = TvChannel::with_wall_file(path.clone());
        assert!(ch.wall()["wall"].is_null());
        ch.set_wall(json!({ "notes": [] })).unwrap();
        let again = TvChannel::with_wall_file(path);
        assert!(again.wall()["wall"]["notes"].is_array());
    }

    #[test]
    fn a_refused_snapshot_is_not_saved() {
        let path = wall_test_path("refused");
        let ch = TvChannel::with_wall_file(path.clone());
        assert!(ch.set_wall(json!([1])).is_err());
        assert!(!path.exists());
    }
}

#[cfg(test)]
mod alarm_tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn an_alarm_time_is_two_digit_hours_and_minutes() {
        assert!(alarm_time_ok(Some("06:30")));
        assert!(alarm_time_ok(Some("23:59")));
        assert!(!alarm_time_ok(Some("24:00")));
        assert!(!alarm_time_ok(Some("6:30")));
        assert!(!alarm_time_ok(Some("06:60")));
        assert!(!alarm_time_ok(None));
    }

    #[test]
    fn alarm_set_needs_a_valid_time_and_the_others_do_not() {
        assert!(alarm_event_data("alarm.set", &json!({"t": "06:30", "label": "Wake up"})).is_ok());
        assert!(alarm_event_data("alarm.set", &json!({"label": "x"})).is_err());
        assert!(alarm_event_data("alarm.dismiss", &json!({"id": 3})).is_ok());
        assert!(alarm_event_data("alarm.set", &json!("not an object")).is_err());
    }

    #[test]
    fn a_huge_alarm_message_is_refused() {
        let big = "a".repeat(MAX_ALARM_EVENT_BYTES + 10);
        assert!(alarm_event_data("alarm.preview", &json!({"label": big})).is_err());
    }
}
