//! Guest passes from the first scan to the end, through the same routes the phone uses.

use crate::auth::{DeviceAccess, DeviceRole, DeviceStore, ExtendError, NoEntry, PairedDevice};
use crate::host_pair::{self, fake::FakeHostPair};
use crate::pair_codes::Via;
use crate::pair_number::commit_hex;
use crate::pair_request::RequestError;
use crate::pair_state::{HostInfo, LanListener, PairState, is_home_peer};
use crate::{hello, routes};
use axum::{
    Router,
    body::Body,
    extract::ConnectInfo,
    http::{Method, Request, StatusCode, header},
    middleware,
    response::{Response, Sse, sse::Event},
    routing::{get, post},
};
use chrono::{DateTime, Duration, Utc};
use http_body_util::BodyExt;
use serde_json::{Value, json};
use std::net::SocketAddr;
use std::sync::{Arc, Mutex, atomic::Ordering};
use tokio::sync::Mutex as AsyncMutex;
use tower::ServiceExt;

const HOME: [u8; 4] = [192, 168, 1, 34];
const AWAY: [u8; 4] = [100, 90, 1, 2];
const NONCE: &str = "0123456789abcdef0123456789abcdef";

type Events = Arc<Mutex<Vec<(String, Value)>>>;

struct Fixture {
    pair: PairState,
    /// The listener for this PC and the away connection.
    any: Router,
    /// The home-network listener.
    lan: Router,
    events: Events,
    host: Arc<FakeHostPair>,
}

/// An answer that never ends by itself, like `/events`.
async fn endless() -> Sse<impl futures::Stream<Item = Result<Event, std::convert::Infallible>>> {
    Sse::new(futures::stream::unfold(0u8, |n| async move {
        if n > 0 {
            std::future::pending::<()>().await;
        }
        Some((Ok(Event::default().data("hello")), n + 1))
    }))
}

fn fixture() -> Fixture {
    let events: Events = Arc::default();
    let sink = events.clone();
    let host = Arc::new(FakeHostPair::default());
    let pair = PairState::new(
        Arc::new(AsyncMutex::new(DeviceStore::default())),
        HostInfo {
            version: "1".into(),
            host_name: "TEST-PC".into(),
            host_id: "0123456789abcdef".into(),
            port: 47110,
        },
        Arc::new(move |name, payload| sink.lock().unwrap().push((name.to_string(), payload))),
        host.clone(),
    );
    let protected = Router::<PairState>::new()
        .route("/library", get(|| async { "ok" }))
        .route("/pc/power", post(|| async { "ok" }))
        .route("/events", get(endless))
        .merge(host_pair::routes())
        .route_layer(middleware::from_fn_with_state(
            pair.devices.clone(),
            routes::require_token,
        ));
    let any = Router::new()
        .nest("/api/v1", hello::public_routes().merge(protected))
        .with_state(pair.clone());
    let fp = "6da8bcdb0d45a214cae0e8a88c2987ad48dec134bf04dffb9c05f1354c02b0b4".to_string();
    let lan = any.clone().layer(axum::Extension(LanListener { fp }));
    Fixture {
        pair,
        any,
        lan,
        events,
        host,
    }
}

async fn send(
    app: &Router,
    from: [u8; 4],
    method: Method,
    path: &str,
    token: Option<&str>,
    body: Value,
) -> Response {
    let mut req = Request::builder()
        .method(method)
        .uri(format!("/api/v1{path}"))
        .header(header::CONTENT_TYPE, "application/json");
    if let Some(t) = token {
        req = req.header(header::AUTHORIZATION, format!("Bearer {t}"));
    }
    let mut req = req.body(Body::from(body.to_string())).unwrap();
    req.extensions_mut()
        .insert(ConnectInfo(SocketAddr::from((from, 50_000))));
    app.clone().oneshot(req).await.unwrap()
}

async fn json_of(res: Response) -> (StatusCode, Value) {
    let status = res.status();
    let bytes = res.into_body().collect().await.unwrap().to_bytes();
    (
        status,
        serde_json::from_slice(&bytes).unwrap_or(Value::Null),
    )
}

async fn library(app: &Router, from: [u8; 4], token: &str) -> StatusCode {
    send(app, from, Method::GET, "/library", Some(token), Value::Null)
        .await
        .status()
}

fn code_body(code: &str) -> Value {
    json!({ "code": code, "deviceName": "Sam", "nonce": NONCE, "numberVersion": "2" })
}

async fn guest_code(f: &Fixture, until: DateTime<Utc>) -> String {
    f.pair.open_guest_code(Utc::now(), until).await.0
}

/// The friend scans, the owner allows (asking for full control, which must not matter).
async fn new_guest(f: &Fixture, until: DateTime<Utc>) -> (PairedDevice, String) {
    let code = guest_code(f, until).await;
    let sent = send(&f.lan, HOME, Method::POST, "/pair", None, code_body(&code)).await;
    let (status, made) = json_of(sent).await;
    assert_eq!(status, StatusCode::OK, "{made}");
    let id = made["requestId"].as_str().unwrap().to_string();
    let prompt = f.pair.waiting_requests().await.remove(0);
    assert_eq!(prompt.guest_until, Some(until.to_rfc3339()));
    let device = f
        .pair
        .decide_request_with(
            &id,
            true,
            Some(&prompt.number),
            Some(DeviceRole::Tv),
            Some(DeviceAccess::Full),
        )
        .await
        .unwrap()
        .unwrap();
    let path = format!("/pair/request/{id}?nonce={NONCE}");
    let (_, done) = json_of(send(&f.lan, HOME, Method::GET, &path, None, Value::Null).await).await;
    assert_eq!(done["guestUntil"], json!(until.to_rfc3339()));
    let endpoints = done["endpoints"].to_string();
    assert!(!endpoints.contains("tailscale") && !endpoints.contains("\"100."));
    (device, done["token"].as_str().unwrap().to_string())
}

fn in_hours(h: i64) -> DateTime<Utc> {
    Utc::now() + Duration::hours(h)
}

/// Moves the end into the past, as the clock would.
async fn run_out(f: &Fixture, id: &str) {
    f.pair.devices.lock().await.set_end_for_test(id, Utc::now());
}

#[tokio::test]
async fn a_guest_code_only_ever_makes_a_guest_that_may_only_play() {
    let f = fixture();
    let until = in_hours(3);
    let (device, token) = new_guest(&f, until).await;
    assert!(device.guest && device.is_guest());
    assert_eq!(device.expires_at, Some(until));
    assert_eq!(device.role, DeviceRole::Phone);
    assert_eq!(device.access, DeviceAccess::Player);
    assert_eq!(library(&f.lan, HOME, &token).await, StatusCode::OK);
    let off = send(
        &f.lan,
        HOME,
        Method::POST,
        "/pc/power",
        Some(&token),
        json!({}),
    )
    .await;
    assert_eq!(off.status(), StatusCode::FORBIDDEN);
    // Nobody can raise it, and one code is one guest.
    let mut store = f.pair.devices.lock().await;
    assert!(!store.set_access(&device.id, DeviceAccess::Full));
    assert!(!store.set_role(&device.id, DeviceRole::Tv));
    assert!(store.guest_session(Utc::now()).is_none());
}

#[tokio::test]
async fn a_phone_that_asks_without_the_code_during_a_guest_session_is_a_guest_too() {
    let f = fixture();
    // One is waiting already when the guest code opens, one asks afterwards; then the code is gone.
    f.pair
        .devices
        .lock()
        .await
        .new_code_via(Utc::now(), DeviceRole::Phone, Via::Lan);
    let ask = |n: u8| json!({ "deviceName": format!("Sam {n}"), "deviceKind": "phone", "commit": commit_hex(NONCE) });
    let mut ids = Vec::new();
    for n in [40, 41] {
        let from = [192, 168, 1, n];
        let sent = send(&f.lan, from, Method::POST, "/pair/request", None, ask(n)).await;
        let (status, made) = json_of(sent).await;
        assert_eq!(status, StatusCode::OK, "{made}");
        let id = made["requestId"].as_str().unwrap().to_string();
        let path = format!("/pair/request/{id}/reveal");
        let nonce = json!({ "nonce": NONCE });
        let shown = send(&f.lan, from, Method::POST, &path, None, nonce).await;
        assert_eq!(shown.status(), StatusCode::OK);
        ids.push(id);
        if n == 40 {
            guest_code(&f, in_hours(2)).await;
        }
    }
    for id in ids {
        // An ordinary code is open again by the time the owner answers.
        let mut store = f.pair.devices.lock().await;
        store.cancel_codes();
        store.new_code_via(Utc::now(), DeviceRole::Phone, Via::Lan);
        drop(store);
        let waiting = f.pair.waiting_requests().await;
        let prompt = waiting.iter().find(|p| p.request_id == id).unwrap();
        assert!(prompt.guest_until.is_some());
        let device = f
            .pair
            .decide_request_with(
                &id,
                true,
                Some(&prompt.number),
                None,
                Some(DeviceAccess::Full),
            )
            .await
            .unwrap()
            .unwrap();
        assert!(device.is_guest() && device.access == DeviceAccess::Player);
    }
}

#[tokio::test]
async fn a_guest_gets_in_only_over_the_home_network() {
    let f = fixture();
    let code = guest_code(&f, in_hours(3)).await;
    for (app, from) in [(&f.any, HOME), (&f.any, AWAY), (&f.lan, AWAY)] {
        let sent = send(app, from, Method::POST, "/pair", None, code_body(&code)).await;
        let (status, body) = json_of(sent).await;
        assert_eq!(
            (status, &body["reason"]),
            (StatusCode::FORBIDDEN, &json!("homeOnly"))
        );
    }
    let (_, token) = new_guest(&f, in_hours(3)).await;
    assert_eq!(library(&f.lan, HOME, &token).await, StatusCode::OK);
    for (app, from) in [
        (&f.any, HOME),
        (&f.any, AWAY),
        (&f.lan, AWAY),
        (&f.any, [127, 0, 0, 1]),
        (&f.lan, [127, 0, 0, 1]),
        (&f.lan, [8, 8, 8, 8]),
    ] {
        assert_eq!(library(app, from, &token).await, StatusCode::FORBIDDEN);
    }
    assert!(!is_home_peer("::1".parse().unwrap()));
    // The path that knows nothing about the listener says no as well.
    let mut store = f.pair.devices.lock().await;
    assert!(store.authenticate(&token, Utc::now()).is_none());
}

#[test]
fn the_end_is_checked_on_every_call_against_the_clock() {
    let now = Utc::now();
    let end = now + Duration::hours(2);
    let mut s = DeviceStore::default();
    let (d, token) = s.add_guest("Sam", end, None, now);
    let mut at = |t| s.authenticate_on(&token, t, None, true).map(|d| d.id);
    assert_eq!(at(now), Ok(d.id.clone()));
    assert_eq!(at(end - Duration::seconds(1)), Ok(d.id.clone()));
    // The first call after the end, also after the PC slept for hours: no sweep ran in between.
    assert_eq!(at(end), Err(NoEntry::Unknown));
    assert_eq!(at(end + Duration::hours(8)), Err(NoEntry::Unknown));
    // A clock set back by days does not bring it back to life.
    assert_eq!(at(now - Duration::days(3)), Err(NoEntry::Unknown));
    assert_eq!(s.end_guests(end - Duration::seconds(1)).len(), 0);
    assert_eq!(s.end_guests(end).len(), 1);
    assert!(s.authenticate_on(&token, now, None, true).is_err());
}

#[test]
fn one_more_hour_only_for_a_running_pass_and_never_past_a_day() {
    let now = Utc::now();
    let end = now + Duration::hours(22) + Duration::minutes(30);
    let mut s = DeviceStore::default();
    let (d, _) = s.add_guest("Sam", end, None, now);
    let (own, _) = s.add_device("Mine", DeviceRole::Phone, "lan", None, now);
    assert_eq!(s.extend_guest(&d.id, now), Ok(end + Duration::hours(1)));
    assert_eq!(s.extend_guest(&d.id, now), Err(ExtendError::TooLong));
    let over = end + Duration::hours(1);
    assert_eq!(s.extend_guest(&d.id, over), Err(ExtendError::Over));
    // An ordinary device never becomes a guest this way.
    assert_eq!(s.extend_guest(&own.id, now), Err(ExtendError::Over));
    assert!(!s.device(&own.id).unwrap().is_guest());
}

#[test]
fn a_guest_survives_a_restart_with_its_end() {
    let dir = std::env::temp_dir().join(format!("kynthos-guest-{}", std::process::id()));
    let path = dir.join("devices.json");
    std::fs::create_dir_all(&dir).unwrap();
    let now = Utc::now();
    let end = now + Duration::hours(2);
    let mut s = DeviceStore::load(path.clone());
    let (d, token) = s.add_guest("Sam", end, None, now);
    drop(s);
    let mut s = DeviceStore::load(path.clone());
    assert_eq!(s.device(&d.id).unwrap().expires_at, Some(end));
    assert!(s.authenticate_on(&token, now, None, true).is_ok());
    // Its end is lost: over, not free.
    let text = std::fs::read_to_string(&path).unwrap();
    std::fs::write(&path, text.replace("\"expires_at\"", "\"expires_was\"")).unwrap();
    let mut s = DeviceStore::load(path);
    assert!(s.authenticate_on(&token, now, None, true).is_err());
    let _ = std::fs::remove_dir_all(dir);
}

async fn host_pair_call(f: &Fixture, token: &str, body: Value) -> (StatusCode, Value) {
    json_of(send(&f.lan, HOME, Method::POST, "/host/pair", Some(token), body).await).await
}

#[tokio::test]
async fn a_guest_pairs_one_client_with_the_host_and_no_other_device() {
    let f = fixture();
    let (device, token) = new_guest(&f, in_hours(3)).await;
    let pin = json!({ "deviceName": "Other", "method": "pin", "pin": "1234" });
    assert_eq!(
        host_pair_call(&f, &token, pin).await.0,
        StatusCode::FORBIDDEN
    );
    assert!(f.host.calls.lock().unwrap().is_empty());
    let otp = json!({ "deviceName": "Sam", "method": "otp" });
    assert_eq!(
        host_pair_call(&f, &token, otp.clone()).await.0,
        StatusCode::OK
    );
    let name = f.pair.devices.lock().await.device(&device.id).unwrap();
    let name = name.host_client_name.unwrap();
    assert_eq!(name, format!("Sam (guest {})", &device.id[..6]));
    // A second code first removes the client of the first one.
    assert_eq!(
        host_pair_call(&f, &token, otp.clone()).await.0,
        StatusCode::OK
    );
    let calls = f.host.calls.lock().unwrap().clone();
    assert!(calls.contains(&format!("unpair:{name}")), "{calls:?}");
    // No code that would outlive the pass.
    let soon = Utc::now() + Duration::seconds(60);
    f.pair
        .devices
        .lock()
        .await
        .set_end_for_test(&device.id, soon);
    let (status, body) = host_pair_call(&f, &token, otp).await;
    assert_eq!(
        (status, &body["reason"]),
        (StatusCode::FORBIDDEN, &json!("passEnding"))
    );
}

#[tokio::test]
async fn at_the_end_the_host_client_goes_and_a_silent_host_is_asked_again() {
    let f = fixture();
    let (device, token) = new_guest(&f, in_hours(3)).await;
    let otp = json!({ "deviceName": "Sam", "method": "otp" });
    host_pair_call(&f, &token, otp).await;
    let end = format!("end:Sam (guest {})", &device.id[..6]);
    let ends = || {
        let calls = f.host.calls.lock().unwrap();
        calls.iter().filter(|c| **c == end).count()
    };
    f.pair.sweep_orphans().await;
    assert_eq!(ends(), 0, "still running");

    run_out(&f, &device.id).await;
    assert_eq!(
        library(&f.lan, HOME, &token).await,
        StatusCode::UNAUTHORIZED
    );
    f.host.down.store(true, Ordering::SeqCst);
    f.pair.sweep_orphans().await;
    f.pair.sweep_orphans().await;
    assert_eq!(ends(), 2, "tried again while the host is silent");
    assert!(f.pair.devices.lock().await.devices().is_empty());
    let told = f.events.lock().unwrap();
    let told: Vec<_> = told
        .iter()
        .filter(|e| e.0 == "remote::guestEnded")
        .collect();
    assert_eq!(told.len(), 1);
    assert_eq!(told[0].1["name"], "Sam");

    // Once the host answered after the last code ran out, it is done.
    f.host.down.store(false, Ordering::SeqCst);
    let mut store = f.pair.devices.lock().await;
    let name = end.trim_start_matches("end:");
    let later = Utc::now() + Duration::minutes(5);
    store.has_left(name, Utc::now());
    assert_eq!(store.due_to_leave(later), [name]);
    store.has_left(name, later);
    assert!(store.due_to_leave(later).is_empty());
}

#[tokio::test]
async fn end_now_works_at_once_and_keeps_trying_when_the_host_is_silent() {
    let f = fixture();
    let (device, token) = new_guest(&f, in_hours(3)).await;
    let otp = json!({ "deviceName": "Sam", "method": "otp" });
    host_pair_call(&f, &token, otp).await;
    f.host.down.store(true, Ordering::SeqCst);
    assert!(f.pair.revoke_device(&device.id).await);
    assert_eq!(
        library(&f.lan, HOME, &token).await,
        StatusCode::UNAUTHORIZED
    );
    f.pair.sweep_orphans().await;
    let calls = f.host.calls.lock().unwrap().clone();
    assert_eq!(calls.iter().filter(|c| c.starts_with("end:")).count(), 2);
}

#[tokio::test]
async fn an_open_event_stream_is_cut_when_the_pass_ends() {
    let f = fixture();
    let (device, token) = new_guest(&f, in_hours(3)).await;
    let open = send(
        &f.lan,
        HOME,
        Method::GET,
        "/events",
        Some(&token),
        Value::Null,
    )
    .await;
    assert_eq!(open.status(), StatusCode::OK);
    let mut body = open.into_body();
    assert!(body.frame().await.is_some());
    let wait = std::time::Duration::from_millis(150);
    assert!(
        tokio::time::timeout(wait, body.frame()).await.is_err(),
        "stays open while the pass runs"
    );
    run_out(&f, &device.id).await;
    let cut = tokio::time::timeout(std::time::Duration::from_secs(5), body.frame()).await;
    assert!(cut.expect("the stream must end").is_none());
}

#[tokio::test]
async fn a_request_answered_after_the_end_gives_nothing() {
    let f = fixture();
    let code = guest_code(&f, Utc::now() + Duration::milliseconds(300)).await;
    let sent = send(&f.lan, HOME, Method::POST, "/pair", None, code_body(&code)).await;
    let (_, made) = json_of(sent).await;
    let id = made["requestId"].as_str().unwrap();
    let number = f.pair.waiting_requests().await[0].number.clone();
    tokio::time::sleep(std::time::Duration::from_millis(400)).await;
    let answer = f
        .pair
        .decide_request_with(id, true, Some(&number), None, None)
        .await;
    assert!(matches!(answer, Err(RequestError::SessionClosed)));
    assert!(f.pair.devices.lock().await.devices().is_empty());
}
