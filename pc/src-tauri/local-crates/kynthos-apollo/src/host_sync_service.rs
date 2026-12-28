//! `HostSyncService`: runs the one-way sync against the catalog, and prepares streams in a one-off shape
//! (docs/architecture/game-catalog.md, step 4: HostSync and StreamStarter).
//!
//! The phone or TV starts a stream itself, by connecting to the host entry. Before that, it may ask Kynthos for a
//! one-off shape (portrait for a phone game normally played landscape). `prepare_stream` writes that shape to the
//! entry and holds the game, so a sync does not undo it before the device connects. The hold ends once the stream
//! is over (after at least `min_hold`, nothing of the game running and no device connected); the next sync then puts
//! the normal entry back. That replaces the old separate restore timer.

use crate::error::ApolloError;
use crate::host_sync::{HostApi, SyncContext, SyncPlan, apply, desired_entry, import_record, plan};
use chrono::Utc;
use kynthos_catalog::{CatalogError, CatalogStore, GameId, ImportItem, ListFilter, Orientation};
use std::collections::HashMap;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

#[derive(Debug, thiserror::Error)]
pub enum SyncError {
    #[error(transparent)]
    Host(#[from] ApolloError),
    #[error(transparent)]
    Catalog(#[from] CatalogError),
    #[error("that game is not in the catalog")]
    NotFound,
    #[error("{0} has no streaming host entry yet")]
    NoEntry(String),
    #[error("{0} is streaming now; its shape can change once the stream ends")]
    Streaming(String),
    #[error("{0}")]
    Invalid(String),
}

/// What one sync did.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct SyncOutcome {
    pub created: Vec<String>,
    /// Earlier entries a game took back (a create whose id was lost).
    pub adopted: Vec<String>,
    pub updated: Vec<String>,
    pub deleted: Vec<String>,
    pub imported: Vec<String>,
    pub deferred: Vec<(String, String)>,
    pub failed: Vec<(String, String)>,
}

struct Hold {
    since: Instant,
    uuid: String,
}

pub struct HostSyncService {
    store: Arc<Mutex<CatalogStore>>,
    holds: Mutex<HashMap<GameId, Hold>>,
    /// One sync or stream preparation at a time, so two never plan the same entry or undo each other.
    busy: tokio::sync::Mutex<()>,
    /// The least time a prepared shape is kept, so the device has time to connect.
    min_hold: Duration,
}

/// A prepared shape is never kept longer than this, even if the host cannot say whether a device is connected.
const MAX_HOLD: Duration = Duration::from_secs(6 * 60 * 60);

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

impl HostSyncService {
    pub fn new(store: Arc<Mutex<CatalogStore>>) -> Self {
        Self::with_min_hold(store, Duration::from_secs(90))
    }

    pub fn with_min_hold(store: Arc<Mutex<CatalogStore>>, min_hold: Duration) -> Self {
        Self {
            store,
            holds: Mutex::new(HashMap::new()),
            busy: tokio::sync::Mutex::new(()),
            min_hold,
        }
    }

    /// One sync: frees holds whose stream is over, plans against the host's current list, writes the changes, then
    /// stores the ids of new and taken-back entries and imports unknown entries into the catalog.
    pub async fn sync(
        &self,
        host: &impl HostApi,
        ctx: SyncContext,
    ) -> Result<SyncOutcome, SyncError> {
        let _busy = self.busy.lock().await;
        let apps = host.apps().await?;
        let (records, removed) = {
            let store = lock(&self.store);
            let all = ListFilter {
                kind: None,
                include_hidden: true,
            };
            (store.list(&all)?, store.removed()?)
        };
        self.release_idle_holds(host, &apps.current_app, &records)
            .await;
        let mut ctx = ctx;
        ctx.held = lock(&self.holds).keys().cloned().collect();
        let SyncPlan {
            changes,
            deferred,
            problems,
        } = plan(&records, &removed, &apps, &ctx);
        let report = apply(
            host,
            &SyncPlan {
                changes,
                deferred: Vec::new(),
                problems: Vec::new(),
            },
        )
        .await;

        let mut outcome = SyncOutcome {
            updated: report.updated,
            deleted: report.deleted,
            deferred,
            failed: report.failed,
            ..Default::default()
        };
        outcome.failed.extend(problems);
        let now = Utc::now();
        let store = &mut *lock(&self.store);
        for (made, list) in [(report.created, true), (report.adopted, false)] {
            for (id, uuid) in made {
                let title = store
                    .get(&id)
                    .ok()
                    .flatten()
                    .map(|r| r.title)
                    .unwrap_or_default();
                let key = format!("apollo:{uuid}");
                let written = store.modify(&id, now, |r| {
                    r.streaming.host_app_uuid = Some(uuid.clone());
                    if !r.keys.contains(&key) {
                        r.keys.push(key.clone());
                    }
                    Ok(())
                });
                match (written, list) {
                    (Ok(_), true) => outcome.created.push(title),
                    (Ok(_), false) => outcome.adopted.push(title),
                    // The entry exists; the next sync takes it back by name and command.
                    (Err(e), _) => outcome
                        .failed
                        .push((title, format!("on the host, but its id was not saved: {e}"))),
                }
            }
        }
        let items: Vec<ImportItem> = report
            .to_import
            .iter()
            .filter_map(|app| import_record(app, now))
            .map(|record| ImportItem {
                record,
                plays: Vec::new(),
            })
            .collect();
        if !items.is_empty() {
            match store.import(&items, now) {
                Ok(summary) => {
                    for id in summary.added {
                        if let Ok(Some(r)) = store.get(&id) {
                            outcome.imported.push(r.title);
                        }
                    }
                }
                Err(e) => outcome
                    .failed
                    .push(("Host entries to import".into(), e.to_string())),
            }
        }
        Ok(outcome)
    }

    /// Writes a one-off `shape` to a game's host entry just before a device streams it, and holds the game so no
    /// sync undoes it until the stream is over. The game's own shape is not changed. Refused while the game is
    /// streaming (rewriting its entry mid-stream can restart the session).
    pub async fn prepare_stream(
        &self,
        host: &impl HostApi,
        id: &GameId,
        shape: Orientation,
        ctx: &SyncContext,
    ) -> Result<(), SyncError> {
        let _busy = self.busy.lock().await;
        let mut rec = lock(&self.store).get(id)?.ok_or(SyncError::NotFound)?;
        let uuid = rec
            .streaming
            .host_app_uuid
            .clone()
            .ok_or_else(|| SyncError::NoEntry(rec.title.clone()))?;
        let apps = host.apps().await?;
        if apps.current_app.trim().eq_ignore_ascii_case(uuid.trim()) {
            return Err(SyncError::Streaming(rec.title.clone()));
        }
        let existing = apps
            .apps
            .iter()
            .find(|a| crate::client::app_uuid(a).is_some_and(|u| u.eq_ignore_ascii_case(&uuid)))
            .ok_or_else(|| SyncError::NoEntry(rec.title.clone()))?;
        rec.streaming.orientation = shape;
        let entry = desired_entry(&rec, Some(existing), ctx).map_err(SyncError::Invalid)?;
        // Hold first, so nothing can undo the shape between writing it and the device connecting.
        lock(&self.holds).insert(
            id.clone(),
            Hold {
                since: Instant::now(),
                uuid,
            },
        );
        if let Err(e) = host.save_app(&entry).await {
            lock(&self.holds).remove(id);
            return Err(e.into());
        }
        Ok(())
    }

    /// Ends whatever is streaming.
    pub async fn end_stream(&self, host: &impl HostApi) -> Result<(), SyncError> {
        Ok(host.close_app().await?)
    }

    /// Games currently held for a stream.
    pub fn held(&self) -> Vec<GameId> {
        lock(&self.holds).keys().cloned().collect()
    }

    /// Frees the holds of streams that are over: older than `min_hold`, the game not running and no device
    /// connected. Holds of games no longer in the catalog, and holds older than `MAX_HOLD`, always go.
    async fn release_idle_holds(
        &self,
        host: &impl HostApi,
        current_app: &str,
        records: &[kynthos_catalog::GameRecord],
    ) {
        {
            let mut holds = lock(&self.holds);
            holds.retain(|id, h| {
                h.since.elapsed() < MAX_HOLD && records.iter().any(|r| &r.id == id)
            });
        }
        let due: Vec<(GameId, String)> = lock(&self.holds)
            .iter()
            .filter(|(_, h)| h.since.elapsed() >= self.min_hold)
            .map(|(id, h)| (id.clone(), h.uuid.clone()))
            .collect();
        if due.is_empty() {
            return;
        }
        // A device still connected may be about to start (or restart) the game: keep every hold until none is.
        match host.connected_clients().await {
            Ok(c) if c.is_empty() => {}
            Ok(_) => return,
            Err(e) => {
                tracing::warn!("cannot tell whether a device is streaming, holds kept: {e}");
                return;
            }
        }
        let mut holds = lock(&self.holds);
        for (id, uuid) in due {
            if !uuid.eq_ignore_ascii_case(current_app.trim()) {
                holds.remove(&id);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::client::AppsResponse;
    use kynthos_catalog::{GameRecord, Kind, Source};
    use serde_json::{Value, json};

    #[derive(Default)]
    struct FakeHost {
        apps: Mutex<Vec<Value>>,
        current: Mutex<String>,
        clients: Mutex<Vec<String>>,
        closed: Mutex<bool>,
        lose_uuid: Mutex<bool>,
    }

    impl HostApi for FakeHost {
        async fn apps(&self) -> Result<AppsResponse, ApolloError> {
            Ok(AppsResponse {
                apps: lock(&self.apps).clone(),
                current_app: lock(&self.current).clone(),
                ..Default::default()
            })
        }
        async fn save_app(&self, app: &Value) -> Result<(), ApolloError> {
            let uuid = crate::client::app_uuid(app).unwrap_or_default();
            let mut apps = lock(&self.apps);
            if let Some(a) = apps
                .iter_mut()
                .find(|a| crate::client::app_uuid(a).unwrap_or_default() == uuid)
            {
                *a = app.clone();
            }
            Ok(())
        }
        async fn create_app(&self, app: &Value) -> Result<String, ApolloError> {
            let mut a = app.clone();
            a["uuid"] = json!("NEW-1");
            lock(&self.apps).push(a);
            if *lock(&self.lose_uuid) {
                // Saved on the host, but the id never comes back (the half-way failure).
                return Err(ApolloError::NotFound("lost".into()));
            }
            Ok("NEW-1".into())
        }
        async fn delete_app(&self, uuid: &str) -> Result<(), ApolloError> {
            lock(&self.apps).retain(|a| crate::client::app_uuid(a).as_deref() != Some(uuid));
            Ok(())
        }
        async fn connected_clients(&self) -> Result<Vec<String>, ApolloError> {
            Ok(lock(&self.clients).clone())
        }
        async fn close_app(&self) -> Result<(), ApolloError> {
            *lock(&self.closed) = true;
            lock(&self.current).clear();
            Ok(())
        }
    }

    const PAL: &str = "F8376A95-AF76-7827-9501-0FE6CA367C8E";

    fn setup() -> (HostSyncService, FakeHost, GameId) {
        let host = FakeHost::default();
        lock(&host.apps).push(json!({"name": "Palworld", "uuid": PAL,
            "cmd": r#""D:\Games\Palworld\Palworld.exe""#, "working-dir": r#""D:\Games\Palworld""#,
            "elevated": true}));
        let mut store = CatalogStore::open_in_memory().unwrap();
        let mut rec = import_record(&lock(&host.apps)[0], Utc::now()).unwrap();
        rec.title = "Palworld".into();
        store.insert(&rec, Utc::now()).unwrap();
        let svc = HostSyncService::with_min_hold(Arc::new(Mutex::new(store)), Duration::ZERO);
        (svc, host, rec.id)
    }

    fn ctx() -> SyncContext {
        SyncContext {
            display_script: Some(r"C:\cfg\kynthos-display-mode.ps1".into()),
            host_config_dir: r"C:\Program Files\Apollo\config".into(),
            ..Default::default()
        }
    }

    #[tokio::test]
    async fn a_one_off_shape_lasts_until_the_stream_is_over_then_the_normal_entry_returns() {
        let (svc, host, id) = setup();
        svc.prepare_stream(&host, &id, Orientation::Portrait, &ctx())
            .await
            .unwrap();
        assert_eq!(
            lock(&host.apps)[0]["virtual-display"],
            true,
            "portrait needs the virtual display"
        );

        // The device connects and streams: the sync leaves the prepared entry alone.
        lock(&host.clients).push("Example Phone".into());
        *lock(&host.current) = PAL.into();
        let during = svc.sync(&host, ctx()).await.unwrap();
        assert!(during.updated.is_empty());
        assert_eq!(during.deferred.len(), 1);
        assert_eq!(lock(&host.apps)[0]["virtual-display"], true);

        // The stream ends and the device leaves: the hold goes and the normal entry is written back.
        lock(&host.clients).clear();
        lock(&host.current).clear();
        let after = svc.sync(&host, ctx()).await.unwrap();
        assert_eq!(after.updated, vec!["Palworld".to_string()]);
        assert_eq!(lock(&host.apps)[0]["virtual-display"], false);
        assert!(svc.held().is_empty());
        let record = lock(&svc.store).get(&id).unwrap().unwrap();
        assert_eq!(
            record.streaming.orientation,
            Orientation::Landscape,
            "the game's own shape is unchanged"
        );
    }

    #[tokio::test]
    async fn a_hold_is_kept_while_a_device_is_still_connected() {
        let (svc, host, id) = setup();
        svc.prepare_stream(&host, &id, Orientation::Portrait, &ctx())
            .await
            .unwrap();
        lock(&host.clients).push("Sharp Google TV".into());
        svc.sync(&host, ctx()).await.unwrap();
        assert_eq!(svc.held(), vec![id]);
    }

    #[tokio::test]
    async fn a_new_game_gets_its_entry_and_the_catalog_learns_the_uuid() {
        let (svc, host, _) = setup();
        let mut g = GameRecord::draft("Hades II", Kind::Game, Source::Manual, Utc::now());
        g.install.program = Some(r"D:\Games\Hades II\Hades2.exe".into());
        lock(&svc.store).insert(&g, Utc::now()).unwrap();
        lock(&host.apps).push(json!({"name": "Web Page App", "uuid": "WEB-1"}));
        let out = svc.sync(&host, ctx()).await.unwrap();
        assert_eq!(out.created, vec!["Hades II".to_string()]);
        assert_eq!(out.imported, vec!["Web Page App".to_string()]);
        let stored = lock(&svc.store).get(&g.id).unwrap().unwrap();
        assert_eq!(stored.streaming.host_app_uuid.as_deref(), Some("NEW-1"));
        assert!(stored.keys.contains(&"apollo:NEW-1".to_string()));
        let again = svc.sync(&host, ctx()).await.unwrap();
        assert_eq!(
            again,
            SyncOutcome::default(),
            "a second sync has nothing to do"
        );
    }

    #[tokio::test]
    async fn a_removed_game_loses_its_host_entry() {
        let (svc, host, id) = setup();
        lock(&svc.store).remove(&id, Utc::now()).unwrap();
        let out = svc.sync(&host, ctx()).await.unwrap();
        assert_eq!(out.deleted, vec!["Palworld".to_string()]);
        assert!(lock(&host.apps).is_empty());
    }

    #[tokio::test]
    async fn a_create_that_loses_its_id_is_taken_back_next_time_not_duplicated() {
        let (svc, host, _) = setup();
        let mut g = GameRecord::draft("Hades II", Kind::Game, Source::Manual, Utc::now());
        g.install.program = Some(r"D:\Games\Hades II\Hades2.exe".into());
        lock(&svc.store).insert(&g, Utc::now()).unwrap();
        *lock(&host.lose_uuid) = true;
        let first = svc.sync(&host, ctx()).await.unwrap();
        assert_eq!(first.failed.len(), 1);
        *lock(&host.lose_uuid) = false;
        let second = svc.sync(&host, ctx()).await.unwrap();
        assert_eq!(second.adopted, vec!["Hades II".to_string()]);
        assert!(second.created.is_empty() && second.imported.is_empty());
        assert_eq!(
            lock(&host.apps).len(),
            2,
            "Palworld and one Hades II, not two"
        );
        let stored = lock(&svc.store).get(&g.id).unwrap().unwrap();
        assert_eq!(stored.streaming.host_app_uuid.as_deref(), Some("NEW-1"));
    }

    #[tokio::test]
    async fn a_game_streaming_now_is_not_prepared_again() {
        let (svc, host, id) = setup();
        *lock(&host.current) = PAL.to_lowercase();
        let err = svc
            .prepare_stream(&host, &id, Orientation::Portrait, &ctx())
            .await
            .unwrap_err();
        assert!(matches!(err, SyncError::Streaming(_)));
        assert!(svc.held().is_empty());
    }

    #[tokio::test]
    async fn a_hold_for_a_game_removed_from_the_catalog_goes() {
        let (svc, host, id) = setup();
        svc.prepare_stream(&host, &id, Orientation::Portrait, &ctx())
            .await
            .unwrap();
        lock(&host.clients).push("TV".into());
        lock(&svc.store).remove(&id, Utc::now()).unwrap();
        svc.sync(&host, ctx()).await.unwrap();
        assert!(svc.held().is_empty());
    }

    #[tokio::test]
    async fn ending_a_stream_closes_the_running_app() {
        let (svc, host, _) = setup();
        *lock(&host.current) = PAL.into();
        svc.end_stream(&host).await.unwrap();
        assert!(*lock(&host.closed));
    }
}
