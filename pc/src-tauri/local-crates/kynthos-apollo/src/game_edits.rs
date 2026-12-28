//! Game edits on the catalog (docs/architecture/game-catalog.md, 5b). The `ApolloService` methods the phone, TV
//! and PC call keep their names and answers and use these: change the record, ask for a host sync
//! (`Games::changed`), answer with the old link view.

use crate::error::ApolloError;
use crate::links::AppLink;
use crate::profile::Orientation as OldOrientation;
use crate::service::{ApolloService, GameOptions, GamePatch, RESOLUTION_BOOSTS};
use crate::views;
use kynthos_catalog::{Art, CatalogError, GameId, GameRecord, Orientation, Source};

type Result<T> = std::result::Result<T, ApolloError>;

/// The art shape that holds the host-ready cover file (a local PNG), so the sync points the host entry at it.
pub const HOST_COVER: &str = "host-cover";
/// The art entry that holds per-game Art studio preferences (focus point and logo style).
pub const ART_STUDIO: &str = "art-studio";

#[derive(Debug, Clone, Default, serde::Serialize, serde::Deserialize)]
pub(crate) struct StudioPrefs {
    #[serde(default)]
    pub focus: Option<[f32; 2]>,
    #[serde(default)]
    pub logo_style: Option<String>,
}

pub(crate) fn read_studio_prefs(rec: &GameRecord) -> StudioPrefs {
    rec.art
        .iter()
        .find(|a| a.shape == ART_STUDIO)
        .and_then(|a| a.crop.as_ref())
        .and_then(|v| serde_json::from_value::<StudioPrefs>(v.clone()).ok())
        .unwrap_or_default()
}

pub(crate) fn write_studio_prefs(rec: &mut GameRecord, prefs: StudioPrefs) {
    if prefs.focus.is_none() && prefs.logo_style.is_none() {
        rec.art.retain(|a| a.shape != ART_STUDIO);
        return;
    }
    let val = serde_json::to_value(&prefs).ok();
    match rec.art.iter_mut().find(|a| a.shape == ART_STUDIO) {
        Some(a) => {
            a.chosen = None;
            a.auto = None;
            a.crop = val;
        }
        None => rec.art.push(Art {
            shape: ART_STUDIO.to_string(),
            chosen: None,
            auto: None,
            crop: val,
        }),
    }
}

fn catalog(e: CatalogError) -> ApolloError {
    match e {
        CatalogError::NotFound(id) => ApolloError::NotFound(format!("No game {id}")),
        other => ApolloError::Other(other.to_string()),
    }
}

fn new_shape(o: OldOrientation) -> Orientation {
    match o {
        OldOrientation::Landscape => Orientation::Landscape,
        OldOrientation::Portrait => Orientation::Portrait,
    }
}

fn old_shape(o: Orientation) -> OldOrientation {
    match o {
        Orientation::Landscape => OldOrientation::Landscape,
        Orientation::Portrait => OldOrientation::Portrait,
    }
}

/// Sets one art shape's chosen picture (and crop), keeping its automatic pick.
pub fn set_art_choice(
    rec: &mut GameRecord,
    shape: &str,
    chosen: Option<String>,
    crop: Option<serde_json::Value>,
) {
    match rec.art.iter_mut().find(|a| a.shape == shape) {
        Some(a) => {
            a.chosen = chosen;
            a.crop = crop;
        }
        None => rec.art.push(Art {
            shape: shape.to_string(),
            chosen,
            auto: None,
            crop,
        }),
    }
}

/// Sets a game's confirmed download page, adds it to the keys when absent, and marks a game only imported from
/// the host as a repack game. Every other source stays as it was.
pub fn confirm_post_on(rec: &mut GameRecord, href: &str) {
    rec.post_url = Some(href.to_string());
    if !rec.keys.iter().any(|k| k.eq_ignore_ascii_case(href)) {
        rec.keys.push(href.to_string());
    }
    if rec.source == Source::Host {
        rec.source = Source::Repack;
    }
}

impl ApolloService {
    /// The record a game key names (any older key, a download page, `apollo:<id>` or `id:<GameId>`).
    pub(crate) fn game_record(&self, game_key: &str) -> Result<GameRecord> {
        views::resolve(&self.games.lock(), game_key)
            .map_err(catalog)?
            .ok_or_else(|| ApolloError::NotFound(format!("No game {game_key}")))
    }

    /// The old link view of a record, with the host's entry when Kynthos has seen it.
    pub(crate) fn game_view(&self, rec: &GameRecord) -> AppLink {
        let hosts = self.games.host_apps();
        views::link_view(rec, views::host_app_of(rec, &hosts))
    }

    /// Changes one game in the catalog, asks for a host sync and answers with its view.
    pub(crate) fn edit_game(
        &self,
        game_key: &str,
        f: impl FnOnce(&mut GameRecord) -> std::result::Result<(), String>,
    ) -> Result<AppLink> {
        let id = self.game_record(game_key)?.id;
        let stored = self
            .games
            .lock()
            .modify(&id, chrono::Utc::now(), |r| {
                f(r).map_err(CatalogError::Invalid)
            })
            .map_err(catalog)?;
        self.games.changed();
        Ok(self.game_view(&stored))
    }

    pub(crate) fn catalog_set_orientation(
        &self,
        game_key: &str,
        o: OldOrientation,
    ) -> Result<AppLink> {
        self.edit_game(game_key, |r| {
            r.streaming.orientation = new_shape(o);
            Ok(())
        })
    }

    pub(crate) fn catalog_game_options(&self, game_key: &str) -> Result<GameOptions> {
        let r = self.game_record(game_key)?;
        Ok(GameOptions {
            game_key: views::game_key(&r),
            default_shape: old_shape(r.streaming.orientation),
            resolution_boost: u64::from(r.streaming.resolution_boost),
            quit_on_disconnect: r.streaming.quit_on_disconnect,
            save_backup_folder: r.install.backup_saves_first.then(|| {
                self.games
                    .saves_root
                    .join(kynthos_launch::saves::safe_file_name(&r.title))
                    .display()
                    .to_string()
            }),
            last_backup: kynthos_launch::saves::latest_backup(&self.games.saves_root, &r.title)
                .map(|at| at.format("%Y-%m-%dT%H:%M:%S").to_string()),
            program_path: program_path(&r),
        })
    }

    /// Copies the game's saves now (no 3 hour wait). Needs "Back up saves first" turned on for the game.
    pub(crate) fn catalog_backup_saves_now(&self, game_key: &str) -> Result<()> {
        use kynthos_launch::saves::{BackupOutcome, BackupPolicy, back_up};
        let r = self.game_record(game_key)?;
        let source = r
            .install
            .save_folder
            .as_deref()
            .map(|s| s.trim().trim_matches('"'))
            .filter(|s| r.install.backup_saves_first && !s.is_empty())
            .ok_or_else(|| ApolloError::Other("Save backup is not set up for this game".into()))?;
        let outcome = back_up(
            std::path::Path::new(source),
            &self.games.saves_root,
            &r.title,
            chrono::Local::now(),
            BackupPolicy::unthrottled(),
        )
        .map_err(|e| ApolloError::Other(format!("Could not back up the saves: {e}")))?;
        match outcome {
            BackupOutcome::SourceMissing => Err(ApolloError::Other(
                "The save folder is not there yet".into(),
            )),
            _ => Ok(()),
        }
    }

    pub(crate) fn catalog_set_game_options(
        &self,
        game_key: &str,
        resolution_boost: Option<u64>,
        quit_on_disconnect: Option<bool>,
    ) -> Result<GameOptions> {
        if let Some(b) = resolution_boost
            && !RESOLUTION_BOOSTS.contains(&b)
        {
            return Err(ApolloError::Other(format!(
                "Resolution boost must be one of {RESOLUTION_BOOSTS:?}"
            )));
        }
        self.edit_game(game_key, |r| {
            if let Some(b) = resolution_boost {
                r.streaming.resolution_boost = b as u16;
            }
            if let Some(q) = quit_on_disconnect {
                r.streaming.quit_on_disconnect = q;
            }
            Ok(())
        })?;
        self.catalog_game_options(game_key)
    }

    /// Turns the save backup before each launch on (`source` is the save folder) or off. Backups go to Kynthos's
    /// one backups folder, a folder per game, for launches on this PC and streams alike.
    pub(crate) fn catalog_set_save_backup(
        &self,
        game_key: &str,
        source: Option<String>,
    ) -> Result<AppLink> {
        let source = match source {
            Some(s) => Some(crate::extras::checked_backup_path(&s).map_err(ApolloError::Other)?),
            None => None,
        };
        self.edit_game(game_key, |r| {
            match source {
                Some(s) => {
                    r.install.save_folder = Some(s);
                    r.install.backup_saves_first = true;
                }
                None => r.install.backup_saves_first = false,
            }
            Ok(())
        })
    }

    /// The save-copies switch, keeping the folder. Refused when no folder was ever chosen.
    pub fn set_saves_on(&self, game_key: &str, on: bool) -> Result<()> {
        let folder = self.game_record(game_key)?.install.save_folder;
        let source = folder.map(|s| s.trim().trim_matches('"').to_string());
        match (on, source.filter(|s| !s.is_empty())) {
            (true, None) => Err(ApolloError::Other(
                "Choose the save folder on the PC first, on the game's page in Kynthos".into(),
            )),
            (true, source) => self.catalog_set_save_backup(game_key, source).map(|_| ()),
            (false, _) => self.catalog_set_save_backup(game_key, None).map(|_| ()),
        }
    }

    /// The catalog id a game key names.
    pub fn catalog_id(&self, game_key: &str) -> Result<kynthos_catalog::GameId> {
        self.game_record(game_key).map(|r| r.id)
    }

    /// The fields only Kynthos uses: the shown name and the SteamGridDB game id (empty and 0 clear them). A new id
    /// drops the automatic pictures; pictures picked by hand stay.
    pub(crate) fn catalog_set_kynthos_fields(
        &self,
        host_id: &str,
        display_name: Option<&str>,
        sgdb_game_id: Option<u64>,
    ) -> Result<()> {
        let rec = self
            .games
            .lock()
            .find_by_host_app(host_id)
            .map_err(catalog)?
            .ok_or_else(|| ApolloError::NotFound(format!("Host app {host_id}")))?;
        self.edit_game(&format!("{}{}", views::ID_KEY, rec.id), |r| {
            if let Some(name) = display_name {
                r.streaming.display_name = kynthos_catalog::normalise_display_name(name);
            }
            if let Some(id) = sgdb_game_id {
                let id = (id != 0).then_some(id);
                if r.streaming.sgdb_game_id != id {
                    r.streaming.sgdb_game_id = id;
                    for a in &mut r.art {
                        a.auto = None;
                    }
                }
            }
            Ok(())
        })?;
        if sgdb_game_id.is_some() {
            self.forget_art_misses();
        }
        Ok(())
    }

    /// A new name, program or working folder (a new program starts with no arguments, its folder by default).
    pub(crate) fn catalog_update_game(&self, game_key: &str, patch: GamePatch) -> Result<AppLink> {
        self.edit_game(game_key, |r| {
            if let Some(name) = patch.name.filter(|n| !n.trim().is_empty())
                && name.trim() != r.title
            {
                r.title = name.trim().to_string();
                // Automatic pictures were found by the old name.
                for a in &mut r.art {
                    a.auto = None;
                }
            }
            if let Some(exe) = &patch.exe {
                r.install.program = Some(exe.trim().trim_matches('"').to_string());
                r.install.arguments.clear();
                r.install.emulator = None;
            }
            let folder = patch.working_dir.or_else(|| {
                patch.exe.as_ref().and_then(|e| {
                    std::path::Path::new(e.trim().trim_matches('"'))
                        .parent()
                        .map(|p| p.display().to_string())
                })
            });
            if let Some(dir) = folder {
                r.install.working_folder = Some(dir.trim().trim_matches('"').to_string());
            }
            Ok(())
        })
    }

    /// The automatic pick for one shape (SteamGridDB's top picture), kept apart from the choice.
    pub(crate) fn catalog_set_art_auto(
        &self,
        game_key: &str,
        shape: &str,
        url: &str,
    ) -> Result<()> {
        let id = self.game_record(game_key)?.id;
        let (shape, url) = (shape.to_string(), url.to_string());
        // Not a host change: no sync, only the backup export.
        self.games
            .lock()
            .modify(&id, chrono::Utc::now(), |r| {
                match r.art.iter_mut().find(|a| a.shape == shape) {
                    Some(a) => a.auto = Some(url),
                    None => r.art.push(Art {
                        shape,
                        chosen: None,
                        auto: Some(url),
                        crop: None,
                    }),
                }
                Ok(())
            })
            .map_err(catalog)?;
        Ok(())
    }

    /// Chooses the picture for one shape (no crop), or with `crop` a cropped one (the crop names its picture).
    pub(crate) fn catalog_set_art(
        &self,
        game_key: &str,
        shape: &str,
        url: &str,
        crop: Option<&crate::crop::ArtCrop>,
    ) -> Result<()> {
        let crop = match crop {
            Some(c) => {
                Some(serde_json::to_value(c).map_err(|e| ApolloError::Other(e.to_string()))?)
            }
            None => None,
        };
        let (shape, url) = (shape.to_string(), url.to_string());
        self.edit_game(game_key, |r| {
            set_art_choice(r, &shape, Some(url), crop);
            Ok(())
        })
        .map(|_| ())
    }

    /// "Back to automatic": forgets a shape's chosen picture and its crop.
    pub(crate) fn catalog_clear_art(&self, game_key: &str, shape: &str) -> Result<()> {
        let shape = shape.to_string();
        self.edit_game(game_key, |r| {
            if let Some(a) = r.art.iter_mut().find(|a| a.shape == shape) {
                a.chosen = None;
                a.crop = None;
            }
            Ok(())
        })
        .map(|_| ())
    }

    /// Saves or clears the game's Art studio focus point.
    pub(crate) fn catalog_set_focus(
        &self,
        game_key: &str,
        focus: Option<[f32; 2]>,
    ) -> Result<AppLink> {
        self.edit_game(game_key, |r| {
            let mut prefs = read_studio_prefs(r);
            prefs.focus = focus;
            write_studio_prefs(r, prefs);
            Ok(())
        })
    }

    /// Saves or clears the game's Art studio logo style.
    pub(crate) fn catalog_set_logo_style(
        &self,
        game_key: &str,
        logo_style: Option<String>,
    ) -> Result<AppLink> {
        self.edit_game(game_key, |r| {
            let mut prefs = read_studio_prefs(r);
            prefs.logo_style = logo_style;
            write_studio_prefs(r, prefs);
            Ok(())
        })
    }

    /// Remembers the host-ready cover file and the picture it was made from.
    pub(crate) fn catalog_set_cover(
        &self,
        game_key: &str,
        url: &str,
        host_file: &str,
    ) -> Result<AppLink> {
        let (url, file) = (url.to_string(), host_file.to_string());
        self.edit_game(game_key, |r| {
            set_art_choice(r, "portrait", Some(url), None);
            set_art_choice(r, HOST_COVER, Some(file), None);
            Ok(())
        })
    }

    /// "This is the game's download page": records the post on the game so it is checked for updates. The post
    /// joins the game's keys. Answers with the game's key afterwards (it becomes the post when the game had no
    /// older key of its own).
    pub fn confirm_source_post(&self, game_key: &str, href: &str) -> Result<String> {
        let href = href.trim().to_string();
        if !href.starts_with("http") {
            return Err(ApolloError::Other(
                "A download page link starts with http".into(),
            ));
        }
        let link = self.edit_game(game_key, |r| {
            confirm_post_on(r, &href);
            Ok(())
        })?;
        Ok(link.game_key)
    }

    /// Hides a game from Kynthos's lists; its host entry and history stay.
    pub(crate) fn catalog_hide(&self, game_key: &str) -> Result<()> {
        self.edit_game(game_key, |r| {
            r.hidden = true;
            Ok(())
        })
        .map(|_| ())
    }

    /// Shows a hidden game again, or links a game to an existing host entry. When another record already holds
    /// that entry (it was imported from the host on its own), the two are joined: plays, art and keys move over.
    pub(crate) fn catalog_link_to_host(&self, game_key: &str, app_id: &str) -> Result<AppLink> {
        let rec = self.game_record(game_key)?;
        let holder = self
            .games
            .lock()
            .find_by_host_app(app_id)
            .map_err(catalog)?;
        let now = chrono::Utc::now();
        let joined = match holder {
            Some(h) if h.id != rec.id => self
                .games
                .lock()
                .merge(&h.id, &rec.id, now)
                .map_err(catalog)?,
            _ => rec,
        };
        let id = joined.id.clone();
        let uuid = app_id.trim().to_string();
        let stored = self
            .games
            .lock()
            .modify(&id, now, |r| {
                r.hidden = false;
                // Linking to a different entry moves the record over to it (the old keys stay).
                r.streaming.host_app_uuid = Some(uuid.clone());
                let key = format!("apollo:{uuid}");
                if !r.keys.iter().any(|k| k.eq_ignore_ascii_case(&key)) {
                    r.keys.push(key);
                }
                Ok(())
            })
            .map_err(catalog)?;
        self.games.changed();
        Ok(self.game_view(&stored))
    }

    /// Removes a game from the catalog; the next host sync deletes its host entry. Its history stays in the
    /// removed record. Refused for entries made on the host (hide those instead), as before.
    pub(crate) fn catalog_remove(&self, game_key: &str) -> Result<GameRecord> {
        let rec = self.game_record(game_key)?;
        if game_key.starts_with("apollo:")
            && rec.post_url.is_none()
            && rec.install.folder.is_none()
        {
            return Err(ApolloError::Other(
                "This app was made on the streaming host, so Kynthos will not delete it here. Use Hide from Kynthos, or Delete from the host on the Apps page.".into(),
            ));
        }
        self.games
            .lock()
            .remove(&rec.id, chrono::Utc::now())
            .map_err(catalog)?;
        self.games.changed();
        Ok(rec)
    }

    /// Host entries that belong to a game Kynthos installed or added (entries only imported from the host can
    /// still be taken over by the game they run).
    pub(crate) fn taken_host_ids(&self) -> std::collections::HashSet<String> {
        let views: Vec<AppLink> = self
            .games
            .lock()
            .list(&kynthos_catalog::ListFilter {
                kind: None,
                include_hidden: true,
            })
            .unwrap_or_default()
            .iter()
            .filter(|r| r.streaming.host_app_uuid.is_some())
            .map(|r| views::link_view(r, None))
            .collect();
        crate::host_match::taken_uuids(views.iter())
    }

    /// Ids of the host entries the library lists.
    pub(crate) fn listed_host_ids(&self) -> std::collections::HashSet<String> {
        self.games
            .lock()
            .list(&kynthos_catalog::ListFilter::default())
            .unwrap_or_default()
            .into_iter()
            .filter(views::listed)
            .filter_map(|r| r.streaming.host_app_uuid)
            .collect()
    }

    /// A host entry's resolution boost and quit-on-disconnect, kept in its catalog record (the sync writes them).
    pub(crate) fn catalog_set_app_options(
        &self,
        host_id: &str,
        resolution_boost: Option<u64>,
        quit_on_disconnect: Option<bool>,
    ) -> Result<()> {
        if let Some(b) = resolution_boost
            && !RESOLUTION_BOOSTS.contains(&b)
        {
            return Err(ApolloError::Other(format!(
                "Resolution boost must be one of {RESOLUTION_BOOSTS:?}"
            )));
        }
        let rec = self
            .games
            .lock()
            .find_by_host_app(host_id)
            .map_err(catalog)?
            .ok_or_else(|| ApolloError::NotFound(format!("Host app {host_id}")))?;
        self.edit_game(&format!("{}{}", views::ID_KEY, rec.id), |r| {
            if let Some(b) = resolution_boost {
                r.streaming.resolution_boost = b as u16;
            }
            if let Some(q) = quit_on_disconnect {
                r.streaming.quit_on_disconnect = q;
            }
            Ok(())
        })
        .map(|_| ())
    }

    /// An Apps page edit of a host entry, kept in its catalog record for the fields Kynthos owns, so the sync agrees
    /// with what was just written to the host. An entry with no record yet is imported by the next sync.
    pub(crate) fn catalog_apply_app_patch(
        &self,
        host_id: &str,
        patch: &crate::apps::AppPatch,
    ) -> Result<()> {
        let Some(rec) = self
            .games
            .lock()
            .find_by_host_app(host_id)
            .map_err(catalog)?
        else {
            self.games.sync_soon();
            return Ok(());
        };
        let source = match &patch.backup {
            Some(t) => {
                Some(crate::extras::checked_backup_path(&t.source).map_err(ApolloError::Other)?)
            }
            None => None,
        };
        self.edit_game(&format!("{}{}", views::ID_KEY, rec.id), |r| {
            if let Some(name) = patch
                .name
                .as_deref()
                .map(str::trim)
                .filter(|n| !n.is_empty())
            {
                r.title = name.to_string();
            }
            if let Some((program, args)) = patch
                .cmd
                .as_deref()
                .and_then(kynthos_catalog::command::split_command)
            {
                r.install.program = Some(program);
                r.install.arguments = args;
                r.install.emulator = None;
            }
            if let Some(dir) = patch.working_dir.as_deref() {
                let dir = kynthos_catalog::command::unquote(dir);
                r.install.working_folder = (!dir.is_empty()).then_some(dir);
            }
            if let Some(shape) = patch.shape {
                r.streaming.orientation = new_shape(shape);
            }
            if let Some(b) = patch.resolution_boost {
                r.streaming.resolution_boost = b.clamp(100, 200) as u16;
            }
            if let Some(q) = patch.quit_on_disconnect {
                r.streaming.quit_on_disconnect = q;
            }
            if patch.backup_off {
                r.install.backup_saves_first = false;
            } else if let Some(s) = source {
                r.install.save_folder = Some(s);
                r.install.backup_saves_first = true;
            }
            if let Some(file) = &patch.image_path {
                set_art_choice(r, HOST_COVER, Some(file.clone()), None);
            }
            Ok(())
        })
        .map(|_| ())
    }

    /// Removes the records that use a host entry being deleted (their history stays in the removed records).
    pub(crate) fn catalog_forget_host_entry(&self, host_id: &str) -> Result<Vec<GameRecord>> {
        let mut gone = Vec::new();
        loop {
            // The guard is dropped at the end of each statement, so the lock is never held twice.
            let found = self
                .games
                .lock()
                .find_by_host_app(host_id)
                .map_err(catalog)?;
            let Some(r) = found else { break };
            self.games
                .lock()
                .remove(&r.id, chrono::Utc::now())
                .map_err(catalog)?;
            gone.push(r);
        }
        if !gone.is_empty() {
            self.games.changed();
        }
        Ok(gone)
    }

    /// A game's record by id (the launcher and commands that already hold an id).
    pub fn game_by_id(&self, id: &GameId) -> Result<Option<GameRecord>> {
        self.games.lock().get(id).map_err(catalog)
    }

    /// Lists all collections sorted by sort, name.
    pub fn list_collections_raw(&self) -> Result<Vec<kynthos_catalog::Collection>> {
        self.games.lock().list_collections().map_err(catalog)
    }

    /// Resolves any game key or raw GameId to its catalog GameId.
    pub fn resolve_game_id(&self, id_or_key: &str) -> Result<GameId> {
        views::resolve_any(&self.games.lock(), id_or_key)
            .map_err(catalog)?
            .map(|r| r.id)
            .ok_or_else(|| ApolloError::NotFound(format!("No game {id_or_key}")))
    }

    /// Collections and `stream_profile` for every listed game, keyed by `game_key` (and `apollo:<uuid>`).
    #[allow(clippy::type_complexity)]
    pub fn library_catalog_extras(
        &self,
    ) -> Result<std::collections::HashMap<String, (Vec<String>, Option<String>)>> {
        let store = self.games.lock();
        let records = store
            .list(&kynthos_catalog::ListFilter::default())
            .map_err(catalog)?;
        let memberships = store.all_memberships().map_err(catalog)?;
        let mut out = std::collections::HashMap::new();
        for rec in records.iter().filter(|r| views::listed(r)) {
            let cols = memberships
                .get(rec.id.as_str())
                .cloned()
                .unwrap_or_default();
            let val = (cols, rec.streaming.stream_profile.clone());
            let key = views::game_key(rec);
            out.insert(key, val.clone());
            if let Some(uuid) = &rec.streaming.host_app_uuid {
                out.entry(format!("apollo:{uuid}")).or_insert(val);
            }
        }
        Ok(out)
    }

    /// Returns `(stream_profile, install.arguments, collection_ids)` for a game.
    pub fn game_library_meta(
        &self,
        id_or_key: &str,
    ) -> Result<(Option<String>, String, Vec<String>)> {
        let store = self.games.lock();
        let rec = views::resolve_any(&store, id_or_key)
            .map_err(catalog)?
            .ok_or_else(|| ApolloError::NotFound(format!("No game {id_or_key}")))?;
        let cols = store.memberships_of(&rec.id).map_err(catalog)?;
        Ok((rec.streaming.stream_profile, rec.install.arguments, cols))
    }

    /// Sets `streaming.stream_profile` ("very_good", "good", "ok", "poor", "very_poor", or None/"phone" to clear).
    pub fn set_stream_profile(
        &self,
        id_or_key: &str,
        stream_profile: Option<&str>,
    ) -> Result<Option<String>> {
        let next = kynthos_catalog::normalise_stream_profile(stream_profile)
            .map_err(ApolloError::Other)?;
        let id = self.resolve_game_id(id_or_key)?;
        self.games
            .lock()
            .modify(&id, chrono::Utc::now(), |r| {
                r.streaming.stream_profile = next.clone();
                Ok(())
            })
            .map_err(catalog)?;
        self.games.changed();
        Ok(next)
    }

    /// Sets `install.arguments` directly in the catalog and schedules host sync.
    pub fn set_launch_arguments(&self, id_or_key: &str, arguments: &str) -> Result<String> {
        let next = arguments.trim().to_string();
        let id = self.resolve_game_id(id_or_key)?;
        self.games
            .lock()
            .modify(&id, chrono::Utc::now(), |r| {
                r.install.arguments = next.clone();
                Ok(())
            })
            .map_err(catalog)?;
        self.games.changed();
        Ok(next)
    }
}

/// The program a game starts: its own program, else its emulator's; unquoted, never empty.
fn program_path(r: &GameRecord) -> Option<String> {
    let raw = r
        .install
        .program
        .as_deref()
        .or_else(|| r.install.emulator.as_ref().map(|e| e.program.as_str()))?;
    let path = kynthos_catalog::command::unquote(raw.trim());
    (!path.trim().is_empty()).then_some(path)
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::Utc;
    use kynthos_catalog::Kind;

    #[test]
    fn confirming_a_post_sets_it_keys_it_and_fixes_a_host_source() {
        let mut host_only = GameRecord::draft("Hades", Kind::Game, Source::Host, Utc::now());
        host_only.keys = vec!["apollo:HAD".into()];
        host_only.streaming.host_app_uuid = Some("HAD".into());
        let (svc, _) = service_with(host_only);
        let post = "https://repacks.example/hades/";
        assert_eq!(svc.confirm_source_post("apollo:HAD", post).unwrap(), post);
        let r = svc.game_record("apollo:HAD").unwrap();
        assert_eq!(r.post_url.as_deref(), Some(post));
        assert_eq!(r.source, Source::Repack);
        assert_eq!(r.keys.len(), 2);
        // Confirming again adds no second key; a Steam game keeps its source.
        svc.confirm_source_post(post, post).unwrap();
        assert_eq!(svc.game_record(post).unwrap().keys.len(), 2);
        let mut steam = GameRecord::draft("Celeste", Kind::Game, Source::Steam, Utc::now());
        confirm_post_on(&mut steam, post);
        assert_eq!(steam.source, Source::Steam);
        assert!(svc.confirm_source_post("apollo:HAD", "ftp://x").is_err());
    }

    fn service_with(rec: GameRecord) -> (ApolloService, GameRecord) {
        let svc = ApolloService::new();
        let stored = svc.games.lock().insert(&rec, Utc::now()).unwrap();
        (svc, stored)
    }

    fn pal() -> GameRecord {
        let mut r = GameRecord::draft("Palworld", Kind::Game, Source::Repack, Utc::now());
        r.keys = vec![
            "https://repacks.example/palworld/".into(),
            "apollo:PAL".into(),
        ];
        r.post_url = Some("https://repacks.example/palworld/".into());
        r.streaming.host_app_uuid = Some("PAL".into());
        r.install.program = Some(r"D:\Games\Palworld\Palworld.exe".into());
        r
    }

    #[test]
    fn options_carry_the_program_the_game_starts() {
        let (svc, _) = service_with(pal());
        let opts = svc.catalog_game_options("apollo:PAL").unwrap();
        assert_eq!(
            opts.program_path.as_deref(),
            Some(r"D:\Games\Palworld\Palworld.exe")
        );
        let mut quoted = pal();
        quoted.install.program = Some(r#""D:\Games\P\p.exe""#.into());
        assert_eq!(program_path(&quoted).as_deref(), Some(r"D:\Games\P\p.exe"));
        let mut emu = pal();
        emu.install.program = None;
        emu.install.emulator = Some(kynthos_catalog::Emulator {
            program: r"C:\Emu\emu.exe".into(),
            game_file: "g.iso".into(),
            arguments: String::new(),
        });
        assert_eq!(program_path(&emu).as_deref(), Some(r"C:\Emu\emu.exe"));
        emu.install.emulator = None;
        assert_eq!(program_path(&emu), None);
        let mut blank = pal();
        blank.install.program = Some("  ".into());
        assert_eq!(program_path(&blank), None);
    }

    #[test]
    fn edits_change_the_record_and_answer_with_the_old_view() {
        let (svc, _) = service_with(pal());
        let link = svc
            .catalog_set_orientation("apollo:PAL", OldOrientation::Portrait)
            .unwrap();
        assert_eq!(link.orientation, OldOrientation::Portrait);
        assert_eq!(link.game_key, "https://repacks.example/palworld/");
        let opts = svc
            .catalog_set_game_options("apollo:PAL", Some(130), Some(true))
            .unwrap();
        assert_eq!(
            (opts.resolution_boost, opts.quit_on_disconnect),
            (130, true)
        );
        assert!(
            svc.catalog_set_game_options("apollo:PAL", Some(120), None)
                .is_err()
        );
        let link = svc
            .catalog_update_game(
                "apollo:PAL",
                GamePatch {
                    name: Some("Palworld 2".into()),
                    exe: Some(r#""D:\Games\Pal2\Pal2.exe""#.into()),
                    working_dir: None,
                },
            )
            .unwrap();
        assert_eq!(link.title, "Palworld 2");
        let r = svc.game_record("apollo:PAL").unwrap();
        assert_eq!(
            r.install.program.as_deref(),
            Some(r"D:\Games\Pal2\Pal2.exe")
        );
        assert_eq!(r.install.working_folder.as_deref(), Some(r"D:\Games\Pal2"));
    }

    #[test]
    fn a_save_backup_goes_to_the_shared_folder_and_turns_off() {
        let (svc, _) = service_with(pal());
        svc.catalog_set_save_backup("apollo:PAL", Some(r"C:\Saves\Pal".into()))
            .unwrap();
        let opts = svc.catalog_game_options("apollo:PAL").unwrap();
        assert!(opts.save_backup_folder.unwrap().ends_with("Palworld"));
        svc.catalog_set_save_backup("apollo:PAL", None).unwrap();
        assert!(
            svc.catalog_game_options("apollo:PAL")
                .unwrap()
                .save_backup_folder
                .is_none()
        );
        assert!(
            svc.catalog_set_save_backup("apollo:PAL", Some("relative".into()))
                .is_err()
        );
    }

    #[test]
    fn hide_then_link_again_shows_it_and_joins_a_separate_import() {
        let mut installed = pal();
        installed.keys = vec!["https://repacks.example/palworld/".into()];
        installed.streaming.host_app_uuid = None;
        let (svc, installed) = service_with(installed);
        let mut imported = GameRecord::draft("Palworld", Kind::Game, Source::Host, Utc::now());
        imported.keys = vec!["apollo:PAL".into()];
        imported.streaming.host_app_uuid = Some("PAL".into());
        imported.install.program = Some(r"D:\Games\Palworld\Palworld.exe".into());
        svc.games.lock().insert(&imported, Utc::now()).unwrap();

        svc.catalog_hide("https://repacks.example/palworld/")
            .unwrap();
        assert!(
            svc.game_record("https://repacks.example/palworld/")
                .unwrap()
                .hidden
        );
        let link = svc
            .catalog_link_to_host("https://repacks.example/palworld/", "PAL")
            .unwrap();
        assert_eq!(link.apollo_uuid, "PAL");
        let r = svc.game_record("apollo:PAL").unwrap();
        assert_eq!(r.id, installed.id, "one record now");
        assert!(!r.hidden);
    }

    #[test]
    fn entries_made_on_the_host_are_not_removed_here() {
        let mut host_only = pal();
        host_only.post_url = None;
        host_only.keys = vec!["apollo:PAL".into()];
        let (svc, _) = service_with(host_only);
        assert!(svc.catalog_remove("apollo:PAL").is_err());
        let (svc2, _) = service_with(pal());
        svc2.catalog_remove("https://repacks.example/palworld/")
            .unwrap();
        assert!(svc2.game_record("apollo:PAL").is_err());
    }

    #[test]
    fn forgetting_a_host_entry_returns_and_removes_its_record() {
        let (svc, stored) = service_with(pal());
        let gone = svc.catalog_forget_host_entry("PAL").unwrap();
        assert_eq!(gone.len(), 1);
        assert_eq!(gone[0].id, stored.id);
        assert!(svc.game_record("apollo:PAL").is_err());
    }

    #[test]
    fn linking_to_a_different_host_entry_moves_the_record_over() {
        let mut rec = pal();
        rec.keys = vec!["https://repacks.example/palworld/".into()];
        rec.streaming.host_app_uuid = Some("OLD".into());
        let (svc, stored) = service_with(rec);
        svc.catalog_link_to_host("https://repacks.example/palworld/", "NEW")
            .unwrap();
        let r = svc.game_record("apollo:NEW").unwrap();
        assert_eq!(r.id, stored.id);
        assert_eq!(svc.game_view(&r).apollo_uuid, "NEW");
    }

    #[test]
    fn backing_up_now_needs_a_setup_and_a_save_folder_and_reports_the_time() {
        let (svc, _) = service_with(pal());
        assert!(svc.catalog_backup_saves_now("apollo:PAL").is_err());
        let dir = std::env::temp_dir().join(format!("kynthos-bk-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("a.sav"), b"1").unwrap();
        svc.edit_game("apollo:PAL", |r| {
            r.install.save_folder = Some(dir.display().to_string());
            r.install.backup_saves_first = true;
            Ok(())
        })
        .unwrap();
        let before = svc.catalog_game_options("apollo:PAL").unwrap();
        assert!(before.last_backup.is_none());
        svc.catalog_backup_saves_now("apollo:PAL").unwrap();
        svc.catalog_backup_saves_now("apollo:PAL").unwrap();
        let at = svc.catalog_game_options("apollo:PAL").unwrap().last_backup;
        assert_eq!(at.map(|s| s.len()), Some(19));
        let _ = std::fs::remove_dir_all(&dir);
        let _ = std::fs::remove_dir_all(&svc.games.saves_root);
    }
}
