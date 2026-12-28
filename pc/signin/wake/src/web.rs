//! What a phone can ask before the first sign-in. Five paths, and everything else is 404.

use crate::rules::{Refusal, Rules};
use axum::extract::{DefaultBodyLimit, Request, State};
use axum::http::{HeaderMap, StatusCode, header};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Extension, Json, Router, middleware};
use kynthos_signin_core::trust::TrustedPhone;
use kynthos_unlock::proof::Purpose;
use serde::Deserialize;
use serde_json::{Value, json};
use std::sync::Arc;
use std::time::Instant;

const MAX_BODY: usize = 4 * 1024;

type Phone = Extension<TrustedPhone>;
type Shared = State<Arc<Rules>>;

impl IntoResponse for Refusal {
    fn into_response(self) -> Response {
        let status = StatusCode::from_u16(self.status).unwrap_or(StatusCode::FORBIDDEN);
        let body = json!({ "error": self.text, "code": self.code });
        (status, Json(body)).into_response()
    }
}

/// Windows can be slow to answer, so nothing that asks it runs on the server's own threads.
async fn off_thread<T: IntoResponse + Send + 'static>(
    work: impl FnOnce() -> T + Send + 'static,
) -> Response {
    match tokio::task::spawn_blocking(work).await {
        Ok(answer) => answer.into_response(),
        Err(_) => StatusCode::INTERNAL_SERVER_ERROR.into_response(),
    }
}

fn token_of(headers: &HeaderMap) -> Option<&str> {
    let value = headers.get(header::AUTHORIZATION)?.to_str().ok()?;
    value.strip_prefix("Bearer ")
}

async fn only_trusted(
    State(rules): Shared,
    mut request: Request,
    next: middleware::Next,
) -> Response {
    let phone = token_of(request.headers()).and_then(|token| rules.phone_of(token));
    let Some(phone) = phone.cloned() else {
        let body = json!({ "error": "Not paired" });
        return (StatusCode::UNAUTHORIZED, Json(body)).into_response();
    };
    request.extensions_mut().insert(phone);
    next.run(request).await
}

async fn hello(State(rules): Shared) -> Json<Value> {
    let t = &rules.trust;
    Json(json!({
        "product": "Kynthos", "version": t.app_version, "host_name": t.pc_name, "host_id": t.pc_id,
        "hostId": t.pc_id, "pc_id": t.pc_id, "pc_name": t.pc_name, "kind": t.pc_kind,
        "api_port": t.port, "api_path": "/api/v1",
    }))
}

async fn status(State(rules): Shared) -> Json<Value> {
    let t = &rules.trust;
    Json(json!({
        "app_version": t.app_version, "apollo_reachable": false, "host_name": t.pc_name,
        "pc_id": t.pc_id, "pc_name": t.pc_name, "kind": t.pc_kind,
    }))
}

async fn view(State(rules): Shared, Extension(phone): Phone) -> Response {
    off_thread(move || Json(rules.view(&phone))).await
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct KeyBody {
    public_key: String,
}

async fn key(State(rules): Shared, Extension(phone): Phone, Json(body): Json<KeyBody>) -> Response {
    off_thread(move || Json(rules.knows_key(&phone, &body.public_key))).await
}

#[derive(Deserialize)]
struct ChallengeBody {
    purpose: Purpose,
}

async fn challenge(
    State(rules): Shared,
    Extension(phone): Phone,
    Json(body): Json<ChallengeBody>,
) -> Response {
    off_thread(move || {
        rules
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
    State(rules): Shared,
    Extension(phone): Phone,
    Json(body): Json<UnlockBody>,
) -> Response {
    let answer = tokio::task::spawn_blocking(move || {
        let attempt = rules.accept(&phone, &body.challenge, &body.signature, Instant::now())?;
        Ok::<_, Refusal>((rules, attempt))
    })
    .await;
    match answer {
        Ok(Ok((rules, attempt))) => {
            let shown = attempt.clone();
            // Watching takes up to two minutes; the phone asks how it goes.
            tokio::task::spawn_blocking(move || rules.run(&attempt));
            (StatusCode::ACCEPTED, Json(shown)).into_response()
        }
        Ok(Err(refusal)) => refusal.into_response(),
        Err(_) => StatusCode::INTERNAL_SERVER_ERROR.into_response(),
    }
}

pub fn router(rules: Arc<Rules>) -> Router {
    let trusted = Router::new()
        .route("/status", get(status))
        .route("/pc/unlock", get(view).post(unlock))
        .route("/pc/unlock/key", post(key))
        .route("/pc/unlock/challenge", post(challenge))
        .route_layer(middleware::from_fn_with_state(rules.clone(), only_trusted));
    let api = Router::new().route("/hello", get(hello)).merge(trusted);
    Router::new()
        .nest("/api/v1", api)
        .layer(DefaultBodyLimit::max(MAX_BODY))
        .with_state(rules)
}
