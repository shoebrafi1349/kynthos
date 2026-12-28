//! Opening the game catalog when Kynthos starts, and moving the old data in the first time
//! (docs/architecture/game-catalog.md, step 5).
//!
//! First start with a catalog: the old files are backed up beside the catalog, the migration runs in one
//! transaction (`catalog_migration`), and its report is saved next to the catalog. A failed migration leaves no
//! half-made catalog behind, so the next start tries again; the old files are never changed (kept one release).

use crate::catalog_migration::{LegacyData, MigrationError, MigrationReport, run};
use chrono::{Local, Utc};
use kynthos_catalog::{CatalogError, CatalogStore};
use serde_json::Value;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

/// The files the migration reads, relative to the config folder.
pub const OLD_FILES: &[&str] = &[
    "apollo/links.json",
    "apollo/history.json",
    "library/downloadedGames/downloaded_games.json",
    "steam-ids.json",
    "remote/patch-tracker.json",
];

#[derive(Debug, thiserror::Error)]
pub enum BootError {
    #[error(transparent)]
    Catalog(#[from] CatalogError),
    #[error(transparent)]
    Migration(#[from] MigrationError),
    #[error("{what}: {source}")]
    Io {
        what: String,
        source: std::io::Error,
    },
}

fn io(what: impl Into<String>) -> impl FnOnce(std::io::Error) -> BootError {
    let what = what.into();
    move |source| BootError::Io { what, source }
}

pub struct CatalogBoot {
    pub store: Arc<Mutex<CatalogStore>>,
    /// Set when this start moved the old data in.
    pub migrated: Option<MigrationReport>,
    pub folder: PathBuf,
}

/// `<config>\catalog`: the catalog, its JSON export, the migration report and backups.
pub fn catalog_folder(config_dir: &Path) -> PathBuf {
    config_dir.join("catalog")
}

/// Opens the catalog in `config_dir`, migrating the old data first when there is no catalog yet.
/// `host_apps_file` is the streaming host's own `apps.json` (read from disk, so no login is needed).
pub fn open(config_dir: &Path, host_apps_file: Option<&Path>) -> Result<CatalogBoot, BootError> {
    let folder = catalog_folder(config_dir);
    std::fs::create_dir_all(&folder).map_err(io("make the catalog folder"))?;
    let db = folder.join("catalog.sqlite");
    if db.exists() {
        let store = CatalogStore::open(&db)?;
        return Ok(CatalogBoot {
            store: Arc::new(Mutex::new(store)),
            migrated: None,
            folder,
        });
    }

    let backup = folder.join(format!(
        "before-migration-{}",
        Local::now().format("%Y-%m-%d-%H%M%S")
    ));
    back_up_old_files(config_dir, &backup)?;
    let host_apps = host_apps_file.and_then(read_host_apps);
    let data = LegacyData::load_from(config_dir, host_apps)?;

    // Built under a temporary name and renamed when complete, so a failure leaves nothing half made.
    let building = folder.join("catalog.sqlite.building");
    remove_db_files(&building);
    let report = {
        let mut store = CatalogStore::open(&building)?;
        let (report, summary) = run(&mut store, &data, Utc::now())?;
        let text = format!(
            "{}\nimported: {} records, {} plays, {} skipped\nold files backed up in {}\n",
            report.to_text(),
            summary.added.len(),
            summary.plays,
            summary.skipped.len(),
            backup.display()
        );
        std::fs::write(folder.join("migration-report.txt"), text)
            .map_err(io("write the migration report"))?;
        report
    };
    remove_db_files(&db);
    std::fs::rename(&building, &db).map_err(io("put the new catalog in place"))?;
    let store = CatalogStore::open(&db)?;
    if let Err(e) = store.export_json(&folder.join("catalog.json")) {
        tracing::warn!("catalog export after the migration failed: {e}");
    }
    tracing::info!(
        "catalog made from the old files: {} games, {} apps, {} plays",
        report.games(),
        report.apps(),
        report.plays()
    );
    Ok(CatalogBoot {
        store: Arc::new(Mutex::new(store)),
        migrated: Some(report),
        folder,
    })
}

/// SQLite's companion files (`-wal`, `-shm`) go with the database.
fn remove_db_files(db: &Path) {
    for suffix in ["", "-wal", "-shm", "-journal"] {
        let _ = std::fs::remove_file(format!("{}{suffix}", db.display()));
    }
}

fn back_up_old_files(config_dir: &Path, backup: &Path) -> Result<(), BootError> {
    for rel in OLD_FILES {
        let from = config_dir.join(rel);
        if !from.exists() {
            continue;
        }
        let to = backup.join(rel);
        if let Some(dir) = to.parent() {
            std::fs::create_dir_all(dir).map_err(io("make the backup folder"))?;
        }
        std::fs::copy(&from, &to).map_err(io(format!("back up {rel}")))?;
    }
    Ok(())
}

/// The host's app list from its `apps.json`, or `None` when it cannot be read (the migration then keeps Kynthos's
/// own display settings and assumes every entry exists).
fn read_host_apps(path: &Path) -> Option<Vec<Value>> {
    let bytes = std::fs::read(path)
        .map_err(|e| tracing::warn!("cannot read {}: {e}", path.display()))
        .ok()?;
    let v: Value = serde_json::from_slice(&bytes)
        .map_err(|e| tracing::warn!("cannot parse {}: {e}", path.display()))
        .ok()?;
    v.get("apps").and_then(Value::as_array).cloned()
}

#[cfg(test)]
mod tests {
    use super::*;
    use kynthos_catalog::ListFilter;

    struct Dir(PathBuf);
    impl Dir {
        fn new(tag: &str) -> Self {
            let d =
                std::env::temp_dir().join(format!("kynthos-boot-{tag}-{}", uuid::Uuid::new_v4()));
            std::fs::create_dir_all(&d).unwrap();
            Self(d)
        }
    }
    impl Drop for Dir {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    fn old_files(dir: &Path) {
        std::fs::create_dir_all(dir.join("apollo")).unwrap();
        std::fs::write(
            dir.join("apollo/links.json"),
            r#"{"links":{"apollo:AAA":{"apollo_uuid":"AAA","game_key":"apollo:AAA","title":"Test Game",
            "orientation":"landscape","landscape":{"virtual_display":false,"scale_factor":100},
            "last_synced":{"name":"Test Game","cmd":"\"D:\\Games\\T\\t.exe\"","working_dir":"","image_path":""}}}}"#,
        )
        .unwrap();
        std::fs::write(
            dir.join("apollo/history.json"),
            r#"{"sessions":[{"app_uuid":"AAA","app_name":"Test Game","device":"S24","orientation":"landscape",
            "started_at":"2026-11-01T10:00:00Z","last_seen":"2026-11-01T11:00:00Z","ended":true}]}"#,
        )
        .unwrap();
    }

    #[test]
    fn the_first_start_migrates_backs_up_and_reports_then_later_starts_just_open() {
        let d = Dir::new("first");
        old_files(&d.0);
        let host = d.0.join("host-apps.json");
        std::fs::write(
            &host,
            r#"{"apps":[{"uuid":"AAA","name":"Test Game","cmd":"\"D:\\Games\\T\\t.exe\"","virtual-display":true}]}"#,
        )
        .unwrap();

        let boot = open(&d.0, Some(&host)).unwrap();
        let report = boot.migrated.as_ref().expect("migrated");
        assert_eq!((report.games(), report.plays()), (1, 1));
        let games = boot
            .store
            .lock()
            .unwrap()
            .list(&ListFilter::default())
            .unwrap();
        assert_eq!(games.len(), 1);
        assert!(
            games[0].streaming.virtual_display,
            "display settings from the host's file"
        );
        assert!(boot.folder.join("migration-report.txt").exists());
        assert!(boot.folder.join("catalog.json").exists());
        let backups: Vec<_> = std::fs::read_dir(&boot.folder)
            .unwrap()
            .flatten()
            .filter(|e| {
                e.file_name()
                    .to_string_lossy()
                    .starts_with("before-migration-")
            })
            .collect();
        assert_eq!(backups.len(), 1);
        assert!(backups[0].path().join("apollo/links.json").exists());
        assert!(d.0.join("apollo/links.json").exists(), "old files stay");
        drop(boot);

        let again = open(&d.0, Some(&host)).unwrap();
        assert!(again.migrated.is_none());
        assert_eq!(
            again
                .store
                .lock()
                .unwrap()
                .list(&ListFilter::default())
                .unwrap()
                .len(),
            1
        );
    }

    #[test]
    fn a_failed_migration_leaves_no_catalog_so_the_next_start_tries_again() {
        let d = Dir::new("fail");
        old_files(&d.0);
        std::fs::write(d.0.join("apollo/history.json"), b"{ damaged").unwrap();
        assert!(open(&d.0, None).is_err());
        assert!(!catalog_folder(&d.0).join("catalog.sqlite").exists());
        old_files(&d.0);
        assert!(open(&d.0, None).unwrap().migrated.is_some());
    }

    #[test]
    fn a_fresh_install_gets_an_empty_catalog() {
        let d = Dir::new("fresh");
        let boot = open(&d.0, None).unwrap();
        assert_eq!(boot.migrated.unwrap().games(), 0);
    }

    fn key_set(v: &Value, name: &str) -> Vec<String> {
        let mut k: Vec<String> = v
            .get(name)
            .and_then(Value::as_object)
            .map(|o| o.keys().cloned().collect())
            .unwrap_or_default();
        k.sort();
        k
    }

    #[test]
    #[ignore = "reads real data from KYNTHOS_PARITY_DIR"]
    fn parity_with_the_old_links_file() {
        use crate::views::{host_app_of, host_index, link_view, listed};
        let dir = PathBuf::from(std::env::var("KYNTHOS_PARITY_DIR").expect("KYNTHOS_PARITY_DIR"));
        let boot = open(&dir, Some(&dir.join("host-apps.json"))).unwrap();
        let apps = read_host_apps(&dir.join("host-apps.json")).unwrap_or_default();
        let index = host_index(&apps);
        let records = boot
            .store
            .lock()
            .unwrap()
            .list(&ListFilter::default())
            .unwrap();
        let views: Vec<(String, Value)> = records
            .iter()
            .filter(|r| listed(r))
            .map(|r| {
                let v = link_view(r, host_app_of(r, &index));
                (
                    v.apollo_uuid.to_uppercase(),
                    serde_json::to_value(&v).unwrap(),
                )
            })
            .collect();
        let old: Value =
            serde_json::from_slice(&std::fs::read(dir.join("apollo/links.json")).unwrap()).unwrap();
        let links = old["links"].as_object().expect("links map");
        let mut bad: Vec<String> = Vec::new();
        let mut seen = std::collections::HashSet::new();
        for (key, o) in links {
            let uuid = o["apollo_uuid"].as_str().unwrap_or_default().to_uppercase();
            let Some((_, n)) = views.iter().find(|(u, _)| *u == uuid) else {
                bad.push(format!("{key} | {} | no view for this link", o["title"]));
                continue;
            };
            seen.insert(uuid);
            let fields: [(&str, &Value, &Value); 5] = [
                ("game_key", &o["game_key"], &n["game_key"]),
                ("title", &o["title"], &n["title"]),
                ("orientation", &o["orientation"], &n["orientation"]),
                (
                    "virtual_display",
                    &o["landscape"]["virtual_display"],
                    &n["landscape"]["virtual_display"],
                ),
                (
                    "scale_factor",
                    &o["landscape"]["scale_factor"],
                    &n["landscape"]["scale_factor"],
                ),
            ];
            for (f, a, b) in fields {
                if a == b {
                    continue;
                }
                if matches!(f, "virtual_display" | "scale_factor") {
                    // Taken from the host on purpose, so a difference here is expected.
                    println!(
                        "expected (from the host) | {key} | {} | {f}: old {a} new {b}",
                        o["title"]
                    );
                    continue;
                }
                bad.push(format!("{key} | {} | {f}: old {a} new {b}", o["title"]));
            }
            for f in ["art", "art_auto", "crops"] {
                let (a, b) = (key_set(o, f), key_set(n, f));
                if a != b {
                    bad.push(format!(
                        "{key} | {} | {f} keys: old {a:?} new {b:?}",
                        o["title"]
                    ));
                }
            }
        }
        for (u, n) in &views {
            if !seen.contains(u) {
                bad.push(format!(
                    "(none) | {} | view with no old link ({u})",
                    n["title"]
                ));
            }
        }
        println!("compared {} old links, {} views", links.len(), views.len());
        for line in &bad {
            println!("MISMATCH | {line}");
        }
        assert!(bad.is_empty(), "{} mismatches", bad.len());
    }
}
