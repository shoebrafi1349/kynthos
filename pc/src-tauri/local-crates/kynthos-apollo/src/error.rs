use serde::Serialize;
use specta::Type;

#[derive(Debug, thiserror::Error)]
pub enum ApolloError {
    #[error("Host login failed (HTTP {0}). Check the username and password in Settings.")]
    Auth(u16),
    #[error("The host returned HTTP {0}: {1}")]
    Http(u16, String),
    #[error("Could not reach the service: {}", crate::host_pin::explain(.0))]
    Network(#[from] reqwest::Error),
    #[error("Unexpected response: {0}")]
    Json(#[from] serde_json::Error),
    #[error("Not found: {0}")]
    NotFound(String),
    #[error("{0} is not set up yet. Add it in Settings.")]
    MissingCredential(&'static str),
    #[error("Credential store error: {0}")]
    Keyring(String),
    #[error("Image error: {0}")]
    Image(String),
    #[error("File error: {0}")]
    Io(#[from] std::io::Error),
    /// The game's files are on this PC, so a missing-games action was refused.
    #[error("{0}")]
    NotMissing(String),
    #[error("{0}")]
    Other(String),
}

/// What commands send to the frontend: the readable message only.
#[derive(Debug, Serialize, Type)]
pub struct ApolloCommandError {
    pub message: String,
}

impl From<ApolloError> for ApolloCommandError {
    fn from(e: ApolloError) -> Self {
        Self {
            message: e.to_string(),
        }
    }
}
