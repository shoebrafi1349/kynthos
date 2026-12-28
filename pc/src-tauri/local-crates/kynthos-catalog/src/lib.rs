//! The Kynthos game catalog (docs/architecture/game-catalog.md).
//!
//! One record per game, owned by Kynthos, with a permanent id, plus the history of every play. The streaming host,
//! repack, Steam and the phone and TV lists are sources the catalog learns from or targets it writes to; none of
//! them is the truth about a game any more.

mod collections;
pub mod command;
mod error;
mod model;
mod schema;
mod store;

pub use collections::Collection;
pub use error::{CatalogError, Result};
pub use model::{
    Art, Emulator, GameId, GameRecord, Install, Kind, Orientation, Place, Play, Source, Stats,
    Streaming, normalise_display_name, normalise_href, normalise_name, normalise_stream_profile,
    sort_title,
};
pub use store::{CatalogStore, ImportItem, ImportSummary, ImportedPlay, ListFilter};

#[cfg(test)]
mod store_tests;
