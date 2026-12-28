//! The operations Kynthos's UI (and later the phone) calls: add, edit, sync, remove.

use crate::client::{ApolloClient, app_uuid};
use crate::covers::{self, CoverCandidate, SteamGridDb};
use crate::credentials;
use crate::error::ApolloError;
use crate::exe::{self, ExeChoice};
use crate::extras;
use crate::links::{AppLink, PendingExe};
use crate::profile::{self, LandscapeSettings, Orientation, Profile};
use crate::steam;
use crate::steam_art::{self, ArtSource};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use specta::Type;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use tokio::sync::Mutex;
use tracing::{info, warn};

type Result<T> = std::result::Result<T, ApolloError>;

#[derive(Debug, Clone, Serialize, Type)]
pub struct ApolloStatus {
    pub apollo_login_saved: bool,
    pub steamgriddb_key_saved: bool,
    pub reachable: bool,
    pub host_name: String,
    /// Apollo's host uuid; the stream client finds the PC by it.
    pub host_uuid: String,
    pub error: Option<String>,
    pub host_kind: crate::host::HostKind,
    pub host_label: String,
    pub host_config_dir: String,
    pub host_service_name: String,
    pub token_saved: bool,
    /// The read-only token for status, history and stats is stored.
    pub read_token_saved: bool,
}

#[derive(Debug, Clone, Serialize, Type)]
pub struct LinkedGame {
    pub link: AppLink,
    /// Local copy of the Apollo cover, for Fit to display.
    pub cover_file: Option<String>,
    /// False when the exe Apollo launches no longer exists (moved or uninstalled).
    pub exe_exists: bool,
    /// True when the user chose Keep while the game's files are missing.
    pub kept: bool,
    /// True when a store install link exists for this game.
    pub can_reinstall: bool,
    /// Store the game came from, when known.
    pub store: Option<crate::missing::Store>,
}

#[derive(Debug, Clone, Deserialize, Type)]
pub struct AddGameRequest {
    pub game_key: String,
    pub title: String,
    pub exe: String,
    pub working_dir: Option<String>,
    /// SteamGridDB image to use; `None` picks the top result.
    pub cover_url: Option<String>,
    pub profile: Option<Profile>,
    pub orientation: Option<Orientation>,
}

#[derive(Debug, Clone, Default, Deserialize, Type)]
pub struct GamePatch {
    pub name: Option<String>,
    pub exe: Option<String>,
    pub working_dir: Option<String>,
}

#[derive(Debug, Clone, Serialize, Type)]
#[serde(tag = "kind", content = "value", rename_all = "snake_case")]
pub enum AutoAddOutcome {
    Added(AppLink),
    AlreadyLinked(AppLink),
    /// Held: the user must pick the exe.
    NeedsExe(PendingExe),
    NoExecutable,
    /// Apollo login not saved yet; nothing was done.
    NotConfigured(String),
}

#[derive(Debug, Clone, Default, Serialize, Type)]
pub struct SyncReport {
    pub adopted: Vec<String>,
    pub unlinked: Vec<String>,
}

/// Asks the playtime recorder for its per-game totals.
pub type RecordedSource = Box<dyn Fn() -> crate::stream_plays::Recorded + Send + Sync>;

pub struct ApolloService {
    recorded: std::sync::OnceLock<RecordedSource>,
    client: Mutex<Option<Arc<ApolloClient>>>,
    /// Every stream, from Apollo (see history.rs).
    history: Mutex<crate::history::History>,
    /// What the latest history poll saw (see live.rs).
    live: std::sync::Mutex<Option<crate::live::Live>>,
    /// Shape of the latest one-off launch per Apollo uuid, and when.
    launch_shapes: std::sync::Mutex<HashMap<String, (Orientation, std::time::Instant)>>,
    /// When an automatic art pick last found nothing or failed, per game key
    /// and shape, so a widget asking again does not hit SteamGridDB each time.
    art_misses: std::sync::Mutex<HashMap<(String, covers::ArtShape), std::time::Instant>>,
    /// App edits waiting for the stream to end (see apps.rs).
    pub(crate) pending_edits: tokio::sync::Mutex<crate::apps::PendingEdits>,
    /// The permission automation's setting and tally (see perms.rs).
    grant: Mutex<crate::perms::AutoGrantSettings>,
    /// The stream guard's memory between polls (see screen_guard.rs).
    guard: std::sync::Mutex<crate::screen_guard::GuardState>,
    /// While set and in the future, the host refused the status route (old token): not asked.
    status_refused_until: std::sync::Mutex<Option<std::time::Instant>>,
    /// The game catalog and the one-way host sync (see games.rs).
    pub(crate) games: crate::games::Games,
    /// Last known on-disk availability per listed game, for `library::changed` flip detection.
    pub(crate) missing: std::sync::Mutex<crate::missing::MissingTracker>,
    /// Optional listener invoked when a game's on-disk availability flips.
    pub(crate) missing_notifier: std::sync::Mutex<Option<crate::missing::MissingNotifier>>,
}

/// How long to leave `/api/session/status` alone after the host refused the token.
const STATUS_REFUSED_BACKOFF: std::time::Duration = std::time::Duration::from_secs(10 * 60);

/// How often stream history asks Apollo what is running.
const HISTORY_POLL: std::time::Duration = std::time::Duration::from_secs(10);
/// A one-off "Launch in ..." counts for a stream that starts within this long.
const LAUNCH_SHAPE_WINDOW: std::time::Duration = std::time::Duration::from_secs(180);
/// How long a request for art waits on SteamGridDB for an automatic pick
/// before serving the fallback instead.
const AUTO_ART_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(12);
/// After an automatic pick found nothing or failed, how long before asking again.
const AUTO_ART_RETRY: std::time::Duration = std::time::Duration::from_secs(10 * 60);

/// Resolution boosts the game sheet offers (Apollo's resolution multiplier, %).
pub const RESOLUTION_BOOSTS: &[u64] = &[100, 130, 150];

/// One game's options for the phone's game sheet.
#[derive(Debug, Clone, Serialize, Type)]
pub struct GameOptions {
    pub game_key: String,
    pub default_shape: Orientation,
    pub resolution_boost: u64,
    pub quit_on_disconnect: bool,
    /// Where Kynthos backs up its saves before launch, when that is on.
    pub save_backup_folder: Option<String>,
    /// When the newest save backup was made (local ISO time), if there is one.
    pub last_backup: Option<String>,
    /// The program the game starts (from the catalog record's launch command), or the emulator's
    /// for an emulator game. Absent when the game has no launch command.
    pub program_path: Option<String>,
}

#[derive(Debug, Clone, Serialize, PartialEq, Type)]
pub struct AppOptions {
    pub resolution_boost: u64,
    pub quit_on_disconnect: bool,
}

pub(crate) fn options_from_app(app: &Value) -> AppOptions {
    let resolution_boost = app
        .get("scale-factor")
        .and_then(Value::as_u64)
        .unwrap_or(100);
    let quit_on_disconnect = app
        .get("terminate-on-pause")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    AppOptions {
        resolution_boost,
        quit_on_disconnect,
    }
}

/// What is streaming right now, for the phone's "Streaming now" card.
#[derive(Debug, Clone, Serialize, Type)]
pub struct CurrentSession {
    pub app_uuid: String,
    pub app_name: String,
    pub device: String,
    pub orientation: Orientation,
    pub started_at: String,
    pub seconds: i64,
    /// False when the game runs on the PC but no device is connected (the
    /// phone left the stream); `device` is then the one that last streamed it.
    pub connected: bool,
    /// The host's pause flag; absent when unknown (older apps ignore the field).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub paused: Option<bool>,
    /// True when the game is paused and the virtual display it needs is gone, so it cannot
    /// be resumed (see screen_guard.rs); absent when unknown.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub screen_lost: Option<bool>,
}

impl Default for ApolloService {
    fn default() -> Self {
        Self::new()
    }
}

fn cover_cache_dir() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .data_local_dir()
        .join(kynthos_paths::app_id())
        .join("apollo-covers")
}

/// Apollo cover file key, stable per game.
fn cover_key(game_key: &str) -> String {
    let id = uuid::Uuid::new_v5(&uuid::Uuid::NAMESPACE_URL, game_key.as_bytes());
    format!("kynthos_{}", &id.simple().to_string()[..12])
}

/// Where Kynthos keeps the covers it hands to the streaming host as `image-path`.
fn host_cover_dir() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id())
        .join("apollo")
        .join("covers")
}

/// Saves `png` as `<key>-<short hash>.png` in `dir` and removes the game's older covers. The name
/// changes with the picture, so the host and the phones never show a stale cached one.
fn write_host_cover(dir: &Path, key: &str, png: &[u8]) -> std::io::Result<PathBuf> {
    std::fs::create_dir_all(dir)?;
    let hash = uuid::Uuid::new_v5(&uuid::Uuid::NAMESPACE_OID, png)
        .simple()
        .to_string();
    let target = dir.join(format!("{key}-{}.png", &hash[..10]));
    let tmp = target.with_extension("png.new");
    std::fs::write(&tmp, png)?;
    std::fs::rename(&tmp, &target)?;
    let prefix = format!("{key}-");
    for entry in std::fs::read_dir(dir)?.flatten() {
        let path = entry.path();
        let name = entry.file_name().to_string_lossy().into_owned();
        if path != target && name.starts_with(&prefix) && name.ends_with(".png") {
            let _ = std::fs::remove_file(path);
        }
    }
    Ok(target)
}

#[cfg(test)]
mod host_cover_tests {
    use super::*;

    fn scratch(name: &str) -> PathBuf {
        let dir =
            std::env::temp_dir().join(format!("kynthos-cover-test-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        dir
    }

    #[test]
    fn writes_the_png_and_names_it_after_the_key() {
        let dir = scratch("write");
        let path = write_host_cover(&dir, "kynthos_abc", b"\x89PNG-one").unwrap();
        assert_eq!(std::fs::read(&path).unwrap(), b"\x89PNG-one");
        assert!(
            path.file_name()
                .unwrap()
                .to_string_lossy()
                .starts_with("kynthos_abc-")
        );
        assert_eq!(path.extension().unwrap(), "png");
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn a_new_picture_gets_a_new_name_and_replaces_the_old_one() {
        let dir = scratch("replace");
        let first = write_host_cover(&dir, "kynthos_abc", b"one").unwrap();
        let second = write_host_cover(&dir, "kynthos_abc", b"two").unwrap();
        assert_ne!(first, second);
        assert!(!first.exists());
        assert!(second.exists());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn the_same_picture_keeps_its_name_and_other_games_are_left_alone() {
        let dir = scratch("keep");
        let other = write_host_cover(&dir, "kynthos_other", b"x").unwrap();
        let first = write_host_cover(&dir, "kynthos_abc", b"same").unwrap();
        let again = write_host_cover(&dir, "kynthos_abc", b"same").unwrap();
        assert_eq!(first, again);
        assert!(again.exists());
        assert!(other.exists());
        let _ = std::fs::remove_dir_all(dir);
    }
}

impl ApolloService {
    /// A service with a catalog in memory (tests; Kynthos itself uses `with_games`).
    pub fn new() -> Self {
        Self::with_games(crate::games::Games::in_memory())
    }

    /// The service on Kynthos's real catalog.
    pub fn with_games(games: crate::games::Games) -> Self {
        Self {
            games,
            recorded: std::sync::OnceLock::new(),
            client: Mutex::new(None),
            // The live session tracker only; plays are kept in the catalog (stream_plays.rs).
            history: Mutex::new(crate::history::History::default()),
            live: std::sync::Mutex::new(None),
            launch_shapes: std::sync::Mutex::new(HashMap::new()),
            art_misses: std::sync::Mutex::new(HashMap::new()),
            pending_edits: tokio::sync::Mutex::new(crate::apps::PendingEdits::default()),
            grant: Mutex::new(crate::perms::AutoGrantSettings::load()),
            guard: std::sync::Mutex::new(crate::screen_guard::GuardState::default()),
            status_refused_until: std::sync::Mutex::new(None),
            missing: std::sync::Mutex::new(crate::missing::MissingTracker::default()),
            missing_notifier: std::sync::Mutex::new(None),
        }
    }

    pub(crate) async fn client(&self) -> Result<Arc<ApolloClient>> {
        let mut guard = self.client.lock().await;
        if let Some(c) = guard.as_ref() {
            return Ok(c.clone());
        }
        let token = credentials::vibepollo_token()?;
        let login = credentials::apollo_login();

        let (user, pass) = match login {
            Ok((u, p)) => (u, p),
            Err(_) if token.is_some() => (String::new(), String::new()),
            Err(e) => return Err(e),
        };

        let read_token = credentials::read_token().unwrap_or(None);
        let c = Arc::new(
            ApolloClient::with_options(crate::client::APOLLO_BASE_URL.into(), user, pass, token)?
                .with_read_token(read_token),
        );
        *guard = Some(c.clone());
        Ok(c)
    }

    /// One-time pairing PIN from the host, using the saved host login.
    pub async fn create_otp(&self, passphrase: &str, device_name: &str) -> Result<String> {
        Ok(self
            .client()
            .await?
            .create_otp(passphrase, device_name)
            .await?
            .otp)
    }

    /// Gives the host the PIN a device shows, using the saved host login.
    pub async fn submit_pin(&self, pin: &str, name: &str) -> Result<bool> {
        self.client().await?.submit_pin(pin, name).await
    }

    /// Forget the cached client, e.g. after the login changed.
    pub async fn reset_client(&self) {
        *self.client.lock().await = None;
    }

    /// Creates a scoped Vibepollo API token with the saved web UI login and stores it in Credential Manager.
    pub async fn create_vibepollo_token(&self) -> Result<()> {
        let (user, pass) = credentials::apollo_login()?;
        let c =
            ApolloClient::with_options(crate::client::APOLLO_BASE_URL.into(), user, pass, None)?;
        let token = c.create_token().await?;
        credentials::set_vibepollo_token(&token)?;
        self.reset_client().await;
        Ok(())
    }

    /// Creates a read-only host token with the saved login and stores it in
    /// Credential Manager. The secret never leaves this function.
    pub async fn create_scoped_token(&self) -> Result<()> {
        let (user, pass) = credentials::apollo_login()?;
        let c =
            ApolloClient::with_options(crate::client::APOLLO_BASE_URL.into(), user, pass, None)?;
        let token = c.create_read_token().await?;
        credentials::set_read_token(&token)?;
        self.reset_client().await;
        Ok(())
    }

    pub async fn status(&self) -> ApolloStatus {
        let (mut apollo_login_saved, steamgriddb_key_saved) = credentials::status();
        let token_saved = crate::credentials::token_saved();
        apollo_login_saved = apollo_login_saved || token_saved;
        let host_info = crate::host::refresh();
        let mut status = ApolloStatus {
            apollo_login_saved,
            steamgriddb_key_saved,
            reachable: false,
            host_name: String::new(),
            host_uuid: String::new(),
            error: None,
            host_kind: host_info.kind,
            host_label: host_info.display_name().to_string(),
            host_config_dir: host_info.config_dir.to_string_lossy().into_owned(),
            host_service_name: host_info.service_name,
            token_saved,
            read_token_saved: credentials::read_token_saved(),
        };
        if apollo_login_saved {
            match self.client().await {
                Ok(c) => match c.apps().await {
                    Ok(apps) => {
                        status.reachable = true;
                        status.host_name = apps.host_name;
                        status.host_uuid = apps.host_uuid;
                    }
                    Err(e) => status.error = Some(e.to_string()),
                },
                Err(e) => status.error = Some(e.to_string()),
            }
        }
        status
    }

    pub async fn search_covers(&self, title: &str) -> Result<Vec<CoverCandidate>> {
        let Ok(key) = credentials::steamgriddb_key() else {
            return Ok(self.steam_cover_for_title(title).await);
        };
        let sgdb = SteamGridDb::new(key);
        let Some(game) = sgdb.search(title).await?.into_iter().next() else {
            return Ok(Vec::new());
        };
        sgdb.covers(game.id).await
    }

    /// Downloads, fits and uploads a cover; returns Apollo's path to it.
    pub(crate) async fn upload_cover(
        &self,
        _client: &ApolloClient,
        game_key: &str,
        title: &str,
        url: Option<&str>,
    ) -> Result<Option<String>> {
        let url = match (credentials::steamgriddb_key(), url) {
            (_, Some(u)) => u.to_string(),
            (Ok(key), None) => {
                let sgdb = SteamGridDb::new(key);
                match self.sgdb_game_for(&sgdb, game_key, title).await? {
                    Some(game) => match sgdb.covers(game.id).await?.into_iter().next() {
                        Some(c) => c.url,
                        None => return Ok(None),
                    },
                    None => return Ok(None),
                }
            }
            (Err(_), None) => match self
                .steam_art_for(game_key, title, covers::ArtShape::Portrait)
                .await
            {
                Some(u) => u,
                None => return Ok(None),
            },
        };
        let source = match self.cropped_portrait(game_key, &url).await {
            Some(cropped) => cropped,
            None => covers::download_picture(&url).await?,
        };
        let png = covers::fit_cover(&source)?;
        // Vibepollo's `/api/covers/upload` only takes an images.igdb.com URL, so it cannot accept
        // this picture. The host app's `image-path` may be any readable PNG, so keep the file here.
        let path = write_host_cover(&host_cover_dir(), &cover_key(game_key), &png)
            .map_err(|e| ApolloError::Other(format!("Could not save the cover: {e}")))?;
        Ok(Some(path.display().to_string()))
    }

    pub async fn add_game(&self, req: AddGameRequest) -> Result<AppLink> {
        let client = self.client().await?;
        let exe = req.exe.trim().trim_matches('"').to_string();
        let working_dir = req
            .working_dir
            .map(|w| w.trim().trim_matches('"').to_string())
            .filter(|w| !w.is_empty())
            .or_else(|| Path::new(&exe).parent().map(|p| p.display().to_string()));
        let name = covers::clean_title(&req.title);
        let cover = self
            .upload_cover(&client, &req.game_key, &req.title, req.cover_url.as_deref())
            .await
            .unwrap_or_else(|e| {
                warn!("Cover skipped for {name}: {e}");
                None
            });
        let shape = match req.orientation.unwrap_or(Orientation::Landscape) {
            Orientation::Landscape => kynthos_catalog::Orientation::Landscape,
            Orientation::Portrait => kynthos_catalog::Orientation::Portrait,
        };
        let now = chrono::Utc::now();
        let fill = |r: &mut kynthos_catalog::GameRecord| {
            r.title = name.clone();
            r.install.program = Some(exe.clone());
            r.install.arguments.clear();
            r.install.emulator = None;
            r.install.working_folder = working_dir.clone();
            r.streaming.orientation = shape;
            r.hidden = false;
            if let Some(file) = &cover {
                crate::game_edits::set_art_choice(
                    r,
                    crate::game_edits::HOST_COVER,
                    Some(file.clone()),
                    None,
                );
                if let Some(url) = &req.cover_url {
                    crate::game_edits::set_art_choice(r, "portrait", Some(url.clone()), None);
                }
            }
        };
        // The game's record when Kynthos knows it (a repack download), else a new one.
        let existing = crate::views::resolve(&self.games.lock(), &req.game_key)
            .map_err(|e| ApolloError::Other(e.to_string()))?;
        let id = match existing {
            Some(r) => {
                self.games
                    .lock()
                    .modify(&r.id, now, |r| {
                        fill(r);
                        Ok(())
                    })
                    .map_err(|e| ApolloError::Other(e.to_string()))?
                    .id
            }
            None => {
                let key = req.game_key.trim();
                let source = if key.starts_with("http") {
                    kynthos_catalog::Source::Repack
                } else {
                    kynthos_catalog::Source::Manual
                };
                let mut r = kynthos_catalog::GameRecord::draft(
                    name.clone(),
                    kynthos_catalog::Kind::Game,
                    source,
                    now,
                );
                if !key.is_empty() && !key.starts_with(crate::views::ID_KEY) {
                    r.keys.push(key.to_string());
                }
                if key.starts_with("http") {
                    r.post_url = Some(key.to_string());
                }
                fill(&mut r);
                self.games
                    .lock()
                    .insert(&r, now)
                    .map_err(|e| ApolloError::Other(e.to_string()))?
                    .id
            }
        };
        self.games.changed();
        // Make the host entry now, so the phone and TV see the game straight away.
        if let Err(e) = self.sync_host_once().await {
            warn!("{name} is in the catalog; its host entry follows at the next sync: {e}");
        }
        let rec = self
            .game_by_id(&id)?
            .ok_or_else(|| ApolloError::NotFound(name.clone()))?;
        let link = self.game_view(&rec);
        info!("Added {name} ({})", link.apollo_uuid);

        // Best effort: a shortcut failure never undoes the game.
        if let Err(e) = Self::shortcut_for(&link) {
            warn!("S-Games shortcut for {} skipped: {e}", link.title);
        }
        Ok(link)
    }

    fn shortcut_for(link: &AppLink) -> Result<PathBuf> {
        let exe = profile::cmd_exe(&json!({ "cmd": link.last_synced.cmd }))
            .ok_or_else(|| ApolloError::Other("The app has no executable".into()))?;
        let dir = profile::unquote(&link.last_synced.working_dir).to_string();
        let exe = PathBuf::from(exe);
        let dir = if dir.is_empty() {
            exe.parent().map(Path::to_path_buf).unwrap_or_default()
        } else {
            PathBuf::from(dir)
        };
        let cover = PathBuf::from(profile::unquote(&link.last_synced.image_path));
        extras::create_shortcut(
            &link.title,
            &exe,
            &dir,
            cover.is_file().then_some(cover.as_path()),
        )
    }

    /// Creates (or refreshes) the game's S-Games shortcut and icon.
    pub async fn create_shortcut(&self, game_key: &str) -> Result<String> {
        let link = self.link(game_key).await?;
        Ok(Self::shortcut_for(&link)?.display().to_string())
    }

    /// Backs up `source` (a save file or folder) into `dest` before each launch.
    /// `None` removes Kynthos's backup step; other prep commands are kept.
    pub async fn set_save_backup(
        &self,
        game_key: &str,
        target: Option<(String, String)>,
    ) -> Result<AppLink> {
        // The backup goes to Kynthos's one backups folder (a folder per game); a chosen destination is not used
        // any more, since launches on this PC back up there too.
        self.catalog_set_save_backup(game_key, target.map(|(source, _dest)| source))
    }

    /// Called after an install. Makes sure the catalog has the game (folder and version from the repack title),
    /// then adds it to the host unattended when its program is clear.
    pub async fn auto_add(
        &self,
        game_key: String,
        title: String,
        install_path: String,
    ) -> Result<AutoAddOutcome> {
        let rec = self.ensure_installed_record(&game_key, &title, &install_path)?;
        if crate::views::listed(&rec) {
            return Ok(AutoAddOutcome::AlreadyLinked(self.game_view(&rec)));
        }
        if let Err(e) = credentials::apollo_login() {
            warn!("Auto-add of {title} skipped, host login not saved: {e}");
            return Ok(AutoAddOutcome::NotConfigured(e.to_string()));
        }
        let ranked = kynthos_library::commands::rank_game_executables(Path::new(&install_path));
        let choice = exe::choose(&title, &ranked);
        let exe_hint = match &choice {
            ExeChoice::Clear(exe) => Some(exe.clone()),
            _ => None,
        };
        let identity = crate::host_match::GameIdentity {
            title: title.clone(),
            exe: exe_hint,
            folder: Some(install_path.clone()).filter(|f| !f.is_empty()),
        };
        if let Some(link) = self.link_confident_host_app(&game_key, &identity).await {
            return Ok(AutoAddOutcome::Added(link));
        }
        match choice {
            ExeChoice::Clear(exe) => {
                let link = self
                    .add_game(AddGameRequest {
                        game_key,
                        title,
                        exe,
                        working_dir: None,
                        cover_url: None,
                        profile: None,
                        orientation: None,
                    })
                    .await?;
                Ok(AutoAddOutcome::Added(link))
            }
            ExeChoice::Ambiguous(candidates) => {
                // The game waits in the catalog with no program; `pending` lists it with these candidates.
                self.forget_dismissed(&game_key);
                Ok(AutoAddOutcome::NeedsExe(PendingExe {
                    game_key,
                    title,
                    candidates,
                }))
            }
            ExeChoice::NotFound => {
                warn!("Auto-add of {title} found no executable in {install_path}");
                Ok(AutoAddOutcome::NoExecutable)
            }
        }
    }

    /// The catalog record of a game Kynthos just installed: found by its key, else made (a repack game with its
    /// folder and the version in its title). The folder is set only here, from the install, never guessed.
    fn ensure_installed_record(
        &self,
        game_key: &str,
        title: &str,
        install_path: &str,
    ) -> Result<kynthos_catalog::GameRecord> {
        let now = chrono::Utc::now();
        let folder = Some(install_path.trim().to_string()).filter(|f| !f.is_empty());
        let version = crate::catalog_migration::version_in(title);
        let found = crate::views::resolve(&self.games.lock(), game_key)
            .map_err(|e| ApolloError::Other(e.to_string()))?;
        let stored = match found {
            Some(r) => self
                .games
                .lock()
                .modify(&r.id, now, |r| {
                    if folder.is_some() {
                        r.install.folder = folder.clone();
                    }
                    if version.is_some() {
                        r.installed_version = version.clone();
                    }
                    r.names.push(title.to_string());
                    Ok(())
                })
                .map_err(|e| ApolloError::Other(e.to_string()))?,
            None => {
                let mut r = kynthos_catalog::GameRecord::draft(
                    covers::clean_title(title),
                    kynthos_catalog::Kind::Game,
                    kynthos_catalog::Source::Repack,
                    now,
                );
                let key = game_key.trim();
                if !key.is_empty() {
                    r.keys.push(key.to_string());
                }
                if key.starts_with("http") {
                    r.post_url = Some(key.to_string());
                }
                r.install.folder = folder;
                r.installed_version = version;
                r.names.push(title.to_string());
                self.games
                    .lock()
                    .insert(&r, now)
                    .map_err(|e| ApolloError::Other(e.to_string()))?
            }
        };
        self.games.changed();
        Ok(stored)
    }

    /// Links the host app that already runs this game when exactly one runs
    /// the same program, so auto-add does not make a duplicate. Anything less
    /// certain (none, several, host unreachable) returns `None` and the normal
    /// add or pick-the-exe path goes on.
    async fn link_confident_host_app(
        &self,
        game_key: &str,
        identity: &crate::host_match::GameIdentity,
    ) -> Option<AppLink> {
        let client = self.client().await.ok()?;
        let apps = client.apps().await.ok()?.apps;
        let views: Vec<AppLink> = self
            .games
            .lock()
            .list(&kynthos_catalog::ListFilter {
                kind: None,
                include_hidden: true,
            })
            .ok()?
            .iter()
            .filter(|r| r.streaming.host_app_uuid.is_some())
            .map(|r| crate::views::link_view(r, None))
            .collect();
        let taken = crate::host_match::taken_uuids(views.iter());
        let found = crate::host_match::rank_matches(identity, &apps, &taken);
        let id = crate::host_match::confident_match(&found)?.id.clone();
        match self.link_existing_app(game_key, &id).await {
            Ok(link) => {
                info!("Auto-add linked {} to its existing host app", link.title);
                Some(link)
            }
            Err(e) => {
                warn!("Auto-add could not link the existing host app: {e}");
                None
            }
        }
    }

    /// Installed games waiting for their program to be picked: a folder, no program, not dismissed.
    pub async fn pending(&self) -> Vec<PendingExe> {
        let dismissed = self.dismissed();
        let records = self
            .games
            .lock()
            .list(&kynthos_catalog::ListFilter::default())
            .unwrap_or_default();
        records
            .into_iter()
            .filter(|r| {
                r.kind == kynthos_catalog::Kind::Game
                    && r.install.program.is_none()
                    && r.install.emulator.is_none()
            })
            .filter_map(|r| {
                let folder = r.install.folder.clone()?;
                let game_key = crate::views::game_key(&r);
                if dismissed.contains(&game_key) {
                    return None;
                }
                let ranked = kynthos_library::commands::rank_game_executables(Path::new(&folder));
                let candidates = match exe::choose(&r.title, &ranked) {
                    ExeChoice::Ambiguous(c) => c,
                    ExeChoice::Clear(c) => vec![c],
                    ExeChoice::NotFound => return None,
                };
                Some(PendingExe {
                    game_key,
                    title: r.title,
                    candidates,
                })
            })
            .collect()
    }

    /// Stops asking for a game's program (the game stays in Kynthos).
    pub async fn dismiss_pending(&self, game_key: &str) -> Result<()> {
        let mut dismissed = self.dismissed();
        dismissed.insert(game_key.to_string());
        self.save_dismissed(&dismissed)
    }

    fn dismissed_file(&self) -> Option<PathBuf> {
        self.games
            .folder()
            .map(|f| f.join("pending-dismissed.json"))
    }

    fn dismissed(&self) -> std::collections::HashSet<String> {
        self.dismissed_file()
            .and_then(|p| std::fs::read(p).ok())
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default()
    }

    fn save_dismissed(&self, keys: &std::collections::HashSet<String>) -> Result<()> {
        let Some(path) = self.dismissed_file() else {
            return Ok(());
        };
        let tmp = path.with_extension("json.new");
        std::fs::write(&tmp, serde_json::to_vec(keys)?)?;
        std::fs::rename(&tmp, &path)?;
        Ok(())
    }

    /// A newly installed game asks for its program again even if an earlier copy was dismissed.
    fn forget_dismissed(&self, game_key: &str) {
        let mut dismissed = self.dismissed();
        if dismissed.remove(game_key)
            && let Err(e) = self.save_dismissed(&dismissed)
        {
            warn!("could not update the dismissed list: {e}");
        }
    }

    pub(crate) async fn current_app(&self, client: &ApolloClient, uuid: &str) -> Result<Value> {
        client
            .apps()
            .await?
            .apps
            .into_iter()
            .find(|a| app_uuid(a).as_deref() == Some(uuid))
            .ok_or_else(|| ApolloError::NotFound(format!("Host app {uuid}")))
    }

    /// The game's link view, from the catalog (game_edits.rs).
    pub(crate) async fn link(&self, game_key: &str) -> Result<AppLink> {
        let rec = self.game_record(game_key)?;
        Ok(self.game_view(&rec))
    }

    /// Fit-side edit: applied on top of Apollo's current entry, so only the
    /// edited fields change (last edit wins, per field).
    pub async fn update_game(&self, game_key: &str, patch: GamePatch) -> Result<AppLink> {
        self.catalog_update_game(game_key, patch)
    }

    pub async fn set_cover(&self, game_key: &str, image_url: &str) -> Result<AppLink> {
        let client = self.client().await?;
        let link = self.link(game_key).await?;
        let path = self
            .upload_cover(&client, game_key, &link.title, Some(image_url))
            .await?
            .ok_or_else(|| ApolloError::Other("Cover upload failed".into()))?;
        // The host entry follows at the next sync (the record's host-cover art).
        self.catalog_set_cover(game_key, image_url, &path)
    }

    /// Saves the game's orientation and applies it to Apollo, so a plain tap in
    /// the stream client launches the right way round.
    pub async fn set_orientation(
        &self,
        game_key: &str,
        orientation: Orientation,
    ) -> Result<AppLink> {
        // The landscape display settings stay in the record; the sync writes the shape to the host.
        self.catalog_set_orientation(game_key, orientation)
    }

    /// One-off launch orientation (the stream client "Launch in ..."): changes Apollo's
    /// entry without changing the saved orientation.
    pub async fn apply_launch_orientation(
        &self,
        apollo_uuid: &str,
        orientation: Orientation,
    ) -> Result<()> {
        // The shape this stream will be in, for its history entry.
        self.launch_shapes
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(
                apollo_uuid.to_string(),
                (orientation, std::time::Instant::now()),
            );
        let rec = self
            .games
            .lock()
            .find_by_host_app(apollo_uuid)
            .map_err(|e| ApolloError::Other(e.to_string()))?
            .ok_or_else(|| {
                ApolloError::NotFound(format!("No game for host entry {apollo_uuid}"))
            })?;
        let client = self.client().await?;
        let shape = match orientation {
            Orientation::Landscape => kynthos_catalog::Orientation::Landscape,
            Orientation::Portrait => kynthos_catalog::Orientation::Portrait,
        };
        // Written now and held until the stream is over; the host sync then puts the usual entry back
        // (host_sync_service.rs, replacing the old restore timer).
        match self
            .games
            .sync
            .prepare_stream(&*client, &rec.id, shape, &self.games.sync_context())
            .await
        {
            Ok(()) => Ok(()),
            // Already streaming: it keeps its current shape (rewriting the entry would end the stream).
            Err(crate::host_sync_service::SyncError::Streaming(title)) => {
                info!("{title} is streaming already; its shape stays as it is");
                Ok(())
            }
            Err(e) => Err(ApolloError::Other(e.to_string())),
        }
    }

    /// The art URL for a game's `shape`: the saved choice, else SteamGridDB's
    /// top match, picked once and remembered apart from choices. `None` when
    /// there is neither (no key saved, nothing found, or SteamGridDB failed or
    /// was slow); the caller then falls back (Apollo's cover for portrait).
    pub async fn art_url(&self, game_key: &str, shape: covers::ArtShape) -> Result<Option<String>> {
        let link = self.link(game_key).await?;
        if let Some(url) = link.art_for(shape) {
            return Ok(Some(url.to_string()));
        }
        let miss = (game_key.to_string(), shape);
        if self.recent_art_miss(&miss) {
            return Ok(None);
        }
        let Ok(key) = credentials::steamgriddb_key() else {
            // No key: Steam's own pictures for a game whose Steam app id is known.
            let Some(url) = self.steam_art_for(game_key, &link.title, shape).await else {
                self.note_art_miss(miss);
                return Ok(None);
            };
            if let Err(e) = self.catalog_set_art_auto(game_key, shape.name(), &url) {
                warn!("Could not remember Steam art for {game_key}: {e}");
            }
            return Ok(Some(url));
        };
        let lookup = tokio::time::timeout(
            AUTO_ART_TIMEOUT,
            self.sgdb_art(key, game_key, &link.title, shape),
        )
        .await;
        let best = match lookup {
            Ok(Ok(found)) => found.into_iter().next(),
            Ok(Err(e)) => {
                warn!("No automatic {} art for {game_key}: {e}", shape.name());
                None
            }
            Err(_) => {
                warn!(
                    "SteamGridDB too slow for {} art of {game_key}",
                    shape.name()
                );
                None
            }
        };
        let Some(best) = best else {
            self.note_art_miss(miss);
            return Ok(None);
        };
        if let Err(e) = self.catalog_set_art_auto(game_key, shape.name(), &best.url) {
            warn!("Could not remember automatic art for {game_key}: {e}");
        }
        Ok(Some(best.url))
    }

    fn note_art_miss(&self, miss: (String, covers::ArtShape)) {
        self.art_misses
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(miss, std::time::Instant::now());
    }

    /// Forgets recent "no art found" answers, so a newly saved or removed key is used at once.
    pub(crate) fn forget_art_misses(&self) {
        self.art_misses
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clear();
    }

    /// Steam's own picture for a slot when no key is saved: needs the game's Steam app id
    /// and a picture that really answers. `None` otherwise (the slot stays empty).
    pub(crate) async fn steam_art_for(
        &self,
        game_key: &str,
        title: &str,
        shape: covers::ArtShape,
    ) -> Option<String> {
        let id = steam::resolve(game_key, &[title], None).await;
        let ArtSource::Steam(app_id) = steam_art::art_source(false, id) else {
            return None;
        };
        steam_art::verified_url(app_id, shape).await
    }

    /// The setup tiles' cover for a title found on this PC, when no key is saved.
    async fn steam_cover_for_title(&self, title: &str) -> Vec<CoverCandidate> {
        let key = format!("search:{}", title.trim().to_lowercase());
        let Some(url) = self
            .steam_art_for(&key, title, covers::ArtShape::Portrait)
            .await
        else {
            return Vec::new();
        };
        let big = url.ends_with("_2x.jpg");
        let thumb = if big {
            url.replace("_2x", "")
        } else {
            url.clone()
        };
        let (width, height) = if big { (1200, 1800) } else { (600, 900) };
        vec![CoverCandidate {
            url,
            thumb,
            width,
            height,
        }]
    }

    fn recent_art_miss(&self, miss: &(String, covers::ArtShape)) -> bool {
        let mut misses = self.art_misses.lock().unwrap_or_else(|e| e.into_inner());
        misses.retain(|_, at| at.elapsed() < AUTO_ART_RETRY);
        misses.contains_key(miss)
    }

    /// SteamGridDB art of one shape for the game's SteamGridDB entry, best-scored first.
    async fn sgdb_art(
        &self,
        key: String,
        game_key: &str,
        title: &str,
        shape: covers::ArtShape,
    ) -> Result<Vec<CoverCandidate>> {
        let sgdb = SteamGridDb::new(key);
        let Some(game) = self.sgdb_game_for(&sgdb, game_key, title).await? else {
            return Ok(Vec::new());
        };
        sgdb.art(game.id, shape).await
    }

    /// SteamGridDB art of one shape for the Posters picker.
    pub async fn art_candidates(
        &self,
        game_key: &str,
        shape: covers::ArtShape,
    ) -> Result<Vec<CoverCandidate>> {
        let link = self.link(game_key).await?;
        self.sgdb_art(
            credentials::steamgriddb_key()?,
            game_key,
            &link.title,
            shape,
        )
        .await
    }

    /// Remembers the chosen art for a game's shape.
    pub async fn set_art(&self, game_key: &str, shape: covers::ArtShape, url: &str) -> Result<()> {
        // A new picture starts uncropped.
        self.catalog_set_art(game_key, shape.name(), url, None)
    }

    /// The shape a stream of `uuid` starting now is in: a recent one-off
    /// launch, else the game's saved shape, else landscape.
    async fn shape_for(&self, uuid: &str) -> Orientation {
        if let Some((shape, at)) = self
            .launch_shapes
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(uuid)
            .copied()
            && at.elapsed() < LAUNCH_SHAPE_WINDOW
        {
            return shape;
        }
        match self.games.lock().find_by_host_app(uuid) {
            Ok(Some(r)) if r.streaming.orientation == kynthos_catalog::Orientation::Portrait => {
                Orientation::Portrait
            }
            _ => Orientation::Landscape,
        }
    }

    /// One history poll: what runs, who is connected. Returns the
    /// `session::changed` payload when the app or the clients changed.
    async fn poll_history(&self) -> Result<Option<Value>> {
        let client = self.client().await?;
        let apps = client.apps().await?;
        self.games.set_host_apps(&apps.apps);
        let client_list = client.clients().await?;
        let connected = crate::client::connected_names(&client_list);
        self.grant_new_clients(&client, &client_list).await;
        let name = apps
            .apps
            .iter()
            .find(|a| app_uuid(a).as_deref() == Some(apps.current_app.as_str()))
            .and_then(|a| a.get("name").and_then(Value::as_str))
            .unwrap_or_default()
            .to_string();
        let orientation = if apps.current_app.is_empty() {
            Orientation::Landscape
        } else {
            self.shape_for(&apps.current_app).await
        };
        let now = chrono::Utc::now();
        let mut history = self.history.lock().await;
        let events = history.observe_events(&crate::history::Observation {
            now,
            app_uuid: &apps.current_app,
            app_name: &name,
            connected: &connected,
            orientation,
        });
        // Plays go to the catalog; a stream that ended may free a one-off shape, so the host sync looks.
        let saw_unknown = self.games.plays.apply(&mut self.games.lock(), &events);
        self.games.plays.still_running(history.open_session());
        if saw_unknown
            || events
                .iter()
                .any(|e| matches!(e, crate::history::SessionEvent::Ended(_)))
        {
            self.games.sync_soon();
        }
        let (paused, guard) = self
            .guard_reading(&client, !apps.current_app.is_empty(), !connected.is_empty())
            .await;
        let mut live = self.live.lock().unwrap_or_else(|e| e.into_inner());
        let next = crate::live::Live::next(
            live.as_ref(),
            now,
            &apps.current_app,
            &name,
            orientation,
            &connected,
        )
        .with_guard(paused, guard);
        let event = next
            .changed_from(live.as_ref())
            .then(|| next.event(&history));
        *live = Some(next);
        Ok(event)
    }

    /// The host's pause flag and the stream guard's inputs for this poll. Both are `None`
    /// when nothing runs or the host will not say (never an error: the guard fails open).
    async fn guard_reading(
        &self,
        client: &ApolloClient,
        app_running: bool,
        clients: bool,
    ) -> (Option<bool>, Option<crate::screen_guard::Inputs>) {
        use crate::screen_guard::{
            GuardState, PnpProbe, VirtualDisplayProbe, attached_now, is_desktop,
        };
        let reset = |s: &Self| {
            *s.guard.lock().unwrap_or_else(|e| e.into_inner()) = GuardState::default();
        };
        if !app_running {
            reset(self);
            return (None, None);
        }
        let Some(status) = self.session_status(client).await else {
            reset(self);
            return (None, None);
        };
        if is_desktop(&status.app_name) {
            reset(self);
            return (Some(status.paused), None);
        }
        let now = chrono::Utc::now();
        let state = self.guard.lock().unwrap_or_else(|e| e.into_inner()).clone();
        // Cheap native check on every poll, so a game that ever used the virtual display
        // is known, whether or not it is paused yet.
        let attached = tokio::task::spawn_blocking(attached_now)
            .await
            .ok()
            .flatten();
        let probed = if state.wants_probe(now, &status, clients) {
            // A probe that failed or panicked is `Some(None)`: ran, answer unknown.
            Some(
                tokio::task::spawn_blocking(|| PnpProbe.probe())
                    .await
                    .ok()
                    .flatten(),
            )
        } else {
            None
        };
        let next = state.after_poll(now, &status, clients, attached, probed);
        let inputs = next.inputs(status.paused, status.app_running, clients);
        *self.guard.lock().unwrap_or_else(|e| e.into_inner()) = next;
        (Some(status.paused), Some(inputs))
    }

    /// `/api/session/status`, or `None` when unknown. A refused token (401/403, e.g. made
    /// before the route was in its scope list) pauses the asking for a while.
    async fn session_status(&self, client: &ApolloClient) -> Option<crate::client::SessionStatus> {
        let blocked = self
            .status_refused_until
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .is_some_and(|until| std::time::Instant::now() < until);
        if blocked {
            return None;
        }
        match client.session_status().await {
            Ok(status) => Some(status),
            Err(e) => {
                if crate::client::is_scope_refusal(&e) {
                    *self
                        .status_refused_until
                        .lock()
                        .unwrap_or_else(|e| e.into_inner()) =
                        Some(std::time::Instant::now() + STATUS_REFUSED_BACKOFF);
                }
                tracing::debug!("Host session status unavailable: {e}");
                None
            }
        }
    }

    /// Applies the reference mask to clients that still have the restricted
    /// one (see perms.rs). Failures are logged; the next poll tries again.
    async fn grant_new_clients(&self, client: &ApolloClient, list: &Value) {
        let may_add = self.grant.lock().await.auto_grant_permissions;
        for grant in crate::perms::grants_for(list) {
            if !grant.lowers && !may_add {
                continue;
            }
            match client.update_client(&grant.update).await {
                Ok(()) if grant.lowers => {
                    info!("{} may only play now, also on the host", grant.name);
                }
                Ok(()) => {
                    info!(
                        "Gave the new client {} permission to launch apps",
                        grant.name
                    );
                    let mut settings = self.grant.lock().await;
                    settings.record(&grant.name, crate::ist::minute_string(chrono::Utc::now()));
                    if let Err(e) = settings.save() {
                        warn!("Could not save the permission tally: {e}");
                    }
                }
                Err(e) => warn!(
                    "Could not change the host permissions of {}: {e}",
                    grant.name
                ),
            }
        }
    }

    pub async fn auto_grant_status(&self) -> crate::perms::AutoGrantSettings {
        self.grant.lock().await.clone()
    }

    pub async fn set_auto_grant(&self, enabled: bool) -> Result<crate::perms::AutoGrantSettings> {
        let mut settings = self.grant.lock().await;
        settings.auto_grant_permissions = enabled;
        settings.save()?;
        Ok(settings.clone())
    }

    /// Records streams for as long as Kynthos runs, and tells devices when
    /// the running app or the connected clients change; spawn it once at startup.
    pub async fn run_history(self: Arc<Self>, app: tauri::AppHandle) {
        use tauri::Emitter;
        loop {
            if credentials::status().0 {
                match self.poll_history().await {
                    Ok(Some(event)) => {
                        if let Err(e) = app.emit(crate::live::SESSION_CHANGED, event) {
                            warn!("Could not send {}: {e}", crate::live::SESSION_CHANGED);
                        }
                    }
                    Ok(None) => {}
                    Err(e) => tracing::debug!("Stream history poll failed: {e}"),
                }
            }
            tokio::time::sleep(HISTORY_POLL).await;
        }
    }

    /// Newest streams first.
    pub async fn history(&self, limit: usize) -> Vec<crate::history::Session> {
        crate::stream_plays::history_from_catalog(&self.games.lock(), limit).recent(limit)
    }

    /// Plays, playtime and last played per app (streams and plays on this PC), from the catalog.
    pub async fn stats(&self) -> Vec<crate::history::AppStats> {
        // Asked before the catalog is locked: the source has a lock of its own.
        let recorded = self.recorded.get().map(|source| source());
        let store = self.games.lock();
        let mut stats = crate::stream_plays::history_from_catalog(&store, usize::MAX).stats();
        if let Some(recorded) = recorded {
            crate::stream_plays::apply_recorded(&mut stats, &store, &recorded);
        }
        stats
    }

    /// Where hours come from once the PC's playtime recorder runs (kynthos-remote).
    pub fn set_recorded_source(&self, source: RecordedSource) {
        let _ = self.recorded.set(source);
    }

    /// The game running on the PC right now, whether or not a device is
    /// connected to it; `None` when nothing runs.
    pub async fn current_session(&self) -> Option<CurrentSession> {
        let live = self
            .live
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()?;
        let history = self.history.lock().await;
        live.session(&history, chrono::Utc::now())
    }

    /// A game's options as the phone's game sheet shows them.
    pub async fn game_options(&self, game_key: &str) -> Result<GameOptions> {
        let mut options = self.catalog_game_options(game_key)?;
        // Answer with the key the caller used, as before.
        options.game_key = game_key.to_string();
        Ok(options)
    }

    /// Backs up the game's saves right now, ignoring the 3 hour wait, and answers with the options.
    pub async fn backup_saves_now(&self, game_key: &str) -> Result<GameOptions> {
        self.catalog_backup_saves_now(game_key)?;
        self.game_options(game_key).await
    }

    /// Changes the resolution boost (Apollo's per-app resolution multiplier)
    /// and/or "quit the game when the stream disconnects".
    pub async fn set_game_options(
        &self,
        game_key: &str,
        resolution_boost: Option<u64>,
        quit_on_disconnect: Option<bool>,
    ) -> Result<GameOptions> {
        self.catalog_set_game_options(game_key, resolution_boost, quit_on_disconnect)?;
        self.game_options(game_key).await
    }

    pub async fn app_options(&self, uuid: &str) -> Result<AppOptions> {
        let client = self.client().await?;
        let app = self.current_app(&client, uuid).await?;
        Ok(options_from_app(&app))
    }

    pub async fn set_app_options(
        &self,
        uuid: &str,
        resolution_boost: Option<u64>,
        quit_on_disconnect: Option<bool>,
    ) -> Result<AppOptions> {
        // Kept in the catalog record; written to the host by a sync now, so the answer shows the new values.
        self.catalog_set_app_options(uuid, resolution_boost, quit_on_disconnect)?;
        if let Err(e) = self.sync_host_once().await {
            warn!("host app options saved; the host follows at the next sync: {e}");
        }
        self.app_options(uuid).await
    }

    /// The Save backup destination in an Apollo app's prep-cmd, if any.
    fn save_backup_dest(app: &Value) -> Option<String> {
        app.get("prep-cmd")?.as_array()?.iter().find_map(|c| {
            let cmd = c.get("do")?.as_str()?;
            if !crate::profile::names_script(cmd, "kynthos-save-backup.ps1") {
                return None;
            }
            let rest = cmd.split("-Dest \"").nth(1)?;
            Some(rest.split('"').next()?.to_string())
        })
    }

    /// The library title of a linked game.
    pub async fn link_title(&self, game_key: &str) -> Result<String> {
        Ok(self.link(game_key).await?.title)
    }

    /// The folder a linked game runs from (see `link_dir`), when it has one.
    pub async fn game_dir(&self, game_key: &str) -> Result<Option<PathBuf>> {
        let dir = link_dir(&self.link(game_key).await?);
        Ok((!dir.is_empty()).then(|| PathBuf::from(dir)))
    }

    /// What uninstalling `game_key` would delete (sizes are added by the caller).
    /// `extra_roots` are further games folders, such as Kynthos's install folder.
    pub async fn uninstall_plan(
        &self,
        game_key: &str,
        extra_roots: &[PathBuf],
    ) -> Result<crate::uninstall::UninstallPlan> {
        let link = self.link(game_key).await?;
        let client = self.client().await?;
        let app = self.current_app(&client, &link.apollo_uuid).await.ok();
        let dir = link_dir(&link);
        let games_root = kynthos_config::games_root::games_root();
        let mut roots: Vec<PathBuf> = vec![games_root.clone()];
        roots.extend(extra_roots.iter().cloned());
        roots.retain(|r| crate::uninstall::usable_root(r));
        let (folder, refused) = if dir.is_empty() {
            (
                None,
                Some("The host has no folder for this app.".to_string()),
            )
        } else {
            match crate::uninstall::game_folder(Path::new(&dir), &roots) {
                Ok(f)
                    if f.is_dir()
                        && !crate::uninstall::in_game_roots(
                            &f,
                            std::slice::from_ref(&games_root),
                        )
                        && !crate::uninstall::has_repack_uninstaller(&f) =>
                {
                    (
                        None,
                        Some(format!(
                            "{} has no uninstaller of its own, so it may not be a game; remove it by hand.",
                            f.display()
                        )),
                    )
                }
                Ok(f) if f.is_dir() => (Some(f.display().to_string()), None),
                Ok(f) => (None, Some(format!("{} is already gone.", f.display()))),
                Err(why) => (None, Some(why)),
            }
        };
        let drive = folder
            .as_deref()
            .and_then(|f| f.get(..2))
            .unwrap_or_default()
            .to_string();
        Ok(crate::uninstall::UninstallPlan {
            game_key: game_key.to_string(),
            title: link.title.clone(),
            folder,
            size_bytes: 0,
            drive,
            free_after_bytes: 0,
            refused,
            save_backup_folder: app.as_ref().and_then(Self::save_backup_dest),
        })
    }

    /// Uninstalls a game: deletes its folder (only the one `confirm_folder`
    /// names, which must match the plan), removes it from Apollo and S-Games,
    /// and deletes its save backups only when asked.
    pub async fn uninstall(
        &self,
        game_key: &str,
        confirm_folder: &str,
        delete_saves: bool,
        extra_roots: &[PathBuf],
    ) -> Result<crate::uninstall::UninstallPlan> {
        let plan = self.uninstall_plan(game_key, extra_roots).await?;
        if let Some(why) = &plan.refused {
            return Err(ApolloError::Other(why.clone()));
        }
        let folder = plan.folder.clone().unwrap_or_default();
        if !folder.eq_ignore_ascii_case(confirm_folder) {
            return Err(ApolloError::Other(
                "The folder changed since you confirmed; check again.".into(),
            ));
        }
        let link = self.link(game_key).await?;
        let client = self.client().await?;
        if client.apps().await?.current_app == link.apollo_uuid {
            return Err(ApolloError::Other(format!(
                "{} is running. End the session first.",
                link.title
            )));
        }

        let target = PathBuf::from(&folder);
        tokio::task::spawn_blocking(move || crate::uninstall::remove_game_folder(&target))
            .await
            .map_err(|e| ApolloError::Other(e.to_string()))?
            .map_err(ApolloError::Other)?;
        info!("Uninstalled {}: deleted {folder}", link.title);

        extras::remove_shortcut(&link.title);
        if delete_saves && let Some(saves) = &plan.save_backup_folder {
            // Only this game's backup files: the folder may hold other games' too.
            let gone = extras::delete_backups(Path::new(saves), &link.title);
            info!("Deleted {gone} save backups of {} from {saves}", link.title);
        }
        // Out of the catalog (its history stays in the removed record); the host sync deletes its entry.
        let rec = self.game_record(game_key)?;
        self.games
            .lock()
            .remove(&rec.id, chrono::Utc::now())
            .map_err(|e| ApolloError::Other(e.to_string()))?;
        self.games.changed();
        Ok(plan)
    }

    /// Ends the running app's session on the PC.
    pub async fn end_session(&self) -> Result<()> {
        self.client().await?.close_app().await?;
        // The host poll runs every 10 s; do not report the closed game until then.
        self.forget_live();
        Ok(())
    }

    /// Drops the cached poll so `/session` answers nothing until the next poll.
    fn forget_live(&self) {
        *self.live.lock().unwrap_or_else(|e| e.into_inner()) = None;
    }

    /// Deletes a Fit-created app from Apollo. Apps imported from Apollo are
    /// never deleted from Fit (use `unlink`): Fit did not create them and
    /// cannot recreate them.
    pub async fn remove_game(&self, game_key: &str) -> Result<()> {
        // The next host sync deletes the host entry.
        let removed = self.catalog_remove(game_key)?;
        extras::remove_shortcut(&removed.title);
        Ok(())
    }

    /// Drops the art kept aside for a game that is gone for good (its host app was deleted).
    /// Nothing to forget any more: a hidden game is a catalog record with `hidden` set.
    pub async fn forget_shelved(&self, _game_key: &str) -> Result<()> {
        Ok(())
    }

    /// Forgets the link only; the Apollo app is left untouched. The link is kept aside, so its
    /// art choices come back when the game is linked again (a hidden game is shown again).
    /// Hides a game from Kynthos (its host entry and history stay).
    pub async fn unlink(&self, game_key: &str) -> Result<()> {
        self.catalog_hide(game_key)
    }

    /// The old two-way pull is gone (one-way sync, docs/architecture/game-catalog.md): host-side edits are no longer
    /// adopted. Kept for the PC app's "Sync now" until its redesign: it asks for a one-way sync and reports nothing.
    pub async fn pull(&self) -> Result<SyncReport> {
        self.games.sync_soon();
        Ok(SyncReport::default())
    }

    /// What Kynthos knows about a game, for matching host apps: its catalog record, else the library's download.
    async fn game_identity(&self, game_key: &str) -> crate::host_match::GameIdentity {
        if let Ok(rec) = self.game_record(game_key) {
            let folder = rec.install.folder.clone();
            let exe = rec.install.program.clone().or_else(|| {
                folder.as_deref().and_then(|f| {
                    kynthos_library::commands::rank_game_executables(Path::new(f))
                        .first()
                        .map(|(p, _)| p.display().to_string())
                })
            });
            return crate::host_match::GameIdentity {
                title: rec.title,
                exe,
                folder,
            };
        }
        let installed = kynthos_library::commands::get_downloaded_game(game_key.to_string())
            .await
            .ok()
            .flatten();
        let Some(game) = installed else {
            return crate::host_match::GameIdentity::default();
        };
        let folder = Some(game.installation_info.output_folder.clone()).filter(|f| !f.is_empty());
        let exe = Some(game.executable_info.executable_path.clone())
            .filter(|e| !e.is_empty())
            .or_else(|| {
                folder.as_deref().and_then(|f| {
                    kynthos_library::commands::rank_game_executables(Path::new(f))
                        .first()
                        .map(|(p, _)| p.display().to_string())
                })
            });
        crate::host_match::GameIdentity {
            title: game.title,
            exe,
            folder,
        }
    }

    /// Host entries that look like this game (same program, folder or name), best first, so the game page
    /// can link one instead of creating a duplicate.
    pub async fn host_app_matches(
        &self,
        game_key: &str,
    ) -> Result<Vec<crate::host_match::HostAppMatch>> {
        let game = self.game_identity(game_key).await;
        let apps = self.client().await?.apps().await?.apps;
        let taken = self.taken_host_ids();
        Ok(crate::host_match::rank_matches(&game, &apps, &taken))
    }

    /// Every app the host lists, as the host sent them. Used to tell which games found on this PC
    /// the host already runs (`host_match::rank_matches`).
    pub async fn host_apps_raw(&self) -> Result<Vec<Value>> {
        Ok(self.client().await?.apps().await?.apps)
    }

    /// The host's whole configuration (`GET /api/config`).
    pub async fn host_config(&self) -> Result<Value> {
        self.client().await?.config().await
    }

    /// Changes only the given host config keys (`PATCH /api/config`).
    pub async fn patch_host_config(&self, changes: &Value) -> Result<()> {
        self.client().await?.patch_config(changes).await
    }

    /// When any game's saves were last backed up (local time, `YYYY-MM-DDTHH:MM:SS`), or None.
    pub fn latest_saves_backup(&self) -> Option<String> {
        let root = &self.games.saves_root;
        std::fs::read_dir(root)
            .ok()?
            .filter_map(|entry| entry.ok())
            .filter(|entry| entry.path().is_dir())
            .filter_map(|entry| {
                kynthos_launch::saves::latest_backup(root, &entry.file_name().to_string_lossy())
            })
            .max()
            .map(|at| at.format("%Y-%m-%dT%H:%M:%S").to_string())
    }

    /// Links an existing host app to a library game. Creates nothing on the host.
    pub async fn link_existing_app(&self, game_key: &str, app_id: &str) -> Result<AppLink> {
        // Shows a hidden game again, or links a game to an existing host entry; a separate import of the same
        // entry is joined into it (game_edits.rs).
        let link = self.catalog_link_to_host(game_key, app_id)?;
        // Best effort, as when adding: a shortcut failure never undoes the link.
        if let Err(e) = Self::shortcut_for(&link) {
            warn!("S-Games shortcut for {} skipped: {e}", link.title);
        }
        Ok(link)
    }

    /// Host entries Kynthos did not make are imported by the one-way sync. Runs one now and answers with the games
    /// it imported.
    pub async fn import_unlinked(&self) -> Result<Vec<AppLink>> {
        let outcome = self.sync_host_once().await?;
        let records = self
            .games
            .lock()
            .list(&kynthos_catalog::ListFilter::default())
            .map_err(|e| ApolloError::Other(e.to_string()))?;
        Ok(records
            .iter()
            .filter(|r| outcome.imported.contains(&r.title) && crate::views::listed(r))
            .map(|r| self.game_view(r))
            .collect())
    }

    /// All links with display data. Covers are copied from Apollo (Apollo wins).
    pub async fn linked_games(&self) -> Result<Vec<LinkedGame>> {
        // The library from the catalog: every listed game, as the old link view (views.rs).
        let hosts = self.games.host_apps();
        let records = self
            .games
            .lock()
            .list(&kynthos_catalog::ListFilter::default())
            .map_err(|e| ApolloError::Other(e.to_string()))?;
        let listed_records: Vec<&kynthos_catalog::GameRecord> =
            records.iter().filter(|r| crate::views::listed(r)).collect();
        let dir = cover_cache_dir();
        std::fs::create_dir_all(&dir)?;
        let mut out = Vec::with_capacity(listed_records.len());
        let mut observations = Vec::with_capacity(listed_records.len());
        for r in listed_records {
            let link = crate::views::link_view(r, crate::views::host_app_of(r, &hosts));
            let src = PathBuf::from(profile::unquote(&link.last_synced.image_path));
            let cover_file = if src.is_file() {
                let dst = dir.join(format!("{}.png", link.apollo_uuid));
                let stale = std::fs::metadata(&dst)
                    .and_then(|d| Ok((d.modified()?, std::fs::metadata(&src)?.modified()?)))
                    .map(|(d, s)| d < s)
                    .unwrap_or(true);
                if stale && let Err(e) = std::fs::copy(&src, &dst) {
                    warn!("Could not cache cover {src:?}: {e}");
                }
                dst.is_file().then(|| dst.display().to_string())
            } else {
                None
            };
            let exe_exists = crate::missing::record_files_exist(r);
            let store = crate::missing::store_of(r);
            let can_reinstall = crate::missing::reinstall_link(r).is_some();
            let was_kept = r.install.missing_kept;
            observations.push((r.id.clone(), link.game_key.clone(), exe_exists, was_kept));
            out.push(LinkedGame {
                link,
                cover_file,
                exe_exists,
                kept: was_kept && !exe_exists,
                can_reinstall,
                store,
            });
        }
        self.apply_missing_observations(&observations);
        Ok(out)
    }

    /// Counts `(with_art, total)` among visible library games in the catalog.
    pub fn art_counts(&self) -> Result<(usize, usize)> {
        self.games
            .lock()
            .count_library_art()
            .map_err(|e| ApolloError::Other(e.to_string()))
    }

    /// Every game in the catalog that is a game and listed, as (game key, title). The key is what the game page route uses.
    pub async fn search_titles(&self) -> Result<Vec<(String, String)>> {
        let records = self
            .games
            .lock()
            .list(&kynthos_catalog::ListFilter {
                kind: Some(kynthos_catalog::Kind::Game),
                include_hidden: false,
            })
            .map_err(|e| ApolloError::Other(e.to_string()))?;
        Ok(records
            .into_iter()
            .filter(|r| r.kind == kynthos_catalog::Kind::Game && crate::views::listed(r))
            .map(|r| (crate::views::game_key(&r), r.title))
            .collect())
    }

    /// Adds found games to the catalog, skipping games that already exist by normalized title or install folder.
    pub async fn add_found_games(
        &self,
        records: Vec<kynthos_catalog::GameRecord>,
    ) -> Result<usize> {
        let mut store = self.games.lock();
        let existing = store
            .list(&kynthos_catalog::ListFilter {
                kind: None,
                include_hidden: true,
            })
            .map_err(|e| ApolloError::Other(e.to_string()))?;
        let mut existing_folders: Vec<String> = existing
            .into_iter()
            .filter_map(|r| r.install.folder)
            .collect();
        let now = chrono::Utc::now();
        let mut added = 0;
        for record in records {
            let by_name = store
                .find_by_name(&record.title)
                .map_err(|e| ApolloError::Other(e.to_string()))?;
            if !by_name.is_empty() {
                continue;
            }
            if let Some(folder) = &record.install.folder {
                let folder_trimmed = folder.trim();
                if !folder_trimmed.is_empty() {
                    let matches_folder = existing_folders.iter().any(|f| {
                        f.eq_ignore_ascii_case(folder_trimmed)
                            || f.replace('/', "\\")
                                .trim_end_matches('\\')
                                .eq_ignore_ascii_case(
                                    folder_trimmed.replace('/', "\\").trim_end_matches('\\'),
                                )
                    });
                    if matches_folder {
                        continue;
                    }
                }
            }
            store
                .insert(&record, now)
                .map_err(|e| ApolloError::Other(e.to_string()))?;
            if let Some(folder) = &record.install.folder {
                let folder_trimmed = folder.trim();
                if !folder_trimmed.is_empty() {
                    existing_folders.push(folder_trimmed.to_string());
                }
            }
            added += 1;
        }
        drop(store);
        if added > 0 {
            self.games.changed();
        }
        Ok(added)
    }

    /// Text of a stream client `.art` launch file for the game.
    pub async fn art_file(&self, game_key: &str) -> Result<String> {
        let client = self.client().await?;
        let link = self.link(game_key).await?;
        let apps = client.apps().await?;
        Ok(crate::art::art_file(
            &apps.host_uuid,
            &apps.host_name,
            &link.apollo_uuid,
            &link.title,
        ))
    }

    pub async fn clients(&self) -> Result<Value> {
        self.client().await?.clients().await
    }

    pub async fn unpair(&self, client_uuid: &str) -> Result<()> {
        self.client().await?.unpair(client_uuid).await
    }

    /// Ends the stream of the host clients called exactly `name` and removes them, without touching
    /// anybody else's stream; returns how many.
    pub async fn end_client(&self, name: &str) -> Result<usize> {
        let ended = self.client().await?.end_client(name).await?;
        if ended > 0 {
            self.forget_live();
        }
        Ok(ended)
    }

    /// Renames every host client called exactly `old_name` to `new_name`; returns how many.
    pub async fn rename_clients(&self, old_name: &str, new_name: &str) -> Result<usize> {
        let client = self.client().await?;
        let updates = rename_updates(&client.clients().await?, old_name, new_name);
        for update in &updates {
            client.update_client(update).await?;
        }
        Ok(updates.len())
    }

    /// Every app in Apollo (Desktop, Steam Big Picture, games), in Apollo's
    /// order, with whether Kynthos links it and its image on disk, if any.
    pub async fn apollo_apps(&self) -> Result<Vec<ApolloApp>> {
        let apps = self.client().await?.apps().await?;
        let linked = self.listed_host_ids();
        Ok(apps
            .apps
            .iter()
            .filter_map(|a| {
                let uuid = a.get("uuid")?.as_str()?.to_string();
                let name = a.get("name")?.as_str()?.to_string();
                let image = a
                    .get("image-path")
                    .and_then(Value::as_str)
                    .and_then(app_image_file);
                Some(ApolloApp {
                    linked: linked.contains(&uuid),
                    is_desktop: crate::screen_guard::is_desktop(&name),
                    display_name: self
                        .games
                        .lock()
                        .find_by_host_app(&uuid)
                        .ok()
                        .flatten()
                        .and_then(|r| r.streaming.display_name),
                    uuid,
                    name,
                    image,
                })
            })
            .collect())
    }

    /// Sets the picture Apollo shows for any app (Desktop included). Only
    /// images already in Apollo's covers folder are accepted.
    pub async fn set_app_image(&self, uuid: &str, file: &Path) -> Result<()> {
        let covers = crate::host::current().covers_dir();
        let file = file
            .canonicalize()
            .map_err(|e| ApolloError::Other(format!("{}: {e}", file.display())))?;
        let inside = covers
            .canonicalize()
            .is_ok_and(|dir| file.starts_with(&dir));
        let name = file.display().to_string();
        if !inside || app_image_file(&name).is_none() {
            return Err(ApolloError::Other(
                "Pick a .png or .jpg in the streaming host's covers folder".into(),
            ));
        }
        // canonicalize() adds the \\?\ prefix; Apollo wants a plain path.
        let plain = name.trim_start_matches(r"\\?\").to_string();
        let client = self.client().await?;
        let mut app = self.current_app(&client, uuid).await?;
        if let Some(obj) = app.as_object_mut() {
            obj.insert("image-path".into(), json!(plain));
        }
        client.save_app(&app).await
    }
}

/// The folder a linked game runs from: its working directory, else the
/// folder of its program. Empty when the host has neither.
pub fn link_dir(link: &AppLink) -> String {
    let wd = profile::unquote(&link.last_synced.working_dir);
    if !wd.is_empty() {
        return wd.to_string();
    }
    profile::unquote(&link.last_synced.cmd)
        .rsplit_once(['\\', '/'])
        .map(|(d, _)| d.to_string())
        .unwrap_or_default()
}

/// The host updates that rename every client called exactly `old_name`. Each keeps its own
/// permissions and per-client settings (the update sends them back unchanged).
pub(crate) fn rename_updates(list: &Value, old_name: &str, new_name: &str) -> Vec<Value> {
    let clients = list.get("named_certs").and_then(Value::as_array);
    clients
        .into_iter()
        .flatten()
        .filter(|c| c.get("name").and_then(Value::as_str) == Some(old_name))
        .filter_map(|c| {
            let uuid = c.get("uuid").and_then(Value::as_str)?;
            let mut update = json!({ "uuid": uuid, "name": new_name });
            for key in std::iter::once("perm").chain(crate::perms::COPIED_KEYS) {
                if let Some(v) = c.get(key) {
                    update[key] = v.clone();
                }
            }
            Some(update)
        })
        .collect()
}

/// One Apollo app for the phone's Library.
#[derive(Debug, Clone, Serialize, Type)]
pub struct ApolloApp {
    pub uuid: String,
    pub name: String,
    /// Kynthos manages it as a library game.
    pub linked: bool,
    /// One of the desktop entries.
    pub is_desktop: bool,
    /// The name shown in Kynthos instead of `name`, when one is set.
    pub display_name: Option<String>,
    /// The image Apollo shows for it, resolved to a file that exists.
    #[serde(skip)]
    #[specta(skip)]
    pub image: Option<PathBuf>,
}

/// Apollo's `image-path`: absolute, or relative to Apollo's assets folder
/// (`desktop.png` and the other built-in pictures). Only image files count.
pub(crate) fn app_image_file(raw: &str) -> Option<PathBuf> {
    let raw = profile::unquote(raw);
    let lower = raw.to_ascii_lowercase();
    if raw.is_empty()
        || !(lower.ends_with(".png") || lower.ends_with(".jpg") || lower.ends_with(".jpeg"))
    {
        return None;
    }
    let p = PathBuf::from(raw);
    let candidates = app_image_candidates(&crate::host::current(), &p);
    candidates.into_iter().find(|c| c.is_file())
}

pub fn app_image_candidates(host: &crate::host::HostInfo, p: &Path) -> Vec<PathBuf> {
    if p.is_absolute() {
        vec![p.to_path_buf()]
    } else {
        vec![host.assets_dir().join(p), host.config_dir.join(p)]
    }
}

/// `app` set up for `orientation`, including Kynthos's display-mode step
/// (Windows scaling and taskbar), whose script is written first.
pub(crate) fn oriented(
    app: &Value,
    orientation: Orientation,
    landscape: &LandscapeSettings,
) -> Result<Value> {
    let script = extras::install_display_script()?;
    Ok(profile::with_orientation(
        app,
        orientation,
        landscape,
        Some(&script),
    ))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn current(paused: Option<bool>, screen_lost: Option<bool>) -> CurrentSession {
        CurrentSession {
            app_uuid: "u".into(),
            app_name: "Palworld".into(),
            device: "TV".into(),
            orientation: Orientation::Landscape,
            started_at: "2026-10-24T20:00:00+00:00".into(),
            seconds: 5,
            connected: false,
            paused,
            screen_lost,
        }
    }

    #[test]
    fn forgetting_the_live_state_makes_session_answer_nothing_at_once() {
        let service = ApolloService::new();
        let live = crate::live::Live::next(
            None,
            chrono::Utc::now(),
            "u",
            "Palworld",
            Orientation::Landscape,
            &[],
        );
        *service.live.lock().unwrap() = Some(live);
        service.forget_live();
        assert!(service.live.lock().unwrap().is_none());
    }

    #[test]
    fn the_guard_fields_are_absent_when_unknown_and_snake_case_when_known() {
        let unknown = serde_json::to_value(current(None, None)).unwrap();
        assert!(unknown.get("paused").is_none());
        assert!(unknown.get("screen_lost").is_none());
        let known = serde_json::to_value(current(Some(true), Some(false))).unwrap();
        assert_eq!(known["paused"], json!(true));
        assert_eq!(known["screen_lost"], json!(false));
    }

    #[test]
    fn a_rename_updates_only_the_clients_with_exactly_that_name_and_keeps_their_settings() {
        let list = json!({ "named_certs": [
            { "uuid": "u1", "name": "SCG06", "perm": 118693632, "display_mode": "1920x1080x60",
              "always_use_virtual_display": true },
            { "uuid": "u2", "name": "SCG06 2", "perm": 1 },
            { "uuid": "u3", "name": "S24", "perm": 2 },
        ]});
        let updates = rename_updates(&list, "SCG06", "Living room TV");
        assert_eq!(
            updates,
            vec![
                json!({ "uuid": "u1", "name": "Living room TV", "perm": 118693632,
                "display_mode": "1920x1080x60", "always_use_virtual_display": true })
            ]
        );
        assert!(rename_updates(&list, "Nobody", "X").is_empty());
        assert!(rename_updates(&json!({}), "SCG06", "X").is_empty());
    }

    #[test]
    fn test_app_image_candidates() {
        let host = crate::host::HostInfo::apollo_default();
        let c = app_image_candidates(&host, Path::new("test.png"));
        assert_eq!(
            c,
            vec![
                PathBuf::from(r"C:\Program Files\Apollo\assets\test.png"),
                PathBuf::from(r"C:\Program Files\Apollo\config\test.png")
            ]
        );
    }

    #[test]
    fn test_options_from_app() {
        let full = json!({
            "scale-factor": 150,
            "terminate-on-pause": true
        });
        assert_eq!(
            options_from_app(&full),
            AppOptions {
                resolution_boost: 150,
                quit_on_disconnect: true
            }
        );

        let missing = json!({});
        assert_eq!(
            options_from_app(&missing),
            AppOptions {
                resolution_boost: 100,
                quit_on_disconnect: false
            }
        );

        let bad_type = json!({
            "scale-factor": "150",
        });
        assert_eq!(options_from_app(&bad_type).resolution_boost, 100);
    }

    #[tokio::test]
    async fn add_found_games_inserts_new_games_and_skips_duplicate_title() {
        let service = ApolloService::with_games(crate::games::Games::in_memory());
        let now = chrono::Utc::now();
        let mut game1 = kynthos_catalog::GameRecord::draft(
            "Hades",
            kynthos_catalog::Kind::Game,
            kynthos_catalog::Source::Manual,
            now,
        );
        game1.install.folder = Some("C:\\Games\\Hades".into());
        let added = service.add_found_games(vec![game1]).await.unwrap();
        assert_eq!(added, 1);

        let mut game2 = kynthos_catalog::GameRecord::draft(
            "  hades  ",
            kynthos_catalog::Kind::Game,
            kynthos_catalog::Source::Manual,
            now,
        );
        game2.install.folder = Some("C:\\Games\\Hades2".into());
        let added2 = service.add_found_games(vec![game2]).await.unwrap();
        assert_eq!(added2, 0);

        let titles = service
            .games
            .lock()
            .list(&kynthos_catalog::ListFilter {
                kind: None,
                include_hidden: true,
            })
            .unwrap();
        assert_eq!(titles.len(), 1);
        assert_eq!(titles[0].title, "Hades");
    }

    #[tokio::test]
    async fn add_found_games_skips_duplicate_install_folder() {
        let service = ApolloService::with_games(crate::games::Games::in_memory());
        let now = chrono::Utc::now();
        let mut game1 = kynthos_catalog::GameRecord::draft(
            "Game One",
            kynthos_catalog::Kind::Game,
            kynthos_catalog::Source::Manual,
            now,
        );
        game1.install.folder = Some("C:\\Games\\SharedFolder".into());
        let added = service.add_found_games(vec![game1]).await.unwrap();
        assert_eq!(added, 1);

        let mut game2 = kynthos_catalog::GameRecord::draft(
            "Game Two",
            kynthos_catalog::Kind::Game,
            kynthos_catalog::Source::Manual,
            now,
        );
        game2.install.folder = Some("c:/games/sharedfolder/".into());
        let added2 = service.add_found_games(vec![game2]).await.unwrap();
        assert_eq!(added2, 0);

        let titles = service
            .games
            .lock()
            .list(&kynthos_catalog::ListFilter {
                kind: None,
                include_hidden: true,
            })
            .unwrap();
        assert_eq!(titles.len(), 1);
        assert_eq!(titles[0].title, "Game One");
    }
}
