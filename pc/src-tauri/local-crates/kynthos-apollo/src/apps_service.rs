//! The service side of the Apps page (see apps.rs): listing, launching,
//! editing, adding and deleting Apollo apps, with saves held back while a
//! stream runs.

use crate::apps::{self, AppPatch, AppRow, PendingSummary, QueuedEdit, SaveOutcome};
use crate::client::{ApolloClient, app_uuid};
use crate::error::ApolloError;
use crate::extras;
use crate::links::{AppLink, SyncedFields};
use crate::profile::{self, GameEntry, LandscapeSettings, Orientation, Profile};
use crate::service::{ApolloService, CurrentSession, oriented};
use serde::Serialize;
use serde_json::Value;
use specta::Type;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use tracing::{info, warn};

type Result<T> = std::result::Result<T, ApolloError>;

/// How often a queued save checks whether the stream has ended.
const QUEUED_SAVE_RECHECK: std::time::Duration = std::time::Duration::from_secs(15);

/// What runs on the PC now, with the library game it belongs to.
#[derive(Debug, Clone, Serialize, Type)]
pub struct SessionNow {
    pub session: CurrentSession,
    pub game_key: Option<String>,
}

/// True while saving Apollo's app list would end something: an app runs on
/// the PC, or a device is connected (Desktop has no process to report).
async fn stream_busy(client: &ApolloClient) -> Result<bool> {
    let current = client.apps().await?.current_app;
    if !current.is_empty() {
        return Ok(true);
    }
    Ok(!client.connected_clients().await?.is_empty())
}

impl ApolloService {
    /// Every Apollo app, in Apollo's order.
    pub async fn app_rows(&self) -> Result<Vec<AppRow>> {
        let client = self.client().await?;
        let apps = client.apps().await?;
        // Games the library lists, by host entry, as link views of their catalog records.
        let links: HashMap<String, AppLink> = {
            let index = crate::views::host_index(&apps.apps);
            self.games
                .lock()
                .list(&kynthos_catalog::ListFilter::default())
                .unwrap_or_default()
                .iter()
                .filter(|r| crate::views::listed(r))
                .map(|r| {
                    let l = crate::views::link_view(r, crate::views::host_app_of(r, &index));
                    (l.apollo_uuid.clone(), l)
                })
                .collect()
        };
        let pending = self.pending_edits.lock().await.uuids();
        let index = crate::views::host_index(&apps.apps);
        let desktop_view = |uuid: &str, name: &str| {
            if !crate::screen_guard::is_desktop(name) {
                return None;
            }
            let rec = self.games.lock().find_by_host_app(uuid).ok().flatten()?;
            Some(crate::views::link_view(
                &rec,
                crate::views::host_app_of(&rec, &index),
            ))
        };
        Ok(apps
            .apps
            .iter()
            .filter_map(|a| {
                let uuid = app_uuid(a)?;
                let link = links.get(&uuid);
                let s = |k: &str| a.get(k).and_then(Value::as_str).unwrap_or_default();
                Some(AppRow {
                    name: s("name").to_string(),
                    cmd: s("cmd").to_string(),
                    working_dir: profile::unquote(s("working-dir")).to_string(),
                    kind: apps::kind(a),
                    shape: link.map_or_else(|| apps::current_shape(a), |l| l.orientation),
                    resolution_boost: LandscapeSettings::read(a).scale_factor,
                    elevated: a.get("elevated").and_then(Value::as_bool).unwrap_or(false),
                    quit_on_disconnect: a
                        .get("terminate-on-pause")
                        .and_then(Value::as_bool)
                        .unwrap_or(false),
                    save_backup_folder: apps::save_backup_dest(a),
                    image_file: crate::service::app_image_file(s("image-path"))
                        .map(|p| p.display().to_string()),
                    running: apps.current_app.eq_ignore_ascii_case(&uuid),
                    game_key: link.map(|l| l.game_key.clone()),
                    pending: pending.contains(&uuid),
                    desktop: desktop_view(&uuid, s("name")),
                    uuid,
                })
            })
            .collect())
    }

    /// What waits for the stream to end.
    pub async fn pending_saves(&self) -> PendingSummary {
        let q = self.pending_edits.lock().await;
        PendingSummary {
            uuids: q.uuids(),
            new_apps: q.new_names(),
        }
    }

    /// The running app with its library game, or `None`.
    pub async fn session_now(&self) -> Option<SessionNow> {
        let mut session = self.current_session().await?;
        let game_key = self
            .games
            .lock()
            .find_by_host_app(&session.app_uuid)
            .ok()
            .flatten()
            .map(|r| crate::views::game_key(&r));
        session.app_name = self.shown_name(&session.app_uuid, &session.app_name);
        Some(SessionNow { session, game_key })
    }

    /// The name to show for a host entry: its Kynthos name when one is set, else the host's.
    pub fn shown_name(&self, host_id: &str, host_name: &str) -> String {
        self.games
            .lock()
            .find_by_host_app(host_id)
            .ok()
            .flatten()
            .and_then(|r| r.streaming.display_name)
            .unwrap_or_else(|| host_name.to_string())
    }

    /// Starts an app on this PC. Refuses while another app runs: launching
    /// would end it, and with it any stream of it.
    pub async fn launch(&self, uuid: &str) -> Result<()> {
        let client = self.client().await?;
        let apps = client.apps().await?;
        let current = apps.current_app.clone();
        if current.eq_ignore_ascii_case(uuid) {
            return Ok(());
        }
        if !current.is_empty() {
            let name = apps
                .apps
                .iter()
                .find(|a| app_uuid(a).as_deref() == Some(current.as_str()))
                .and_then(|a| a.get("name").and_then(Value::as_str))
                .unwrap_or("Another app");
            let name = self.shown_name(&current, name);
            return Err(ApolloError::Other(format!(
                "{name} is running. Quit it first."
            )));
        }
        client.launch_app(uuid).await?;
        info!("Launched Apollo app {uuid} on this PC");
        Ok(())
    }

    /// Edits (`uuid`) or adds (`None`) an app. A picture is uploaded at once;
    /// the app list itself waits while a stream runs.
    pub async fn save_app_edit(
        self: &Arc<Self>,
        uuid: Option<String>,
        mut patch: AppPatch,
    ) -> Result<SaveOutcome> {
        apps::validate(&patch, uuid.is_none()).map_err(ApolloError::Other)?;
        // Kynthos's own fields never touch the host, so they are saved at once, stream or not.
        if let Some(id) = &uuid
            && (patch.display_name.is_some() || patch.sgdb_game_id.is_some())
        {
            let name = patch.display_name.take();
            self.catalog_set_kynthos_fields(id, name.as_deref(), patch.sgdb_game_id.take())?;
            if patch == AppPatch::default() {
                return Ok(SaveOutcome::Saved);
            }
        }
        let client = self.client().await?;
        if let Some(url) = patch.cover_url.clone() {
            let title = match (&patch.name, &uuid) {
                (Some(n), _) => n.clone(),
                (None, Some(u)) => SyncedFields::read(&self.current_app(&client, u).await?).name,
                (None, None) => String::new(),
            };
            let key = format!("app:{}", uuid.clone().unwrap_or_else(|| title.clone()));
            patch.image_path = self.upload_cover(&client, &key, &title, Some(&url)).await?;
        }
        let edit = match uuid {
            Some(u) => QueuedEdit::Edit(u, patch),
            None => QueuedEdit::Create(patch),
        };
        self.save_or_queue(&client, edit).await
    }

    /// Deletes an app from Apollo and forgets its library link.
    pub async fn delete_app_entry(self: &Arc<Self>, uuid: String) -> Result<SaveOutcome> {
        let client = self.client().await?;
        self.save_or_queue(&client, QueuedEdit::Delete(uuid)).await
    }

    async fn save_or_queue(
        self: &Arc<Self>,
        client: &ApolloClient,
        edit: QueuedEdit,
    ) -> Result<SaveOutcome> {
        if stream_busy(client).await? {
            self.queue(edit).await;
            return Ok(SaveOutcome::Queued);
        }
        self.apply_edit(client, edit).await?;
        Ok(SaveOutcome::Saved)
    }

    async fn queue(self: &Arc<Self>, edit: QueuedEdit) {
        let mut q = self.pending_edits.lock().await;
        q.add(edit);
        info!("Apollo app change queued until the stream ends");
        if q.waiting {
            return;
        }
        q.waiting = true;
        let svc = self.clone();
        tokio::spawn(async move { svc.apply_when_idle().await });
    }

    /// Waits until nothing runs and no device is connected, then writes every
    /// queued change. An unreachable Apollo counts as busy: better late than
    /// ending a stream.
    async fn apply_when_idle(self: Arc<Self>) {
        loop {
            tokio::time::sleep(QUEUED_SAVE_RECHECK).await;
            let Ok(client) = self.client().await else {
                continue;
            };
            if !matches!(stream_busy(&client).await, Ok(false)) {
                continue;
            }
            let edits = {
                let mut q = self.pending_edits.lock().await;
                q.waiting = false;
                std::mem::take(&mut q.edits)
            };
            for edit in edits {
                if let Err(e) = self.apply_edit(&client, edit).await {
                    warn!("A queued Apollo change failed: {e}");
                }
            }
            info!("Queued Apollo changes written after the stream ended");
            return;
        }
    }

    async fn apply_edit(&self, client: &ApolloClient, edit: QueuedEdit) -> Result<()> {
        match edit {
            QueuedEdit::Edit(uuid, patch) => self.apply_patch(client, &uuid, &patch).await,
            QueuedEdit::Create(patch) => self.create_from(client, &patch).await,
            QueuedEdit::Delete(uuid) => self.delete_now(client, &uuid).await,
        }
    }

    /// Writes `patch` onto the app's current Apollo entry and keeps its
    /// library link (title, shape, resolution boost) in step.
    async fn apply_patch(&self, client: &ApolloClient, uuid: &str, patch: &AppPatch) -> Result<()> {
        let before = self.current_app(client, uuid).await?;
        let patch = &apps::keeping_desktop_name(&before, patch);
        let link = self
            .games
            .lock()
            .find_by_host_app(uuid)
            .ok()
            .flatten()
            .map(|r| self.game_view(&r));
        let remembered = match &link {
            Some(l) => l.landscape.clone(),
            None => profile::landscape_guess(&before),
        };
        let landscape = apps::landscape_after(&remembered, patch);
        let shape_now = link
            .as_ref()
            .map_or_else(|| apps::current_shape(&before), |l| l.orientation);
        let shape = patch.shape.unwrap_or(shape_now);

        let mut app = apps::with_fields(&before, patch);
        if shape != shape_now && apps::takes_orientation(&before) {
            app = oriented(&app, shape, &landscape)?;
        }
        if patch.backup_off {
            app = extras::with_backup_prep_cmd(&app, None);
        } else if let Some(target) = &patch.backup {
            let name = SyncedFields::read(&app).name;
            app = extras::with_backup_prep_cmd(&app, Some(backup_entry(target, &name)?));
        }

        // Kynthos's own fields go into the catalog record first (it checks the backup path and can fail). Then the
        // host is written now (host-owned fields such as "run elevated" live only there). If that write fails the
        // catalog already holds the edit and the next sync writes it to the host.
        self.catalog_apply_app_patch(uuid, patch)?;
        client.save_app(&app).await?;
        info!("Saved Apollo app {uuid}");
        Ok(())
    }

    /// Adds a new app (the streaming profile) and, when it runs a program,
    /// links it so it shows in the Library.
    async fn create_from(&self, client: &ApolloClient, patch: &AppPatch) -> Result<()> {
        let name = patch.name.clone().unwrap_or_default();
        let base = profile::new_app(
            &GameEntry {
                name: &name,
                exe: Path::new(""),
                working_dir: Path::new(""),
                cover_path: None,
                uuid: "",
            },
            Profile::Full,
        );
        let mut app = apps::with_fields(&base, patch);
        if patch.cmd.as_deref().is_none_or(|c| c.trim().is_empty())
            && let Some(obj) = app.as_object_mut()
        {
            obj.remove("cmd");
        }
        if patch.working_dir.is_none() {
            let dir = profile::cmd_exe(&app)
                .and_then(|exe| Path::new(&exe).parent().map(Path::to_path_buf))
                .map(|d| apps::quote_dir(&d.display().to_string()))
                .unwrap_or_default();
            if let Some(obj) = app.as_object_mut() {
                obj.insert("working-dir".into(), serde_json::json!(dir));
            }
        }
        let landscape = apps::landscape_after(&LandscapeSettings::read(&app), patch);
        let shape = patch.shape.unwrap_or(Orientation::Landscape);
        if apps::takes_orientation(&app) {
            app = oriented(&app, shape, &landscape)?;
        }
        if let Some(target) = &patch.backup {
            app = extras::with_backup_prep_cmd(&app, Some(backup_entry(target, &name)?));
        }
        let uuid = client.create_app(&app).await?;
        info!("Added {name} to Apollo ({uuid})");
        // The sync imports the new entry into the catalog now (a game when it runs a program).
        if let Err(e) = self.sync_host_once().await {
            warn!("{name} is on the host; the catalog takes it at the next sync: {e}");
        }
        Ok(())
    }

    async fn delete_now(&self, client: &ApolloClient, uuid: &str) -> Result<()> {
        match client.delete_app(uuid).await {
            Ok(()) | Err(ApolloError::NotFound(_)) => {}
            Err(e) => return Err(e),
        }
        for r in self.catalog_forget_host_entry(uuid)? {
            if r.post_url.is_some() || r.install.folder.is_some() {
                extras::remove_shortcut(&r.title);
            }
        }
        info!("Deleted Apollo app {uuid}");
        Ok(())
    }
}

/// The prep-cmd that backs up `target` before each launch of `name`.
fn backup_entry(target: &apps::BackupTarget, name: &str) -> Result<Value> {
    let source = extras::checked_backup_path(&target.source).map_err(ApolloError::Other)?;
    let dest = extras::checked_backup_path(&target.dest).map_err(ApolloError::Other)?;
    let script: PathBuf = extras::install_backup_script()?;
    Ok(extras::backup_prep_cmd(&script, &source, &dest, name))
}
