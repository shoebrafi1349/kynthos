//! Tests for `CatalogStore`: each one is a rule the catalog keeps.

use chrono::{DateTime, Duration, TimeZone, Utc};

use crate::*;

fn t(h: u32, m: u32) -> DateTime<Utc> {
    Utc.with_ymd_and_hms(2026, 11, 9, h, m, 0).unwrap()
}

fn store() -> CatalogStore {
    CatalogStore::open_in_memory().unwrap()
}

fn temp_dir(tag: &str) -> std::path::PathBuf {
    let dir = std::env::temp_dir().join(format!("kynthos-catalog-{tag}-{}", GameId::new()));
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

fn elden() -> GameRecord {
    let mut g = GameRecord::draft("Elden Ring", Kind::Game, Source::Repack, t(10, 0));
    g.post_url = Some("https://repacks.example/elden-ring/".into());
    g.keys = vec!["apollo:A1".into()];
    g.names = vec!["ELDEN RING".into()];
    g.install.program = Some(r"D:\Games\Elden Ring\eldenring.exe".into());
    g.streaming.host_app_uuid = Some("A1".into());
    g.art = vec![Art {
        shape: "cover".into(),
        auto: Some("auto.png".into()),
        ..Art::default()
    }];
    g
}

fn steam_copy_of_elden() -> GameRecord {
    let mut g = GameRecord::draft("Elden Ring", Kind::Game, Source::Steam, t(10, 0));
    g.steam_app_id = Some(1_245_620);
    g
}

// ---------------------------------------------------------------------- storing and reading

#[test]
fn a_stored_game_reads_back_the_same() {
    let mut s = store();
    let saved = s.insert(&elden(), t(10, 5)).unwrap();
    let read = s.get(&saved.id).unwrap().unwrap();
    assert_eq!(read, saved);
    assert_eq!(read.rev, 1);
    assert_eq!(read.added_at, t(10, 0));
    assert_eq!(read.updated_at, t(10, 5));
    assert_eq!(read.art_for("cover"), Some("auto.png"));
}

#[test]
fn names_include_the_title_and_are_normalised_once() {
    let mut s = store();
    let saved = s.insert(&elden(), t(10, 0)).unwrap();
    assert_eq!(saved.names, vec!["elden ring".to_string()]);
    assert_eq!(saved.keys, vec!["apollo:A1".to_string()]);
}

#[test]
fn blank_text_is_stored_as_nothing_and_repack_addresses_have_one_form() {
    let mut s = store();
    let mut g = elden();
    g.post_url = Some(" HTTP://Repacks.Example/Elden-Ring ".into());
    g.installed_version = Some("  ".into());
    g.streaming.host_app_uuid = Some(String::new());
    let saved = s.insert(&g, t(10, 0)).unwrap();
    assert_eq!(
        saved.post_url.as_deref(),
        Some("https://repacks.example/elden-ring/")
    );
    assert_eq!(saved.installed_version, None);
    assert_eq!(saved.streaming.host_app_uuid, None);
    let found = s
        .find_by_post("https://repacks.example/elden-ring")
        .unwrap();
    assert_eq!(found.unwrap().id, saved.id);
}

#[test]
fn two_blank_host_entries_do_not_collide() {
    let mut s = store();
    let mut a = elden();
    a.streaming.host_app_uuid = Some(String::new());
    s.insert(&a, t(10, 0)).unwrap();
    let mut b = steam_copy_of_elden();
    b.streaming.host_app_uuid = Some("".into());
    s.insert(&b, t(10, 0)).unwrap();
}

#[test]
fn records_that_break_the_rules_are_refused() {
    let mut s = store();
    let mut no_title = elden();
    no_title.title = "  ".into();
    assert!(matches!(
        s.insert(&no_title, t(10, 0)),
        Err(CatalogError::Invalid(_))
    ));

    let mut boost = elden();
    boost.streaming.resolution_boost = 400;
    assert!(matches!(
        s.insert(&boost, t(10, 0)),
        Err(CatalogError::Invalid(_))
    ));

    let mut emu = GameRecord::draft("Zelda", Kind::Game, Source::Emulator, t(10, 0));
    emu.install.emulator = Some(Emulator {
        program: "eden.exe".into(),
        game_file: String::new(),
        arguments: String::new(),
    });
    assert!(matches!(
        s.insert(&emu, t(10, 0)),
        Err(CatalogError::Invalid(_))
    ));
}

// ---------------------------------------------------------------------- finding

#[test]
fn a_game_is_found_by_its_old_key_its_repack_post_or_its_host_entry() {
    let mut s = store();
    let saved = s.insert(&elden(), t(10, 0)).unwrap();
    assert_eq!(s.find_by_key("apollo:A1").unwrap().unwrap().id, saved.id);
    assert_eq!(s.find_by_host_app("A1").unwrap().unwrap().id, saved.id);
    assert_eq!(
        s.find_by_post("https://repacks.example/elden-ring/")
            .unwrap()
            .unwrap()
            .id,
        saved.id
    );
    assert!(s.find_by_key("apollo:ZZ").unwrap().is_none());
}

#[test]
fn a_shared_name_returns_every_game_that_has_it() {
    let mut s = store();
    let a = s.insert(&elden(), t(10, 0)).unwrap();
    let b = s.insert(&steam_copy_of_elden(), t(10, 0)).unwrap();
    let found: Vec<_> = s
        .find_by_name("  elden   RING ")
        .unwrap()
        .into_iter()
        .map(|g| g.id)
        .collect();
    assert_eq!(found.len(), 2);
    assert!(found.contains(&a.id) && found.contains(&b.id));
    assert!(s.find_by_name("Sekiro").unwrap().is_empty());
}

// ---------------------------------------------------------------------- one game per identity

#[test]
fn two_games_cannot_claim_the_same_host_entry_repack_post_or_key() {
    let mut s = store();
    s.insert(&elden(), t(10, 0)).unwrap();

    let mut same_host = steam_copy_of_elden();
    same_host.streaming.host_app_uuid = Some("A1".into());
    assert!(
        matches!(s.insert(&same_host, t(10, 0)), Err(CatalogError::Duplicate(w)) if w == "host entry")
    );

    let mut same_post = steam_copy_of_elden();
    same_post.post_url = Some("https://repacks.example/elden-ring".into());
    assert!(
        matches!(s.insert(&same_post, t(10, 0)), Err(CatalogError::Duplicate(w)) if w == "download page")
    );

    let mut same_key = steam_copy_of_elden();
    same_key.keys = vec!["apollo:A1".into()];
    assert!(matches!(s.insert(&same_key, t(10, 0)), Err(CatalogError::Duplicate(w)) if w == "key"));
}

#[test]
fn an_update_that_takes_another_games_host_entry_is_a_duplicate() {
    let mut s = store();
    s.insert(&elden(), t(10, 0)).unwrap();
    let mut other = s.insert(&steam_copy_of_elden(), t(10, 0)).unwrap();
    other.streaming.host_app_uuid = Some("A1".into());
    assert!(matches!(
        s.update(&other, t(11, 0)),
        Err(CatalogError::Duplicate(_))
    ));
}

// ---------------------------------------------------------------------- editing

#[test]
fn an_update_bumps_the_version_and_keeps_everything_else() {
    let mut s = store();
    let mut g = s.insert(&elden(), t(10, 0)).unwrap();
    g.install.run_as_admin = true;
    let saved = s.update(&g, t(11, 0)).unwrap();
    assert_eq!(saved.rev, 2);
    assert_eq!(saved.updated_at, t(11, 0));
    let read = s.get(&g.id).unwrap().unwrap();
    assert!(read.install.run_as_admin);
    assert_eq!(read.added_at, t(10, 0));
    assert_eq!(read.keys, vec!["apollo:A1".to_string()]);
}

#[test]
fn a_stale_update_is_refused_so_nobody_overwrites_a_newer_edit() {
    let mut s = store();
    let read_by_pc = s.insert(&elden(), t(10, 0)).unwrap();
    let read_by_phone = read_by_pc.clone();

    let mut pc = read_by_pc.clone();
    pc.title = "Elden Ring (PC edit)".into();
    s.update(&pc, t(11, 0)).unwrap();

    let mut phone = read_by_phone;
    phone.streaming.resolution_boost = 130;
    match s.update(&phone, t(11, 1)) {
        Err(CatalogError::Conflict { read, now, .. }) => {
            assert_eq!(read, 1);
            assert_eq!(now, 2);
        }
        other => panic!("expected a conflict, got {other:?}"),
    }
    assert_eq!(
        s.get(&pc.id).unwrap().unwrap().title,
        "Elden Ring (PC edit)"
    );
}

#[test]
fn modify_changes_a_few_fields_without_needing_the_version() {
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    s.modify(&g.id, t(11, 0), |r| {
        r.title = "Elden Ring (PC edit)".into();
        Ok(())
    })
    .unwrap();
    let after = s
        .modify(&g.id, t(11, 1), |r| {
            r.streaming.resolution_boost = 130;
            Ok(())
        })
        .unwrap();
    assert_eq!(after.title, "Elden Ring (PC edit)");
    assert_eq!(after.streaming.resolution_boost, 130);
    assert_eq!(after.rev, 3);
}

#[test]
fn modify_can_refuse_and_then_nothing_is_saved() {
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    let refused = s.modify(&g.id, t(11, 0), |r| {
        r.title = "Changed".into();
        Err(CatalogError::Invalid("no".into()))
    });
    assert!(refused.is_err());
    assert_eq!(s.get(&g.id).unwrap().unwrap().title, "Elden Ring");
}

#[test]
fn modify_cannot_change_which_game_it_edits() {
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    let saved = s
        .modify(&g.id, t(11, 0), |r| {
            r.id = GameId::new();
            Ok(())
        })
        .unwrap();
    assert_eq!(saved.id, g.id);
}

// ---------------------------------------------------------------------- removing

#[test]
fn a_removed_game_leaves_every_list_but_keeps_its_history_and_can_come_back() {
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    let p = s.start_play(&g.id, &Place::Pc, None, t(12, 0)).unwrap();
    s.end_play(p, t(13, 0)).unwrap();

    s.remove(&g.id, t(14, 0)).unwrap();
    assert!(s.get(&g.id).unwrap().is_none());
    assert!(s.list(&ListFilter::default()).unwrap().is_empty());
    assert!(s.find_by_key("apollo:A1").unwrap().is_none());
    assert_eq!(s.removed().unwrap().len(), 1);
    assert_eq!(s.plays(&g.id).unwrap().len(), 1);

    s.restore(&g.id, t(15, 0)).unwrap();
    let back = s.get(&g.id).unwrap().unwrap();
    assert_eq!(back.art_for("cover"), Some("auto.png"));
    assert_eq!(s.stats(&g.id).unwrap().total_seconds, 3600);
}

#[test]
fn a_removed_game_frees_its_host_entry_and_cannot_come_back_once_it_is_taken() {
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    s.remove(&g.id, t(11, 0)).unwrap();
    let mut successor = steam_copy_of_elden();
    successor.streaming.host_app_uuid = Some("A1".into());
    s.insert(&successor, t(12, 0)).unwrap();
    assert!(matches!(
        s.restore(&g.id, t(13, 0)),
        Err(CatalogError::Duplicate(_))
    ));
}

#[test]
fn only_a_removed_game_can_be_purged_and_purging_takes_its_history() {
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    s.start_play(&g.id, &Place::Pc, None, t(12, 0)).unwrap();
    assert!(matches!(s.purge(&g.id), Err(CatalogError::NotFound(_))));
    s.remove(&g.id, t(13, 0)).unwrap();
    s.purge(&g.id).unwrap();
    assert!(s.removed().unwrap().is_empty());
    assert!(s.plays(&g.id).unwrap().is_empty());
}

#[test]
fn editing_a_removed_game_says_it_is_not_there() {
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    s.remove(&g.id, t(11, 0)).unwrap();
    assert!(matches!(
        s.update(&g, t(12, 0)),
        Err(CatalogError::NotFound(_))
    ));
    assert!(matches!(
        s.modify(&g.id, t(12, 0), |_| Ok(())),
        Err(CatalogError::NotFound(_))
    ));
}

// ---------------------------------------------------------------------- lists

#[test]
fn lists_are_in_title_order_and_leave_out_hidden_games_and_apps_when_asked() {
    let mut s = store();
    s.insert(&elden(), t(10, 0)).unwrap();
    s.insert(
        &GameRecord::draft("The Witcher 3", Kind::Game, Source::Manual, t(10, 0)),
        t(10, 0),
    )
    .unwrap();
    s.insert(
        &GameRecord::draft("Windows Desktop", Kind::App, Source::Host, t(10, 0)),
        t(10, 0),
    )
    .unwrap();
    let mut hidden = GameRecord::draft("Abandoned", Kind::Game, Source::Steam, t(10, 0));
    hidden.hidden = true;
    s.insert(&hidden, t(10, 0)).unwrap();

    let games = s
        .list(&ListFilter {
            kind: Some(Kind::Game),
            include_hidden: false,
        })
        .unwrap();
    let titles: Vec<_> = games.iter().map(|g| g.title.as_str()).collect();
    assert_eq!(titles, ["Elden Ring", "The Witcher 3"]);
    assert_eq!(games[0].art_for("cover"), Some("auto.png"));
    assert_eq!(games[0].keys, vec!["apollo:A1".to_string()]);

    let everything = s
        .list(&ListFilter {
            kind: None,
            include_hidden: true,
        })
        .unwrap();
    assert_eq!(everything.len(), 4);
}

// ---------------------------------------------------------------------- play history

#[test]
fn plays_on_the_pc_and_streamed_both_count() {
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    let a = s.start_play(&g.id, &Place::Pc, None, t(12, 0)).unwrap();
    s.end_play(a, t(13, 30)).unwrap();
    s.record_play(
        &g.id,
        &Place::Stream("Living room TV".into()),
        Some(Orientation::Portrait),
        t(20, 0),
        t(21, 0),
    )
    .unwrap();

    let st = s.stats(&g.id).unwrap();
    assert_eq!(st.plays, 2);
    assert_eq!(st.total_seconds, Duration::minutes(150).num_seconds());
    assert_eq!(st.last_played, Some(t(21, 0)));
    assert_eq!(st.last_place, Some(Place::Stream("Living room TV".into())));
}

#[test]
fn a_running_game_has_one_open_play_and_starting_it_again_returns_that_play() {
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    let first = s.start_play(&g.id, &Place::Pc, None, t(12, 0)).unwrap();
    let again = s.start_play(&g.id, &Place::Pc, None, t(12, 5)).unwrap();
    assert_eq!(first, again);
    assert_eq!(s.open_plays().unwrap().len(), 1);
}

#[test]
fn ending_a_play_twice_keeps_the_first_end() {
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    let p = s.start_play(&g.id, &Place::Pc, None, t(12, 0)).unwrap();
    s.end_play(p, t(12, 30)).unwrap();
    s.end_play(p, t(18, 0)).unwrap();
    assert!(s.open_plays().unwrap().is_empty());
    assert_eq!(s.plays(&g.id).unwrap()[0].ended_at, Some(t(12, 30)));
}

#[test]
fn a_clock_that_went_backwards_never_gives_negative_time() {
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    let p = s.start_play(&g.id, &Place::Pc, None, t(12, 0)).unwrap();
    s.end_play(p, t(11, 0)).unwrap();
    s.record_play(&g.id, &Place::Pc, None, t(15, 0), t(14, 0))
        .unwrap();
    assert_eq!(s.stats(&g.id).unwrap().total_seconds, 0);
}

#[test]
fn an_open_play_counts_as_last_played_but_not_as_time_yet() {
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    s.start_play(&g.id, &Place::Pc, None, t(12, 0)).unwrap();
    let st = s.stats(&g.id).unwrap();
    assert_eq!(st.plays, 1);
    assert_eq!(st.total_seconds, 0);
    assert_eq!(st.last_played, Some(t(12, 0)));
}

#[test]
fn after_a_crash_open_plays_are_closed_at_startup() {
    let mut s = store();
    let a = s.insert(&elden(), t(10, 0)).unwrap();
    let b = s.insert(&steam_copy_of_elden(), t(10, 0)).unwrap();
    s.start_play(&a.id, &Place::Pc, None, t(12, 0)).unwrap();
    s.start_play(&b.id, &Place::Stream("S24".into()), None, t(12, 10))
        .unwrap();
    assert_eq!(s.close_open_plays(t(13, 0)).unwrap(), 2);
    assert!(s.open_plays().unwrap().is_empty());
    assert_eq!(s.stats(&a.id).unwrap().total_seconds, 3600);
}

#[test]
fn a_play_for_an_unknown_or_removed_game_is_refused() {
    let mut s = store();
    assert!(matches!(
        s.start_play(&GameId::new(), &Place::Pc, None, t(12, 0)),
        Err(CatalogError::NotFound(_))
    ));
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    s.remove(&g.id, t(11, 0)).unwrap();
    assert!(matches!(
        s.start_play(&g.id, &Place::Pc, None, t(12, 0)),
        Err(CatalogError::NotFound(_))
    ));
    assert!(matches!(
        s.record_play(&g.id, &Place::Pc, None, t(12, 0), t(13, 0)),
        Err(CatalogError::NotFound(_))
    ));
}

// ---------------------------------------------------------------------- import

fn import_item(record: GameRecord, plays: usize) -> ImportItem {
    ImportItem {
        record,
        plays: (0..plays)
            .map(|i| ImportedPlay {
                place: Place::Stream("Living room TV".into()),
                started_at: t(8 + i as u32, 0),
                ended_at: t(8 + i as u32, 30),
                shape: None,
            })
            .collect(),
    }
}

#[test]
fn an_import_adds_games_with_their_past_plays() {
    let mut s = store();
    let summary = s
        .import(
            &[
                import_item(elden(), 3),
                import_item(steam_copy_of_elden(), 0),
            ],
            t(9, 0),
        )
        .unwrap();
    assert_eq!(summary.added.len(), 2);
    assert_eq!(summary.plays, 3);
    assert!(summary.skipped.is_empty());
    assert_eq!(s.stats(&summary.added[0]).unwrap().total_seconds, 3 * 1800);
}

#[test]
fn importing_twice_adds_nothing_twice() {
    let mut s = store();
    let items = [import_item(elden(), 2)];
    s.import(&items, t(9, 0)).unwrap();
    let mut fresh_id = elden();
    fresh_id.id = GameId::new();
    let again = s
        .import(
            &[import_item(elden(), 2), import_item(fresh_id, 2)],
            t(9, 5),
        )
        .unwrap();
    assert!(again.added.is_empty());
    assert_eq!(again.skipped.len(), 2);
    assert_eq!(s.list(&ListFilter::default()).unwrap().len(), 1);
    assert_eq!(s.open_plays().unwrap().len(), 0);
}

#[test]
fn an_import_that_fails_part_way_adds_nothing_at_all() {
    let mut s = store();
    let mut bad = steam_copy_of_elden();
    bad.title = String::new();
    assert!(
        s.import(&[import_item(elden(), 2), import_item(bad, 0)], t(9, 0))
            .is_err()
    );
    assert!(s.list(&ListFilter::default()).unwrap().is_empty());
}

// ---------------------------------------------------------------------- files

#[test]
fn the_catalog_survives_closing_and_reopening_its_file() {
    let dir = temp_dir("reopen");
    let path = dir.join("catalog.db");
    let id = {
        let mut s = CatalogStore::open(&path).unwrap();
        let g = s.insert(&elden(), t(10, 0)).unwrap();
        s.start_play(&g.id, &Place::Pc, None, t(12, 0)).unwrap();
        g.id
    };
    let s = CatalogStore::open(&path).unwrap();
    assert_eq!(s.get(&id).unwrap().unwrap().title, "Elden Ring");
    assert_eq!(s.open_plays().unwrap().len(), 1);
    drop(s);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn two_connections_to_one_file_see_each_others_writes() {
    let dir = temp_dir("two");
    let path = dir.join("catalog.db");
    let mut writer = CatalogStore::open(&path).unwrap();
    let reader = CatalogStore::open(&path).unwrap();
    let g = writer.insert(&elden(), t(10, 0)).unwrap();
    assert_eq!(reader.get(&g.id).unwrap().unwrap().title, "Elden Ring");
    drop((writer, reader));
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn the_json_export_holds_every_game_removed_ones_and_plays() {
    let dir = temp_dir("export");
    let mut s = store();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    let mut hidden = GameRecord::draft("Hidden one", Kind::Game, Source::Manual, t(10, 0));
    hidden.hidden = true;
    s.insert(&hidden, t(10, 0)).unwrap();
    let gone = s.insert(&steam_copy_of_elden(), t(10, 0)).unwrap();
    s.remove(&gone.id, t(11, 0)).unwrap();
    s.start_play(&g.id, &Place::Pc, None, t(12, 0)).unwrap();
    let path = dir.join("catalog.json");
    s.export_json(&path).unwrap();
    s.export_json(&path).unwrap();
    let v: serde_json::Value = serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();
    assert_eq!(v["games"].as_array().unwrap().len(), 2);
    assert_eq!(v["removed"].as_array().unwrap().len(), 1);
    assert_eq!(v["plays"].as_array().unwrap().len(), 1);
    assert!(!dir.join("catalog.json.new").exists());
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn a_backup_copy_opens_as_a_full_catalog() {
    let dir = temp_dir("backup");
    let path = dir.join("catalog.db");
    let mut s = CatalogStore::open(&path).unwrap();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    let copy = dir.join("copy.db");
    s.backup_to(&copy).unwrap();
    drop(s);
    let restored = CatalogStore::open(&copy).unwrap();
    assert_eq!(restored.get(&g.id).unwrap().unwrap().title, "Elden Ring");
    drop(restored);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn a_play_keeps_the_shape_it_streamed_in() {
    let mut s = CatalogStore::open_in_memory().unwrap();
    let g = s.insert(&elden(), t(10, 0)).unwrap();
    let p = s
        .start_play(
            &g.id,
            &Place::Stream("S24".into()),
            Some(Orientation::Portrait),
            t(12, 0),
        )
        .unwrap();
    s.end_play(p, t(12, 30)).unwrap();
    s.start_play(&g.id, &Place::Pc, None, t(13, 0)).unwrap();
    let plays = s.plays(&g.id).unwrap();
    assert_eq!(plays[0].shape, Some(Orientation::Portrait));
    assert_eq!(plays[1].shape, None);
}

#[test]
fn recent_plays_are_newest_first_and_leave_out_removed_games() {
    let mut s = CatalogStore::open_in_memory().unwrap();
    let a = s.insert(&elden(), t(10, 0)).unwrap();
    let mut other = elden();
    other.id = GameId::new();
    other.title = "Sekiro".into();
    other.keys = vec!["k-sekiro".into()];
    other.post_url = None;
    other.streaming.host_app_uuid = None;
    let b = s.insert(&other, t(10, 0)).unwrap();
    for (g, h) in [(&a.id, 11), (&b.id, 12), (&a.id, 13)] {
        s.record_play(g, &Place::Pc, None, t(h, 0), t(h, 30))
            .unwrap();
    }
    let recent = s.recent_plays(2).unwrap();
    assert_eq!(
        recent.iter().map(|p| p.started_at).collect::<Vec<_>>(),
        vec![t(13, 0), t(12, 0)]
    );
    s.remove(&b.id, t(14, 0)).unwrap();
    assert!(
        s.recent_plays(10)
            .unwrap()
            .iter()
            .all(|p| p.game_id == a.id)
    );
}

#[test]
fn recent_host_plays_count_only_games_with_a_host_entry() {
    let mut s = CatalogStore::open_in_memory().unwrap();
    let a = s.insert(&elden(), t(10, 0)).unwrap();
    let mut other = elden();
    other.id = GameId::new();
    other.title = "Sekiro".into();
    other.keys = vec!["k-sekiro".into()];
    other.post_url = None;
    other.streaming.host_app_uuid = None;
    let b = s.insert(&other, t(10, 0)).unwrap();
    for (g, h) in [(&a.id, 11), (&b.id, 12), (&b.id, 13)] {
        s.record_play(g, &Place::Pc, None, t(h, 0), t(h, 30))
            .unwrap();
    }
    let recent = s.recent_host_plays(1).unwrap();
    assert_eq!(recent.len(), 1);
    assert_eq!(recent[0].game_id, a.id);
}

#[test]
fn a_version_one_catalog_upgrades_and_keeps_its_plays() {
    let dir = temp_dir("upgrade");
    let path = dir.join("old.sqlite");
    {
        let conn = rusqlite::Connection::open(&path).unwrap();
        conn.execute_batch(crate::schema::MIGRATIONS[0]).unwrap();
        conn.pragma_update(None, "user_version", 1).unwrap();
        conn.execute(
            "INSERT INTO games (id, title, sort_title, kind, source, install, streaming, hidden, added_at, updated_at, rev) \
             VALUES ('g1', 'Old', 'old', 'game', 'host', '{}', '{}', 0, 0, 0, 1)",
            [],
        )
        .unwrap();
        conn.execute(
            "INSERT INTO plays (game_id, place, started_at, ended_at) VALUES ('g1', 'pc', 0, 1000)",
            [],
        )
        .unwrap();
    }
    let s = CatalogStore::open(&path).unwrap();
    let plays = s.plays(&GameId("g1".into())).unwrap();
    assert_eq!(plays.len(), 1);
    assert_eq!(plays[0].shape, None);
    drop(s);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn merging_moves_plays_keys_and_the_host_entry_and_removes_the_duplicate() {
    let mut s = CatalogStore::open_in_memory().unwrap();
    // The installed game, without a host entry.
    let mut installed = GameRecord::draft("Palworld", Kind::Game, Source::Repack, t(10, 0));
    installed.keys = vec!["https://repacks.example/palworld/".into()];
    installed.post_url = Some("https://repacks.example/palworld/".into());
    let installed = s.insert(&installed, t(10, 0)).unwrap();
    // The same game imported from the host, with its history and art.
    let mut imported = GameRecord::draft("Palworld", Kind::Game, Source::Host, t(10, 0));
    imported.keys = vec!["apollo:PAL".into()];
    imported.streaming.host_app_uuid = Some("PAL".into());
    imported.streaming.virtual_display = true;
    imported.art = vec![Art {
        shape: "hero".into(),
        chosen: Some("hero.png".into()),
        ..Art::default()
    }];
    let imported = s.insert(&imported, t(10, 0)).unwrap();
    s.record_play(
        &imported.id,
        &Place::Stream("TV".into()),
        None,
        t(11, 0),
        t(12, 0),
    )
    .unwrap();
    s.start_play(&imported.id, &Place::Stream("TV".into()), None, t(13, 0))
        .unwrap();

    let joined = s.merge(&imported.id, &installed.id, t(14, 0)).unwrap();
    assert_eq!(joined.streaming.host_app_uuid.as_deref(), Some("PAL"));
    assert!(joined.streaming.virtual_display);
    assert!(joined.keys.contains(&"apollo:PAL".to_string()));
    assert_eq!(joined.art_for("hero"), Some("hero.png"));
    assert_eq!(s.plays(&installed.id).unwrap().len(), 2);
    assert!(
        s.open_plays().unwrap().is_empty(),
        "the running play ended at the merge"
    );
    assert!(s.get(&imported.id).unwrap().is_none());
    assert_eq!(
        s.find_by_key("apollo:PAL").unwrap().unwrap().id,
        installed.id
    );
    assert_eq!(s.find_by_host_app("PAL").unwrap().unwrap().id, installed.id);
    assert!(matches!(
        s.merge(&installed.id, &installed.id, t(15, 0)),
        Err(CatalogError::Invalid(_))
    ));
}

#[test]
fn count_library_art_counts_listed_games_with_non_internal_art() {
    let mut s = store();
    assert_eq!(s.count_library_art().unwrap(), (0, 0));

    // Listed game with portrait art -> counted in both.
    s.insert(&elden(), t(10, 0)).unwrap();

    // Listed game with only internal host-cover -> in total, not in with_art.
    let mut no_art = GameRecord::draft("Hades", Kind::Game, Source::Manual, t(10, 0));
    no_art.install.program = Some(r"D:\Games\Hades\Hades.exe".into());
    no_art.streaming.host_app_uuid = Some("H1".into());
    no_art.art = vec![Art {
        shape: "host-cover".into(),
        chosen: Some(r"C:\covers\hades.png".into()),
        ..Art::default()
    }];
    s.insert(&no_art, t(10, 0)).unwrap();

    // Hidden game, non-game app, and unlinked game -> excluded from both.
    let mut hidden = GameRecord::draft("Hidden", Kind::Game, Source::Manual, t(10, 0));
    hidden.hidden = true;
    hidden.install.program = Some(r"D:\Games\Hidden\h.exe".into());
    hidden.streaming.host_app_uuid = Some("H2".into());
    s.insert(&hidden, t(10, 0)).unwrap();

    let mut app = GameRecord::draft("Desktop", Kind::App, Source::Host, t(10, 0));
    app.install.program = Some("cmd.exe".into());
    app.streaming.host_app_uuid = Some("APP1".into());
    s.insert(&app, t(10, 0)).unwrap();

    s.insert(&steam_copy_of_elden(), t(10, 0)).unwrap();

    assert_eq!(s.count_library_art().unwrap(), (1, 2));
}

#[test]
fn missing_kept_flag_round_trips_through_the_store() {
    let mut s = store();
    let g = elden();
    assert!(!g.install.missing_kept);
    let saved = s.insert(&g, t(10, 0)).unwrap();
    assert!(!saved.install.missing_kept);

    let updated = s
        .modify(&saved.id, t(10, 5), |r| {
            r.install.missing_kept = true;
            Ok(())
        })
        .unwrap();
    assert!(updated.install.missing_kept);
    assert!(s.get(&saved.id).unwrap().unwrap().install.missing_kept);

    let cleared = s
        .modify(&saved.id, t(10, 10), |r| {
            r.install.missing_kept = false;
            Ok(())
        })
        .unwrap();
    assert!(!cleared.install.missing_kept);
    assert!(!s.get(&saved.id).unwrap().unwrap().install.missing_kept);
}
