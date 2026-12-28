//! A real launch of a real game, run by hand with a person present (step 3 proof). Uses a COPY of the catalog
//! (`KYNTHOS_CATALOG`, the migration's trial `catalog.sqlite`), so the play lands only in the copy.
//!
//! `KYNTHOS_CATALOG=<copy>\catalog.sqlite KYNTHOS_GAME="Palworld" cargo test -p kynthos-launch --test live_launch
//!  -- --ignored --nocapture` launches it, prints every event, and returns when the game has ended (close it
//! normally), or quits it after `KYNTHOS_QUIT_AFTER` seconds when that is set.
#![cfg(windows)]

use kynthos_catalog::{CatalogStore, ListFilter, normalise_name};
use kynthos_launch::plan::plan;
use kynthos_launch::{LaunchEvent, LaunchOptions, Launcher, LauncherConfig};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, mpsc};
use std::time::{Duration, Instant};

#[test]
#[ignore]
fn launch_a_real_game() {
    let db = PathBuf::from(std::env::var("KYNTHOS_CATALOG").expect("set KYNTHOS_CATALOG"));
    let wanted = normalise_name(&std::env::var("KYNTHOS_GAME").expect("set KYNTHOS_GAME"));
    let quit_after = std::env::var("KYNTHOS_QUIT_AFTER")
        .ok()
        .and_then(|s| s.parse::<u64>().ok())
        .map(Duration::from_secs);
    let store = CatalogStore::open(&db).unwrap();
    let game = store
        .list(&ListFilter::default())
        .unwrap()
        .into_iter()
        .find(|g| g.names.contains(&wanted))
        .unwrap_or_else(|| panic!("no game named {wanted}"));
    let p = plan(&game).unwrap();
    println!("plan: {p:#?}");

    let dir = db.parent().unwrap().to_path_buf();
    let store = Arc::new(Mutex::new(store));
    let (tx, rx) = mpsc::channel();
    let tx = Mutex::new(tx);
    let started = Instant::now();
    let launcher = Launcher::new(
        store.clone(),
        LauncherConfig::new(dir.join("save-backups"), &dir),
        move |e| {
            let _ = tx.lock().unwrap().send(e);
        },
    );
    let launched = launcher.launch(&game.id, LaunchOptions::default()).unwrap();
    println!("launched: {launched:?}");
    let mut asked_quit = false;
    loop {
        if let Some(limit) = quit_after
            && !asked_quit
            && started.elapsed() >= limit
        {
            println!("[{:>4}s] asking it to quit", started.elapsed().as_secs());
            launcher.quit(&game.id).unwrap();
            asked_quit = true;
        }
        match rx.recv_timeout(Duration::from_secs(5)) {
            Ok(LaunchEvent::Ended { seconds, .. }) => {
                println!(
                    "[{:>4}s] ended, play length {seconds} s",
                    started.elapsed().as_secs()
                );
                break;
            }
            Ok(e) => println!("[{:>4}s] {e:?}", started.elapsed().as_secs()),
            Err(_) => {
                for r in launcher.running() {
                    println!(
                        "[{:>4}s] running: {} since {}",
                        started.elapsed().as_secs(),
                        r.title,
                        r.started_at
                    );
                }
            }
        }
    }
    let stats = store.lock().unwrap().stats(&game.id).unwrap();
    println!("stats now: {stats:?}");
}
