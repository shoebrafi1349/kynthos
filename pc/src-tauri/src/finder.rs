//! Commands for searching games and finding or adding games from the PC.

use std::path::Path;
use std::sync::Arc;

use kynthos_apollo::ApolloService;
use serde::{Deserialize, Serialize};
use specta::{Type, specta};
use tauri::{AppHandle, State};

/// One search hit for the search view.
#[derive(Debug, Clone, Serialize, Deserialize, Type)]
pub struct SearchHitDto {
    pub id: String,
    pub title: String,
    /// "mine" or "repack"
    pub source: String,
    pub score: u32,
    /// UTF-8 byte offsets in title.
    pub ranges: Vec<(u32, u32)>,
    /// Repack page link, repacks only.
    pub href: Option<String>,
    /// The game page key (same as the library list), mine only.
    pub game_key: Option<String>,
}

/// The search hits plus the total count.
#[derive(Debug, Clone, Serialize, Deserialize, Type)]
pub struct SearchResultsDto {
    pub hits: Vec<SearchHitDto>,
    pub total: u32,
}

/// A game found on this PC, ready for the user to review.
#[derive(Debug, Clone, Serialize, Deserialize, Type)]
pub struct FoundGameDraft {
    pub title: String,
    pub store: String,
    pub note: Option<String>,
    pub program: Option<String>,
    pub folder: Option<String>,
    /// The GameRecord as JSON, opaque to the screen, sent back unchanged to confirm.
    pub record_json: String,
}

impl From<kynthos_import::Found> for FoundGameDraft {
    fn from(found: kynthos_import::Found) -> Self {
        let title = found.record.title.clone();
        let program = found.record.install.program.clone();
        let folder = found.record.install.folder.clone();
        let record_json = serde_json::to_string(&found.record).unwrap_or_default();
        Self {
            title,
            store: found.store.to_string(),
            note: found.note,
            program,
            folder,
            record_json,
        }
    }
}

/// Converts a search Hit into a SearchHitDto.
pub fn hit_to_dto(hit: kynthos_search::Hit) -> SearchHitDto {
    let (source, href, game_key) = match hit.source {
        kynthos_search::Source::Mine => ("mine".to_string(), None, Some(hit.id.clone())),
        kynthos_search::Source::Repack => ("repack".to_string(), Some(hit.id.clone()), None),
    };
    let ranges = hit
        .ranges
        .into_iter()
        .map(|(s, e)| (s as u32, e as u32))
        .collect();
    SearchHitDto {
        id: hit.id,
        title: hit.title,
        source,
        score: hit.score,
        ranges,
        href,
        game_key,
    }
}

/// Builds search entries from the user's own games.
pub fn build_entries(mine: Vec<(String, String)>) -> Vec<kynthos_search::Entry> {
    let mut entries = Vec::with_capacity(mine.len());
    for (id, title) in mine {
        entries.push(kynthos_search::Entry {
            id,
            title,
            source: kynthos_search::Source::Mine,
        });
    }
    entries
}

/// Searches the user's own games.
#[tauri::command]
#[specta]
pub async fn search_games(
    _app: AppHandle,
    svc: State<'_, Arc<ApolloService>>,
    query: String,
    limit: u32,
) -> Result<SearchResultsDto, String> {
    if query.trim().is_empty() {
        return Ok(SearchResultsDto {
            hits: Vec::new(),
            total: 0,
        });
    }

    let mine_titles = svc.search_titles().await.map_err(|e| e.to_string())?;

    let entries = build_entries(mine_titles);
    let index = kynthos_search::Index::new(entries);
    let results = index.search(&query, limit as usize);
    let hits = results.hits.into_iter().map(hit_to_dto).collect();

    Ok(SearchResultsDto {
        hits,
        total: results.total as u32,
    })
}

/// Looks for installed games on this PC across known stores (Steam, Epic, GOG, HoYoPlay).
#[tauri::command]
#[specta]
pub async fn find_my_games() -> Result<Vec<FoundGameDraft>, String> {
    tokio::task::spawn_blocking(|| {
        let roots = kynthos_import::Roots::default_for_this_pc();
        kynthos_import::find_all(&roots)
            .into_iter()
            .map(FoundGameDraft::from)
            .collect()
    })
    .await
    .map_err(|e| e.to_string())
}

/// Builds a game draft from a chosen folder or program executable path.
#[tauri::command]
#[specta]
pub async fn draft_from_path(path: String) -> Result<FoundGameDraft, String> {
    let p = Path::new(&path);
    kynthos_import::from_path(p)
        .map(FoundGameDraft::from)
        .ok_or_else(|| "That folder or program was not found.".to_string())
}

/// Confirms and adds a batch of found game drafts into the catalog.
#[tauri::command]
#[specta]
pub async fn add_found_games(
    svc: State<'_, Arc<ApolloService>>,
    drafts: Vec<FoundGameDraft>,
) -> Result<u32, String> {
    let mut records = Vec::with_capacity(drafts.len());
    for draft in drafts {
        let record: kynthos_catalog::GameRecord = serde_json::from_str(&draft.record_json)
            .map_err(|e| format!("Could not parse record for {}: {e}", draft.title))?;
        records.push(record);
    }
    let added = svc
        .add_found_games(records)
        .await
        .map_err(|e| e.to_string())?;
    Ok(added as u32)
}

/// Finds a game from a path and immediately adds it into the library.
#[tauri::command]
#[specta]
pub async fn add_game_from_path(
    svc: State<'_, Arc<ApolloService>>,
    path: String,
) -> Result<FoundGameDraft, String> {
    let p = Path::new(&path);
    let found = kynthos_import::from_path(p)
        .ok_or_else(|| "That folder or program was not found.".to_string())?;
    let draft = FoundGameDraft::from(found.clone());
    let added = svc
        .add_found_games(vec![found.record])
        .await
        .map_err(|e| e.to_string())?;
    if added == 0 {
        return Err("That game is already in your library.".to_string());
    }
    Ok(draft)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hit_to_dto_converts_mine_hit() {
        let hit = kynthos_search::Hit {
            id: "game-1".into(),
            title: "Elden Ring".into(),
            source: kynthos_search::Source::Mine,
            score: 195000,
            ranges: vec![(0, 5), (6, 10)],
        };
        let dto = hit_to_dto(hit);
        assert_eq!(dto.id, "game-1");
        assert_eq!(dto.title, "Elden Ring");
        assert_eq!(dto.source, "mine");
        assert_eq!(dto.score, 195000);
        assert_eq!(dto.ranges, vec![(0, 5), (6, 10)]);
        assert_eq!(dto.game_key, Some("game-1".into()));
        assert_eq!(dto.href, None);
    }

    #[test]
    fn hit_to_dto_converts_repack_hit() {
        let hit = kynthos_search::Hit {
            id: "https://repacks.example/elden-ring/".into(),
            title: "Elden Ring".into(),
            source: kynthos_search::Source::Repack,
            score: 190000,
            ranges: vec![(0, 5)],
        };
        let dto = hit_to_dto(hit);
        assert_eq!(dto.id, "https://repacks.example/elden-ring/");
        assert_eq!(dto.title, "Elden Ring");
        assert_eq!(dto.source, "repack");
        assert_eq!(dto.score, 190000);
        assert_eq!(dto.ranges, vec![(0, 5)]);
        assert_eq!(dto.game_key, None);
        assert_eq!(dto.href, Some("https://repacks.example/elden-ring/".into()));
    }

    #[test]
    fn build_entries_lists_only_the_users_own_games() {
        let mine = vec![("g1".into(), "Hades".into())];
        let entries = build_entries(mine);
        assert_eq!(entries.len(), 1);
        assert_eq!(entries[0].source, kynthos_search::Source::Mine);
        assert_eq!(entries[0].id, "g1");

        let index = kynthos_search::Index::new(entries);
        let res = index.search("hades", 10);
        assert_eq!(res.hits.len(), 1);
        assert_eq!(res.total, 1);
    }
}
