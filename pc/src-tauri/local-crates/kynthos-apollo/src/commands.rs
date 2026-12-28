use crate::covers::CoverCandidate;
use crate::credentials;
use crate::error::ApolloCommandError;
use crate::links::{AppLink, PendingExe};
use crate::profile::Orientation;
use crate::service::{
    AddGameRequest, ApolloService, ApolloStatus, AutoAddOutcome, GamePatch, LinkedGame, SyncReport,
};
use crate::travel::{self, TravelModeState};
use kynthos_catalog::{GameId, GameRecord};
use kynthos_launch::Launcher;
use specta::specta;
use std::sync::Arc;
use tauri::{Emitter, State};

type Svc<'a> = State<'a, Arc<ApolloService>>;
type CmdResult<T> = Result<T, ApolloCommandError>;

#[tauri::command]
#[specta]
pub async fn apollo_status(svc: Svc<'_>) -> CmdResult<ApolloStatus> {
    Ok(svc.status().await)
}

/// Whether Travel mode is on, since when, and what it changed (the logic is in `travel.rs`).
#[tauri::command]
#[specta]
pub async fn travel_mode_get(svc: Svc<'_>) -> Result<TravelModeState, String> {
    travel::get_state(&svc).await
}

/// Turns Travel mode on or off; off puts back exactly what was remembered.
#[tauri::command]
#[specta]
pub async fn travel_mode_set(svc: Svc<'_>, enabled: bool) -> Result<TravelModeState, String> {
    travel::set_enabled(&svc, enabled).await
}

/// Saves the host's web UI login to Windows Credential Manager.
#[tauri::command]
#[specta]
pub async fn apollo_set_login(svc: Svc<'_>, username: String, password: String) -> CmdResult<()> {
    credentials::set_apollo_login(&username, &password)?;
    svc.reset_client().await;
    Ok(())
}

#[tauri::command]
#[specta]
pub async fn apollo_create_token(svc: Svc<'_>) -> CmdResult<()> {
    Ok(svc.create_vibepollo_token().await?)
}

/// Checks a SteamGridDB key (shape, then one real call) and, only if it works, saves it to
/// Windows Credential Manager and starts fetching art for games that have none.
#[tauri::command]
#[specta]
pub async fn apollo_set_steamgriddb_key(svc: Svc<'_>, key: String) -> CmdResult<()> {
    let svc = Arc::clone(svc.inner());
    Ok(svc.save_steamgriddb_key(&key).await?)
}

/// Whether a SteamGridDB key is saved (no network, unlike `apollo_status`).
#[tauri::command]
#[specta]
pub async fn apollo_steamgriddb_key_saved() -> bool {
    credentials::steamgriddb_key().is_ok()
}

/// Checks the saved SteamGridDB key with one real call.
#[tauri::command]
#[specta]
pub async fn apollo_check_steamgriddb_key(svc: Svc<'_>) -> CmdResult<()> {
    Ok(svc.check_saved_steamgriddb_key().await?)
}

/// Removes the SteamGridDB key. Pictures already saved stay.
#[tauri::command]
#[specta]
pub async fn apollo_remove_steamgriddb_key(svc: Svc<'_>) -> CmdResult<()> {
    Ok(svc.remove_steamgriddb_key()?)
}

#[tauri::command]
#[specta]
pub async fn apollo_linked_games(svc: Svc<'_>) -> CmdResult<Vec<LinkedGame>> {
    Ok(svc.linked_games().await?)
}

#[tauri::command]
#[specta]
pub async fn apollo_sync(svc: Svc<'_>) -> CmdResult<SyncReport> {
    Ok(svc.pull().await?)
}

#[tauri::command]
#[specta]
pub async fn apollo_import_unlinked(svc: Svc<'_>) -> CmdResult<Vec<AppLink>> {
    Ok(svc.import_unlinked().await?)
}

#[tauri::command]
#[specta]
pub async fn apollo_add_game(svc: Svc<'_>, request: AddGameRequest) -> CmdResult<AppLink> {
    Ok(svc.add_game(request).await?)
}

/// After an install: adds the game when its exe is obvious, otherwise holds it
/// and emits `apollo::needs_exe`.
#[tauri::command]
#[specta]
pub async fn apollo_auto_add(
    app: tauri::AppHandle,
    svc: Svc<'_>,
    game_key: String,
    title: String,
    install_path: String,
) -> CmdResult<AutoAddOutcome> {
    let outcome = svc.auto_add(game_key, title.clone(), install_path).await?;
    let event = match &outcome {
        AutoAddOutcome::Added(link) => Some(("apollo::added", serde_json::to_value(link))),
        AutoAddOutcome::NeedsExe(pending) => {
            Some(("apollo::needs_exe", serde_json::to_value(pending)))
        }
        other => attention_payload(other, &title).map(|p| ("apollo::addNeedsAttention", Ok(p))),
    };
    if let Some((name, Ok(payload))) = event {
        let _ = app.emit(name, payload);
    }
    Ok(outcome)
}

/// Payload for `apollo::addNeedsAttention`: outcomes that end with nothing
/// added and nothing held, so the user would otherwise see no sign of it.
fn attention_payload(outcome: &AutoAddOutcome, title: &str) -> Option<serde_json::Value> {
    let reason = match outcome {
        AutoAddOutcome::NotConfigured(_) => "notConfigured",
        AutoAddOutcome::NoExecutable => "noExecutable",
        _ => return None,
    };
    Some(serde_json::json!({ "title": title, "reason": reason }))
}

#[cfg(test)]
mod attention_tests {
    use super::*;

    #[test]
    fn not_configured_and_no_executable_raise_attention() {
        let a = attention_payload(&AutoAddOutcome::NotConfigured("x".into()), "Game").unwrap();
        assert_eq!(a["reason"], "notConfigured");
        assert_eq!(a["title"], "Game");
        let b = attention_payload(&AutoAddOutcome::NoExecutable, "Game").unwrap();
        assert_eq!(b["reason"], "noExecutable");
    }
}

#[tauri::command]
#[specta]
pub async fn apollo_pending(svc: Svc<'_>) -> CmdResult<Vec<PendingExe>> {
    Ok(svc.pending().await)
}

#[tauri::command]
#[specta]
pub async fn apollo_dismiss_pending(svc: Svc<'_>, game_key: String) -> CmdResult<()> {
    Ok(svc.dismiss_pending(&game_key).await?)
}

#[tauri::command]
#[specta]
pub async fn apollo_update_game(
    svc: Svc<'_>,
    game_key: String,
    patch: GamePatch,
) -> CmdResult<AppLink> {
    Ok(svc.update_game(&game_key, patch).await?)
}

#[tauri::command]
#[specta]
pub async fn apollo_search_covers(svc: Svc<'_>, title: String) -> CmdResult<Vec<CoverCandidate>> {
    Ok(svc.search_covers(&title).await?)
}

#[tauri::command]
#[specta]
pub async fn apollo_set_cover(
    svc: Svc<'_>,
    game_key: String,
    image_url: String,
) -> CmdResult<AppLink> {
    Ok(svc.set_cover(&game_key, &image_url).await?)
}

#[tauri::command]
#[specta]
pub async fn apollo_set_orientation(
    svc: Svc<'_>,
    game_key: String,
    orientation: Orientation,
) -> CmdResult<AppLink> {
    Ok(svc.set_orientation(&game_key, orientation).await?)
}

#[tauri::command]
#[specta]
pub async fn apollo_remove_game(svc: Svc<'_>, game_key: String) -> CmdResult<()> {
    Ok(svc.remove_game(&game_key).await?)
}

/// Creates or refreshes the game's shortcut and icon in S-Games.
#[tauri::command]
#[specta]
pub async fn apollo_create_shortcut(svc: Svc<'_>, game_key: String) -> CmdResult<String> {
    Ok(svc.create_shortcut(&game_key).await?)
}

/// Adds (source and dest set) or removes (both empty) the pre-launch save backup.
#[tauri::command]
#[specta]
pub async fn apollo_set_save_backup(
    svc: Svc<'_>,
    game_key: String,
    source: String,
    dest: String,
) -> CmdResult<AppLink> {
    let target = (!source.is_empty() && !dest.is_empty()).then_some((source, dest));
    Ok(svc.set_save_backup(&game_key, target).await?)
}

/// Hides an app from Fit without touching Apollo.
#[tauri::command]
#[specta]
pub async fn apollo_unlink(svc: Svc<'_>, game_key: String) -> CmdResult<()> {
    Ok(svc.unlink(&game_key).await?)
}

/// Text of the game's Stream client `.art` launch file.
#[tauri::command]
#[specta]
pub async fn apollo_art_file(svc: Svc<'_>, game_key: String) -> CmdResult<String> {
    Ok(svc.art_file(&game_key).await?)
}

/// Writes the game's `.art` file to `path` (chosen by the user in a save dialog).
#[tauri::command]
#[specta]
pub async fn apollo_save_art_file(svc: Svc<'_>, game_key: String, path: String) -> CmdResult<()> {
    let text = svc.art_file(&game_key).await?;
    tokio::fs::write(&path, text)
        .await
        .map_err(crate::error::ApolloError::Io)?;
    Ok(())
}

#[tauri::command]
#[specta]
pub async fn apollo_clients(svc: Svc<'_>) -> CmdResult<serde_json::Value> {
    Ok(svc.clients().await?)
}

#[tauri::command]
#[specta]
pub async fn apollo_unpair(svc: Svc<'_>, client_uuid: String) -> CmdResult<()> {
    Ok(svc.unpair(&client_uuid).await?)
}

/// Forgets the saved streaming-host certificate; the next successful connection pins afresh.
/// Answers in plain words (what happened, or why it could not).
#[tauri::command]
#[specta]
pub async fn apollo_reset_host_cert_pin() -> Result<String, String> {
    crate::host_pin::reset_pin()
}

// ---------------------------------------------------------------- Kynthos PC pages

/// What runs on the PC now (for Home's stream card), with its library game.
#[tauri::command]
#[specta]
pub async fn apollo_session_now(
    svc: Svc<'_>,
) -> CmdResult<Option<crate::apps_service::SessionNow>> {
    Ok(svc.session_now().await)
}

/// Plays, playtime and last played per app, for Continue playing.
#[tauri::command]
#[specta]
pub async fn apollo_stats(svc: Svc<'_>) -> CmdResult<Vec<crate::history::AppStats>> {
    Ok(svc.stats().await)
}

/// Ends the running app's session on the PC (Quit game).
#[tauri::command]
#[specta]
pub async fn apollo_end_session(
    svc: Svc<'_>,
    launcher: State<'_, Arc<kynthos_launch::Launcher>>,
) -> CmdResult<()> {
    // A game started on this PC is asked to close (then ended after the grace time); a stream is ended on the host.
    let on_pc = launcher.running();
    for game in &on_pc {
        launcher
            .quit(&game.game_id)
            .map_err(|e| ApolloCommandError {
                message: e.to_string(),
            })?;
    }
    if on_pc.is_empty() {
        svc.end_session().await?;
    }
    Ok(())
}

/// Starts a game on this PC with Kynthos's launcher (docs/architecture/game-catalog.md, step 3). The host's own
/// launch needs a streaming client, so it is not used for playing on the PC.
#[tauri::command]
#[specta]
pub async fn apollo_launch(
    svc: Svc<'_>,
    launcher: State<'_, Arc<kynthos_launch::Launcher>>,
    uuid: String,
) -> CmdResult<()> {
    let rec = svc
        .games()
        .store()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .find_by_host_app(&uuid)
        .map_err(|e| ApolloCommandError {
            message: e.to_string(),
        })?
        .ok_or_else(|| ApolloCommandError {
            message: format!("No game for host entry {uuid}"),
        })?;
    launch_record(launcher.inner().clone(), rec).await
}

/// Starts a game on this PC by its catalog key or id.
#[tauri::command]
#[specta]
pub async fn launch_game(
    svc: Svc<'_>,
    launcher: State<'_, Arc<kynthos_launch::Launcher>>,
    game_key: String,
) -> CmdResult<()> {
    let rec = {
        let shared = svc.games().store();
        let store = shared.lock().unwrap_or_else(|e| e.into_inner());
        match store
            .find_by_key(&game_key)
            .map_err(|e| ApolloCommandError {
                message: e.to_string(),
            })? {
            Some(rec) => rec,
            None => store
                .get(&GameId(game_key))
                .map_err(|e| ApolloCommandError {
                    message: e.to_string(),
                })?
                .ok_or_else(|| ApolloCommandError {
                    message: "No game found for that key.".to_string(),
                })?,
        }
    };
    launch_record(launcher.inner().clone(), rec).await
}

fn launch_error_message(title: &str, err: kynthos_launch::LaunchError) -> String {
    match err {
        kynthos_launch::LaunchError::ProgramMissing(_) => {
            crate::missing::missing_launch_message(title)
        }
        other => other.to_string(),
    }
}

async fn launch_record(launcher: Arc<Launcher>, rec: GameRecord) -> CmdResult<()> {
    let title = rec.title.clone();
    // Starting can wait on a save backup: off the async runtime.
    tokio::task::spawn_blocking(move || {
        if !crate::missing::record_files_exist(&rec) {
            return Err(kynthos_launch::LaunchError::ProgramMissing(
                std::path::PathBuf::new(),
            ));
        }
        launcher.launch(&rec.id, kynthos_launch::LaunchOptions::default())
    })
    .await
    .map_err(|e| ApolloCommandError {
        message: e.to_string(),
    })?
    .map_err(|e| ApolloCommandError {
        message: launch_error_message(&title, e),
    })?;
    Ok(())
}

#[cfg(test)]
mod launch_error_tests {
    use super::*;

    #[test]
    fn program_missing_uses_plain_message_without_raw_path() {
        let msg = launch_error_message(
            "Cyberpunk 2077",
            kynthos_launch::LaunchError::ProgramMissing(std::path::PathBuf::from(
                r"D:\SteamLibrary\steamapps\common\Cyberpunk 2077\bin\x64\Cyberpunk2077.exe",
            )),
        );
        assert_eq!(
            msg,
            "Cyberpunk 2077 is not on this PC. Reinstall it or remove it from Kynthos."
        );
    }
}

/// Remembers the picture chosen for one shape.
#[tauri::command]
#[specta]
pub async fn apollo_set_art(
    svc: Svc<'_>,
    game_key: String,
    shape: crate::covers::ArtShape,
    url: String,
) -> CmdResult<()> {
    Ok(svc.set_art(&game_key, shape, &url).await?)
}

/// Pictures of one shape plus other sizes, each with how well it fits.
#[tauri::command]
#[specta]
pub async fn apollo_art_options(
    svc: Svc<'_>,
    game_key: String,
    shape: crate::covers::ArtShape,
) -> CmdResult<crate::art_service::ArtOptions> {
    Ok(svc.art_options(&game_key, shape).await?)
}

/// What to show for a game's picture of one shape: a file on this PC (the
/// cropped image, or a saved copy), or the picture's URL when it cannot be saved.
#[tauri::command]
#[specta]
pub async fn apollo_art_src(
    svc: Svc<'_>,
    game_key: String,
    shape: crate::covers::ArtShape,
) -> CmdResult<Option<String>> {
    Ok(svc.art_src(&game_key, shape).await?)
}

/// A local copy of a SteamGridDB picture, for the crop step.
#[tauri::command]
#[specta]
pub async fn apollo_art_fetch(url: String) -> CmdResult<String> {
    Ok(crate::art_cache::local_copy(&url)
        .await?
        .display()
        .to_string())
}

/// The crop saved for a game's slot, if any.
#[tauri::command]
#[specta]
pub async fn apollo_art_crop(
    svc: Svc<'_>,
    game_key: String,
    shape: crate::covers::ArtShape,
) -> CmdResult<Option<crate::crop::ArtCrop>> {
    Ok(svc.art_crop(&game_key, shape).await?)
}

/// Saves a crop of a picture as a slot's art.
#[tauri::command]
#[specta]
pub async fn apollo_set_art_crop(
    svc: Svc<'_>,
    game_key: String,
    shape: crate::covers::ArtShape,
    crop: crate::crop::ArtCrop,
) -> CmdResult<()> {
    Ok(svc.set_art_crop(&game_key, shape, crop).await?)
}

/// Back to automatic: forgets a slot's chosen picture and crop.
#[tauri::command]
#[specta]
pub async fn apollo_clear_art(
    svc: Svc<'_>,
    game_key: String,
    shape: crate::covers::ArtShape,
) -> CmdResult<()> {
    Ok(svc.clear_art(&game_key, shape).await?)
}

/// Saves the focus point (0..1 each) for automatic crops and hero framing.
#[tauri::command]
#[specta]
pub async fn apollo_set_focus(
    app: tauri::AppHandle,
    svc: Svc<'_>,
    game_key: String,
    x: f32,
    y: f32,
) -> CmdResult<AppLink> {
    let link = svc.set_focus(&game_key, x, y).await?;
    let _ = app.emit(
        "library::changed",
        serde_json::json!({ "game_key": game_key }),
    );
    Ok(link)
}

/// Clears the game's focus point, returning automatic framing to centre.
#[tauri::command]
#[specta]
pub async fn apollo_clear_focus(
    app: tauri::AppHandle,
    svc: Svc<'_>,
    game_key: String,
) -> CmdResult<AppLink> {
    let link = svc.clear_focus(&game_key).await?;
    let _ = app.emit(
        "library::changed",
        serde_json::json!({ "game_key": game_key }),
    );
    Ok(link)
}

/// Sets the game's logo style ("shadow", "glow", or null/"original" for default).
#[tauri::command]
#[specta]
pub async fn apollo_set_logo_style(
    app: tauri::AppHandle,
    svc: Svc<'_>,
    game_key: String,
    style: Option<String>,
) -> CmdResult<AppLink> {
    let link = svc.set_logo_style(&game_key, style).await?;
    let _ = app.emit(
        "library::changed",
        serde_json::json!({ "game_key": game_key }),
    );
    Ok(link)
}

/// Every Apollo app for the Apps page.
#[tauri::command]
#[specta]
pub async fn apollo_app_rows(svc: Svc<'_>) -> CmdResult<Vec<crate::apps::AppRow>> {
    Ok(svc.app_rows().await?)
}

/// Edits (`uuid`) or adds (no `uuid`) an Apollo app. While something streams
/// the change waits for the stream to end and `queued` comes back.
#[tauri::command]
#[specta]
pub async fn apollo_app_save(
    svc: Svc<'_>,
    uuid: Option<String>,
    patch: crate::apps::AppPatch,
) -> CmdResult<crate::apps::SaveOutcome> {
    Ok(svc.inner().save_app_edit(uuid, patch).await?)
}

/// Deletes an app from Apollo (queued while something streams).
#[tauri::command]
#[specta]
pub async fn apollo_app_delete(svc: Svc<'_>, uuid: String) -> CmdResult<crate::apps::SaveOutcome> {
    Ok(svc.inner().delete_app_entry(uuid).await?)
}

/// What waits for the stream to end.
#[tauri::command]
#[specta]
pub async fn apollo_pending_saves(svc: Svc<'_>) -> CmdResult<crate::apps::PendingSummary> {
    Ok(svc.pending_saves().await)
}

/// Target, arguments and working folder of a .lnk shortcut.
#[tauri::command]
#[specta]
pub async fn apollo_read_shortcut(path: String) -> CmdResult<crate::apps::ShortcutTarget> {
    let path = std::path::PathBuf::from(path);
    tokio::task::spawn_blocking(move || crate::apps::read_shortcut(&path))
        .await
        .map_err(|e| crate::error::ApolloError::Other(e.to_string()))?
        .map_err(|e| crate::error::ApolloError::Other(e).into())
}

/// Whether the program a command starts exists.
#[tauri::command]
#[specta]
pub async fn apollo_command_exists(cmd: String) -> CmdResult<bool> {
    Ok(crate::apps::command_exists(&cmd))
}

// ---------------------------------------------------------------- linking and permissions

/// Host apps that already run this game, best match first.
#[tauri::command]
#[specta]
pub async fn apollo_host_app_matches(
    svc: Svc<'_>,
    game_key: String,
) -> CmdResult<Vec<crate::host_match::HostAppMatch>> {
    Ok(svc.host_app_matches(&game_key).await?)
}

/// Links an existing host app to the game instead of creating a new one.
#[tauri::command]
#[specta]
pub async fn apollo_link_existing_app(
    svc: Svc<'_>,
    game_key: String,
    app_id: String,
) -> CmdResult<()> {
    svc.link_existing_app(&game_key, &app_id).await?;
    Ok(())
}

/// The permission automation: on or off, and what it has done.
#[tauri::command]
#[specta]
pub async fn apollo_auto_grant_status(svc: Svc<'_>) -> CmdResult<crate::perms::AutoGrantSettings> {
    Ok(svc.auto_grant_status().await)
}

/// Turns the permission automation (`auto_grant_permissions`) on or off.
#[tauri::command]
#[specta]
pub async fn apollo_set_auto_grant(
    svc: Svc<'_>,
    enabled: bool,
) -> CmdResult<crate::perms::AutoGrantSettings> {
    Ok(svc.set_auto_grant(enabled).await?)
}

/// What `apollo_create_scoped_token` did. Never carries the token itself.
#[derive(Debug, serde::Serialize, specta::Type)]
pub struct ScopedTokenOutcome {
    pub created: bool,
    pub note: String,
}

/// Creates a read-only host token with the saved login and keeps it in
/// Windows Credential Manager (`apollo-token.kynthos`). Status,
/// history and stats then read without a web session.
#[tauri::command]
#[specta]
pub async fn apollo_create_scoped_token(svc: Svc<'_>) -> CmdResult<ScopedTokenOutcome> {
    Ok(match svc.create_scoped_token().await {
        Ok(()) => ScopedTokenOutcome {
            created: true,
            note: "Read-only token saved. Status and stats no longer open web sessions.".into(),
        },
        Err(e) => ScopedTokenOutcome {
            created: false,
            note: e.to_string(),
        },
    })
}
