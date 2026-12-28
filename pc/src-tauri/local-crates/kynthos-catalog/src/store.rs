//! `CatalogStore`: the only code that reads or writes the catalog database (the repository in
//! docs/architecture/game-catalog.md, section 3.2). Everything else asks it.
//!
//! The app holds one store behind a lock and calls it off the async runtime (`spawn_blocking`), never holding the
//! lock across an `.await`.

use std::collections::{BTreeSet, HashMap};
use std::io::Write;
use std::path::Path;
use std::time::Duration;

use chrono::{DateTime, TimeZone, Utc};
use rusqlite::{
    Connection, ErrorCode, OptionalExtension, Row, Transaction, TransactionBehavior, params,
};

use crate::error::{CatalogError, Result};
use crate::model::{
    Art, GameId, GameRecord, Install, Kind, Orientation, Place, Play, Source, Stats, Streaming,
    normalise_href, normalise_name, normalise_stream_profile, sort_title,
};
use crate::schema;

/// Which records `list` returns. Removed records are never listed (see `removed`).
#[derive(Debug, Clone, Default)]
pub struct ListFilter {
    /// Only games or only apps; both when unset.
    pub kind: Option<Kind>,
    pub include_hidden: bool,
}

/// One game for `import`, with its past plays (from the old history).
#[derive(Debug, Clone)]
pub struct ImportItem {
    pub record: GameRecord,
    pub plays: Vec<ImportedPlay>,
}

#[derive(Debug, Clone)]
pub struct ImportedPlay {
    pub place: Place,
    pub started_at: DateTime<Utc>,
    pub ended_at: DateTime<Utc>,
    /// The shape it streamed in, when known.
    pub shape: Option<Orientation>,
}

/// What `import` did.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct ImportSummary {
    pub added: Vec<GameId>,
    /// Records left out because the catalog already has them (same id, download page, host entry or key), with why.
    pub skipped: Vec<(String, String)>,
    pub plays: usize,
}

pub struct CatalogStore {
    pub(crate) conn: Connection,
}

const GAME_COLUMNS: &str = "id, title, kind, source, post_url, steam_app_id, installed_version, \
     install, streaming, host_app_uuid, hidden, added_at, updated_at, rev";
const PLAY_COLUMNS: &str = "id, game_id, place, started_at, ended_at, shape";

impl CatalogStore {
    /// Opens (or creates) the catalog at `path` and brings it to the latest schema.
    pub fn open(path: &Path) -> Result<Self> {
        let mut conn = Connection::open(path)?;
        // The wait first: switching the journal mode needs a lock.
        conn.busy_timeout(Duration::from_secs(5))?;
        // WAL lets the PC app's screens read while the remote API writes.
        conn.pragma_update(None, "journal_mode", "WAL")?;
        schema::migrate(&mut conn)?;
        Ok(Self { conn })
    }

    /// A catalog that lives only in memory (tests, dry runs of the migration).
    pub fn open_in_memory() -> Result<Self> {
        let mut conn = Connection::open_in_memory()?;
        schema::migrate(&mut conn)?;
        Ok(Self { conn })
    }

    // ------------------------------------------------------------------ games

    /// Stores a new record (rev 1, `updated_at` = `now`, `added_at` kept). The stored record is returned.
    pub fn insert(&mut self, record: &GameRecord, now: DateTime<Utc>) -> Result<GameRecord> {
        let tx = self.conn.transaction()?;
        let stored = insert_in(&tx, record, now)?;
        tx.commit()?;
        Ok(stored)
    }

    /// Saves a changed record. `record.rev` must be the version that was read: if someone saved the game since,
    /// nothing is written and `Conflict` says so. Prefer `modify` for a change to a few fields.
    pub fn update(&mut self, record: &GameRecord, now: DateTime<Utc>) -> Result<GameRecord> {
        let tx = self.conn.transaction()?;
        let stored = update_in(&tx, record, now)?;
        tx.commit()?;
        Ok(stored)
    }

    /// Reads a game, lets `change` edit it, and saves it, all under one write lock: no other writer can slip in
    /// between, so there is never a conflict to retry. `change` may refuse with an error; then nothing is saved.
    pub fn modify(
        &mut self,
        id: &GameId,
        now: DateTime<Utc>,
        change: impl FnOnce(&mut GameRecord) -> Result<()>,
    ) -> Result<GameRecord> {
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let mut record = get_in(&tx, id)?.ok_or_else(|| CatalogError::NotFound(id.clone()))?;
        change(&mut record)?;
        record.id = id.clone();
        let stored = update_in(&tx, &record, now)?;
        tx.commit()?;
        Ok(stored)
    }

    /// Adds many games and their past plays in one transaction: all of them or none. A game the catalog already
    /// has (by id, download page, host entry or key) is skipped, so running an import twice adds nothing twice.
    pub fn import(&mut self, items: &[ImportItem], now: DateTime<Utc>) -> Result<ImportSummary> {
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let mut summary = ImportSummary::default();
        for item in items {
            if let Some(why) = already_there(&tx, &item.record)? {
                summary.skipped.push((item.record.title.clone(), why));
                continue;
            }
            let stored = insert_in(&tx, &item.record, now)?;
            for p in &item.plays {
                tx.execute(
                    "INSERT INTO plays (game_id, place, started_at, ended_at, shape) VALUES (?1, ?2, ?3, ?4, ?5)",
                    params![
                        stored.id.as_str(),
                        p.place.to_column(),
                        ms(p.started_at),
                        ms(p.ended_at.max(p.started_at)),
                        shape_column(p.shape),
                    ],
                )?;
                summary.plays += 1;
            }
            summary.added.push(stored.id);
        }
        tx.commit()?;
        Ok(summary)
    }

    /// A stored, not removed record.
    pub fn get(&self, id: &GameId) -> Result<Option<GameRecord>> {
        get_in(&self.conn, id)
    }

    /// Records in title order (a leading "the" ignored). A row that cannot be read (written by a newer Kynthos, or
    /// damaged) is left out and logged, so one bad record never hides the whole library.
    pub fn list(&self, filter: &ListFilter) -> Result<Vec<GameRecord>> {
        self.list_where("deleted_at IS NULL", filter)
    }

    /// Counts `(with_art, total)` among visible library games (`Kind::Game`, not hidden,
    /// linked to a streaming host entry with a program or emulator).
    pub fn count_library_art(&self) -> Result<(usize, usize)> {
        let games = self.list(&ListFilter {
            kind: Some(Kind::Game),
            include_hidden: false,
        })?;
        let mut with_art = 0usize;
        let mut total = 0usize;
        for g in &games {
            if g.streaming.host_app_uuid.is_some()
                && (g.install.program.is_some() || g.install.emulator.is_some())
            {
                total += 1;
                if g.art
                    .iter()
                    .any(|a| a.shape != "host-cover" && a.url().is_some())
                {
                    with_art += 1;
                }
            }
        }
        Ok((with_art, total))
    }

    /// Records that were removed (they can be restored, or purged for good).
    pub fn removed(&self) -> Result<Vec<GameRecord>> {
        self.list_where(
            "deleted_at IS NOT NULL",
            &ListFilter {
                kind: None,
                include_hidden: true,
            },
        )
    }

    /// The game an old library key (`https://repacks.example/x/`, `apollo:<uuid>`) belongs to.
    pub fn find_by_key(&self, key: &str) -> Result<Option<GameRecord>> {
        let id: Option<String> = self
            .conn
            .query_row(
                "SELECT k.game_id FROM game_keys k JOIN games g ON g.id = k.game_id \
                 WHERE k.key = ?1 AND g.deleted_at IS NULL",
                [key.trim()],
                |r| r.get(0),
            )
            .optional()?;
        id.map_or(Ok(None), |id| self.get(&GameId(id)))
    }

    /// Every game known by `name` (its title or another name), compared without case or extra spaces. Several
    /// games may share a name (a repack copy and a Steam copy); the caller decides.
    pub fn find_by_name(&self, name: &str) -> Result<Vec<GameRecord>> {
        let mut stmt = self.conn.prepare(
            "SELECT n.game_id FROM game_names n JOIN games g ON g.id = n.game_id \
             WHERE n.name = ?1 AND g.deleted_at IS NULL ORDER BY g.sort_title, g.id",
        )?;
        let ids: Vec<String> = stmt
            .query_map([normalise_name(name)], |r| r.get(0))?
            .collect::<std::result::Result<_, _>>()?;
        ids.into_iter()
            .filter_map(|id| self.get(&GameId(id)).transpose())
            .collect()
    }

    pub fn find_by_post(&self, href: &str) -> Result<Option<GameRecord>> {
        self.find_by_column("post_url", &normalise_href(href))
    }

    pub fn find_by_host_app(&self, host_app_uuid: &str) -> Result<Option<GameRecord>> {
        self.find_by_column("host_app_uuid", host_app_uuid.trim())
    }

    /// Removes a game from every list. Its history, art and keys stay, so `restore` brings it back whole; its
    /// download page and host entry are freed for another record.
    pub fn remove(&mut self, id: &GameId, now: DateTime<Utc>) -> Result<()> {
        let n = self.conn.execute(
            "UPDATE games SET deleted_at = ?2, updated_at = ?2, rev = rev + 1 \
             WHERE id = ?1 AND deleted_at IS NULL",
            params![id.as_str(), ms(now)],
        )?;
        if n == 0 {
            return Err(CatalogError::NotFound(id.clone()));
        }
        Ok(())
    }

    /// Joins `from` into `into`, for one game known twice (an installed game and a host entry imported on its own).
    /// Plays, older keys and names move over; `into` takes whatever it lacks from `from` (host entry with its
    /// streaming settings, download page, Steam id, version, art per shape); `from` is removed. All in one
    /// transaction. A play still running in `from` ends now.
    pub fn merge(
        &mut self,
        from: &GameId,
        into: &GameId,
        now: DateTime<Utc>,
    ) -> Result<GameRecord> {
        if from == into {
            return Err(CatalogError::Invalid(
                "a game cannot be merged into itself".into(),
            ));
        }
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let a = get_in(&tx, into)?.ok_or_else(|| CatalogError::NotFound(into.clone()))?;
        let b = get_in(&tx, from)?.ok_or_else(|| CatalogError::NotFound(from.clone()))?;
        tx.execute(
            "UPDATE plays SET ended_at = MAX(started_at, ?2) WHERE game_id = ?1 AND ended_at IS NULL",
            params![from.as_str(), ms(now)],
        )?;
        tx.execute(
            "UPDATE plays SET game_id = ?2 WHERE game_id = ?1",
            params![from.as_str(), into.as_str()],
        )?;
        tx.execute(
            "INSERT OR IGNORE INTO collection_games (collection_id, game_id) \
             SELECT collection_id, ?2 FROM collection_games WHERE game_id = ?1",
            params![from.as_str(), into.as_str()],
        )?;
        tx.execute(
            "DELETE FROM collection_games WHERE game_id = ?1",
            [from.as_str()],
        )?;
        // `from`'s identities are unique: freed before `into` takes them.
        let mut emptied = b.clone();
        emptied.keys.clear();
        emptied.post_url = None;
        emptied.streaming.host_app_uuid = None;
        update_in(&tx, &emptied, now)?;
        tx.execute(
            "UPDATE games SET deleted_at = ?2 WHERE id = ?1",
            params![from.as_str(), ms(now)],
        )?;

        let mut joined = a.clone();
        for k in &b.keys {
            if !joined.keys.contains(k) {
                joined.keys.push(k.clone());
            }
        }
        joined.names.extend(b.names.iter().cloned());
        joined.names.push(b.title.clone());
        if joined.streaming.host_app_uuid.is_none() {
            joined.streaming = b.streaming.clone();
        }
        joined.post_url = joined.post_url.or(b.post_url.clone());
        joined.steam_app_id = joined.steam_app_id.or(b.steam_app_id);
        joined.installed_version = joined.installed_version.or(b.installed_version.clone());
        for art in &b.art {
            if !joined.art.iter().any(|x| x.shape == art.shape) {
                joined.art.push(art.clone());
            }
        }
        let stored = update_in(&tx, &joined, now)?;
        tx.commit()?;
        Ok(stored)
    }

    /// Brings a removed game back. Refused (`Duplicate`) if another game took its download page or host entry since.
    pub fn restore(&mut self, id: &GameId, now: DateTime<Utc>) -> Result<()> {
        let n = self
            .conn
            .execute(
                "UPDATE games SET deleted_at = NULL, updated_at = ?2, rev = rev + 1 \
                 WHERE id = ?1 AND deleted_at IS NOT NULL",
                params![id.as_str(), ms(now)],
            )
            .map_err(duplicate)?;
        if n == 0 {
            return Err(CatalogError::NotFound(id.clone()));
        }
        Ok(())
    }

    /// Deletes a removed game for good, with its history. Only removed games can be purged.
    pub fn purge(&mut self, id: &GameId) -> Result<()> {
        let n = self.conn.execute(
            "DELETE FROM games WHERE id = ?1 AND deleted_at IS NOT NULL",
            [id.as_str()],
        )?;
        if n == 0 {
            return Err(CatalogError::NotFound(id.clone()));
        }
        self.conn.execute(
            "DELETE FROM collection_games WHERE game_id = ?1",
            [id.as_str()],
        )?;
        Ok(())
    }

    // ------------------------------------------------------------------ play history

    /// Starts a play and returns its id. A game that already has an open play is running: its play id is returned
    /// and nothing new starts.
    pub fn start_play(
        &mut self,
        id: &GameId,
        place: &Place,
        shape: Option<Orientation>,
        at: DateTime<Utc>,
    ) -> Result<i64> {
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let open: Option<i64> = tx
            .query_row(
                "SELECT id FROM plays WHERE game_id = ?1 AND ended_at IS NULL",
                [id.as_str()],
                |r| r.get(0),
            )
            .optional()?;
        if let Some(open) = open {
            return Ok(open);
        }
        let n = tx.execute(
            "INSERT INTO plays (game_id, place, started_at, shape) \
             SELECT id, ?2, ?3, ?4 FROM games WHERE id = ?1 AND deleted_at IS NULL",
            params![id.as_str(), place.to_column(), ms(at), shape_column(shape)],
        )?;
        if n == 0 {
            return Err(CatalogError::NotFound(id.clone()));
        }
        let play = tx.last_insert_rowid();
        tx.commit()?;
        Ok(play)
    }

    /// Ends a play. Ending one that already ended changes nothing (the first end time stays). An end before the
    /// start is recorded as the start (a zero-length play), never as negative time.
    pub fn end_play(&mut self, play_id: i64, at: DateTime<Utc>) -> Result<()> {
        self.conn.execute(
            "UPDATE plays SET ended_at = MAX(started_at, ?2) WHERE id = ?1 AND ended_at IS NULL",
            params![play_id, ms(at)],
        )?;
        Ok(())
    }

    /// Records a play that already finished (the host saw a stream end, an import).
    pub fn record_play(
        &mut self,
        id: &GameId,
        place: &Place,
        shape: Option<Orientation>,
        started_at: DateTime<Utc>,
        ended_at: DateTime<Utc>,
    ) -> Result<i64> {
        let n = self.conn.execute(
            "INSERT INTO plays (game_id, place, started_at, ended_at, shape) \
             SELECT id, ?2, ?3, ?4, ?5 FROM games WHERE id = ?1 AND deleted_at IS NULL",
            params![
                id.as_str(),
                place.to_column(),
                ms(started_at),
                ms(ended_at.max(started_at)),
                shape_column(shape),
            ],
        )?;
        if n == 0 {
            return Err(CatalogError::NotFound(id.clone()));
        }
        Ok(self.conn.last_insert_rowid())
    }

    /// Ends every open play at `at` (startup after a crash or power cut: nothing can be running yet).
    /// Returns how many were closed.
    pub fn close_open_plays(&mut self, at: DateTime<Utc>) -> Result<usize> {
        Ok(self.conn.execute(
            "UPDATE plays SET ended_at = MAX(started_at, ?1) WHERE ended_at IS NULL",
            [ms(at)],
        )?)
    }

    /// Plays that have not ended (a game running now).
    /// The per-game extras `(screens, steps)` as stored JSON; empty strings when the game has none.
    pub fn extras(&self, id: &GameId) -> Result<(String, String)> {
        let row = self
            .conn
            .query_row(
                "SELECT screens, steps FROM game_extras WHERE game_id = ?1",
                [id.as_str()],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        Ok(row.unwrap_or_default())
    }

    /// Every game with extras: `(game, screens, steps)`.
    pub fn all_extras(&self) -> Result<Vec<(GameId, String, String)>> {
        let mut stmt = self
            .conn
            .prepare("SELECT game_id, screens, steps FROM game_extras")?;
        let rows = stmt.query_map([], |r| Ok((GameId(r.get(0)?), r.get(1)?, r.get(2)?)))?;
        Ok(rows.collect::<std::result::Result<_, _>>()?)
    }

    pub fn set_screens_json(&self, id: &GameId, json: &str) -> Result<()> {
        self.conn.execute(
            "INSERT INTO game_extras (game_id, screens) VALUES (?1, ?2) \
             ON CONFLICT(game_id) DO UPDATE SET screens = excluded.screens",
            [id.as_str(), json],
        )?;
        Ok(())
    }

    pub fn set_steps_json(&self, id: &GameId, json: &str) -> Result<()> {
        self.conn.execute(
            "INSERT INTO game_extras (game_id, steps) VALUES (?1, ?2) \
             ON CONFLICT(game_id) DO UPDATE SET steps = excluded.steps",
            [id.as_str(), json],
        )?;
        Ok(())
    }

    pub fn open_plays(&self) -> Result<Vec<Play>> {
        query_plays(
            &self.conn,
            &format!(
                "SELECT {PLAY_COLUMNS} FROM plays WHERE ended_at IS NULL ORDER BY started_at, id"
            ),
            [],
        )
    }

    /// The newest `limit` plays of every game (removed ones left out), newest first.
    pub fn recent_plays(&self, limit: usize) -> Result<Vec<Play>> {
        let cols = PLAY_COLUMNS
            .split(", ")
            .map(|c| format!("p.{c}"))
            .collect::<Vec<_>>()
            .join(", ");
        query_plays(
            &self.conn,
            &format!(
                "SELECT {cols} FROM plays p JOIN games g ON g.id = p.game_id \
                 WHERE g.deleted_at IS NULL ORDER BY p.started_at DESC, p.id DESC LIMIT ?1"
            ),
            [limit.min(i64::MAX as usize) as i64],
        )
    }

    /// Like `recent_plays`, but only plays of games that have a host entry (what stream history shows). The
    /// limit counts those plays only, so plays of games without a host entry cannot push them out.
    pub fn recent_host_plays(&self, limit: usize) -> Result<Vec<Play>> {
        let cols = PLAY_COLUMNS
            .split(", ")
            .map(|c| format!("p.{c}"))
            .collect::<Vec<_>>()
            .join(", ");
        query_plays(
            &self.conn,
            &format!(
                "SELECT {cols} FROM plays p JOIN games g ON g.id = p.game_id                  WHERE g.deleted_at IS NULL AND g.host_app_uuid IS NOT NULL                  ORDER BY p.started_at DESC, p.id DESC LIMIT ?1"
            ),
            [limit.min(i64::MAX as usize) as i64],
        )
    }

    /// Every play of one game, oldest first.
    pub fn plays(&self, id: &GameId) -> Result<Vec<Play>> {
        query_plays(
            &self.conn,
            &format!("SELECT {PLAY_COLUMNS} FROM plays WHERE game_id = ?1 ORDER BY started_at, id"),
            [id.as_str()],
        )
    }

    pub fn stats(&self, id: &GameId) -> Result<Stats> {
        let plays = self.plays(id)?;
        let total_seconds = plays
            .iter()
            .filter_map(|p| {
                p.ended_at
                    .map(|end| (end - p.started_at).num_seconds().max(0))
            })
            .sum();
        let last = plays.iter().max_by_key(|p| (p.started_at, p.id));
        Ok(Stats {
            plays: u32::try_from(plays.len()).unwrap_or(u32::MAX),
            total_seconds,
            last_played: last.map(|p| p.ended_at.unwrap_or(p.started_at)),
            last_place: last.map(|p| p.place.clone()),
        })
    }

    // ------------------------------------------------------------------ backups

    /// Writes every record (hidden and removed ones too) and all plays to `path` as JSON: a human-readable backup.
    /// Read in one transaction, written to a sibling file, flushed to disk, then moved into place.
    pub fn export_json(&self, path: &Path) -> Result<()> {
        #[derive(serde::Serialize)]
        struct Export {
            schema: i64,
            games: Vec<GameRecord>,
            removed: Vec<GameRecord>,
            plays: Vec<Play>,
        }
        let body = {
            let tx = self.conn.unchecked_transaction()?;
            let all = ListFilter {
                kind: None,
                include_hidden: true,
            };
            let export = Export {
                schema: schema::latest(),
                games: list_where_in(&tx, "deleted_at IS NULL", &all)?,
                removed: list_where_in(&tx, "deleted_at IS NOT NULL", &all)?,
                plays: query_plays(
                    &tx,
                    &format!("SELECT {PLAY_COLUMNS} FROM plays ORDER BY started_at, id"),
                    [],
                )?,
            };
            serde_json::to_vec_pretty(&export)?
        };
        write_atomically(path, &body)
    }

    /// A consistent copy of the whole database at `path` (safe while the app is running; includes what is still
    /// in the write-ahead log). `path` must not exist yet.
    pub fn backup_to(&self, path: &Path) -> Result<()> {
        let target = path.to_string_lossy().to_string();
        self.conn.execute("VACUUM INTO ?1", [target])?;
        Ok(())
    }

    // ------------------------------------------------------------------ helpers

    fn list_where(&self, condition: &str, filter: &ListFilter) -> Result<Vec<GameRecord>> {
        list_where_in(&self.conn, condition, filter)
    }

    fn find_by_column(&self, column: &'static str, value: &str) -> Result<Option<GameRecord>> {
        if value.is_empty() {
            return Ok(None);
        }
        let id: Option<String> = self
            .conn
            .query_row(
                &format!("SELECT id FROM games WHERE {column} = ?1 AND deleted_at IS NULL"),
                [value],
                |r| r.get(0),
            )
            .optional()?;
        id.map_or(Ok(None), |id| self.get(&GameId(id)))
    }
}

// ---------------------------------------------------------------------- writing

/// The record as it is stored: trimmed, empty optional text turned into none, the repack address in one form,
/// keys without duplicates, names normalised and including the title. Fails if a rule is broken.
fn prepared(record: &GameRecord) -> Result<GameRecord> {
    let mut r = record.clone();
    r.title = r.title.trim().to_string();
    if r.title.is_empty() {
        return Err(CatalogError::Invalid("a game needs a title".into()));
    }
    let blank_to_none =
        |v: Option<String>| v.map(|s| s.trim().to_string()).filter(|s| !s.is_empty());
    r.post_url = blank_to_none(r.post_url).map(|h| normalise_href(&h));
    r.installed_version = blank_to_none(r.installed_version);
    r.streaming.host_app_uuid = blank_to_none(r.streaming.host_app_uuid);
    r.streaming.stream_profile = normalise_stream_profile(r.streaming.stream_profile.as_deref())
        .map_err(CatalogError::Invalid)?;
    if !(100..=200).contains(&r.streaming.resolution_boost) {
        return Err(CatalogError::Invalid(format!(
            "resolution boost {} is outside 100 to 200 percent",
            r.streaming.resolution_boost
        )));
    }
    if let Some(e) = &r.install.emulator
        && (e.program.trim().is_empty() || e.game_file.trim().is_empty())
    {
        return Err(CatalogError::Invalid(
            "an emulator game needs the emulator and the game file".into(),
        ));
    }
    let keys: BTreeSet<String> = r
        .keys
        .iter()
        .map(|k| k.trim().to_string())
        .filter(|k| !k.is_empty())
        .collect();
    r.keys = keys.into_iter().collect();
    let mut names: BTreeSet<String> = r
        .names
        .iter()
        .map(|n| normalise_name(n))
        .filter(|n| !n.is_empty())
        .collect();
    names.insert(normalise_name(&r.title));
    r.names = names.into_iter().collect();
    Ok(r)
}

fn insert_in(tx: &Transaction<'_>, record: &GameRecord, now: DateTime<Utc>) -> Result<GameRecord> {
    let mut stored = prepared(record)?;
    stored.rev = 1;
    stored.updated_at = now;
    tx.execute(
        &format!(
            "INSERT INTO games ({GAME_COLUMNS}, sort_title) \
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15)"
        ),
        params![
            stored.id.as_str(),
            stored.title,
            enum_text(&stored.kind)?,
            enum_text(&stored.source)?,
            stored.post_url,
            stored.steam_app_id,
            stored.installed_version,
            serde_json::to_string(&stored.install)?,
            serde_json::to_string(&stored.streaming)?,
            stored.streaming.host_app_uuid,
            stored.hidden,
            ms(stored.added_at),
            ms(stored.updated_at),
            stored.rev,
            sort_title(&stored.title),
        ],
    )
    .map_err(duplicate)?;
    write_children(tx, &stored)?;
    Ok(stored)
}

fn update_in(tx: &Transaction<'_>, record: &GameRecord, now: DateTime<Utc>) -> Result<GameRecord> {
    let mut stored = prepared(record)?;
    stored.rev = record.rev + 1;
    stored.updated_at = now;
    let changed = tx
        .execute(
            "UPDATE games SET title = ?2, sort_title = ?3, kind = ?4, source = ?5, post_url = ?6, \
             steam_app_id = ?7, installed_version = ?8, install = ?9, streaming = ?10, host_app_uuid = ?11, \
             hidden = ?12, updated_at = ?13, rev = ?14 \
             WHERE id = ?1 AND rev = ?15 AND deleted_at IS NULL",
            params![
                stored.id.as_str(),
                stored.title,
                sort_title(&stored.title),
                enum_text(&stored.kind)?,
                enum_text(&stored.source)?,
                stored.post_url,
                stored.steam_app_id,
                stored.installed_version,
                serde_json::to_string(&stored.install)?,
                serde_json::to_string(&stored.streaming)?,
                stored.streaming.host_app_uuid,
                stored.hidden,
                ms(stored.updated_at),
                stored.rev,
                record.rev,
            ],
        )
        .map_err(duplicate)?;
    if changed == 0 {
        let now_rev: Option<(i64, Option<i64>)> = tx
            .query_row(
                "SELECT rev, deleted_at FROM games WHERE id = ?1",
                [record.id.as_str()],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        return Err(match now_rev {
            None | Some((_, Some(_))) => CatalogError::NotFound(record.id.clone()),
            Some((now, None)) => CatalogError::Conflict {
                id: record.id.clone(),
                read: record.rev,
                now,
            },
        });
    }
    for table in ["game_keys", "game_names", "art"] {
        tx.execute(
            &format!("DELETE FROM {table} WHERE game_id = ?1"),
            [stored.id.as_str()],
        )?;
    }
    write_children(tx, &stored)?;
    Ok(stored)
}

fn write_children(tx: &Transaction<'_>, r: &GameRecord) -> Result<()> {
    for key in &r.keys {
        tx.execute(
            "INSERT INTO game_keys (key, game_id) VALUES (?1, ?2)",
            params![key, r.id.as_str()],
        )
        .map_err(duplicate)?;
    }
    for name in &r.names {
        tx.execute(
            "INSERT INTO game_names (game_id, name) VALUES (?1, ?2)",
            params![r.id.as_str(), name],
        )?;
    }
    for a in &r.art {
        tx.execute(
            "INSERT INTO art (game_id, shape, chosen, auto, crop) VALUES (?1, ?2, ?3, ?4, ?5)",
            params![
                r.id.as_str(),
                a.shape,
                a.chosen,
                a.auto,
                a.crop.as_ref().map(serde_json::to_string).transpose()?,
            ],
        )?;
    }
    Ok(())
}

/// Why an imported record is already in the catalog, if it is.
fn already_there(tx: &Transaction<'_>, record: &GameRecord) -> Result<Option<String>> {
    let r = prepared(record)?;
    let exists = |sql: &str, value: &str| -> Result<bool> {
        Ok(tx.query_row(sql, [value], |_| Ok(())).optional()?.is_some())
    };
    if exists("SELECT 1 FROM games WHERE id = ?1", r.id.as_str())? {
        return Ok(Some("same id".into()));
    }
    if let Some(h) = &r.post_url
        && exists(
            "SELECT 1 FROM games WHERE post_url = ?1 AND deleted_at IS NULL",
            h,
        )?
    {
        return Ok(Some(format!("download page {h} is already in the catalog")));
    }
    if let Some(u) = &r.streaming.host_app_uuid
        && exists(
            "SELECT 1 FROM games WHERE host_app_uuid = ?1 AND deleted_at IS NULL",
            u,
        )?
    {
        return Ok(Some(format!("host entry {u} is already in the catalog")));
    }
    for k in &r.keys {
        if exists("SELECT 1 FROM game_keys WHERE key = ?1", k)? {
            return Ok(Some(format!("key {k} is already in the catalog")));
        }
    }
    Ok(None)
}

/// A unique-index violation as a `Duplicate`, naming what was taken; every other error unchanged.
fn duplicate(e: rusqlite::Error) -> CatalogError {
    if let rusqlite::Error::SqliteFailure(f, msg) = &e
        && f.code == ErrorCode::ConstraintViolation
    {
        let m = msg.clone().unwrap_or_default();
        let what = if m.contains("post_url") {
            "download page"
        } else if m.contains("host_app_uuid") {
            "host entry"
        } else if m.contains("game_keys") {
            "key"
        } else {
            return CatalogError::Database(e);
        };
        return CatalogError::Duplicate(what.into());
    }
    CatalogError::Database(e)
}

fn write_atomically(path: &Path, body: &[u8]) -> Result<()> {
    let tmp = path.with_extension("json.new");
    let written = (|| -> Result<()> {
        let mut f = std::fs::File::create(&tmp)?;
        f.write_all(body)?;
        f.sync_all()?;
        drop(f);
        std::fs::rename(&tmp, path)?;
        Ok(())
    })();
    if written.is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
    written
}

// ---------------------------------------------------------------------- reading

fn get_in(conn: &Connection, id: &GameId) -> Result<Option<GameRecord>> {
    let row = conn
        .query_row(
            &format!("SELECT {GAME_COLUMNS} FROM games WHERE id = ?1 AND deleted_at IS NULL"),
            [id.as_str()],
            read_game,
        )
        .optional()?;
    let Some(mut game) = row.transpose()? else {
        return Ok(None);
    };
    let mut keys = children(
        conn,
        "SELECT game_id, key FROM game_keys WHERE game_id = ?1 ORDER BY key",
        Some(id),
    )?;
    let mut names = children(
        conn,
        "SELECT game_id, name FROM game_names WHERE game_id = ?1 ORDER BY name",
        Some(id),
    )?;
    let mut art = all_art(conn, Some(id))?;
    game.keys = keys.remove(id.as_str()).unwrap_or_default();
    game.names = names.remove(id.as_str()).unwrap_or_default();
    game.art = art.remove(id.as_str()).unwrap_or_default();
    Ok(Some(game))
}

fn list_where_in(
    conn: &Connection,
    condition: &str,
    filter: &ListFilter,
) -> Result<Vec<GameRecord>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {GAME_COLUMNS} FROM games WHERE {condition} ORDER BY sort_title, id"
    ))?;
    let mut games = Vec::new();
    for row in stmt.query_map([], read_game)? {
        let game = match row? {
            Ok(g) => g,
            Err(e) => {
                tracing::warn!("catalog: skipped a record that could not be read: {e}");
                continue;
            }
        };
        if !filter.include_hidden && game.hidden {
            continue;
        }
        if filter.kind.is_some_and(|k| k != game.kind) {
            continue;
        }
        games.push(game);
    }
    let mut keys = children(
        conn,
        "SELECT game_id, key FROM game_keys ORDER BY key",
        None,
    )?;
    let mut names = children(
        conn,
        "SELECT game_id, name FROM game_names ORDER BY name",
        None,
    )?;
    let mut art = all_art(conn, None)?;
    for g in &mut games {
        g.keys = keys.remove(g.id.as_str()).unwrap_or_default();
        g.names = names.remove(g.id.as_str()).unwrap_or_default();
        g.art = art.remove(g.id.as_str()).unwrap_or_default();
    }
    Ok(games)
}

/// Rows of (game id, text) grouped by game; for one game when `id` is given (the query then takes ?1).
fn children(
    conn: &Connection,
    sql: &str,
    id: Option<&GameId>,
) -> Result<HashMap<String, Vec<String>>> {
    let mut stmt = conn.prepare(sql)?;
    let map = |r: &Row<'_>| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?));
    let rows: Vec<(String, String)> = match id {
        Some(id) => stmt
            .query_map([id.as_str()], map)?
            .collect::<std::result::Result<_, _>>()?,
        None => stmt
            .query_map([], map)?
            .collect::<std::result::Result<_, _>>()?,
    };
    let mut out: HashMap<String, Vec<String>> = HashMap::new();
    for (game, text) in rows {
        out.entry(game).or_default().push(text);
    }
    Ok(out)
}

fn all_art(conn: &Connection, id: Option<&GameId>) -> Result<HashMap<String, Vec<Art>>> {
    let sql = match id {
        Some(_) => {
            "SELECT game_id, shape, chosen, auto, crop FROM art WHERE game_id = ?1 ORDER BY shape"
        }
        None => "SELECT game_id, shape, chosen, auto, crop FROM art ORDER BY shape",
    };
    let mut stmt = conn.prepare(sql)?;
    let map = |r: &Row<'_>| {
        Ok((
            r.get::<_, String>(0)?,
            r.get::<_, String>(1)?,
            r.get::<_, Option<String>>(2)?,
            r.get::<_, Option<String>>(3)?,
            r.get::<_, Option<String>>(4)?,
        ))
    };
    let rows: Vec<_> = match id {
        Some(id) => stmt
            .query_map([id.as_str()], map)?
            .collect::<std::result::Result<_, _>>()?,
        None => stmt
            .query_map([], map)?
            .collect::<std::result::Result<_, _>>()?,
    };
    let mut out: HashMap<String, Vec<Art>> = HashMap::new();
    for (game, shape, chosen, auto, crop) in rows {
        let crop = match crop.map(|c| serde_json::from_str(&c)).transpose() {
            Ok(c) => c,
            Err(e) => {
                tracing::warn!("catalog: a crop could not be read and was dropped: {e}");
                None
            }
        };
        out.entry(game).or_default().push(Art {
            shape,
            chosen,
            auto,
            crop,
        });
    }
    Ok(out)
}

fn query_plays<P: rusqlite::Params>(conn: &Connection, sql: &str, p: P) -> Result<Vec<Play>> {
    let mut stmt = conn.prepare(sql)?;
    let rows = stmt.query_map(p, |r| {
        Ok(Play {
            id: r.get(0)?,
            game_id: GameId(r.get(1)?),
            place: Place::from_column(&r.get::<_, String>(2)?),
            started_at: from_ms(r.get(3)?),
            ended_at: r.get::<_, Option<i64>>(4)?.map(from_ms),
            shape: match r.get::<_, Option<String>>(5)?.as_deref() {
                Some("portrait") => Some(Orientation::Portrait),
                Some("landscape") => Some(Orientation::Landscape),
                _ => None,
            },
        })
    })?;
    Ok(rows.collect::<std::result::Result<_, _>>()?)
}

fn shape_column(shape: Option<Orientation>) -> Option<&'static str> {
    shape.map(|s| match s {
        Orientation::Landscape => "landscape",
        Orientation::Portrait => "portrait",
    })
}

/// Reads one `games` row (keys, names and art are filled in by the caller). The inner `Result` carries JSON and
/// enum errors, which rusqlite's row closure cannot.
fn read_game(r: &Row<'_>) -> rusqlite::Result<Result<GameRecord>> {
    let id: String = r.get(0)?;
    let title: String = r.get(1)?;
    let kind: String = r.get(2)?;
    let source: String = r.get(3)?;
    let post_url: Option<String> = r.get(4)?;
    let steam_app_id: Option<u32> = r.get(5)?;
    let installed_version: Option<String> = r.get(6)?;
    let install: String = r.get(7)?;
    let streaming: String = r.get(8)?;
    let host_app_uuid: Option<String> = r.get(9)?;
    let hidden: bool = r.get(10)?;
    let added_at: i64 = r.get(11)?;
    let updated_at: i64 = r.get(12)?;
    let rev: i64 = r.get(13)?;
    Ok((|| {
        let mut streaming: Streaming = serde_json::from_str(&streaming)?;
        // The column is the truth for the host link (it carries the unique index).
        streaming.host_app_uuid = host_app_uuid;
        Ok(GameRecord {
            id: GameId(id),
            title,
            kind: enum_from::<Kind>(&kind)?,
            source: enum_from::<Source>(&source)?,
            keys: Vec::new(),
            names: Vec::new(),
            post_url,
            steam_app_id,
            installed_version,
            install: serde_json::from_str::<Install>(&install)?,
            streaming,
            art: Vec::new(),
            hidden,
            added_at: from_ms(added_at),
            updated_at: from_ms(updated_at),
            rev,
        })
    })())
}

// ---------------------------------------------------------------------- values

/// The serde name of a plain enum (`"repack"`), as stored in its column.
fn enum_text<T: serde::Serialize>(v: &T) -> Result<String> {
    match serde_json::to_value(v)? {
        serde_json::Value::String(s) => Ok(s),
        other => Err(CatalogError::Invalid(format!("not a plain name: {other}"))),
    }
}

fn enum_from<T: serde::de::DeserializeOwned>(s: &str) -> Result<T> {
    Ok(serde_json::from_value(serde_json::Value::String(
        s.to_string(),
    ))?)
}

/// Times are stored as UTC milliseconds: one form, ordered correctly by SQL, no time zone text to compare.
fn ms(t: DateTime<Utc>) -> i64 {
    t.timestamp_millis()
}

fn from_ms(v: i64) -> DateTime<Utc> {
    Utc.timestamp_millis_opt(v)
        .single()
        .unwrap_or(DateTime::<Utc>::UNIX_EPOCH)
}
