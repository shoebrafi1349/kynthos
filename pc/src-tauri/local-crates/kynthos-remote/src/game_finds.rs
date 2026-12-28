//! Finding games on this PC: store and folder scans, the "Found a game, add it?" list,
//! adding a found game to the streaming host, and the Settings > Games choices.

pub mod add;
pub mod routes;
pub mod scan;
pub mod settings;

pub use routes::{
    discovery_add, discovery_never_ask, discovery_not_now, discovery_restore_hidden,
    discovery_scan, discovery_state, games_settings, games_settings_add_folder, games_settings_set,
};
pub use scan::{AddProgress, AddStep, DiscoveryService, Find, FoundState};
pub use settings::{GamesSettings, HiddenFind, Store, StoreRow};
