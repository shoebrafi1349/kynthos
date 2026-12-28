//! Scanning, catalog matching, pending finds, Not now state, and the 30-minute schedule.

use crate::Shared;
use crate::game_finds::add::AddingEntry;
use crate::game_finds::settings::{
    self, GamesSettings, HiddenFind, Store, StoredScanSettings, build_games_settings,
    enabled_store_ids,
};
use kynthos_apollo::ApolloService;
use kynthos_catalog::{GameRecord, ListFilter, normalise_name};
use kynthos_import::{Found, Roots, detect_stores, find_all, folder_key};
use serde::{Deserialize, Serialize};
use specta::Type;
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tauri::{AppHandle, Emitter, Manager};

/// First background scan runs 30 seconds after startup.
const FIRST_SCAN_DELAY: Duration = Duration::from_secs(30);
/// Periodic scans run every 30 minutes.
const SCAN_INTERVAL: Duration = Duration::from_secs(30 * 60);
/// Finished add entries remain in `FoundState.adding` for 2 minutes.
pub(crate) const ADD_RETENTION: Duration = Duration::from_secs(120);

/// A discovered game waiting for the user to choose Add, Not now, or Never ask.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct Find {
    pub id: String,
    pub title: String,
    pub store: Store,
    pub folder: String,
    pub cover: Option<String>,
}

/// Step of an in-flight or recently finished add.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum AddStep {
    Host,
    Art,
    Ready,
    Failed,
}

/// Progress of adding a discovered game.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct AddProgress {
    pub id: String,
    pub title: String,
    pub step: AddStep,
    pub message: String,
    pub game_key: Option<String>,
}

/// Current state of game discovery for both phone and PC UI.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct FoundState {
    pub host_ready: bool,
    pub scanning: bool,
    pub last_scan: Option<String>,
    pub finds: Vec<Find>,
    pub adding: Vec<AddProgress>,
}

/// A pending find paired with its draft catalog record.
#[derive(Debug, Clone)]
pub struct PendingFind {
    pub find: Find,
    pub record: GameRecord,
}

pub(crate) struct DiscoveryInner {
    pub(crate) stored: StoredScanSettings,
    pub(crate) scanning: bool,
    pub(crate) last_scan: Option<String>,
    pub(crate) pending: Vec<PendingFind>,
    pub(crate) not_now: HashSet<String>,
    pub(crate) adding: Vec<AddingEntry>,
}

/// Coordinates game discovery scans, settings, pending finds, and add progress.
pub struct DiscoveryService {
    pub(crate) settings_path: PathBuf,
    pub(crate) inner: Mutex<DiscoveryInner>,
    pub(crate) scan_lock: tokio::sync::Mutex<()>,
}

impl DiscoveryService {
    pub fn new() -> Self {
        let path = settings::default_path();
        Self::with_settings_path(path)
    }

    pub fn with_settings_path(settings_path: PathBuf) -> Self {
        let stored = settings::load_from(&settings_path);
        Self {
            settings_path,
            inner: Mutex::new(DiscoveryInner {
                stored,
                scanning: false,
                last_scan: None,
                pending: Vec::new(),
                not_now: HashSet::new(),
                adding: Vec::new(),
            }),
            scan_lock: tokio::sync::Mutex::new(()),
        }
    }

    pub(crate) fn prune_adding(entries: &mut Vec<AddingEntry>, now: Instant) {
        entries.retain(|e| {
            e.finished_at
                .is_none_or(|done| now.saturating_duration_since(done) < ADD_RETENTION)
        });
    }

    pub fn snapshot_state(&self, host_ready: bool) -> FoundState {
        let now = Instant::now();
        let mut inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        Self::prune_adding(&mut inner.adding, now);
        FoundState {
            host_ready,
            scanning: inner.scanning,
            last_scan: inner.last_scan.clone(),
            finds: inner.pending.iter().map(|p| p.find.clone()).collect(),
            adding: inner.adding.iter().map(|a| a.progress.clone()).collect(),
        }
    }

    pub async fn live_state(&self) -> FoundState {
        let host_ready = crate::setup_health::net::host_ready().await;
        self.snapshot_state(host_ready)
    }

    pub fn snapshot_settings(&self) -> GamesSettings {
        let detected = detect_stores();
        let inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        build_games_settings(&inner.stored, &detected)
    }

    /// Runs a full scan of enabled stores and custom folders, updates pending finds, and emits
    /// `discovery::updated`. Clears the in-memory `Not now` set at the start of the scan.
    pub async fn run_scan(&self, shared: &Shared) -> FoundState {
        let _guard = self.scan_lock.lock().await;
        let roots = {
            let detected = tokio::task::spawn_blocking(detect_stores)
                .await
                .unwrap_or_default();
            let mut inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            inner.not_now.clear();
            inner.scanning = true;
            let settings = build_games_settings(&inner.stored, &detected);
            let enabled = enabled_store_ids(&settings);
            let folders: Vec<PathBuf> = settings.folders.iter().map(PathBuf::from).collect();
            Roots::for_enabled(&enabled, folders)
        };

        let scanned = tokio::task::spawn_blocking(move || find_all(&roots))
            .await
            .unwrap_or_default();

        let active = read_active_catalog(&shared.app);
        let host_ready = crate::setup_health::net::host_ready().await;
        let scan_time = chrono::Local::now().format("%H:%M").to_string();

        let state = {
            let now = Instant::now();
            let mut inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            Self::prune_adding(&mut inner.adding, now);
            let hidden_ids: HashSet<String> =
                inner.stored.hidden.iter().map(|h| h.id.clone()).collect();
            let not_now_ids = inner.not_now.clone();
            let adding_ids: HashSet<String> = inner
                .adding
                .iter()
                .filter(|a| matches!(a.progress.step, AddStep::Host | AddStep::Art))
                .map(|a| a.progress.id.clone())
                .collect();
            let existing = std::mem::take(&mut inner.pending);
            inner.pending = filter_and_merge_finds(
                existing,
                scanned,
                &active,
                &hidden_ids,
                &not_now_ids,
                &adding_ids,
            );
            inner.last_scan = Some(scan_time);
            inner.scanning = false;
            FoundState {
                host_ready,
                scanning: false,
                last_scan: inner.last_scan.clone(),
                finds: inner.pending.iter().map(|p| p.find.clone()).collect(),
                adding: inner.adding.iter().map(|a| a.progress.clone()).collect(),
            }
        };

        let _ = shared.app.emit("discovery::updated", &state);
        state
    }

    /// Starts a scan in the background if one is not already running, returning the current state.
    pub async fn trigger_scan(&self, shared: Shared) -> FoundState {
        let should_spawn = {
            let mut inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if inner.scanning {
                false
            } else {
                inner.scanning = true;
                true
            }
        };
        if should_spawn {
            let bg = shared.clone();
            tauri::async_runtime::spawn(async move {
                bg.game_finds.run_scan(&bg).await;
            });
        }
        self.live_state().await
    }

    /// Marks `id` as "Not now" (hidden until the next scan). Pure state update, testable without `AppHandle`.
    pub fn not_now_with_host(&self, id: &str, host_ready: bool) -> Option<FoundState> {
        let now = Instant::now();
        let mut inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        Self::prune_adding(&mut inner.adding, now);
        let pos = inner.pending.iter().position(|p| p.find.id == id)?;
        inner.pending.remove(pos);
        inner.not_now.insert(id.to_string());
        Some(FoundState {
            host_ready,
            scanning: inner.scanning,
            last_scan: inner.last_scan.clone(),
            finds: inner.pending.iter().map(|p| p.find.clone()).collect(),
            adding: inner.adding.iter().map(|a| a.progress.clone()).collect(),
        })
    }

    /// Marks `id` as "Not now" (hidden until the next scan) and emits `discovery::updated`.
    pub async fn not_now(&self, app: &AppHandle, id: &str) -> Option<FoundState> {
        let host_ready = crate::setup_health::net::host_ready().await;
        let state = self.not_now_with_host(id, host_ready)?;
        let _ = app.emit("discovery::updated", &state);
        Some(state)
    }

    /// Moves `id` to `GamesSettings.hidden` ("Never ask") and saves atomically.
    pub fn never_ask_with(
        &self,
        id: &str,
        host_ready: bool,
        detected: &[kynthos_import::StoreStatus],
    ) -> Result<Option<(FoundState, GamesSettings)>, String> {
        let now = Instant::now();
        let mut inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        Self::prune_adding(&mut inner.adding, now);
        let Some(pos) = inner.pending.iter().position(|p| p.find.id == id) else {
            return Ok(None);
        };
        let removed = inner.pending.remove(pos);
        let mut next_stored = inner.stored.clone();
        settings::add_hidden(
            &mut next_stored,
            HiddenFind {
                id: removed.find.id,
                title: removed.find.title,
                store: removed.find.store,
            },
        );
        settings::save_to(&self.settings_path, &next_stored)?;
        inner.stored = next_stored;
        let settings_view = build_games_settings(&inner.stored, detected);
        let found_view = FoundState {
            host_ready,
            scanning: inner.scanning,
            last_scan: inner.last_scan.clone(),
            finds: inner.pending.iter().map(|p| p.find.clone()).collect(),
            adding: inner.adding.iter().map(|a| a.progress.clone()).collect(),
        };
        Ok(Some((found_view, settings_view)))
    }

    /// Moves `id` to `GamesSettings.hidden` ("Never ask"), persists settings, and emits events.
    pub async fn never_ask(&self, app: &AppHandle, id: &str) -> Result<Option<FoundState>, String> {
        let detected = tokio::task::spawn_blocking(detect_stores)
            .await
            .unwrap_or_default();
        let host_ready = crate::setup_health::net::host_ready().await;
        let Some((state, new_settings)) = self.never_ask_with(id, host_ready, &detected)? else {
            return Ok(None);
        };
        let _ = app.emit("discovery::settings", &new_settings);
        let _ = app.emit("discovery::updated", &state);
        Ok(Some(state))
    }

    /// Updates store toggles and/or removes a custom folder, saving atomically.
    pub async fn update_settings(
        &self,
        shared: &Shared,
        stores: Option<&HashMap<Store, bool>>,
        remove_folder: Option<&str>,
    ) -> Result<GamesSettings, String> {
        let detected = tokio::task::spawn_blocking(detect_stores)
            .await
            .unwrap_or_default();
        let (new_settings, should_scan, finds_changed) = {
            let mut inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            let mut next_stored = inner.stored.clone();
            settings::apply_settings_update(&mut next_stored, stores, remove_folder)?;
            settings::save_to(&self.settings_path, &next_stored)?;
            inner.stored = next_stored;
            let settings_view = build_games_settings(&inner.stored, &detected);
            let enabled: HashSet<&str> = enabled_store_ids(&settings_view).into_iter().collect();
            let folder_keys: HashSet<String> =
                inner.stored.folders.iter().map(|f| folder_key(f)).collect();
            let before = inner.pending.len();
            inner.pending.retain(|p| match p.find.store {
                Store::Folder => Path::new(&p.find.folder)
                    .parent()
                    .and_then(|parent| parent.to_str())
                    .is_some_and(|parent| folder_keys.contains(&folder_key(parent))),
                other => enabled.contains(other.as_str()),
            });
            let finds_changed = inner.pending.len() != before;
            let turned_on = stores.is_some_and(|m| m.values().any(|&v| v));
            (settings_view, turned_on, finds_changed)
        };

        let _ = shared.app.emit("discovery::settings", &new_settings);
        if finds_changed {
            let state = self.live_state().await;
            let _ = shared.app.emit("discovery::updated", &state);
        }
        if should_scan {
            let bg = shared.clone();
            tauri::async_runtime::spawn(async move {
                bg.game_finds.run_scan(&bg).await;
            });
        }
        Ok(new_settings)
    }

    /// Adds a custom folder, persists settings, emits `discovery::settings`, and triggers a scan.
    pub async fn add_custom_folder(
        &self,
        shared: &Shared,
        raw_path: &str,
    ) -> Result<GamesSettings, String> {
        let path = Path::new(raw_path.trim());
        if !path.is_dir() {
            return Err("That folder does not exist on this PC.".into());
        }
        let detected = tokio::task::spawn_blocking(detect_stores)
            .await
            .unwrap_or_default();
        let (new_settings, added) = {
            let mut inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            let mut next_stored = inner.stored.clone();
            let added = settings::add_folder(&mut next_stored, raw_path)?;
            if added {
                settings::save_to(&self.settings_path, &next_stored)?;
                inner.stored = next_stored;
            }
            (build_games_settings(&inner.stored, &detected), added)
        };
        let _ = shared.app.emit("discovery::settings", &new_settings);
        if added {
            let bg = shared.clone();
            tauri::async_runtime::spawn(async move {
                bg.game_finds.run_scan(&bg).await;
            });
        }
        Ok(new_settings)
    }

    /// Restores a hidden find so the next scan can offer it again (without `AppHandle`).
    pub fn restore_hidden_with(
        &self,
        id: &str,
        detected: &[kynthos_import::StoreStatus],
    ) -> Result<Option<GamesSettings>, String> {
        let mut inner = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        let mut next_stored = inner.stored.clone();
        if settings::restore_hidden(&mut next_stored, id).is_none() {
            return Ok(None);
        }
        settings::save_to(&self.settings_path, &next_stored)?;
        inner.stored = next_stored;
        Ok(Some(build_games_settings(&inner.stored, detected)))
    }

    /// Restores a hidden find so the next scan can offer it again.
    pub async fn restore_hidden(
        &self,
        app: &AppHandle,
        id: &str,
    ) -> Result<Option<GamesSettings>, String> {
        let detected = tokio::task::spawn_blocking(detect_stores)
            .await
            .unwrap_or_default();
        let Some(new_settings) = self.restore_hidden_with(id, &detected)? else {
            return Ok(None);
        };
        let _ = app.emit("discovery::settings", &new_settings);
        Ok(Some(new_settings))
    }
}

impl Default for DiscoveryService {
    fn default() -> Self {
        Self::new()
    }
}

/// Spawns the periodic discovery scan schedule: first scan 30 s after start, then every 30 min.
pub fn spawn_schedule(shared: Shared) {
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(FIRST_SCAN_DELAY).await;
        loop {
            shared.game_finds.run_scan(&shared).await;
            tokio::time::sleep(SCAN_INTERVAL).await;
        }
    });
}

fn read_active_catalog(app: &AppHandle) -> Vec<GameRecord> {
    let Some(apollo) = app.try_state::<Arc<ApolloService>>() else {
        return Vec::new();
    };
    let store = apollo.games().store();
    let guard = store.lock().unwrap_or_else(|e| e.into_inner());
    guard
        .list(&ListFilter {
            kind: None,
            include_hidden: true,
        })
        .unwrap_or_default()
}

/// Stable find id: store key like `"steam:1091500"`, else `"folder:<normalised folder>"`.
pub fn find_id_for(found: &Found) -> String {
    if let Some(key) = found
        .record
        .keys
        .first()
        .map(|k| k.trim())
        .filter(|k| !k.is_empty())
    {
        return key.to_string();
    }
    if let Some(folder) = found.record.install.folder.as_deref() {
        return format!("folder:{}", folder_key(folder));
    }
    format!("folder:{}", normalise_name(&found.record.title))
}

/// Public cover image URL when known (Steam CDN portrait), else `None`.
pub fn cover_url_for(found: &Found) -> Option<String> {
    if found.store_id == "steam" {
        found.record.steam_app_id.map(|id| {
            format!("https://cdn.cloudflare.steamstatic.com/steam/apps/{id}/library_600x900_2x.jpg")
        })
    } else {
        None
    }
}

/// Converts a `kynthos_import::Found` into the contract `Find` type.
pub fn to_find(found: &Found) -> Find {
    Find {
        id: find_id_for(found),
        title: found.record.title.clone(),
        store: Store::from_id(found.store_id).unwrap_or(Store::Folder),
        folder: found.record.install.folder.clone().unwrap_or_default(),
        cover: cover_url_for(found),
    }
}

fn record_folder_key(rec: &GameRecord) -> Option<String> {
    rec.install
        .folder
        .as_deref()
        .or_else(|| {
            rec.install
                .program
                .as_deref()
                .and_then(|p| Path::new(p).parent().and_then(|d| d.to_str()))
        })
        .map(folder_key)
        .filter(|k| !k.is_empty())
}

/// True when `found` matches any active catalog record by store key, `steam_app_id`,
/// normalised install folder, or normalised title.
pub fn matches_active_catalog(found: &Found, active: &[GameRecord]) -> bool {
    let found_keys: Vec<String> = found
        .record
        .keys
        .iter()
        .map(|k| k.trim().to_lowercase())
        .filter(|k| !k.is_empty())
        .collect();
    let found_folder = found
        .record
        .install
        .folder
        .as_deref()
        .map(folder_key)
        .filter(|f| !f.is_empty());
    let found_title = normalise_name(&found.record.title);

    active.iter().any(|rec| {
        if !found_keys.is_empty()
            && rec
                .keys
                .iter()
                .any(|rk| found_keys.contains(&rk.trim().to_lowercase()))
        {
            return true;
        }
        if found.record.steam_app_id.is_some() && found.record.steam_app_id == rec.steam_app_id {
            return true;
        }
        if let Some(ff) = &found_folder
            && record_folder_key(rec).as_ref() == Some(ff)
        {
            return true;
        }
        !found_title.is_empty()
            && (normalise_name(&rec.title) == found_title
                || rec.names.iter().any(|n| n == &found_title))
    })
}

/// Filters scanned games against the active catalog, hidden list, not-now set, and in-flight
/// adds, then merges with `existing_pending` so oldest finds stay first.
pub fn filter_and_merge_finds(
    existing_pending: Vec<PendingFind>,
    scanned: Vec<Found>,
    active: &[GameRecord],
    hidden_ids: &HashSet<String>,
    not_now_ids: &HashSet<String>,
    adding_ids: &HashSet<String>,
) -> Vec<PendingFind> {
    let mut fresh: Vec<PendingFind> = Vec::new();
    let mut seen_ids: HashSet<String> = HashSet::new();
    for found in scanned {
        if matches_active_catalog(&found, active) {
            continue;
        }
        let find = to_find(&found);
        if hidden_ids.contains(&find.id)
            || not_now_ids.contains(&find.id)
            || adding_ids.contains(&find.id)
        {
            continue;
        }
        if seen_ids.insert(find.id.clone()) {
            fresh.push(PendingFind {
                find,
                record: found.record,
            });
        }
    }

    let mut by_id: HashMap<String, PendingFind> = fresh
        .iter()
        .map(|p| (p.find.id.clone(), p.clone()))
        .collect();
    let mut merged: Vec<PendingFind> = Vec::with_capacity(fresh.len());
    // Keep previously seen finds in their original order (oldest first).
    for old in existing_pending {
        if let Some(updated) = by_id.remove(&old.find.id) {
            merged.push(updated);
        }
    }
    // Append newly discovered games at the end.
    for item in fresh {
        if by_id.remove(&item.find.id).is_some() {
            merged.push(item);
        }
    }
    merged
}

#[cfg(test)]
#[path = "scan_tests.rs"]
mod tests;
