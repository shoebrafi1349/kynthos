//! One-way sync from the catalog to the streaming host (docs/architecture/game-catalog.md, step 4).
//!
//! The rules (2026-11-10):
//! - **Kynthos wins** for the fields it manages: name, command, working folder, picture, virtual display, resolution
//!   boost, and Kynthos's own pre-launch steps (display shape, save backup). A change made to those in the host's web
//!   page is written back over on the next sync; nothing is ever read back into the catalog.
//! - **The host keeps everything else** (run elevated, auto-detach, exit timeout, controller type and the rest):
//!   Kynthos sets its defaults once when it creates an entry and never touches them again.
//!
//! `plan` is pure: the catalog's records plus the host's current list in, the changes out. `apply` writes them
//! through `HostApi`, so tests run against a recorded host list. An entry whose game is streaming right now is left
//! alone until the stream ends (rewriting it mid-stream can restart the host's session).

use crate::client::{AppsResponse, app_uuid};
use crate::error::ApolloError;
use crate::extras::{backup_prep_cmd, checked_backup_path};
use crate::profile::{
    DISPLAY_SCRIPT_NAME, GameEntry, Profile, apollo_tidy_prep_cmd, display_prep_cmd, new_app,
};
use kynthos_catalog::command::{join_command, unquote};
use kynthos_catalog::{GameId, GameRecord, Kind, Orientation, Source};
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};

/// Files and folders the host entries point at; worked out by the caller (they involve the file system).
#[derive(Debug, Clone, Default)]
pub struct SyncContext {
    /// Kynthos's display-shape script, when installed.
    pub display_script: Option<PathBuf>,
    /// The host's config folder (its old `apps.json` backups are tidied by a pre-launch step).
    pub host_config_dir: PathBuf,
    /// The save-backup script the host runs before a streamed game, when installed.
    pub backup_script: Option<PathBuf>,
    /// Where save backups go, one folder per game (the same folder the PC launcher uses).
    pub saves_root: PathBuf,
    /// The host-ready cover picture for each game (a local PNG the host can read), when there is one.
    pub covers: HashMap<GameId, String>,
    /// Games prepared for a stream in a one-off shape (see `HostSyncService::prepare_stream`): left alone until
    /// the stream is over.
    pub held: HashSet<GameId>,
    /// The script and key file of Kynthos's before-and-after step, when installed.
    pub play_hook: Option<(PathBuf, PathBuf)>,
    /// Games with settings to swap or steps to run: they get that step.
    pub hooked: HashSet<GameId>,
}

/// The fields Kynthos manages, in the order changes are reported.
pub const MANAGED: &[&str] = &[
    "name",
    "cmd",
    "working-dir",
    "image-path",
    "virtual-display",
    "scale-factor",
    "terminate-on-pause",
    "prep-cmd",
];

#[derive(Debug, Clone, PartialEq)]
pub enum HostChange {
    /// A game with no host entry yet.
    Create {
        game_id: GameId,
        title: String,
        app: Value,
    },
    /// An entry whose managed fields differ from the catalog; `fields` names them.
    Update {
        game_id: GameId,
        title: String,
        uuid: String,
        app: Value,
        fields: Vec<&'static str>,
    },
    /// The entry of a game removed from the catalog.
    Delete {
        game_id: GameId,
        title: String,
        uuid: String,
    },
    /// An entry made for this game earlier whose id never reached the catalog: the catalog takes it back.
    Adopt {
        game_id: GameId,
        title: String,
        uuid: String,
    },
    /// A host entry no record knows: imported once as a new record (made in the host's web page).
    Import { uuid: String, app: Value },
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct SyncPlan {
    pub changes: Vec<HostChange>,
    /// Left for later, with why (the game is streaming).
    pub deferred: Vec<(String, String)>,
    /// Could not be planned, with why.
    pub problems: Vec<(String, String)>,
}

impl SyncPlan {
    pub fn is_empty(&self) -> bool {
        self.changes.is_empty()
    }
}

fn uuid_key(u: &str) -> String {
    u.trim().to_uppercase()
}

/// Works out every change that makes the host match the catalog. Pure.
///
/// `records` are the catalog's games and apps (hidden ones included); `removed` are records removed from the
/// catalog whose host entries should go.
pub fn plan(
    records: &[GameRecord],
    removed: &[GameRecord],
    host: &AppsResponse,
    ctx: &SyncContext,
) -> SyncPlan {
    let mut out = SyncPlan::default();
    let record_uuid = |r: &GameRecord| r.streaming.host_app_uuid.as_deref().map(uuid_key);
    // A host that lists nothing while games point at entries is a failed or partial answer, not an empty host:
    // acting on it would create every game again.
    if host.apps.is_empty() && records.iter().any(|r| record_uuid(r).is_some()) {
        out.problems.push((
            "Streaming host".into(),
            "it listed no entries; nothing was changed".into(),
        ));
        return out;
    }
    let by_uuid: HashMap<String, &Value> = host
        .apps
        .iter()
        .filter_map(|a| app_uuid(a).map(|u| (uuid_key(&u), a)))
        .collect();
    let streaming = uuid_key(&host.current_app);
    let live: HashSet<String> = records.iter().filter_map(record_uuid).collect();
    let gone: HashSet<String> = removed.iter().filter_map(record_uuid).collect();
    // Entries no live or removed record points at: adopted by the game they were made for, else imported.
    let mut unclaimed: Vec<&Value> = host
        .apps
        .iter()
        .filter(|a| {
            app_uuid(a)
                .is_some_and(|u| !live.contains(&uuid_key(&u)) && !gone.contains(&uuid_key(&u)))
        })
        .collect();

    for rec in records {
        let existing = record_uuid(rec).and_then(|u| by_uuid.get(&u).copied());
        if existing.is_some() && ctx.held.contains(&rec.id) {
            out.deferred
                .push((rec.title.clone(), "it is prepared for a stream".into()));
            continue;
        }
        match existing {
            Some(app) => {
                let desired = match desired_entry(rec, Some(app), ctx) {
                    Ok(d) => d,
                    Err(why) => {
                        out.problems.push((rec.title.clone(), why));
                        continue;
                    }
                };
                let fields = differing(app, &desired);
                if fields.is_empty() {
                    continue;
                }
                let uuid = app_uuid(app).unwrap_or_default();
                if !streaming.is_empty() && uuid_key(&uuid) == streaming {
                    out.deferred
                        .push((rec.title.clone(), "it is streaming now".into()));
                    continue;
                }
                out.changes.push(HostChange::Update {
                    game_id: rec.id.clone(),
                    title: rec.title.clone(),
                    uuid,
                    app: desired,
                    fields,
                });
            }
            None if wants_entry(rec) => {
                // An entry made for this game earlier whose id never reached the catalog (a create that failed
                // half way): take it back instead of making a second one.
                if let Some(i) = unclaimed.iter().position(|a| made_for(a, rec)) {
                    let app = unclaimed.remove(i);
                    out.changes.push(HostChange::Adopt {
                        game_id: rec.id.clone(),
                        title: rec.title.clone(),
                        uuid: app_uuid(app).unwrap_or_default(),
                    });
                    continue;
                }
                match desired_entry(rec, None, ctx) {
                    Ok(app) => out.changes.push(HostChange::Create {
                        game_id: rec.id.clone(),
                        title: rec.title.clone(),
                        app,
                    }),
                    Err(why) => out.problems.push((rec.title.clone(), why)),
                }
            }
            None => {}
        }
    }

    for rec in removed {
        let Some(key) = record_uuid(rec) else {
            continue;
        };
        // A live game using the same entry keeps it.
        if live.contains(&key) {
            continue;
        }
        if let Some(app) = by_uuid.get(&key) {
            if key == streaming {
                out.deferred
                    .push((rec.title.clone(), "it is streaming now".into()));
                continue;
            }
            out.changes.push(HostChange::Delete {
                game_id: rec.id.clone(),
                title: rec.title.clone(),
                uuid: app_uuid(app).unwrap_or_default(),
            });
        }
    }

    for app in unclaimed {
        if let Some(u) = app_uuid(app) {
            out.changes.push(HostChange::Import {
                uuid: u,
                app: app.clone(),
            });
        }
    }
    out
}

/// Whether an entry nobody claims was made for `rec`: the same name and the same command.
fn made_for(app: &Value, rec: &GameRecord) -> bool {
    let name = app.get("name").and_then(Value::as_str).unwrap_or_default();
    kynthos_catalog::normalise_name(name) == kynthos_catalog::normalise_name(&rec.title)
        && command_of(rec).is_some_and(|cmd| same_field("cmd", app.get("cmd"), Some(&json!(cmd))))
}

/// Whether a record with no host entry gets one: a visible game that has something to start. Apps (the desktop)
/// are never created by Kynthos, only kept up to date.
fn wants_entry(rec: &GameRecord) -> bool {
    rec.kind == Kind::Game
        && !rec.hidden
        && (rec.install.program.is_some() || rec.install.emulator.is_some())
}

/// An app whose "program" is an endless ping of this PC. It only kept a desktop entry open and showed a console window
/// on the PC; the host streams the desktop without any command.
fn is_keep_alive_ping(rec: &GameRecord) -> bool {
    rec.kind == Kind::App
        && rec.install.program.as_deref().is_some_and(|p| {
            Path::new(&unquote(p))
                .file_stem()
                .is_some_and(|s| s.eq_ignore_ascii_case("ping"))
        })
        && rec.install.arguments.contains("127.0.0.1")
}

/// The command line for a record, when it has something to start.
fn command_of(rec: &GameRecord) -> Option<String> {
    if is_keep_alive_ping(rec) {
        return None;
    }
    if let Some(emu) = &rec.install.emulator {
        let args = format!("{} \"{}\"", emu.arguments.trim(), unquote(&emu.game_file));
        return Some(join_command(&emu.program, args.trim()));
    }
    rec.install
        .program
        .as_deref()
        .filter(|p| !p.trim().is_empty())
        .map(|p| join_command(p, &rec.install.arguments))
}

fn working_folder_of(rec: &GameRecord) -> Option<String> {
    rec.install
        .working_folder
        .as_deref()
        .map(unquote)
        .filter(|w| !w.is_empty())
        .or_else(|| {
            let program = rec
                .install
                .emulator
                .as_ref()
                .map(|e| e.program.clone())
                .or_else(|| rec.install.program.clone())?;
            Path::new(&unquote(&program))
                .parent()
                .map(|p| p.to_string_lossy().to_string())
        })
}

/// The host entry the catalog asks for: `existing` with Kynthos's fields set, or a new entry with Kynthos's defaults.
pub fn desired_entry(
    rec: &GameRecord,
    existing: Option<&Value>,
    ctx: &SyncContext,
) -> Result<Value, String> {
    let mut app = match existing {
        Some(a) => a.clone(),
        None => {
            let program = command_of(rec).ok_or("there is nothing to start")?;
            let folder = working_folder_of(rec).unwrap_or_default();
            // new_app quotes the program itself; the full command is set below.
            new_app(
                &GameEntry {
                    name: &rec.title,
                    exe: Path::new(&program),
                    working_dir: Path::new(&folder),
                    cover_path: None,
                    uuid: "",
                },
                Profile::Full,
            )
        }
    };
    let obj = app
        .as_object_mut()
        .ok_or("the host entry is not an object")?;
    obj.insert("name".into(), json!(rec.title));
    if let Some(cmd) = command_of(rec) {
        obj.insert("cmd".into(), json!(cmd));
    } else if is_keep_alive_ping(rec) {
        obj.insert("cmd".into(), json!(""));
    }
    if let Some(folder) = working_folder_of(rec)
        && command_of(rec).is_some()
    {
        obj.insert("working-dir".into(), json!(format!("\"{folder}\"")));
    }
    if let Some(cover) = ctx.covers.get(&rec.id) {
        obj.insert("image-path".into(), json!(cover));
    }
    let s = &rec.streaming;
    let portrait = s.orientation == Orientation::Portrait;
    // Portrait needs the host's virtual display (only it takes a phone's shape).
    obj.insert(
        "virtual-display".into(),
        json!(portrait || s.virtual_display),
    );
    obj.insert("scale-factor".into(), json!(s.resolution_boost));
    // "Quit the game when the stream disconnects", from the phone's game sheet.
    obj.insert("terminate-on-pause".into(), json!(s.quit_on_disconnect));

    // Kynthos's display step: added for portrait games; for landscape games an existing one is kept (it sets
    // Windows back to landscape scaling) and none is added.
    if let Some(script) = &ctx.display_script {
        let has_display = prep_has(&app, DISPLAY_SCRIPT_NAME);
        if portrait || has_display {
            let shape = if portrait {
                crate::profile::Orientation::Portrait
            } else {
                crate::profile::Orientation::Landscape
            };
            set_step(
                &mut app,
                DISPLAY_SCRIPT_NAME,
                Some(display_prep_cmd(script, shape)),
            );
            set_step(
                &mut app,
                "apps.json.bak_",
                Some(apollo_tidy_prep_cmd(&ctx.host_config_dir)),
            );
        }
    }
    match backup_entry(rec, ctx)? {
        BackupStep::Set(step) => set_step(&mut app, "kynthos-save-backup.ps1", Some(step)),
        BackupStep::Remove => set_step(&mut app, "kynthos-save-backup.ps1", None),
        BackupStep::Keep => {}
    }
    match (&ctx.play_hook, ctx.hooked.contains(&rec.id)) {
        (Some((script, key)), true) => set_step(
            &mut app,
            crate::play_hook::SCRIPT_NAME,
            Some(crate::play_hook::prep_cmd(script, key, rec.id.as_str())),
        ),
        (_, false) => set_step(&mut app, crate::play_hook::SCRIPT_NAME, None),
        // Wanted but the script is not there right now: the existing step stays.
        (None, true) => {}
    }
    Ok(app)
}

enum BackupStep {
    Set(Value),
    Remove,
    /// The game wants a backup but the script is not found right now: the existing step stays as it is.
    Keep,
}

/// Puts Kynthos's pre-launch step marked by `marker` in place (where it already is, so the order of steps never
/// churns), adds it at the end when new, or removes it with `None`. Other steps, hand-made ones too, stay.
fn set_step(app: &mut Value, marker: &str, entry: Option<Value>) {
    let Some(obj) = app.as_object_mut() else {
        return;
    };
    let mut steps = obj
        .get("prep-cmd")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    // Kynthos's own steps are PowerShell commands naming its marker; a hand-made step that only mentions it is not.
    let is_ours = |c: &Value| {
        c.get("do").and_then(Value::as_str).is_some_and(|d| {
            d.trim_start()
                .to_ascii_lowercase()
                .starts_with("powershell")
                && crate::profile::names_script(d, marker)
        })
    };
    match (steps.iter().position(is_ours), entry) {
        (Some(i), Some(e)) => {
            // Fields Kynthos does not set on its step (added in the host's page) stay.
            match (steps[i].as_object_mut(), e.as_object()) {
                (Some(old), Some(new)) => {
                    for (k, v) in new {
                        old.insert(k.clone(), v.clone());
                    }
                }
                _ => steps[i] = e,
            }
            let mut seen = false;
            steps.retain(|c| !is_ours(c) || !std::mem::replace(&mut seen, true));
        }
        (None, Some(e)) => steps.push(e),
        (_, None) => steps.retain(|c| !is_ours(c)),
    }
    if steps.is_empty() && !obj.contains_key("prep-cmd") {
        return;
    }
    obj.insert("prep-cmd".into(), Value::Array(steps));
}

/// The save-backup step for a streamed launch, or `None` when the game does not ask for one.
fn backup_entry(rec: &GameRecord, ctx: &SyncContext) -> Result<BackupStep, String> {
    let i = &rec.install;
    let (Some(source), true) = (&i.save_folder, i.backup_saves_first) else {
        return Ok(BackupStep::Remove);
    };
    let Some(script) = &ctx.backup_script else {
        return Ok(BackupStep::Keep);
    };
    let name = kynthos_launch::saves::safe_file_name(&rec.title);
    let dest = ctx.saves_root.join(&name);
    let source = checked_backup_path(&unquote(source))?;
    let dest = checked_backup_path(&dest.to_string_lossy())?;
    Ok(BackupStep::Set(backup_prep_cmd(
        script, &source, &dest, &name,
    )))
}

fn prep_has(app: &Value, marker: &str) -> bool {
    app.get("prep-cmd")
        .and_then(Value::as_array)
        .is_some_and(|cmds| {
            cmds.iter().any(|c| {
                c.get("do")
                    .and_then(Value::as_str)
                    .is_some_and(|d| crate::profile::names_script(d, marker))
            })
        })
}

/// The managed fields that differ, comparing paths the way Windows does (quotes, case and a trailing slash do not
/// count).
pub fn differing(current: &Value, desired: &Value) -> Vec<&'static str> {
    MANAGED
        .iter()
        .copied()
        .filter(|f| !same_field(f, current.get(*f), desired.get(*f)))
        .collect()
}

fn same_field(field: &str, a: Option<&Value>, b: Option<&Value>) -> bool {
    let text = |v: Option<&Value>| v.and_then(Value::as_str).unwrap_or_default().to_string();
    match field {
        "working-dir" | "image-path" => {
            let n = |s: String| {
                unquote(&s)
                    .replace('/', "\\")
                    .trim_end_matches('\\')
                    .to_lowercase()
            };
            n(text(a)) == n(text(b))
        }
        "cmd" => {
            let n = |s: String| {
                kynthos_catalog::command::split_command(&s)
                    .map(|(p, args)| (p.to_lowercase(), args))
            };
            n(text(a)) == n(text(b))
        }
        "virtual-display" => {
            a.and_then(Value::as_bool).unwrap_or(false)
                == b.and_then(Value::as_bool).unwrap_or(false)
        }
        "terminate-on-pause" => {
            a.and_then(Value::as_bool).unwrap_or(false)
                == b.and_then(Value::as_bool).unwrap_or(false)
        }
        "scale-factor" => {
            a.and_then(Value::as_u64).unwrap_or(100) == b.and_then(Value::as_u64).unwrap_or(100)
        }
        "prep-cmd" => {
            let n = |v: Option<&Value>| v.and_then(Value::as_array).cloned().unwrap_or_default();
            n(a) == n(b)
        }
        _ => a == b,
    }
}

/// What the host must be able to do for the sync. `ApolloClient` is the real one; tests use a recorded list.
#[allow(async_fn_in_trait)]
pub trait HostApi {
    async fn apps(&self) -> Result<AppsResponse, ApolloError>;
    async fn save_app(&self, app: &Value) -> Result<(), ApolloError>;
    async fn create_app(&self, app: &Value) -> Result<String, ApolloError>;
    async fn delete_app(&self, uuid: &str) -> Result<(), ApolloError>;
    /// Names of the devices streaming right now.
    async fn connected_clients(&self) -> Result<Vec<String>, ApolloError>;
    /// Ends the running app (and with it any stream).
    async fn close_app(&self) -> Result<(), ApolloError>;
}

impl HostApi for crate::client::ApolloClient {
    async fn connected_clients(&self) -> Result<Vec<String>, ApolloError> {
        crate::client::ApolloClient::connected_clients(self).await
    }
    async fn close_app(&self) -> Result<(), ApolloError> {
        crate::client::ApolloClient::close_app(self).await
    }
    async fn apps(&self) -> Result<AppsResponse, ApolloError> {
        crate::client::ApolloClient::apps(self).await
    }
    async fn save_app(&self, app: &Value) -> Result<(), ApolloError> {
        crate::client::ApolloClient::save_app(self, app).await
    }
    async fn create_app(&self, app: &Value) -> Result<String, ApolloError> {
        crate::client::ApolloClient::create_app(self, app).await
    }
    async fn delete_app(&self, uuid: &str) -> Result<(), ApolloError> {
        crate::client::ApolloClient::delete_app(self, uuid).await
    }
}

/// What `apply` did. New host entries and imports are for the caller to write into the catalog.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct ApplyReport {
    /// Game and the uuid of the entry made for it.
    pub created: Vec<(GameId, String)>,
    /// Game and the uuid of an earlier entry it takes back (store it like a created one).
    pub adopted: Vec<(GameId, String)>,
    pub updated: Vec<String>,
    pub deleted: Vec<String>,
    /// Host entries to add to the catalog once (see `import_record`).
    pub to_import: Vec<Value>,
    pub failed: Vec<(String, String)>,
}

/// Writes a plan's changes. One failing change never stops the others.
pub async fn apply(host: &impl HostApi, plan: &SyncPlan) -> ApplyReport {
    let mut report = ApplyReport::default();
    for change in &plan.changes {
        match change {
            HostChange::Create {
                game_id,
                title,
                app,
            } => match host.create_app(app).await {
                Ok(uuid) => report.created.push((game_id.clone(), uuid)),
                Err(e) => report.failed.push((title.clone(), e.to_string())),
            },
            HostChange::Update { title, app, .. } => match host.save_app(app).await {
                Ok(()) => report.updated.push(title.clone()),
                Err(e) => report.failed.push((title.clone(), e.to_string())),
            },
            HostChange::Delete { title, uuid, .. } => match host.delete_app(uuid).await {
                Ok(()) => report.deleted.push(title.clone()),
                Err(e) => report.failed.push((title.clone(), e.to_string())),
            },
            HostChange::Adopt { game_id, uuid, .. } => {
                report.adopted.push((game_id.clone(), uuid.clone()))
            }
            HostChange::Import { app, .. } => report.to_import.push(app.clone()),
        }
    }
    report
}

/// A catalog record for a host entry Kynthos did not make (imported once). Same rules as the migration.
pub fn import_record(app: &Value, now: chrono::DateTime<chrono::Utc>) -> Option<GameRecord> {
    let uuid = app_uuid(app)?;
    let name = app
        .get("name")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|n| !n.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| format!("Host entry {uuid}"));
    let kind = match crate::apps::kind(app) {
        crate::apps::AppKind::Game => Kind::Game,
        _ => Kind::App,
    };
    let mut rec = GameRecord::draft(name, kind, Source::Host, now);
    let fields = crate::links::SyncedFields::read(app);
    if let Some((program, args)) = kynthos_catalog::command::split_command(&fields.cmd) {
        rec.install.program = Some(program);
        rec.install.arguments = args;
    }
    let wd = unquote(&fields.working_dir);
    rec.install.working_folder = (!wd.is_empty()).then_some(wd);
    let l = crate::profile::LandscapeSettings::read(app);
    rec.streaming.virtual_display = l.virtual_display;
    rec.streaming.resolution_boost = l.scale_factor.clamp(100, 200) as u16;
    rec.streaming.quit_on_disconnect = quits_on_disconnect(app);
    rec.streaming.orientation = match crate::apps::current_shape(app) {
        crate::profile::Orientation::Portrait => Orientation::Portrait,
        crate::profile::Orientation::Landscape => Orientation::Landscape,
    };
    rec.streaming.host_app_uuid = Some(uuid.clone());
    rec.keys.push(format!("apollo:{uuid}"));
    Some(rec)
}

#[cfg(test)]
#[path = "host_sync_tests.rs"]
mod tests;

/// The host's "terminate on pause" (quit the game when the stream disconnects); off when unset.
pub fn quits_on_disconnect(app: &Value) -> bool {
    app.get("terminate-on-pause")
        .and_then(Value::as_bool)
        .unwrap_or(false)
}
