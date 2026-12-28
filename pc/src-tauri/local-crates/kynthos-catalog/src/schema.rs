//! The catalog's tables and their numbered migrations. `PRAGMA user_version` records how many steps a database has.
//!
//! Rules for changing the schema once a step is released:
//! - never edit a released step; add a new one at the end;
//! - a new enum value stored in a column (`kind`, `source`) or a new required field in the JSON columns is a schema
//!   change: add a step (even an empty one), so an older Kynthos refuses the file instead of failing on its rows;
//! - every field added to the JSON columns gets `#[serde(default)]`.

use rusqlite::{Connection, TransactionBehavior};

use crate::error::{CatalogError, Result};

/// Each step runs once, in order, inside one transaction.
pub(crate) const MIGRATIONS: &[&str] = &[
    // 1: games, their keys and names, art, and the play history. Times are UTC milliseconds since 1970.
    r#"
    CREATE TABLE games (
        id                  TEXT PRIMARY KEY,
        title               TEXT NOT NULL,
        sort_title          TEXT NOT NULL,
        kind                TEXT NOT NULL,
        source              TEXT NOT NULL,
        post_url        TEXT,
        steam_app_id        INTEGER,
        installed_version   TEXT,
        install             TEXT NOT NULL,
        streaming           TEXT NOT NULL,
        host_app_uuid       TEXT,
        hidden              INTEGER NOT NULL DEFAULT 0,
        added_at            INTEGER NOT NULL,
        updated_at          INTEGER NOT NULL,
        deleted_at          INTEGER,
        rev                 INTEGER NOT NULL
    );
    CREATE INDEX games_sort ON games(sort_title);
    CREATE UNIQUE INDEX games_post ON games(post_url)
        WHERE post_url IS NOT NULL AND deleted_at IS NULL;
    CREATE UNIQUE INDEX games_host ON games(host_app_uuid)
        WHERE host_app_uuid IS NOT NULL AND deleted_at IS NULL;

    -- Keys are identities (an old library key: a download page address, apollo:<uuid>): one game each.
    CREATE TABLE game_keys (
        key     TEXT PRIMARY KEY,
        game_id TEXT NOT NULL REFERENCES games(id) ON DELETE CASCADE
    );
    CREATE INDEX game_keys_game ON game_keys(game_id);

    -- Names are for matching (the title, other titles, the host entry's name): several games may share one.
    CREATE TABLE game_names (
        game_id TEXT NOT NULL REFERENCES games(id) ON DELETE CASCADE,
        name    TEXT NOT NULL,
        PRIMARY KEY (game_id, name)
    );
    CREATE INDEX game_names_name ON game_names(name);

    CREATE TABLE art (
        game_id TEXT NOT NULL REFERENCES games(id) ON DELETE CASCADE,
        shape   TEXT NOT NULL,
        chosen  TEXT,
        auto    TEXT,
        crop    TEXT,
        PRIMARY KEY (game_id, shape)
    );

    CREATE TABLE plays (
        id         INTEGER PRIMARY KEY AUTOINCREMENT,
        game_id    TEXT NOT NULL REFERENCES games(id) ON DELETE CASCADE,
        place      TEXT NOT NULL,
        started_at INTEGER NOT NULL,
        ended_at   INTEGER
    );
    CREATE INDEX plays_game ON plays(game_id, started_at);
    -- A game is either running or not: at most one open play each.
    CREATE UNIQUE INDEX plays_one_open ON plays(game_id) WHERE ended_at IS NULL;
    "#,
    // 2: the shape a play streamed in (`landscape` or `portrait`), when known.
    r#"
    ALTER TABLE plays ADD COLUMN shape TEXT;
    "#,
    // 3: collections and collection memberships.
    r#"
    CREATE TABLE collections (
        id            TEXT PRIMARY KEY,
        name          TEXT NOT NULL,
        color         TEXT NOT NULL,
        show_on_phone INTEGER NOT NULL DEFAULT 1,
        sort          INTEGER NOT NULL DEFAULT 0,
        created_at    INTEGER NOT NULL
    );
    CREATE TABLE collection_games (
        collection_id TEXT NOT NULL,
        game_id       TEXT NOT NULL,
        PRIMARY KEY (collection_id, game_id)
    );
    CREATE INDEX collection_games_game ON collection_games(game_id);
    "#,
    // 4: per-game extras kept beside the record: the settings copies for each screen and the steps that run
    // before and after playing. Both are JSON owned by kynthos-launch; empty means none.
    r#"
    CREATE TABLE game_extras (
        game_id TEXT PRIMARY KEY REFERENCES games(id) ON DELETE CASCADE,
        screens TEXT NOT NULL DEFAULT '',
        steps   TEXT NOT NULL DEFAULT ''
    );
    "#,
];

/// How many migration steps this build knows.
pub fn latest() -> i64 {
    MIGRATIONS.len() as i64
}

/// Brings `conn` up to the latest schema. Refuses a database from a newer Kynthos rather than guessing.
/// The version is read and the steps run under one write lock, so two starts at once cannot both migrate.
pub fn migrate(conn: &mut Connection) -> Result<()> {
    conn.pragma_update(None, "foreign_keys", true)?;
    let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
    let found: i64 = tx.pragma_query_value(None, "user_version", |r| r.get(0))?;
    if !(0..=latest()).contains(&found) {
        return Err(CatalogError::TooNew {
            found,
            known: latest(),
        });
    }
    for step in MIGRATIONS.iter().skip(found as usize) {
        tx.execute_batch(step)?;
    }
    tx.pragma_update(None, "user_version", latest())?;
    tx.commit()?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn version(c: &Connection) -> i64 {
        c.pragma_query_value(None, "user_version", |r| r.get(0))
            .unwrap()
    }

    #[test]
    fn a_new_database_gets_every_step() {
        let mut c = Connection::open_in_memory().unwrap();
        migrate(&mut c).unwrap();
        assert_eq!(version(&c), latest());
    }

    #[test]
    fn migrating_twice_changes_nothing() {
        let mut c = Connection::open_in_memory().unwrap();
        migrate(&mut c).unwrap();
        migrate(&mut c).unwrap();
        assert_eq!(version(&c), latest());
    }

    #[test]
    fn a_database_from_a_newer_kynthos_is_refused() {
        let mut c = Connection::open_in_memory().unwrap();
        c.pragma_update(None, "user_version", latest() + 1).unwrap();
        assert!(matches!(migrate(&mut c), Err(CatalogError::TooNew { .. })));
    }

    #[test]
    fn a_nonsense_version_is_refused_not_wrapped() {
        let mut c = Connection::open_in_memory().unwrap();
        c.pragma_update(None, "user_version", -1).unwrap();
        assert!(matches!(migrate(&mut c), Err(CatalogError::TooNew { .. })));
    }

    #[test]
    fn migration_3_creates_empty_collection_tables_on_fresh_and_v2_dbs() {
        // Fresh database: runs all 3 migrations, no seed collections created.
        let mut fresh = Connection::open_in_memory().unwrap();
        migrate(&mut fresh).unwrap();
        assert_eq!(version(&fresh), latest());
        let count: i64 = fresh
            .query_row("SELECT COUNT(*) FROM collections", [], |r| r.get(0))
            .unwrap();
        assert_eq!(count, 0);
        let member_count: i64 = fresh
            .query_row("SELECT COUNT(*) FROM collection_games", [], |r| r.get(0))
            .unwrap();
        assert_eq!(member_count, 0);

        // v2 database: upgrades to v3 while keeping existing games intact.
        let mut v2 = Connection::open_in_memory().unwrap();
        v2.execute_batch(MIGRATIONS[0]).unwrap();
        v2.execute_batch(MIGRATIONS[1]).unwrap();
        v2.pragma_update(None, "user_version", 2).unwrap();
        v2.execute(
            "INSERT INTO games (id, title, sort_title, kind, source, install, streaming, hidden, added_at, updated_at, rev) \
             VALUES ('g1', 'Elden Ring', 'elden ring', 'game', 'host', '{}', '{}', 0, 0, 0, 1)",
            [],
        )
        .unwrap();

        migrate(&mut v2).unwrap();
        assert_eq!(version(&v2), latest());
        let v2_colls: i64 = v2
            .query_row("SELECT COUNT(*) FROM collections", [], |r| r.get(0))
            .unwrap();
        assert_eq!(v2_colls, 0);
        let title: String = v2
            .query_row("SELECT title FROM games WHERE id = 'g1'", [], |r| r.get(0))
            .unwrap();
        assert_eq!(title, "Elden Ring");
    }

    #[test]
    fn migration_4_adds_empty_extras_and_keeps_the_backup_flag() {
        let mut v3 = Connection::open_in_memory().unwrap();
        for step in &MIGRATIONS[..3] {
            v3.execute_batch(step).unwrap();
        }
        v3.pragma_update(None, "user_version", 3).unwrap();
        v3.execute(
            "INSERT INTO games (id, title, sort_title, kind, source, install, streaming, hidden, added_at, updated_at, rev) \
             VALUES ('g1', 'Elden Ring', 'elden ring', 'game', 'host', '{\"backup_saves_first\":true}', '{}', 0, 0, 0, 1)",
            [],
        )
        .unwrap();

        migrate(&mut v3).unwrap();
        assert_eq!(version(&v3), latest());
        let extras: i64 = v3
            .query_row("SELECT COUNT(*) FROM game_extras", [], |r| r.get(0))
            .unwrap();
        assert_eq!(extras, 0);
        let install: String = v3
            .query_row("SELECT install FROM games WHERE id = 'g1'", [], |r| {
                r.get(0)
            })
            .unwrap();
        assert_eq!(install, "{\"backup_saves_first\":true}");
    }
}
