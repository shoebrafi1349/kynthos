//! Shared add flow for games discovered on this PC: restores any matching soft-deleted catalog
//! record (keeping its play history) or inserts a new one with virtual display enabled, uploads
//! the host cover, syncs to the streaming host, and fills in portrait and landscape art.

use crate::covers::{self, ArtShape};
use crate::credentials;
use crate::error::ApolloError;
use crate::game_edits::{HOST_COVER, set_art_choice};
use crate::service::ApolloService;
use crate::steam_art;
use crate::views;
use chrono::{DateTime, Utc};
use kynthos_catalog::{CatalogError, CatalogStore, GameId, GameRecord, Streaming, normalise_name};
use tracing::warn;

type Result<T> = std::result::Result<T, ApolloError>;

pub(crate) fn normalise_folder(folder: &str) -> String {
    folder
        .trim()
        .replace('/', "\\")
        .trim_end_matches('\\')
        .to_lowercase()
}

/// Finds a soft-deleted record matching `record` by store key, Steam app id, normalised install
/// folder, or normalised title.
pub(crate) fn find_matching_removed<'a>(
    record: &GameRecord,
    removed: &'a [GameRecord],
) -> Option<&'a GameRecord> {
    let record_keys: Vec<String> = record
        .keys
        .iter()
        .map(|k| k.trim().to_lowercase())
        .filter(|k| !k.is_empty())
        .collect();
    let record_folder = record
        .install
        .folder
        .as_deref()
        .map(normalise_folder)
        .filter(|f| !f.is_empty());
    let record_title = normalise_name(&record.title);

    removed
        .iter()
        .find(|d| {
            !record_keys.is_empty()
                && d.keys
                    .iter()
                    .any(|dk| record_keys.contains(&dk.trim().to_lowercase()))
        })
        .or_else(|| {
            record
                .steam_app_id
                .and_then(|app_id| removed.iter().find(|d| d.steam_app_id == Some(app_id)))
        })
        .or_else(|| {
            record_folder.as_ref().and_then(|rf| {
                removed.iter().find(|d| {
                    d.install
                        .folder
                        .as_deref()
                        .map(normalise_folder)
                        .is_some_and(|df| df == *rf)
                })
            })
        })
        .or_else(|| {
            (!record_title.is_empty()).then(|| {
                removed.iter().find(|d| {
                    normalise_name(&d.title) == record_title
                        || d.names.iter().any(|n| n == &record_title)
                })
            })?
        })
}

/// Restores a matching soft-deleted catalog record (keeping its play history) or inserts a new
/// record, with virtual display enabled and the optional host cover attached.
pub(crate) fn insert_or_restore_discovered(
    store: &mut CatalogStore,
    mut record: GameRecord,
    clean_title: &str,
    cover_file: Option<&str>,
    now: DateTime<Utc>,
) -> std::result::Result<GameId, CatalogError> {
    let title = if clean_title.trim().is_empty() {
        record.title.clone()
    } else {
        clean_title.trim().to_string()
    };
    record.title = title.clone();
    record.hidden = false;
    record.streaming = Streaming::default();
    if let Some(file) = cover_file {
        set_art_choice(&mut record, HOST_COVER, Some(file.to_string()), None);
    }

    let removed = store.removed()?;
    if let Some(deleted) = find_matching_removed(&record, &removed).cloned() {
        store.restore(&deleted.id, now)?;
        let stored = store.modify(&deleted.id, now, |r| {
            r.title = title.clone();
            r.hidden = false;
            r.install = record.install.clone();
            r.streaming.virtual_display = true;
            r.steam_app_id = r.steam_app_id.or(record.steam_app_id);
            for k in &record.keys {
                if !r
                    .keys
                    .iter()
                    .any(|existing| existing.eq_ignore_ascii_case(k))
                {
                    r.keys.push(k.clone());
                }
            }
            if let Some(file) = cover_file {
                set_art_choice(r, HOST_COVER, Some(file.to_string()), None);
            }
            Ok(())
        })?;
        return Ok(stored.id);
    }

    let stored = store.insert(&record, now)?;
    Ok(stored.id)
}

impl ApolloService {
    /// Adds a discovered game to the streaming host (virtual display on) and the catalog, fetches
    /// portrait and landscape art, and reports progress (`host` -> `art` -> `ready`).
    pub async fn add_discovered(
        &self,
        record: GameRecord,
        progress: impl Fn(&str, &str),
    ) -> Result<String> {
        let cleaned = covers::clean_title(&record.title);
        let title = if cleaned.trim().is_empty() {
            record.title.clone()
        } else {
            cleaned
        };

        progress("host", &format!("Adding {title} to the streaming host."));
        let client = self.client().await?;
        // Verify the streaming host is actually answering before modifying the catalog.
        client.apps().await?;

        let cover_hint = if credentials::steamgriddb_key().is_err() {
            if let Some(app_id) = record.steam_app_id {
                steam_art::verified_url(u64::from(app_id), ArtShape::Portrait).await
            } else {
                None
            }
        } else {
            None
        };

        let cover_key = views::game_key(&record);
        let cover = self
            .upload_cover(&client, &cover_key, &title, cover_hint.as_deref())
            .await
            .unwrap_or_else(|e| {
                warn!("Cover skipped for {title}: {e}");
                None
            });

        let now = Utc::now();
        let id = {
            let mut store = self.games.lock();
            insert_or_restore_discovered(&mut store, record, &title, cover.as_deref(), now)
                .map_err(|e| ApolloError::Other(e.to_string()))?
        };
        self.games.changed();

        if let Err(e) = self.sync_host_once().await {
            warn!("{title} is in the catalog; its host entry follows at the next sync: {e}");
        }

        let rec = self
            .game_by_id(&id)?
            .ok_or_else(|| ApolloError::NotFound(title.clone()))?;
        let game_key = views::game_key(&rec);

        progress("art", &format!("Fetching cover and banner for {title}."));
        for shape in [ArtShape::Portrait, ArtShape::Landscape] {
            let got = self.art_url(&game_key, shape).await;
            if matches!(got, Ok(None))
                && let Some(app_id) = rec.steam_app_id
                && let Some(url) = steam_art::verified_url(u64::from(app_id), shape).await
                && let Err(e) = self.catalog_set_art_auto(&game_key, shape.name(), &url)
            {
                warn!("Could not remember Steam art for {game_key}: {e}");
            }
        }

        progress("ready", &format!("{title} is ready in your library."));
        Ok(game_key)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use kynthos_catalog::{Kind, Place, Source};

    fn sample(title: &str, key: &str, folder: &str, steam_app_id: Option<u32>) -> GameRecord {
        let mut r = GameRecord::draft(title, Kind::Game, Source::Steam, Utc::now());
        if !key.is_empty() {
            r.keys.push(key.into());
        }
        if !folder.is_empty() {
            r.install.folder = Some(folder.into());
        }
        r.steam_app_id = steam_app_id;
        r
    }

    #[test]
    fn matches_removed_by_store_key_steam_id_folder_or_title() {
        let removed = vec![
            sample(
                "Cyberpunk 2077",
                "steam:1091500",
                r"D:\Steam\Cyberpunk",
                Some(1091500),
            ),
            sample("Hades", "epic:hades", r"D:\Epic\Hades", None),
        ];

        // Store key match even if title/folder changed.
        let by_key = sample("CP2077", "steam:1091500", r"E:\Moved", None);
        assert_eq!(
            find_matching_removed(&by_key, &removed).map(|r| r.title.as_str()),
            Some("Cyberpunk 2077")
        );

        // Steam app id match.
        let by_steam_id = sample("CP", "other:1", r"E:\Moved", Some(1091500));
        assert_eq!(
            find_matching_removed(&by_steam_id, &removed).map(|r| r.title.as_str()),
            Some("Cyberpunk 2077")
        );

        // Normalised folder match.
        let by_folder = sample("Hades II", "folder:x", "d:/epic/hades/", None);
        assert_eq!(
            find_matching_removed(&by_folder, &removed).map(|r| r.title.as_str()),
            Some("Hades")
        );

        // Normalised title match.
        let by_title = sample("  HADES ", "folder:other", r"E:\Elsewhere", None);
        assert_eq!(
            find_matching_removed(&by_title, &removed).map(|r| r.title.as_str()),
            Some("Hades")
        );

        // No match.
        let none = sample("Celeste", "steam:504230", r"D:\Games\Celeste", Some(504230));
        assert!(find_matching_removed(&none, &removed).is_none());
    }

    #[test]
    fn restoring_soft_deleted_record_keeps_play_history_and_turns_on_virtual_display() {
        let mut store = CatalogStore::open_in_memory().unwrap();
        let now = Utc::now();

        let mut orig = sample("Hades", "epic:hades", r"D:\Epic\Hades", None);
        orig.streaming.virtual_display = false;
        let stored = store.insert(&orig, now).unwrap();
        store
            .record_play(
                &stored.id,
                &Place::Stream("Phone".into()),
                None,
                now - chrono::Duration::hours(2),
                now - chrono::Duration::hours(1),
            )
            .unwrap();
        store.remove(&stored.id, now).unwrap();
        assert!(store.list(&Default::default()).unwrap().is_empty());

        let mut rediscovered = sample("Hades", "epic:hades", r"D:\Epic\Hades", None);
        rediscovered.install.program = Some(r"D:\Epic\Hades\Hades.exe".into());
        let restored_id =
            insert_or_restore_discovered(&mut store, rediscovered, "Hades", None, now).unwrap();

        assert_eq!(restored_id, stored.id);
        let restored = store.get(&restored_id).unwrap().unwrap();
        assert!(restored.streaming.virtual_display);
        assert_eq!(
            restored.install.program.as_deref(),
            Some(r"D:\Epic\Hades\Hades.exe")
        );
        assert_eq!(store.plays(&restored_id).unwrap().len(), 1);
    }

    #[test]
    fn inserting_new_record_turns_on_virtual_display() {
        let mut store = CatalogStore::open_in_memory().unwrap();
        let now = Utc::now();
        let mut rec = sample("Celeste", "steam:504230", r"D:\Steam\Celeste", Some(504230));
        rec.streaming.virtual_display = false;
        let id = insert_or_restore_discovered(&mut store, rec, "Celeste", None, now).unwrap();
        let stored = store.get(&id).unwrap().unwrap();
        assert!(stored.streaming.virtual_display);
    }
}
