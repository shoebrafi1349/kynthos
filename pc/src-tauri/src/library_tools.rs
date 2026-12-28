//! Tauri commands and bulk-apply logic for Library tools (collections, stream quality, launch flags).

use std::collections::{HashMap, HashSet};
use std::sync::Arc;

use chrono::{DateTime, Utc};
use kynthos_apollo::ApolloService;
use kynthos_apollo::views;
use kynthos_catalog::{CatalogStore, GameId, ListFilter, normalise_stream_profile};
use kynthos_remote::Shared;
use kynthos_remote::hw_settings::HwSettings;
use kynthos_remote::lights::{apply_bulk_light_mode, op_games_bulk_set};
use serde::Serialize;
use specta::{Type, specta};
use tauri::{AppHandle, Emitter, State};

const LIBRARY_CHANGED_EVENT: &str = "library::changed";

/// A collection with its count and member game keys for the PC Play page and Game page.
#[derive(Debug, Clone, Serialize, Type)]
pub struct CollectionView {
    pub id: String,
    pub name: String,
    pub color: String,
    pub show_on_phone: bool,
    pub sort: i64,
    pub count: u32,
    pub game_keys: Vec<String>,
}

/// Catalog-owned per-game metadata shown on the Game page.
#[derive(Debug, Clone, Serialize, Type)]
pub struct GameLibraryMeta {
    pub stream_profile: Option<String>,
    pub arguments: String,
    pub collections: Vec<String>,
}

fn emit_library_changed(app: &AppHandle) {
    let _ = app.emit(LIBRARY_CHANGED_EVENT, serde_json::json!({}));
}

fn build_collection_views(store: &CatalogStore) -> Result<Vec<CollectionView>, String> {
    let collections = store.list_collections().map_err(|e| e.to_string())?;
    let records = store
        .list(&ListFilter {
            kind: None,
            include_hidden: true,
        })
        .map_err(|e| e.to_string())?;
    let key_by_id: HashMap<String, String> = records
        .iter()
        .map(|r| (r.id.as_str().to_string(), views::game_key(r)))
        .collect();
    let memberships = store.all_memberships().map_err(|e| e.to_string())?;

    let mut keys_by_coll: HashMap<String, Vec<String>> = HashMap::new();
    for (game_id, coll_ids) in memberships {
        if let Some(key) = key_by_id.get(&game_id) {
            for cid in coll_ids {
                keys_by_coll.entry(cid).or_default().push(key.clone());
            }
        }
    }

    Ok(collections
        .into_iter()
        .map(|c| {
            let game_keys = keys_by_coll.remove(&c.id).unwrap_or_default();
            CollectionView {
                id: c.id,
                name: c.name,
                color: c.color,
                show_on_phone: c.show_on_phone,
                sort: c.sort,
                count: c.count,
                game_keys,
            }
        })
        .collect())
}

fn resolve_game(store: &CatalogStore, id_or_key: &str) -> Result<(GameId, String), String> {
    let rec = views::resolve_any(store, id_or_key)
        .map_err(|e| e.to_string())?
        .ok_or_else(|| format!("No game found for {id_or_key}"))?;
    Ok((rec.id.clone(), views::game_key(&rec)))
}

#[tauri::command]
#[specta]
pub async fn collections_list(
    svc: State<'_, Arc<ApolloService>>,
) -> Result<Vec<CollectionView>, String> {
    let store = svc.games().store();
    let guard = store.lock().unwrap_or_else(|e| e.into_inner());
    build_collection_views(&guard)
}

#[tauri::command]
#[specta]
pub async fn collection_create(
    app: AppHandle,
    svc: State<'_, Arc<ApolloService>>,
    name: String,
    color: String,
) -> Result<CollectionView, String> {
    let created = {
        let store = svc.games().store();
        let mut guard = store.lock().unwrap_or_else(|e| e.into_inner());
        guard
            .create_collection(&name, &color, Utc::now())
            .map_err(|e| e.to_string())?
    };
    emit_library_changed(&app);
    Ok(CollectionView {
        id: created.id,
        name: created.name,
        color: created.color,
        show_on_phone: created.show_on_phone,
        sort: created.sort,
        count: created.count,
        game_keys: Vec::new(),
    })
}

#[tauri::command]
#[specta]
pub async fn collection_update(
    app: AppHandle,
    svc: State<'_, Arc<ApolloService>>,
    id: String,
    name: Option<String>,
    color: Option<String>,
    show_on_phone: Option<bool>,
) -> Result<CollectionView, String> {
    let view = {
        let store = svc.games().store();
        let mut guard = store.lock().unwrap_or_else(|e| e.into_inner());
        let updated = guard
            .update_collection(&id, name.as_deref(), color.as_deref(), show_on_phone)
            .map_err(|e| e.to_string())?;
        build_collection_views(&guard)?
            .into_iter()
            .find(|c| c.id == updated.id)
            .ok_or_else(|| "Collection not found after update".to_string())?
    };
    emit_library_changed(&app);
    Ok(view)
}

#[tauri::command]
#[specta]
pub async fn collection_delete(
    app: AppHandle,
    svc: State<'_, Arc<ApolloService>>,
    id: String,
) -> Result<(), String> {
    {
        let store = svc.games().store();
        let mut guard = store.lock().unwrap_or_else(|e| e.into_inner());
        guard.delete_collection(&id).map_err(|e| e.to_string())?;
    }
    emit_library_changed(&app);
    Ok(())
}

#[tauri::command]
#[specta]
pub async fn collection_set_games(
    app: AppHandle,
    svc: State<'_, Arc<ApolloService>>,
    id: String,
    game_ids: Vec<String>,
) -> Result<(), String> {
    {
        let store = svc.games().store();
        let mut guard = store.lock().unwrap_or_else(|e| e.into_inner());
        let mut resolved = Vec::with_capacity(game_ids.len());
        for raw in &game_ids {
            let (gid, _) = resolve_game(&guard, raw)?;
            resolved.push(gid);
        }
        guard
            .set_collection_games(&id, &resolved)
            .map_err(|e| e.to_string())?;
    }
    emit_library_changed(&app);
    Ok(())
}

#[tauri::command]
#[specta]
pub async fn game_set_collections(
    app: AppHandle,
    svc: State<'_, Arc<ApolloService>>,
    game_id: String,
    collection_ids: Vec<String>,
) -> Result<(), String> {
    {
        let store = svc.games().store();
        let mut guard = store.lock().unwrap_or_else(|e| e.into_inner());
        let (gid, _) = resolve_game(&guard, &game_id)?;
        guard
            .set_game_collections(&gid, &collection_ids)
            .map_err(|e| e.to_string())?;
    }
    emit_library_changed(&app);
    Ok(())
}

#[tauri::command]
#[specta]
pub async fn game_library_meta(
    svc: State<'_, Arc<ApolloService>>,
    game_id: String,
) -> Result<GameLibraryMeta, String> {
    let (stream_profile, arguments, collections) =
        svc.game_library_meta(&game_id).map_err(|e| e.to_string())?;
    Ok(GameLibraryMeta {
        stream_profile,
        arguments,
        collections,
    })
}

#[tauri::command]
#[specta]
pub async fn game_set_stream_profile(
    app: AppHandle,
    svc: State<'_, Arc<ApolloService>>,
    game_id: String,
    stream_profile: Option<String>,
) -> Result<Option<String>, String> {
    let saved = svc
        .set_stream_profile(&game_id, stream_profile.as_deref())
        .map_err(|e| e.to_string())?;
    emit_library_changed(&app);
    Ok(saved)
}

#[tauri::command]
#[specta]
pub async fn game_set_arguments(
    app: AppHandle,
    svc: State<'_, Arc<ApolloService>>,
    game_id: String,
    flags: String,
) -> Result<String, String> {
    let saved = svc
        .set_launch_arguments(&game_id, &flags)
        .map_err(|e| e.to_string())?;
    emit_library_changed(&app);
    Ok(saved)
}

/// Pure validated inputs for bulk-applying changes across selected games.
#[derive(Debug, Clone, Default)]
pub struct BulkApplyInput {
    pub game_ids: Vec<String>,
    pub resolution_boost: Option<u16>,
    pub stream_profile: Option<String>,
    pub light_mode: Option<String>,
    pub add_collection: Option<String>,
    pub remove_collection: Option<String>,
}

/// Outcome of the catalog portion of a bulk apply.
#[derive(Debug, Clone, Default)]
pub struct CatalogBulkOutcome {
    pub resolved_keys: Vec<String>,
    pub changed_keys: HashSet<String>,
    pub catalog_changed: bool,
}

fn validate_boost(boost: Option<u16>) -> Result<Option<u16>, String> {
    if let Some(b) = boost
        && !kynthos_apollo::service::RESOLUTION_BOOSTS.contains(&u64::from(b))
    {
        return Err(format!(
            "Resolution boost must be one of {:?}.",
            kynthos_apollo::service::RESOLUTION_BOOSTS
        ));
    }
    Ok(boost)
}

/// Applies catalog edits (resolution boost, stream profile, collection add/remove) using
/// `CatalogStore::modify` for rev-safety.
pub fn apply_bulk_catalog(
    store: &mut CatalogStore,
    input: &BulkApplyInput,
    now: DateTime<Utc>,
) -> Result<CatalogBulkOutcome, String> {
    let boost = validate_boost(input.resolution_boost)?;
    let parsed_profile = match input.stream_profile.as_deref() {
        None => None,
        Some(raw) => Some(normalise_stream_profile(Some(raw))?),
    };
    let add_coll = input
        .add_collection
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    let rem_coll = input
        .remove_collection
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);

    let mut seen_ids = HashSet::new();
    let mut resolved = Vec::new();
    for raw in &input.game_ids {
        let (gid, gkey) = resolve_game(store, raw)?;
        if seen_ids.insert(gid.clone()) {
            resolved.push((gid, gkey));
        }
    }

    let mut outcome = CatalogBulkOutcome {
        resolved_keys: resolved.iter().map(|(_, k)| k.clone()).collect(),
        changed_keys: HashSet::new(),
        catalog_changed: false,
    };

    for (gid, gkey) in &resolved {
        let mut this_changed = false;
        if boost.is_some() || parsed_profile.is_some() {
            let mut record_mutated = false;
            store
                .modify(gid, now, |r| {
                    if let Some(b) = boost
                        && r.streaming.resolution_boost != b
                    {
                        r.streaming.resolution_boost = b;
                        record_mutated = true;
                    }
                    if let Some(ref sp) = parsed_profile
                        && &r.streaming.stream_profile != sp
                    {
                        r.streaming.stream_profile = sp.clone();
                        record_mutated = true;
                    }
                    Ok(())
                })
                .map_err(|e| e.to_string())?;
            if record_mutated {
                this_changed = true;
            }
        }
        if let Some(cid) = &add_coll
            && store
                .add_game_to_collection(cid, gid)
                .map_err(|e| e.to_string())?
        {
            this_changed = true;
        }
        if let Some(cid) = &rem_coll
            && store
                .remove_game_from_collection(cid, gid)
                .map_err(|e| e.to_string())?
        {
            this_changed = true;
        }
        if this_changed {
            outcome.changed_keys.insert(gkey.clone());
            outcome.catalog_changed = true;
        }
    }

    Ok(outcome)
}

/// Pure bulk apply over both catalog and lights settings (for unit tests).
pub fn apply_bulk_all(
    store: &mut CatalogStore,
    hw: &mut HwSettings,
    input: &BulkApplyInput,
    now: DateTime<Utc>,
) -> Result<u32, String> {
    let mut cat = apply_bulk_catalog(store, input, now)?;
    if let Some(mode) = input
        .light_mode
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        let light_changed =
            apply_bulk_light_mode(hw, &cat.resolved_keys, mode).map_err(|e| e.message())?;
        for k in light_changed {
            cat.changed_keys.insert(k);
        }
    }
    Ok(u32::try_from(cat.changed_keys.len()).unwrap_or(u32::MAX))
}

#[tauri::command]
#[specta]
#[allow(clippy::too_many_arguments)]
pub async fn library_bulk_apply(
    app: AppHandle,
    svc: State<'_, Arc<ApolloService>>,
    shared: State<'_, Shared>,
    game_ids: Vec<String>,
    resolution_boost: Option<u16>,
    stream_profile: Option<String>,
    light_mode: Option<String>,
    add_collection: Option<String>,
    remove_collection: Option<String>,
) -> Result<u32, String> {
    if game_ids.is_empty() {
        return Ok(0);
    }
    let input = BulkApplyInput {
        game_ids,
        resolution_boost,
        stream_profile,
        light_mode,
        add_collection,
        remove_collection,
    };

    let mut cat = {
        let store = svc.games().store();
        let mut guard = store.lock().unwrap_or_else(|e| e.into_inner());
        apply_bulk_catalog(&mut guard, &input, Utc::now())?
    };

    if let Some(mode) = input
        .light_mode
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        let light_changed = op_games_bulk_set(Some(shared.inner()), &cat.resolved_keys, mode)
            .await
            .map_err(|e| e.message())?;
        for k in light_changed {
            cat.changed_keys.insert(k);
        }
    }

    if cat.catalog_changed {
        svc.games().changed();
    }
    if !cat.changed_keys.is_empty() {
        emit_library_changed(&app);
    }

    Ok(u32::try_from(cat.changed_keys.len()).unwrap_or(u32::MAX))
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::TimeZone;
    use kynthos_catalog::{GameRecord, Kind, Source};
    use kynthos_remote::lights::model::GameLightMode;

    fn t(m: u32) -> DateTime<Utc> {
        Utc.with_ymd_and_hms(2026, 12, 18, 12, m, 0).unwrap()
    }

    fn insert_game(store: &mut CatalogStore, title: &str, key: &str) -> GameRecord {
        let mut g = GameRecord::draft(title, Kind::Game, Source::Manual, t(0));
        g.keys = vec![key.to_string()];
        g.install.program = Some(format!(r"D:\Games\{title}\game.exe"));
        g.streaming.host_app_uuid = Some(format!("UUID-{title}"));
        store.insert(&g, t(0)).unwrap()
    }

    #[test]
    fn bulk_apply_updates_catalog_lights_and_collections_and_counts_changed_games() {
        let mut store = CatalogStore::open_in_memory().unwrap();
        let mut hw = HwSettings::default();

        let g1 = insert_game(&mut store, "Elden Ring", "k-er");
        let g2 = insert_game(&mut store, "Sekiro", "k-sek");
        let g3 = insert_game(&mut store, "Hades", "k-had");

        let coop = store.create_collection("Co-op", "#4cd6a0", t(1)).unwrap();
        let backlog = store.create_collection("Backlog", "#7dd3fc", t(2)).unwrap();
        store
            .set_collection_games(&backlog.id, &[g1.id.clone(), g2.id.clone()])
            .unwrap();

        let changed = apply_bulk_all(
            &mut store,
            &mut hw,
            &BulkApplyInput {
                game_ids: vec!["k-er".into(), g2.id.as_str().to_string()],
                resolution_boost: Some(150),
                stream_profile: Some("good".into()),
                light_mode: Some("off".into()),
                add_collection: Some(coop.id.clone()),
                remove_collection: Some(backlog.id.clone()),
            },
            t(3),
        )
        .unwrap();
        assert_eq!(changed, 2);

        let r1 = store.get(&g1.id).unwrap().unwrap();
        let r2 = store.get(&g2.id).unwrap().unwrap();
        let r3 = store.get(&g3.id).unwrap().unwrap();

        assert_eq!(r1.streaming.resolution_boost, 150);
        assert_eq!(r1.streaming.stream_profile.as_deref(), Some("good"));
        assert_eq!(r1.rev, 2);
        assert_eq!(r2.streaming.resolution_boost, 150);
        assert_eq!(r2.streaming.stream_profile.as_deref(), Some("good"));
        assert_eq!(r3.streaming.resolution_boost, 100);
        assert_eq!(r3.streaming.stream_profile, None);

        assert_eq!(store.memberships_of(&g1.id).unwrap(), vec![coop.id.clone()]);
        assert_eq!(store.memberships_of(&g2.id).unwrap(), vec![coop.id.clone()]);
        // Light choices are kept under the key every screen knows the game by.
        assert_eq!(
            hw.game_prefs["apollo:UUID-Elden Ring"].mode,
            GameLightMode::Off
        );
        assert_eq!(hw.game_prefs["apollo:UUID-Sekiro"].mode, GameLightMode::Off);
        assert!(!hw.game_prefs.contains_key("apollo:UUID-Hades"));

        // "phone" clears stream_profile only on games that have one set; g3 stays unchanged.
        let cleared = apply_bulk_all(
            &mut store,
            &mut hw,
            &BulkApplyInput {
                game_ids: vec!["k-er".into(), "k-had".into()],
                stream_profile: Some("phone".into()),
                ..Default::default()
            },
            t(4),
        )
        .unwrap();
        assert_eq!(cleared, 1);
        assert_eq!(
            store.get(&g1.id).unwrap().unwrap().streaming.stream_profile,
            None
        );

        // Applying identical settings changes 0 games.
        let noop = apply_bulk_all(
            &mut store,
            &mut hw,
            &BulkApplyInput {
                game_ids: vec!["k-had".into()],
                resolution_boost: Some(100),
                stream_profile: Some("phone".into()),
                light_mode: Some("auto".into()),
                ..Default::default()
            },
            t(5),
        )
        .unwrap();
        assert_eq!(noop, 0);
    }

    #[test]
    fn bulk_apply_rejects_invalid_boost_profile_or_light_mode_without_partial_writes() {
        let mut store = CatalogStore::open_in_memory().unwrap();
        let mut hw = HwSettings::default();
        let g1 = insert_game(&mut store, "Elden Ring", "k-er");

        assert!(
            apply_bulk_all(
                &mut store,
                &mut hw,
                &BulkApplyInput {
                    game_ids: vec!["k-er".into()],
                    resolution_boost: Some(125),
                    ..Default::default()
                },
                t(1),
            )
            .is_err()
        );

        assert!(
            apply_bulk_all(
                &mut store,
                &mut hw,
                &BulkApplyInput {
                    game_ids: vec!["k-er".into()],
                    stream_profile: Some("ultra".into()),
                    ..Default::default()
                },
                t(1),
            )
            .is_err()
        );

        assert!(
            apply_bulk_all(
                &mut store,
                &mut hw,
                &BulkApplyInput {
                    game_ids: vec!["k-er".into()],
                    light_mode: Some("profile:nope".into()),
                    ..Default::default()
                },
                t(1),
            )
            .is_err()
        );

        let r1 = store.get(&g1.id).unwrap().unwrap();
        assert_eq!(r1.streaming.resolution_boost, 100);
        assert_eq!(r1.rev, 1);
    }
}
