//! Append-only `activity.jsonl` store with 2000-entry / 90-day cap and problem tracking.

use super::model::{ActivityEntry, ActivityKind, KEEP_DAYS, MAX_ENTRIES, make_entry};
use crate::playtime::model::parse_local;
use chrono::{DateTime, Duration, Local};
use std::io::Write;
use std::path::{Path, PathBuf};

/// Path to `remote/activity.jsonl` inside the app data folder.
pub fn default_path() -> PathBuf {
    crate::lan_config::data_dir()
        .join("remote")
        .join("activity.jsonl")
}

/// Prunes entries older than `KEEP_DAYS` (90 days) and caps to the newest `MAX_ENTRIES` (2000).
/// Returns how many entries were removed.
pub fn prune_entries(entries: &mut Vec<ActivityEntry>, now: DateTime<Local>) -> usize {
    let cutoff = now.date_naive() - Duration::days(KEEP_DAYS);
    let before = entries.len();
    entries.retain(|entry| {
        let Some(dt) = parse_local(&entry.at) else {
            return false;
        };
        dt.date_naive() >= cutoff
    });
    if entries.len() > MAX_ENTRIES {
        let drop_count = entries.len() - MAX_ENTRIES;
        entries.drain(..drop_count);
    }
    before.saturating_sub(entries.len())
}

/// Append-only JSONL-backed activity timeline store.
pub struct ActivityStore {
    path: PathBuf,
    entries: Vec<ActivityEntry>,
}

impl ActivityStore {
    /// Opens `path`, loading existing entries and pruning old or excess ones.
    pub fn open(path: PathBuf) -> Self {
        Self::open_at(path, Local::now())
    }

    pub fn open_at(path: PathBuf, now: DateTime<Local>) -> Self {
        let mut entries = load_jsonl(&path);
        let pruned = prune_entries(&mut entries, now);
        let store = Self { path, entries };
        if pruned > 0
            && let Err(e) = store.rewrite_all()
        {
            tracing::warn!("Could not rewrite pruned activity log: {e}");
        }
        store
    }

    /// Returns the newest `limit` entries, newest first.
    pub fn list(&self, limit: usize) -> Vec<ActivityEntry> {
        self.entries.iter().rev().take(limit).cloned().collect()
    }

    /// Looks up an entry by id.
    pub fn get(&self, id: &str) -> Option<&ActivityEntry> {
        self.entries.iter().find(|e| e.id == id)
    }

    /// Appends one entry to memory and `activity.jsonl`, pruning when over cap or age.
    pub fn append(&mut self, entry: ActivityEntry, now: DateTime<Local>) -> Result<(), String> {
        self.entries.push(entry.clone());
        let pruned = prune_entries(&mut self.entries, now);
        if pruned > 0 {
            return self.rewrite_all();
        }
        append_line(&self.path, &entry)
    }

    /// Records a setup-and-health problem if no unfixed entry for `fix_id` already exists.
    /// Returns `Ok(true)` if a new entry was appended.
    pub fn record_problem(
        &mut self,
        fix_id: &str,
        title: String,
        detail: String,
        now: DateTime<Local>,
    ) -> Result<bool, String> {
        let already_open = self.entries.iter().any(|e| {
            e.kind == ActivityKind::Problem && e.fix_id.as_deref() == Some(fix_id) && !e.fixed
        });
        if already_open {
            return Ok(false);
        }
        let entry = make_entry(
            now,
            ActivityKind::Problem,
            title,
            detail,
            None,
            Some(fix_id.to_string()),
        );
        self.append(entry, now)?;
        Ok(true)
    }

    /// Marks all unfixed entries for `fix_id` as fixed. Returns `Ok(true)` if any changed.
    pub fn mark_fix_id_fixed(&mut self, fix_id: &str) -> Result<bool, String> {
        let mut changed = false;
        for entry in &mut self.entries {
            if entry.fix_id.as_deref() == Some(fix_id) && !entry.fixed {
                entry.fixed = true;
                changed = true;
            }
        }
        if changed {
            self.rewrite_all()?;
        }
        Ok(changed)
    }

    /// Marks entry `id` (and any unfixed entries sharing its `fix_id`) as fixed.
    pub fn mark_entry_fixed(&mut self, id: &str) -> Result<Option<ActivityEntry>, String> {
        let Some(pos) = self.entries.iter().position(|e| e.id == id) else {
            return Ok(None);
        };
        let fix_id = self.entries[pos].fix_id.clone();
        self.entries[pos].fixed = true;
        if let Some(fid) = &fix_id {
            for entry in &mut self.entries {
                if entry.fix_id.as_deref() == Some(fid.as_str()) {
                    entry.fixed = true;
                }
            }
        }
        let updated = self.entries[pos].clone();
        self.rewrite_all()?;
        Ok(Some(updated))
    }

    fn rewrite_all(&self) -> Result<(), String> {
        if let Some(dir) = self.path.parent() {
            std::fs::create_dir_all(dir)
                .map_err(|e| format!("Could not save activity log: {e}"))?;
        }
        let mut buf = String::new();
        for entry in &self.entries {
            let line = serde_json::to_string(entry).map_err(|e| e.to_string())?;
            buf.push_str(&line);
            buf.push('\n');
        }
        let tmp = self.path.with_extension("jsonl.new");
        std::fs::write(&tmp, buf).map_err(|e| format!("Could not save activity log: {e}"))?;
        std::fs::rename(&tmp, &self.path).map_err(|e| format!("Could not save activity log: {e}"))
    }
}

fn load_jsonl(path: &Path) -> Vec<ActivityEntry> {
    let Ok(text) = std::fs::read_to_string(path) else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for line in text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        match serde_json::from_str::<ActivityEntry>(trimmed) {
            Ok(entry) => out.push(entry),
            Err(e) => tracing::warn!("Skipping malformed activity.jsonl line: {e}"),
        }
    }
    out
}

fn append_line(path: &Path, entry: &ActivityEntry) -> Result<(), String> {
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir).map_err(|e| format!("Could not save activity log: {e}"))?;
    }
    let mut line = serde_json::to_string(entry).map_err(|e| e.to_string())?;
    line.push('\n');
    let mut file = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(path)
        .map_err(|e| format!("Could not save activity log: {e}"))?;
    file.write_all(line.as_bytes())
        .map_err(|e| format!("Could not save activity log: {e}"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::playtime::model::format_local;
    use chrono::TimeZone;

    fn temp_path(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "kynthos-activity-store-{name}-{}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir.join("activity.jsonl")
    }

    fn local_at(year: i32, month: u32, day: u32, hour: u32, min: u32) -> DateTime<Local> {
        let naive = chrono::NaiveDate::from_ymd_opt(year, month, day)
            .unwrap()
            .and_hms_opt(hour, min, 0)
            .unwrap();
        Local.from_local_datetime(&naive).earliest().unwrap()
    }

    #[test]
    fn prunes_entries_older_than_90_days_and_caps_to_2000() {
        let path = temp_path("cap_prune");
        let now = local_at(2026, 12, 17, 18, 0);
        let too_old = now - Duration::days(91);
        let mut store = ActivityStore::open_at(path.clone(), now);

        store
            .append(
                make_entry(too_old, ActivityKind::Game, "Old", "old", None, None),
                now,
            )
            .unwrap();
        assert!(store.list(10).is_empty());

        for i in 0..2005 {
            let t = now - Duration::seconds((2005 - i) as i64);
            store
                .append(
                    make_entry(
                        t,
                        ActivityKind::Message,
                        format!("Msg {i}"),
                        "hi",
                        None,
                        None,
                    ),
                    now,
                )
                .unwrap();
        }
        let listed = store.list(2500);
        assert_eq!(listed.len(), MAX_ENTRIES);
        assert_eq!(listed[0].title, "Msg 2004");
        assert_eq!(listed[MAX_ENTRIES - 1].title, "Msg 5");

        let reloaded = ActivityStore::open_at(path.clone(), now);
        assert_eq!(reloaded.list(2500).len(), MAX_ENTRIES);
        let _ = std::fs::remove_dir_all(path.parent().unwrap());
    }

    #[test]
    fn problem_deduplicates_until_marked_fixed_and_persists() {
        let path = temp_path("problem_fixed");
        let now = local_at(2026, 12, 17, 18, 24);
        let mut store = ActivityStore::open_at(path.clone(), now);

        assert!(
            store
                .record_problem("firewall", "Firewall".into(), "No rule yet".into(), now)
                .unwrap()
        );
        // Same unfixed problem does not add a duplicate.
        assert!(
            !store
                .record_problem("firewall", "Firewall".into(), "No rule yet".into(), now)
                .unwrap()
        );
        let items = store.list(10);
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].fix_id.as_deref(), Some("firewall"));
        assert!(!items[0].fixed);
        assert_eq!(items[0].at, format_local(now));

        // Turning ready marks it fixed and persists across reload.
        assert!(store.mark_fix_id_fixed("firewall").unwrap());
        assert!(!store.mark_fix_id_fixed("firewall").unwrap());
        let reloaded = ActivityStore::open_at(path.clone(), now);
        assert!(reloaded.list(10)[0].fixed);

        // A new recurrence after being fixed creates a fresh unfixed entry.
        assert!(
            store
                .record_problem(
                    "firewall",
                    "Firewall".into(),
                    "Rule missing again".into(),
                    now
                )
                .unwrap()
        );
        assert_eq!(store.list(10).len(), 2);
        let _ = std::fs::remove_dir_all(path.parent().unwrap());
    }
}
