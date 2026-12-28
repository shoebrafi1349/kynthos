//! What phones call. Every route needs a paired phone's token, and a TV gets none of them.
//!
//! - `GET  /pc/unlock`            how things stand for this phone, and how its last try went
//! - `POST /pc/unlock/key`        `{"publicKey": hex}`
//! - `POST /pc/unlock/challenge`  `{"purpose": "wake" | "press"}`
//! - `POST /pc/unlock`            `{"challenge", "signature"}`: `202` and the try; then ask the first route
//! - `POST /pc/unlock/woke`       `{"gotHome": bool}`: the phone woke the PC and does not unlock it
//! - `POST /pc/unlock/lock`       Lock now
//! - `GET  /pc/unlock/log`        the unlock log
//!
//! A refusal is `{"error": plain words, "code": short code}`.

use super::engine::{Attempt, ChallengeView, Engine, PhoneView, Refusal};
use super::proof::Purpose;
use super::store::LogEntry;
use crate::auth::PairedDevice;
use axum::{
    Extension, Json, Router,
    extract::State,
    http::StatusCode,
    response::{IntoResponse, Response},
    routing::{get, post},
};
use serde::Deserialize;
use std::sync::Arc;
use std::time::Instant;

type Phone = Extension<PairedDevice>;
type Rules = State<Arc<Engine>>;

impl IntoResponse for Refusal {
    fn into_response(self) -> Response {
        let body = serde_json::json!({ "error": self.text, "code": self.code });
        (self.status, Json(body)).into_response()
    }
}

/// The engine asks Windows, which can block, so it never runs on the server's own threads.
async fn off_thread<T: Send + 'static>(
    work: impl FnOnce() -> Result<T, Refusal> + Send + 'static,
) -> Result<T, Refusal> {
    tokio::task::spawn_blocking(work).await.unwrap_or_else(|e| {
        tracing::error!("wake and unlock stopped: {e}");
        Err(Refusal {
            status: StatusCode::INTERNAL_SERVER_ERROR,
            code: "failed",
            text: "Something went wrong on the PC".into(),
        })
    })
}

async fn view(State(engine): Rules, Extension(phone): Phone) -> Result<Json<PhoneView>, Refusal> {
    off_thread(move || Ok(Json(engine.phone_view(&phone)))).await
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct KeyBody {
    public_key: String,
}

async fn key(
    State(engine): Rules,
    Extension(phone): Phone,
    Json(body): Json<KeyBody>,
) -> Result<Json<PhoneView>, Refusal> {
    off_thread(move || {
        engine.register_key(&phone, &body.public_key, Instant::now())?;
        Ok(Json(engine.phone_view(&phone)))
    })
    .await
}

#[derive(Deserialize)]
struct ChallengeBody {
    purpose: Purpose,
}

async fn challenge(
    State(engine): Rules,
    Extension(phone): Phone,
    Json(body): Json<ChallengeBody>,
) -> Result<Json<ChallengeView>, Refusal> {
    off_thread(move || {
        engine
            .challenge(&phone, body.purpose, Instant::now())
            .map(Json)
    })
    .await
}

#[derive(Deserialize)]
struct UnlockBody {
    challenge: String,
    signature: String,
}

async fn unlock(
    State(engine): Rules,
    Extension(phone): Phone,
    Json(body): Json<UnlockBody>,
) -> Result<(StatusCode, Json<Attempt>), Refusal> {
    off_thread(move || {
        let (attempt, purpose) =
            engine.accept(&phone, &body.challenge, &body.signature, Instant::now())?;
        let shown = attempt.clone();
        // Watching Windows takes up to two minutes; the phone asks how it goes.
        tokio::task::spawn_blocking(move || engine.run(&attempt, purpose, &phone.name));
        Ok((StatusCode::ACCEPTED, Json(shown)))
    })
    .await
}

#[derive(Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct WokeBody {
    got_home: bool,
}

async fn woke(
    State(engine): Rules,
    Extension(phone): Phone,
    Json(body): Json<WokeBody>,
) -> Result<Json<serde_json::Value>, Refusal> {
    off_thread(move || {
        let noted = engine.note_wake(&phone, body.got_home, Instant::now());
        Ok(Json(serde_json::json!({ "noted": noted })))
    })
    .await
}

async fn lock(State(engine): Rules, Extension(phone): Phone) -> Result<Json<PhoneView>, Refusal> {
    off_thread(move || {
        engine.lock_from_phone(&phone)?;
        Ok(Json(engine.phone_view(&phone)))
    })
    .await
}

async fn log(State(engine): Rules) -> Json<Vec<LogEntry>> {
    Json(engine.log())
}

pub fn routes() -> Router<Arc<Engine>> {
    Router::new()
        .route("/pc/unlock", get(view).post(unlock))
        .route("/pc/unlock/key", post(key))
        .route("/pc/unlock/challenge", post(challenge))
        .route("/pc/unlock/woke", post(woke))
        .route("/pc/unlock/lock", post(lock))
        .route("/pc/unlock/log", get(log))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::auth::{DeviceRole, DeviceStore};
    use crate::wake_unlock::machine::{Machine, SignIn};
    use crate::wake_unlock::store::Files;
    use axum::{body::Body, http::Request, middleware};
    use chrono::Utc;
    use http_body_util::BodyExt;
    use std::time::Duration;
    use tokio::sync::Mutex;
    use tower::ServiceExt;

    /// Set up and locked, and it must never be asked to do anything.
    struct Untouched;
    impl Machine for Untouched {
        fn sign_in(&self) -> SignIn {
            SignIn {
                installed: true,
                ..SignIn::default()
            }
        }
        fn send_pass(&self) -> Result<(), String> {
            panic!("no pass may be sent")
        }
        fn locked(&self) -> Option<bool> {
            Some(true)
        }
        fn lock(&self) -> Result<(), String> {
            panic!("nothing may lock")
        }
        fn since_wake(&self) -> Option<Duration> {
            Some(Duration::ZERO)
        }
        fn wait(&self, _: Duration) {}
        fn folder_problem(&self) -> Option<String> {
            None
        }
    }

    async fn call(app: &Router, method: &str, path: &str, token: &str) -> (u16, String) {
        let request = Request::builder()
            .method(method)
            .uri(path)
            .header("authorization", format!("Bearer {token}"))
            .header("content-type", "application/json")
            .body(Body::from(
                r#"{"publicKey":"00","purpose":"press","challenge":"00","signature":"00"}"#,
            ))
            .unwrap();
        let answer = app.clone().oneshot(request).await.unwrap();
        let status = answer.status().as_u16();
        let body = answer.into_body().collect().await.unwrap().to_bytes();
        (status, String::from_utf8_lossy(&body).into_owned())
    }

    #[tokio::test]
    async fn a_token_alone_unlocks_nothing_and_a_tv_sees_nothing() {
        let mut devices = DeviceStore::default();
        let (_, phone) = devices.add_device("Phone", DeviceRole::Phone, "local", None, Utc::now());
        let (_, tv) = devices.add_device("TV", DeviceRole::Tv, "local", None, Utc::now());
        let engine = Arc::new(Engine::new(
            "pc1".into(),
            Arc::new(Untouched),
            Files::default(),
        ));
        let app = routes()
            .with_state(engine)
            .route_layer(middleware::from_fn_with_state(
                Arc::new(Mutex::new(devices)),
                crate::routes::require_token,
            ));
        let all = [
            ("GET", "/pc/unlock"),
            ("POST", "/pc/unlock"),
            ("POST", "/pc/unlock/key"),
            ("POST", "/pc/unlock/challenge"),
            ("POST", "/pc/unlock/woke"),
            ("POST", "/pc/unlock/lock"),
            ("GET", "/pc/unlock/log"),
        ];
        for (method, path) in all {
            assert_eq!(call(&app, method, path, "nobody").await.0, 401, "{path}");
            assert_eq!(call(&app, method, path, &tv).await.0, 403, "{path}");
        }
        for path in ["/pc/unlock", "/pc/unlock/challenge", "/pc/unlock/lock"] {
            let (status, body) = call(&app, "POST", path, &phone).await;
            assert_eq!(status, 403, "{path}");
            assert!(body.contains("not_allowed"), "{body}");
        }
        let (status, body) = call(&app, "GET", "/pc/unlock", &phone).await;
        assert_eq!(status, 200);
        assert!(body.contains(r#""allowed":false"#), "{body}");
    }
}
