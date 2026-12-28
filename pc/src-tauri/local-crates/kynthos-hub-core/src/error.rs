//! The API error type: a status and a message, answered as `{"error": "..."}`.

use axum::{
    Json,
    http::StatusCode,
    response::{IntoResponse, Response},
};

pub type ApiResult<T> = Result<Json<T>, ApiError>;

#[derive(Debug)]
pub struct ApiError(pub StatusCode, pub String);

impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        (self.0, Json(serde_json::json!({ "error": self.1 }))).into_response()
    }
}

/// The plain sentence a device sees for a failure of this kind. It never carries a path, a host
/// address or a library detail.
fn plain_text(status: StatusCode) -> &'static str {
    match status {
        StatusCode::BAD_REQUEST => "The PC could not accept that change",
        StatusCode::BAD_GATEWAY => "The PC could not reach the streaming host",
        StatusCode::CONFLICT => "That cannot be done right now",
        _ => "Something went wrong on the PC",
    }
}

/// Logs the real reason and answers with a plain sentence (security review M8).
pub fn hidden(status: StatusCode, e: impl std::fmt::Display) -> ApiError {
    tracing::warn!("request failed ({status}): {e}");
    ApiError(status, plain_text(status).to_string())
}

pub fn internal(e: impl std::fmt::Display) -> ApiError {
    hidden(StatusCode::INTERNAL_SERVER_ERROR, e)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_failure_shows_a_plain_sentence_and_never_the_detail() {
        let detail = "C:/Users/Someone/AppData/Roaming/x/library.json: access denied";
        for status in [
            StatusCode::INTERNAL_SERVER_ERROR,
            StatusCode::BAD_REQUEST,
            StatusCode::BAD_GATEWAY,
            StatusCode::CONFLICT,
        ] {
            let e = hidden(status, detail);
            assert_eq!(e.0, status);
            assert!(
                !e.1.contains("Users") && !e.1.contains("library.json"),
                "{}",
                e.1
            );
        }
        assert_eq!(internal(detail).0, StatusCode::INTERNAL_SERVER_ERROR);
    }
}
