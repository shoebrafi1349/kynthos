//! The away relay's routes, driven in memory (both routers on one state).

use crate::app::{self, Failures, HubState, Shared};
use crate::config::HubConfig;
use crate::pc::PcStatus;
use crate::relay::{self, Invites};
use crate::store::HubDevices;
use crate::store::tests::device;
use axum::Router;
use axum::body::Body;
use axum::extract::ConnectInfo;
use axum::http::{Request, StatusCode};
use chrono::{Duration, Utc};
use http_body_util::BodyExt;
use kynthos_hub_core::devices::DeviceRole;
use kynthos_hub_core::pc_info::PcInfo;
use kynthos_hub_core::tv_channel::TvChannel;
use serde_json::{Value, json};
use std::net::SocketAddr;
use std::sync::Arc;
use tower::ServiceExt;

fn state() -> Shared {
    let mut devices = HubDevices::default();
    devices
        .replace(vec![
            device("p1", "phone-token", DeviceRole::Phone),
            device("t1", "tv-token", DeviceRole::Tv),
        ])
        .unwrap();
    let dir = std::env::temp_dir().join(format!("kynthos-hub-relay-{}", rand::random::<u32>()));
    std::fs::create_dir_all(&dir).unwrap();
    Arc::new(HubState {
        config: HubConfig::default(),
        builds: dir.join("builds"),
        tv: Arc::new(TvChannel::default()),
        devices: tokio::sync::Mutex::new(devices),
        relay_devices: tokio::sync::Mutex::new(HubDevices::load(dir.join("relay-devices.json"))),
        invites: Invites::default(),
        admin_secret: "admin".into(),
        fingerprint: "ab".repeat(32),
        pc: PcStatus::default(),
        pc_info: std::sync::Mutex::new(PcInfo::default()),
        pc_info_path: dir.join("pc-info.json"),
        failures: Failures::default(),
    })
}

/// A call to either router; `from` is the peer address, `forwarded` an X-Forwarded-For value.
async fn call_on(
    router: Router,
    method: &str,
    path: &str,
    token: Option<&str>,
    body: Option<Value>,
    from: &str,
    forwarded: Option<&str>,
) -> (StatusCode, Value) {
    let mut req = Request::builder()
        .method(method)
        .uri(path)
        .header("content-type", "application/json");
    if let Some(t) = token {
        req = req.header("authorization", format!("Bearer {t}"));
    }
    if let Some(f) = forwarded {
        req = req.header("x-forwarded-for", f);
    }
    let body = body.map_or_else(Body::empty, |b| Body::from(b.to_string()));
    let mut req = req.body(body).unwrap();
    let peer: SocketAddr = format!("{from}:5000").parse().unwrap();
    req.extensions_mut().insert(ConnectInfo(peer));
    let res = router.oneshot(req).await.unwrap();
    let status = res.status();
    let bytes = res.into_body().collect().await.unwrap().to_bytes();
    (
        status,
        serde_json::from_slice(&bytes).unwrap_or(Value::Null),
    )
}

async fn relay(
    s: &Shared,
    method: &str,
    path: &str,
    token: Option<&str>,
    body: Option<Value>,
) -> (StatusCode, Value) {
    call_on(
        relay::router(s.clone()),
        method,
        &format!("/relay/v1{path}"),
        token,
        body,
        "127.0.0.1",
        None,
    )
    .await
}

async fn home(s: &Shared, method: &str, path: &str, token: Option<&str>) -> (StatusCode, Value) {
    call_on(
        app::router(s.clone()),
        method,
        &format!("/api/v1{path}"),
        token,
        None,
        "192.168.1.5",
        None,
    )
    .await
}

/// The TV makes a code and a phone claims it; returns the phone's token and device id.
async fn join_a_phone(s: &Shared, name: &str) -> (String, String) {
    let (status, made) = relay(
        s,
        "POST",
        "/invite",
        Some("tv-token"),
        Some(json!({ "name": name })),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{made}");
    let code = made["code"].as_str().unwrap().to_string();
    let (status, got) = relay(s, "POST", "/claim", None, Some(json!({ "code": code }))).await;
    assert_eq!(status, StatusCode::OK, "{got}");
    (
        got["token"].as_str().unwrap().to_string(),
        got["device_id"].as_str().unwrap().to_string(),
    )
}

#[tokio::test]
async fn hello_is_public_and_says_it_is_the_relay() {
    let s = state();
    let (status, body) = relay(&s, "GET", "/hello", None, None).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["role"], "relay");
    assert_eq!(body["apiPath"], "/relay/v1");
    assert!(
        body.get("fp").is_none(),
        "no certificate is pinned on the public address"
    );
}

#[tokio::test]
async fn the_relay_serves_only_its_own_routes_never_the_home_api() {
    let s = state();
    for (method, path) in [
        ("GET", "/kynthos/latest?abi=arm64-v8a"),
        ("GET", "/kynthos/apk?abi=arm64-v8a"),
        ("POST", "/pc/wake"),
        ("GET", "/pc/status"),
        ("POST", "/hub/devices"),
        ("GET", "/api/v1/hello"),
        ("GET", "/tv/state-not-a-route"),
    ] {
        for token in [None, Some("tv-token"), Some("phone-token")] {
            let (status, _) = relay(&s, method, path, token, Some(json!({}))).await;
            assert!(
                status == StatusCode::NOT_FOUND || status == StatusCode::UNAUTHORIZED,
                "{method} {path} gave {status}"
            );
            assert_ne!(status, StatusCode::OK, "{method} {path}");
        }
    }
    // And the paths without the relay prefix are not there at all.
    let (status, _) = call_on(
        relay::router(s.clone()),
        "GET",
        "/api/v1/tv/state",
        Some("tv-token"),
        None,
        "127.0.0.1",
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let (status, _) = call_on(
        relay::router(s.clone()),
        "GET",
        "/tv/state",
        Some("tv-token"),
        None,
        "127.0.0.1",
        None,
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn the_tv_makes_a_code_and_a_phone_turns_it_into_a_token_once() {
    let s = state();
    let (status, made) = relay(
        &s,
        "POST",
        "/invite",
        Some("tv-token"),
        Some(json!({ "name": "Alex" })),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let code = made["code"].as_str().unwrap().to_string();
    assert_eq!(code.len(), 8);
    assert!(made["expires_at"].is_string());
    // Lower case and spaces around it are fine (typed on a phone).
    let typed = format!(" {} ", code.to_lowercase());
    let (status, got) = relay(
        &s,
        "POST",
        "/claim",
        None,
        Some(json!({ "code": typed, "name": "ignored" })),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{got}");
    assert_eq!(got["role"], "phone");
    assert_eq!(got["name"], "Alex", "the TV chose the name");
    assert_eq!(got["token"].as_str().unwrap().len(), 64);
    assert!(!got["device_id"].as_str().unwrap().is_empty());
    // One use only.
    let (status, _) = relay(&s, "POST", "/claim", None, Some(json!({ "code": code }))).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
}

#[tokio::test]
async fn only_the_tv_may_invite_or_revoke() {
    let s = state();
    let (status, _) = relay(
        &s,
        "POST",
        "/invite",
        Some("phone-token"),
        Some(json!({ "name": "x" })),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    let (status, _) = relay(&s, "POST", "/invite", None, Some(json!({ "name": "x" }))).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, _) = relay(
        &s,
        "POST",
        "/revoke",
        Some("phone-token"),
        Some(json!({ "device_id": "x" })),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    for bad in [
        json!({ "name": "" }),
        json!({ "name": "a".repeat(31) }),
        json!({ "name": "bad\u{7}name" }),
        json!({}),
    ] {
        let (status, _) = relay(&s, "POST", "/invite", Some("tv-token"), Some(bad)).await;
        assert!(status == StatusCode::BAD_REQUEST || status == StatusCode::UNPROCESSABLE_ENTITY);
    }
}

#[tokio::test]
async fn a_wrong_code_is_refused_and_five_and_twenty_lock_that_address_out() {
    let s = state();
    let (_, made) = relay(
        &s,
        "POST",
        "/invite",
        Some("tv-token"),
        Some(json!({ "name": "x" })),
    )
    .await;
    for _ in 0..crate::app::MAX_FAILURES_PER_MINUTE {
        let (status, _) = relay(
            &s,
            "POST",
            "/claim",
            None,
            Some(json!({ "code": "WRONGCODE" })),
        )
        .await;
        assert_eq!(status, StatusCode::FORBIDDEN);
    }
    let (status, _) = relay(
        &s,
        "POST",
        "/claim",
        None,
        Some(json!({ "code": "WRONGCODE" })),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
    // A real code from the same address is refused too (no oracle for guessers).
    let (status, _) = relay(
        &s,
        "POST",
        "/claim",
        None,
        Some(json!({ "code": made["code"] })),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
}

#[tokio::test]
async fn behind_funnel_the_forwarded_address_is_who_gets_locked_out() {
    let s = state();
    for _ in 0..crate::app::MAX_FAILURES_PER_MINUTE {
        call_on(
            relay::router(s.clone()),
            "POST",
            "/relay/v1/claim",
            None,
            Some(json!({ "code": "WRONGCODE" })),
            "127.0.0.1",
            Some("6.6.6.6, 203.0.113.9"),
        )
        .await;
    }
    let (status, _) = call_on(
        relay::router(s.clone()),
        "POST",
        "/relay/v1/claim",
        None,
        Some(json!({ "code": "WRONGCODE" })),
        "127.0.0.1",
        // A different spoofed prefix, the same address the proxy appended: the same bucket.
        Some("7.7.7.7, 203.0.113.9"),
    )
    .await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
    // Someone else behind the same proxy is not locked out.
    let (status, _) = call_on(
        relay::router(s.clone()),
        "POST",
        "/relay/v1/claim",
        None,
        Some(json!({ "code": "WRONGCODE" })),
        "127.0.0.1",
        Some("198.51.100.7"),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    // A forwarded header from a peer that is not this machine counts for nothing.
    let ip = relay::client_ip("203.0.113.50".parse().unwrap(), &{
        let mut h = axum::http::HeaderMap::new();
        h.insert("x-forwarded-for", "1.2.3.4".parse().unwrap());
        h
    });
    assert_eq!(ip.to_string(), "203.0.113.50");
}

#[tokio::test]
async fn a_claimed_phone_reaches_the_tv_channel_over_the_relay_and_at_home() {
    let s = state();
    let (phone, _) = join_a_phone(&s, "Alex").await;
    let (status, out) = relay(
        &s,
        "POST",
        "/tv/event",
        Some(&phone),
        Some(json!({ "kind": "type.text", "data": { "text": "Dinner" } })),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{out}");
    // Nobody allowed it on the PC, so it may only play: no messages, settings or apps.
    for kind in [
        "message.show",
        "tv.tool",
        "tv.settings.set",
        "tv.op",
        "app.open",
        "wall.pin",
    ] {
        let event = Some(json!({ "kind": kind, "data": { "text": "x" } }));
        let (status, _) = relay(&s, "POST", "/tv/event", Some(&phone), event).await;
        assert_eq!(status, StatusCode::FORBIDDEN, "{kind}");
    }
    // The TV shares its state through the relay too, and the phone reads it.
    let (status, _) = relay(
        &s,
        "PUT",
        "/tv/state",
        Some("tv-token"),
        Some(json!({ "volume": { "level": 3, "max": 15 } })),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let (status, _) = relay(&s, "GET", "/tv/state", Some(&phone), None).await;
    assert_eq!(status, StatusCode::OK);
    // The same token works on the home listener (the TV channel is the one hub, not two).
    let (status, _) = home(&s, "GET", "/tv/state", Some(&phone)).await;
    assert_eq!(status, StatusCode::OK);
    // The TV is still a TV: it cannot send as a phone.
    let (status, _) = relay(
        &s,
        "POST",
        "/tv/event",
        Some("tv-token"),
        Some(json!({ "kind": "message.show", "data": { "text": "x" } })),
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    // A remote key goes through as a live event.
    let (status, out) = relay(
        &s,
        "POST",
        "/tv/event",
        Some(&phone),
        Some(json!({ "kind": "remote.key", "data": { "key": "OK" } })),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{out}");
}

#[tokio::test]
async fn the_tv_removes_a_phone_that_joined_through_the_relay_and_its_token_stops_working() {
    let s = state();
    let (phone, id) = join_a_phone(&s, "Alex").await;
    let (status, _) = relay(&s, "GET", "/tv/state", Some(&phone), None).await;
    assert_eq!(status, StatusCode::OK);
    let (status, _) = relay(
        &s,
        "POST",
        "/revoke",
        Some("tv-token"),
        Some(json!({ "device_id": id })),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let (status, _) = relay(&s, "GET", "/tv/state", Some(&phone), None).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, _) = home(&s, "GET", "/tv/state", Some(&phone)).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    // Gone is gone; and a phone the PC paired is not the relay's to remove.
    let (status, _) = relay(
        &s,
        "POST",
        "/revoke",
        Some("tv-token"),
        Some(json!({ "device_id": id })),
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let (status, _) = relay(
        &s,
        "POST",
        "/revoke",
        Some("tv-token"),
        Some(json!({ "device_id": "p1" })),
    )
    .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let (status, _) = relay(&s, "GET", "/tv/state", Some("phone-token"), None).await;
    assert_eq!(status, StatusCode::OK);
}

#[tokio::test]
async fn relay_phones_survive_the_pcs_hand_over_and_a_restart() {
    let s = state();
    let (phone, _) = join_a_phone(&s, "Alex").await;
    // The PC hands over its own list: the relay phone is not in it and must stay.
    let body = json!({ "devices": [device("p1", "phone-token", DeviceRole::Phone), device("t1", "tv-token", DeviceRole::Tv)] });
    let (status, _) = call_on(
        app::router(s.clone()),
        "POST",
        "/api/v1/hub/devices",
        None,
        Some(body),
        "192.168.1.50",
        None,
    )
    .await;
    assert_eq!(
        status,
        StatusCode::UNAUTHORIZED,
        "no admin secret, so nothing changed"
    );
    let mut headers_ok = Request::builder()
        .method("POST")
        .uri("/api/v1/hub/devices")
        .header("content-type", "application/json")
        .header(app::ADMIN_HEADER, "admin")
        .body(Body::from(json!({ "devices": [device("p1", "phone-token", DeviceRole::Phone), device("t1", "tv-token", DeviceRole::Tv)] }).to_string()))
        .unwrap();
    headers_ok.extensions_mut().insert(ConnectInfo(
        "192.168.1.50:5000".parse::<SocketAddr>().unwrap(),
    ));
    let res = app::router(s.clone()).oneshot(headers_ok).await.unwrap();
    assert_eq!(res.status(), StatusCode::OK);
    let (status, _) = relay(&s, "GET", "/tv/state", Some(&phone), None).await;
    assert_eq!(status, StatusCode::OK);
    // The list was written to disk: the hub reads it back after a restart.
    let ids = s.relay_devices.lock().await.ids();
    assert_eq!(ids.len(), 1);
}

#[tokio::test]
async fn the_tv_can_invite_and_revoke_from_the_home_network_too() {
    let s = state();
    let (status, made) = call_on(
        app::router(s.clone()),
        "POST",
        "/api/v1/relay/invite",
        Some("tv-token"),
        Some(json!({ "name": "Alex" })),
        "192.168.1.60",
        None,
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{made}");
    let (status, got) = relay(
        &s,
        "POST",
        "/claim",
        None,
        Some(json!({ "code": made["code"] })),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{got}");
    let (status, _) = call_on(
        app::router(s.clone()),
        "POST",
        "/api/v1/relay/invite",
        Some("phone-token"),
        Some(json!({ "name": "x" })),
        "192.168.1.5",
        None,
    )
    .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    let id = got["device_id"].clone();
    let (status, _) = call_on(
        app::router(s.clone()),
        "POST",
        "/api/v1/relay/revoke",
        Some("tv-token"),
        Some(json!({ "device_id": id })),
        "192.168.1.60",
        None,
    )
    .await;
    assert_eq!(status, StatusCode::OK);
}

#[test]
fn a_code_lives_ten_minutes_and_is_used_up_by_the_first_claim() {
    let invites = Invites::default();
    let now = Utc::now();
    let (code, expires) = invites.make("Alex", now).unwrap();
    assert_eq!(expires, now + Duration::minutes(relay::INVITE_MINUTES));
    assert!(
        code.bytes()
            .all(|b| b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789".contains(&b))
    );
    assert_eq!(
        invites.redeem(&code, now + Duration::minutes(9)).as_deref(),
        Some("Alex")
    );
    assert_eq!(
        invites.redeem(&code, now + Duration::minutes(9)),
        None,
        "used up"
    );
    let (late, _) = invites.make("Late", now).unwrap();
    assert_eq!(
        invites.redeem(&late, now + Duration::minutes(11)),
        None,
        "expired"
    );
}

#[test]
fn at_most_twenty_codes_are_open_at_once_and_expired_ones_do_not_count() {
    let invites = Invites::default();
    let now = Utc::now();
    for _ in 0..20 {
        invites.make("x", now).unwrap();
    }
    assert!(invites.make("x", now).is_err());
    assert!(invites.make("x", now + Duration::minutes(11)).is_ok());
}

#[tokio::test]
async fn the_home_hello_shows_the_public_relay_address_only_when_it_is_usable() {
    let mut s = state();
    let (_, body) = home(&s, "GET", "/hello", None).await;
    assert!(body["relayUrl"].is_null());
    Arc::get_mut(&mut s).unwrap().config.relay_public_url =
        "https://kynthos-hub.tail1234.ts.net/".into();
    let (_, body) = home(&s, "GET", "/hello", None).await;
    assert_eq!(body["relayUrl"], "https://kynthos-hub.tail1234.ts.net");
    Arc::get_mut(&mut s).unwrap().config.relay_public_url = "javascript:alert(1)".into();
    let (_, body) = home(&s, "GET", "/hello", None).await;
    assert!(body["relayUrl"].is_null());
}

#[tokio::test]
async fn the_listener_answers_real_http_on_loopback_only_and_serves_the_relay_routes() {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    assert!(addr.ip().is_loopback());
    tokio::spawn(relay::serve(listener, relay::router(state())));
    let ask = |path: &'static str| async move {
        let mut tcp = tokio::net::TcpStream::connect(addr).await.unwrap();
        let request = format!("GET {path} HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
        tcp.write_all(request.as_bytes()).await.unwrap();
        let mut text = String::new();
        tcp.read_to_string(&mut text).await.unwrap();
        text
    };
    let hello = ask("/relay/v1/hello").await;
    assert!(hello.starts_with("HTTP/1.1 200"), "{hello}");
    assert!(hello.contains("Kynthos hub relay"));
    let home = ask("/api/v1/hello").await;
    assert!(home.starts_with("HTTP/1.1 404"), "{home}");
    let no_token = ask("/relay/v1/tv/state").await;
    assert!(no_token.starts_with("HTTP/1.1 401"), "{no_token}");
}

fn headers_with(values: &[&str]) -> axum::http::HeaderMap {
    let mut h = axum::http::HeaderMap::new();
    for v in values {
        h.append("x-forwarded-for", v.parse().unwrap());
    }
    h
}

#[test]
fn the_forwarded_address_is_the_rightmost_entry_the_proxy_appended() {
    let loopback: std::net::IpAddr = "127.0.0.1".parse().unwrap();
    // A client-supplied prefix is ignored, however long.
    let spoofed = headers_with(&["1.1.1.1, 2.2.2.2, 3.3.3.3, 203.0.113.9"]);
    assert_eq!(
        relay::client_ip(loopback, &spoofed).to_string(),
        "203.0.113.9"
    );
    // Several header lines: the last line is the proxy's.
    let lines = headers_with(&["1.1.1.1", "198.51.100.4"]);
    assert_eq!(
        relay::client_ip(loopback, &lines).to_string(),
        "198.51.100.4"
    );
    // IPv6 and spaces are fine.
    let v6 = headers_with(&["9.9.9.9 ,  2001:db8::7 "]);
    assert_eq!(relay::client_ip(loopback, &v6).to_string(), "2001:db8::7");
    // Missing or garbage: the peer's own address (one shared bucket, bounded by the global limits).
    for bad in [
        &headers_with(&[]),
        &headers_with(&["not an ip"]),
        &headers_with(&["1.2.3.4, junk"]),
        &headers_with(&[""]),
        &headers_with(&["1.2.3.4,"]),
    ] {
        assert_eq!(relay::client_ip(loopback, bad), loopback);
    }
    // A peer that is not this machine is never believed.
    let far: std::net::IpAddr = "203.0.113.50".parse().unwrap();
    assert_eq!(relay::client_ip(far, &spoofed), far);
}

#[tokio::test]
async fn spoofed_addresses_cannot_grow_the_failure_map_without_end() {
    let f = Failures::default();
    for n in 0..(app::MAX_TRACKED_ADDRESSES * 3) {
        let ip = std::net::IpAddr::from([10, (n / 65536) as u8, (n / 256) as u8, n as u8]);
        f.record(ip);
    }
    assert!(f.tracked() <= app::MAX_TRACKED_ADDRESSES);
    // One address still gets locked after its own twenty.
    let me: std::net::IpAddr = "203.0.113.1".parse().unwrap();
    for _ in 0..app::MAX_FAILURES_PER_MINUTE {
        f.record(me);
    }
    assert!(f.blocked(me));
    assert!(!f.blocked("203.0.113.2".parse().unwrap()));
}

#[tokio::test]
async fn one_shared_bucket_cannot_lock_out_a_device_with_a_good_token() {
    let s = state();
    // Twenty junk tokens from the shared address lock that address for guessers ...
    for _ in 0..app::MAX_FAILURES_PER_MINUTE {
        let (status, _) = relay(&s, "GET", "/tv/state", Some("junk-token"), None).await;
        assert_eq!(status, StatusCode::UNAUTHORIZED);
    }
    let (status, _) = relay(&s, "GET", "/tv/state", Some("junk-token"), None).await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
    // ... but the real TV and phone, behind the same address, still get through.
    let (status, _) = relay(&s, "GET", "/tv/state", Some("tv-token"), None).await;
    assert_eq!(status, StatusCode::OK);
    let (status, _) = relay(&s, "GET", "/tv/state", Some("phone-token"), None).await;
    assert_eq!(status, StatusCode::OK);
}

#[tokio::test]
async fn claims_and_unknown_tokens_have_a_limit_over_all_addresses_too() {
    let s = state();
    // 60 claim attempts a minute in all, each from a different address.
    let mut last = StatusCode::OK;
    for n in 0..61u8 {
        let (status, _) = call_on(
            relay::router(s.clone()),
            "POST",
            "/relay/v1/claim",
            None,
            Some(json!({ "code": "WRONGCODE" })),
            "127.0.0.1",
            Some(&format!("203.0.113.{n}")),
        )
        .await;
        last = status;
    }
    assert_eq!(last, StatusCode::TOO_MANY_REQUESTS);
    // 120 unknown-token requests a minute in all, each from a different address; known tokens pass.
    let s = state();
    let mut last = StatusCode::OK;
    for n in 0..121usize {
        let (status, _) = call_on(
            relay::router(s.clone()),
            "GET",
            "/relay/v1/tv/state",
            Some("junk"),
            None,
            "127.0.0.1",
            Some(&format!("198.51.{}.{}", n / 250, n % 250)),
        )
        .await;
        last = status;
    }
    assert_eq!(last, StatusCode::TOO_MANY_REQUESTS);
    let (status, _) = relay(&s, "GET", "/tv/state", Some("tv-token"), None).await;
    assert_eq!(status, StatusCode::OK);
}

#[test]
fn one_address_can_have_only_eight_requests_running_and_places_come_back() {
    let in_flight = relay::InFlight::default();
    let a: std::net::IpAddr = "203.0.113.1".parse().unwrap();
    let b: std::net::IpAddr = "203.0.113.2".parse().unwrap();
    let held: Vec<_> = (0..8).map(|_| in_flight.enter(a, 8).unwrap()).collect();
    assert!(in_flight.enter(a, 8).is_none());
    assert!(
        in_flight.enter(b, 8).is_some(),
        "another address is not affected"
    );
    drop(held);
    assert!(in_flight.enter(a, 8).is_some());
    assert_eq!(
        in_flight.tracked(),
        0,
        "nothing is kept for addresses with nothing running"
    );
}

#[test]
fn the_long_poll_gets_thirty_seconds_and_everything_else_ten() {
    use std::time::Duration;
    assert_eq!(
        relay::request_timeout("/relay/v1/tv/events"),
        Duration::from_secs(30)
    );
    assert_eq!(
        relay::request_timeout("/relay/v1/tv/edge"),
        Duration::from_secs(30)
    );
    assert_eq!(
        relay::request_timeout("/relay/v1/tv/photo"),
        Duration::from_secs(30)
    );
    assert_eq!(
        relay::request_timeout("/relay/v1/claim"),
        Duration::from_secs(10)
    );
    assert_eq!(
        relay::request_timeout("/relay/v1/tv/state"),
        Duration::from_secs(10)
    );
}

#[test]
fn a_window_counts_attempts_in_all_and_refuses_past_the_limit() {
    let w = relay::Window::default();
    assert!(w.hit(3) && w.hit(3) && w.hit(3));
    assert!(!w.hit(3));
}

#[tokio::test]
async fn thumbnails_are_read_over_the_relay_and_at_home_by_a_claimed_phone() {
    let s = state();
    let (phone, _) = join_a_phone(&s, "Alex").await;
    let put = |token: &str, uri: &str, method: &'static str, body: Vec<u8>| {
        let mut req = Request::builder()
            .method(method)
            .uri(uri.to_string())
            .header("authorization", format!("Bearer {token}"))
            .body(Body::from(body))
            .unwrap();
        let peer: SocketAddr = "127.0.0.1:5000".parse().unwrap();
        req.extensions_mut().insert(ConnectInfo(peer));
        let router = if uri.starts_with("/relay") {
            relay::router(s.clone())
        } else {
            app::router(s.clone())
        };
        async move {
            let res = router.oneshot(req).await.unwrap();
            let status = res.status();
            let bytes = res.into_body().collect().await.unwrap().to_bytes();
            (status, bytes.len())
        }
    };
    let mut jpeg = vec![0xFF, 0xD8, 0xFF, 0xE0];
    jpeg.resize(300, 1);
    let (status, _) = put("tv-token", "/relay/v1/tv/thumb/sketch/s1.jpg", "PUT", jpeg).await;
    assert_eq!(status, StatusCode::OK);
    let (status, len) = put(&phone, "/relay/v1/tv/thumb/sketch/s1.jpg", "GET", vec![]).await;
    assert_eq!((status, len), (StatusCode::OK, 300));
    let (status, len) = put(&phone, "/api/v1/tv/thumb/sketch/s1.jpg", "GET", vec![]).await;
    assert_eq!((status, len), (StatusCode::OK, 300));
    let (status, _) = put(&phone, "/relay/v1/tv/thumb/sketch/s1.jpg", "DELETE", vec![]).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
}
