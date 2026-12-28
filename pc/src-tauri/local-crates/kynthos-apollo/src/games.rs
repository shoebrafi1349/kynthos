//! The catalog side of the Apollo service (docs/architecture/game-catalog.md, step 5): the catalog itself, the
//! one-way host sync and when it runs.
//!
//! The sync runs shortly after Kynthos starts, whenever something changes a game (`changed`), when a stream ends (so
//! a one-off shape is put back), and every few minutes as a safety net. Each run is one `HostSyncService::sync`.

use crate::host_sync::SyncContext;
use crate::host_sync_service::{HostSyncService, SyncOutcome};
use kynthos_catalog::{CatalogStore, GameId, GameRecord};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

/// The safety-net interval between syncs when nothing asks for one.
const SYNC_EVERY: Duration = Duration::from_secs(5 * 60);
/// Changes arriving close together become one sync.
const SYNC_SETTLE: Duration = Duration::from_secs(2);
/// The first sync waits this long after start, so the host is up.
const FIRST_SYNC_AFTER: Duration = Duration::from_secs(10);

pub struct Games {
    store: Arc<Mutex<CatalogStore>>,
    pub(crate) sync: HostSyncService,
    sync_now: tokio::sync::Notify,
    /// The catalog's folder: its JSON export goes here.
    folder: Option<PathBuf>,
    /// Where save backups go, one folder per game (shared by the PC launcher and the host's backup step).
    pub saves_root: PathBuf,
    /// Stream plays from the host poll (see stream_plays.rs).
    pub(crate) plays: crate::stream_plays::StreamPlays,
    /// The host's entries as last read (the 10 s poll and each sync), by upper-case id, for the views.
    host_apps: Mutex<std::collections::HashMap<String, serde_json::Value>>,
}

impl Games {
    /// The catalog side on `store`. Stream plays a crash left open are ended here, at their last note.
    pub fn new(
        store: Arc<Mutex<CatalogStore>>,
        folder: Option<PathBuf>,
        saves_root: PathBuf,
    ) -> Self {
        let plays = crate::stream_plays::StreamPlays::new(folder.as_deref());
        let closed = plays.close_left_open(&mut store.lock().unwrap_or_else(|e| e.into_inner()));
        if closed > 0 {
            tracing::info!("{closed} stream plays left open by the last run were ended");
        }
        Self {
            sync: HostSyncService::new(store.clone()),
            store,
            sync_now: tokio::sync::Notify::new(),
            folder,
            saves_root,
            plays,
            host_apps: Mutex::new(Default::default()),
        }
    }

    /// Remembers the host's entries (call with every fresh list).
    pub fn set_host_apps(&self, apps: &[serde_json::Value]) {
        *self.host_apps.lock().unwrap_or_else(|e| e.into_inner()) = crate::views::host_index(apps);
    }

    /// The host's entries as last read, by upper-case id.
    pub fn host_apps(&self) -> std::collections::HashMap<String, serde_json::Value> {
        self.host_apps
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    /// A catalog in memory, for tests and before the real one is opened.
    pub fn in_memory() -> Self {
        let store = CatalogStore::open_in_memory().expect("an in-memory catalog always opens");
        Self::new(
            Arc::new(Mutex::new(store)),
            None,
            std::env::temp_dir().join("kynthos-save-backups"),
        )
    }

    /// The catalog's folder (`None` for a catalog in memory).
    pub fn folder(&self) -> Option<&std::path::Path> {
        self.folder.as_deref()
    }

    pub fn store(&self) -> Arc<Mutex<CatalogStore>> {
        self.store.clone()
    }

    pub(crate) fn lock(&self) -> MutexGuard<'_, CatalogStore> {
        self.store.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Call after any change to a game: refreshes the JSON backup and asks for a host sync.
    pub fn changed(&self) {
        if let Some(folder) = &self.folder
            && let Err(e) = self.lock().export_json(&folder.join("catalog.json"))
        {
            tracing::warn!("catalog export failed: {e}");
        }
        self.sync_now.notify_one();
    }

    /// Asks for a host sync without a catalog change (a stream ended, a shape hold may be due).
    pub fn sync_soon(&self) {
        self.sync_now.notify_one();
    }

    /// Paths the host entries point at, and each game's host-ready cover file (its `host-cover` art).
    pub fn sync_context(&self) -> SyncContext {
        let covers = self
            .lock()
            .list(&kynthos_catalog::ListFilter {
                kind: None,
                include_hidden: true,
            })
            .map(|records| {
                records
                    .into_iter()
                    .filter_map(|r| {
                        let file = r.art_for(crate::game_edits::HOST_COVER)?.to_string();
                        std::path::Path::new(&file)
                            .is_file()
                            .then_some((r.id, file))
                    })
                    .collect()
            })
            .unwrap_or_default();
        SyncContext {
            hooked: kynthos_launch::Routines::hooked_games(&self.lock()),
            play_hook: crate::play_hook::install()
                .map_err(|e| tracing::warn!("before-and-after script not installed: {e}"))
                .ok(),
            covers,
            display_script: crate::extras::install_display_script()
                .map_err(|e| tracing::warn!("display script not installed: {e}"))
                .ok(),
            host_config_dir: crate::host::current().config_dir,
            backup_script: crate::extras::install_backup_script()
                .map_err(|e| tracing::warn!("backup script not installed: {e}"))
                .ok(),
            saves_root: self.saves_root.clone(),
            ..Default::default()
        }
    }
}

impl crate::service::ApolloService {
    /// One catalog record, for the remote API.
    pub fn catalog_record(&self, id: &GameId) -> Result<Option<GameRecord>, String> {
        self.games.lock().get(id).map_err(|e| e.to_string())
    }

    /// Runs the one-way host sync for as long as Kynthos runs (see the module notes).
    pub async fn run_host_sync(self: Arc<Self>) {
        tokio::time::sleep(FIRST_SYNC_AFTER).await;
        loop {
            match self.sync_host_once().await {
                Ok(o) => log_outcome(&o),
                Err(e) => tracing::warn!("host sync did not run: {e}"),
            }
            tokio::select! {
                _ = self.games.sync_now.notified() => tokio::time::sleep(SYNC_SETTLE).await,
                _ = tokio::time::sleep(SYNC_EVERY) => {}
            }
        }
    }

    /// One host sync now.
    pub async fn sync_host_once(&self) -> Result<SyncOutcome, crate::error::ApolloError> {
        let client = self.client().await?;
        let outcome = self
            .games
            .sync
            .sync(&*client, self.games.sync_context())
            .await
            .map_err(|e| crate::error::ApolloError::Other(e.to_string()))?;
        match client.apps().await {
            Ok(a) => self.games.set_host_apps(&a.apps),
            Err(e) => tracing::warn!("host list after the sync not read: {e}"),
        }
        if !outcome.created.is_empty()
            || !outcome.adopted.is_empty()
            || !outcome.imported.is_empty()
        {
            // New ids or records reached the catalog.
            if let Some(folder) = &self.games.folder
                && let Err(e) = self.games.lock().export_json(&folder.join("catalog.json"))
            {
                tracing::warn!("catalog export failed: {e}");
            }
        }
        Ok(outcome)
    }

    pub fn games(&self) -> &Games {
        &self.games
    }
}

fn log_outcome(o: &SyncOutcome) {
    let quiet = o.created.is_empty()
        && o.adopted.is_empty()
        && o.updated.is_empty()
        && o.deleted.is_empty()
        && o.imported.is_empty()
        && o.failed.is_empty();
    if quiet {
        return;
    }
    tracing::info!(
        "host sync: created {:?}, took back {:?}, updated {:?}, deleted {:?}, imported {:?}, waiting {:?}",
        o.created,
        o.adopted,
        o.updated,
        o.deleted,
        o.imported,
        o.deferred
    );
    for (what, why) in &o.failed {
        tracing::warn!("host sync: {what}: {why}");
    }
}
