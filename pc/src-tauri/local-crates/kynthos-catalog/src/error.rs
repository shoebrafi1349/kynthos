use crate::model::GameId;

/// What can go wrong in the catalog. Messages are for logs; the app shows its own plain words.
#[derive(Debug, thiserror::Error)]
pub enum CatalogError {
    #[error("catalog database error: {0}")]
    Database(#[from] rusqlite::Error),

    #[error("catalog data could not be read or written as JSON: {0}")]
    Json(#[from] serde_json::Error),

    #[error("catalog file error: {0}")]
    Io(#[from] std::io::Error),

    #[error("no game with id {0}")]
    NotFound(GameId),

    #[error("no collection with id {0}")]
    CollectionNotFound(String),

    /// Someone else saved this game after it was read; read it again and reapply the change.
    #[error("game {id} changed since it was read (read version {read}, now {now})")]
    Conflict { id: GameId, read: i64, now: i64 },

    /// Another game already has this download page, host entry or key.
    #[error("another game already uses this {0}")]
    Duplicate(String),

    /// The record breaks a rule the catalog keeps (for example an empty title).
    #[error("invalid game record: {0}")]
    Invalid(String),

    /// The database was written by a newer Kynthos than this one.
    #[error("catalog schema version {found} is newer than this Kynthos understands ({known})")]
    TooNew { found: i64, known: i64 },
}

pub type Result<T> = std::result::Result<T, CatalogError>;
