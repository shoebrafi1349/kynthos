//! "What Kynthos fixed on its own": `health-history.json`, newest first, capped at 50.

use crate::sys::{data_dir, write_atomic};
use crate::types::RecentFix;
use chrono::{DateTime, Utc};
use std::path::PathBuf;

pub const HISTORY_CAP: usize = 50;

pub struct HistoryStore {
    path: PathBuf,
}

impl HistoryStore {
    pub fn new(path: PathBuf) -> Self {
        Self { path }
    }

    pub fn default_store() -> Self {
        Self::new(data_dir().join("health").join("health-history.json"))
    }

    /// Newest first. A missing or damaged file reads as empty (never blocks a repair).
    pub fn recent(&self) -> Vec<RecentFix> {
        let Ok(text) = std::fs::read_to_string(&self.path) else {
            return vec![];
        };
        serde_json::from_str::<Vec<RecentFix>>(&text).unwrap_or_else(|e| {
            tracing::warn!("health history unreadable, starting fresh: {e}");
            vec![]
        })
    }

    pub fn add(&self, title: &str, detail: &str, now: DateTime<Utc>) -> std::io::Result<RecentFix> {
        let entry = RecentFix {
            id: uuid::Uuid::new_v4().to_string(),
            title: title.into(),
            detail: detail.into(),
            at: kynthos_apollo::ist::iso_string(now),
        };
        let mut all = self.recent();
        all.insert(0, entry.clone());
        all.truncate(HISTORY_CAP);
        let bytes = serde_json::to_vec_pretty(&all).map_err(std::io::Error::other)?;
        write_atomic(&self.path, &bytes)?;
        Ok(entry)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_store() -> (HistoryStore, PathBuf) {
        let dir = std::env::temp_dir().join(format!("kynthos-hist-{}", uuid::Uuid::new_v4()));
        (HistoryStore::new(dir.join("health-history.json")), dir)
    }

    fn at(n: i64) -> DateTime<Utc> {
        DateTime::from_timestamp(1_790_000_000 + n, 0).unwrap()
    }

    #[test]
    fn missing_file_is_empty() {
        let (store, _dir) = temp_store();
        assert!(store.recent().is_empty());
    }

    #[test]
    fn newest_first_and_ist_stamp() {
        let (store, dir) = temp_store();
        store.add("one", "a", at(0)).unwrap();
        store.add("two", "b", at(60)).unwrap();
        let list = store.recent();
        assert_eq!(list[0].title, "two");
        assert_eq!(list[1].title, "one");
        assert!(list[0].at.ends_with("+05:30"));
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn capped_at_fifty() {
        let (store, dir) = temp_store();
        for i in 0..(HISTORY_CAP + 7) {
            store.add(&format!("fix {i}"), "x", at(i as i64)).unwrap();
        }
        let list = store.recent();
        assert_eq!(list.len(), HISTORY_CAP);
        assert_eq!(list[0].title, format!("fix {}", HISTORY_CAP + 6));
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn damaged_file_starts_fresh() {
        let (store, dir) = temp_store();
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(&store.path, "{not json").unwrap();
        assert!(store.recent().is_empty());
        store.add("ok", "x", at(0)).unwrap();
        assert_eq!(store.recent().len(), 1);
        let _ = std::fs::remove_dir_all(dir);
    }
}
