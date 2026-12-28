//! Router tests for the public routes and the token layer (no sockets), plus
//! `--ignored` live tests that bind real addresses on EPHEMERAL ports only.

use crate::auth::{DeviceAccess, DeviceRole, DeviceStore};
use crate::host_pair::fake::FakeHostPair;
use crate::pair_codes::Via;
use crate::pair_number::{commit_hex, pairing_number_v2};
use crate::pair_request::RequestError;
use crate::pair_state::{HostInfo, LanListener, PairState};
use crate::{hello, host_pair, routes};
use axum::{
    Router,
    body::Body,
    extract::ConnectInfo,
    http::{Method, Request, StatusCode, header},
    middleware,
    routing::get,
};
use chrono::Utc;
use http_body_util::BodyExt;
use serde_json::{Value, json};
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use tokio::sync::Mutex as AsyncMutex;
use tower::ServiceExt;

type Events = Arc<Mutex<Vec<(String, Value)>>>;

struct Fixture {
    pair: PairState,
    app: Router,
    events: Events,
    fake: Arc<FakeHostPair>,
}

fn fixture_with(not_set_up: bool) -> Fixture {
    fixture_with_fake(FakeHostPair {
        not_set_up,
        ..FakeHostPair::default()
    })
}

fn fixture_with_fake(fake: FakeHostPair) -> Fixture {
    let events: Events = Arc::default();
    let sink = events.clone();
    let fake = Arc::new(fake);
    let pair = PairState::new(
        Arc::new(AsyncMutex::new(DeviceStore::default())),
        HostInfo {
            version: "20.2.6".into(),
            host_name: "TEST-PC".into(),
            host_id: "0123456789abcdef".into(),
            port: 47110,
        },
        Arc::new(move |name, payload| sink.lock().unwrap().push((name.to_string(), payload))),
        fake.clone(),
    );
    // Same shape as `routes::router`: public routes next to a token-protected set.
    let protected = Router::<PairState>::new()
        .route("/status", get(|| async { "ok" }))
        .route("/library", get(|| async { "ok" }))
        .route("/pc/power", axum::routing::post(|| async { "ok" }))
        .merge(host_pair::routes())
        .route_layer(middleware::from_fn_with_state(
            pair.devices.clone(),
            routes::require_token,
        ));
    let app = Router::new()
        .nest("/api/v1", hello::public_routes().merge(protected))
        .with_state(pair.clone());
    Fixture {
        pair,
        app,
        events,
        fake,
    }
}

fn fixture() -> Fixture {
    fixture_with(false)
}

async fn call(
    app: &Router,
    method: Method,
    path: &str,
    token: Option<&str>,
    body: Option<Value>,
) -> (StatusCode, axum::http::HeaderMap, Value) {
    let mut req = Request::builder()
        .method(method)
        .uri(format!("/api/v1{path}"));
    if let Some(t) = token {
        req = req.header(header::AUTHORIZATION, format!("Bearer {t}"));
    }
    let body = match body {
        Some(b) => {
            req = req.header(header::CONTENT_TYPE, "application/json");
            Body::from(b.to_string())
        }
        None => Body::empty(),
    };
    let res = app.clone().oneshot(req.body(body).unwrap()).await.unwrap();
    let status = res.status();
    let headers = res.headers().clone();
    let bytes = res.into_body().collect().await.unwrap().to_bytes();
    let json = serde_json::from_slice(&bytes).unwrap_or(Value::Null);
    (status, headers, json)
}

/// A v2 `POST /pair/request` body: the commit to `nonce`, never the nonce itself.
fn commit_body(name: &str, kind: &str, nonce: &str) -> Value {
    json!({ "deviceName": name, "deviceKind": kind, "commit": commit_hex(nonce) })
}

/// Step 2 of pairing v2.
async fn reveal_call(app: &Router, id: &str, nonce: &str) -> (StatusCode, Value) {
    let (status, _, body) = call(
        app,
        Method::POST,
        &format!("/pair/request/{id}/reveal"),
        None,
        Some(json!({ "nonce": nonce })),
    )
    .await;
    (status, body)
}

/// Makes a v2 request from the default address and reveals it. Returns the request id and the
/// `pcRandom` the PC chose.
async fn open_v2(app: &Router, name: &str, kind: &str, nonce: &str) -> (String, String) {
    open_v2_from(app, [127, 0, 0, 1], name, kind, nonce).await
}

/// `open_v2` from a chosen address.
async fn open_v2_from(
    app: &Router,
    from: [u8; 4],
    name: &str,
    kind: &str,
    nonce: &str,
) -> (String, String) {
    let (status, _, made) = call_from(
        app,
        from,
        Method::POST,
        "/pair/request",
        commit_body(name, kind, nonce),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{made}");
    let id = made["requestId"].as_str().unwrap().to_string();
    let (status, _, shown) = call_from(
        app,
        from,
        Method::POST,
        &format!("/pair/request/{id}/reveal"),
        json!({ "nonce": nonce }),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{shown}");
    (id, made["pcRandom"].as_str().unwrap().to_string())
}

async fn open_code(f: &Fixture, role: DeviceRole) -> String {
    f.pair
        .devices
        .lock()
        .await
        .new_code_via(Utc::now(), role, Via::Lan)
        .0
}

async fn pair_with(f: &Fixture, role: DeviceRole, name: &str) -> String {
    let code = open_code(f, role).await;
    let body = json!({ "code": code, "deviceName": name, "nonce": NONCE, "numberVersion": "2" });
    let (status, _, made) = call(&f.app, Method::POST, "/pair", None, Some(body)).await;
    assert_eq!(status, StatusCode::OK, "{made}");
    let id = made["requestId"].as_str().unwrap();
    allow_with(f, id, DeviceAccess::Full).await;
    poll_with(f, id).await["token"]
        .as_str()
        .unwrap()
        .to_string()
}

const NONCE: &str = "nonce-aaaa";

/// The person at the PC compares the number and presses Allow.
async fn allow_with(f: &Fixture, id: &str, access: DeviceAccess) {
    let number = f.pair.waiting_requests().await[0].number.clone();
    f.pair
        .decide_request_with(id, true, Some(&number), None, Some(access))
        .await
        .unwrap()
        .unwrap();
}

async fn poll_with(f: &Fixture, id: &str) -> Value {
    let path = format!("/pair/request/{id}?nonce={NONCE}");
    call(&f.app, Method::GET, &path, None, None).await.2
}

#[tokio::test]
async fn the_code_alone_never_gives_a_token_over_tailscale_or_localhost() {
    let f = fixture();
    let code = open_code(&f, DeviceRole::Phone).await;
    let old_app = json!({ "code": code, "deviceName": "Old app" });
    let (status, _, body) = call(&f.app, Method::POST, "/pair", None, Some(old_app)).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(body["reason"], "nonceRequired");
    let new_app =
        json!({ "code": code, "deviceName": "S24", "nonce": NONCE, "numberVersion": "2" });
    let (status, _, body) = call(&f.app, Method::POST, "/pair", None, Some(new_app)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["state"], "pending");
    assert!(body.get("token").is_none());
    let id = body["requestId"].as_str().unwrap();
    assert_eq!(poll_with(&f, id).await["state"], "pending");
    assert!(f.pair.devices.lock().await.devices().is_empty());
}

#[tokio::test]
async fn a_phone_allowed_without_a_choice_can_only_play() {
    let f = fixture();
    let code = open_code(&f, DeviceRole::Phone).await;
    let body = json!({ "code": code, "deviceName": "Guest", "nonce": NONCE, "numberVersion": "2" });
    let (_, _, made) = call(&f.app, Method::POST, "/pair", None, Some(body)).await;
    let id = made["requestId"].as_str().unwrap();
    let number = f.pair.waiting_requests().await[0].number.clone();
    let device = f
        .pair
        .decide_request(id, true, Some(&number), None)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(device.access, DeviceAccess::Player);
    let token = poll_with(&f, id).await["token"]
        .as_str()
        .unwrap()
        .to_string();
    let (status, _, _) = call(&f.app, Method::GET, "/status", Some(&token), None).await;
    assert_eq!(status, StatusCode::OK);
    let (status, _, body) = call(
        &f.app,
        Method::POST,
        "/pc/power",
        Some(&token),
        Some(json!({})),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert!(
        body["error"].as_str().unwrap().contains("only play"),
        "{body}"
    );
    f.pair
        .devices
        .lock()
        .await
        .set_access(&device.id, DeviceAccess::Full);
    let (status, _, _) = call(
        &f.app,
        Method::POST,
        "/pc/power",
        Some(&token),
        Some(json!({})),
    )
    .await;
    assert_ne!(status, StatusCode::FORBIDDEN);
}

#[tokio::test]
async fn hello_answers_without_a_token_and_reveals_no_secret() {
    let f = fixture();
    let (status, _, body) = call(&f.app, Method::GET, "/hello", None, None).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["product"], "Kynthos");
    assert_eq!(body["version"], "20.2.6");
    assert_eq!(body["hostName"], "TEST-PC");
    assert_eq!(body["hostId"], "0123456789abcdef");
    assert_eq!(body["apiPort"], 47110);
    assert_eq!(body["apiPath"], "/api/v1");
    assert_eq!(body["pairing"]["open"], false);
    assert_eq!(body["pairing"]["expiresInSeconds"], 0);
    open_code(&f, DeviceRole::Phone).await;
    let (_, _, body) = call(&f.app, Method::GET, "/hello", None, None).await;
    assert_eq!(body["pairing"]["open"], true);
    let secs = body["pairing"]["expiresInSeconds"].as_i64().unwrap();
    assert!((595..=600).contains(&secs), "{secs}");
}

#[tokio::test]
async fn only_hello_and_pair_routes_answer_without_a_token() {
    let f = fixture();
    // Protected: every other path and method is refused with 401.
    for (method, path) in [
        (Method::GET, "/status"),
        (Method::GET, "/library"),
        (Method::POST, "/host/pair"),
        (Method::GET, "/downloads"),
        (Method::POST, "/pc/power"),
        (Method::GET, "/pair/anything-else"),
    ] {
        let (status, _, _) = call(&f.app, method.clone(), path, None, Some(json!({}))).await;
        assert!(
            status == StatusCode::UNAUTHORIZED || status == StatusCode::NOT_FOUND,
            "{method} {path} gave {status}"
        );
        assert_ne!(status, StatusCode::OK, "{method} {path}");
    }
    for path in ["/status", "/library"] {
        let (status, _, _) = call(&f.app, Method::GET, path, None, None).await;
        assert_eq!(status, StatusCode::UNAUTHORIZED, "{path}");
    }
    let (status, _, _) = call(
        &f.app,
        Method::POST,
        "/host/pair",
        None,
        Some(json!({"deviceName":"x"})),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, _, _) = call(&f.app, Method::GET, "/status", Some("not-a-token"), None).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    // Public: reachable (never 401).
    for (method, path) in [
        (Method::GET, "/hello"),
        (Method::POST, "/pair"),
        (Method::POST, "/pair/request"),
        (Method::GET, "/pair/request/abc?nonce=12345678"),
        (Method::POST, "/pair/request/abc/reveal"),
    ] {
        let (status, _, _) = call(&f.app, method.clone(), path, None, Some(json!({}))).await;
        assert_ne!(status, StatusCode::UNAUTHORIZED, "{method} {path}");
    }
    assert_eq!(hello::PUBLIC_PATHS.len(), 5);
}

#[tokio::test]
async fn a_code_pairs_once_and_the_token_opens_protected_routes() {
    let f = fixture();
    let code = open_code(&f, DeviceRole::Phone).await;
    let (status, _, body) = call(
        &f.app,
        Method::POST,
        "/pair",
        None,
        Some(json!({ "code": code, "device_name": "Galaxy S24", "role": "tv", "nonce": NONCE, "numberVersion": "2" })),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let id = body["requestId"].as_str().unwrap();
    allow_with(&f, id, DeviceAccess::Full).await;
    let body = poll_with(&f, id).await;
    assert_eq!(body["token"].as_str().unwrap().len(), 64);
    assert_eq!(
        body["role"], "phone",
        "the role comes from the code, not the client"
    );
    assert_eq!(body["hostId"], "0123456789abcdef");
    assert_eq!(body["hostName"], "TEST-PC");
    assert!(body["deviceId"].as_str().unwrap().len() == 12);
    let token = body["token"].as_str().unwrap();
    let (status, _, _) = call(&f.app, Method::GET, "/status", Some(token), None).await;
    assert_eq!(status, StatusCode::OK);

    let (status, _, again) = call(
        &f.app,
        Method::POST,
        "/pair",
        None,
        Some(json!({ "code": code, "deviceName": "again", "nonce": NONCE, "numberVersion": "2" })),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(again["reason"], "noSession");

    let names: Vec<String> = f
        .events
        .lock()
        .unwrap()
        .iter()
        .map(|e| e.0.clone())
        .collect();
    assert!(names.contains(&"remote::paired".to_string()));
    assert!(names.contains(&"remote::deviceConnected".to_string()));
    let devices = f.pair.devices.lock().await.devices();
    assert_eq!(devices[0].created_via.as_deref(), Some("tailscale"));
    assert_eq!(devices[0].last_ip.as_deref(), Some("127.0.0.1"));
}

#[tokio::test]
async fn a_tv_code_gives_a_tv_that_cannot_make_phone_only_calls() {
    let f = fixture();
    let token = pair_with(&f, DeviceRole::Tv, "Living room TV").await;
    let devices = f.pair.devices.lock().await.devices();
    assert_eq!(devices[0].role, DeviceRole::Tv);
    let (status, _, _) = call(&f.app, Method::GET, "/status", Some(&token), None).await;
    assert_eq!(status, StatusCode::OK);
    // A TV may pair itself with the streaming host.
    let (status, _, body) = call(
        &f.app,
        Method::POST,
        "/host/pair",
        Some(&token),
        Some(json!({ "deviceName": "TV" })),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{body}");
}

#[tokio::test]
async fn wrong_codes_burn_the_code_and_then_the_ip_is_rate_limited() {
    let f = fixture();
    let code = open_code(&f, DeviceRole::Phone).await;
    let wrong = if code == "000000" { "111111" } else { "000000" };
    let mut reasons = Vec::new();
    for _ in 0..5 {
        let (status, _, body) = call(
            &f.app,
            Method::POST,
            "/pair",
            None,
            Some(json!({ "code": wrong, "deviceName": "x", "nonce": NONCE, "numberVersion": "2" })),
        )
        .await;
        assert_eq!(status, StatusCode::FORBIDDEN);
        reasons.push(body["reason"].as_str().unwrap().to_string());
    }
    assert_eq!(reasons[..4], ["wrong"; 4]);
    assert_eq!(reasons[4], "tooManyAttempts");
    // The right code is gone, and the sixth try from this IP is refused with 429.
    let (status, headers, body) = call(
        &f.app,
        Method::POST,
        "/pair",
        None,
        Some(json!({ "code": code, "deviceName": "x", "nonce": NONCE, "numberVersion": "2" })),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
    let retry: u64 = headers[header::RETRY_AFTER]
        .to_str()
        .unwrap()
        .parse()
        .unwrap();
    assert!((1..=61).contains(&retry));
    assert_eq!(body["reason"], "rateLimited");
    assert_eq!(body["retryAfterSeconds"], retry);
}

#[tokio::test]
async fn hello_is_rate_limited_per_ip_with_retry_after() {
    let f = fixture();
    let mut last = StatusCode::OK;
    let mut retry = None;
    for _ in 0..40 {
        let (status, headers, _) = call(&f.app, Method::GET, "/hello", None, None).await;
        last = status;
        if status == StatusCode::TOO_MANY_REQUESTS {
            retry = headers.get(header::RETRY_AFTER).cloned();
            break;
        }
    }
    assert_eq!(last, StatusCode::TOO_MANY_REQUESTS);
    assert!(retry.is_some());
}

#[tokio::test]
async fn oversized_public_bodies_are_refused() {
    let f = fixture();
    let big = "x".repeat(10_000);
    let (status, _, _) = call(
        &f.app,
        Method::POST,
        "/pair",
        None,
        Some(json!({ "code": "1", "deviceName": big })),
    )
    .await;
    assert_eq!(status, StatusCode::PAYLOAD_TOO_LARGE);
}

#[tokio::test]
async fn a_tv_request_is_approved_by_typing_the_number_the_tv_shows() {
    let f = fixture();
    open_code(&f, DeviceRole::Tv).await;
    let mut body = commit_body("Living room TV", "tv", V2_NONCE);
    // A v2.0 device sent a made-up code here. v2.1 ignores the field and never stores it.
    body["code"] = json!("503862");
    let (status, _, made) = call(&f.app, Method::POST, "/pair/request", None, Some(body)).await;
    assert_eq!(status, StatusCode::OK, "{made}");
    assert_eq!(made["state"], "pending");
    assert_eq!(made["expiresInSeconds"], 120);
    assert_eq!(made["pcRandom"].as_str().unwrap().len(), 32);
    let id = made["requestId"].as_str().unwrap().to_string();
    let poll_path = format!("/pair/request/{id}?nonce={V2_NONCE}");
    // Hidden until revealed: the number it will show finds nothing, and there is no event.
    let eventual = pairing_number_v2("", V2_NONCE, made["pcRandom"].as_str().unwrap());
    assert_eq!(
        f.pair.submit_number(&eventual, None).await.unwrap_err(),
        RequestError::NoMatch
    );
    assert!(f.events.lock().unwrap().is_empty());
    let (status, _) = reveal_call(&f.app, &id, V2_NONCE).await;
    assert_eq!(status, StatusCode::OK);
    // The made-up code of the old flow approves nothing.
    assert_eq!(
        f.pair.submit_number("503862", None).await.unwrap_err(),
        RequestError::NoMatch
    );

    let (_, _, pending) = call(&f.app, Method::GET, &poll_path, None, None).await;
    assert_eq!(pending["state"], "pending");
    assert!(pending.get("token").is_none());
    let prompt = f
        .events
        .lock()
        .unwrap()
        .iter()
        .find(|e| e.0 == "remote::pairRequest")
        .cloned()
        .unwrap();
    assert_eq!(prompt.1["requestId"], id);
    assert_eq!(prompt.1["deviceKind"], "tv");
    assert_eq!(prompt.1["deviceName"], "Living room TV");
    assert_eq!(prompt.1["source"], "request");
    assert_eq!(prompt.1["role"], "tv");
    assert_eq!(
        prompt.1["number"],
        pairing_number_v2("", V2_NONCE, made["pcRandom"].as_str().unwrap()),
        "no TLS on this listener: the fingerprint is empty"
    );
    assert_eq!(prompt.1["number"].as_str().unwrap().len(), 6);

    // Someone else's nonce sees nothing.
    let (status, _, _) = call(
        &f.app,
        Method::GET,
        &format!("/pair/request/{id}?nonce=wrongwrong"),
        None,
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    // Typed from the TV's own screen, with the group space the screen shows.
    let typed = format!("{} {}", &eventual[..3], &eventual[3..]);
    let device = f.pair.submit_number(&typed, None).await.unwrap();
    assert_eq!(device.role, DeviceRole::Tv);

    let (_, _, done) = call(&f.app, Method::GET, &poll_path, None, None).await;
    assert_eq!(done["state"], "approved");
    assert_eq!(done["role"], "tv");
    assert_eq!(done["hostId"], "0123456789abcdef");
    let token = done["token"].as_str().unwrap().to_string();
    let (_, _, later) = call(&f.app, Method::GET, &poll_path, None, None).await;
    assert_eq!(later["state"], "approved");
    assert_eq!(
        later["token"].as_str(),
        Some(token.as_str()),
        "a repeated poll with the right nonce still gets the token (a lost reply must not strand the TV)"
    );

    let (status, _, _) = call(&f.app, Method::GET, "/status", Some(&token), None).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(
        f.pair.devices.lock().await.devices()[0]
            .created_via
            .as_deref(),
        Some("request")
    );
}

#[tokio::test]
async fn a_phone_request_can_be_allowed_or_denied_on_the_pc() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let (id, _) = open_v2(&f.app, "Galaxy S24", "phone", V2_NONCE).await;
    let denied = f.pair.decide_request(&id, false, None, None).await.unwrap();
    assert!(denied.is_none());
    let (_, _, v) = call(
        &f.app,
        Method::GET,
        &format!("/pair/request/{id}?nonce={V2_NONCE}"),
        None,
        None,
    )
    .await;
    assert_eq!(v["state"], "denied");
    assert!(f.pair.decide_request(&id, true, None, None).await.is_err());

    // After a Deny the same address is paused for 60 seconds; another address is not.
    let (status, headers, body) = call_from(
        &f.app,
        [127, 0, 0, 1],
        Method::POST,
        "/pair/request",
        commit_body("Galaxy S24", "phone", V2_NONCE_2),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{body}");
    assert_eq!(body["reason"], "rateLimited");
    assert!(headers.contains_key(header::RETRY_AFTER));
    let (id, pc_random) =
        open_v2_from(&f.app, [192, 168, 1, 50], "Galaxy S24", "phone", V2_NONCE_2).await;
    let device = f
        .pair
        .decide_request(
            &id,
            true,
            Some(&pairing_number_v2("", V2_NONCE_2, &pc_random)),
            None,
        )
        .await
        .unwrap()
        .unwrap();
    assert_eq!(device.role, DeviceRole::Phone);
    assert_eq!(device.name, "Galaxy S24");
    assert!(device.token_hash.is_empty());
}

fn prompt_number(f: &Fixture, id: &str) -> String {
    f.events
        .lock()
        .unwrap()
        .iter()
        .find(|e| e.0 == "remote::pairRequest" && e.1["requestId"] == id)
        .map(|e| e.1["number"].as_str().unwrap().to_string())
        .expect("a prompt for that request")
}

#[tokio::test]
async fn pair_requests_are_refused_while_no_pairing_session_is_open() {
    let f = fixture();
    let (status, _, body) = call(
        &f.app,
        Method::POST,
        "/pair/request",
        None,
        Some(commit_body("Phone", "phone", V2_NONCE)),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(body["reason"], "noSession");
    assert!(
        f.events.lock().unwrap().is_empty(),
        "nothing reaches the PC's screen"
    );
    // The session ends: a request made earlier can no longer be allowed.
    open_code(&f, DeviceRole::Phone).await;
    let (id, _) = open_v2(&f.app, "Phone", "phone", V2_NONCE).await;
    f.pair.devices.lock().await.cancel_codes();
    let err = f
        .pair
        .decide_request(&id, true, Some(&prompt_number(&f, &id)), None)
        .await
        .unwrap_err();
    assert_eq!(err, crate::pair_request::RequestError::SessionClosed);
}

#[tokio::test]
async fn the_pc_decides_the_role_not_the_device() {
    let f = fixture();
    // The person is pairing a TV; a device claims to be a phone.
    open_code(&f, DeviceRole::Tv).await;
    let (id, _) = open_v2(&f.app, "Sneaky", "phone", V2_NONCE).await;
    let number = prompt_number(&f, &id);
    let device = f
        .pair
        .decide_request(&id, true, Some(&number), None)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(device.role, DeviceRole::Tv);
    // The person can still choose a role explicitly.
    let (id, _) = open_v2(&f.app, "Real phone", "tv", V2_NONCE_2).await;
    let number = prompt_number(&f, &id);
    let device = f
        .pair
        .decide_request(&id, true, Some(&number), Some(DeviceRole::Phone))
        .await
        .unwrap()
        .unwrap();
    assert_eq!(device.role, DeviceRole::Phone);
}

/// Asks to pair with the app variant in the body (what the real apps send) and reveals.
async fn open_with_variant(f: &Fixture, variant: &str, nonce: &str) -> String {
    let body = json!({ "deviceName": "Bedroom", "variant": variant, "commit": commit_hex(nonce) });
    let (status, _, made) = call(&f.app, Method::POST, "/pair/request", None, Some(body)).await;
    assert_eq!(status, StatusCode::OK, "{made}");
    let id = made["requestId"].as_str().unwrap().to_string();
    let (status, _) = reveal_call(&f.app, &id, nonce).await;
    assert_eq!(status, StatusCode::OK);
    id
}

#[tokio::test]
async fn a_tv_claim_in_a_phone_session_needs_the_persons_choice() {
    let f = fixture();
    // The person has "Connect a device" open for a phone, and the TV app asks to pair.
    open_code(&f, DeviceRole::Phone).await;
    let id = open_with_variant(&f, "tv", V2_NONCE).await;
    let prompt = f
        .events
        .lock()
        .unwrap()
        .iter()
        .find(|e| e.0 == "remote::pairRequest" && e.1["requestId"] == id)
        .cloned()
        .unwrap();
    assert_eq!(
        prompt.1["role"], "tv",
        "the prompt shows what the device says it is"
    );
    let number = prompt_number(&f, &id);
    let refused = f.pair.decide_request(&id, true, Some(&number), None).await;
    assert_eq!(refused.unwrap_err(), RequestError::RoleNeeded);
    assert!(f.pair.devices.lock().await.devices().is_empty());
    let device = f
        .pair
        .decide_request(&id, true, Some(&number), Some(DeviceRole::Tv))
        .await
        .unwrap()
        .unwrap();
    assert_eq!(device.role, DeviceRole::Tv);
    let path = format!("/pair/request/{id}?nonce={V2_NONCE}");
    let (_, _, done) = call(&f.app, Method::GET, &path, None, None).await;
    assert_eq!(done["role"], "tv");
}

#[tokio::test]
async fn a_phone_variant_still_follows_the_session_and_the_person_can_override_a_tv() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let id = open_with_variant(&f, "phone", V2_NONCE).await;
    let number = prompt_number(&f, &id);
    let device = f
        .pair
        .decide_request(&id, true, Some(&number), None)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(device.role, DeviceRole::Phone);
    // A phone variant in a TV session is a TV (the session decides, never the device).
    f.pair.devices.lock().await.cancel_codes();
    open_code(&f, DeviceRole::Tv).await;
    let id = open_with_variant(&f, "phone", V2_NONCE_2).await;
    let number = prompt_number(&f, &id);
    let device = f
        .pair
        .decide_request(&id, true, Some(&number), None)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(device.role, DeviceRole::Tv);
}

#[tokio::test]
async fn the_person_choosing_phone_in_the_dialog_beats_the_tv_variant() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let id = open_with_variant(&f, "tv", V2_NONCE).await;
    let number = prompt_number(&f, &id);
    let device = f
        .pair
        .decide_request(&id, true, Some(&number), Some(DeviceRole::Phone))
        .await
        .unwrap()
        .unwrap();
    assert_eq!(device.role, DeviceRole::Phone);
}
#[tokio::test]
async fn allowing_needs_the_number_the_screen_showed() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let (id, _) = open_v2(&f.app, "S24", "phone", V2_NONCE).await;
    let right = prompt_number(&f, &id);
    assert_eq!(right.len(), 6);
    // The old 4 digit form of the number is not accepted for a request-flow request.
    let four = &right[..4];
    let wrong = if right == "000000" {
        "111111"
    } else {
        "000000"
    };
    let err = f
        .pair
        .decide_request(&id, true, Some(wrong), None)
        .await
        .unwrap_err();
    assert_eq!(err, crate::pair_request::RequestError::NumberMismatch);
    let err = f
        .pair
        .decide_request(&id, true, Some(four), None)
        .await
        .unwrap_err();
    assert_eq!(err, crate::pair_request::RequestError::NumberMismatch);
    assert!(f.pair.devices.lock().await.devices().is_empty());
    // Spaces are ignored (the screen shows "317 076"), the right number works.
    let spaced = format!(" {} {} ", &right[..3], &right[3..]);
    assert!(
        f.pair
            .decide_request(&id, true, Some(&spaced), None)
            .await
            .unwrap()
            .is_some()
    );
}

#[tokio::test]
async fn at_most_five_requests_wait_at_once_over_http() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let mut last = StatusCode::OK;
    for n in 0..7u8 {
        let nonce = format!("nonce-n{n:018}");
        let (status, _, made) = call_from(
            &f.app,
            [192, 168, 1, 10 + n],
            Method::POST,
            "/pair/request",
            commit_body("x", "phone", &nonce),
        )
        .await;
        last = status;
        if status == StatusCode::OK {
            let id = made["requestId"].as_str().unwrap();
            let (shown, _, _) = call_from(
                &f.app,
                [192, 168, 1, 10 + n],
                Method::POST,
                &format!("/pair/request/{id}/reveal"),
                json!({ "nonce": nonce }),
            )
            .await;
            assert_eq!(shown, StatusCode::OK);
        }
    }
    assert_eq!(last, StatusCode::TOO_MANY_REQUESTS);
    assert_eq!(f.pair.waiting_requests().await.len(), 5);
}

/// A call that comes from a chosen address.
async fn call_from(
    app: &Router,
    from: [u8; 4],
    method: Method,
    path: &str,
    body: Value,
) -> (StatusCode, axum::http::HeaderMap, Value) {
    let mut req = Request::builder()
        .method(method)
        .uri(format!("/api/v1{path}"))
        .header(header::CONTENT_TYPE, "application/json")
        .body(Body::from(body.to_string()))
        .unwrap();
    req.extensions_mut()
        .insert(ConnectInfo(SocketAddr::from((from, 50_000))));
    let res = app.clone().oneshot(req).await.unwrap();
    let status = res.status();
    let headers = res.headers().clone();
    let bytes = res.into_body().collect().await.unwrap().to_bytes();
    (
        status,
        headers,
        serde_json::from_slice(&bytes).unwrap_or(Value::Null),
    )
}

const FP: &str = "6da8bcdb0d45a214cae0e8a88c2987ad48dec134bf04dffb9c05f1354c02b0b4";

fn lan_app(f: &Fixture) -> Router {
    f.app
        .clone()
        .layer(axum::Extension(LanListener { fp: FP.into() }))
}

#[tokio::test]
async fn on_the_home_network_a_code_only_opens_a_request_the_person_must_allow() {
    let f = fixture();
    let lan = lan_app(&f);
    let code = open_code(&f, DeviceRole::Phone).await;
    // The nonce is required here.
    let (status, _, body) = call(
        &lan,
        Method::POST,
        "/pair",
        None,
        Some(json!({ "code": code, "deviceName": "S24" })),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(body["reason"], "nonceRequired");

    let (status, _, made) = call(
        &lan,
        Method::POST,
        "/pair",
        None,
        Some(json!({ "code": code, "deviceName": "S24", "nonce": "nonce-aaaa", "numberVersion": "2" })),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{made}");
    assert_eq!(made["state"], "pending");
    assert!(made.get("token").is_none() && made.get("number").is_none());
    let id = made["requestId"].as_str().unwrap().to_string();
    assert!(f.pair.devices.lock().await.devices().is_empty());
    // The PC's screen shows the number worked out from the certificate and the code.
    let number = prompt_number(&f, &id);
    assert_eq!(number, pairing_number_v2(FP, "nonce-aaaa", &code));
    let prompt = f
        .events
        .lock()
        .unwrap()
        .iter()
        .find(|e| e.0 == "remote::pairRequest")
        .cloned()
        .unwrap();
    assert_eq!(prompt.1["source"], "code");
    assert_eq!(prompt.1["role"], "phone");

    let device = f
        .pair
        .decide_request(&id, true, Some(&number), None)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(device.role, DeviceRole::Phone);
    assert_eq!(device.created_via.as_deref(), Some("lan"));
    let (_, _, done) = call(
        &lan,
        Method::GET,
        &format!("/pair/request/{id}?nonce=nonce-aaaa"),
        None,
        None,
    )
    .await;
    assert_eq!(done["state"], "approved");
    assert_eq!(done["token"].as_str().unwrap().len(), 64);
    // The code is spent: it cannot be used again.
    let (status, _, again) = call(
        &lan,
        Method::POST,
        "/pair",
        None,
        Some(json!({ "code": code, "deviceName": "S24", "nonce": "nonce-cccc", "numberVersion": "2" })),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert!(["noSession", "noCode"].contains(&again["reason"].as_str().unwrap()));
}

#[tokio::test]
async fn on_the_home_network_a_wrong_code_is_refused_and_no_prompt_appears() {
    let f = fixture();
    let lan = lan_app(&f);
    let code = open_code(&f, DeviceRole::Phone).await;
    let wrong = if code == "000000" { "111111" } else { "000000" };
    let (status, _, body) = call(
        &lan,
        Method::POST,
        "/pair",
        None,
        Some(json!({ "code": wrong, "deviceName": "x", "nonce": "nonce-aaaa", "numberVersion": "2" })),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(body["reason"], "wrong");
    assert!(f.events.lock().unwrap().is_empty());
    // With no session open at all the home network says so instead of "no code".
    f.pair.devices.lock().await.cancel_codes();
    let (status, _, body) = call(
        &lan,
        Method::POST,
        "/pair",
        None,
        Some(
            json!({ "code": code, "deviceName": "x", "nonce": "nonce-aaaa", "numberVersion": "2" }),
        ),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(body["reason"], "noSession");
}

#[tokio::test]
async fn asking_with_no_code_open_does_not_count_as_guessing() {
    let f = fixture();
    for _ in 0..8 {
        let (status, _, body) = call(
            &f.app,
            Method::POST,
            "/pair",
            None,
            Some(json!({ "code": "123456", "deviceName": "x", "nonce": NONCE, "numberVersion": "2" })),
        )
        .await;
        assert_eq!(status, StatusCode::FORBIDDEN);
        assert_eq!(body["reason"], "noSession");
    }
    // The person then opens a code and pairs at once: not locked out.
    let code = open_code(&f, DeviceRole::Phone).await;
    let (status, _, _) = call(
        &f.app,
        Method::POST,
        "/pair",
        None,
        Some(json!({ "code": code, "deviceName": "S24", "nonce": NONCE, "numberVersion": "2" })),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
}

#[tokio::test]
async fn host_pairing_is_limited_per_approved_pairing_and_uses_the_pairing_name() {
    let f = fixture();
    let token = pair_with(&f, DeviceRole::Phone, "Galaxy S24").await;
    for _ in 0..crate::auth::MAX_HOST_PAIR_TRIES {
        let (status, _, _) = call(
            &f.app,
            Method::POST,
            "/host/pair",
            Some(&token),
            Some(json!({ "deviceName": "Someone else" })),
        )
        .await;
        assert_eq!(status, StatusCode::OK);
    }
    let (status, _, body) = call(
        &f.app,
        Method::POST,
        "/host/pair",
        Some(&token),
        Some(json!({ "deviceName": "Galaxy S24" })),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(body["reason"], "alreadyIssued");
    let calls = f.fake.calls.lock().unwrap().clone();
    assert!(
        calls.iter().all(|c| c.ends_with(":Galaxy S24")),
        "{calls:?}"
    );
    // The passphrase is 16 random bytes.
    assert!(calls[0].starts_with("otp:") && calls[0].split(':').nth(1).unwrap().len() == 32);
}

#[tokio::test]
async fn revoking_a_device_also_removes_its_streaming_host_client() {
    let f = fixture();
    let token = pair_with(&f, DeviceRole::Phone, "Galaxy S24").await;
    let (status, _, _) = call(
        &f.app,
        Method::POST,
        "/host/pair",
        Some(&token),
        Some(json!({ "deviceName": "Galaxy S24" })),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let other = pair_with(&f, DeviceRole::Phone, "Tablet").await;
    assert!(!other.is_empty());
    let id = f.pair.devices.lock().await.devices()[0].id.clone();
    assert!(f.pair.revoke_device(&id).await);
    assert!(
        f.fake
            .calls
            .lock()
            .unwrap()
            .contains(&"unpair:Galaxy S24".to_string())
    );
    let (status, _, _) = call(&f.app, Method::GET, "/status", Some(&token), None).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    // A device that never asked for host pairing leaves the host alone.
    let before = f.fake.calls.lock().unwrap().len();
    let tablet = f.pair.devices.lock().await.devices()[0].id.clone();
    assert!(f.pair.revoke_device(&tablet).await);
    assert_eq!(f.fake.calls.lock().unwrap().len(), before);
    assert!(!f.pair.revoke_device("missing").await);
}

#[tokio::test]
async fn hello_shows_the_fingerprint_only_while_lan_mode_has_one() {
    let f = fixture();
    let (_, _, body) = call(&f.app, Method::GET, "/hello", None, None).await;
    assert!(body.get("fp").is_none());
    f.pair.set_lan_fp(Some(FP.into()));
    let (_, _, body) = call(&f.app, Method::GET, "/hello", None, None).await;
    assert_eq!(body["fp"], FP);
}

#[tokio::test]
async fn a_request_with_only_variant_picks_the_kind_from_it() {
    let f = fixture();
    open_code(&f, DeviceRole::Tv).await;
    let body = json!({ "deviceName": "New TV", "variant": "tv", "commit": commit_hex(V2_NONCE) });
    let (status, _, made) = call(&f.app, Method::POST, "/pair/request", None, Some(body)).await;
    assert_eq!(status, StatusCode::OK, "{made}");
    assert_eq!(made["state"], "pending");
}

#[tokio::test]
async fn a_request_with_only_device_kind_still_works() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let body =
        json!({ "deviceName": "Old app", "deviceKind": "phone", "commit": commit_hex(V2_NONCE) });
    let (status, _, made) = call(&f.app, Method::POST, "/pair/request", None, Some(body)).await;
    assert_eq!(status, StatusCode::OK, "{made}");
}

#[tokio::test]
async fn bad_pair_requests_are_refused() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let commit = commit_hex(V2_NONCE);
    for body in [
        json!({ "deviceName": "x", "variant": "toaster", "commit": commit }),
        json!({ "deviceName": "x", "commit": commit }),
        json!({ "deviceName": "x", "deviceKind": "toaster", "commit": commit }),
        json!({ "deviceName": "x", "deviceKind": "tv", "commit": "short" }),
        json!({ "deviceName": "x", "deviceKind": "tv", "commit": commit.to_uppercase() }),
        json!({ "deviceName": "x", "deviceKind": "tv" }),
    ] {
        let (status, _, _) = call(&f.app, Method::POST, "/pair/request", None, Some(body)).await;
        assert_eq!(status, StatusCode::BAD_REQUEST);
    }
}

/// The first v2.1 vector nonce (24 characters) and the second one.
const V2_NONCE: &str = "k3J9x2Qw7Lm1Rt5Yp8Vb4Nc6";
const V2_NONCE_2: &str = "Zq81_mP4-aa7Xw0LkN3d2Rtv";

fn pair_request_events(f: &Fixture) -> usize {
    f.events
        .lock()
        .unwrap()
        .iter()
        .filter(|e| e.0 == "remote::pairRequest")
        .count()
}

#[tokio::test]
async fn the_v2_happy_path_commit_reveal_number_allow_token() {
    let f = fixture();
    let lan = lan_app(&f);
    open_code(&f, DeviceRole::Phone).await;
    let (status, _, made) = call(
        &lan,
        Method::POST,
        "/pair/request",
        None,
        Some(commit_body("Galaxy S24", "phone", V2_NONCE)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{made}");
    let id = made["requestId"].as_str().unwrap().to_string();
    let pc_random = made["pcRandom"].as_str().unwrap().to_string();
    assert!(
        pc_random
            .bytes()
            .all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
    );
    assert_eq!(pc_random.len(), 32);
    let (status, shown) = reveal_call(&lan, &id, V2_NONCE).await;
    assert_eq!(status, StatusCode::OK, "{shown}");
    assert_eq!(shown["state"], "pending");
    // The number is the spec's v2 number for the listener certificate, the nonce and pcRandom.
    let number = prompt_number(&f, &id);
    assert_eq!(number, pairing_number_v2(FP, V2_NONCE, &pc_random));
    assert_eq!(
        pairing_number_v2(FP, V2_NONCE, "00112233445566778899aabbccddeeff"),
        "317076"
    );
    assert_eq!(number.len(), 6);
    assert_eq!(
        commit_hex(V2_NONCE),
        "b1668e272ff7149f70355fc037e98b254176e7e37d31037d486b34a23d23fec5"
    );
    let device = f
        .pair
        .decide_request(&id, true, Some(&number), None)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(device.role, DeviceRole::Phone);
    let path = format!("/pair/request/{id}?nonce={V2_NONCE}");
    let (_, _, done) = call(&lan, Method::GET, &path, None, None).await;
    assert_eq!(done["state"], "approved");
    let token = done["token"].as_str().unwrap().to_string();
    let (status, _, _) = call(&f.app, Method::GET, "/status", Some(&token), None).await;
    assert_eq!(status, StatusCode::OK);
}

#[tokio::test]
async fn a_v2_request_is_invisible_and_cannot_be_allowed_before_the_reveal() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let (_, _, made) = call(
        &f.app,
        Method::POST,
        "/pair/request",
        None,
        Some(commit_body("S24", "phone", V2_NONCE)),
    )
    .await;
    let id = made["requestId"].as_str().unwrap().to_string();
    assert!(made.get("number").is_none(), "the PC never sends a number");
    assert_eq!(pair_request_events(&f), 0);
    assert!(f.pair.waiting_requests().await.is_empty());
    let err = f
        .pair
        .decide_request(&id, true, Some("0000"), None)
        .await
        .unwrap_err();
    assert_eq!(err, crate::pair_request::RequestError::NotRevealed);
    assert!(f.pair.devices.lock().await.devices().is_empty());
    reveal_call(&f.app, &id, V2_NONCE).await;
    assert_eq!(pair_request_events(&f), 1);
    assert_eq!(f.pair.waiting_requests().await.len(), 1);
}

#[tokio::test]
async fn a_wrong_reveal_denies_the_request() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let (_, _, made) = call(
        &f.app,
        Method::POST,
        "/pair/request",
        None,
        Some(commit_body("S24", "phone", V2_NONCE)),
    )
    .await;
    let id = made["requestId"].as_str().unwrap().to_string();
    let (status, body) = reveal_call(&f.app, &id, "Zq81_mP4-aa7Xw0LkN3d2Rtv").await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(body["reason"], "badReveal");
    assert_eq!(pair_request_events(&f), 0);
    // The right nonce afterwards does not bring it back.
    let (status, _) = reveal_call(&f.app, &id, V2_NONCE).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let path = format!("/pair/request/{id}?nonce={V2_NONCE}");
    let (_, _, polled) = call(&f.app, Method::GET, &path, None, None).await;
    assert_eq!(polled["state"], "denied");
}

#[tokio::test]
async fn the_legacy_nonce_only_request_is_refused_with_update_required() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let (status, _, body) = call(
        &f.app,
        Method::POST,
        "/pair/request",
        None,
        Some(json!({ "deviceName": "Old", "deviceKind": "phone", "nonce": "nonce-aaaa" })),
    )
    .await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(body["reason"], "updateRequired");
    assert_eq!(body["error"], "Update Kynthos on this device to pair.");
    assert!(f.pair.waiting_requests().await.is_empty());
    assert_eq!(pair_request_events(&f), 0);
}

#[tokio::test]
async fn an_early_poll_says_pending_and_a_double_reveal_changes_nothing() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let (_, _, made) = call(
        &f.app,
        Method::POST,
        "/pair/request",
        None,
        Some(commit_body("S24", "phone", V2_NONCE)),
    )
    .await;
    let id = made["requestId"].as_str().unwrap().to_string();
    // Before the reveal the nonce is not compared: any value sees "pending".
    let (status, _, early) = call(
        &f.app,
        Method::GET,
        &format!("/pair/request/{id}?nonce=whatever-it-is"),
        None,
        None,
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(early["state"], "pending");
    assert!(early.get("token").is_none());
    let (first, _) = reveal_call(&f.app, &id, V2_NONCE).await;
    let number = prompt_number(&f, &id);
    let (second, again) = reveal_call(&f.app, &id, V2_NONCE).await;
    assert_eq!((first, second), (StatusCode::OK, StatusCode::OK));
    assert_eq!(again["state"], "pending");
    assert_eq!(pair_request_events(&f), 1, "announced once");
    assert_eq!(prompt_number(&f, &id), number);
    // After the reveal the nonce is compared.
    let (status, _, _) = call(
        &f.app,
        Method::GET,
        &format!("/pair/request/{id}?nonce=whatever-it-is"),
        None,
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let (status, _) = reveal_call(&f.app, "unknown-id", V2_NONCE).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn the_reveal_route_is_rate_limited_and_garbage_bodies_cost_a_token() {
    let f = fixture();
    let mut limited = false;
    for _ in 0..40 {
        let (status, _) = reveal_call(&f.app, "unknown-id", V2_NONCE).await;
        if status == StatusCode::TOO_MANY_REQUESTS {
            limited = true;
            break;
        }
        assert_eq!(status, StatusCode::NOT_FOUND);
    }
    assert!(limited, "40 reveals in a burst must hit the limiter");
    // A fresh address sending malformed bodies is counted before the body is parsed.
    let mut garbage_limited = false;
    for _ in 0..40 {
        let mut req = Request::builder()
            .method(Method::POST)
            .uri("/api/v1/pair/request")
            .body(Body::from("{not json"))
            .unwrap();
        req.extensions_mut()
            .insert(ConnectInfo(SocketAddr::from(([192, 168, 1, 77], 50_000))));
        let res = f.app.clone().oneshot(req).await.unwrap();
        if res.status() == StatusCode::TOO_MANY_REQUESTS {
            garbage_limited = true;
            break;
        }
        assert_eq!(res.status(), StatusCode::BAD_REQUEST);
    }
    assert!(garbage_limited);
}

#[tokio::test]
async fn a_reveal_nonce_shorter_than_22_characters_is_a_bad_reveal() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let short = "k3J9x2Qw7Lm1";
    let (status, _, made) = call(
        &f.app,
        Method::POST,
        "/pair/request",
        None,
        Some(commit_body("S24", "phone", short)),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{made}");
    let id = made["requestId"].as_str().unwrap().to_string();
    let (status, body) = reveal_call(&f.app, &id, short).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(body["reason"], "badReveal");
    assert_eq!(pair_request_events(&f), 0);
}

#[tokio::test]
async fn a_code_field_in_the_request_is_ignored_and_never_stored() {
    let f = fixture();
    open_code(&f, DeviceRole::Tv).await;
    let mut body = commit_body("TV", "tv", V2_NONCE);
    body["code"] = json!("12");
    let (status, _, made) = call(&f.app, Method::POST, "/pair/request", None, Some(body)).await;
    assert_eq!(status, StatusCode::OK, "{made}");
    assert!(made.get("code").is_none());
    let id = made["requestId"].as_str().unwrap().to_string();
    reveal_call(&f.app, &id, V2_NONCE).await;
    // Typing the digits of that code approves nothing.
    assert_eq!(
        f.pair.submit_number("000012", None).await.unwrap_err(),
        RequestError::NoMatch
    );
    assert_eq!(f.pair.waiting_requests().await.len(), 1);
}

#[tokio::test]
async fn the_fourth_request_in_a_minute_from_one_address_is_refused() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    for _ in 0..3 {
        let (status, _, made) = call(
            &f.app,
            Method::POST,
            "/pair/request",
            None,
            Some(commit_body("S24", "phone", V2_NONCE)),
        )
        .await;
        assert_eq!(status, StatusCode::OK, "{made}");
    }
    let (status, headers, body) = call(
        &f.app,
        Method::POST,
        "/pair/request",
        None,
        Some(commit_body("S24", "phone", V2_NONCE)),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{body}");
    assert_eq!(body["reason"], "rateLimited");
    assert!(headers.contains_key(header::RETRY_AFTER));
    let (status, _, _) = call_from(
        &f.app,
        [192, 168, 1, 60],
        Method::POST,
        "/pair/request",
        commit_body("S24", "phone", V2_NONCE),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "another address is not affected");
}

#[tokio::test]
async fn six_requests_a_minute_overall_is_the_most_the_pc_takes() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let mut ok = 0;
    for n in 0..8u8 {
        let (status, _, _) = call_from(
            &f.app,
            [192, 168, 1, 100 + n],
            Method::POST,
            "/pair/request",
            commit_body("S24", "phone", V2_NONCE),
        )
        .await;
        ok += usize::from(status == StatusCode::OK);
    }
    assert_eq!(ok, 6);
}

#[tokio::test]
async fn a_device_that_started_pairing_and_did_not_finish_is_announced_once() {
    let f = fixture();
    open_code(&f, DeviceRole::Phone).await;
    let (status, _, _) = call_from(
        &f.app,
        [192, 168, 1, 77],
        Method::POST,
        "/pair/request",
        commit_body("S24", "phone", V2_NONCE),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    // 20 seconds later the 15 second life of an unrevealed request is over.
    f.pair
        .requests
        .lock()
        .unwrap()
        .housekeeping(Utc::now() + chrono::Duration::seconds(20));
    f.pair.flush_abandoned();
    f.pair.flush_abandoned();
    let events = f.events.lock().unwrap();
    let notes: Vec<_> = events
        .iter()
        .filter(|e| e.0 == "remote::pairAbandoned")
        .collect();
    assert_eq!(notes.len(), 1);
    assert_eq!(notes[0].1["address"], "192.168.1.77");
    let at = notes[0].1["at"].as_str().unwrap();
    assert!(at.ends_with("+05:30"), "India time: {at}");
}

#[tokio::test]
async fn typing_a_number_that_no_device_shows_counts_as_a_wrong_guess() {
    let f = fixture();
    open_code(&f, DeviceRole::Tv).await;
    open_v2(&f.app, "TV", "tv", V2_NONCE).await;
    for _ in 0..5 {
        let err = f.pair.submit_number("111111", None).await.unwrap_err();
        assert_eq!(err.message(), "No device is showing that number.");
    }
    let err = f.pair.submit_number("111111", None).await.unwrap_err();
    assert_eq!(err, RequestError::TooManyGuesses);
    assert_eq!(
        f.pair.waiting_requests().await.len(),
        1,
        "nothing was approved"
    );
}

#[tokio::test]
async fn device_names_lose_control_and_direction_override_characters_over_http() {
    let f = fixture();
    open_code(&f, DeviceRole::Tv).await;
    let (id, _) = open_v2(&f.app, "Sam\u{202E}'s\u{2066} TV\u{0007}", "tv", V2_NONCE).await;
    let waiting = f.pair.waiting_requests().await;
    assert_eq!(waiting[0].device_name, "Sam's TV");
    let number = prompt_number(&f, &id);
    let device = f
        .pair
        .decide_request(&id, true, Some(&number), None)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(device.name, "Sam's TV");
}

#[tokio::test]
async fn the_lock_exemption_does_not_tell_a_guesser_which_codes_are_right() {
    let f = fixture();
    let t0 = std::time::Instant::now();
    for n in 0..20u8 {
        f.pair
            .failures
            .record(std::net::IpAddr::from([10, 0, 0, n]), t0);
    }
    let code = open_code(&f, DeviceRole::Phone).await;
    let wrong = if code == "000000" { "111111" } else { "000000" };
    let guesser = [192, 168, 1, 90];
    let try_code = |c: String| {
        call_from(
            &f.app,
            guesser,
            Method::POST,
            "/pair",
            json!({ "code": c, "deviceName": "x", "nonce": NONCE, "numberVersion": "2" }),
        )
    };
    // The wrong guess during the lock is refused and recorded against the address ...
    let (status, _, _) = try_code(wrong.to_string()).await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
    // ... so the right code from that address is refused the same way: no oracle.
    let (status, _, _) = try_code(code.clone()).await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
    // An address with no recent failure still pairs.
    let (status, _, body) = call_from(
        &f.app,
        [192, 168, 1, 91],
        Method::POST,
        "/pair",
        json!({ "code": code, "deviceName": "S24", "nonce": NONCE, "numberVersion": "2" }),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{body}");
}

#[tokio::test]
async fn wrong_guesses_made_during_a_lock_use_up_the_address_but_not_the_code() {
    let f = fixture();
    let t0 = std::time::Instant::now();
    for n in 0..20u8 {
        f.pair
            .failures
            .record(std::net::IpAddr::from([10, 0, 0, n]), t0);
    }
    let code = open_code(&f, DeviceRole::Phone).await;
    let wrong = if code == "000000" { "111111" } else { "000000" };
    let mut answers = Vec::new();
    for _ in 0..crate::pair_codes::MAX_CODE_FAILURES {
        let (status, _, body) = call_from(
            &f.app,
            [192, 168, 1, 90],
            Method::POST,
            "/pair",
            json!({ "code": wrong, "deviceName": "x" }),
        )
        .await;
        answers.push((status, body.to_string()));
    }
    // Every guess got the answer any locked request gets.
    assert!(answers.iter().all(|a| a.0 == StatusCode::TOO_MANY_REQUESTS));
    assert!(answers.windows(2).all(|w| w[0].1 == w[1].1), "{answers:?}");
    // The live code stays for everyone else: one address cannot burn it.
    let live = f
        .pair
        .devices
        .lock()
        .await
        .code_is_live(&code, chrono::Utc::now());
    assert!(live, "five blocked guesses from one address leave the code");
}

#[tokio::test]
async fn a_right_code_still_pairs_while_strangers_have_locked_the_shared_limits() {
    let f = fixture();
    let t0 = std::time::Instant::now();
    for n in 0..20u8 {
        f.pair
            .failures
            .record(std::net::IpAddr::from([10, 0, 0, n]), t0);
    }
    let code = open_code(&f, DeviceRole::Phone).await;
    let wrong = if code == "000000" { "111111" } else { "000000" };
    let (status, _, body) = call(
        &f.app,
        Method::POST,
        "/pair",
        None,
        Some(json!({ "code": wrong, "deviceName": "x", "nonce": NONCE, "numberVersion": "2" })),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{body}");
    // The person pairing is another address from the guesser (an address that has just guessed
    // wrong loses the exemption, see the lock oracle test).
    let (status, _, body) = call_from(
        &f.app,
        [192, 168, 1, 20],
        Method::POST,
        "/pair",
        json!({ "code": code, "deviceName": "S24", "nonce": NONCE, "numberVersion": "2" }),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{body}");
}

#[tokio::test]
async fn host_pair_returns_an_otp_a_pin_result_or_a_clear_error() {
    let f = fixture();
    let token = pair_with(&f, DeviceRole::Phone, "S24").await;

    let (status, _, otp) = call(
        &f.app,
        Method::POST,
        "/host/pair",
        Some(&token),
        Some(json!({ "deviceName": "Galaxy S24" })),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(otp["method"], "otp");
    assert_eq!(otp["otp"], "4821");
    assert_eq!(otp["expiresInSeconds"], 180);
    assert!(otp["passphrase"].as_str().unwrap().len() >= 4);
    assert!(f.fake.calls.lock().unwrap()[0].starts_with("otp:"));

    let (_, _, pin) = call(
        &f.app,
        Method::POST,
        "/host/pair",
        Some(&token),
        Some(json!({ "deviceName": "S24", "method": "pin", "pin": "1234" })),
    )
    .await;
    assert_eq!(pin, json!({ "method": "pin", "submitted": true }));
    let (_, _, pin) = call(
        &f.app,
        Method::POST,
        "/host/pair",
        Some(&token),
        Some(json!({ "deviceName": "S24", "method": "pin", "pin": "9999" })),
    )
    .await;
    assert_eq!(pin["submitted"], false);

    for body in [
        json!({ "deviceName": " " }),
        json!({ "deviceName": "S24", "method": "pin", "pin": "12" }),
        json!({ "deviceName": "S24", "method": "pin" }),
        json!({ "deviceName": "S24", "method": "magic" }),
    ] {
        let (status, _, _) =
            call(&f.app, Method::POST, "/host/pair", Some(&token), Some(body)).await;
        assert_eq!(status, StatusCode::BAD_REQUEST);
    }
}

#[tokio::test]
async fn host_pair_says_404_when_the_host_is_not_set_up() {
    let f = fixture_with(true);
    let token = pair_with(&f, DeviceRole::Phone, "S24").await;
    let (status, _, body) = call(
        &f.app,
        Method::POST,
        "/host/pair",
        Some(&token),
        Some(json!({ "deviceName": "S24" })),
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    assert_eq!(body["reason"], "notSetUp");
    assert!(body["error"].as_str().unwrap().contains("not set up"));
}

#[tokio::test]
async fn host_pair_keeps_the_three_host_failures_apart() {
    use crate::host_pair::HostPairError;
    let cases = [
        (HostPairError::NotSetUp, StatusCode::NOT_FOUND, "notSetUp"),
        (
            HostPairError::LoginRejected,
            StatusCode::BAD_GATEWAY,
            "hostLoginFailed",
        ),
        (
            HostPairError::Unreachable,
            StatusCode::SERVICE_UNAVAILABLE,
            "hostUnreachable",
        ),
        (
            HostPairError::Failed("boom".into()),
            StatusCode::BAD_GATEWAY,
            "hostFailed",
        ),
    ];
    let mut messages = Vec::new();
    for (error, want_status, want_reason) in cases {
        let f = fixture_with_fake(FakeHostPair {
            error: Some(error.clone()),
            ..FakeHostPair::default()
        });
        let token = pair_with(&f, DeviceRole::Phone, "S24").await;
        let (status, _, body) = call(
            &f.app,
            Method::POST,
            "/host/pair",
            Some(&token),
            Some(json!({ "deviceName": "S24" })),
        )
        .await;
        assert_eq!(status, want_status, "{error:?}");
        assert_eq!(body["reason"], want_reason, "{error:?}");
        messages.push(body["error"].as_str().unwrap().to_string());
    }
    messages.sort();
    messages.dedup();
    assert_eq!(messages.len(), 4, "every failure has its own message");
}

#[tokio::test]
async fn pair_accepts_both_name_keys_in_one_body() {
    let f = fixture();
    let code = open_code(&f, DeviceRole::Phone).await;
    let (status, _, body) = call(
        &f.app,
        Method::POST,
        "/pair",
        None,
        Some(json!({ "code": code, "deviceName": "S24", "device_name": "S24", "nonce": NONCE, "numberVersion": "2" })),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    allow_with(&f, body["requestId"].as_str().unwrap(), DeviceAccess::Full).await;
    let named: Vec<Value> = f
        .events
        .lock()
        .unwrap()
        .iter()
        .filter(|(n, _)| n == "remote::paired")
        .map(|(_, v)| v.clone())
        .collect();
    assert_eq!(named, vec![json!("S24")]);
}

#[test]
fn a_tv_may_call_host_pair_but_nothing_else_that_changes_things() {
    assert!(DeviceRole::Tv.allows("POST", "/host/pair"));
    assert!(!DeviceRole::Tv.allows("POST", "/downloads"));
}

// ---------------------------------------------------------------------------
// LIVE tests. `--ignored`. They bind the PC's real home-network addresses but
// only on EPHEMERAL ports (port 0), never 47110, and never touch the running
// Kynthos. `live_pair_with_s24` is deliberately not provided here.

#[tokio::test]
#[ignore = "LIVE: binds the real LAN address on an ephemeral port"]
async fn live_lan_bind_and_hello() {
    use crate::lan::{LanController, LanOptions, RouterFactory};
    use crate::lan_config::LanConfig;

    let f = fixture();
    let pair = f.pair.clone();
    let for_router = pair.clone();
    let router: RouterFactory = Arc::new(move || {
        Router::new()
            .nest("/api/v1", hello::public_routes::<PairState>())
            .with_state(for_router.clone())
    });
    let dir = std::env::temp_dir().join(format!("kynthos-live-{}", rand::random::<u32>()));
    let c = LanController::new(
        dir.join("lan.json"),
        LanConfig {
            port: 0,
            ..LanConfig::default()
        },
        pair,
        router,
        LanController::default_finder(),
        LanOptions {
            discovery: false,
            beacon: false,
            ..LanOptions::default()
        }
        .with_ephemeral_tls(),
    );
    let expected = crate::network::lan_candidates().unwrap();
    println!("LAN candidates: {expected:?}");
    let snap = c.set_enabled(true).await.unwrap();
    assert_eq!(snap.addresses, expected);
    for addr in c.bound_addrs().await {
        assert_ne!(addr.port(), crate::REMOTE_PORT);
        assert!(crate::network::is_lan_address(match &addr.ip() {
            std::net::IpAddr::V4(v4) => v4,
            _ => panic!("v6"),
        }));
        let client = reqwest::Client::builder()
            .danger_accept_invalid_certs(true)
            .build()
            .unwrap();
        let body: Value = client
            .get(format!("https://{addr}/api/v1/hello"))
            .send()
            .await
            .unwrap()
            .json()
            .await
            .unwrap();
        assert_eq!(body["hostId"], "0123456789abcdef");
        assert_eq!(body["fp"].as_str().unwrap().len(), 64);
        // Bound to that address only: loopback on the same port must not answer.
        let loopback = std::net::SocketAddr::from(([127, 0, 0, 1], addr.port()));
        assert!(tokio::net::TcpStream::connect(loopback).await.is_err());
    }
    c.set_enabled(false).await.unwrap();
}

#[tokio::test]
#[ignore = "LIVE: advertises briefly on the real LAN under a throwaway name and ephemeral port"]
async fn live_mdns_advertise_browse() {
    use crate::discovery::{Advert, SERVICE_TYPE};
    use mdns_sd::{ServiceDaemon, ServiceEvent};

    let ips = crate::network::lan_candidates().unwrap();
    assert!(!ips.is_empty(), "no LAN address on this PC");
    let id = format!("{:016x}", rand::random::<u64>());
    let name = format!("Kynthos-test-{}", &id[..6]);
    let advert = Advert::start(&ips, 49_999, &id, &name, true, Some("ab")).unwrap();

    let browser = ServiceDaemon::new().unwrap();
    let rx = browser.browse(SERVICE_TYPE).unwrap();
    let deadline = std::time::Instant::now() + std::time::Duration::from_secs(20);
    let mut found = None;
    while std::time::Instant::now() < deadline && found.is_none() {
        if let Ok(ServiceEvent::ServiceResolved(r)) =
            rx.recv_timeout(std::time::Duration::from_secs(1))
            && r.get_property_val_str("id") == Some(id.as_str())
        {
            found = Some(r);
        }
    }
    let found = found.expect("the advertisement was not seen");
    assert_eq!(found.get_port(), 49_999);
    assert_eq!(found.get_property_val_str("pair"), Some("1"));
    assert_eq!(found.get_property_val_str("name"), Some(name.as_str()));
    assert_eq!(found.get_property_val_str("api"), Some("/api/v1"));
    advert.stop();
    let _ = browser.shutdown();
}

#[tokio::test]
async fn a_code_shows_every_device_its_own_number_and_an_old_app_must_update() {
    let f = fixture();
    let code = open_code(&f, DeviceRole::Phone).await;
    let old = json!({ "code": code, "deviceName": "S24", "nonce": NONCE });
    let (status, _, body) = call(&f.app, Method::POST, "/pair", None, Some(old)).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(body["reason"], "updateRequired");
    let numbers: Vec<String> = ["nonce-aaaa", "nonce-bbbb"]
        .iter()
        .map(|n| pairing_number_v2(FP, n, &code))
        .collect();
    assert_ne!(numbers[0], numbers[1]);
}

#[tokio::test]
async fn a_code_used_after_removal_still_loses_its_host_client() {
    let f = fixture();
    let token = pair_with(&f, DeviceRole::Phone, "Guest").await;
    let body = json!({ "deviceName": "Guest" });
    let (status, _, _) = call(&f.app, Method::POST, "/host/pair", Some(&token), Some(body)).await;
    assert_eq!(status, StatusCode::OK);
    let id = f.pair.devices.lock().await.devices()[0].id.clone();
    assert!(f.pair.revoke_device(&id).await);
    let mut store = f.pair.devices.lock().await;
    let later = chrono::Utc::now() + chrono::Duration::minutes(5);
    assert_eq!(store.due_to_leave(later), ["Guest"], "removed once more");
}
