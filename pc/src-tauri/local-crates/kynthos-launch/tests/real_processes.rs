//! The launcher against real Windows processes. Each test copies Windows' ping into its own temporary folder as
//! a stand-in game (`-n N` makes it run about N seconds), so nothing outside the temp folder is touched.
#![cfg(windows)]

use chrono::Utc;
use kynthos_catalog::{CatalogStore, GameRecord, Kind, Place, Source};
use kynthos_launch::plan::plan;
use kynthos_launch::process::Tracked;
use kynthos_launch::{LaunchError, LaunchEvent, LaunchOptions, Launcher, LauncherConfig};
use std::path::{Path, PathBuf};
use std::sync::mpsc;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

struct Folder(PathBuf);

impl Folder {
    /// A temp folder named after the test, holding `game.exe` (a copy of ping).
    fn with_game(name: &str) -> Self {
        let dir =
            std::env::temp_dir().join(format!("kynthos-launch-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let ping = PathBuf::from(std::env::var("SystemRoot").unwrap()).join(r"System32\PING.EXE");
        std::fs::copy(ping, dir.join("game.exe")).unwrap();
        Self(dir)
    }

    fn game(&self) -> PathBuf {
        self.0.join("game.exe")
    }
}

impl Drop for Folder {
    fn drop(&mut self) {
        for _ in 0..20 {
            if std::fs::remove_dir_all(&self.0).is_ok() || !self.0.exists() {
                return;
            }
            std::thread::sleep(Duration::from_millis(250));
        }
    }
}

fn record(program: &Path, args: &str) -> GameRecord {
    let mut r = GameRecord::draft("Stand-in Game", Kind::Game, Source::Manual, Utc::now());
    r.install.program = Some(program.to_string_lossy().into());
    r.install.arguments = args.into();
    r
}

fn spawn_game(f: &Folder, seconds: u32) -> std::process::Child {
    std::process::Command::new(f.game())
        .args(["-n", &seconds.to_string(), "127.0.0.1"])
        .stdout(std::process::Stdio::null())
        .spawn()
        .unwrap()
}

fn wait_until(limit: Duration, mut done: impl FnMut() -> bool) -> bool {
    let start = Instant::now();
    while start.elapsed() < limit {
        if done() {
            return true;
        }
        std::thread::sleep(Duration::from_millis(100));
    }
    false
}

fn fast_config(dir: &Path) -> LauncherConfig {
    let mut c = LauncherConfig::new(dir.join("saves"), dir);
    c.poll = Duration::from_millis(200);
    c.heartbeat = Duration::from_millis(400);
    c.ended_after = Duration::from_millis(400);
    c.handover_wait = Duration::from_millis(400);
    c.quit_grace = Duration::from_secs(1);
    c
}

fn minute_ago() -> chrono::DateTime<Utc> {
    Utc::now() - chrono::Duration::minutes(1)
}

#[test]
fn a_launcher_and_the_game_it_starts_are_both_followed() {
    let f = Folder::with_game("children");
    let cmd = PathBuf::from(std::env::var("SystemRoot").unwrap()).join(r"System32\cmd.exe");
    // cmd stands in for a launcher like me3: it starts the game as a child.
    let args = format!(r#"/c ""{}" -n 30 127.0.0.1 >nul""#, f.game().display());
    let p = plan(&record(&cmd, &args)).unwrap();
    assert!(
        p.watch_folders.iter().any(|w| w == &f.0),
        "{:?}",
        p.watch_folders
    );
    let mut t = Tracked::start(&p).unwrap();
    assert!(
        wait_until(Duration::from_secs(5), || t.pids().len() >= 2),
        "launcher and game in the job"
    );
    assert!(t.is_running(&[]));
    t.terminate();
    assert!(
        wait_until(Duration::from_secs(5), || !t.is_running(&[])),
        "Quit ends the whole tree"
    );
}

#[test]
fn a_game_started_elsewhere_is_found_in_its_folder() {
    let f = Folder::with_game("adopt");
    let mut child = spawn_game(&f, 30);
    let watch = std::slice::from_ref(&f.0);
    assert!(
        Tracked::find_running(watch, minute_ago(), &[child.id()]).is_none(),
        "a process another game owns is left alone"
    );
    let mut t = Tracked::find_running(watch, minute_ago(), &[]).expect("found by folder");
    assert!(t.pids().contains(&child.id()));
    t.terminate();
    assert!(wait_until(Duration::from_secs(5), || !t.is_running(&[])));
    let _ = child.wait();
    assert!(Tracked::find_running(watch, minute_ago(), &[]).is_none());
}

#[test]
fn a_program_running_before_the_launch_is_not_taken_for_the_game() {
    let f = Folder::with_game("older");
    let mut child = spawn_game(&f, 30);
    let later = Utc::now() + chrono::Duration::minutes(1);
    assert!(Tracked::find_running(std::slice::from_ref(&f.0), later, &[]).is_none());
    let _ = child.kill();
    let _ = child.wait();
}

#[test]
fn a_missing_program_is_reported_before_anything_runs() {
    let f = Folder::with_game("missing");
    let p = plan(&record(&f.0.join("nope.exe"), "")).unwrap();
    assert!(matches!(
        Tracked::start(&p),
        Err(LaunchError::ProgramMissing(_))
    ));
}

#[test]
fn a_script_runs_inside_the_job() {
    let f = Folder::with_game("script");
    let script = f.0.join("start game.bat");
    std::fs::write(
        &script,
        format!("@\"{}\" -n 30 127.0.0.1 >nul\r\n", f.game().display()),
    )
    .unwrap();
    let mut t = Tracked::start(&plan(&record(&script, "")).unwrap()).unwrap();
    assert!(
        wait_until(Duration::from_secs(5), || t.pids().len() >= 2),
        "cmd and the game"
    );
    t.terminate();
    assert!(wait_until(Duration::from_secs(5), || !t.is_running(&[])));
}

type Events = mpsc::Receiver<LaunchEvent>;

fn launcher_with(config: LauncherConfig) -> (Launcher, Arc<Mutex<CatalogStore>>, Events) {
    let store = Arc::new(Mutex::new(CatalogStore::open_in_memory().unwrap()));
    let (tx, rx) = mpsc::channel();
    let tx = Mutex::new(tx);
    let l = Launcher::new(store.clone(), config, move |e| {
        let _ = tx.lock().unwrap().send(e);
    });
    (l, store, rx)
}

fn launcher(f: &Folder) -> (Launcher, Arc<Mutex<CatalogStore>>, Events) {
    launcher_with(fast_config(&f.0))
}

fn ended(rx: &Events, limit: Duration) -> Option<i64> {
    let start = Instant::now();
    while start.elapsed() < limit {
        if let Ok(LaunchEvent::Ended { seconds, .. }) = rx.recv_timeout(Duration::from_millis(200))
        {
            return Some(seconds);
        }
    }
    None
}

#[test]
fn a_play_on_the_pc_is_recorded_from_start_to_end() {
    let f = Folder::with_game("play");
    let (l, store, rx) = launcher(&f);
    let rec = record(&f.game(), "-n 3 127.0.0.1");
    store.lock().unwrap().insert(&rec, Utc::now()).unwrap();

    let began = Instant::now();
    let first = l.launch(&rec.id, LaunchOptions::default()).unwrap();
    assert!(!first.already_running);
    let again = l.launch(&rec.id, LaunchOptions::default()).unwrap();
    assert!(
        again.already_running,
        "a second launch while it runs starts nothing"
    );
    assert_eq!(again.play_id, first.play_id);
    assert_eq!(l.running().len(), 1);

    let seconds = ended(&rx, Duration::from_secs(20)).expect("the play ends with the game");
    // How long `ping -n 3` takes differs per PC (2 s, or 14 s on the test PC), so the clock here is the measure.
    let real = began.elapsed().as_secs() as i64;
    assert!(
        seconds >= 1 && (real - 4..=real + 1).contains(&seconds),
        "{seconds} of {real}"
    );
    assert!(l.running().is_empty());
    let s = store.lock().unwrap().stats(&rec.id).unwrap();
    assert_eq!(s.plays, 1);
    assert_eq!(s.last_place, Some(Place::Pc));
    let seen = std::fs::read_to_string(f.0.join("launcher-seen.json")).unwrap();
    assert_eq!(seen, "{}", "an ended play is no longer noted as running");
}

#[test]
fn launching_twice_at_once_starts_the_game_once() {
    let f = Folder::with_game("twice");
    let (l, store, rx) = launcher(&f);
    let rec = record(&f.game(), "-n 3 127.0.0.1");
    store.lock().unwrap().insert(&rec, Utc::now()).unwrap();
    let results: Vec<_> = std::thread::scope(|s| {
        let handles: Vec<_> = (0..4)
            .map(|_| s.spawn(|| l.launch(&rec.id, LaunchOptions::default())))
            .collect();
        handles.into_iter().map(|h| h.join().unwrap()).collect()
    });
    let started = results
        .iter()
        .filter(|r| matches!(r, Ok(x) if !x.already_running))
        .count();
    assert_eq!(started, 1, "{results:?}");
    assert!(
        results
            .iter()
            .all(|r| matches!(r, Ok(_) | Err(LaunchError::AlreadyStarting)))
    );
    assert!(ended(&rx, Duration::from_secs(20)).is_some());
    assert_eq!(store.lock().unwrap().stats(&rec.id).unwrap().plays, 1);
}

#[test]
fn quit_ends_a_game_that_does_not_close_by_itself() {
    let f = Folder::with_game("quit");
    let (l, store, rx) = launcher(&f);
    let rec = record(&f.game(), "-n 120 127.0.0.1");
    store.lock().unwrap().insert(&rec, Utc::now()).unwrap();
    l.launch(&rec.id, LaunchOptions::default()).unwrap();
    std::thread::sleep(Duration::from_millis(500));
    l.quit(&rec.id).unwrap();
    assert!(
        ended(&rx, Duration::from_secs(10)).is_some(),
        "ended after the grace time"
    );
    assert!(Tracked::find_running(std::slice::from_ref(&f.0), minute_ago(), &[]).is_none());
    assert!(matches!(l.quit(&rec.id), Err(LaunchError::NotRunning)));
}

#[test]
fn after_a_restart_a_running_game_is_followed_and_a_gone_one_ended_when_last_seen() {
    let f = Folder::with_game("resume");
    let gone = Folder::with_game("resume-gone");
    let never = Folder::with_game("resume-never");
    let store = Arc::new(Mutex::new(CatalogStore::open_in_memory().unwrap()));
    let running = record(&f.game(), "");
    let mut stopped = record(&gone.game(), "");
    stopped.title = "Gone Game".into();
    let mut unseen = record(&never.game(), "");
    unseen.title = "Never Seen".into();
    let started = Utc::now() - chrono::Duration::minutes(5);
    let last_seen = started + chrono::Duration::minutes(2);
    let gone_play = {
        let mut s = store.lock().unwrap();
        for r in [&running, &stopped, &unseen] {
            s.insert(r, Utc::now()).unwrap();
        }
        s.start_play(&running.id, &Place::Pc, None, started)
            .unwrap();
        s.start_play(&unseen.id, &Place::Pc, None, started).unwrap();
        s.start_play(&stopped.id, &Place::Pc, None, started)
            .unwrap()
    };
    // What the earlier Kynthos wrote down: the gone game was last seen two minutes in.
    std::fs::write(
        f.0.join("launcher-seen.json"),
        format!("{{\"{gone_play}\":{}}}", last_seen.timestamp_millis()),
    )
    .unwrap();
    let (tx, rx) = mpsc::channel();
    let tx = Mutex::new(tx);
    let l = Launcher::new(store.clone(), fast_config(&f.0), move |e| {
        let _ = tx.lock().unwrap().send(e);
    });
    let mut child = spawn_game(&f, 3);

    let report = l.resume().unwrap();
    assert_eq!(report.followed, ["Stand-in Game"]);
    assert_eq!(report.ended, ["Gone Game"]);
    assert_eq!(report.ended_unknown, ["Never Seen"]);
    let gone_stats = store.lock().unwrap().stats(&stopped.id).unwrap();
    assert_eq!(
        gone_stats.total_seconds, 120,
        "ended when last seen, not now"
    );
    assert_eq!(
        store
            .lock()
            .unwrap()
            .stats(&unseen.id)
            .unwrap()
            .total_seconds,
        0
    );

    let seconds = ended(&rx, Duration::from_secs(20)).expect("followed until it ends");
    assert!(seconds >= 300, "the play keeps its first start: {seconds}");
    let _ = child.wait();
    assert!(store.lock().unwrap().open_plays().unwrap().is_empty());
}

#[test]
fn a_failed_save_backup_stops_the_launch_unless_skipped() {
    let f = Folder::with_game("backup");
    let (l, store, rx) = launcher(&f);
    let mut rec = record(&f.game(), "-n 1 127.0.0.1");
    rec.install.save_folder = Some(f.0.to_string_lossy().into());
    rec.install.backup_saves_first = true;
    store.lock().unwrap().insert(&rec, Utc::now()).unwrap();
    // A file where the backups folder should be makes the backup fail.
    std::fs::write(f.0.join("saves"), b"in the way").unwrap();
    assert!(matches!(
        l.launch(&rec.id, LaunchOptions::default()),
        Err(LaunchError::Backup(_))
    ));
    assert!(l.running().is_empty(), "nothing started");
    l.launch(&rec.id, LaunchOptions { skip_backup: true })
        .unwrap();
    assert!(ended(&rx, Duration::from_secs(20)).is_some());
}

#[test]
fn a_game_that_needs_administrator_rights_is_refused_without_a_prompt() {
    let f = Folder::with_game("admin");
    let (l, store, _rx) = launcher(&f);
    let mut rec = record(&f.game(), "-n 1 127.0.0.1");
    rec.install.run_as_admin = true;
    store.lock().unwrap().insert(&rec, Utc::now()).unwrap();
    assert!(matches!(
        l.launch(&rec.id, LaunchOptions::default()),
        Err(LaunchError::NeedsAdmin(_))
    ));
    assert!(l.running().is_empty());
    assert!(
        l.launch(&rec.id, LaunchOptions::default()).is_err(),
        "the reservation was freed, the answer is the same"
    );
}
