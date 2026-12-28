//! Settings persistence and types for game discovery (`games-scan.json`).

use kynthos_import::{STORE_ORDER, StoreStatus, folder_key};
use serde::{Deserialize, Serialize};
use specta::Type;
use std::collections::{BTreeMap, HashMap};
use std::io::Write;
use std::path::{Path, PathBuf};
use tracing::warn;

/// Where a discovered game came from.
#[derive(
    Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize, Type,
)]
#[serde(rename_all = "lowercase")]
pub enum Store {
    Steam,
    Epic,
    Gog,
    HoYoPlay,
    Xbox,
    Ea,
    Folder,
}

impl Store {
    pub fn from_id(id: &str) -> Option<Self> {
        match id.trim().to_ascii_lowercase().as_str() {
            "steam" => Some(Self::Steam),
            "epic" => Some(Self::Epic),
            "gog" => Some(Self::Gog),
            "hoyoplay" => Some(Self::HoYoPlay),
            "xbox" => Some(Self::Xbox),
            "ea" => Some(Self::Ea),
            "folder" => Some(Self::Folder),
            _ => None,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::Steam => "steam",
            Self::Epic => "epic",
            Self::Gog => "gog",
            Self::HoYoPlay => "hoyoplay",
            Self::Xbox => "xbox",
            Self::Ea => "ea",
            Self::Folder => "folder",
        }
    }

    pub fn is_launcher(self) -> bool {
        self != Self::Folder
    }
}

/// One launcher store row in `GamesSettings`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct StoreRow {
    pub id: Store,
    pub name: String,
    pub installed: bool,
    pub enabled: bool,
    pub path: Option<String>,
}

/// A discovered game the user chose "Never ask" for.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct HiddenFind {
    pub id: String,
    pub title: String,
    pub store: Store,
}

/// Discovery scan settings exposed to the PC UI and phone.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct GamesSettings {
    pub stores: Vec<StoreRow>,
    pub folders: Vec<String>,
    pub hidden: Vec<HiddenFind>,
}

/// On-disk representation in `%APPDATA%\app.kynthos.pc\catalog\games-scan.json`.
/// Stores omitted from `stores` default to `installed` (every installed store on by default).
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct StoredScanSettings {
    #[serde(default)]
    pub stores: BTreeMap<Store, bool>,
    #[serde(default)]
    pub folders: Vec<String>,
    #[serde(default)]
    pub hidden: Vec<HiddenFind>,
}

pub fn default_path() -> PathBuf {
    crate::lan_config::data_dir()
        .join("catalog")
        .join("games-scan.json")
}

pub fn load_from(path: &Path) -> StoredScanSettings {
    match std::fs::read(path) {
        Ok(bytes) => match serde_json::from_slice(&bytes) {
            Ok(parsed) => parsed,
            Err(e) => {
                warn!("Could not parse game scan settings: {e}");
                StoredScanSettings::default()
            }
        },
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => StoredScanSettings::default(),
        Err(e) => {
            warn!("Could not read game scan settings: {e}");
            StoredScanSettings::default()
        }
    }
}

/// Writes `stored` atomically using a `.new` sibling file then renaming.
pub fn save_to(path: &Path, stored: &StoredScanSettings) -> Result<(), String> {
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)
            .map_err(|e| format!("Could not create the settings folder: {e}"))?;
    }
    let body = serde_json::to_vec_pretty(stored)
        .map_err(|e| format!("Could not save game scan settings: {e}"))?;
    let tmp = path.with_extension("json.new");
    let written = (|| -> std::io::Result<()> {
        let mut f = std::fs::File::create(&tmp)?;
        f.write_all(&body)?;
        f.sync_all()?;
        drop(f);
        std::fs::rename(&tmp, path)?;
        Ok(())
    })();
    if let Err(e) = written {
        let _ = std::fs::remove_file(&tmp);
        return Err(format!("Could not save game scan settings: {e}"));
    }
    Ok(())
}

/// Builds the contract `GamesSettings` from stored preferences and live store detection.
pub fn build_games_settings(
    stored: &StoredScanSettings,
    detected: &[StoreStatus],
) -> GamesSettings {
    let stores = STORE_ORDER
        .iter()
        .filter_map(|&(id_str, name)| {
            let store_id = Store::from_id(id_str)?;
            let probe = detected.iter().find(|d| d.id == id_str);
            let installed = probe.is_some_and(|d| d.installed);
            let path = probe.and_then(|d| d.path.clone());
            let enabled = stored.stores.get(&store_id).copied().unwrap_or(installed);
            Some(StoreRow {
                id: store_id,
                name: name.to_string(),
                installed,
                enabled,
                path,
            })
        })
        .collect();

    GamesSettings {
        stores,
        folders: stored.folders.clone(),
        hidden: stored.hidden.clone(),
    }
}

/// Returns the store ids currently enabled in `settings`.
pub fn enabled_store_ids(settings: &GamesSettings) -> Vec<&'static str> {
    settings
        .stores
        .iter()
        .filter(|s| s.enabled)
        .map(|s| s.id.as_str())
        .collect()
}

/// Applies store toggle updates and/or folder removal to `stored`.
pub fn apply_settings_update(
    stored: &mut StoredScanSettings,
    stores: Option<&HashMap<Store, bool>>,
    remove_folder: Option<&str>,
) -> Result<(), String> {
    if let Some(map) = stores {
        for (&store, &enabled) in map {
            if !store.is_launcher() {
                return Err("Custom folders cannot be toggled as a store.".into());
            }
            stored.stores.insert(store, enabled);
        }
    }
    if let Some(folder) = remove_folder {
        let wanted = folder_key(folder.trim());
        if !wanted.is_empty() {
            stored.folders.retain(|f| folder_key(f) != wanted);
        }
    }
    Ok(())
}

/// Adds a custom folder if it is not already present (matched by normalised folder key).
/// Returns `true` if a new folder was added.
pub fn add_folder(stored: &mut StoredScanSettings, raw_path: &str) -> Result<bool, String> {
    let trimmed = raw_path.trim();
    if trimmed.is_empty() {
        return Err("Pick a folder first.".into());
    }
    let key = folder_key(trimmed);
    if stored.folders.iter().any(|f| folder_key(f) == key) {
        return Ok(false);
    }
    stored.folders.push(trimmed.to_string());
    Ok(true)
}

/// Moves a find into the hidden ("Never ask") list, deduplicated by id.
pub fn add_hidden(stored: &mut StoredScanSettings, item: HiddenFind) {
    if !stored.hidden.iter().any(|h| h.id == item.id) {
        stored.hidden.push(item);
    }
}

/// Removes an item from the hidden list by id, returning it if found.
pub fn restore_hidden(stored: &mut StoredScanSettings, id: &str) -> Option<HiddenFind> {
    let pos = stored.hidden.iter().position(|h| h.id == id)?;
    Some(stored.hidden.remove(pos))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fake_detected(installed_ids: &[&str]) -> Vec<StoreStatus> {
        STORE_ORDER
            .iter()
            .map(|&(id, name)| {
                let installed = installed_ids.contains(&id);
                StoreStatus {
                    id,
                    name,
                    installed,
                    path: installed.then(|| format!("C:\\{id}")),
                }
            })
            .collect()
    }

    #[test]
    fn defaults_enable_every_installed_store_and_keep_contract_order() {
        let stored = StoredScanSettings::default();
        let settings = build_games_settings(&stored, &fake_detected(&["steam", "xbox"]));

        let ids: Vec<&str> = settings.stores.iter().map(|s| s.id.as_str()).collect();
        let names: Vec<&str> = settings.stores.iter().map(|s| s.name.as_str()).collect();
        assert_eq!(ids, ["steam", "epic", "xbox", "ea", "gog", "hoyoplay"]);
        assert_eq!(
            names,
            [
                "Steam",
                "Epic Games",
                "Xbox app",
                "EA app",
                "GOG Galaxy",
                "HoYoPlay"
            ]
        );
        assert!(settings.stores[0].installed && settings.stores[0].enabled);
        assert!(!settings.stores[1].installed && !settings.stores[1].enabled);
        assert!(settings.stores[2].installed && settings.stores[2].enabled);
        assert!(settings.folders.is_empty());
        assert!(settings.hidden.is_empty());
    }

    #[test]
    fn settings_round_trip_atomically() {
        let dir = std::env::temp_dir().join(format!("kynthos-scan-cfg-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let file = dir.join("games-scan.json");

        let mut stored = StoredScanSettings::default();
        let mut updates = HashMap::new();
        updates.insert(Store::Steam, false);
        updates.insert(Store::Gog, true);
        apply_settings_update(&mut stored, Some(&updates), None).unwrap();
        assert!(add_folder(&mut stored, r"D:\Games\Indie").unwrap());
        assert!(!add_folder(&mut stored, "d:/games/indie/").unwrap());
        add_hidden(
            &mut stored,
            HiddenFind {
                id: "steam:10".into(),
                title: "Tool".into(),
                store: Store::Steam,
            },
        );

        save_to(&file, &stored).unwrap();
        assert!(!file.with_extension("json.new").exists());

        let loaded = load_from(&file);
        assert_eq!(loaded, stored);

        let settings = build_games_settings(&loaded, &fake_detected(&["steam"]));
        assert!(!settings.stores[0].enabled);
        assert!(settings.stores[4].enabled);
        assert_eq!(settings.folders, vec![r"D:\Games\Indie"]);
        assert_eq!(settings.hidden.len(), 1);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn toggle_rejects_folder_store_and_restore_hidden_removes_entry() {
        let mut stored = StoredScanSettings::default();
        let mut bad = HashMap::new();
        bad.insert(Store::Folder, true);
        assert!(apply_settings_update(&mut stored, Some(&bad), None).is_err());

        add_folder(&mut stored, r"D:\Games\Extra").unwrap();
        apply_settings_update(&mut stored, None, Some("d:/games/extra/")).unwrap();
        assert!(stored.folders.is_empty());

        add_hidden(
            &mut stored,
            HiddenFind {
                id: "epic:abc".into(),
                title: "Game".into(),
                store: Store::Epic,
            },
        );
        assert!(restore_hidden(&mut stored, "missing").is_none());
        assert_eq!(
            restore_hidden(&mut stored, "epic:abc").unwrap().title,
            "Game"
        );
        assert!(stored.hidden.is_empty());
    }

    #[test]
    fn games_settings_serialises_in_snake_case_contract_shape() {
        let stored = StoredScanSettings {
            hidden: vec![HiddenFind {
                id: "hoyoplay:genshin".into(),
                title: "Genshin Impact".into(),
                store: Store::HoYoPlay,
            }],
            ..Default::default()
        };
        let settings = build_games_settings(&stored, &fake_detected(&["steam"]));
        let json = serde_json::to_value(&settings).unwrap();
        assert_eq!(json["stores"][0]["id"], "steam");
        assert_eq!(json["stores"][0]["installed"], true);
        assert_eq!(json["stores"][0]["enabled"], true);
        assert_eq!(json["stores"][5]["id"], "hoyoplay");
        assert_eq!(json["hidden"][0]["store"], "hoyoplay");
        assert!(json["folders"].is_array());
    }
}
