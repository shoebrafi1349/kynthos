//! The game page's "Settings for each screen" and "Before and after playing" cards. Tauri commands only: steps can
//! be made, changed and tested on this PC and nowhere else (the remote API has no route for any of it).

use crate::ApolloService;
use kynthos_catalog::GameId;
use kynthos_launch::installed::AppChoice;
use kynthos_launch::keeper_page::SavesView;
use kynthos_launch::routines::PlayView;
use kynthos_launch::steps::{Action, Phase};
use kynthos_launch::{Routines, Screen};
use serde::Serialize;
use specta::{Type, specta};
use std::sync::Arc;
use tauri::State;

type Svc<'a> = State<'a, Arc<ApolloService>>;
type Play<'a> = State<'a, Arc<Routines>>;

/// A "Keep your changes?" still waiting.
#[derive(Debug, Clone, Serialize, Type)]
pub struct PlayQuestion {
    pub game_key: String,
    pub game_id: String,
    pub title: String,
    pub screen: Screen,
}

fn id_of(svc: &ApolloService, game_key: &str) -> Result<GameId, String> {
    svc.game_record(game_key)
        .map(|r| r.id)
        .map_err(|e| e.to_string())
}

/// Off the async runtime: these read and write files, and a test waits for a program.
async fn off<T: Send + 'static>(
    f: impl FnOnce() -> Result<T, String> + Send + 'static,
) -> Result<T, String> {
    tokio::task::spawn_blocking(f)
        .await
        .map_err(|e| format!("Kynthos could not finish that: {e}"))?
}

/// Makes a change and answers with the page's new state. The host entry may need its step added or removed.
async fn change(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    f: impl FnOnce(&Routines, &GameId) -> Result<(), String> + Send + 'static,
) -> Result<PlayView, String> {
    let id = id_of(&svc, &game_key)?;
    let play = play.inner().clone();
    let view = off(move || {
        f(&play, &id)?;
        play.view(&id)
    })
    .await?;
    svc.games().sync_soon();
    Ok(view)
}

#[tauri::command]
#[specta]
pub async fn play_view(svc: Svc<'_>, play: Play<'_>, game_key: String) -> Result<PlayView, String> {
    let id = id_of(&svc, &game_key)?;
    let play = play.inner().clone();
    off(move || play.view(&id)).await
}

#[tauri::command]
#[specta]
pub async fn play_choose_file(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    path: String,
) -> Result<PlayView, String> {
    change(svc, play, game_key, move |p, id| {
        p.choose_file(id, std::path::Path::new(&path))
    })
    .await
}

#[tauri::command]
#[specta]
pub async fn play_save_copy(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    screen: Screen,
) -> Result<PlayView, String> {
    change(svc, play, game_key, move |p, id| p.save_copy(id, screen)).await
}

#[tauri::command]
#[specta]
pub async fn play_forget_copy(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    screen: Screen,
) -> Result<PlayView, String> {
    change(svc, play, game_key, move |p, id| p.forget_copy(id, screen)).await
}

#[tauri::command]
#[specta]
pub async fn play_undo_copy(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
) -> Result<PlayView, String> {
    change(svc, play, game_key, |p, id| p.undo_copy(id)).await
}

#[tauri::command]
#[specta]
pub async fn play_use_copy(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    screen: Screen,
) -> Result<PlayView, String> {
    change(svc, play, game_key, move |p, id| p.use_copy(id, screen)).await
}

#[tauri::command]
#[specta]
pub async fn play_set_put_back(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    on: bool,
) -> Result<PlayView, String> {
    change(svc, play, game_key, move |p, id| p.set_put_back(id, on)).await
}

/// "Use the new one" (`use_new`) or "Put mine back" after a game update changed the file.
#[tauri::command]
#[specta]
pub async fn play_after_update(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    use_new: bool,
) -> Result<PlayView, String> {
    change(svc, play, game_key, move |p, id| {
        if use_new {
            p.use_new(id)
        } else {
            p.put_mine(id).map(|_| ())
        }
    })
    .await
}

#[tauri::command]
#[specta]
pub async fn play_add_step(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    phase: Phase,
    action: Action,
    reopen: bool,
) -> Result<PlayView, String> {
    change(svc, play, game_key, move |p, id| {
        p.add_step(id, phase, action, reopen)
    })
    .await
}

#[tauri::command]
#[specta]
pub async fn play_remove_step(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    step: u32,
) -> Result<PlayView, String> {
    change(svc, play, game_key, move |p, id| p.remove_step(id, step)).await
}

#[tauri::command]
#[specta]
pub async fn play_set_step_on(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    step: u32,
    on: bool,
) -> Result<PlayView, String> {
    change(svc, play, game_key, move |p, id| {
        p.set_step_on(id, step, on)
    })
    .await
}

#[tauri::command]
#[specta]
pub async fn play_move_step(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    step: u32,
    up: bool,
) -> Result<PlayView, String> {
    change(svc, play, game_key, move |p, id| p.move_step(id, step, up)).await
}

#[tauri::command]
#[specta]
pub async fn play_test_command(
    play: Play<'_>,
    program: String,
    args: String,
    limit_s: u32,
) -> Result<String, String> {
    let play = play.inner().clone();
    off(move || play.test_command(&program, &args, limit_s)).await
}

/// Every app on this PC, open ones first, for "Close an app" and "Open an app".
#[tauri::command]
#[specta]
pub async fn play_apps() -> Result<Vec<AppChoice>, String> {
    off(|| Ok(kynthos_launch::installed::apps_to_choose())).await
}

/// The app behind a program or shortcut chosen in Windows' file window.
#[tauri::command]
#[specta]
pub async fn play_picked_app(path: String) -> Result<AppChoice, String> {
    off(move || kynthos_launch::installed::picked(std::path::Path::new(&path))).await
}

#[tauri::command]
#[specta]
pub async fn play_questions(svc: Svc<'_>, play: Play<'_>) -> Result<Vec<PlayQuestion>, String> {
    let play = play.inner().clone();
    let asked = off(move || play.questions()).await?;
    let mut out = Vec::new();
    for q in asked {
        let rec = svc
            .games()
            .lock()
            .get(&q.game_id)
            .map_err(|e| e.to_string())?;
        if let Some(rec) = rec {
            out.push(PlayQuestion {
                game_key: crate::views::game_key(&rec),
                game_id: q.game_id.0,
                title: q.title,
                screen: q.screen,
            });
        }
    }
    Ok(out)
}

/// Keep or Undo. `game_key` may be the game's id (as progress notices give it).
#[tauri::command]
#[specta]
pub async fn play_answer(
    svc: Svc<'_>,
    play: Play<'_>,
    game_id: String,
    keep: bool,
) -> Result<(), String> {
    let play = play.inner().clone();
    off(move || play.answer(&GameId(game_id), keep)).await?;
    svc.games().sync_soon();
    Ok(())
}

// ----- The Saves card -----

#[tauri::command]
#[specta]
pub async fn saves_view(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
) -> Result<SavesView, String> {
    let id = id_of(&svc, &game_key)?;
    let play = play.inner().clone();
    off(move || play.saves(&id)).await
}

#[tauri::command]
#[specta]
pub async fn saves_set_on(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    on: bool,
) -> Result<SavesView, String> {
    svc.set_saves_on(&game_key, on).map_err(|e| e.to_string())?;
    svc.games().sync_soon();
    saves_view(svc, play, game_key).await
}

#[tauri::command]
#[specta]
pub async fn saves_copy_now(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
) -> Result<SavesView, String> {
    let id = id_of(&svc, &game_key)?;
    let play = play.inner().clone();
    off(move || play.copy_save_now(&id)).await
}

#[tauri::command]
#[specta]
pub async fn saves_bring_back(
    svc: Svc<'_>,
    play: Play<'_>,
    game_key: String,
    file: String,
) -> Result<SavesView, String> {
    let id = id_of(&svc, &game_key)?;
    let play = play.inner().clone();
    off(move || play.bring_back_save(&id, &file)).await
}
