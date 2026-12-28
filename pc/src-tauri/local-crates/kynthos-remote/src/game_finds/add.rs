//! Adding a discovered game in the background with live `discovery::progress` updates.

use crate::Shared;
use crate::game_finds::scan::{AddProgress, AddStep, DiscoveryService, FoundState};
use kynthos_apollo::ApolloService;
use kynthos_apollo::error::ApolloError;
use std::sync::Arc;
use std::time::Instant;
use tauri::{Emitter, Manager};
use tracing::warn;

#[derive(Debug, Clone)]
pub(crate) struct AddingEntry {
    pub(crate) progress: AddProgress,
    pub(crate) finished_at: Option<Instant>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AddStartError {
    NoHost,
    NotFound,
}

/// Translates an `ApolloError` into plain family-friendly words (never paths or technical details).
pub fn plain_add_error(err: &ApolloError) -> String {
    match err {
        ApolloError::Auth(_) | ApolloError::MissingCredential(_) => {
            "The streaming host needs to be set up first in Setup and health.".into()
        }
        ApolloError::Network(_) | ApolloError::Http(_, _) => {
            "Could not reach the streaming host. Check that it is running, then try again.".into()
        }
        ApolloError::Image(_) => "Could not download the cover picture, try again later.".into(),
        ApolloError::NotFound(_) => "Could not find that game in the library.".into(),
        ApolloError::NotMissing(message) => message.clone(),
        ApolloError::Io(_)
        | ApolloError::Json(_)
        | ApolloError::Keyring(_)
        | ApolloError::Other(_) => {
            "Could not add that game right now. Try again in a moment.".into()
        }
    }
}

fn set_progress(
    service: &DiscoveryService,
    id: &str,
    step: AddStep,
    message: String,
    game_key: Option<String>,
    finished_at: Option<Instant>,
) -> Option<AddProgress> {
    let mut inner = service.inner.lock().unwrap_or_else(|e| e.into_inner());
    let entry = inner.adding.iter_mut().find(|e| e.progress.id == id)?;
    entry.progress.step = step;
    entry.progress.message = message;
    if game_key.is_some() {
        entry.progress.game_key = game_key;
    }
    entry.finished_at = finished_at;
    Some(entry.progress.clone())
}

/// Starts adding pending find `id` in the background, emitting `discovery::updated` and
/// `discovery::progress`. Returns `NoHost` when no streaming host is ready, or `NotFound` when
/// `id` is not in the pending finds list.
pub async fn start_add(shared: &Shared, id: &str) -> Result<FoundState, AddStartError> {
    if !crate::setup_health::net::host_ready().await {
        return Err(AddStartError::NoHost);
    }

    #[allow(clippy::large_enum_variant)]
    enum Action {
        AlreadyInFlight(FoundState),
        Started {
            record: kynthos_catalog::GameRecord,
            title: String,
            progress: AddProgress,
            state: FoundState,
        },
    }

    let action =
        {
            let now = Instant::now();
            let mut inner = shared
                .game_finds
                .inner
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            DiscoveryService::prune_adding(&mut inner.adding, now);

            if inner.adding.iter().any(|e| {
                e.progress.id == id && matches!(e.progress.step, AddStep::Host | AddStep::Art)
            }) {
                Action::AlreadyInFlight(FoundState {
                    host_ready: true,
                    scanning: inner.scanning,
                    last_scan: inner.last_scan.clone(),
                    finds: inner.pending.iter().map(|p| p.find.clone()).collect(),
                    adding: inner.adding.iter().map(|a| a.progress.clone()).collect(),
                })
            } else {
                let pos = inner
                    .pending
                    .iter()
                    .position(|p| p.find.id == id)
                    .ok_or(AddStartError::NotFound)?;
                let pending = inner.pending.remove(pos);
                let title = pending.find.title.clone();
                let progress = AddProgress {
                    id: id.to_string(),
                    title: title.clone(),
                    step: AddStep::Host,
                    message: format!("Adding {title} to the streaming host."),
                    game_key: None,
                };
                inner.adding.retain(|e| e.progress.id != id);
                inner.adding.push(AddingEntry {
                    progress: progress.clone(),
                    finished_at: None,
                });
                let state = FoundState {
                    host_ready: true,
                    scanning: inner.scanning,
                    last_scan: inner.last_scan.clone(),
                    finds: inner.pending.iter().map(|p| p.find.clone()).collect(),
                    adding: inner.adding.iter().map(|a| a.progress.clone()).collect(),
                };
                Action::Started {
                    record: pending.record,
                    title,
                    progress,
                    state,
                }
            }
        };

    match action {
        Action::AlreadyInFlight(state) => Ok(state),
        Action::Started {
            record,
            title,
            progress,
            state,
        } => {
            let _ = shared.app.emit("discovery::updated", &state);
            let _ = shared.app.emit("discovery::progress", &progress);

            let shared_bg = shared.clone();
            let id_bg = id.to_string();
            tauri::async_runtime::spawn(async move {
                let Some(apollo) = shared_bg.app.try_state::<Arc<ApolloService>>() else {
                    if let Some(p) = set_progress(
                        &shared_bg.game_finds,
                        &id_bg,
                        AddStep::Failed,
                        "Kynthos is still starting. Try again in a moment.".into(),
                        None,
                        Some(Instant::now()),
                    ) {
                        let _ = shared_bg.app.emit("discovery::progress", &p);
                    }
                    return;
                };

                let res = apollo
                    .add_discovered(record, |step, message| {
                        // `ready` is emitted once we have `game_key` below.
                        let parsed = match step {
                            "art" => AddStep::Art,
                            _ => return,
                        };
                        if let Some(p) = set_progress(
                            &shared_bg.game_finds,
                            &id_bg,
                            parsed,
                            message.to_string(),
                            None,
                            None,
                        ) {
                            let _ = shared_bg.app.emit("discovery::progress", &p);
                        }
                    })
                    .await;

                match res {
                    Ok(game_key) => {
                        if let Some(p) = set_progress(
                            &shared_bg.game_finds,
                            &id_bg,
                            AddStep::Ready,
                            format!("{title} is ready in your library."),
                            Some(game_key),
                            Some(Instant::now()),
                        ) {
                            let _ = shared_bg.app.emit("discovery::progress", &p);
                        }
                    }
                    Err(err) => {
                        warn!("Discovery add failed for {title}: {err}");
                        if let Some(p) = set_progress(
                            &shared_bg.game_finds,
                            &id_bg,
                            AddStep::Failed,
                            plain_add_error(&err),
                            None,
                            Some(Instant::now()),
                        ) {
                            let _ = shared_bg.app.emit("discovery::progress", &p);
                        }
                    }
                }
            });

            Ok(state)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::game_finds::scan::ADD_RETENTION;
    use std::time::Duration;

    #[test]
    fn plain_add_errors_never_leak_paths_or_raw_errors() {
        let auth = plain_add_error(&ApolloError::MissingCredential("Apollo login"));
        assert!(auth.contains("Setup and health"));

        let io = plain_add_error(&ApolloError::Io(std::io::Error::other(
            r"C:\secret\path\fail",
        )));
        assert!(!io.contains("secret"));
        assert!(!io.contains("C:"));
    }

    #[test]
    fn finished_adding_entries_expire_after_two_minutes_while_active_stay() {
        let now = Instant::now();
        let mut entries = vec![
            AddingEntry {
                progress: AddProgress {
                    id: "in-flight".into(),
                    title: "A".into(),
                    step: AddStep::Art,
                    message: "art".into(),
                    game_key: None,
                },
                finished_at: None,
            },
            AddingEntry {
                progress: AddProgress {
                    id: "recent".into(),
                    title: "B".into(),
                    step: AddStep::Ready,
                    message: "ready".into(),
                    game_key: Some("b".into()),
                },
                finished_at: Some(now - Duration::from_secs(30)),
            },
            AddingEntry {
                progress: AddProgress {
                    id: "expired".into(),
                    title: "C".into(),
                    step: AddStep::Failed,
                    message: "failed".into(),
                    game_key: None,
                },
                finished_at: Some(now - ADD_RETENTION - Duration::from_secs(1)),
            },
        ];

        DiscoveryService::prune_adding(&mut entries, now);
        let ids: Vec<&str> = entries.iter().map(|e| e.progress.id.as_str()).collect();
        assert_eq!(ids, vec!["in-flight", "recent"]);
    }
}
