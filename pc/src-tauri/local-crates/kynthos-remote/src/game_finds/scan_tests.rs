use super::*;
use chrono::Utc;
use kynthos_catalog::{Kind, Source};
use kynthos_import::{STORE_ORDER, StoreStatus};

fn found_item(
    title: &str,
    store_id: &'static str,
    key: Option<&str>,
    folder: &str,
    steam_id: Option<u32>,
) -> Found {
    let mut record = GameRecord::draft(title, Kind::Game, Source::Manual, Utc::now());
    if let Some(k) = key {
        record.keys.push(k.into());
    }
    record.install.folder = Some(folder.into());
    record.steam_app_id = steam_id;
    Found {
        record,
        store: store_id,
        store_id,
        note: None,
    }
}

fn fake_detected() -> Vec<StoreStatus> {
    STORE_ORDER
        .iter()
        .map(|&(id, name)| StoreStatus {
            id,
            name,
            installed: id == "epic",
            path: None,
        })
        .collect()
}

#[test]
fn find_id_and_cover_follow_contract() {
    let steam = found_item(
        "Cyberpunk 2077",
        "steam",
        Some("steam:1091500"),
        r"D:\Steam\Cyberpunk",
        Some(1091500),
    );
    let f = to_find(&steam);
    assert_eq!(f.id, "steam:1091500");
    assert_eq!(f.store, Store::Steam);
    assert_eq!(
        f.cover.as_deref(),
        Some("https://cdn.cloudflare.steamstatic.com/steam/apps/1091500/library_600x900_2x.jpg")
    );

    let folder = found_item("Celeste", "folder", None, "D:/Games/Celeste/", None);
    let ff = to_find(&folder);
    assert_eq!(ff.id, "folder:d:\\games\\celeste");
    assert_eq!(ff.store, Store::Folder);
    assert_eq!(ff.cover, None);
}

#[test]
fn active_catalog_matching_covers_all_four_rules() {
    let mut rec = GameRecord::draft("Elden Ring", Kind::Game, Source::Steam, Utc::now());
    rec.keys.push("steam:1245620".into());
    rec.steam_app_id = Some(1245620);
    rec.install.folder = Some(r"D:\Steam\Elden Ring".into());
    rec.names.push("elden ring".into());
    let active = vec![rec];

    // 1. Store key match.
    assert!(matches_active_catalog(
        &found_item("Other", "steam", Some("steam:1245620"), r"E:\X", None),
        &active
    ));
    // 2. steam_app_id match.
    assert!(matches_active_catalog(
        &found_item("Other", "epic", Some("epic:x"), r"E:\X", Some(1245620)),
        &active
    ));
    // 3. Normalised install folder match.
    assert!(matches_active_catalog(
        &found_item("Different", "folder", None, "d:/steam/elden ring/", None),
        &active
    ));
    // 4. Normalised title match.
    assert!(matches_active_catalog(
        &found_item("  elden   ring ", "gog", Some("gog:1"), r"E:\GOG\ER", None),
        &active
    ));
    // Non-match.
    assert!(!matches_active_catalog(
        &found_item("Hades", "epic", Some("epic:hades"), r"E:\Epic\Hades", None),
        &active
    ));
}

#[test]
fn filter_and_merge_preserves_oldest_first_and_excludes_hidden_and_not_now() {
    let f1 = found_item("Alpha", "epic", Some("epic:a"), r"D:\Games\A", None);
    let f2 = found_item("Beta", "epic", Some("epic:b"), r"D:\Games\B", None);
    let f3 = found_item("Gamma", "epic", Some("epic:c"), r"D:\Games\C", None);

    let initial = filter_and_merge_finds(
        Vec::new(),
        vec![f2.clone(), f1.clone()],
        &[],
        &HashSet::new(),
        &HashSet::new(),
        &HashSet::new(),
    );
    let ids: Vec<&str> = initial.iter().map(|p| p.find.id.as_str()).collect();
    assert_eq!(ids, vec!["epic:b", "epic:a"]);

    // Next scan finds f1, f2, f3 in alphabetical order; f2 stays first because it is oldest.
    let mut hidden = HashSet::new();
    hidden.insert("epic:a".to_string());
    let mut not_now = HashSet::new();
    not_now.insert("epic:c".to_string());
    let next = filter_and_merge_finds(
        initial,
        vec![f1, f2, f3],
        &[],
        &hidden,
        &not_now,
        &HashSet::new(),
    );
    let ids: Vec<&str> = next.iter().map(|p| p.find.id.as_str()).collect();
    assert_eq!(ids, vec!["epic:b"]);
}

#[test]
fn not_now_and_never_ask_and_restore_lifecycle() {
    let dir = std::env::temp_dir().join(format!("kynthos-disc-life-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    let svc = DiscoveryService::with_settings_path(dir.join("games-scan.json"));

    let f1 = found_item("Alpha", "epic", Some("epic:a"), r"D:\Games\A", None);
    let f2 = found_item("Beta", "epic", Some("epic:b"), r"D:\Games\B", None);
    {
        let mut inner = svc.inner.lock().unwrap();
        inner.pending = vec![
            PendingFind {
                find: to_find(&f1),
                record: f1.record.clone(),
            },
            PendingFind {
                find: to_find(&f2),
                record: f2.record.clone(),
            },
        ];
    }

    // Unknown id returns None.
    assert!(svc.not_now_with_host("epic:missing", true).is_none());

    // Not now removes from pending and records in in-memory set.
    let after_not_now = svc.not_now_with_host("epic:a", true).unwrap();
    assert_eq!(after_not_now.finds.len(), 1);
    assert_eq!(after_not_now.finds[0].id, "epic:b");
    assert!(svc.inner.lock().unwrap().not_now.contains("epic:a"));

    // Never ask moves to persisted hidden list.
    let (after_never, settings) = svc
        .never_ask_with("epic:b", true, &fake_detected())
        .unwrap()
        .unwrap();
    assert!(after_never.finds.is_empty());
    assert_eq!(settings.hidden.len(), 1);
    assert_eq!(settings.hidden[0].id, "epic:b");

    // Restore removes from persisted hidden list.
    let restored = svc
        .restore_hidden_with("epic:b", &fake_detected())
        .unwrap()
        .unwrap();
    assert!(restored.hidden.is_empty());
    assert!(
        svc.restore_hidden_with("epic:b", &fake_detected())
            .unwrap()
            .is_none()
    );

    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn found_state_serialises_in_snake_case_contract_shape() {
    let state = FoundState {
        host_ready: true,
        scanning: false,
        last_scan: Some("18:42".into()),
        finds: vec![Find {
            id: "steam:10".into(),
            title: "Game".into(),
            store: Store::Steam,
            folder: r"C:\Games\Game".into(),
            cover: None,
        }],
        adding: vec![AddProgress {
            id: "steam:20".into(),
            title: "Other".into(),
            step: AddStep::Art,
            message: "Fetching art".into(),
            game_key: Some("steam:20".into()),
        }],
    };
    let v = serde_json::to_value(&state).unwrap();
    assert_eq!(v["host_ready"], true);
    assert_eq!(v["scanning"], false);
    assert_eq!(v["last_scan"], "18:42");
    assert_eq!(v["finds"][0]["cover"], serde_json::Value::Null);
    assert_eq!(v["adding"][0]["step"], "art");
    assert_eq!(v["adding"][0]["game_key"], "steam:20");
}
