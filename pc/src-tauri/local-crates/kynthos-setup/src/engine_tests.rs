//! Whole-wizard runs against the fake PC, fake host and fake installer.
//! Nothing here touches the real machine, the real host or Credential Manager.

use crate::backend::SetupBackend;
use crate::dirs::Dirs;
use crate::engine::{
    EngineConfig, Events, FailedEvent, NullEvents, ProgressEvent, SetupEngine, StateEvent,
};
use crate::fake::{FakeBackend, FakeConfig};
use crate::persist::PersistStore;
use crate::state::{SetupState, Trigger};
use kynthos_apollo::client::ApolloClient;
use std::sync::{Arc, Mutex};
use std::time::Duration;

#[derive(Default)]
struct Collect(Mutex<Vec<String>>);

impl Collect {
    fn all(&self) -> Vec<String> {
        self.0.lock().unwrap().clone()
    }
}

impl Events for Collect {
    fn progress(&self, ev: ProgressEvent) {
        self.0
            .lock()
            .unwrap()
            .push(format!("progress:{}:{}", ev.step_id, ev.status));
    }
    fn state(&self, ev: StateEvent) {
        self.0.lock().unwrap().push(format!("state:{}", ev.state));
    }
    fn failed(&self, ev: FailedEvent) {
        self.0.lock().unwrap().push(format!("failed:{}", ev.code));
    }
}

struct Rig {
    engine: Arc<SetupEngine<FakeBackend>>,
    events: Arc<Collect>,
    dirs: Dirs,
    _tmp: tempfile::TempDir,
}

async fn rig_with(cfg: FakeConfig, engine_cfg: EngineConfig) -> Rig {
    let tmp = tempfile::tempdir().unwrap();
    let dirs = Dirs::for_root(tmp.path());
    let backend = FakeBackend::start(dirs.clone(), cfg).await.unwrap();
    let events = Arc::new(Collect::default());
    let engine = Arc::new(SetupEngine::new(backend, &dirs, events.clone(), engine_cfg));
    Rig {
        engine,
        events,
        dirs,
        _tmp: tmp,
    }
}

async fn rig(cfg: FakeConfig) -> Rig {
    rig_with(cfg, EngineConfig::fast()).await
}

/// Check, then run the pipeline to its end.
async fn run_all(r: &Rig) {
    r.engine.run_check(None).await.unwrap();
    r.engine.run_pipeline().await.unwrap();
}

fn failure_code(r: &Rig) -> String {
    r.engine.status().failure.expect("a failure").code
}

fn row_status(r: &Rig, id: &str) -> String {
    r.engine
        .status()
        .steps
        .into_iter()
        .find(|s| s.id == id)
        .unwrap()
        .status
}

#[tokio::test]
async fn a_full_run_reaches_connect_devices_and_keeps_the_password_private() {
    let r = rig(FakeConfig::default()).await;
    run_all(&r).await;
    assert_eq!(r.engine.state(), SetupState::ConnectDevices);

    let status = r.engine.status();
    assert_eq!(status.mode, "fake");
    assert_eq!(status.step, 3);
    assert!(status.steps.iter().all(|s| s.status == "done"));
    assert!(status.failure.is_none());

    let (user, pass) = r.engine.backend().saved_login().expect("login saved");
    assert!(user.starts_with("kynthos-"));
    assert!(pass.len() >= 24);
    assert!(r.engine.persisted().host_login_saved);
    assert!(r.engine.backend().host_has_login());

    let requests = r.engine.backend().requests();
    assert_eq!(
        requests
            .iter()
            .filter(|q| *q == "POST /api/password")
            .count(),
        1
    );
    assert!(requests.iter().any(|q| q == "POST /api/auth/login"));
    assert_eq!(
        r.engine.backend().config_posts().len(),
        1,
        "defaults applied once"
    );
    assert_eq!(r.engine.backend().install_calls(), 1);

    // The password is in no file setup wrote and not in the support text.
    for file in [r.dirs.state_file(), r.dirs.log_file()] {
        let text = std::fs::read_to_string(&file).unwrap();
        assert!(!text.contains(&pass), "{file:?}");
        assert!(!text.contains(&user), "{file:?}");
    }
    let details = r.engine.support_details();
    assert!(!details.contains(&pass) && !details.contains(&user));
    assert!(details.contains("state: connectDevices"));
    let events = r.events.all().join(",");
    assert!(!events.contains(&pass));

    // The two wizard buttons after the install.
    assert_eq!(r.engine.continue_setup().unwrap().state, "ready");
    assert_eq!(r.engine.continue_setup().unwrap().state, "done");
}

#[tokio::test]
async fn the_state_goes_through_every_stage_in_order() {
    let r = rig(FakeConfig::default()).await;
    run_all(&r).await;
    let states: Vec<String> = r
        .events
        .all()
        .into_iter()
        .filter_map(|e| e.strip_prefix("state:").map(str::to_string))
        .collect();
    assert_eq!(
        states,
        [
            "welcome",
            "checking",
            "checkResult",
            "readyToInstall",
            "downloading",
            "verifying",
            "installing",
            "waitingForHost",
            "creatingLogin",
            "configuring",
            "verifyingHost",
            "connectDevices"
        ]
    );
    let events = r.events.all();
    assert!(events.contains(&"progress:download:done".to_string()));
    assert!(events.contains(&"progress:install:done".to_string()));
}

#[tokio::test]
async fn the_check_classifies_a_weak_pc_as_needs_attention_and_a_good_one_as_ready() {
    let good = rig(FakeConfig::default()).await;
    let report = good.engine.run_check(None).await.unwrap();
    assert!(report.can_continue);
    assert_eq!(good.engine.state(), SetupState::ReadyToInstall);

    let weak = rig(FakeConfig {
        gpu: "intel".into(),
        free_bytes: 4 * crate::check::GIB,
        ..FakeConfig::default()
    })
    .await;
    let report = weak.engine.run_check(Some("c:".into())).await.unwrap();
    assert_eq!(weak.engine.state(), SetupState::NeedsAttention);
    assert!(report.can_continue);
    assert_eq!(report.disk.drive, "C:");
    assert_eq!(weak.engine.persisted().drive.as_deref(), Some("C:"));
    // "Continue anyway" can still start the install.
    weak.engine.run_pipeline().await.unwrap();
    assert_eq!(weak.engine.state(), SetupState::ConnectDevices);
}

#[tokio::test]
async fn an_invalid_drive_is_refused_in_plain_words() {
    let r = rig(FakeConfig::default()).await;
    let e = r
        .engine
        .run_check(Some("D:\\games".into()))
        .await
        .unwrap_err();
    assert_eq!(e.code, "invalidDrive");
    assert_eq!(r.engine.state(), SetupState::Welcome);
}

#[tokio::test]
async fn saying_no_to_windows_fails_softly_and_try_again_works() {
    let r = rig(FakeConfig {
        install_exit: 1223,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    assert_eq!(r.engine.state(), SetupState::Failed);
    assert_eq!(failure_code(&r), "uacCancelled");
    let f = r.engine.status().failure.unwrap();
    assert!(f.can_retry);
    assert_eq!(f.help_action.as_deref(), Some("tryAgain"));
    assert_eq!(row_status(&r, "install"), "failed");
    assert_eq!(row_status(&r, "download"), "done");
    assert!(r.events.all().contains(&"failed:uacCancelled".to_string()));
    assert!(
        !r.dirs.data.join("fake-installed.marker").exists(),
        "nothing was installed"
    );

    r.engine.backend().set_install_exit(0);
    r.engine.prepare_retry().unwrap();
    r.engine.run_pipeline().await.unwrap();
    assert_eq!(r.engine.state(), SetupState::ConnectDevices);
    assert_eq!(r.engine.backend().install_calls(), 2);
}

#[tokio::test]
async fn a_restart_request_stops_at_restart_needed_and_start_carries_on() {
    let r = rig(FakeConfig {
        install_exit: 3010,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    assert_eq!(r.engine.state(), SetupState::RestartNeeded);
    assert_eq!(row_status(&r, "install"), "done");
    assert_eq!(row_status(&r, "login"), "todo");
    assert!(r.engine.persisted().engine.installed_at.is_some());

    r.engine.restart_pc().unwrap();
    assert!(r.engine.backend().restart_requested());

    // After the restart the app starts again from the saved state.
    let again = SetupEngine::new(
        FakeBackend::start(
            r.dirs.clone(),
            FakeConfig {
                engine_preinstalled: true,
                ..FakeConfig::default()
            },
        )
        .await
        .unwrap(),
        &r.dirs,
        Arc::new(NullEvents),
        EngineConfig::fast(),
    );
    assert_eq!(
        again.state(),
        SetupState::RestartNeeded,
        "the restart the installer asked for is kept across the reboot"
    );
    again.run_pipeline().await.unwrap();
    assert_eq!(again.state(), SetupState::ConnectDevices);
    assert_eq!(
        again.backend().install_calls(),
        0,
        "engine was already there"
    );
}

#[tokio::test]
async fn the_check_can_be_run_again_from_the_restart_screen_and_cancel_goes_back() {
    let r = rig(FakeConfig {
        install_exit: 3010,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    assert_eq!(r.engine.state(), SetupState::RestartNeeded);
    r.engine.run_check(None).await.unwrap();
    assert_eq!(r.engine.state(), SetupState::ReadyToInstall);
    // Start again: the engine is there, so the install is skipped and setup goes on.
    r.engine.run_pipeline().await.unwrap();
    assert_eq!(r.engine.state(), SetupState::ConnectDevices);
    assert_eq!(r.engine.backend().install_calls(), 1);

    let r = rig(FakeConfig {
        install_exit: 3010,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    r.engine.fire(Trigger::Cancel).unwrap();
    assert_eq!(r.engine.state(), SetupState::ReadyToInstall);
}

#[tokio::test]
async fn start_from_restart_needed_goes_straight_to_the_host() {
    let r = rig(FakeConfig {
        install_exit: 3010,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    assert_eq!(r.engine.state(), SetupState::RestartNeeded);
    r.engine.run_pipeline().await.unwrap();
    assert_eq!(r.engine.state(), SetupState::ConnectDevices);
    assert_eq!(r.engine.backend().install_calls(), 1);
}

#[tokio::test]
async fn a_blocked_download_offers_the_manual_way_and_i_installed_it_continues() {
    let r = rig(FakeConfig {
        download_fail: true,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    assert_eq!(r.engine.state(), SetupState::Failed);
    assert_eq!(failure_code(&r), "downloadFailed");
    let f = r.engine.status().failure.unwrap();
    assert_eq!(f.help_action.as_deref(), Some("openDownloadPage"));
    assert_eq!(row_status(&r, "download"), "failed");
    assert_eq!(row_status(&r, "install"), "todo");

    r.engine.open_download_page().unwrap();
    assert_eq!(
        r.engine.backend().opened_urls(),
        [crate::pins::ENGINE_RELEASE_PAGE]
    );

    // Not installed yet: refused, nothing changes.
    let e = r.engine.mark_installed_manually().await.unwrap_err();
    assert_eq!(e.code, "engineNotFound");
    assert_eq!(r.engine.state(), SetupState::Failed);

    r.engine.backend().install_by_hand();
    let status = r.engine.mark_installed_manually().await.unwrap();
    assert_eq!(status.state, "waitingForHost");
    r.engine.run_pipeline().await.unwrap();
    assert_eq!(r.engine.state(), SetupState::ConnectDevices);
    let steps = r.engine.status().steps;
    assert_eq!(steps[0].status, "skipped");
    assert_eq!(steps[1].status, "skipped");
    assert_eq!(steps[2].status, "done");
    assert_eq!(
        r.engine.backend().extras_calls(),
        1,
        "the firewall step still runs when the engine was installed by hand"
    );
    assert!(r.engine.persisted().extras_done);
}

#[tokio::test]
async fn an_engine_that_was_already_there_still_gets_the_firewall_step_once() {
    let r = rig(FakeConfig {
        engine_preinstalled: true,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    assert_eq!(r.engine.state(), SetupState::ConnectDevices);
    assert_eq!(r.engine.backend().install_calls(), 0);
    assert_eq!(r.engine.backend().extras_calls(), 1);
    // A full install runs the extras inside the install step, never a second time.
    let r = rig(FakeConfig::default()).await;
    run_all(&r).await;
    assert_eq!(r.engine.backend().extras_calls(), 0);
    assert!(r.engine.persisted().extras_done);
}

#[tokio::test]
async fn the_drive_chosen_in_the_check_reaches_the_install_settings() {
    let r = rig(FakeConfig::default()).await;
    assert_eq!(r.engine.backend().games_drive(), None);
    r.engine.run_check(Some("e:".into())).await.unwrap();
    assert_eq!(r.engine.backend().games_drive().as_deref(), Some("E:"));
    assert_eq!(r.engine.persisted().drive.as_deref(), Some("E:"));
}

#[tokio::test]
async fn a_check_that_hangs_is_stopped_and_the_wizard_is_back_at_the_start() {
    let r = rig_with(
        FakeConfig {
            probe_hangs: true,
            ..FakeConfig::default()
        },
        EngineConfig {
            probe_timeout: Duration::from_millis(100),
            ..EngineConfig::fast()
        },
    )
    .await;
    let e = r.engine.run_check(None).await.unwrap_err();
    assert_eq!(e.code, "internal");
    assert_eq!(r.engine.state(), SetupState::Welcome);
}

#[tokio::test]
async fn a_panic_in_the_pipeline_becomes_a_failure_that_can_be_retried() {
    let r = rig(FakeConfig {
        panic_in_install: true,
        ..FakeConfig::default()
    })
    .await;
    r.engine.run_check(None).await.unwrap();
    r.engine.clone().run_pipeline_supervised().await;
    assert_eq!(r.engine.state(), SetupState::Failed);
    assert_eq!(failure_code(&r), "internal");
    assert!(!r.engine.is_running(), "the running flag was released");
    assert!(r.events.all().contains(&"failed:internal".to_string()));
    // Retry is possible (the engine state is not stuck in an in-flight step).
    r.engine.prepare_retry().unwrap();
    assert_eq!(r.engine.state(), SetupState::ReadyToInstall);
}

#[tokio::test]
async fn an_installer_with_a_wrong_signature_is_reported_like_a_wrong_file() {
    let r = rig(FakeConfig {
        install_exit: 9002,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    assert_eq!(failure_code(&r), "hashMismatch");
}

#[tokio::test]
async fn a_lost_reply_to_the_first_login_does_not_wipe_the_saved_login() {
    let r = rig(FakeConfig {
        lose_first_login_reply: true,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    assert_eq!(r.engine.state(), SetupState::ConnectDevices);
    let (u, p) = r.engine.backend().saved_login().expect("login kept");
    let client = ApolloClient::with_options(r.engine.backend().host_base(), u, p, None).unwrap();
    client.sign_in().await.unwrap();
}

#[tokio::test]
async fn a_download_that_fails_the_hash_is_refused_and_deleted() {
    let r = rig(FakeConfig {
        corrupt_download: true,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    assert_eq!(failure_code(&r), "hashMismatch");
    assert_eq!(r.engine.backend().install_calls(), 0, "never run");
    let spec = r.engine.backend().spec();
    let dir = r.dirs.engine_dir(&spec.version);
    assert!(!dir.join(&spec.file).exists());
    assert_eq!(
        r.engine.status().failure.unwrap().help_action.as_deref(),
        Some("checkAntivirus")
    );
}

#[tokio::test]
async fn a_host_with_an_unknown_login_is_reported_and_the_saved_login_is_left_alone() {
    let r = rig(FakeConfig {
        preexisting_login: true,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    assert_eq!(r.engine.state(), SetupState::Failed);
    assert_eq!(failure_code(&r), "hostHasLogin");
    assert!(r.engine.backend().saved_login().is_none());
    assert!(
        !r.engine
            .backend()
            .requests()
            .iter()
            .any(|q| q == "POST /api/password"),
        "never tried to overwrite someone else's login"
    );
}

#[tokio::test]
async fn a_host_that_never_answers_ends_in_host_not_starting() {
    let r = rig_with(
        FakeConfig {
            warmup: 1_000_000,
            ..FakeConfig::default()
        },
        EngineConfig {
            host_wait: Duration::from_millis(300),
            host_poll: Duration::from_millis(20),
            ..EngineConfig::fast()
        },
    )
    .await;
    run_all(&r).await;
    assert_eq!(failure_code(&r), "hostNotStarting");
    assert_eq!(row_status(&r, "login"), "failed");
}

#[tokio::test]
async fn cancel_stops_the_wait_and_goes_back_without_a_failure() {
    let r = rig_with(
        FakeConfig {
            warmup: 1_000_000,
            ..FakeConfig::default()
        },
        EngineConfig {
            host_wait: Duration::from_secs(30),
            host_poll: Duration::from_millis(20),
            ..EngineConfig::fast()
        },
    )
    .await;
    r.engine.run_check(None).await.unwrap();
    let engine = r.engine.clone();
    let task = tokio::spawn(async move { engine.run_pipeline().await });
    tokio::time::sleep(Duration::from_millis(400)).await;
    assert!(r.engine.is_running());
    r.engine.request_cancel();
    task.await.unwrap().unwrap();
    assert_eq!(r.engine.state(), SetupState::ReadyToInstall);
    assert!(r.engine.status().failure.is_none());
    assert!(
        r.engine.persisted().engine.installed_at.is_some(),
        "nothing was undone"
    );
}

#[tokio::test]
async fn the_pipeline_cannot_run_twice_at_once_or_from_the_wrong_state() {
    let r = rig(FakeConfig::default()).await;
    assert_eq!(
        r.engine.run_pipeline().await.unwrap_err().code,
        "notReady",
        "not checked yet"
    );
    assert_eq!(r.engine.fire(Trigger::Start).unwrap_err().code, "notReady");
}

#[tokio::test]
async fn a_restart_of_the_app_resumes_from_the_saved_state() {
    let r = rig(FakeConfig::default()).await;
    run_all(&r).await;
    let again = SetupEngine::new(
        FakeBackend::start(r.dirs.clone(), FakeConfig::default())
            .await
            .unwrap(),
        &r.dirs,
        Arc::new(NullEvents),
        EngineConfig::fast(),
    );
    assert_eq!(again.state(), SetupState::ConnectDevices);
    assert_eq!(again.status().step, 3);
    assert!(again.persisted().host_login_saved);

    // A run that died while installing resumes at the start of the install.
    let store = PersistStore::new(r.dirs.state_file());
    let mut p = store.load();
    p.state = SetupState::Installing;
    store.save(&p).unwrap();
    let crashed = SetupEngine::new(
        FakeBackend::start(r.dirs.clone(), FakeConfig::default())
            .await
            .unwrap(),
        &r.dirs,
        Arc::new(NullEvents),
        EngineConfig::fast(),
    );
    assert_eq!(crashed.state(), SetupState::ReadyToInstall);
    assert_eq!(store.load().state, SetupState::ReadyToInstall, "saved too");
}

#[tokio::test]
async fn ensure_login_is_idempotent_when_the_host_already_has_our_login() {
    let tmp = tempfile::tempdir().unwrap();
    let backend = FakeBackend::start(
        Dirs::for_root(tmp.path()),
        FakeConfig {
            engine_preinstalled: true,
            warmup: 0,
            ..FakeConfig::default()
        },
    )
    .await
    .unwrap();
    crate::first_login::ensure_login(&backend).await.unwrap();
    let first = backend.saved_login().unwrap();
    crate::first_login::ensure_login(&backend).await.unwrap();
    assert_eq!(
        backend.saved_login().unwrap(),
        first,
        "same login, not a new one"
    );
    let posts = backend
        .requests()
        .iter()
        .filter(|q| *q == "POST /api/password")
        .count();
    assert_eq!(posts, 1);
}

#[tokio::test]
async fn a_pc_with_an_engine_and_a_login_skips_setup_once() {
    let r = rig(FakeConfig {
        engine_preinstalled: true,
        warmup: 0,
        ..FakeConfig::default()
    })
    .await;
    r.engine
        .backend()
        .save_login("kynthos-abcdef", "some-saved-pw")
        .unwrap();
    assert!(r.engine.detect_existing().await);
    let status = r.engine.status();
    assert_eq!(status.state, "done");
    assert!(status.existing_install);
    // Nothing on the host was touched: no setting posted, no login created.
    assert!(r.engine.backend().config_posts().is_empty());
    assert!(
        !r.engine
            .backend()
            .requests()
            .iter()
            .any(|q| q.starts_with("POST")),
        "an existing install is never changed"
    );
}

#[tokio::test]
async fn an_existing_install_is_found_even_when_lan_json_or_a_state_file_already_exist() {
    let r = rig(FakeConfig {
        engine_preinstalled: true,
        ..FakeConfig::default()
    })
    .await;
    // The new build wrote lan.json (a host id) on its first start, before detection ran.
    std::fs::create_dir_all(r.dirs.lan_file().parent().unwrap()).unwrap();
    std::fs::write(
        r.dirs.lan_file(),
        br#"{"enabled":false,"hostId":"0123456789abcdef"}"#,
    )
    .unwrap();
    r.engine
        .backend()
        .save_login("kynthos-abcdef", "pw")
        .unwrap();
    assert!(r.engine.detect_existing().await);
    assert_eq!(r.engine.state(), SetupState::Done);
}

#[tokio::test]
async fn a_slow_credential_lookup_is_retried_and_the_wizard_is_not_shown() {
    let r = rig_with(
        FakeConfig {
            engine_preinstalled: true,
            ..FakeConfig::default()
        },
        EngineConfig {
            detect_tries: 20,
            detect_retry: Duration::from_millis(30),
            ..EngineConfig::fast()
        },
    )
    .await;
    let engine = r.engine.clone();
    // The saved login only becomes readable a moment after start-up.
    tokio::spawn(async move {
        tokio::time::sleep(Duration::from_millis(100)).await;
        engine.backend().save_login("kynthos-abcdef", "pw").unwrap();
    });
    assert!(r.engine.detect_existing().await);
    assert_eq!(r.engine.state(), SetupState::Done);
}

#[tokio::test]
async fn the_first_screen_waits_for_the_look_so_it_never_sees_a_pre_detection_welcome() {
    let r = rig(FakeConfig {
        engine_preinstalled: true,
        ..FakeConfig::default()
    })
    .await;
    r.engine
        .backend()
        .save_login("kynthos-abcdef", "pw")
        .unwrap();
    // The webview asks before the start-up task has run.
    let status = r.engine.status_for_screen().await.unwrap();
    assert_eq!(status.state, "done");
    assert!(status.existing_install);
    let (a, b) = tokio::join!(r.engine.status_for_screen(), r.engine.detect_existing());
    assert_eq!(a.unwrap().state, "done");
    assert!(b);
}

#[tokio::test]
async fn a_fresh_pc_starts_the_wizard_without_waiting() {
    let r = rig(FakeConfig::default()).await;
    let started = std::time::Instant::now();
    let status = r.engine.status_for_screen().await.unwrap();
    assert_eq!(status.state, "welcome");
    assert!(!status.existing_install);
    assert!(started.elapsed() < Duration::from_secs(1));
}

#[tokio::test]
async fn a_wizard_that_has_really_begun_is_never_switched_to_done_by_detection() {
    let r = rig(FakeConfig {
        download_fail: true,
        engine_preinstalled: false,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    assert_eq!(r.engine.state(), SetupState::Failed);
    r.engine.backend().install_by_hand();
    r.engine
        .backend()
        .save_login("kynthos-abcdef", "pw")
        .unwrap();
    assert!(!r.engine.detect_existing().await);
    assert_eq!(r.engine.state(), SetupState::Failed);
}

#[tokio::test]
async fn skip_for_existing_needs_a_real_existing_install() {
    let r = rig(FakeConfig::default()).await;
    let e = r.engine.skip_for_existing().await.unwrap_err();
    assert_eq!(e.code, "noExistingInstall");
    assert_eq!(r.engine.state(), SetupState::NotStarted);
}

#[tokio::test]
async fn support_details_redact_what_the_log_picked_up() {
    let r = rig(FakeConfig {
        download_fail: true,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    let text = r.engine.support_details();
    assert!(text.contains("downloadFailed"));
    assert!(text.contains("state: failed"));
    assert!(!text.contains('\u{2014}'));
}

#[tokio::test]
async fn the_status_before_anything_starts_has_four_todo_rows() {
    let r = rig(FakeConfig::default()).await;
    let s = r.engine.status();
    assert_eq!(s.state, "notStarted");
    assert_eq!(s.steps.len(), 4);
    assert!(s.steps.iter().all(|x| x.status == "todo"));
    assert_eq!(s.steps[0].label, "Download the streaming engine");
    assert!(!s.existing_install);
}

#[tokio::test]
async fn the_fake_host_proves_the_saved_login_really_works() {
    let r = rig(FakeConfig::default()).await;
    run_all(&r).await;
    let (u, p) = r.engine.backend().saved_login().unwrap();
    let client = ApolloClient::with_options(r.engine.backend().host_base(), u, p, None).unwrap();
    client.sign_in().await.unwrap();
    assert_eq!(client.metadata().await.unwrap()["encoder_status"], "ready");
}

#[tokio::test]
async fn finish_works_only_from_ready() {
    let r = rig(FakeConfig::default()).await;
    assert_eq!(r.engine.finish().unwrap_err().code, "notReady");
    run_all(&r).await;
    assert_eq!(
        r.engine.finish().unwrap_err().code,
        "notReady",
        "still connecting devices"
    );
    r.engine.continue_setup().unwrap();
    assert_eq!(r.engine.state(), SetupState::Ready);
    r.engine.finish().unwrap();
    assert_eq!(r.engine.state(), SetupState::Done);
}

#[tokio::test]
async fn restart_writes_the_state_first_and_does_nothing_real_in_fake_mode() {
    let r = rig(FakeConfig {
        install_exit: 3010,
        ..FakeConfig::default()
    })
    .await;
    run_all(&r).await;
    std::fs::remove_file(r.dirs.state_file()).unwrap();
    r.engine.restart_pc().unwrap();
    assert!(
        r.dirs.state_file().exists(),
        "state written before the restart"
    );
    assert_eq!(
        PersistStore::new(r.dirs.state_file()).load().state,
        SetupState::RestartNeeded
    );
    assert!(r.engine.backend().restart_requested());
}

#[tokio::test]
async fn steam_scan_and_drive_list_come_from_the_backend() {
    let r = rig(FakeConfig::default()).await;
    let games = r.engine.scan_steam();
    assert_eq!(games.len(), 3);
    assert!(games.iter().all(|g| !g.steam_id.is_empty()));
    let drives = r.engine.list_drives();
    assert_eq!(drives[1].letter, "D:");
    assert!(drives[1].free_bytes > 0);
}

#[tokio::test]
async fn install_rows_use_the_stable_ids_and_plain_labels() {
    let r = rig(FakeConfig::default()).await;
    let steps = r.engine.status().steps;
    let ids: Vec<_> = steps.iter().map(|s| s.id.as_str()).collect();
    assert_eq!(ids, ["download", "install", "login", "configure"]);
    assert!(steps.iter().all(|s| s.label.len() > 10));
}

#[tokio::test]
async fn other_host_alone_does_not_count_as_existing_install_to_keep() {
    let r = rig(FakeConfig {
        other_host_installed: true,
        engine_preinstalled: false,
        ..FakeConfig::default()
    })
    .await;
    r.engine
        .backend()
        .save_login("kynthos-abcdef", "some-saved-pw")
        .unwrap();
    assert!(!r.engine.detect_existing().await);
    let err = r.engine.skip_for_existing().await.unwrap_err();
    assert_eq!(err.code, "noExistingInstall");
}

#[tokio::test]
async fn other_host_without_choice_blocks_check_and_refuses_to_start_install() {
    let r = rig(FakeConfig {
        other_host_installed: true,
        ..FakeConfig::default()
    })
    .await;
    let report = r.engine.run_check(None).await.unwrap();
    assert!(!report.can_continue);
    assert_eq!(r.engine.state(), SetupState::NeedsAttention);
    assert!(
        report
            .items
            .iter()
            .any(|it| it.id == "otherHost" && it.status == "todo")
    );

    // Even if someone calls run_pipeline without choosing "Use Kynthos's", install does not start.
    let err = r.engine.run_pipeline().await.unwrap_err();
    assert_eq!(err.code, "otherHostNeedsChoice");
    assert_eq!(r.engine.backend().install_calls(), 0);
    assert_eq!(r.engine.backend().stop_other_host_calls(), 0);
    assert_eq!(r.engine.state(), SetupState::NeedsAttention);
}

#[tokio::test]
async fn other_host_with_use_own_engine_stops_it_and_completes_install() {
    let r = rig(FakeConfig {
        other_host_installed: true,
        ..FakeConfig::default()
    })
    .await;
    let before = r.engine.run_check(None).await.unwrap();
    assert!(!before.can_continue);

    r.engine.use_own_engine();
    assert!(r.engine.has_chosen_own_engine());
    let after = r.engine.run_check(None).await.unwrap();
    assert!(after.can_continue);
    assert_eq!(r.engine.state(), SetupState::ReadyToInstall);
    assert!(after.items.iter().all(|it| it.id != "otherHost"));
    let eng = after.items.iter().find(|it| it.id == "engine").unwrap();
    assert!(eng.detail.contains("replace Sunshine"));

    r.engine.run_pipeline().await.unwrap();
    assert_eq!(r.engine.state(), SetupState::ConnectDevices);
    assert_eq!(r.engine.backend().install_calls(), 1);
    assert_eq!(r.engine.backend().stop_other_host_calls(), 1);
    assert!(r.engine.backend().other_host_stopped());
    assert!(!r.engine.backend().other_host_restored());
}

#[tokio::test]
async fn other_host_is_restored_when_install_fails() {
    let r = rig(FakeConfig {
        other_host_installed: true,
        install_exit: 1603,
        ..FakeConfig::default()
    })
    .await;
    r.engine.run_check(None).await.unwrap();
    r.engine.use_own_engine();
    r.engine.run_pipeline().await.unwrap();
    assert_eq!(r.engine.state(), SetupState::Failed);
    assert_eq!(failure_code(&r), "installFailed");
    assert_eq!(r.engine.backend().stop_other_host_calls(), 1);
    assert!(!r.engine.backend().other_host_stopped());
    assert!(r.engine.backend().other_host_restored());
}

#[tokio::test]
async fn failing_to_stop_other_host_stops_install_with_clear_error() {
    let r = rig(FakeConfig {
        other_host_installed: true,
        fail_stop_other_host: true,
        ..FakeConfig::default()
    })
    .await;
    r.engine.run_check(None).await.unwrap();
    r.engine.use_own_engine();
    r.engine.run_pipeline().await.unwrap();
    assert_eq!(r.engine.state(), SetupState::Failed);
    assert_eq!(failure_code(&r), "otherHostStopFailed");
    assert!(r.engine.status().failure.unwrap().can_retry);
    assert!(!r.dirs.data.join("fake-installed.marker").exists());
}

#[tokio::test]
async fn other_host_appearing_after_check_still_blocks_install_start() {
    let r = rig(FakeConfig::default()).await;
    let report = r.engine.run_check(None).await.unwrap();
    assert!(report.can_continue);
    assert_eq!(r.engine.state(), SetupState::ReadyToInstall);

    // Another streaming app appears after the check ran, without the user choosing "Use Kynthos's".
    r.engine.backend().set_other_host_installed(true);
    let err = r.engine.run_pipeline().await.unwrap_err();
    assert_eq!(err.code, "otherHostNeedsChoice");
    assert_eq!(r.engine.backend().install_calls(), 0);
}
