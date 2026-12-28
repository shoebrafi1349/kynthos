//! Missing-game detection, store identification, reinstall URI building, and actions
//! (keep, remove, auto-recover). Pure helpers sit at the top so they are unit-tested
//! without touching disk or the streaming host.

use crate::error::ApolloError;
use crate::service::ApolloService;
use crate::views;
use kynthos_catalog::command::unquote;
use kynthos_catalog::{GameId, GameRecord, ListFilter, Source};
use serde::{Deserialize, Serialize};
use specta::Type;
use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::Arc;

/// Store a library game belongs to, matching the shared contract.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Type)]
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
    /// Plain-words store name shown in user-facing messages.
    pub fn display_name(self) -> &'static str {
        match self {
            Store::Steam => "Steam",
            Store::Epic => "Epic Games",
            Store::Gog => "GOG Galaxy",
            Store::HoYoPlay => "HoYoPlay",
            Store::Xbox => "Xbox app",
            Store::Ea => "EA app",
            Store::Folder => "Folder",
        }
    }
}

/// Event payload emitted on `library::changed` when a game goes missing or comes back.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
pub struct LibraryChanged {
    pub game_key: String,
    pub exe_exists: bool,
}

/// Callback invoked when a game's on-disk availability flips.
pub type MissingNotifier = Arc<dyn Fn(LibraryChanged) + Send + Sync>;

/// Validated store reinstall instruction ready to open on the PC.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReinstallLink {
    pub store: Store,
    pub uri: String,
    pub message: String,
}

/// Strips `prefix` ASCII case-insensitively and returns the trimmed remainder when non-empty.
fn strip_key_prefix<'a>(key: &'a str, prefix: &str) -> Option<&'a str> {
    let trimmed = key.trim();
    let head = trimmed.get(..prefix.len())?;
    if !head.eq_ignore_ascii_case(prefix) {
        return None;
    }
    let tail = trimmed.get(prefix.len()..)?.trim();
    (!tail.is_empty()).then_some(tail)
}

/// Detects the store for a catalog record from its keys and `Source`.
///
/// `steam_app_id` on a repack or Host record is used only for art and patch notes,
/// never as proof the game came from Steam.
pub fn store_of(rec: &GameRecord) -> Option<Store> {
    for key in &rec.keys {
        if strip_key_prefix(key, "steam:").is_some() {
            return Some(Store::Steam);
        }
        if strip_key_prefix(key, "epic:").is_some() {
            return Some(Store::Epic);
        }
        if strip_key_prefix(key, "gog:").is_some() {
            return Some(Store::Gog);
        }
        if strip_key_prefix(key, "hoyoplay:").is_some() {
            return Some(Store::HoYoPlay);
        }
        if strip_key_prefix(key, "xbox:").is_some() {
            return Some(Store::Xbox);
        }
        if strip_key_prefix(key, "ea:").is_some() {
            return Some(Store::Ea);
        }
        if strip_key_prefix(key, "folder:").is_some() {
            return Some(Store::Folder);
        }
    }
    match rec.source {
        Source::Steam => Some(Store::Steam),
        Source::Epic => Some(Store::Epic),
        Source::Gog => Some(Store::Gog),
        Source::HoYoPlay => Some(Store::HoYoPlay),
        Source::Repack | Source::Emulator | Source::Manual | Source::Host => None,
    }
}

fn valid_digits_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 20
        && id.bytes().all(|b| b.is_ascii_digit())
        && id.parse::<u64>().is_ok_and(|n| n > 0)
}

fn valid_epic_appname(appname: &str) -> bool {
    !appname.is_empty()
        && appname.len() <= 128
        && appname != "."
        && appname != ".."
        && appname
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}

/// Builds a strictly validated store install URI for `store` and `id`, if supported.
pub fn build_reinstall_uri(store: Store, id: &str) -> Option<String> {
    let id = id.trim();
    let uri = match store {
        Store::Steam if valid_digits_id(id) => format!("steam://install/{id}"),
        Store::Epic if valid_epic_appname(id) => {
            format!("com.epicgames.launcher://apps/{id}?action=install")
        }
        Store::Gog if valid_digits_id(id) => format!("goggalaxy://openGameView/{id}"),
        _ => return None,
    };
    is_valid_reinstall_uri(&uri).then_some(uri)
}

/// Allowlist check for store reinstall URIs before handing them to Windows.
pub fn is_valid_reinstall_uri(uri: &str) -> bool {
    if let Some(rest) = uri.strip_prefix("steam://install/") {
        return valid_digits_id(rest);
    }
    if let Some(rest) = uri
        .strip_prefix("com.epicgames.launcher://apps/")
        .and_then(|s| s.strip_suffix("?action=install"))
    {
        return valid_epic_appname(rest);
    }
    if let Some(rest) = uri.strip_prefix("goggalaxy://openGameView/") {
        return valid_digits_id(rest);
    }
    false
}

/// Plain-words message returned after launching a store's install flow.
pub fn reinstall_message(store: Store) -> String {
    format!("{} is opening the install on the PC.", store.display_name())
}

/// Plain-words message when a game has no store install link.
pub fn no_store_message(store: Option<Store>) -> String {
    match store {
        Some(Store::Xbox) => {
            "Xbox app does not support opening an install link from Kynthos.".into()
        }
        Some(Store::Ea) => "EA app does not support opening an install link from Kynthos.".into(),
        Some(Store::HoYoPlay) => {
            "HoYoPlay does not support opening an install link from Kynthos.".into()
        }
        _ => "This game does not have a store install link.".into(),
    }
}

/// Builds the reinstall link for `rec`, if the game belongs to Steam, Epic, or GOG with a valid id.
pub fn reinstall_link(rec: &GameRecord) -> Option<ReinstallLink> {
    let store = store_of(rec)?;
    let uri = match store {
        Store::Steam => {
            let from_key = rec
                .keys
                .iter()
                .find_map(|k| strip_key_prefix(k, "steam:"))
                .and_then(|id| build_reinstall_uri(Store::Steam, id));
            from_key.or_else(|| {
                rec.steam_app_id
                    .and_then(|id| build_reinstall_uri(Store::Steam, &id.to_string()))
            })
        }
        Store::Epic => rec
            .keys
            .iter()
            .find_map(|k| strip_key_prefix(k, "epic:"))
            .and_then(|app| build_reinstall_uri(Store::Epic, app)),
        Store::Gog => rec
            .keys
            .iter()
            .find_map(|k| strip_key_prefix(k, "gog:"))
            .and_then(|id| build_reinstall_uri(Store::Gog, id)),
        Store::HoYoPlay | Store::Xbox | Store::Ea | Store::Folder => None,
    }?;
    Some(ReinstallLink {
        store,
        uri,
        message: reinstall_message(store),
    })
}

/// Plain-words error shown when trying to launch a missing game on this PC.
pub fn missing_launch_message(title: &str) -> String {
    format!("{title} is not on this PC. Reinstall it or remove it from Kynthos.")
}

/// True when the game's program (or emulator program and game file) exists on disk.
pub fn record_files_exist(rec: &GameRecord) -> bool {
    if let Some(emu) = &rec.install.emulator {
        let prog = unquote(emu.program.trim());
        let file = unquote(emu.game_file.trim());
        return !prog.is_empty()
            && !file.is_empty()
            && Path::new(&prog).exists()
            && Path::new(&file).exists();
    }
    if let Some(program) = &rec.install.program {
        let prog = unquote(program.trim());
        return !prog.is_empty() && Path::new(&prog).exists();
    }
    false
}

/// Plain-words refusal when Keep or Remove is asked for a game whose files are on this PC.
pub fn not_missing_message(title: &str) -> String {
    format!("{title} is on this PC, so Kynthos did not change it.")
}

/// One observation fed into `MissingTracker`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MissingObservation {
    pub game_key: String,
    pub exe_exists: bool,
    pub was_kept: bool,
}

/// Tracks the last known `exe_exists` state per listed game so `library::changed` fires only on flips.
#[derive(Debug, Default)]
pub struct MissingTracker {
    last: HashMap<String, bool>,
}

impl MissingTracker {
    /// Updates tracked state with `current` and returns entries that flipped (or recovered from `kept`).
    pub fn observe(&mut self, current: &[MissingObservation]) -> Vec<LibraryChanged> {
        let live: HashSet<&str> = current.iter().map(|o| o.game_key.as_str()).collect();
        self.last.retain(|k, _| live.contains(k.as_str()));

        let mut flips = Vec::new();
        for item in current {
            let prev = self.last.insert(item.game_key.clone(), item.exe_exists);
            let flipped = prev.is_some_and(|was| was != item.exe_exists);
            let recovered_from_kept = prev.is_none() && item.was_kept && item.exe_exists;
            if flipped || recovered_from_kept {
                flips.push(LibraryChanged {
                    game_key: item.game_key.clone(),
                    exe_exists: item.exe_exists,
                });
            }
        }
        flips
    }
}

impl ApolloService {
    /// Registers the callback invoked whenever a game's on-disk availability flips.
    pub fn set_missing_notifier(&self, notifier: MissingNotifier) {
        *self
            .missing_notifier
            .lock()
            .unwrap_or_else(|e| e.into_inner()) = Some(notifier);
    }

    /// Runs a lightweight file-existence check on all listed catalog games, clears `missing_kept`
    /// for any game that came back on disk, and emits flips via the registered notifier.
    pub fn check_missing_sync(&self) -> std::result::Result<Vec<LibraryChanged>, ApolloError> {
        let records = self
            .games
            .lock()
            .list(&ListFilter::default())
            .map_err(|e| ApolloError::Other(e.to_string()))?;
        let observations: Vec<(GameId, String, bool, bool)> = records
            .iter()
            .filter(|r| views::listed(r))
            .map(|r| {
                let exe_exists = record_files_exist(r);
                (
                    r.id.clone(),
                    views::game_key(r),
                    exe_exists,
                    r.install.missing_kept,
                )
            })
            .collect();
        Ok(self.apply_missing_observations(&observations))
    }

    pub(crate) fn apply_missing_observations(
        &self,
        observations: &[(GameId, String, bool, bool)],
    ) -> Vec<LibraryChanged> {
        let mut recovered_any = false;
        let now = chrono::Utc::now();
        for (id, _, exe_exists, was_kept) in observations {
            if *exe_exists && *was_kept {
                match self.games.lock().modify(id, now, |r| {
                    r.install.missing_kept = false;
                    Ok(())
                }) {
                    Ok(_) => recovered_any = true,
                    Err(e) => tracing::warn!("Could not clear kept flag for {id}: {e}"),
                }
            }
        }
        if recovered_any {
            self.games.changed();
        }

        let obs: Vec<MissingObservation> = observations
            .iter()
            .map(|(_, key, exe_exists, was_kept)| MissingObservation {
                game_key: key.clone(),
                exe_exists: *exe_exists,
                was_kept: *was_kept,
            })
            .collect();

        let changes = self
            .missing
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .observe(&obs);

        if !changes.is_empty() {
            let notifier = self
                .missing_notifier
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .clone();
            if let Some(cb) = notifier {
                for change in &changes {
                    cb(change.clone());
                }
            }
        }
        changes
    }

    /// Marks a missing game as kept so Kynthos stops prompting about it while its files are gone.
    pub fn keep_missing_game(&self, game_key: &str) -> std::result::Result<(), ApolloError> {
        let rec = self.game_record(game_key)?;
        if record_files_exist(&rec) {
            return Err(ApolloError::NotMissing(not_missing_message(&rec.title)));
        }
        self.games
            .lock()
            .modify(&rec.id, chrono::Utc::now(), |r| {
                r.install.missing_kept = true;
                Ok(())
            })
            .map_err(|e| match e {
                kynthos_catalog::CatalogError::NotFound(id) => {
                    ApolloError::NotFound(format!("No game {id}"))
                }
                other => ApolloError::Other(other.to_string()),
            })?;
        self.games.changed();
        Ok(())
    }

    /// Soft-deletes a missing game from Kynthos (play history stays) and removes its host entry.
    pub fn remove_missing_game(&self, game_key: &str) -> std::result::Result<(), ApolloError> {
        let rec = self.game_record(game_key)?;
        if record_files_exist(&rec) {
            return Err(ApolloError::NotMissing(not_missing_message(&rec.title)));
        }
        self.games
            .lock()
            .remove(&rec.id, chrono::Utc::now())
            .map_err(|e| match e {
                kynthos_catalog::CatalogError::NotFound(id) => {
                    ApolloError::NotFound(format!("No game {id}"))
                }
                other => ApolloError::Other(other.to_string()),
            })?;
        self.games.changed();
        crate::extras::remove_shortcut(&rec.title);
        Ok(())
    }

    /// Resolves a game record by its library key.
    pub fn missing_game_record(
        &self,
        game_key: &str,
    ) -> std::result::Result<GameRecord, ApolloError> {
        self.game_record(game_key)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::Utc;
    use kynthos_catalog::{Emulator, Kind, Place};
    use std::sync::Mutex;

    fn draft(source: Source) -> GameRecord {
        GameRecord::draft("Test Game", Kind::Game, source, Utc::now())
    }

    #[test]
    fn store_serializes_in_lowercase_matching_contract() {
        let pairs = [
            (Store::Steam, "\"steam\""),
            (Store::Epic, "\"epic\""),
            (Store::Gog, "\"gog\""),
            (Store::HoYoPlay, "\"hoyoplay\""),
            (Store::Xbox, "\"xbox\""),
            (Store::Ea, "\"ea\""),
            (Store::Folder, "\"folder\""),
        ];
        for (store, expected) in pairs {
            assert_eq!(serde_json::to_string(&store).unwrap(), expected);
        }
    }

    #[test]
    fn store_detection_covers_keys_and_sources_without_misreading_repack() {
        let mut steam_by_key = draft(Source::Manual);
        steam_by_key.keys = vec!["steam:1091500".into()];
        assert_eq!(store_of(&steam_by_key), Some(Store::Steam));
        assert!(reinstall_link(&steam_by_key).is_some());

        let mut steam_by_source = draft(Source::Steam);
        steam_by_source.steam_app_id = Some(250900);
        assert_eq!(store_of(&steam_by_source), Some(Store::Steam));
        assert_eq!(
            reinstall_link(&steam_by_source).unwrap().uri,
            "steam://install/250900"
        );

        let mut epic = draft(Source::Epic);
        epic.keys = vec!["epic:Sugar_1.0-Beta".into()];
        assert_eq!(store_of(&epic), Some(Store::Epic));
        assert_eq!(
            reinstall_link(&epic).unwrap().uri,
            "com.epicgames.launcher://apps/Sugar_1.0-Beta?action=install"
        );

        let mut gog = draft(Source::Gog);
        gog.keys = vec!["gog:1495134320".into()];
        assert_eq!(store_of(&gog), Some(Store::Gog));
        assert_eq!(
            reinstall_link(&gog).unwrap().uri,
            "goggalaxy://openGameView/1495134320"
        );

        let mut hoyo = draft(Source::HoYoPlay);
        hoyo.keys = vec!["hoyoplay:genshin impact game".into()];
        assert_eq!(store_of(&hoyo), Some(Store::HoYoPlay));
        assert!(reinstall_link(&hoyo).is_none());

        let mut xbox = draft(Source::Manual);
        xbox.keys = vec!["xbox:Microsoft.MinecraftUWP".into()];
        assert_eq!(store_of(&xbox), Some(Store::Xbox));
        assert!(reinstall_link(&xbox).is_none());

        let mut ea = draft(Source::Manual);
        ea.keys = vec!["ea:12345".into()];
        assert_eq!(store_of(&ea), Some(Store::Ea));
        assert!(reinstall_link(&ea).is_none());

        let mut folder = draft(Source::Manual);
        folder.keys = vec!["folder:d:\\games\\celeste".into()];
        assert_eq!(store_of(&folder), Some(Store::Folder));
        assert!(reinstall_link(&folder).is_none());

        let mut repack = draft(Source::Repack);
        repack.steam_app_id = Some(1245620);
        repack.keys = vec!["https://repacks.example/elden-ring/".into()];
        assert_eq!(store_of(&repack), None);
        assert!(reinstall_link(&repack).is_none());

        let mut host = draft(Source::Host);
        host.steam_app_id = Some(1245620);
        host.keys = vec!["apollo:ABC".into()];
        assert_eq!(store_of(&host), None);
        assert!(reinstall_link(&host).is_none());
    }

    #[test]
    fn reinstall_uri_builder_and_allowlist_reject_bad_inputs() {
        assert_eq!(
            build_reinstall_uri(Store::Steam, "1091500").as_deref(),
            Some("steam://install/1091500")
        );
        assert_eq!(
            build_reinstall_uri(Store::Epic, "Fortnite_01.a-b").as_deref(),
            Some("com.epicgames.launcher://apps/Fortnite_01.a-b?action=install")
        );
        assert_eq!(
            build_reinstall_uri(Store::Gog, "1495134320").as_deref(),
            Some("goggalaxy://openGameView/1495134320")
        );

        assert!(build_reinstall_uri(Store::HoYoPlay, "123").is_none());
        assert!(build_reinstall_uri(Store::Xbox, "123").is_none());
        assert!(build_reinstall_uri(Store::Ea, "123").is_none());
        assert!(build_reinstall_uri(Store::Folder, "123").is_none());

        for bad in ["", "0", "abc", "123&calc.exe", "12 3", "123/456"] {
            assert!(build_reinstall_uri(Store::Steam, bad).is_none(), "{bad:?}");
            assert!(build_reinstall_uri(Store::Gog, bad).is_none(), "{bad:?}");
        }
        for bad in ["", ".", "..", "a/b", "a b", "a?x=1", "a&calc", "a\"b"] {
            assert!(build_reinstall_uri(Store::Epic, bad).is_none(), "{bad:?}");
        }

        assert!(is_valid_reinstall_uri("steam://install/1091500"));
        assert!(is_valid_reinstall_uri(
            "com.epicgames.launcher://apps/App_1.0-a?action=install"
        ));
        assert!(is_valid_reinstall_uri("goggalaxy://openGameView/12345"));

        for bad_uri in [
            "steam://run/1091500",
            "steam://install/0",
            "steam://install/1091500?x=1",
            "com.epicgames.launcher://apps/foo?action=uninstall",
            "com.epicgames.launcher://apps/a/b?action=install",
            "goggalaxy://openGameView/abc",
            "https://example.com",
            "file:///C:/Windows/notepad.exe",
            "calc.exe",
        ] {
            assert!(!is_valid_reinstall_uri(bad_uri), "{bad_uri:?}");
        }
    }

    #[test]
    fn tracker_emits_only_on_flips_and_auto_recovery_from_kept() {
        let mut tracker = MissingTracker::default();
        let obs = |k: &str, exe_exists: bool, was_kept: bool| MissingObservation {
            game_key: k.into(),
            exe_exists,
            was_kept,
        };

        // Baseline observations do not emit, except a kept game that already came back.
        let initial = tracker.observe(&[
            obs("a", true, false),
            obs("b", false, true),
            obs("c", true, true),
        ]);
        assert_eq!(
            initial,
            vec![LibraryChanged {
                game_key: "c".into(),
                exe_exists: true
            }]
        );

        // Steady state emits nothing.
        assert!(
            tracker
                .observe(&[
                    obs("a", true, false),
                    obs("b", false, true),
                    obs("c", true, false),
                ])
                .is_empty()
        );

        // Flips emit.
        let flipped = tracker.observe(&[
            obs("a", false, false),
            obs("b", true, true),
            obs("c", true, false),
        ]);
        assert_eq!(
            flipped,
            vec![
                LibraryChanged {
                    game_key: "a".into(),
                    exe_exists: false
                },
                LibraryChanged {
                    game_key: "b".into(),
                    exe_exists: true
                },
            ]
        );

        // Removed game is pruned; re-adding it starts a fresh baseline.
        assert!(tracker.observe(&[obs("b", true, false)]).is_empty());
        assert!(
            tracker
                .observe(&[obs("b", true, false), obs("a", true, false)])
                .is_empty()
        );
    }

    #[test]
    fn record_files_exist_checks_program_or_emulator_and_game_file() {
        let dir = std::env::temp_dir().join(format!("kynthos-missing-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let exe = dir.join("game.exe");
        let emu_exe = dir.join("emu.exe");
        let rom = dir.join("game.nsp");
        std::fs::write(&exe, b"exe").unwrap();
        std::fs::write(&emu_exe, b"emu").unwrap();
        std::fs::write(&rom, b"rom").unwrap();

        let mut plain = draft(Source::Manual);
        plain.install.program = Some(format!("\"{}\"", exe.display()));
        assert!(record_files_exist(&plain));
        std::fs::remove_file(&exe).unwrap();
        assert!(!record_files_exist(&plain));

        let mut emu = draft(Source::Emulator);
        emu.install.emulator = Some(Emulator {
            program: emu_exe.display().to_string(),
            game_file: rom.display().to_string(),
            arguments: String::new(),
        });
        assert!(record_files_exist(&emu));
        std::fs::remove_file(&rom).unwrap();
        assert!(!record_files_exist(&emu));
        std::fs::write(&rom, b"rom").unwrap();
        std::fs::remove_file(&emu_exe).unwrap();
        assert!(!record_files_exist(&emu));

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn keep_autorecover_and_remove_keep_history() {
        let dir =
            std::env::temp_dir().join(format!("kynthos-svc-missing-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let exe = dir.join("game.exe");

        let svc = ApolloService::new();
        let events: Arc<Mutex<Vec<LibraryChanged>>> = Arc::new(Mutex::new(Vec::new()));
        let sink = events.clone();
        svc.set_missing_notifier(Arc::new(move |ev| {
            sink.lock().unwrap().push(ev);
        }));

        let mut rec = draft(Source::Steam);
        rec.title = "Portal 2".into();
        rec.steam_app_id = Some(620);
        rec.keys = vec!["steam:620".into(), "apollo:P2".into()];
        rec.streaming.host_app_uuid = Some("P2".into());
        rec.install.program = Some(exe.display().to_string());
        let stored = svc.games.lock().insert(&rec, Utc::now()).unwrap();
        svc.games
            .lock()
            .record_play(
                &stored.id,
                &Place::Pc,
                None,
                Utc::now() - chrono::Duration::minutes(30),
                Utc::now(),
            )
            .unwrap();

        // Missing initially.
        let list = svc.linked_games().await.unwrap();
        assert_eq!(list.len(), 1);
        assert!(!list[0].exe_exists);
        assert!(!list[0].kept);
        assert!(list[0].can_reinstall);
        assert_eq!(list[0].store, Some(Store::Steam));

        // Keep persists.
        svc.keep_missing_game("apollo:P2").unwrap();
        let list = svc.linked_games().await.unwrap();
        assert!(list[0].kept);
        assert!(events.lock().unwrap().is_empty());

        // File returns: kept clears and library::changed emits.
        std::fs::write(&exe, b"bin").unwrap();
        let list = svc.linked_games().await.unwrap();
        assert!(list[0].exe_exists);
        assert!(!list[0].kept);
        assert_eq!(
            events.lock().unwrap().as_slice(),
            &[LibraryChanged {
                game_key: "apollo:P2".into(),
                exe_exists: true
            }]
        );

        // Remove soft-deletes and preserves plays (only once the file is gone again).
        assert!(matches!(
            svc.remove_missing_game("apollo:P2"),
            Err(ApolloError::NotMissing(_))
        ));
        std::fs::remove_file(&exe).unwrap();
        svc.remove_missing_game("apollo:P2").unwrap();
        assert!(svc.linked_games().await.unwrap().is_empty());
        assert_eq!(svc.games.lock().plays(&stored.id).unwrap().len(), 1);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn keep_and_remove_refuse_games_that_are_on_disk() {
        let dir = std::env::temp_dir().join(format!("kynthos-notmissing-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let exe = dir.join("game.exe");
        std::fs::write(&exe, b"bin").unwrap();

        let svc = ApolloService::new();
        let mut rec = draft(Source::Steam);
        rec.title = "Portal 2".into();
        rec.keys = vec!["steam:620".into(), "apollo:P2".into()];
        rec.streaming.host_app_uuid = Some("P2".into());
        rec.install.program = Some(exe.display().to_string());
        svc.games.lock().insert(&rec, Utc::now()).unwrap();

        // Present: both refuse with the plain message and change nothing.
        for result in [
            svc.keep_missing_game("apollo:P2"),
            svc.remove_missing_game("apollo:P2"),
        ] {
            match result {
                Err(ApolloError::NotMissing(m)) => {
                    assert_eq!(m, "Portal 2 is on this PC, so Kynthos did not change it.")
                }
                other => panic!("expected NotMissing, got {other:?}"),
            }
        }
        assert!(!svc.game_record("apollo:P2").unwrap().install.missing_kept);

        // Missing: both act.
        std::fs::remove_file(&exe).unwrap();
        svc.keep_missing_game("apollo:P2").unwrap();
        assert!(svc.game_record("apollo:P2").unwrap().install.missing_kept);
        svc.remove_missing_game("apollo:P2").unwrap();
        assert!(svc.game_record("apollo:P2").is_err());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn missing_launch_message_uses_plain_words() {
        assert_eq!(
            missing_launch_message("Elden Ring"),
            "Elden Ring is not on this PC. Reinstall it or remove it from Kynthos."
        );
    }
}
