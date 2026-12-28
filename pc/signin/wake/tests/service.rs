//! The whole way of a phone, with a pretend PC. Windows itself is never asked.
#![allow(clippy::unwrap_used)]

use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use kynthos_signin_core::trust::{Trust, TrustedPhone};
use kynthos_unlock::proof::{Purpose, message, parse_public_key, test_key::TestKey, to_hex};
use kynthos_wake::rules::{MAX_WRONG_TRIES, Pc, Rules};
use kynthos_wake::store::Store;
use kynthos_wake::web::router;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tower::ServiceExt;

const TOKEN: &str = "a-token";

#[derive(Default)]
struct Fake {
    signed_in: AtomicBool,
    silent: AtomicBool,
    works: AtomicBool,
    passes: AtomicU32,
    result: Mutex<(Option<String>, Option<u64>)>,
}

impl Pc for Fake {
    fn somebody_signed_in(&self) -> Option<bool> {
        let silent = self.silent.load(Ordering::SeqCst);
        (!silent).then(|| self.signed_in.load(Ordering::SeqCst))
    }
    fn needs_new_password(&self) -> bool {
        false
    }
    fn last_result(&self) -> (Option<String>, Option<u64>) {
        self.result.lock().unwrap().clone()
    }
    fn send_pass(&self) -> Result<(), String> {
        self.passes.fetch_add(1, Ordering::SeqCst);
        if self.works.load(Ordering::SeqCst) {
            self.signed_in.store(true, Ordering::SeqCst);
        } else {
            *self.result.lock().unwrap() = (Some("failed 0xC000006E".into()), Some(9));
        }
        Ok(())
    }
    fn wait(&self, _: Duration) {}
}

struct Setup {
    pc: Arc<Fake>,
    rules: Arc<Rules>,
    key: TestKey,
    folder: PathBuf,
}

impl Drop for Setup {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.folder);
    }
}

fn trust(key: &TestKey) -> Trust {
    Trust {
        pc_id: "pc1".into(),
        pc_name: "PC".into(),
        pc_kind: "desktop".into(),
        app_version: "4.2.0".into(),
        port: 47110,
        cert: String::new(),
        cert_key: "5ec4e7".into(),
        away: false,
        phones: vec![TrustedPhone {
            id: "phone1".into(),
            name: "S24".into(),
            token_hash: to_hex(&Sha256::digest(TOKEN)),
            key: parse_public_key(&key.public_hex()).unwrap(),
        }],
    }
}

fn setup() -> Setup {
    static NEXT: AtomicU32 = AtomicU32::new(0);
    let id = NEXT.fetch_add(1, Ordering::SeqCst);
    let folder = std::env::temp_dir().join(format!("kynthos-wake-{}-{id}", std::process::id()));
    std::fs::create_dir_all(&folder).unwrap();
    let (pc, key) = (Arc::new(Fake::default()), TestKey::new());
    pc.works.store(true, Ordering::SeqCst);
    let rules = Rules::new(
        trust(&key),
        pc.clone(),
        Store::new(folder.clone(), folder.clone()),
    )
    .unwrap();
    Setup {
        pc,
        rules: Arc::new(rules),
        key,
        folder,
    }
}

async fn ask(
    rules: &Arc<Rules>,
    how: &str,
    path: &str,
    token: &str,
    body: Value,
) -> (StatusCode, Value) {
    let request = Request::builder()
        .method(how)
        .uri(format!("/api/v1{path}"))
        .header("Authorization", format!("Bearer {token}"))
        .header("Content-Type", "application/json")
        .body(Body::from(body.to_string()))
        .unwrap();
    let answer = router(rules.clone()).oneshot(request).await.unwrap();
    let status = answer.status();
    let bytes = answer.into_body().collect().await.unwrap().to_bytes();
    (
        status,
        serde_json::from_slice(&bytes).unwrap_or(Value::Null),
    )
}

#[tokio::test]
async fn an_allowed_phone_signs_in_once() {
    let s = setup();
    let (_, view) = ask(&s.rules, "GET", "/pc/unlock", TOKEN, Value::Null).await;
    assert_eq!(
        (&view["locked"], &view["allowed"], &view["poweredOn"]),
        (&json!(true), &json!(true), &json!(true))
    );
    let (status, c) = ask(
        &s.rules,
        "POST",
        "/pc/unlock/challenge",
        TOKEN,
        json!({"purpose": "press"}),
    )
    .await;
    assert_eq!(status, StatusCode::OK);
    let challenge = c["challenge"].as_str().unwrap();
    let signature = s
        .key
        .sign(&message("pc1", "phone1", Purpose::Press, challenge));
    let body = json!({"challenge": challenge, "signature": signature});
    let (status, attempt) = ask(&s.rules, "POST", "/pc/unlock", TOKEN, body.clone()).await;
    assert_eq!(
        (status, &attempt["state"]),
        (StatusCode::ACCEPTED, &json!("signingIn"))
    );
    for _ in 0..200 {
        let (_, view) = ask(&s.rules, "GET", "/pc/unlock", TOKEN, Value::Null).await;
        if view["attempt"]["state"] == "unlocked" {
            break;
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
    let (_, view) = ask(&s.rules, "GET", "/pc/unlock", TOKEN, Value::Null).await;
    assert_eq!(
        (&view["attempt"]["state"], &view["locked"]),
        (&json!("unlocked"), &json!(false))
    );
    // The same answer again opens nothing.
    let (status, _) = ask(&s.rules, "POST", "/pc/unlock", TOKEN, body).await;
    assert_eq!(
        (status, s.pc.passes.load(Ordering::SeqCst)),
        (StatusCode::CONFLICT, 1)
    );
}

#[tokio::test]
async fn others_get_nothing() {
    let s = setup();
    for path in ["/status", "/pc/unlock"] {
        let (status, _) = ask(&s.rules, "GET", path, "wrong", Value::Null).await;
        assert_eq!(status, StatusCode::UNAUTHORIZED);
    }
    for (how, path) in [
        ("GET", "/library"),
        ("POST", "/pair"),
        ("POST", "/pc/unlock/lock"),
        ("GET", "/pc/unlock/log"),
    ] {
        let (status, _) = ask(&s.rules, how, path, TOKEN, Value::Null).await;
        assert_eq!(status, StatusCode::NOT_FOUND, "{path}");
    }
    let (_, hello) = ask(&s.rules, "GET", "/hello", "", Value::Null).await;
    assert_eq!(hello["product"], "Kynthos");
    assert!(!hello.to_string().contains("S24") && !hello.to_string().contains("5ec4e7"));
}

#[tokio::test]
async fn a_new_key_is_not_taken() {
    let s = setup();
    let (_, same) = ask(
        &s.rules,
        "POST",
        "/pc/unlock/key",
        TOKEN,
        json!({"publicKey": s.key.public_hex()}),
    )
    .await;
    assert_eq!(same["allowed"], true);
    let other = json!({"publicKey": TestKey::new().public_hex()});
    let (_, new) = ask(&s.rules, "POST", "/pc/unlock/key", TOKEN, other).await;
    assert_eq!(new["allowed"], false);
    let (_, after) = ask(&s.rules, "GET", "/pc/unlock", TOKEN, Value::Null).await;
    assert_eq!(after["allowed"], true);
}

/// Restarting the PC gives nobody new tries.
#[test]
fn wrong_proofs_stop_the_phone_for_good() {
    let s = setup();
    let phone = &s.rules.trust.phones[0];
    for n in 1..=MAX_WRONG_TRIES {
        let c = s
            .rules
            .challenge(phone, Purpose::Press, Instant::now())
            .unwrap();
        let text = message("pc1", "phone1", Purpose::Press, &c.challenge);
        let wrong = TestKey::new().sign(&text);
        let code = s
            .rules
            .accept(phone, &c.challenge, &wrong, Instant::now())
            .unwrap_err()
            .code;
        assert_eq!(
            code,
            if n == MAX_WRONG_TRIES {
                "stopped"
            } else {
                "bad_proof"
            }
        );
    }
    let log = kynthos_signin_core::events::read(&s.folder);
    assert_eq!(log.len(), MAX_WRONG_TRIES as usize);
    assert_eq!(log[0].kind, kynthos_signin_core::events::Kind::Stopped);
    let again = Rules::new(
        trust(&s.key),
        s.pc.clone(),
        Store::new(s.folder.clone(), s.folder.clone()),
    )
    .unwrap();
    let refused = again.challenge(phone, Purpose::Press, Instant::now());
    assert_eq!(refused.unwrap_err().code, "stopped");
    assert_eq!(s.pc.passes.load(Ordering::SeqCst), 0);
    std::fs::write(s.folder.join("wrong-tries.json"), "{").unwrap();
    assert!(
        Rules::new(
            trust(&s.key),
            s.pc.clone(),
            Store::new(s.folder.clone(), s.folder.clone())
        )
        .is_err()
    );
}

#[test]
fn old_challenges_and_a_signed_in_pc_are_refused() {
    let s = setup();
    let (phone, start) = (&s.rules.trust.phones[0], Instant::now());
    let c = s.rules.challenge(phone, Purpose::Wake, start).unwrap();
    let signature = s
        .key
        .sign(&message("pc1", "phone1", Purpose::Wake, &c.challenge));
    let late = start + Duration::from_secs(31);
    let refused = s.rules.accept(phone, &c.challenge, &signature, late);
    assert_eq!(refused.unwrap_err().code, "challenge_expired");
    let c = s.rules.challenge(phone, Purpose::Press, start).unwrap();
    let signature = s
        .key
        .sign(&message("pc1", "phone1", Purpose::Press, &c.challenge));
    s.pc.signed_in.store(true, Ordering::SeqCst);
    let refused = s.rules.accept(phone, &c.challenge, &signature, start);
    assert_eq!(refused.unwrap_err().code, "signed_in");
}

#[test]
fn a_failed_sign_in_is_told_and_not_tried_again() {
    let s = setup();
    s.pc.works.store(false, Ordering::SeqCst);
    let phone = &s.rules.trust.phones[0];
    let c = s
        .rules
        .challenge(phone, Purpose::Press, Instant::now())
        .unwrap();
    let signature = s
        .key
        .sign(&message("pc1", "phone1", Purpose::Press, &c.challenge));
    let attempt = s
        .rules
        .accept(phone, &c.challenge, &signature, Instant::now())
        .unwrap();
    s.rules.run(&attempt);
    let text = s.rules.view(phone).attempt.unwrap().message;
    assert!(text.contains("Sign in on the PC once"), "{text}");
    assert_eq!(s.pc.passes.load(Ordering::SeqCst), 1);
}

/// Over a real connection: TLS with the known certificate works, plain text on a home address gets nothing.
#[tokio::test]
async fn a_home_address_speaks_only_tls() {
    use kynthos_wake::net::Place;
    use kynthos_wake::server::{serve, tls_from};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    let s = setup();
    let pair = rcgen::KeyPair::generate().unwrap();
    let cert = rcgen::CertificateParams::new(vec!["kynthos.local".to_owned()])
        .unwrap()
        .self_signed(&pair)
        .unwrap();
    let tls = tls_from(&to_hex(cert.der()), &to_hex(&pair.serialize_der())).unwrap();
    assert!(tls_from("zz", "").is_err());
    let Some(ip) = if_addrs::get_if_addrs()
        .unwrap()
        .into_iter()
        .find_map(|a| match a.ip() {
            std::net::IpAddr::V4(ip) if ip.is_private() => Some(ip),
            _ => None,
        })
    else {
        return; // no network on this PC
    };
    let listener = tokio::net::TcpListener::bind((ip, 0)).await.unwrap();
    let at = listener.local_addr().unwrap();
    let room = Arc::new(tokio::sync::Semaphore::new(4));
    let task = tokio::spawn(serve(
        listener,
        Place::Home(ip),
        tls,
        router(s.rules.clone()),
        room,
    ));
    let ask = b"GET /api/v1/hello HTTP/1.1\r\nHost: pc\r\nConnection: close\r\n\r\n";

    let mut plain = tokio::net::TcpStream::connect(at).await.unwrap();
    plain.write_all(ask).await.unwrap();
    let mut got = Vec::new();
    let _ = plain.read_to_end(&mut got).await;
    assert!(!String::from_utf8_lossy(&got).contains("Kynthos"));

    let mut roots = tokio_rustls::rustls::RootCertStore::empty();
    roots.add(cert.der().clone()).unwrap();
    let provider = kynthos_wake::server::crypto();
    let client = tokio_rustls::rustls::ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .unwrap()
        .with_root_certificates(roots)
        .with_no_client_auth();
    let tcp = tokio::net::TcpStream::connect(at).await.unwrap();
    let mut safe = tokio_rustls::TlsConnector::from(Arc::new(client))
        .connect("kynthos.local".try_into().unwrap(), tcp)
        .await
        .unwrap();
    safe.write_all(ask).await.unwrap();
    let mut got = Vec::new();
    let _ = safe.read_to_end(&mut got).await;
    assert!(String::from_utf8_lossy(&got).contains("\"product\":\"Kynthos\""));
    task.abort();
}

/// Early in a start Windows cannot say who is signed in: that is neither "open" nor a reason to stop.
#[tokio::test]
async fn an_unsure_windows_opens_nothing_and_ends_nothing() {
    let s = setup();
    s.pc.silent.store(true, Ordering::SeqCst);
    let phone = &s.rules.trust.phones[0];
    let view = s.rules.view(phone);
    assert_eq!((view.locked, view.powered_on), (None, false));
    let refused = s.rules.challenge(phone, Purpose::Press, Instant::now());
    assert_eq!(refused.unwrap_err().code, "not_ready");

    let pair = rcgen::KeyPair::generate().unwrap();
    let cert = rcgen::CertificateParams::new(vec!["kynthos.local".to_owned()])
        .unwrap()
        .self_signed(&pair)
        .unwrap();
    let mut list = trust(&s.key);
    list.cert = to_hex(cert.der());
    list.cert_key = to_hex(&pair.serialize_der());
    list.port = 0; // any free port
    let store = Store::new(s.folder.clone(), s.folder.clone());
    let rules = Arc::new(Rules::new(list, s.pc.clone(), store).unwrap());
    let stop = Arc::new(AtomicBool::new(false));
    let task = tokio::spawn(kynthos_wake::server::run(
        rules.clone(),
        router(rules),
        stop.clone(),
    ));
    tokio::time::sleep(Duration::from_secs(7)).await;
    assert!(!task.is_finished(), "it gave up");
    stop.store(true, Ordering::SeqCst);
    assert!(
        tokio::time::timeout(Duration::from_secs(5), task)
            .await
            .unwrap()
            .unwrap()
            .is_ok()
    );
}
