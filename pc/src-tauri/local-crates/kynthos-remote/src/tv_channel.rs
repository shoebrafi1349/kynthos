//! The phone-to-TV event channel now lives in `kynthos-hub-core` (the Kynthos hub shares it); the PC
//! keeps only where its wall file is kept.

pub use kynthos_hub_core::tv_channel::*;

/// Where the wall snapshot is kept: next to `devices.json`.
pub fn default_wall_path() -> std::path::PathBuf {
    crate::lan_config::data_dir()
        .join("remote")
        .join("tv-wall.json")
}
