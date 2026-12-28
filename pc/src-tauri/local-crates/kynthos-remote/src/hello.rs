//! The routes that need no device token: `GET /hello`, `POST /pair`, and the
//! `/pair/request` flow (see `pair_request`). Every one is rate limited.
//!
//! `POST /pair` never hands out a token: the code only opens a request. The person must also click
//! Allow on the PC after comparing the matching number, and the token comes from
//! `GET /pair/request/{id}`. This holds on every listener (before 2026-12-24 the code alone was
//! enough over Tailscale).

use crate::auth::PairError;
use crate::pair_request::{NewRequest, creation_failed, no_session, pending_answer, valid_nonce};
use crate::pair_state::{
    ClientIp, FromHome, LanFp, PairState, error_with_reason, home_only, parse_body, too_many,
};
use axum::{
    Json, Router,
    body::Bytes,
    extract::{DefaultBodyLimit, FromRef, State},
    http::StatusCode,
    response::{IntoResponse, Response},
    routing::{get, post},
};
use chrono::Utc;
use serde::Deserialize;
use std::time::Instant;

/// Public bodies are tiny; refuse anything bigger.
const PUBLIC_BODY_LIMIT: usize = 4096;

/// The only paths (below `/api/v1`) that answer without a token.
pub const PUBLIC_PATHS: &[&str] = &[
    "/hello",
    "/pair",
    "/pair/request",
    "/pair/request/{id}",
    "/pair/request/{id}/reveal",
];

async fn hello(State(p): State<PairState>, ClientIp(ip): ClientIp) -> Response {
    if let Err(r) = p.rate_check(ip) {
        return r;
    }
    Json(p.hello().await).into_response()
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairBody {
    code: String,
    #[serde(default)]
    device_name: String,
    /// The older app sends `device_name`; the newer one sends both spellings, so they are two
    /// separate fields (a serde alias would fail with "duplicate field").
    #[serde(default, rename = "device_name")]
    legacy_device_name: String,
    /// Chosen by the device, kept secret, needed to poll.
    #[serde(default)]
    nonce: Option<String>,
    /// The app variant, `phone` or `tv`; decides the device kind.
    #[serde(default)]
    variant: Option<String>,
    /// "2" from an app that works out the number with its own secret in it.
    #[serde(default)]
    number_version: Option<String>,
}

impl PairBody {
    /// The camelCase name wins; the snake_case one is used when it is empty or missing.
    fn name(&self) -> &str {
        if self.device_name.trim().is_empty() {
            &self.legacy_device_name
        } else {
            &self.device_name
        }
    }
}

fn failure_message(e: &PairError) -> (&'static str, &'static str) {
    match e {
        PairError::NoCode => (
            "No pairing code is active. Open the Kynthos app on your PC and choose Connect a device.",
            "noCode",
        ),
        PairError::Expired => ("The pairing code expired.", "expired"),
        PairError::Wrong => ("Wrong pairing code.", "wrong"),
        PairError::TooManyAttempts => (
            "Too many wrong codes. Start pairing again in Kynthos on the PC.",
            "tooManyAttempts",
        ),
    }
}

/// Only wrong guesses count against the caller. Asking while no code is open, or with a code that
/// ran out, is not guessing, so it must not lock the person who is pairing out.
fn counts_as_failure(e: &PairError) -> bool {
    matches!(e, PairError::Wrong | PairError::TooManyAttempts)
}

fn refuse(p: &PairState, ip: std::net::IpAddr, at: Instant, e: &PairError) -> Response {
    if counts_as_failure(e) {
        p.failures.record(ip, at);
    }
    let (message, reason) = failure_message(e);
    error_with_reason(StatusCode::FORBIDDEN, message, reason)
}

/// Checks the code, then waits for the person to compare numbers and allow.
async fn pair_with_allow(
    p: PairState,
    ip: std::net::IpAddr,
    at: Instant,
    fp: String,
    body: PairBody,
) -> Response {
    let Some(nonce) = body.nonce.as_deref().filter(|n| valid_nonce(n)) else {
        return error_with_reason(
            StatusCode::BAD_REQUEST,
            "Update Kynthos on this device, then pair again.",
            "nonceRequired",
        );
    };
    if body.number_version.as_deref() != Some("2") {
        return error_with_reason(
            StatusCode::BAD_REQUEST,
            "Update Kynthos on this device, then pair again.",
            "updateRequired",
        );
    }
    let checked = p
        .devices
        .lock()
        .await
        .check_code(&body.code, Utc::now(), Some(ip));
    let (role, _via) = match checked {
        Ok(found) => found,
        Err(e) => return refuse(&p, ip, at, &e),
    };
    let variant = crate::pair_request::clean_variant(body.variant.as_deref());
    let made = p
        .open_request(NewRequest {
            now: Utc::now(),
            ip,
            device_name: body.name(),
            kind: role,
            nonce,
            session: Some((body.code.trim().to_string(), role)),
            fp: &fp,
            commit: None,
        })
        .await;
    if let Ok(req) = &made {
        p.set_request_variant(&req.id, variant);
    }
    match made {
        Ok(req) => pending_answer(&req.id),
        Err(e) => creation_failed(&e),
    }
}

async fn pair(
    State(p): State<PairState>,
    ClientIp(ip): ClientIp,
    LanFp(fp): LanFp,
    FromHome(home): FromHome,
    raw: Bytes,
) -> Response {
    // The limiter counts the request before the body is looked at.
    if let Err(r) = p.rate_check(ip) {
        return r;
    }
    let body: PairBody = match parse_body(&raw) {
        Ok(b) => b,
        Err(r) => return r,
    };
    let at = Instant::now();
    // A request that carries the right code is exempt from the shared failure limits, so
    // strangers guessing wrong cannot jam the person who is pairing (their own address limit
    // still applies). The check reads the code without counting anything.
    let has_right_code = p.devices.lock().await.code_is_live(&body.code, Utc::now());
    if let Err(wait) = p.failures.check_for(ip, at, has_right_code) {
        // A wrong guess made while the endpoint is locked still counts against the address, and
        // an address with a recent failure loses the exemption: otherwise "locked out" versus
        // "wrong code" would tell a guesser which codes are right.
        // It also counts against the live code, so an alias address cannot keep probing for free;
        // the answer stays the same one every locked request gets.
        if !has_right_code {
            p.failures.record(ip, at);
            p.devices
                .lock()
                .await
                .count_blocked_guess(Utc::now(), Some(ip));
        }
        return too_many(wait);
    }
    if p.session_role().await.is_none() {
        return no_session();
    }
    if !home && p.guest_session().await {
        return home_only();
    }
    // No certificate over Tailscale and localhost: the number is then made from the code alone.
    pair_with_allow(p, ip, at, fp.unwrap_or_default(), body).await
}

/// Everything that answers without a token. Mount it next to, never inside,
/// the token layer.
pub fn public_routes<S>() -> Router<S>
where
    PairState: FromRef<S>,
    S: Clone + Send + Sync + 'static,
{
    Router::new()
        .route("/hello", get(hello))
        .route("/pair", post(pair))
        .merge(crate::pair_request::routes())
        .layer(DefaultBodyLimit::max(PUBLIC_BODY_LIMIT))
}

#[cfg(test)]
mod tests {
    use super::PairBody;
    use serde_json::json;

    fn name_of(body: serde_json::Value) -> String {
        let parsed: PairBody = serde_json::from_value(body).expect("the body must parse");
        parsed.name().to_string()
    }

    #[test]
    fn both_spellings_of_the_device_name_are_accepted_together() {
        let name = name_of(
            json!({ "code": "1", "deviceName": "Galaxy S24", "device_name": "Galaxy S24" }),
        );
        assert_eq!(name, "Galaxy S24");
    }

    #[test]
    fn camel_case_alone_is_accepted() {
        assert_eq!(name_of(json!({ "code": "1", "deviceName": "Tab" })), "Tab");
    }

    #[test]
    fn snake_case_alone_is_accepted() {
        assert_eq!(
            name_of(json!({ "code": "1", "device_name": "Old app" })),
            "Old app"
        );
    }

    #[test]
    fn camel_case_wins_and_a_missing_name_is_empty() {
        let both = json!({ "code": "1", "deviceName": "New", "device_name": "Old" });
        assert_eq!(name_of(both), "New");
        assert_eq!(name_of(json!({ "code": "1" })), "");
    }
}
