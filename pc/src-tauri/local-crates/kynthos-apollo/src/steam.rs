//! A game's Steam app id, found once and kept. The update details (Steam patch
//! notes) and the art match (SteamGridDB looks a game up by Steam id) both use it.
//!
//! Where the id comes from, in order:
//! 1. a `store.steampowered.com/app/<id>` link in the game's download page;
//! 2. what was found and saved earlier (`steam-ids.json`);
//! 3. Steam's public store search, accepting only an exact title match after
//!    punctuation, case, edition names and versions are normalised away
//!    (`titles::base_title`). The library title and the post title are both tried.
//!
//! Every network call has a 10 s timeout and any failure means "not known".

use crate::titles::{base_title, normalise};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{LazyLock, Mutex};
use std::time::Duration;
use tracing::warn;

const TIMEOUT: Duration = Duration::from_secs(10);
const USER_AGENT: &str = "Kynthos/1 (private game launcher)";
/// A game Steam did not know is asked about again after this long.
const MISS_RETRY_SECS: i64 = 24 * 60 * 60;
/// Bumped when the title matching improves, so misses recorded by the old
/// matching are asked again, and the update details built on them (update_details.rs).
/// Version 4: bumped together with the update-details reading rules.
pub const MATCH_RULES: u32 = 4;
const STORE_SEARCH: &str = "https://store.steampowered.com/api/storesearch/";

static HTTP: LazyLock<reqwest::Client> = LazyLock::new(|| {
    reqwest::Client::builder()
        .timeout(TIMEOUT)
        .connect_timeout(TIMEOUT)
        .user_agent(USER_AGENT)
        .build()
        .expect("static HTTP client")
});

/// Serialises the read-modify-write of the cache file.
static FILE_LOCK: Mutex<()> = Mutex::new(());

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
struct Entry {
    app_id: Option<u64>,
    /// "post" (a link in the download page) or "search" (Steam's store search).
    source: String,
    /// Unix seconds of the lookup.
    at: i64,
    /// The matching rules that made this entry; a miss from older rules is not trusted.
    #[serde(default)]
    rules: u32,
}

fn cache_path() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id())
        .join("steam-ids.json")
}

fn load() -> HashMap<String, Entry> {
    std::fs::read(cache_path())
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or_default()
}

/// Writes a `.new` sibling, then swaps it in.
fn save(entries: &HashMap<String, Entry>) {
    let Ok(bytes) = serde_json::to_vec_pretty(entries) else {
        return;
    };
    let target = cache_path();
    if let Some(dir) = target.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    let tmp = target.with_extension("json.new");
    if std::fs::write(&tmp, bytes).is_ok() {
        let _ = std::fs::rename(&tmp, &target);
    }
}

fn remember(game_key: &str, entry: Entry) {
    let _guard = FILE_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let mut all = load();
    all.insert(game_key.to_string(), entry);
    save(&all);
}

fn cached(game_key: &str) -> Option<Entry> {
    let _guard = FILE_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    load().remove(game_key)
}

/// True while a saved entry can be used without asking again: a found id
/// always, a miss for a day and only when the current matching rules made it.
fn is_usable(entry: &Entry, now: i64) -> bool {
    entry.app_id.is_some() || (entry.rules >= MATCH_RULES && now - entry.at < MISS_RETRY_SECS)
}

/// The app id in the first `store.steampowered.com/app/<id>` link of a post.
pub fn app_id_from_post(html: &str) -> Option<u64> {
    const MARK: &str = "steampowered.com/app/";
    let start = html.find(MARK)? + MARK.len();
    let digits: String = html[start..]
        .chars()
        .take_while(char::is_ascii_digit)
        .collect();
    digits.parse().ok().filter(|id| *id > 0)
}

#[derive(Deserialize)]
struct StoreSearch {
    #[serde(default)]
    items: Vec<StoreItem>,
}

#[derive(Deserialize)]
struct StoreItem {
    id: u64,
    name: String,
    #[serde(default, rename = "type")]
    kind: Option<String>,
}

/// The app whose name is exactly one of `titles` (normalised, edition and version
/// noise dropped) in a store-search reply. A near match ("God of War Ragnarok"
/// for "God of War") is not accepted.
pub fn app_id_from_store_search(body: &str, titles: &[&str]) -> Option<u64> {
    let wanted: Vec<String> = titles
        .iter()
        .map(|t| normalise(&base_title(t)))
        .filter(|t| !t.is_empty())
        .collect();
    if wanted.is_empty() {
        return None;
    }
    let found: StoreSearch = serde_json::from_str(body).ok()?;
    found
        .items
        .into_iter()
        .filter(|i| i.kind.as_deref().is_none_or(|k| k == "app"))
        .find(|i| wanted.contains(&normalise(&i.name)))
        .map(|i| i.id)
}

/// The title as given, then the same with " - " read as a colon and as a space.
fn search_variants(term: &str) -> Vec<String> {
    let mut out = vec![term.to_string()];
    for replacement in [": ", " "] {
        let variant = term.replace(" - ", replacement);
        if !out.contains(&variant) {
            out.push(variant);
        }
    }
    out
}

async fn search_term(term: &str) -> Result<String, reqwest::Error> {
    HTTP.get(STORE_SEARCH)
        .query(&[("term", term), ("cc", "us"), ("l", "en")])
        .send()
        .await?
        .error_for_status()?
        .text()
        .await
}

/// Searches Steam once per distinct cleaned title until one matches exactly.
async fn store_search(titles: &[&str]) -> Option<u64> {
    let mut terms: Vec<String> = Vec::new();
    for term in titles
        .iter()
        .map(|t| base_title(t))
        .filter(|t| !t.is_empty())
    {
        // Steam's search is picky about punctuation ("Black Myth - Wukong" finds nothing,
        // "Black Myth: Wukong" does), so each title is also asked with a colon and plain.
        for variant in search_variants(&term) {
            if !terms.contains(&variant) {
                terms.push(variant);
            }
        }
    }
    for term in &terms {
        match search_term(term).await {
            Ok(body) => {
                if let Some(id) = app_id_from_store_search(&body, titles) {
                    return Some(id);
                }
            }
            Err(e) => warn!("Steam store search for {term:?}: {e}"),
        }
    }
    None
}

/// The Steam app id for a game, or `None` when it cannot be told. `titles` are
/// every name the game is known by (library title, download page title);
/// `post_html` is the game's download page when the caller has it.
pub async fn resolve(game_key: &str, titles: &[&str], post_html: Option<&str>) -> Option<u64> {
    let now = chrono::Utc::now().timestamp();
    if let Some(id) = post_html.and_then(app_id_from_post) {
        let entry = Entry {
            app_id: Some(id),
            source: "post".into(),
            at: now,
            rules: MATCH_RULES,
        };
        if cached(game_key).as_ref().map(|e| e.app_id) != Some(Some(id)) {
            remember(game_key, entry);
        }
        return Some(id);
    }
    if let Some(entry) = cached(game_key).filter(|e| is_usable(e, now)) {
        return entry.app_id;
    }
    let app_id = store_search(titles).await;
    remember(
        game_key,
        Entry {
            app_id,
            source: "search".into(),
            at: now,
            rules: MATCH_RULES,
        },
    );
    app_id
}

#[cfg(test)]
mod tests {
    use super::*;

    const POST: &str = r#"<p><a href="https://store.steampowered.com/app/2358720/Black_Myth_Wukong/">Steam</a>
        <a href="https://store.steampowered.com/app/9999/Other/">DLC</a></p>"#;

    const SEARCH: &str = r#"{"total":3,"items":[
        {"type":"app","name":"God of War Ragnarok","id":2322010},
        {"type":"app","name":"God of War","id":1593500},
        {"type":"sub","name":"God of War Bundle","id":77}]}"#;

    const WUKONG_SEARCH: &str = r#"{"total":2,"items":[
        {"type":"app","name":"Black Myth: Wukong Soundtrack","id":3000},
        {"type":"app","name":"Black Myth: Wukong","id":2358720}]}"#;

    const ELDEN_SEARCH: &str = r#"{"items":[
        {"type":"app","name":"ELDEN RING NIGHTREIGN","id":2622380},
        {"type":"app","name":"ELDEN RING","id":1245620}]}"#;

    const HADES_SEARCH: &str = r#"{"items":[
        {"type":"app","name":"Hades II","id":1145350},
        {"type":"app","name":"Hades","id":1145360}]}"#;

    const POST_TITLE: &str =
        "Black Myth: Wukong \u{2013} Digital Deluxe Edition, v1.0.21.23831 + 4 DLCs/Bonuses";

    fn find(body: &str, title: &str) -> Option<u64> {
        app_id_from_store_search(body, &[title])
    }

    /// Needs the network: `cargo test -p kynthos-apollo live_ -- --ignored --nocapture`.
    #[tokio::test]
    #[ignore = "calls Steam's store search"]
    async fn live_black_myth_resolves_from_the_titles_the_app_passes() {
        for term in [
            "Black Myth - Wukong",
            "Black Myth: Wukong",
            "Black Myth Wukong",
        ] {
            let body = search_term(term).await.expect("store search");
            let names: Vec<String> = serde_json::from_str::<StoreSearch>(&body)
                .map(|s| s.items.into_iter().map(|i| i.name).collect())
                .unwrap_or_default();
            println!("{term:?} -> {names:?}");
        }
        for t in ["Black Myth - Wukong", POST_TITLE] {
            println!("base_title({t:?}) = {:?}", base_title(t));
        }
        let id = store_search(&["Black Myth - Wukong", POST_TITLE]).await;
        assert_eq!(id, Some(2_358_720));
    }

    #[test]
    fn search_variants_try_a_colon_and_a_plain_form() {
        assert_eq!(
            search_variants("Black Myth - Wukong"),
            [
                "Black Myth - Wukong",
                "Black Myth: Wukong",
                "Black Myth Wukong"
            ]
        );
        assert_eq!(search_variants("Elden Ring"), ["Elden Ring"]);
    }

    #[test]
    fn the_first_steam_link_in_a_post_gives_the_id() {
        assert_eq!(app_id_from_post(POST), Some(2_358_720));
        assert_eq!(app_id_from_post("<p>no link</p>"), None);
        assert_eq!(app_id_from_post("steampowered.com/app/x"), None);
    }

    #[test]
    fn black_myth_is_found_from_either_title_or_a_damaged_dash() {
        assert_eq!(find(WUKONG_SEARCH, POST_TITLE), Some(2_358_720));
        assert_eq!(find(WUKONG_SEARCH, "Black Myth - Wukong"), Some(2_358_720));
        let damaged = POST_TITLE.replace('\u{2013}', "\u{fffd}");
        assert_eq!(find(WUKONG_SEARCH, &damaged), Some(2_358_720));
        assert_eq!(
            app_id_from_store_search(WUKONG_SEARCH, &["Wukong", POST_TITLE]),
            Some(2_358_720)
        );
    }

    #[test]
    fn elden_ring_editions_and_versions_find_the_base_game() {
        for title in [
            "Elden Ring - v1.12 + 3 DLCs",
            "Elden Ring Deluxe Edition v1.12.3",
            "Elden Ring \u{2013} Ultimate Edition",
            "ELDEN RING: Game of the Year Edition",
            "Elden Ring Build 1234",
        ] {
            assert_eq!(find(ELDEN_SEARCH, title), Some(1_245_620), "{title}");
        }
        assert_eq!(find(ELDEN_SEARCH, "Elden Ring Nightreign"), Some(2_622_380));
    }

    #[test]
    fn a_sequel_is_never_taken_for_the_first_game() {
        let ragnarok = r#"{"items":[{"type":"app","name":"God of War Ragnarok","id":2322010}]}"#;
        assert_eq!(find(ragnarok, "God of War"), None);
        assert_eq!(find(ragnarok, "God of War - v1.0.1 + DLC"), None);
        assert_eq!(find(SEARCH, "God of War - v1.0.1 + DLC"), Some(1_593_500));
        let hades_two = r#"{"items":[{"type":"app","name":"Hades II","id":1145350}]}"#;
        assert_eq!(find(hades_two, "Hades"), None);
        assert_eq!(find(HADES_SEARCH, "Hades"), Some(1_145_360));
        assert_eq!(find(HADES_SEARCH, "Hades II - v1.0"), Some(1_145_350));
    }

    #[test]
    fn store_search_takes_only_an_exact_title() {
        assert_eq!(find(SEARCH, "God of War"), Some(1_593_500));
        assert_eq!(find(SEARCH, "God of War Rag"), None);
        assert_eq!(find(SEARCH, "Hades"), None);
        assert_eq!(find("not json", "God of War"), None);
        assert_eq!(find(SEARCH, ""), None);
    }

    #[test]
    fn store_search_ignores_non_apps() {
        assert_eq!(find(SEARCH, "God of War Bundle"), None);
    }

    #[test]
    fn a_miss_is_asked_again_after_a_day_but_a_hit_is_kept() {
        let entry = |app_id, rules| Entry {
            app_id,
            source: "search".into(),
            at: 1_000,
            rules,
        };
        assert!(is_usable(&entry(Some(1), 0), 1_000 + 10 * MISS_RETRY_SECS));
        assert!(is_usable(
            &entry(None, MATCH_RULES),
            1_000 + MISS_RETRY_SECS - 1
        ));
        assert!(!is_usable(
            &entry(None, MATCH_RULES),
            1_000 + MISS_RETRY_SECS
        ));
    }

    #[test]
    fn a_miss_from_the_old_matching_does_not_stick() {
        let old: Entry =
            serde_json::from_str(r#"{"app_id":null,"source":"search","at":1000}"#).expect("entry");
        assert!(!is_usable(&old, 1_001));
    }
}
