//! Tests for the catalog migration, built from the shapes of real files (2026-11-10).

use super::*;
use crate::crop::ArtCrop;
use crate::links::SyncedFields;
use chrono::TimeZone;
use kynthos_catalog::{ListFilter, Stats};

fn t(h: u32) -> DateTime<Utc> {
    Utc.with_ymd_and_hms(2026, 10, 1, h, 0, 0).unwrap()
}

fn now() -> DateTime<Utc> {
    Utc.with_ymd_and_hms(2026, 11, 10, 0, 0, 0).unwrap()
}

fn link(key: &str, uuid: &str, title: &str, cmd: &str, wd: &str) -> AppLink {
    AppLink {
        art: HashMap::new(),
        art_auto: HashMap::new(),
        crops: HashMap::new(),
        focus: None,
        logo_style: None,
        apollo_uuid: uuid.into(),
        game_key: key.into(),
        title: title.into(),
        display_name: None,
        sgdb_game_id: None,
        orientation: OldOrientation::Landscape,
        landscape: LandscapeSettings {
            virtual_display: false,
            scale_factor: 100,
        },
        last_synced: SyncedFields {
            name: title.into(),
            cmd: cmd.into(),
            working_dir: wd.into(),
            image_path: String::new(),
        },
    }
}

fn session(uuid: &str, name: &str, device: &str, start: u32, end: u32) -> Session {
    Session {
        app_uuid: uuid.into(),
        app_name: name.into(),
        device: device.into(),
        orientation: OldOrientation::Landscape,
        started_at: t(start),
        last_seen: t(end),
        ended: true,
    }
}

fn palworld_download() -> DownloadedGame {
    let mut d = DownloadedGame {
        title: "Palworld v1.0.4.102642 + Bonus OST".into(),
        href: "https://repacks.example/palworld/".into(),
        ..DownloadedGame::default()
    };
    d.installation_info.output_folder = r"D:\Games\Palworld".into();
    d.executable_info.executable_path = r"D:\Games\Palworld\Palworld.exe".into();
    d
}

const PAL: &str = "F8376A95-AF76-7827-9501-0FE6CA367C8E";
const GOW: &str = "443EDB9C-80E6-48B5-87D6-28CAD543724D";
const ISAAC: &str = "FB2E28AD-912F-CD00-C288-DA6CCDBB67A9";
const GENSHIN: &str = "A50E0D50-DF0D-4F21-AD4B-A5E25C144633";
const ERR: &str = "18731DB8-0E71-4D27-8613-E052427B46B2";
const WINDESK: &str = "E82E844C-F5CC-D422-BD11-8C9E403627B4";
const DESKTOP: &str = "5E89139A-C0DC-1A2E-9517-6FD2F858734D";
const TOTK: &str = "A53DDAB0-F9A2-DA2E-240C-C41C7B6EB858";

/// A small copy of the real data: one game of each kind that matters.
fn sample() -> LegacyData {
    let mut links = LinkStore::default();
    let mut add = |l: AppLink| {
        links.links.insert(l.game_key.clone(), l);
    };
    add(link(
        "https://repacks.example/palworld/",
        PAL,
        "Palworld",
        r#""D:\Games\Palworld\Palworld.exe""#,
        r#""D:\Games\Palworld""#,
    ));
    add(link(
        &format!("apollo:{GOW}"),
        GOW,
        "God of War",
        r#""D:\Games\God of War\GoW.exe""#,
        r#""D:\Games\God of War""#,
    ));
    add(link(
        &format!("apollo:{ISAAC}"),
        ISAAC,
        "The Binding of Isaac: Rebirth",
        r#""D:\SteamLibrary\steamapps\common\The Binding of Isaac Rebirth\isaac-ng.exe""#,
        r#""D:\SteamLibrary\steamapps\common\The Binding of Isaac Rebirth""#,
    ));
    add(link(
        &format!("apollo:{GENSHIN}"),
        GENSHIN,
        "Genshin Impact",
        r#""D:\Games\HoYoPlay\games\Genshin Impact game\GenshinImpact.exe""#,
        r#""D:\Games\HoYoPlay\games\Genshin Impact game""#,
    ));
    add(link(
        &format!("apollo:{ERR}"),
        ERR,
        "Elden Ring - Reforged",
        r#""D:\Games\ERRv2.2.9.6\internals\launcher\ReforgedLauncher.exe" --alt-save-profile-1"#,
        r#""D:\Games\ERRv2.2.9.6""#,
    ));
    add(link(
        &format!("apollo:{WINDESK}"),
        WINDESK,
        "Windows Desktop",
        r#""C:\Windows\System32\PING.EXE" -t 127.0.0.1"#,
        r"C:\Windows\System32",
    ));
    add(link(
        &format!("apollo:{TOTK}"),
        TOTK,
        "The Legend of Zelda: Tears of the Kingdom",
        r#""D:\Games\TotK\totk.exe""#,
        r"D:\Games\TotK",
    ));
    links.unlinked_landscape.insert(
        DESKTOP.into(),
        LandscapeSettings {
            virtual_display: true,
            scale_factor: 130,
        },
    );
    let sessions = vec![
        session(PAL, "Palworld", "Example Phone", 1, 3),
        session(PAL, "Palworld", "Sharp Google TV", 4, 5),
        session(DESKTOP, "Desktop", "Example Phone", 6, 7),
        session(TOTK, "Skybound TOTK", "TV", 8, 9),
        session(
            TOTK,
            "The Legend of Zelda: Tears of the Kingdom",
            "TV",
            10,
            11,
        ),
    ];
    let mut steam_ids = HashMap::new();
    steam_ids.insert("https://repacks.example/palworld/".to_string(), 1_623_730);
    steam_ids.insert(format!("apollo:{ISAAC}"), 250_900);
    let mut post_urls = HashMap::new();
    post_urls.insert(
        format!("apollo:{GOW}"),
        "https://repacks.example/god-of-war/".to_string(),
    );
    post_urls.insert(
        format!("apollo:{TOTK}"),
        "https://repacks.example/the-legend-of-zelda-tears-of-the-kingdom/".to_string(),
    );
    // A stale tracker entry for an old Zelda host entry that no longer exists.
    post_urls.insert(
        "apollo:01F657AA-EAA8-4A25-9D06-0E5C26F53A91".to_string(),
        "https://repacks.example/the-legend-of-zelda-tears-of-the-kingdom/".to_string(),
    );
    LegacyData {
        links,
        sessions,
        downloaded: vec![palworld_download()],
        steam_ids,
        post_urls,
        host_apps: None,
        missing_files: Vec::new(),
    }
}

fn record<'p>(plan: &'p MigrationPlan, title: &str) -> &'p ImportItem {
    plan.items
        .iter()
        .find(|i| i.record.title == title)
        .unwrap_or_else(|| panic!("no record for {title}"))
}

#[test]
fn every_link_and_every_play_finds_a_home() {
    let p = plan(&sample(), now());
    assert_eq!(p.items.len(), 8, "7 links plus the unlinked Desktop");
    assert_eq!(p.report.plays(), 5);
    assert_eq!(p.report.unplaced_plays, 0);
    assert!(p.report.warnings.is_empty(), "{:?}", p.report.warnings);
}

#[test]
fn a_repack_download_brings_its_folder_version_and_steam_id() {
    let p = plan(&sample(), now());
    let pal = &record(&p, "Palworld").record;
    assert_eq!(pal.source, Source::Repack);
    assert_eq!(
        pal.post_url.as_deref(),
        Some("https://repacks.example/palworld/")
    );
    assert_eq!(pal.install.folder.as_deref(), Some(r"D:\Games\Palworld"));
    assert_eq!(
        pal.install.program.as_deref(),
        Some(r"D:\Games\Palworld\Palworld.exe")
    );
    assert_eq!(
        pal.install.working_folder.as_deref(),
        Some(r"D:\Games\Palworld")
    );
    assert_eq!(pal.installed_version.as_deref(), Some("v1.0.4.102642"));
    assert_eq!(pal.steam_app_id, Some(1_623_730));
    assert_eq!(pal.streaming.host_app_uuid.as_deref(), Some(PAL));
    assert!(
        pal.keys
            .contains(&"https://repacks.example/palworld/".to_string())
    );
    assert!(pal.keys.contains(&format!("apollo:{PAL}")));
}

#[test]
fn a_host_game_never_gets_a_guessed_folder() {
    let p = plan(&sample(), now());
    let gow = &record(&p, "God of War").record;
    assert_eq!(
        gow.install.folder, None,
        "uninstall deletes the folder: never guessed"
    );
    assert_eq!(
        gow.install.working_folder.as_deref(),
        Some(r"D:\Games\God of War")
    );
}

#[test]
fn the_update_check_post_is_only_a_suggestion() {
    let p = plan(&sample(), now());
    let gow = record(&p, "God of War");
    assert_eq!(gow.record.source, Source::Host);
    assert_eq!(gow.record.post_url, None);
    let line = p
        .report
        .lines
        .iter()
        .find(|l| l.title == "God of War")
        .unwrap();
    assert!(
        line.notes
            .iter()
            .any(|n| n.contains("suggests") && n.contains("god-of-war"))
    );
}

#[test]
fn steam_and_hoyoplay_games_are_told_by_their_folder() {
    let p = plan(&sample(), now());
    let isaac = &record(&p, "The Binding of Isaac: Rebirth").record;
    assert_eq!(isaac.source, Source::Steam);
    assert_eq!(isaac.steam_app_id, Some(250_900));
    assert_eq!(record(&p, "Genshin Impact").record.source, Source::HoYoPlay);
}

#[test]
fn arguments_stay_apart_from_the_program() {
    let p = plan(&sample(), now());
    let err = &record(&p, "Elden Ring - Reforged").record;
    assert_eq!(
        err.install.program.as_deref(),
        Some(r"D:\Games\ERRv2.2.9.6\internals\launcher\ReforgedLauncher.exe")
    );
    assert_eq!(err.install.arguments, "--alt-save-profile-1");
    assert_eq!(err.source, Source::Host);
}

#[test]
fn the_desktop_entries_are_apps_and_keep_their_history() {
    let p = plan(&sample(), now());
    assert_eq!(record(&p, "Windows Desktop").record.kind, Kind::App);
    let desk = record(&p, "Desktop");
    assert_eq!(desk.record.kind, Kind::App);
    assert_eq!(desk.plays.len(), 1);
    assert!(desk.record.streaming.virtual_display);
    assert_eq!(desk.record.streaming.resolution_boost, 130);
    assert_eq!(
        desk.record.streaming.host_app_uuid.as_deref(),
        Some(DESKTOP)
    );
}

#[test]
fn plays_keep_device_and_times_and_old_names_are_kept() {
    let p = plan(&sample(), now());
    let pal = record(&p, "Palworld");
    assert_eq!(pal.plays.len(), 2);
    assert_eq!(pal.plays[0].place, Place::Stream("Example Phone".into()));
    assert_eq!(
        (pal.plays[0].started_at, pal.plays[0].ended_at),
        (t(1), t(3))
    );
    assert_eq!(pal.record.added_at, t(1), "added when first played");
    let zelda = &record(&p, "The Legend of Zelda: Tears of the Kingdom").record;
    assert!(zelda.names.contains(&"Skybound TOTK".to_string()));
}

#[test]
fn two_games_naming_one_post_are_reported_not_merged() {
    let mut data = sample();
    // A download nothing links, for the post Palworld already has.
    let mut d = palworld_download();
    d.title = "Palworld (second copy)".into();
    d.href = "http://Repacks.Example/palworld".into();
    data.downloaded.push(d);
    let p = plan(&data, now());
    let with_post = p
        .items
        .iter()
        .filter(|i| i.record.post_url.as_deref() == Some("https://repacks.example/palworld/"))
        .count();
    assert_eq!(with_post, 1);
    assert!(
        p.report
            .warnings
            .iter()
            .any(|w| w.contains("already used by another game"))
    );
}

#[test]
fn chosen_art_keeps_its_crop_and_a_stale_crop_is_dropped() {
    let mut data = sample();
    let l = data
        .links
        .links
        .get_mut("https://repacks.example/palworld/")
        .unwrap();
    l.art.insert("portrait".into(), "mine.png".into());
    l.art_auto.insert("portrait".into(), "auto.png".into());
    l.art_auto.insert("hero".into(), "hero.png".into());
    let crop = |url: &str| ArtCrop {
        url: url.into(),
        x: 0.1,
        y: 0.0,
        w: 0.8,
        h: 1.0,
        mode: Default::default(),
    };
    l.crops.insert("portrait".into(), crop("mine.png"));
    l.crops.insert("hero".into(), crop("old.png"));
    let p = plan(&data, now());
    let pal = &record(&p, "Palworld").record;
    assert_eq!(pal.art_for("portrait"), Some("mine.png"));
    assert_eq!(pal.art_for("hero"), Some("hero.png"));
    let portrait = pal.art.iter().find(|a| a.shape == "portrait").unwrap();
    assert!(portrait.crop.is_some());
    assert!(
        pal.art
            .iter()
            .find(|a| a.shape == "hero")
            .unwrap()
            .crop
            .is_none()
    );
}

#[test]
fn hidden_games_and_unlinked_downloads_come_along() {
    let mut data = sample();
    let shelved = link("apollo:AAAA", "AAAA", "Hidden Game", r#""D:\x\h.exe""#, "");
    data.links.shelved.insert(shelved.game_key.clone(), shelved);
    let mut extra = palworld_download();
    extra.title = "Hades II v1.0".into();
    extra.href = "https://repacks.example/hades-2/".into();
    extra.installation_info.output_folder = r"D:\Games\Hades II".into();
    data.downloaded.push(extra);
    let p = plan(&data, now());
    assert!(record(&p, "Hidden Game").record.hidden);
    let hades = &record(&p, "Hades II v1.0").record;
    assert_eq!(hades.source, Source::Repack);
    assert_eq!(hades.install.folder.as_deref(), Some(r"D:\Games\Hades II"));
    assert_eq!(hades.streaming.host_app_uuid, None);
}

#[test]
fn an_entry_gone_from_the_host_is_hidden_but_keeps_its_plays() {
    let mut data = sample();
    data.host_apps = Some(vec![
        json!({"uuid": PAL, "name": "Palworld", "cmd": "\"D:\\Games\\Palworld\\Palworld.exe\""}),
    ]);
    let p = plan(&data, now());
    let desk = record(&p, "Desktop");
    assert!(desk.record.hidden);
    assert_eq!(desk.record.streaming.host_app_uuid, None);
    assert_eq!(desk.plays.len(), 1);
    assert!(!record(&p, "Palworld").record.hidden);
}

#[test]
fn host_entries_never_linked_are_imported_once() {
    let mut data = sample();
    data.host_apps = Some(vec![
        json!({"uuid": PAL, "name": "Palworld"}),
        json!({"uuid": "BEEF", "name": "Remote Input", "image-path": "remote-session/input.png"}),
    ]);
    let p = plan(&data, now());
    let remote = &record(&p, "Remote Input").record;
    assert_eq!(remote.kind, Kind::App);
    assert_eq!(remote.source, Source::Host);
    assert_eq!(remote.streaming.host_app_uuid.as_deref(), Some("BEEF"));
}

#[test]
fn blank_titles_fall_back_instead_of_stopping_the_migration() {
    let mut data = sample();
    let mut l = link("apollo:CAFE", "CAFE", "", r#""D:\x\y.exe""#, "");
    l.last_synced.name = "  ".into();
    data.links.links.insert(l.game_key.clone(), l);
    data.host_apps = Some(vec![
        json!({"uuid": PAL, "name": "Palworld"}),
        json!({"uuid": "D00D", "name": ""}),
    ]);
    let mut store = CatalogStore::open_in_memory().unwrap();
    let (report, summary) = run(&mut store, &data, now()).unwrap();
    assert!(report.lines.iter().any(|l| l.title == "apollo:CAFE"));
    assert!(report.lines.iter().any(|l| l.title == "Host entry D00D"));
    assert!(summary.skipped.is_empty());
}

#[test]
fn a_key_used_twice_stays_with_the_first_and_no_play_is_dropped() {
    let mut data = sample();
    // A hidden copy of Palworld under the same key, on another host entry with its own play.
    let shelved = link(
        "https://repacks.example/palworld/",
        "0BAD",
        "Palworld (old)",
        "",
        "",
    );
    data.links.shelved.insert(shelved.game_key.clone(), shelved);
    data.sessions
        .push(session("0BAD", "Palworld (old)", "TV", 12, 13));
    let mut store = CatalogStore::open_in_memory().unwrap();
    let (report, summary) = run(&mut store, &data, now()).unwrap();
    assert!(summary.skipped.is_empty(), "{:?}", summary.skipped);
    assert_eq!(summary.plays, 6);
    assert!(report.warnings.iter().any(|w| w.contains("repeats key")));
}

#[test]
fn a_download_without_a_post_is_not_added_twice() {
    let mut data = sample();
    let mut d = palworld_download();
    d.title = "Loose Game".into();
    d.href = String::new();
    d.installation_info.output_folder = r"D:\Games\Loose".into();
    data.downloaded.push(d);
    let mut store = CatalogStore::open_in_memory().unwrap();
    run(&mut store, &data, now()).unwrap();
    let (_, second) = run(&mut store, &data, now()).unwrap();
    assert!(second.added.is_empty());
}

#[test]
fn the_host_spelling_of_a_uuid_is_kept() {
    let mut data = sample();
    let lower = "abcd-ef01";
    data.links.links.insert(
        "apollo:abcd-ef01".into(),
        link(
            "apollo:abcd-ef01",
            lower,
            "Lower Case",
            r#""D:\l\l.exe""#,
            "",
        ),
    );
    data.sessions
        .push(session("ABCD-EF01", "Lower Case", "TV", 14, 15));
    let p = plan(&data, now());
    let rec = record(&p, "Lower Case");
    assert_eq!(rec.record.streaming.host_app_uuid.as_deref(), Some(lower));
    assert_eq!(rec.plays.len(), 1, "matched regardless of case");
}

#[test]
fn an_empty_host_list_hides_nothing() {
    let mut data = sample();
    data.host_apps = Some(Vec::new());
    let p = plan(&data, now());
    assert!(p.items.iter().all(|i| !i.record.hidden));
    assert_eq!(p.report.warnings.len(), 1);
}

#[test]
fn a_title_match_never_gives_a_folder() {
    let mut data = sample();
    // The update check matched God of War to a post Kynthos also downloaded: still no folder from it.
    let mut d = palworld_download();
    d.title = "God of War v1.0.12".into();
    d.href = "https://repacks.example/god-of-war/".into();
    d.installation_info.output_folder = r"D:\Games\GoW-repack".into();
    data.downloaded.push(d);
    let p = plan(&data, now());
    assert_eq!(record(&p, "God of War").record.install.folder, None);
}

#[test]
fn display_settings_come_from_the_host_unless_it_is_in_a_one_off_shape() {
    let mut data = sample();
    data.host_apps = Some(vec![
        json!({"uuid": PAL, "name": "Palworld", "virtual-display": true, "scale-factor": 130}),
        json!({"uuid": GOW, "name": "God of War", "virtual-display": true,
               "prep-cmd": [{"do": "powershell.exe -File \"x\\kynthos-display-mode.ps1\" -Mode portrait"}]}),
    ]);
    let p = plan(&data, now());
    let pal = &record(&p, "Palworld").record;
    assert!(pal.streaming.virtual_display);
    assert_eq!(pal.streaming.resolution_boost, 130);
    let line = p
        .report
        .lines
        .iter()
        .find(|l| l.title == "Palworld")
        .unwrap();
    assert!(line.notes.iter().any(|n| n.contains("taken from the host")));
    let gow = &record(&p, "God of War").record;
    assert!(
        !gow.streaming.virtual_display,
        "a one-off portrait launch is not kept"
    );
}

#[test]
fn versions_are_read_from_repack_titles() {
    assert_eq!(
        version_in("Palworld v1.0.4.102642 + Bonus OST").as_deref(),
        Some("v1.0.4.102642")
    );
    assert_eq!(
        version_in("ELDEN RING: Shadow of the Erdtree Deluxe Edition, v1.12/v1.12.1 + 9 DLCs")
            .as_deref(),
        Some("v1.12/v1.12.1")
    );
    assert_eq!(
        version_in("God of War (v1.0.12, Update 13)").as_deref(),
        Some("v1.0.12")
    );
    assert_eq!(version_in("It Takes Two + Online Co-Op"), None);
    assert_eq!(version_in("Valheim"), None);
}

#[test]
fn running_twice_adds_nothing_twice() {
    let data = sample();
    let mut store = CatalogStore::open_in_memory().unwrap();
    let (report, first) = run(&mut store, &data, now()).unwrap();
    assert_eq!(first.added.len(), 8);
    assert_eq!(first.plays, report.plays());
    let (_, second) = run(&mut store, &data, now()).unwrap();
    assert!(second.added.is_empty());
    assert_eq!(second.skipped.len(), 8);
    let games = store
        .list(&ListFilter {
            kind: Some(Kind::Game),
            include_hidden: true,
        })
        .unwrap();
    assert_eq!(games.len(), 6);
    let pal = store.find_by_host_app(PAL).unwrap().unwrap();
    let stats: Stats = store.stats(&pal.id).unwrap();
    assert_eq!(stats.plays, 2);
    assert_eq!(stats.total_seconds, 3 * 3600);
    assert_eq!(
        stats.last_place,
        Some(Place::Stream("Sharp Google TV".into()))
    );
}

#[test]
fn a_damaged_file_stops_the_migration() {
    let dir = std::env::temp_dir().join(format!("kynthos-migration-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(dir.join("apollo")).unwrap();
    std::fs::write(dir.join("apollo/links.json"), b"{ not json").unwrap();
    let err = LegacyData::load_from(&dir, None).unwrap_err();
    assert!(matches!(err, MigrationError::Damaged { .. }), "{err}");
    std::fs::remove_dir_all(&dir).unwrap();
}

#[test]
fn missing_files_are_empty_and_reported() {
    let dir = std::env::temp_dir().join(format!("kynthos-migration-{}", uuid::Uuid::new_v4()));
    std::fs::create_dir_all(&dir).unwrap();
    let data = LegacyData::load_from(&dir, None).unwrap();
    assert_eq!(data.missing_files.len(), 5);
    let p = plan(&data, now());
    assert!(p.items.is_empty());
    std::fs::remove_dir_all(&dir).unwrap();
}

/// Migrates a COPY of the real data: `KYNTHOS_MIGRATION_DIR` is a copied config folder. Writes `catalog.sqlite`,
/// `catalog.json` and `migration-report.txt` into it. Run with `--ignored --nocapture`.
#[test]
#[ignore]
fn migrate_a_copy_of_the_real_data() {
    let dir =
        PathBuf::from(std::env::var("KYNTHOS_MIGRATION_DIR").expect("set KYNTHOS_MIGRATION_DIR"));
    let host_apps = std::env::var("KYNTHOS_HOST_APPS").ok().map(|f| {
        let v: Value = serde_json::from_slice(&std::fs::read(f).unwrap()).unwrap();
        v.get("apps")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default()
    });
    let data = LegacyData::load_from(&dir, host_apps).unwrap();
    let db = dir.join("catalog.sqlite");
    let _ = std::fs::remove_file(&db);
    let mut store = CatalogStore::open(&db).unwrap();
    let (report, summary) = run(&mut store, &data, Utc::now()).unwrap();
    store.export_json(&dir.join("catalog.json")).unwrap();
    let text = format!(
        "{}\nimported: {} records, {} plays, {} skipped\n",
        report.to_text(),
        summary.added.len(),
        summary.plays,
        summary.skipped.len()
    );
    std::fs::write(dir.join("migration-report.txt"), &text).unwrap();
    println!("{text}");
}
