//! Route tests: the hub's router driven in memory.

use crate::app::{ADMIN_HEADER, Failures, HubState, MAX_FAILURES_PER_MINUTE, Shared, router};
use crate::config::HubConfig;
use crate::pc::PcStatus;
use crate::store::HubDevices;
use crate::store::tests::device;
use axum::body::Body;
use axum::extract::ConnectInfo;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use kynthos_hub_core::devices::DeviceRole;
use kynthos_hub_core::pc_info::PcInfo;
use kynthos_hub_core::tv_channel::TvChannel;
use serde_json::{Value, json};
use std::net::SocketAddr;
use std::sync::Arc;
use tower::ServiceExt;

const ADMIN: &str = "test-admin-secret";

fn state() -> Shared {
    let mut devices = HubDevices::default();
    devices
        .replace(vec![
            device("p1", "phone-token", DeviceRole::Phone),
            device("t1", "tv-token", DeviceRole::Tv),
        ])
        .unwrap();
    Arc::new(HubState {
        config: HubConfig::default(),
        builds: std::env::temp_dir().join("kynthos-hub-no-builds"),
        tv: Arc::new(TvChannel::default()),
        devices: tokio::sync::Mutex::new(devices),
        relay_devices: tokio::sync::Mutex::new(HubDevices::default()),
        invites: crate::relay::Invites::default(),
        admin_secret: ADMIN.to_string(),
        fingerprint: "ab".repeat(32),
        pc: PcStatus::default(),
        pc_info: std::sync::Mutex::new(PcInfo::default()),
        pc_info_path: std::env::temp_dir()
            .join(format!("kynthos-hub-pcinfo-{}.json", rand::random::<u32>())),
        failures: Failures::default(),
    })
}

async fn call(
    state: &Shared,
    method: &str,
    path: &str,
    token: Option<&str>,
    admin: Option<&str>,
    body: Option<Value>,
) -> (StatusCode, Value) {
    let mut req = Request::builder()
        .method(method)
        .uri(format!("/api/v1{path}"))
        .header("content-type", "application/json");
    if let Some(t) = token {
        req = req.header("authorization", format!("Bearer {t}"));
    }
    if let Some(a) = admin {
        req = req.header(ADMIN_HEADER, a);
    }
    let body = body.map_or_else(Body::empty, |b| Body::from(b.to_string()));
    let mut req = req.body(body).unwrap();
    let peer: SocketAddr = "127.0.0.1:5000".parse().unwrap();
    req.extensions_mut().insert(ConnectInfo(peer));
    let res = router(state.clone()).oneshot(req).await.unwrap();
    let status = res.status();
    let bytes = res.into_body().collect().await.unwrap().to_bytes();
    (
        status,
        serde_json::from_slice(&bytes).unwrap_or(Value::Null),
    )
}

#[tokio::test]
async fn hello_is_public_and_says_it_is_a_hub() {
    let (status, body) = call(&state(), "GET", "/hello", None, None, None).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["role"], "hub");
    assert_eq!(body["name"], "Kynthos hub");
    assert_eq!(body["fp"], "ab".repeat(32));
    assert!(body["version"].is_string());
}

#[tokio::test]
async fn everything_else_needs_a_paired_token() {
    let s = state();
    for path in [
        "/tv/state",
        "/tv/wall",
        "/kynthos/latest?abi=arm64-v8a",
        "/pc/status",
    ] {
        let (status, _) = call(&s, "GET", path, None, None, None).await;
        assert_eq!(status, StatusCode::UNAUTHORIZED, "{path}");
        let (status, _) = call(&s, "GET", path, Some("nope"), None, None).await;
        assert_eq!(status, StatusCode::UNAUTHORIZED, "{path}");
    }
}

#[tokio::test]
async fn a_phone_sends_an_event_and_only_a_phone_may() {
    let s = state();
    let event = json!({ "kind": "message.show", "data": { "text": "hi" } });
    let phone = Some("phone-token");
    let (status, body) = call(&s, "POST", "/tv/event", phone, None, Some(event.clone())).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["id"], 1);
    let tv = Some("tv-token");
    let (status, _) = call(&s, "POST", "/tv/event", tv, None, Some(event)).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
}

#[tokio::test]
async fn the_tv_reads_its_events_and_shares_state_and_wall() {
    let s = state();
    let (phone, tv) = (Some("phone-token"), Some("tv-token"));
    let event = json!({ "kind": "message.show", "data": { "text": "hi" } });
    call(&s, "POST", "/tv/event", phone, None, Some(event)).await;
    let (status, body) = call(&s, "GET", "/tv/events?after=0", tv, None, None).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body[0]["kind"], "message.show");
    assert_eq!(body[0]["data"]["text"], "hi");
    let (status, _) = call(
        &s,
        "PUT",
        "/tv/state",
        tv,
        None,
        Some(json!({ "volume": 12 })),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let (_, got) = call(&s, "GET", "/tv/state", phone, None, None).await;
    assert_eq!(got["state"]["volume"], 12);
    let wall = json!({ "notes": [] });
    let (status, _) = call(&s, "PUT", "/tv/wall", tv, None, Some(wall)).await;
    assert_eq!(status, StatusCode::OK);
    let (status, _) = call(&s, "PUT", "/tv/wall", phone, None, Some(json!({}))).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
}

#[tokio::test]
async fn no_published_build_is_a_clean_404() {
    let path = "/kynthos/latest?abi=arm64-v8a";
    let (status, body) = call(&state(), "GET", path, Some("phone-token"), None, None).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    assert!(body["error"].is_string());
}

#[tokio::test]
async fn a_published_build_is_served() {
    let dir = std::env::temp_dir().join(format!("kynthos-hub-builds-{}", rand::random::<u32>()));
    std::fs::create_dir_all(&dir).unwrap();
    let manifest = json!({
        "version_code": 7, "version_name": "7", "notes": "n",
        "files": { "arm64-v8a": { "file": "Kynthos-arm64-v8a.apk", "size_bytes": 3 } }
    });
    std::fs::write(dir.join("kynthos-latest.json"), manifest.to_string()).unwrap();
    std::fs::write(dir.join("Kynthos-arm64-v8a.apk"), b"apk").unwrap();
    let s = state();
    let s = Arc::new(HubState {
        builds: dir,
        config: s.config.clone(),
        tv: s.tv.clone(),
        devices: tokio::sync::Mutex::new(HubDevices::default()),
        relay_devices: tokio::sync::Mutex::new(HubDevices::default()),
        invites: crate::relay::Invites::default(),
        admin_secret: ADMIN.to_string(),
        fingerprint: String::new(),
        pc: PcStatus::default(),
        pc_info: std::sync::Mutex::new(PcInfo::default()),
        pc_info_path: std::env::temp_dir()
            .join(format!("kynthos-hub-pcinfo-{}.json", rand::random::<u32>())),
        failures: Failures::default(),
    });
    s.devices
        .lock()
        .await
        .replace(vec![device("p1", "phone-token", DeviceRole::Phone)])
        .unwrap();
    let phone = Some("phone-token");
    let (status, body) = call(
        &s,
        "GET",
        "/kynthos/latest?abi=arm64-v8a",
        phone,
        None,
        None,
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["version_code"], 7);
    let req = Request::builder()
        .uri("/api/v1/kynthos/apk?abi=arm64-v8a")
        .header("authorization", "Bearer phone-token")
        .body(Body::empty())
        .unwrap();
    let res = router(s.clone()).oneshot(req).await.unwrap();
    assert_eq!(res.status(), StatusCode::OK);
    let bytes = res.into_body().collect().await.unwrap().to_bytes();
    assert_eq!(&bytes[..], b"apk");
}

#[tokio::test]
async fn the_pc_is_asleep_when_nothing_is_set_up_and_wake_needs_a_mac() {
    let s = state();
    let (status, body) = call(&s, "GET", "/pc/status", Some("phone-token"), None, None).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["awake"], false);
    assert!(body["checked_at"].is_string());
    let (status, _) = call(&s, "POST", "/pc/wake", Some("tv-token"), None, None).await;
    assert_eq!(status, StatusCode::SERVICE_UNAVAILABLE);
    let (status, _) = call(&s, "POST", "/pc/wake", Some("phone-token"), None, None).await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
}

#[tokio::test]
async fn a_hand_over_teaches_the_hub_how_to_wake_the_pc_and_it_survives_a_restart() {
    let s = state();
    let body = json!({
        "devices": [device("n1", "new-token", DeviceRole::Phone)],
        "pc": {
            "macs": ["aa-bb-cc-dd-ee-01", "not a mac"],
            "addresses": ["192.168.1.50", "junk"],
            "broadcasts": ["192.168.1.255"],
            "hello_urls": ["http://127.0.0.1:1/api/v1/hello", "ftp://nope"]
        }
    });
    let (status, _) = call(&s, "POST", "/hub/devices", None, Some(ADMIN), Some(body)).await;
    assert_eq!(status, StatusCode::OK);
    let info = s.pc_info();
    assert_eq!(info.macs, ["AA:BB:CC:DD:EE:01"]);
    assert_eq!(info.addresses, ["192.168.1.50"]);
    assert_eq!(info.hello_urls, ["http://127.0.0.1:1/api/v1/hello"]);
    // Nothing answers on that URL: still asleep, but wake is now configured (no 503).
    let (_, body) = call(&s, "GET", "/pc/status", Some("new-token"), None, None).await;
    assert_eq!(body["awake"], false);
    let (status, out) = call(&s, "POST", "/pc/wake", Some("new-token"), None, None).await;
    // A machine with no network cannot send the packet (502); the point is that it is no 503.
    assert!(
        status == StatusCode::OK || status == StatusCode::BAD_GATEWAY,
        "{status} {out}"
    );
    // A restart reads the saved info back.
    assert_eq!(crate::app::load_pc_info(&s.pc_info_path), info);
}

#[tokio::test]
async fn a_hand_over_without_pc_info_keeps_what_the_hub_knew() {
    let s = state();
    let first = json!({ "devices": [], "pc": { "macs": ["aa:bb:cc:dd:ee:01"] } });
    call(&s, "POST", "/hub/devices", None, Some(ADMIN), Some(first)).await;
    let (status, _) = call(
        &s,
        "POST",
        "/hub/devices",
        None,
        Some(ADMIN),
        Some(json!({ "devices": [] })),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(s.pc_info().macs, ["AA:BB:CC:DD:EE:01"]);
    // An explicit pc object replaces it, even with empty lists (the PC can clear stale cards)...
    let replaced = json!({ "devices": [], "pc": { "macs": ["aa:bb:cc:dd:ee:02"], "addresses": ["192.168.1.14"] } });
    call(
        &s,
        "POST",
        "/hub/devices",
        None,
        Some(ADMIN),
        Some(replaced),
    )
    .await;
    assert_eq!(s.pc_info().macs, ["AA:BB:CC:DD:EE:02"]);
    assert_eq!(s.pc_info().addresses, ["192.168.1.14"]);
    let cleared = json!({ "devices": [], "pc": {} });
    call(&s, "POST", "/hub/devices", None, Some(ADMIN), Some(cleared)).await;
    assert!(s.pc_info().is_empty());
    assert!(
        crate::app::load_pc_info(&s.pc_info_path).is_empty(),
        "the empty answer is saved too"
    );
    // ... and only a hand-over with no pc key at all keeps what is stored.
    let again = json!({ "devices": [], "pc": { "macs": ["aa:bb:cc:dd:ee:03"] } });
    call(&s, "POST", "/hub/devices", None, Some(ADMIN), Some(again)).await;
    call(
        &s,
        "POST",
        "/hub/devices",
        None,
        Some(ADMIN),
        Some(json!({ "devices": [] })),
    )
    .await;
    assert_eq!(s.pc_info().macs, ["AA:BB:CC:DD:EE:03"]);
}
#[tokio::test]
async fn a_hand_over_needs_the_admin_secret_and_replaces_the_devices() {
    let s = state();
    let body = json!({ "devices": [device("n1", "new-token", DeviceRole::Phone)] });
    let (status, _) = call(&s, "POST", "/hub/devices", None, None, Some(body.clone())).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, _) = call(
        &s,
        "POST",
        "/hub/devices",
        Some("phone-token"),
        Some("wrong"),
        Some(body.clone()),
    )
    .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, out) = call(&s, "POST", "/hub/devices", None, Some(ADMIN), Some(body)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(out["devices"], 1);
    let (status, _) = call(&s, "GET", "/tv/state", Some("phone-token"), None, None).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    let (status, _) = call(&s, "GET", "/tv/state", Some("new-token"), None, None).await;
    assert_eq!(status, StatusCode::OK);
}

#[tokio::test]
async fn a_hand_over_can_carry_the_wall_and_refuses_a_bad_one() {
    let s = state();
    let ok = json!({ "devices": [], "wall": { "notes": ["milk"] } });
    let (status, _) = call(&s, "POST", "/hub/devices", None, Some(ADMIN), Some(ok)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(s.tv.wall()["wall"]["notes"][0], "milk");
    // The hub's own wall is the newer copy: a later hand-over does not overwrite it...
    let older = json!({ "devices": [], "wall": { "notes": ["old"] } });
    let (status, _) = call(&s, "POST", "/hub/devices", None, Some(ADMIN), Some(older)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(s.tv.wall()["wall"]["notes"][0], "milk");
    // ...unless it says so, and then a wall the channel refuses is a 400.
    let bad = json!({ "devices": [], "wall": "not an object", "replace_wall": true });
    let (status, _) = call(&s, "POST", "/hub/devices", None, Some(ADMIN), Some(bad)).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    let newer = json!({ "devices": [], "wall": { "notes": ["new"] }, "replace_wall": true });
    let (status, _) = call(&s, "POST", "/hub/devices", None, Some(ADMIN), Some(newer)).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(s.tv.wall()["wall"]["notes"][0], "new");
}

#[tokio::test]
async fn a_hand_over_without_token_hashes_is_refused() {
    let s = state();
    let one = json!({ "id": "x", "name": "X", "paired_at": "2026-11-01T00:00:00Z" });
    let body = json!({ "devices": [one] });
    let (status, _) = call(&s, "POST", "/hub/devices", None, Some(ADMIN), Some(body)).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    let (status, _) = call(&s, "GET", "/tv/state", Some("phone-token"), None, None).await;
    assert_eq!(status, StatusCode::OK);
}

#[tokio::test]
async fn too_many_wrong_tokens_lock_the_address_out() {
    let s = state();
    for _ in 0..MAX_FAILURES_PER_MINUTE {
        let (status, _) = call(&s, "GET", "/tv/state", Some("bad"), None, None).await;
        assert_eq!(status, StatusCode::UNAUTHORIZED);
    }
    let (status, _) = call(&s, "GET", "/tv/state", Some("phone-token"), None, None).await;
    assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
}

/// A call with raw bytes, answering the status and the content type.
async fn raw_call(
    router: axum::Router,
    method: &str,
    uri: &str,
    token: &str,
    body: Vec<u8>,
) -> (StatusCode, Option<String>, Vec<u8>) {
    let mut req = Request::builder()
        .method(method)
        .uri(uri)
        .header("authorization", format!("Bearer {token}"))
        .body(Body::from(body))
        .unwrap();
    let peer: SocketAddr = "127.0.0.1:5000".parse().unwrap();
    req.extensions_mut().insert(ConnectInfo(peer));
    let res = router.oneshot(req).await.unwrap();
    let status = res.status();
    let kind = res
        .headers()
        .get("content-type")
        .and_then(|v| v.to_str().ok())
        .map(str::to_string);
    let bytes = res.into_body().collect().await.unwrap().to_bytes();
    (status, kind, bytes.to_vec())
}

fn small_jpeg(len: usize) -> Vec<u8> {
    let mut v = vec![0xFF, 0xD8, 0xFF, 0xE0];
    v.resize(len, 9);
    v
}

#[tokio::test]
async fn the_tv_puts_a_thumbnail_phones_read_it_and_only_the_tv_changes_it() {
    let s = state();
    let uri = "/api/v1/tv/thumb/album/1.jpg";
    let (status, ..) = raw_call(router(s.clone()), "PUT", uri, "tv-token", small_jpeg(500)).await;
    assert_eq!(status, StatusCode::OK);
    let (status, kind, bytes) =
        raw_call(router(s.clone()), "GET", uri, "phone-token", Vec::new()).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(kind.as_deref(), Some("image/jpeg"));
    assert_eq!(bytes.len(), 500);
    // A phone cannot put or delete.
    let (status, ..) = raw_call(router(s.clone()), "PUT", uri, "phone-token", small_jpeg(10)).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    let (status, ..) = raw_call(router(s.clone()), "DELETE", uri, "phone-token", vec![]).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    // No token, no picture.
    let (status, ..) = raw_call(router(s.clone()), "GET", uri, "nope", vec![]).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    // The TV removes it.
    let (status, ..) = raw_call(router(s.clone()), "DELETE", uri, "tv-token", vec![]).await;
    assert_eq!(status, StatusCode::OK);
    let (status, ..) = raw_call(router(s.clone()), "GET", uri, "phone-token", vec![]).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn a_thumbnail_route_refuses_bad_kinds_refs_pictures_and_big_bodies() {
    let s = state();
    let put = |uri: &'static str, body: Vec<u8>| {
        let s = s.clone();
        async move { raw_call(router(s), "PUT", uri, "tv-token", body).await.0 }
    };
    assert_eq!(
        put("/api/v1/tv/thumb/game/1.jpg", small_jpeg(10)).await,
        StatusCode::BAD_REQUEST
    );
    assert_eq!(
        put("/api/v1/tv/thumb/album/.hidden", small_jpeg(10)).await,
        StatusCode::BAD_REQUEST
    );
    assert_eq!(
        put("/api/v1/tv/thumb/album/a.jpg", b"not a picture".to_vec()).await,
        StatusCode::BAD_REQUEST
    );
    assert_eq!(
        put("/api/v1/tv/thumb/album/a.jpg", small_jpeg(41 * 1024)).await,
        StatusCode::PAYLOAD_TOO_LARGE
    );
    assert_eq!(
        put("/api/v1/tv/thumb/album/a.jpg", small_jpeg(100 * 1024)).await,
        StatusCode::PAYLOAD_TOO_LARGE
    );
}
