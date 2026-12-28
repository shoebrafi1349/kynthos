//! Moves the games Kynthos knew before the catalog into it (docs/architecture/game-catalog.md, step 2).
//!
//! Sources, all read by path so a copy can be migrated first:
//! - `apollo/links.json`: every game linked to a host entry, hidden (shelved) games, games waiting for a program;
//! - `apollo/history.json`: the plays the host poll recorded;
//! - `library/downloadedGames/downloaded_games.json`: repack games installed by Kynthos (folder, version);
//! - `steam-ids.json`: Steam app ids found earlier;
//! - `remote/patch-tracker.json`: the download page the update check matched to a game;
//! - optionally the host's current app list, so entries Kynthos never linked come along too.
//!
//! `plan` is pure: it turns the old data into catalog records plus a report and touches nothing. `run` imports a
//! plan in one transaction. Nothing here writes to the old files; they stay one release as a way back.

use crate::apps::{self, AppKind};
use crate::history::Session;
use crate::links::{AppLink, LinkStore, PendingExe};
use crate::profile::{LandscapeSettings, Orientation as OldOrientation};
use chrono::{DateTime, Utc};
use kynthos_catalog::command::{split_command, unquote};
use kynthos_catalog::{
    Art, CatalogError, CatalogStore, GameRecord, ImportItem, ImportSummary, ImportedPlay, Kind,
    Orientation, Place, Source, normalise_href,
};
use kynthos_library::structs::DownloadedGame;
use serde::de::DeserializeOwned;
use serde_json::{Value, json};
use std::collections::{BTreeSet, HashMap, HashSet};
use std::path::{Path, PathBuf};

#[derive(Debug, thiserror::Error)]
pub enum MigrationError {
    #[error("could not read {file}: {source}")]
    Read {
        file: PathBuf,
        source: std::io::Error,
    },
    #[error("{file} is damaged and was not migrated: {source}")]
    Damaged {
        file: PathBuf,
        source: serde_json::Error,
    },
    #[error(transparent)]
    Catalog(#[from] CatalogError),
}

/// Everything the migration reads, already parsed.
#[derive(Debug, Default)]
pub struct LegacyData {
    pub links: LinkStore,
    pub sessions: Vec<Session>,
    pub downloaded: Vec<DownloadedGame>,
    /// Game key to Steam app id (misses left out).
    pub steam_ids: HashMap<String, u64>,
    /// Game key to the download page the update check matched.
    pub post_urls: HashMap<String, String>,
    /// The host's apps right now, when it could be asked.
    pub host_apps: Option<Vec<Value>>,
    /// Files that were not there (normal for a fresh install), for the report.
    pub missing_files: Vec<String>,
}

impl LegacyData {
    /// Reads the old files under `config_dir` (`%APPDATA%\app.kynthos.pc` or a copy of it). A missing
    /// file counts as empty; a file that is there but cannot be parsed stops the migration, so nothing is lost.
    pub fn load_from(
        config_dir: &Path,
        host_apps: Option<Vec<Value>>,
    ) -> Result<Self, MigrationError> {
        let mut missing = Vec::new();
        let links: LinkStore =
            read_json(config_dir, "apollo/links.json", &mut missing)?.unwrap_or_default();
        let sessions =
            read_json::<crate::history::History>(config_dir, "apollo/history.json", &mut missing)?
                .map(|h| h.sessions)
                .unwrap_or_default();
        let downloaded: Vec<DownloadedGame> = read_json(
            config_dir,
            "library/downloadedGames/downloaded_games.json",
            &mut missing,
        )?
        .unwrap_or_default();
        let steam: HashMap<String, Value> =
            read_json(config_dir, "steam-ids.json", &mut missing)?.unwrap_or_default();
        let steam_ids = steam
            .into_iter()
            .filter_map(|(k, v)| v.get("app_id").and_then(Value::as_u64).map(|id| (k, id)))
            .collect();
        let tracker: Value = read_json(config_dir, "remote/patch-tracker.json", &mut missing)?
            .unwrap_or(Value::Null);
        let post_urls = tracker
            .get("games")
            .and_then(Value::as_object)
            .map(|games| {
                games
                    .iter()
                    .filter_map(|(k, v)| {
                        let href = v.get("href").and_then(Value::as_str)?.trim();
                        (!href.is_empty()).then(|| (k.clone(), href.to_string()))
                    })
                    .collect()
            })
            .unwrap_or_default();
        Ok(Self {
            links,
            sessions,
            downloaded,
            steam_ids,
            post_urls,
            host_apps,
            missing_files: missing,
        })
    }
}

fn read_json<T: DeserializeOwned>(
    dir: &Path,
    relative: &str,
    missing: &mut Vec<String>,
) -> Result<Option<T>, MigrationError> {
    let file = dir.join(relative);
    let bytes = match std::fs::read(&file) {
        Ok(b) => b,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            missing.push(relative.to_string());
            return Ok(None);
        }
        Err(source) => return Err(MigrationError::Read { file, source }),
    };
    serde_json::from_slice(&bytes)
        .map(Some)
        .map_err(|source| MigrationError::Damaged { file, source })
}

/// One line of the report: what a record was made from and anything worth checking.
#[derive(Debug, Clone, PartialEq)]
pub struct ReportLine {
    pub title: String,
    pub kind: Kind,
    pub source: Source,
    pub hidden: bool,
    pub plays: usize,
    pub notes: Vec<String>,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct MigrationReport {
    pub lines: Vec<ReportLine>,
    /// Things that could not be placed or look wrong.
    pub warnings: Vec<String>,
    pub missing_files: Vec<String>,
    /// Plays in the history that belong to no record (should stay zero).
    pub unplaced_plays: usize,
}

impl MigrationReport {
    pub fn games(&self) -> usize {
        self.lines.iter().filter(|l| l.kind == Kind::Game).count()
    }

    pub fn apps(&self) -> usize {
        self.lines.iter().filter(|l| l.kind == Kind::App).count()
    }

    pub fn plays(&self) -> usize {
        self.lines.iter().map(|l| l.plays).sum()
    }

    /// The report as plain text, one block per record.
    pub fn to_text(&self) -> String {
        let mut out = format!(
            "{} games, {} apps, {} plays ({} not placed)\n",
            self.games(),
            self.apps(),
            self.plays(),
            self.unplaced_plays
        );
        for f in &self.missing_files {
            out.push_str(&format!("not found (treated as empty): {f}\n"));
        }
        for w in &self.warnings {
            out.push_str(&format!("WARNING: {w}\n"));
        }
        for l in &self.lines {
            out.push_str(&format!(
                "\n{} [{:?}, {:?}{}] {} plays\n",
                l.title,
                l.kind,
                l.source,
                if l.hidden { ", hidden" } else { "" },
                l.plays
            ));
            for n in &l.notes {
                out.push_str(&format!("  - {n}\n"));
            }
        }
        out
    }
}

pub struct MigrationPlan {
    pub items: Vec<ImportItem>,
    pub report: MigrationReport,
}

/// Builds the catalog records from the old data. Pure: reads nothing, writes nothing.
pub fn plan(data: &LegacyData, now: DateTime<Utc>) -> MigrationPlan {
    let mut planner = Planner::new(data, now);
    let mut links: Vec<(&AppLink, bool)> = data.links.links.values().map(|l| (l, false)).collect();
    links.extend(data.links.shelved.values().map(|l| (l, true)));
    links.sort_by(|a, b| {
        a.0.title
            .cmp(&b.0.title)
            .then(a.0.game_key.cmp(&b.0.game_key))
    });
    for (link, hidden) in links {
        planner.add_link(link, hidden);
    }
    let mut pending: Vec<&PendingExe> = data.links.pending.values().collect();
    pending.sort_by(|a, b| a.title.cmp(&b.title));
    for p in pending {
        planner.add_pending(p);
    }
    planner.add_unlinked_downloads();
    planner.add_unlinked_host_entries();
    planner.finish()
}

/// Imports a plan in one transaction. Running it again adds nothing twice (the catalog skips known keys).
pub fn run(
    store: &mut CatalogStore,
    data: &LegacyData,
    now: DateTime<Utc>,
) -> Result<(MigrationReport, ImportSummary), MigrationError> {
    let MigrationPlan { items, report } = plan(data, now);
    let summary = store.import(&items, now)?;
    Ok((report, summary))
}

struct Planner<'a> {
    data: &'a LegacyData,
    now: DateTime<Utc>,
    items: Vec<ImportItem>,
    lines: Vec<ReportLine>,
    warnings: Vec<String>,
    /// Sessions by host entry (matching form: trimmed, upper case).
    sessions: HashMap<String, Vec<&'a Session>>,
    /// The host's own spelling of each uuid, by matching form; stored as the host gave it.
    uuid_spelling: HashMap<String, String>,
    used_uuids: HashSet<String>,
    used_hrefs: HashSet<String>,
    used_keys: HashSet<String>,
    used_downloads: HashSet<usize>,
    host_by_uuid: HashMap<String, &'a Value>,
    /// Whether the host's app list is known (asked, and it answered with at least one app).
    host_known: bool,
}

/// The form uuids are matched in; the host's own spelling is what gets stored.
fn uuid_match(uuid: &str) -> String {
    uuid.trim().to_uppercase()
}

/// The first candidate that is not blank, trimmed.
fn first_named(candidates: &[&str]) -> Option<String> {
    candidates
        .iter()
        .map(|c| c.trim())
        .find(|c| !c.is_empty())
        .map(str::to_string)
}

impl<'a> Planner<'a> {
    fn new(data: &'a LegacyData, now: DateTime<Utc>) -> Self {
        let mut sessions: HashMap<String, Vec<&Session>> = HashMap::new();
        let mut uuid_spelling = HashMap::new();
        for s in &data.sessions {
            let m = uuid_match(&s.app_uuid);
            uuid_spelling
                .entry(m.clone())
                .or_insert_with(|| s.app_uuid.trim().to_string());
            sessions.entry(m).or_default().push(s);
        }
        let mut warnings = Vec::new();
        let host_known = match &data.host_apps {
            Some(apps) if apps.is_empty() => {
                warnings.push(
                    "the host returned no apps; treated as not asked, so nothing was hidden".into(),
                );
                false
            }
            Some(_) => true,
            None => false,
        };
        let mut host_by_uuid = HashMap::new();
        for app in data.host_apps.iter().flatten() {
            if let Some(u) = crate::client::app_uuid(app) {
                let m = uuid_match(&u);
                // The host's spelling wins over the history's.
                uuid_spelling.insert(m.clone(), u.trim().to_string());
                host_by_uuid.insert(m, app);
            }
        }
        Self {
            data,
            now,
            items: Vec::new(),
            lines: Vec::new(),
            warnings,
            sessions,
            uuid_spelling,
            used_uuids: HashSet::new(),
            used_hrefs: HashSet::new(),
            used_keys: HashSet::new(),
            used_downloads: HashSet::new(),
            host_by_uuid,
            host_known,
        }
    }

    /// The stored spelling of a uuid in matching form.
    fn spelled(&self, m: &str) -> String {
        self.uuid_spelling
            .get(m)
            .cloned()
            .unwrap_or_else(|| m.to_string())
    }

    fn add_link(&mut self, link: &'a AppLink, hidden: bool) {
        let uuid = uuid_match(&link.apollo_uuid);
        // Spelling: the host's, else the link's, else the history's.
        if !uuid.is_empty() && !self.host_by_uuid.contains_key(&uuid) {
            self.uuid_spelling
                .insert(uuid.clone(), link.apollo_uuid.trim().to_string());
        }
        let mut notes = Vec::new();
        let host_app = self.host_by_uuid.get(&uuid).copied();
        let fields = json!({
            "name": link.last_synced.name,
            "cmd": link.last_synced.cmd,
            "working-dir": link.last_synced.working_dir,
            "image-path": link.last_synced.image_path,
        });
        let kind = kind_of(host_app.unwrap_or(&fields));
        let fallback = format!("Host entry {uuid}");
        let title = first_named(&[
            &link.title,
            &link.last_synced.name,
            &link.game_key,
            &fallback,
        ])
        .unwrap_or_else(|| "Untitled game".into());
        let mut rec = GameRecord::draft(title, kind, Source::Host, self.now);
        rec.hidden = hidden;
        rec.keys.push(link.game_key.clone());
        rec.names.push(link.last_synced.name.clone());

        let download = self.download_for(link, &mut notes);
        let href = self.post_for(link, download, &mut notes);
        let program_hint = split_command(&link.last_synced.cmd).map(|(p, _)| p.to_lowercase());
        rec.source = source_for(href.is_some(), program_hint.as_deref());
        rec.post_url = href;

        apply_command(
            &mut rec,
            &link.last_synced.cmd,
            &link.last_synced.working_dir,
        );
        if let Some(d) = download {
            apply_download(&mut rec, d, &mut notes);
        }
        if rec.install.program.is_none() && kind == Kind::Game {
            notes.push("no program to start yet".into());
        }
        rec.steam_app_id = self.steam_id(&link.game_key, &mut notes);
        rec.streaming.orientation = match link.orientation {
            OldOrientation::Landscape => Orientation::Landscape,
            OldOrientation::Portrait => Orientation::Portrait,
        };
        // What streams today is the host's entry: its display settings win over Kynthos's copy, unless the entry is
        // in a one-off shape right now (then it is about to be put back to Kynthos's copy).
        let landscape = match host_app {
            Some(app) if apps::current_shape(app) == link.orientation => {
                let host = LandscapeSettings::read(app);
                if host != link.landscape {
                    notes.push(format!(
                        "display settings taken from the host (virtual display {}, boost {}%)",
                        if host.virtual_display { "on" } else { "off" },
                        host.scale_factor
                    ));
                }
                host
            }
            _ => link.landscape.clone(),
        };
        apply_landscape(&mut rec, &landscape, &mut notes);
        if let Some(app) = host_app {
            rec.streaming.quit_on_disconnect = crate::host_sync::quits_on_disconnect(app);
        }
        rec.art = art_of(link);
        if let Some(app) = host_app
            && apps::save_backup_dest(app).is_some()
        {
            notes.push(
                "the host entry backs up saves before a launch (moves to the launcher in step 3)"
                    .into(),
            );
        }

        if uuid.is_empty() {
            notes.push("not on the streaming host".into());
        } else if !self.used_uuids.insert(uuid.clone()) {
            self.warnings.push(format!(
                "{} shares host entry {uuid} with another game; it was left without one",
                rec.title
            ));
        } else {
            rec.keys.push(format!("apollo:{}", self.spelled(&uuid)));
            self.check_on_host(&uuid, &mut rec, &mut notes);
        }
        let plays = if uuid.is_empty() {
            Vec::new()
        } else {
            self.take_plays(&uuid, &mut rec)
        };
        self.push(rec, plays, notes);
    }

    /// A game Kynthos downloaded but could not pick a program for.
    fn add_pending(&mut self, p: &PendingExe) {
        let mut notes = vec![format!(
            "waiting for a program ({} candidates)",
            p.candidates.len()
        )];
        let title = first_named(&[&p.title, &p.game_key]).unwrap_or_else(|| "Untitled game".into());
        let mut rec = GameRecord::draft(title, Kind::Game, Source::Repack, self.now);
        rec.keys.push(p.game_key.clone());
        if is_href(&p.game_key) {
            rec.post_url = self.claim_href(&p.game_key, &rec.title);
        }
        let key = normalise_href(&p.game_key);
        if let Some(i) = self.find_download(&key) {
            if self.used_downloads.insert(i) {
                apply_download(&mut rec, &self.data.downloaded[i], &mut notes);
            } else {
                notes
                    .push("its download is already used by another game; folder left unset".into());
            }
        }
        rec.steam_app_id = self.steam_id(&p.game_key, &mut notes);
        self.push(rec, Vec::new(), notes);
    }

    /// Downloaded games no link or pending entry covered (installed but never added to the host).
    fn add_unlinked_downloads(&mut self) {
        for (i, d) in self.data.downloaded.iter().enumerate() {
            if self.used_downloads.contains(&i) {
                continue;
            }
            let mut notes = vec!["downloaded by Kynthos, never added to the host".into()];
            let title = first_named(&[&d.title, &d.href, &d.installation_info.output_folder])
                .unwrap_or_else(|| "Untitled game".into());
            let mut rec = GameRecord::draft(title, Kind::Game, Source::Repack, self.now);
            if !d.href.trim().is_empty() {
                rec.keys.push(d.href.trim().to_string());
                rec.post_url = self.claim_href(&d.href, &d.title);
            }
            apply_download(&mut rec, d, &mut notes);
            rec.steam_app_id = self.steam_id(d.href.trim(), &mut notes);
            self.push(rec, Vec::new(), notes);
        }
    }

    /// Host entries Kynthos never linked, and history of entries no link names, so no play is lost.
    fn add_unlinked_host_entries(&mut self) {
        let mut uuids: BTreeSet<String> = self
            .sessions
            .keys()
            .filter(|u| !self.used_uuids.contains(*u))
            .cloned()
            .collect();
        uuids.extend(
            self.host_by_uuid
                .keys()
                .filter(|u| !self.used_uuids.contains(*u))
                .cloned(),
        );
        for uuid in uuids {
            let host_app = self.host_by_uuid.get(&uuid).copied();
            let session_name = self
                .sessions
                .get(&uuid)
                .and_then(|s| s.last())
                .map(|s| s.app_name.clone());
            let host_name = host_app
                .and_then(|a| a.get("name").and_then(Value::as_str))
                .unwrap_or_default();
            let fallback = format!("Host entry {}", self.spelled(&uuid));
            let name = first_named(&[
                host_name,
                session_name.as_deref().unwrap_or_default(),
                &fallback,
            ])
            .unwrap_or(fallback);
            let mut notes = vec!["a host entry Kynthos never linked".into()];
            let kind = host_app.map(kind_of).unwrap_or(Kind::App);
            let mut rec = GameRecord::draft(name, kind, Source::Host, self.now);
            if let Some(app) = host_app {
                let f = crate::links::SyncedFields::read(app);
                rec.streaming.quit_on_disconnect = crate::host_sync::quits_on_disconnect(app);
                apply_command(&mut rec, &f.cmd, &f.working_dir);
                rec.streaming.orientation = match apps::current_shape(app) {
                    OldOrientation::Landscape => Orientation::Landscape,
                    OldOrientation::Portrait => Orientation::Portrait,
                };
                let landscape = self
                    .unlinked_landscape(&uuid)
                    .cloned()
                    .unwrap_or_else(|| LandscapeSettings::read(app));
                apply_landscape(&mut rec, &landscape, &mut notes);
            } else if let Some(l) = self.unlinked_landscape(&uuid) {
                apply_landscape(&mut rec, l, &mut notes);
            }
            self.used_uuids.insert(uuid.clone());
            rec.keys.push(format!("apollo:{}", self.spelled(&uuid)));
            self.check_on_host(&uuid, &mut rec, &mut notes);
            let plays = self.take_plays(&uuid, &mut rec);
            self.push(rec, plays, notes);
        }
    }

    /// Keeps the host entry when the host has it (or was not asked); a deleted entry keeps its history, hidden.
    fn check_on_host(&self, uuid: &str, rec: &mut GameRecord, notes: &mut Vec<String>) {
        if !self.host_known {
            rec.streaming.host_app_uuid = Some(self.spelled(uuid));
            notes.push("host not asked: entry assumed to exist".into());
        } else if self.host_by_uuid.contains_key(uuid) {
            rec.streaming.host_app_uuid = Some(self.spelled(uuid));
        } else {
            rec.hidden = true;
            notes.push("its host entry is gone: kept hidden with its history".into());
        }
    }

    /// Display settings remembered for an unlinked host entry (stored under the host's spelling).
    fn unlinked_landscape(&self, uuid: &str) -> Option<&'a LandscapeSettings> {
        self.data
            .links
            .unlinked_landscape
            .iter()
            .find(|(k, _)| uuid_match(k) == uuid)
            .map(|(_, l)| l)
    }

    /// Each old key belongs to one record. A repeated key is dropped from the later record and reported; a record
    /// left with no identity at all gets one from its folder or title, so a second run does not add it again.
    fn claim_keys(&mut self, rec: &mut GameRecord) {
        let mut kept = Vec::new();
        for key in std::mem::take(&mut rec.keys) {
            let key = key.trim().to_string();
            if key.is_empty() || kept.contains(&key) {
                continue;
            }
            if self.used_keys.insert(key.clone()) {
                kept.push(key);
            } else {
                self.warnings.push(format!(
                    "{} repeats key {key} of another game; the key stays with the first",
                    rec.title
                ));
            }
        }
        rec.keys = kept;
        if rec.keys.is_empty()
            && rec.post_url.is_none()
            && rec.streaming.host_app_uuid.is_none()
        {
            let basis = rec
                .install
                .folder
                .as_deref()
                .map(|f| f.trim().to_lowercase())
                .unwrap_or_else(|| kynthos_catalog::normalise_name(&rec.title));
            let key = format!("migrated:{basis}");
            if self.used_keys.insert(key.clone()) {
                rec.keys.push(key);
            }
        }
    }

    /// Moves the history of host entry `uuid` onto `rec`; old session names become extra names.
    fn take_plays(&mut self, uuid: &str, rec: &mut GameRecord) -> Vec<ImportedPlay> {
        let Some(sessions) = self.sessions.remove(uuid) else {
            return Vec::new();
        };
        let mut plays = Vec::with_capacity(sessions.len());
        for s in sessions {
            rec.names.push(s.app_name.clone());
            rec.added_at = rec.added_at.min(s.started_at);
            plays.push(ImportedPlay {
                place: Place::Stream(s.device.clone()),
                started_at: s.started_at,
                // The poll ends a session at the last time it saw it; one still open is ended there too.
                ended_at: s.last_seen.max(s.started_at),
                shape: Some(match s.orientation {
                    OldOrientation::Landscape => Orientation::Landscape,
                    OldOrientation::Portrait => Orientation::Portrait,
                }),
            });
        }
        plays
    }

    fn push(&mut self, mut rec: GameRecord, plays: Vec<ImportedPlay>, notes: Vec<String>) {
        self.claim_keys(&mut rec);
        self.lines.push(ReportLine {
            title: rec.title.clone(),
            kind: rec.kind,
            source: rec.source,
            hidden: rec.hidden,
            plays: plays.len(),
            notes,
        });
        self.items.push(ImportItem { record: rec, plays });
    }

    fn find_download(&self, href: &str) -> Option<usize> {
        if href.is_empty() || href == "/" {
            return None;
        }
        self.data
            .downloaded
            .iter()
            .position(|d| normalise_href(&d.href) == href)
    }

    /// The Kynthos download behind a link, found only by the link's own key (its download page). The update check's
    /// title match is never used here: the download gives the folder, and uninstall deletes the folder.
    fn download_for(
        &mut self,
        link: &AppLink,
        notes: &mut Vec<String>,
    ) -> Option<&'a DownloadedGame> {
        if !is_href(&link.game_key) {
            return None;
        }
        let i = self.find_download(&normalise_href(&link.game_key))?;
        if !self.used_downloads.insert(i) {
            notes.push("its download is already used by another game; folder left unset".into());
            return None;
        }
        Some(&self.data.downloaded[i])
    }

    /// The download page: the link's own key or its Kynthos download. The post the update check matched by title is
    /// only a suggestion (games added from the host stay host games until confirmed one by one).
    fn post_for(
        &mut self,
        link: &AppLink,
        download: Option<&DownloadedGame>,
        notes: &mut Vec<String>,
    ) -> Option<String> {
        if is_href(&link.game_key) {
            return self.claim_href(&link.game_key, &link.title);
        }
        if let Some(d) = download.filter(|d| !d.href.trim().is_empty()) {
            return self.claim_href(&d.href, &link.title);
        }
        if let Some(matched) = self.data.post_urls.get(&link.game_key) {
            notes.push(format!(
                "the update check suggests download page {}; not linked until confirmed",
                normalise_href(matched)
            ));
        }
        None
    }

    /// An href is unique in the catalog; a second game with the same one is reported and left without it.
    fn claim_href(&mut self, href: &str, title: &str) -> Option<String> {
        let h = normalise_href(href);
        if h.is_empty() {
            return None;
        }
        if self.used_hrefs.insert(h.clone()) {
            Some(h)
        } else {
            self.warnings.push(format!(
                "{title} names download page {h}, already used by another game; it was left without it"
            ));
            None
        }
    }

    fn steam_id(&self, key: &str, notes: &mut Vec<String>) -> Option<u32> {
        let id = *self.data.steam_ids.get(key)?;
        match u32::try_from(id) {
            Ok(id) => Some(id),
            Err(_) => {
                notes.push(format!("Steam id {id} is not a valid id and was dropped"));
                None
            }
        }
    }

    fn finish(self) -> MigrationPlan {
        let unplaced_plays = self.sessions.values().map(Vec::len).sum();
        MigrationPlan {
            items: self.items,
            report: MigrationReport {
                lines: self.lines,
                warnings: self.warnings,
                missing_files: self.data.missing_files.clone(),
                unplaced_plays,
            },
        }
    }
}

fn kind_of(app: &Value) -> Kind {
    match apps::kind(app) {
        AppKind::Game => Kind::Game,
        AppKind::Desktop | AppKind::Tool => Kind::App,
    }
}

fn is_href(key: &str) -> bool {
    let k = key.trim().to_ascii_lowercase();
    k.starts_with("https://") || k.starts_with("http://")
}

/// Where a game came from: a download page wins; otherwise the folder it runs from tells.
fn source_for(has_post: bool, program_lower: Option<&str>) -> Source {
    if has_post {
        return Source::Repack;
    }
    match program_lower {
        Some(p) if p.contains(r"\steamapps\common\") => Source::Steam,
        Some(p) if p.contains(r"\hoyoplay\") => Source::HoYoPlay,
        _ => Source::Host,
    }
}

fn apply_command(rec: &mut GameRecord, cmd: &str, working_dir: &str) {
    if let Some((program, arguments)) = split_command(cmd) {
        rec.install.program = Some(program);
        rec.install.arguments = arguments;
    }
    let wd = unquote(working_dir);
    rec.install.working_folder = (!wd.is_empty()).then_some(wd);
}

/// Folder, version and a program fallback from Kynthos's own download record. The folder is only ever taken from
/// here: uninstall deletes it, so it is never guessed from a program path.
fn apply_download(rec: &mut GameRecord, d: &DownloadedGame, notes: &mut Vec<String>) {
    let folder = d.installation_info.output_folder.trim();
    if !folder.is_empty() {
        rec.install.folder = Some(folder.to_string());
    }
    let exe = d.executable_info.executable_path.trim();
    if rec.install.program.is_none() && !exe.is_empty() {
        rec.install.program = Some(exe.to_string());
    }
    if d.executable_info.executable_disk_size > 0 {
        rec.install.size_bytes = Some(d.executable_info.executable_disk_size);
    }
    rec.installed_version = version_in(&d.title);
    rec.names.push(d.title.clone());
    notes.push(match &rec.installed_version {
        Some(v) => format!("installed by Kynthos, version {v}"),
        None => "installed by Kynthos, version not in its title".into(),
    });
}

fn apply_landscape(rec: &mut GameRecord, l: &LandscapeSettings, notes: &mut Vec<String>) {
    rec.streaming.virtual_display = l.virtual_display;
    let boost = l.scale_factor.clamp(100, 200);
    if boost != l.scale_factor {
        notes.push(format!(
            "resolution boost {} was outside 100 to 200, set to {boost}",
            l.scale_factor
        ));
    }
    rec.streaming.resolution_boost = boost as u16;
}

/// Art per shape: the choice, the automatic pick, and the crop when it was made from the choice.
fn art_of(link: &AppLink) -> Vec<Art> {
    let shapes: BTreeSet<&String> = link.art.keys().chain(link.art_auto.keys()).collect();
    let mut out: Vec<Art> = shapes
        .into_iter()
        .map(|shape| {
            let chosen = link.art.get(shape).cloned();
            let crop = link
                .crops
                .get(shape)
                .filter(|c| chosen.as_deref() == Some(c.url.as_str()))
                .and_then(|c| serde_json::to_value(c).ok());
            Art {
                shape: shape.clone(),
                chosen,
                auto: link.art_auto.get(shape).cloned(),
                crop,
            }
        })
        .collect();
    if link.focus.is_some() || link.logo_style.is_some() {
        out.push(Art {
            shape: crate::game_edits::ART_STUDIO.to_string(),
            chosen: None,
            auto: None,
            crop: serde_json::to_value(crate::game_edits::StudioPrefs {
                focus: link.focus,
                logo_style: link.logo_style.clone(),
            })
            .ok(),
        });
    }
    out
}

/// The version in a repack title ("Palworld v1.0.4.102642 + Bonus OST" gives "v1.0.4.102642").
pub fn version_in(title: &str) -> Option<String> {
    title
        .split(|c: char| c.is_whitespace() || c == '(' || c == ',')
        .map(|w| w.trim_matches(|c: char| matches!(c, ')' | ',' | ';')))
        .find(|w| {
            let mut chars = w.chars();
            matches!(chars.next(), Some('v' | 'V'))
                && chars.next().is_some_and(|c| c.is_ascii_digit())
        })
        .map(str::to_string)
}

#[cfg(test)]
#[path = "catalog_migration_tests.rs"]
mod tests;
