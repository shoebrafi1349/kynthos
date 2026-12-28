//! The old link and library types as views of catalog records (docs/architecture/game-catalog.md, 5b), so the
//! phone and TV routes and the PC commands keep their answers while the catalog holds the data.

use crate::crop::ArtCrop;
use crate::links::{AppLink, SyncedFields};
use crate::profile::{LandscapeSettings, Orientation as OldOrientation};
use kynthos_catalog::command::unquote;
use kynthos_catalog::{CatalogStore, GameId, GameRecord, Orientation, Result};
use serde_json::Value;
use std::collections::HashMap;

/// The prefix of a game key that names a catalog record directly (a game with no older identity).
pub const ID_KEY: &str = "id:";

/// The key the phone, TV and PC know a game by: its download page, else `apollo:<host id>`, else its first older
/// key, else `id:<GameId>`.
pub fn game_key(rec: &GameRecord) -> String {
    if let Some(href) = &rec.post_url
        && rec.keys.iter().any(|k| k.eq_ignore_ascii_case(href))
    {
        return href.clone();
    }
    if let Some(k) = rec.keys.iter().find(|k| k.starts_with("http")) {
        return k.clone();
    }
    if let Some(uuid) = &rec.streaming.host_app_uuid {
        let key = format!("apollo:{uuid}");
        if let Some(k) = rec.keys.iter().find(|k| k.eq_ignore_ascii_case(&key)) {
            return k.clone();
        }
        return key;
    }
    rec.keys
        .first()
        .cloned()
        .unwrap_or_else(|| format!("{ID_KEY}{}", rec.id))
}

/// The record a game key names: an older key, a download page, `apollo:<host id>` or `id:<GameId>`.
pub fn resolve(store: &CatalogStore, key: &str) -> Result<Option<GameRecord>> {
    let key = key.trim();
    if let Some(id) = key.strip_prefix(ID_KEY) {
        return store.get(&GameId(id.to_string()));
    }
    if let Some(r) = store.find_by_key(key)? {
        return Ok(Some(r));
    }
    if key.starts_with("http")
        && let Some(r) = store.find_by_post(key)?
    {
        return Ok(Some(r));
    }
    if let Some(uuid) = key.strip_prefix("apollo:") {
        return store.find_by_host_app(uuid);
    }
    Ok(None)
}

/// Finds a record by any game key (`id:<GameId>`, download page address, `apollo:<uuid>`, key) or raw `GameId`.
pub fn resolve_any(store: &CatalogStore, id_or_key: &str) -> Result<Option<GameRecord>> {
    if let Some(found) = resolve(store, id_or_key)? {
        return Ok(Some(found));
    }
    let trimmed = id_or_key.trim();
    if trimmed.is_empty() {
        return Ok(None);
    }
    store.get(&GameId(trimmed.to_string()))
}

/// Whether a record shows in the library lists: it has a host entry, something to start, and is not hidden.
pub fn listed(rec: &GameRecord) -> bool {
    !rec.hidden
        && rec.streaming.host_app_uuid.is_some()
        && (rec.install.program.is_some() || rec.install.emulator.is_some())
}

fn old_shape(o: Orientation) -> OldOrientation {
    match o {
        Orientation::Landscape => OldOrientation::Landscape,
        Orientation::Portrait => OldOrientation::Portrait,
    }
}

/// The host entry's fields as Kynthos last saw them; built from the record when the host's copy is unknown.
fn synced_fields(rec: &GameRecord, host_app: Option<&Value>) -> SyncedFields {
    if let Some(app) = host_app {
        return SyncedFields::read(app);
    }
    let desired = crate::host_sync::desired_entry(rec, None, &Default::default()).ok();
    SyncedFields {
        name: rec.title.clone(),
        cmd: desired
            .as_ref()
            .and_then(|d| d.get("cmd").and_then(Value::as_str))
            .unwrap_or_default()
            .to_string(),
        working_dir: rec
            .install
            .working_folder
            .as_deref()
            .map(|w| format!("\"{}\"", unquote(w)))
            .unwrap_or_default(),
        image_path: String::new(),
    }
}

/// The old link for a record, with the host's entry when Kynthos has seen it.
pub fn link_view(rec: &GameRecord, host_app: Option<&Value>) -> AppLink {
    let mut art = HashMap::new();
    let mut art_auto = HashMap::new();
    let mut crops = HashMap::new();
    let studio = crate::game_edits::read_studio_prefs(rec);
    // The desktop is no game: an old name match gave it another program's logo. Only chosen pictures count.
    let desktop = crate::screen_guard::is_desktop(&rec.title);
    for a in &rec.art {
        if a.shape == crate::game_edits::ART_STUDIO {
            continue;
        }
        if let Some(c) = &a.chosen {
            art.insert(a.shape.clone(), c.clone());
        }
        if let Some(c) = a.auto.as_ref().filter(|_| !desktop) {
            art_auto.insert(a.shape.clone(), c.clone());
        }
        if let Some(crop) = a
            .crop
            .as_ref()
            .and_then(|v| serde_json::from_value::<ArtCrop>(v.clone()).ok())
        {
            crops.insert(a.shape.clone(), crop);
        }
    }
    AppLink {
        art,
        art_auto,
        crops,
        focus: studio.focus,
        logo_style: studio.logo_style,
        apollo_uuid: rec.streaming.host_app_uuid.clone().unwrap_or_default(),
        game_key: game_key(rec),
        title: rec.title.clone(),
        display_name: rec.streaming.display_name.clone(),
        sgdb_game_id: rec.streaming.sgdb_game_id,
        orientation: old_shape(rec.streaming.orientation),
        landscape: LandscapeSettings {
            virtual_display: rec.streaming.virtual_display,
            scale_factor: u64::from(rec.streaming.resolution_boost),
        },
        last_synced: synced_fields(rec, host_app),
    }
}

/// Host entries by upper-case id, for `link_view`.
pub fn host_index(apps: &[Value]) -> HashMap<String, Value> {
    apps.iter()
        .filter_map(|a| crate::client::app_uuid(a).map(|u| (u.trim().to_uppercase(), a.clone())))
        .collect()
}

/// The host entry of a record, from an index made by `host_index`.
pub fn host_app_of<'a>(rec: &GameRecord, index: &'a HashMap<String, Value>) -> Option<&'a Value> {
    rec.streaming
        .host_app_uuid
        .as_deref()
        .and_then(|u| index.get(&u.trim().to_uppercase()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::Utc;
    use kynthos_catalog::{Art, Kind, Source};
    use serde_json::json;

    fn rec() -> GameRecord {
        let mut r = GameRecord::draft("Palworld", Kind::Game, Source::Repack, Utc::now());
        r.post_url = Some("https://repacks.example/palworld/".into());
        r.keys = vec![
            "https://repacks.example/palworld/".into(),
            "apollo:F8376A95".into(),
        ];
        r.streaming.host_app_uuid = Some("F8376A95".into());
        r.install.program = Some(r"D:\Games\Palworld\Palworld.exe".into());
        r
    }

    #[test]
    fn the_key_is_the_post_then_the_host_entry_then_the_id() {
        assert_eq!(game_key(&rec()), "https://repacks.example/palworld/");
        let mut host_only = rec();
        host_only.post_url = None;
        host_only.keys = vec!["apollo:F8376A95".into()];
        assert_eq!(game_key(&host_only), "apollo:F8376A95");
        let mut bare = rec();
        bare.post_url = None;
        bare.keys.clear();
        bare.streaming.host_app_uuid = None;
        assert_eq!(game_key(&bare), format!("id:{}", bare.id));
    }

    #[test]
    fn every_old_key_finds_the_record() {
        let mut s = CatalogStore::open_in_memory().unwrap();
        let r = s.insert(&rec(), Utc::now()).unwrap();
        for key in [
            "https://repacks.example/palworld/",
            "http://Repacks.Example/palworld",
            "apollo:F8376A95",
            &format!("id:{}", r.id),
        ] {
            assert_eq!(
                resolve(&s, key).unwrap().map(|g| g.id),
                Some(r.id.clone()),
                "{key}"
            );
        }
        assert!(resolve(&s, "apollo:NOPE").unwrap().is_none());
    }

    #[test]
    fn the_desktop_shows_only_pictures_chosen_for_it() {
        let mut r = rec();
        r.title = "Windows Desktop".into();
        r.art = vec![Art {
            shape: "hero".into(),
            chosen: Some("mine.png".into()),
            auto: Some("auto.png".into()),
            crop: None,
        }];
        let l = link_view(&r, None);
        assert_eq!(l.art["hero"], "mine.png");
        assert!(l.art_auto.is_empty());
    }

    #[test]
    fn a_link_view_carries_art_crops_shape_and_the_hosts_fields() {
        let mut r = rec();
        r.streaming.orientation = Orientation::Portrait;
        r.streaming.resolution_boost = 130;
        r.art = vec![Art {
            shape: "portrait".into(),
            chosen: Some("mine.png".into()),
            auto: Some("auto.png".into()),
            crop: Some(json!({"url": "mine.png", "x": 0.1, "y": 0.0, "w": 0.8, "h": 1.0})),
        }];
        let host = json!({"uuid": "F8376A95", "name": "Palworld", "cmd": "\"D:\\Games\\Palworld\\Palworld.exe\"",
                          "working-dir": "\"D:\\Games\\Palworld\"", "image-path": "C:\\covers\\pal.png"});
        let l = link_view(&r, Some(&host));
        assert_eq!(l.game_key, "https://repacks.example/palworld/");
        assert_eq!(l.apollo_uuid, "F8376A95");
        assert_eq!(l.art["portrait"], "mine.png");
        assert_eq!(l.art_auto["portrait"], "auto.png");
        assert_eq!(l.crops["portrait"].x, 0.1);
        assert_eq!(l.orientation, OldOrientation::Portrait);
        assert_eq!(l.landscape.scale_factor, 130);
        assert_eq!(l.last_synced.image_path, r"C:\covers\pal.png");
        let without_host = link_view(&r, None);
        assert_eq!(
            without_host.last_synced.cmd,
            r#""D:\Games\Palworld\Palworld.exe""#
        );
    }

    #[test]
    fn a_display_name_never_reaches_the_host_entry() {
        let mut r = rec();
        r.title = "Windows Desktop".into();
        r.streaming.display_name = Some("My PC".into());
        let l = link_view(&r, None);
        assert_eq!(l.title, "Windows Desktop");
        assert_eq!(l.display_name.as_deref(), Some("My PC"));
        let entry = crate::host_sync::desired_entry(&r, None, &Default::default()).unwrap();
        assert_eq!(entry["name"], json!("Windows Desktop"));
        let existing = json!({"uuid": "F8376A95", "name": "Windows Desktop"});
        let entry =
            crate::host_sync::desired_entry(&r, Some(&existing), &Default::default()).unwrap();
        assert_eq!(entry["name"], json!("Windows Desktop"));
    }

    #[test]
    fn hidden_games_and_entries_without_a_program_are_not_listed() {
        let mut r = rec();
        assert!(listed(&r));
        r.hidden = true;
        assert!(!listed(&r));
        let mut desktop = rec();
        desktop.install.program = None;
        assert!(!listed(&desktop));
    }
}
