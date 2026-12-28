//! Tests for the one-way host sync, against entries shaped like a real host list (2026-11-10).

use super::*;
use crate::client::AppsResponse;
use chrono::Utc;
use kynthos_catalog::Emulator;
use std::sync::Mutex;

const PAL: &str = "F8376A95-AF76-7827-9501-0FE6CA367C8E";
const TOTK: &str = "A53DDAB0-F9A2-DA2E-240C-C41C7B6EB858";
const DESK: &str = "5E89139A-C0DC-1A2E-9517-6FD2F858734D";
const WINDESK: &str = "E82E844C-F5CC-D422-BD11-8C9E403627B4";

fn display_prep(mode: &str) -> Value {
    let run = |m: &str| {
        format!(
            r#"powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "C:\cfg\kynthos-display-mode.ps1" -Mode {m}"#
        )
    };
    json!({"do": run(mode), "undo": run("landscape"), "elevated": false})
}

fn tidy() -> Value {
    crate::profile::apollo_tidy_prep_cmd(Path::new(r"C:\Program Files\Apollo\config"))
}

/// Four entries as the host stores them: different quoting, host-only settings, prep steps, a hand-made step.
fn recorded() -> AppsResponse {
    AppsResponse {
        apps: vec![
            json!({"name": "Palworld", "uuid": PAL, "cmd": r#""D:\Games\Palworld\Palworld.exe""#,
                   "working-dir": r#""D:\Games\Palworld""#, "image-path": "", "elevated": true,
                   "virtual-display": true}),
            json!({"name": "The Legend of Zelda: Tears of the Kingdom", "uuid": TOTK,
                   "cmd": r#""D:\Games\TotK\totk.exe""#, "working-dir": r"D:\Games\TotK",
                   "auto-detach": true, "exit-timeout": 5, "elevated": true, "scale-factor": 100,
                   "prep-cmd": [display_prep("landscape"), tidy(),
                                {"do": "my-own-step.cmd", "undo": "", "elevated": false}]}),
            json!({"name": "Desktop", "uuid": DESK, "image-path": "desktop.png", "scale-factor": 100,
                   "virtual-display": false, "allow-client-commands": false}),
            json!({"name": "Windows Desktop", "uuid": WINDESK,
                   "cmd": "", "working-dir": r"C:\Windows\System32",
                   "elevated": true}),
        ],
        current_app: String::new(),
        ..Default::default()
    }
}

fn ctx() -> SyncContext {
    SyncContext {
        display_script: Some(PathBuf::from(r"C:\cfg\kynthos-display-mode.ps1")),
        host_config_dir: PathBuf::from(r"C:\Program Files\Apollo\config"),
        backup_script: Some(PathBuf::from(r"C:\cfg\kynthos-save-backup.ps1")),
        saves_root: PathBuf::from(r"D:\Backups\Saves"),
        covers: HashMap::new(),
        held: HashSet::new(),
        play_hook: None,
        hooked: HashSet::new(),
    }
}

/// The catalog as the migration leaves it: one record per host entry, mirroring it.
fn mirrored(host: &AppsResponse) -> Vec<GameRecord> {
    host.apps
        .iter()
        .map(|a| import_record(a, Utc::now()).unwrap())
        .collect()
}

fn find<'a>(recs: &'a mut [GameRecord], uuid: &str) -> &'a mut GameRecord {
    recs.iter_mut()
        .find(|r| r.streaming.host_app_uuid.as_deref() == Some(uuid))
        .unwrap()
}

#[test]
fn a_catalog_that_matches_the_host_changes_nothing() {
    let host = recorded();
    let p = plan(&mirrored(&host), &[], &host, &ctx());
    assert!(p.is_empty(), "{:#?}", p.changes);
    assert!(p.problems.is_empty() && p.deferred.is_empty());
}

#[test]
fn steps_keep_their_order_so_a_sync_never_churns() {
    let mut app =
        json!({"prep-cmd": [{"do": "mine-first"}, display_prep("landscape"), {"do": "mine-last"}]});
    set_step(
        &mut app,
        DISPLAY_SCRIPT_NAME,
        Some(display_prep("portrait")),
    );
    let steps = app["prep-cmd"].as_array().unwrap();
    assert_eq!(steps[0]["do"], "mine-first");
    assert!(steps[1]["do"].as_str().unwrap().contains("-Mode portrait"));
    assert_eq!(steps[2]["do"], "mine-last");
    set_step(&mut app, DISPLAY_SCRIPT_NAME, None);
    assert_eq!(app["prep-cmd"].as_array().unwrap().len(), 2);
    let mut bare = json!({"name": "x"});
    set_step(&mut bare, "kynthos-save-backup.ps1", None);
    assert!(bare.get("prep-cmd").is_none(), "no empty list is added");
}

#[test]
fn kynthos_wins_for_its_own_fields() {
    let host = recorded();
    let mut recs = mirrored(&host);
    find(&mut recs, PAL).title = "Palworld (mine)".into();
    find(&mut recs, PAL).install.arguments = "-NoSteam".into();
    let p = plan(&recs, &[], &host, &ctx());
    assert_eq!(p.changes.len(), 1);
    let HostChange::Update { fields, app, .. } = &p.changes[0] else {
        panic!("{:?}", p.changes)
    };
    assert_eq!(fields, &["name", "cmd"]);
    assert_eq!(app["name"], "Palworld (mine)");
    assert_eq!(app["cmd"], r#""D:\Games\Palworld\Palworld.exe" -NoSteam"#);
}

#[test]
fn settings_kynthos_does_not_manage_stay_as_the_host_has_them() {
    let host = recorded();
    let mut recs = mirrored(&host);
    find(&mut recs, TOTK).title = "TotK".into();
    let p = plan(&recs, &[], &host, &ctx());
    let HostChange::Update { app, .. } = &p.changes[0] else {
        panic!()
    };
    assert_eq!(app["auto-detach"], true);
    assert_eq!(app["exit-timeout"], 5);
    assert_eq!(app["elevated"], true);
    let prep = app["prep-cmd"].as_array().unwrap();
    assert!(
        prep.iter().any(|c| c["do"] == "my-own-step.cmd"),
        "a hand-made step is kept"
    );
}

#[test]
fn a_streaming_game_is_left_until_the_stream_ends() {
    let mut host = recorded();
    host.current_app = PAL.to_lowercase();
    let mut recs = mirrored(&host);
    find(&mut recs, PAL).title = "Renamed".into();
    let p = plan(&recs, &[], &host, &ctx());
    assert!(p.changes.is_empty());
    assert_eq!(
        p.deferred,
        vec![("Renamed".to_string(), "it is streaming now".to_string())]
    );
}

#[test]
fn a_new_game_gets_an_entry_with_kynthos_defaults() {
    let host = recorded();
    let mut recs = mirrored(&host);
    let mut g = GameRecord::draft("Elden Ring", Kind::Game, Source::Host, Utc::now());
    g.install.program = Some(r"C:\Users\Example\AppData\Local\Programs\me3\bin\me3.exe".into());
    g.install.arguments =
        r#"launch -g eldenring --exe "D:\Games\ELDEN RING\Game\eldenring.exe""#.into();
    let mut ctx = ctx();
    ctx.covers
        .insert(g.id.clone(), r"C:\cfg\covers\kynthos_er.png".into());
    recs.push(g.clone());
    let p = plan(&recs, &[], &host, &ctx);
    let HostChange::Create { app, game_id, .. } = &p.changes[0] else {
        panic!("{:?}", p.changes)
    };
    assert_eq!(game_id, &g.id);
    assert_eq!(
        app["cmd"],
        r#""C:\Users\Example\AppData\Local\Programs\me3\bin\me3.exe" launch -g eldenring --exe "D:\Games\ELDEN RING\Game\eldenring.exe""#
    );
    assert_eq!(
        app["working-dir"],
        r#""C:\Users\Example\AppData\Local\Programs\me3\bin""#
    );
    assert_eq!(app["image-path"], r"C:\cfg\covers\kynthos_er.png");
    assert_eq!(
        app["auto-detach"], true,
        "the host defaults Kynthos has always used"
    );
    assert_eq!(app["gamepad"], "x360");
}

#[test]
fn hidden_games_and_apps_without_an_entry_are_not_created() {
    let host = recorded();
    let mut recs = mirrored(&host);
    let mut hidden = GameRecord::draft("Hidden", Kind::Game, Source::Manual, Utc::now());
    hidden.install.program = Some(r"D:\Games\H\h.exe".into());
    hidden.hidden = true;
    let mut app = GameRecord::draft("Wallpaper Engine", Kind::App, Source::Manual, Utc::now());
    app.install.program = Some(r"D:\WE\we.exe".into());
    recs.extend([hidden, app]);
    assert!(plan(&recs, &[], &host, &ctx()).is_empty());
}

#[test]
fn a_removed_game_loses_its_entry_and_unknown_entries_are_imported_once() {
    let mut host = recorded();
    host.apps
        .push(json!({"name": "Made In The Web Page", "uuid": "AAAA-1", "cmd": r#""D:\x\y.exe""#}));
    let mut recs = mirrored(&recorded());
    let gone = recs.remove(0);
    let p = plan(&recs, std::slice::from_ref(&gone), &host, &ctx());
    assert!(p.changes.contains(&HostChange::Delete {
        game_id: gone.id.clone(),
        title: "Palworld".into(),
        uuid: PAL.into()
    }));
    let imports: Vec<_> = p
        .changes
        .iter()
        .filter_map(|c| match c {
            HostChange::Import { uuid, app } => Some((uuid.clone(), app.clone())),
            _ => None,
        })
        .collect();
    assert_eq!(imports.len(), 1);
    let rec = import_record(&imports[0].1, Utc::now()).unwrap();
    assert_eq!(rec.kind, Kind::Game);
    assert_eq!(rec.install.program.as_deref(), Some(r"D:\x\y.exe"));
    assert_eq!(rec.keys, vec!["apollo:AAAA-1".to_string()]);
}

#[test]
fn portrait_turns_on_the_virtual_display_and_the_display_step() {
    let host = recorded();
    let mut recs = mirrored(&host);
    find(&mut recs, PAL).streaming.orientation = Orientation::Portrait;
    let p = plan(&recs, &[], &host, &ctx());
    let HostChange::Update { app, fields, .. } = &p.changes[0] else {
        panic!()
    };
    assert!(fields.contains(&"prep-cmd"));
    assert_eq!(app["virtual-display"], true);
    let prep = app["prep-cmd"].as_array().unwrap();
    assert!(
        prep.iter()
            .any(|c| c["do"].as_str().unwrap().contains("-Mode portrait"))
    );
    assert!(
        prep.iter()
            .any(|c| c["do"].as_str().unwrap().contains("apps.json.bak_"))
    );
}

#[test]
fn a_save_backup_step_uses_the_launchers_folder_and_goes_when_turned_off() {
    let host = recorded();
    let mut recs = mirrored(&host);
    let pal = find(&mut recs, PAL);
    pal.title = "Palworld:  Feybreak".into();
    pal.install.save_folder = Some(r"C:\Users\Example\AppData\Local\Pal\Saved".into());
    pal.install.backup_saves_first = true;
    let p = plan(&recs, &[], &host, &ctx());
    let HostChange::Update { app, .. } = &p.changes[0] else {
        panic!()
    };
    let step = app["prep-cmd"][0]["do"].as_str().unwrap();
    assert!(
        step.contains(r#"-Dest "D:\Backups\Saves\Palworld_ Feybreak""#),
        "{step}"
    );
    assert!(step.contains(r#"-Name "Palworld_ Feybreak""#), "{step}");

    let mut host2 = recorded();
    host2.apps[0] = app.clone();
    find(&mut recs, PAL).install.backup_saves_first = false;
    let p2 = plan(&recs, &[], &host2, &ctx());
    let HostChange::Update { app, .. } = &p2.changes[0] else {
        panic!()
    };
    assert!(
        app.get("prep-cmd")
            .and_then(Value::as_array)
            .is_none_or(Vec::is_empty)
    );
}

#[test]
fn an_emulator_game_starts_the_emulator_with_the_game_file() {
    let mut g = GameRecord::draft("TotK Switch", Kind::Game, Source::Emulator, Utc::now());
    g.install.emulator = Some(Emulator {
        program: r"D:\Emu\Ryujinx\Ryujinx.exe".into(),
        game_file: r"D:\Roms\totk.nsp".into(),
        arguments: "--fullscreen".into(),
    });
    let app = desired_entry(&g, None, &ctx()).unwrap();
    assert_eq!(
        app["cmd"],
        r#""D:\Emu\Ryujinx\Ryujinx.exe" --fullscreen "D:\Roms\totk.nsp""#
    );
    assert_eq!(app["working-dir"], r#""D:\Emu\Ryujinx""#);
}

struct FakeHost {
    apps: Mutex<Vec<Value>>,
    fail_on: Option<String>,
}

impl HostApi for FakeHost {
    async fn apps(&self) -> Result<AppsResponse, ApolloError> {
        Ok(AppsResponse {
            apps: self.apps.lock().unwrap().clone(),
            ..Default::default()
        })
    }
    async fn save_app(&self, app: &Value) -> Result<(), ApolloError> {
        if self.fail_on.as_deref() == app["name"].as_str() {
            return Err(ApolloError::Other("refused".into()));
        }
        let mut apps = self.apps.lock().unwrap();
        let uuid = app_uuid(app).unwrap_or_default();
        match apps
            .iter_mut()
            .find(|a| app_uuid(a).unwrap_or_default() == uuid)
        {
            Some(a) => *a = app.clone(),
            None => apps.push(app.clone()),
        }
        Ok(())
    }
    async fn create_app(&self, app: &Value) -> Result<String, ApolloError> {
        let mut a = app.clone();
        a["uuid"] = json!("NEW-1");
        self.apps.lock().unwrap().push(a);
        Ok("NEW-1".into())
    }
    async fn delete_app(&self, uuid: &str) -> Result<(), ApolloError> {
        self.apps
            .lock()
            .unwrap()
            .retain(|a| app_uuid(a).as_deref() != Some(uuid));
        Ok(())
    }
    async fn connected_clients(&self) -> Result<Vec<String>, ApolloError> {
        Ok(Vec::new())
    }
    async fn close_app(&self) -> Result<(), ApolloError> {
        Ok(())
    }
}

#[tokio::test]
async fn applying_a_plan_makes_the_host_match_and_one_failure_stops_nothing() {
    let host = FakeHost {
        apps: Mutex::new(recorded().apps),
        fail_on: Some("Broken Name".into()),
    };
    let mut recs = mirrored(&recorded());
    find(&mut recs, PAL).title = "Palworld 2".into();
    find(&mut recs, TOTK).title = "Broken Name".into();
    let mut g = GameRecord::draft("New Game", Kind::Game, Source::Manual, Utc::now());
    g.install.program = Some(r"D:\Games\New\new.exe".into());
    recs.push(g.clone());

    let p = plan(&recs, &[], &host.apps().await.unwrap(), &ctx());
    let report = apply(&host, &p).await;
    assert_eq!(report.updated, vec!["Palworld 2".to_string()]);
    assert_eq!(report.created, vec![(g.id.clone(), "NEW-1".to_string())]);
    assert_eq!(report.failed.len(), 1);

    // What the caller does next: store the new uuid, then a second sync only retries the failed one.
    let new = recs.iter_mut().find(|r| r.id == g.id).unwrap();
    new.streaming.host_app_uuid = Some("NEW-1".into());
    let again = plan(&recs, &[], &host.apps().await.unwrap(), &ctx());
    assert_eq!(again.changes.len(), 1, "{:#?}", again.changes);
    assert!(
        matches!(&again.changes[0], HostChange::Update { title, .. } if title == "Broken Name")
    );
}

#[test]
fn an_entry_made_earlier_whose_id_was_lost_is_taken_back_not_made_twice() {
    let mut host = recorded();
    // The host has an entry for a game the catalog has no id for (a create that failed half way).
    host.apps
        .push(json!({"name": "Hades II", "uuid": "ORPHAN-1",
        "cmd": r#""D:\Games\Hades II\Hades2.exe""#, "working-dir": r#""D:\Games\Hades II""#}));
    let mut recs = mirrored(&recorded());
    let mut g = GameRecord::draft("Hades II", Kind::Game, Source::Manual, Utc::now());
    g.install.program = Some(r"D:\Games\Hades II\Hades2.exe".into());
    recs.push(g.clone());
    let p = plan(&recs, &[], &host, &ctx());
    assert_eq!(
        p.changes,
        vec![HostChange::Adopt {
            game_id: g.id,
            title: "Hades II".into(),
            uuid: "ORPHAN-1".into()
        }],
        "no Create, no Import"
    );
}

#[test]
fn a_removed_record_never_deletes_an_entry_a_live_game_uses() {
    let host = recorded();
    let recs = mirrored(&host);
    let mut ghost = recs[0].clone();
    ghost.id = GameId::new();
    let p = plan(&recs, std::slice::from_ref(&ghost), &host, &ctx());
    assert!(p.is_empty(), "{:?}", p.changes);
}

#[test]
fn an_empty_host_answer_changes_nothing() {
    let recs = mirrored(&recorded());
    let p = plan(&recs, &[], &AppsResponse::default(), &ctx());
    assert!(p.is_empty());
    assert_eq!(p.problems.len(), 1);
}

#[test]
fn a_missing_backup_script_leaves_existing_backup_steps_alone() {
    let host = recorded();
    let mut recs = mirrored(&host);
    let pal = find(&mut recs, PAL);
    pal.install.save_folder = Some(r"C:\Saves\Pal".into());
    pal.install.backup_saves_first = true;
    let first = plan(&recs, &[], &host, &ctx());
    let HostChange::Update { app, .. } = &first.changes[0] else {
        panic!()
    };
    let mut host2 = recorded();
    host2.apps[0] = app.clone();
    let mut no_script = ctx();
    no_script.backup_script = None;
    assert!(
        plan(&recs, &[], &host2, &no_script).is_empty(),
        "the step stays while the script cannot be found"
    );
}

#[test]
fn a_kynthos_step_keeps_fields_added_in_the_host_page_and_hand_made_steps_are_never_taken() {
    let mut extra = display_prep("landscape");
    extra["elevated"] = json!(true);
    extra["note"] = json!("added by hand");
    let mut app = json!({"prep-cmd": [extra, {"do": "echo uses kynthos-display-mode.ps1 too"}]});
    set_step(
        &mut app,
        DISPLAY_SCRIPT_NAME,
        Some(display_prep("portrait")),
    );
    let steps = app["prep-cmd"].as_array().unwrap();
    assert_eq!(steps[0]["note"], "added by hand");
    assert!(steps[0]["do"].as_str().unwrap().contains("-Mode portrait"));
    assert_eq!(steps[1]["do"], "echo uses kynthos-display-mode.ps1 too");
    set_step(&mut app, DISPLAY_SCRIPT_NAME, None);
    assert_eq!(app["prep-cmd"].as_array().unwrap().len(), 1);
}

/// By hand: what the first sync would change on a real host, from the catalog the migration builds from a
/// copy of his files. `KYNTHOS_MIGRATION_DIR` holds the copy and `catalog.sqlite`; `KYNTHOS_HOST_APPS` the host's
/// `apps.json` copy. Writes nothing anywhere.
#[test]
#[ignore]
fn first_sync_on_the_real_data() {
    use kynthos_catalog::{CatalogStore, ListFilter};
    let dir = PathBuf::from(std::env::var("KYNTHOS_MIGRATION_DIR").unwrap());
    let host: AppsResponse = serde_json::from_slice(
        &std::fs::read(std::env::var("KYNTHOS_HOST_APPS").unwrap()).unwrap(),
    )
    .unwrap();
    let store = CatalogStore::open(&dir.join("catalog.sqlite")).unwrap();
    let records = store
        .list(&ListFilter {
            kind: None,
            include_hidden: true,
        })
        .unwrap();
    let ctx = SyncContext {
        display_script: Some(crate::extras::display_script_path()),
        host_config_dir: crate::host::current().config_dir,
        backup_script: Some(crate::extras::backup_script_path()),
        saves_root: dir.join("save-backups"),
        covers: HashMap::new(),
        held: HashSet::new(),
        play_hook: None,
        hooked: HashSet::new(),
    };
    let p = plan(&records, &[], &host, &ctx);
    println!(
        "{} records, {} host entries",
        records.len(),
        host.apps.len()
    );
    for c in &p.changes {
        match c {
            HostChange::Update { title, fields, .. } => println!("UPDATE {title}: {fields:?}"),
            HostChange::Create { title, .. } => println!("CREATE {title}"),
            HostChange::Delete { title, .. } => println!("DELETE {title}"),
            HostChange::Adopt { title, .. } => println!("ADOPT {title}"),
            HostChange::Import { app, .. } => println!("IMPORT {}", app["name"]),
        }
    }
    println!("deferred {:?}\nproblems {:?}", p.deferred, p.problems);
}

#[test]
fn a_game_with_steps_gets_the_play_hook_and_loses_it_again() {
    use crate::play_hook::SCRIPT_NAME;
    let rec = GameRecord::draft(
        "Some Game",
        kynthos_catalog::Kind::Game,
        kynthos_catalog::Source::Manual,
        Utc::now(),
    );
    let mut hooked = ctx();
    let rec = {
        let mut r = rec;
        r.install.program = Some(r"D:\Games\Some Game\game.exe".into());
        r
    };
    hooked.play_hook = Some((
        r"C:\cfg\kynthos-play-hook.ps1".into(),
        r"C:\cfg\hook.key".into(),
    ));
    hooked.hooked.insert(rec.id.clone());
    let with = desired_entry(&rec, None, &hooked).unwrap();
    let steps = with["prep-cmd"].as_array().unwrap();
    let ours = |c: &&serde_json::Value| c["do"].as_str().unwrap_or_default().contains(SCRIPT_NAME);
    assert_eq!(steps.iter().filter(ours).count(), 1);
    assert!(
        steps.iter().find(ours).unwrap()["undo"]
            .as_str()
            .unwrap()
            .contains("-Phase after")
    );
    hooked.hooked.clear();
    let without = desired_entry(&rec, Some(&with), &hooked).unwrap();
    assert_eq!(
        without["prep-cmd"]
            .as_array()
            .unwrap()
            .iter()
            .filter(ours)
            .count(),
        0
    );
}

#[test]
fn steps_written_with_the_old_script_names_are_still_ours() {
    use crate::profile::names_script;
    let old = r#"powershell.exe -File "C:\x\fit-save-backup.ps1" -Dest "D:\y""#;
    assert!(names_script(old, "kynthos-save-backup.ps1"));
    assert!(!names_script(old, "kynthos-display-mode.ps1"));
    let app = json!({ "prep-cmd": [{ "do": old, "undo": "" }] });
    let cleared = crate::profile::with_prep_cmd(&app, "kynthos-save-backup.ps1", None);
    assert!(cleared.get("prep-cmd").is_none());
}

#[test]
fn a_keep_alive_ping_is_taken_off_and_never_put_back() {
    let mut host = recorded();
    host.apps[3]["cmd"] = json!(r#""C:\Windows\System32\PING.EXE" -t 127.0.0.1"#);
    let windesk = &host.apps[3];
    let rec = import_record(windesk, Utc::now()).unwrap();
    let desired = desired_entry(&rec, Some(windesk), &ctx()).unwrap();
    assert_eq!(desired["cmd"], "");
    assert_eq!(differing(windesk, &desired), ["cmd"]);
    // Once it is gone the old record asks for nothing more.
    let again = desired_entry(&rec, Some(&desired), &ctx()).unwrap();
    assert!(differing(&desired, &again).is_empty());
}
