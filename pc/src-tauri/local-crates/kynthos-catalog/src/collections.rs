//! Collections and game memberships stored in the catalog database.

use std::collections::{BTreeSet, HashMap};

use chrono::{DateTime, TimeZone, Utc};
use rusqlite::{Connection, OptionalExtension, TransactionBehavior, params};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::error::{CatalogError, Result};
use crate::model::GameId;
use crate::store::CatalogStore;

/// One user-created collection with its current game count.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Collection {
    pub id: String,
    pub name: String,
    pub color: String,
    pub show_on_phone: bool,
    pub sort: i64,
    pub created_at: DateTime<Utc>,
    pub count: u32,
}

fn clean_name(raw: &str) -> Result<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(CatalogError::Invalid(
            "a collection needs a name".to_string(),
        ));
    }
    if trimmed.chars().any(char::is_control) {
        return Err(CatalogError::Invalid(
            "collection name cannot contain control characters".to_string(),
        ));
    }
    Ok(trimmed.to_string())
}

fn clean_color(raw: &str) -> Result<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(CatalogError::Invalid(
            "a collection needs a colour".to_string(),
        ));
    }
    Ok(trimmed.to_string())
}

fn from_ms(v: i64) -> DateTime<Utc> {
    Utc.timestamp_millis_opt(v)
        .single()
        .unwrap_or(DateTime::<Utc>::UNIX_EPOCH)
}

fn get_collection_in(conn: &Connection, id: &str) -> Result<Option<Collection>> {
    conn.query_row(
        "SELECT c.id, c.name, c.color, c.show_on_phone, c.sort, c.created_at, \
         COUNT(CASE WHEN cg.game_id IS NOT NULL AND (g.id IS NULL OR g.deleted_at IS NULL) THEN 1 END) \
         FROM collections c \
         LEFT JOIN collection_games cg ON cg.collection_id = c.id \
         LEFT JOIN games g ON g.id = cg.game_id \
         WHERE c.id = ?1 \
         GROUP BY c.id",
        [id],
        |r| {
            let count: i64 = r.get(6)?;
            Ok(Collection {
                id: r.get(0)?,
                name: r.get(1)?,
                color: r.get(2)?,
                show_on_phone: r.get::<_, i64>(3)? != 0,
                sort: r.get(4)?,
                created_at: from_ms(r.get(5)?),
                count: u32::try_from(count.max(0)).unwrap_or(u32::MAX),
            })
        },
    )
    .optional()
    .map_err(CatalogError::from)
}

impl CatalogStore {
    /// Lists every collection sorted by `sort` then `name`, with its current game count.
    pub fn list_collections(&self) -> Result<Vec<Collection>> {
        let mut stmt = self.conn.prepare(
            "SELECT c.id, c.name, c.color, c.show_on_phone, c.sort, c.created_at, \
             COUNT(CASE WHEN cg.game_id IS NOT NULL AND (g.id IS NULL OR g.deleted_at IS NULL) THEN 1 END) \
             FROM collections c \
             LEFT JOIN collection_games cg ON cg.collection_id = c.id \
             LEFT JOIN games g ON g.id = cg.game_id \
             GROUP BY c.id \
             ORDER BY c.sort ASC, LOWER(c.name) ASC, c.name ASC, c.created_at ASC, c.id ASC",
        )?;
        let rows = stmt.query_map([], |r| {
            let count: i64 = r.get(6)?;
            Ok(Collection {
                id: r.get(0)?,
                name: r.get(1)?,
                color: r.get(2)?,
                show_on_phone: r.get::<_, i64>(3)? != 0,
                sort: r.get(4)?,
                created_at: from_ms(r.get(5)?),
                count: u32::try_from(count.max(0)).unwrap_or(u32::MAX),
            })
        })?;
        Ok(rows.collect::<std::result::Result<_, _>>()?)
    }

    /// Creates a new collection shown on the phone by default.
    pub fn create_collection(
        &mut self,
        name: &str,
        color: &str,
        now: DateTime<Utc>,
    ) -> Result<Collection> {
        let name = clean_name(name)?;
        let color = clean_color(color)?;
        let id = Uuid::new_v4().to_string();
        let created_at = now.timestamp_millis();
        self.conn.execute(
            "INSERT INTO collections (id, name, color, show_on_phone, sort, created_at) \
             VALUES (?1, ?2, ?3, 1, 0, ?4)",
            params![id, name, color, created_at],
        )?;
        Ok(Collection {
            id,
            name,
            color,
            show_on_phone: true,
            sort: 0,
            created_at: from_ms(created_at),
            count: 0,
        })
    }

    /// Updates a collection's name, colour, and/or phone visibility.
    pub fn update_collection(
        &mut self,
        id: &str,
        name: Option<&str>,
        color: Option<&str>,
        show_on_phone: Option<bool>,
    ) -> Result<Collection> {
        let id = id.trim();
        let name = name.map(clean_name).transpose()?;
        let color = color.map(clean_color).transpose()?;
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let Some(existing) = get_collection_in(&tx, id)? else {
            return Err(CatalogError::CollectionNotFound(id.to_string()));
        };
        let next_name = name.unwrap_or(existing.name);
        let next_color = color.unwrap_or(existing.color);
        let next_phone = show_on_phone.unwrap_or(existing.show_on_phone);
        tx.execute(
            "UPDATE collections SET name = ?2, color = ?3, show_on_phone = ?4 WHERE id = ?1",
            params![id, next_name, next_color, i64::from(next_phone)],
        )?;
        let updated = get_collection_in(&tx, id)?
            .ok_or_else(|| CatalogError::CollectionNotFound(id.to_string()))?;
        tx.commit()?;
        Ok(updated)
    }

    /// Deletes a collection and removes all of its game memberships.
    pub fn delete_collection(&mut self, id: &str) -> Result<()> {
        let id = id.trim();
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        tx.execute(
            "DELETE FROM collection_games WHERE collection_id = ?1",
            [id],
        )?;
        let deleted = tx.execute("DELETE FROM collections WHERE id = ?1", [id])?;
        if deleted == 0 {
            return Err(CatalogError::CollectionNotFound(id.to_string()));
        }
        tx.commit()?;
        Ok(())
    }

    /// Replaces the full list of games in `id`.
    pub fn set_collection_games(&mut self, id: &str, game_ids: &[GameId]) -> Result<()> {
        let id = id.trim();
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let exists: Option<i64> = tx
            .query_row("SELECT 1 FROM collections WHERE id = ?1", [id], |r| {
                r.get(0)
            })
            .optional()?;
        if exists.is_none() {
            return Err(CatalogError::CollectionNotFound(id.to_string()));
        }
        tx.execute(
            "DELETE FROM collection_games WHERE collection_id = ?1",
            [id],
        )?;
        let unique: BTreeSet<&str> = game_ids
            .iter()
            .map(|g| g.as_str().trim())
            .filter(|g| !g.is_empty())
            .collect();
        for game_id in unique {
            tx.execute(
                "INSERT OR IGNORE INTO collection_games (collection_id, game_id) VALUES (?1, ?2)",
                params![id, game_id],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    /// Replaces the full list of collections a game belongs to.
    pub fn set_game_collections(&mut self, game_id: &GameId, ids: &[String]) -> Result<()> {
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let game_exists: Option<i64> = tx
            .query_row(
                "SELECT 1 FROM games WHERE id = ?1 AND deleted_at IS NULL",
                [game_id.as_str()],
                |r| r.get(0),
            )
            .optional()?;
        if game_exists.is_none() {
            return Err(CatalogError::NotFound(game_id.clone()));
        }
        let unique: BTreeSet<&str> = ids
            .iter()
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .collect();
        for cid in &unique {
            let exists: Option<i64> = tx
                .query_row("SELECT 1 FROM collections WHERE id = ?1", [*cid], |r| {
                    r.get(0)
                })
                .optional()?;
            if exists.is_none() {
                return Err(CatalogError::CollectionNotFound((*cid).to_string()));
            }
        }
        tx.execute(
            "DELETE FROM collection_games WHERE game_id = ?1",
            [game_id.as_str()],
        )?;
        for cid in unique {
            tx.execute(
                "INSERT OR IGNORE INTO collection_games (collection_id, game_id) VALUES (?1, ?2)",
                params![cid, game_id.as_str()],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    /// Adds `game_id` to `collection_id`. Returns `true` if the membership did not already exist.
    pub fn add_game_to_collection(
        &mut self,
        collection_id: &str,
        game_id: &GameId,
    ) -> Result<bool> {
        let collection_id = collection_id.trim();
        let tx = self
            .conn
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let exists: Option<i64> = tx
            .query_row(
                "SELECT 1 FROM collections WHERE id = ?1",
                [collection_id],
                |r| r.get(0),
            )
            .optional()?;
        if exists.is_none() {
            return Err(CatalogError::CollectionNotFound(collection_id.to_string()));
        }
        let game_exists: Option<i64> = tx
            .query_row(
                "SELECT 1 FROM games WHERE id = ?1 AND deleted_at IS NULL",
                [game_id.as_str()],
                |r| r.get(0),
            )
            .optional()?;
        if game_exists.is_none() {
            return Err(CatalogError::NotFound(game_id.clone()));
        }
        let inserted = tx.execute(
            "INSERT OR IGNORE INTO collection_games (collection_id, game_id) VALUES (?1, ?2)",
            params![collection_id, game_id.as_str()],
        )?;
        tx.commit()?;
        Ok(inserted > 0)
    }

    /// Removes `game_id` from `collection_id`. Returns `true` if a membership was removed.
    pub fn remove_game_from_collection(
        &mut self,
        collection_id: &str,
        game_id: &GameId,
    ) -> Result<bool> {
        let collection_id = collection_id.trim();
        let exists: Option<i64> = self
            .conn
            .query_row(
                "SELECT 1 FROM collections WHERE id = ?1",
                [collection_id],
                |r| r.get(0),
            )
            .optional()?;
        if exists.is_none() {
            return Err(CatalogError::CollectionNotFound(collection_id.to_string()));
        }
        let removed = self.conn.execute(
            "DELETE FROM collection_games WHERE collection_id = ?1 AND game_id = ?2",
            params![collection_id, game_id.as_str()],
        )?;
        Ok(removed > 0)
    }

    /// Collection ids that `game_id` belongs to, in collection display order.
    pub fn memberships_of(&self, game_id: &GameId) -> Result<Vec<String>> {
        let mut stmt = self.conn.prepare(
            "SELECT cg.collection_id \
             FROM collection_games cg \
             JOIN collections c ON c.id = cg.collection_id \
             WHERE cg.game_id = ?1 \
             ORDER BY c.sort ASC, LOWER(c.name) ASC, c.name ASC, c.created_at ASC, c.id ASC",
        )?;
        let rows = stmt.query_map([game_id.as_str()], |r| r.get(0))?;
        Ok(rows.collect::<std::result::Result<_, _>>()?)
    }

    /// Map of `game_id -> Vec<collection_id>` for all current memberships, in collection order.
    pub fn all_memberships(&self) -> Result<HashMap<String, Vec<String>>> {
        let mut stmt = self.conn.prepare(
            "SELECT cg.game_id, cg.collection_id \
             FROM collection_games cg \
             JOIN collections c ON c.id = cg.collection_id \
             ORDER BY c.sort ASC, LOWER(c.name) ASC, c.name ASC, c.created_at ASC, c.id ASC",
        )?;
        let mut out: HashMap<String, Vec<String>> = HashMap::new();
        let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
        for row in rows {
            let (game_id, coll_id) = row?;
            out.entry(game_id).or_default().push(coll_id);
        }
        Ok(out)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{GameRecord, Kind, Source};
    use chrono::TimeZone;

    fn t(m: u32) -> DateTime<Utc> {
        Utc.with_ymd_and_hms(2026, 12, 18, 10, m, 0).unwrap()
    }

    fn game(s: &mut CatalogStore, title: &str) -> GameRecord {
        let g = GameRecord::draft(title, Kind::Game, Source::Manual, t(0));
        s.insert(&g, t(0)).unwrap()
    }

    #[test]
    fn collections_crud_and_memberships_work_with_accurate_counts() {
        let mut s = CatalogStore::open_in_memory().unwrap();
        assert!(s.list_collections().unwrap().is_empty());

        let backlog = s
            .create_collection("  Backlog ", " #7dd3fc ", t(1))
            .unwrap();
        let coop = s.create_collection("Co-op", "#4cd6a0", t(2)).unwrap();
        let alpha = s.create_collection("Action", "#fbbf24", t(3)).unwrap();
        assert_eq!(backlog.name, "Backlog");
        assert_eq!(backlog.color, "#7dd3fc");
        assert!(backlog.show_on_phone);
        assert_eq!(backlog.count, 0);

        // Sorted by sort (all 0), then name.
        let listed = s.list_collections().unwrap();
        let names: Vec<&str> = listed.iter().map(|c| c.name.as_str()).collect();
        assert_eq!(names, vec!["Action", "Backlog", "Co-op"]);

        // Validation on create/update.
        assert!(matches!(
            s.create_collection("   ", "#7dd3fc", t(4)),
            Err(CatalogError::Invalid(_))
        ));
        assert!(matches!(
            s.update_collection("missing", Some("X"), None, None),
            Err(CatalogError::CollectionNotFound(_))
        ));

        // Update partial fields.
        let updated = s
            .update_collection(&coop.id, Some("Local Co-op"), None, Some(false))
            .unwrap();
        assert_eq!(updated.name, "Local Co-op");
        assert_eq!(updated.color, "#4cd6a0");
        assert!(!updated.show_on_phone);

        let g1 = game(&mut s, "Elden Ring");
        let g2 = game(&mut s, "It Takes Two");

        // set_games replaces memberships and deduplicates.
        s.set_collection_games(&coop.id, &[g1.id.clone(), g2.id.clone(), g1.id.clone()])
            .unwrap();
        s.set_collection_games(&backlog.id, std::slice::from_ref(&g1.id))
            .unwrap();
        assert_eq!(
            s.memberships_of(&g1.id).unwrap(),
            vec![backlog.id.clone(), coop.id.clone()]
        );
        assert_eq!(s.memberships_of(&g2.id).unwrap(), vec![coop.id.clone()]);

        let counts: HashMap<String, u32> = s
            .list_collections()
            .unwrap()
            .into_iter()
            .map(|c| (c.id, c.count))
            .collect();
        assert_eq!(counts[&coop.id], 2);
        assert_eq!(counts[&backlog.id], 1);
        assert_eq!(counts[&alpha.id], 0);

        // set_game_collections replaces memberships for one game.
        s.set_game_collections(&g1.id, &[alpha.id.clone(), coop.id.clone()])
            .unwrap();
        assert_eq!(
            s.memberships_of(&g1.id).unwrap(),
            vec![alpha.id.clone(), coop.id.clone()]
        );

        // Soft-deleted games are excluded from counts.
        s.remove(&g2.id, t(5)).unwrap();
        let coop_after_remove = s
            .list_collections()
            .unwrap()
            .into_iter()
            .find(|c| c.id == coop.id)
            .unwrap();
        assert_eq!(coop_after_remove.count, 1);

        // Deleting a collection removes its memberships too.
        s.delete_collection(&coop.id).unwrap();
        assert_eq!(s.memberships_of(&g1.id).unwrap(), vec![alpha.id.clone()]);
        assert!(matches!(
            s.delete_collection(&coop.id),
            Err(CatalogError::CollectionNotFound(_))
        ));
    }
}
