//! "What changed" for the update details: the game's Steam news, from Valve's
//! public Web API (no key). repack does not write changelogs, so the patch
//! notes the developer posted on Steam are the source.

use chrono::{FixedOffset, TimeZone};
use serde::{Deserialize, Serialize};
use specta::Type;
use std::time::Duration;
use tracing::warn;

const NEWS_API: &str = "https://api.steampowered.com/ISteamNews/GetNewsForApp/v2/";
const TIMEOUT: Duration = Duration::from_secs(10);
const USER_AGENT: &str = "Kynthos/1 (private game launcher)";
/// IST, UTC+5:30: dates are shown as they are on this PC.
const IST_SECS: i32 = 5 * 3600 + 1800;
const MAX_BULLETS: usize = 5;
const MAX_BULLET_CHARS: usize = 160;
const MIN_BULLET_CHARS: usize = 8;
const PATCH_WORDS: [&str; 6] = ["patch", "update", "hotfix", "changelog", "version", "build"];
/// Only the developer's own announcements: the all-feeds default is mostly press
/// articles about the game, which hold no patch notes.
const NEWS_FEED: &str = "steam_community_announcements";
/// Old patch notes sit far down a busy game's announcements.
const NEWS_COUNT: &str = "40";
/// How a changelog sentence starts, for notes that arrive as one long line.
const CHANGE_VERBS: [&str; 11] = [
    "fixed",
    "added",
    "adds",
    "improved",
    "optimized",
    "optimised",
    "adjusted",
    "resolved",
    "updated",
    "changed",
    "removed",
];

/// The patch notes picked from Steam news.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Type)]
pub struct SteamNotes {
    pub title: String,
    pub url: String,
    /// YYYY-MM-DD in IST.
    pub date: Option<String>,
    pub bullets: Vec<String>,
}

#[derive(Deserialize)]
struct Reply {
    appnews: AppNews,
}

#[derive(Deserialize)]
struct AppNews {
    #[serde(default)]
    newsitems: Vec<Item>,
}

#[derive(Deserialize)]
struct Item {
    #[serde(default)]
    title: String,
    #[serde(default)]
    url: String,
    #[serde(default)]
    contents: String,
    #[serde(default)]
    date: i64,
}

/// A version as written in a post: dotted ("1.0.21.23831") or "build 1234".
#[derive(Debug, Clone, PartialEq)]
enum Version {
    Dotted(Vec<u64>),
    Build(u64),
}

impl Version {
    /// True when `self` is the same as or newer than `other` (same kind only).
    fn at_least(&self, other: &Self) -> bool {
        match (self, other) {
            (Self::Dotted(a), Self::Dotted(b)) => {
                let n = a.len().max(b.len());
                let pad = |v: &[u64]| {
                    (0..n)
                        .map(|i| v.get(i).copied().unwrap_or(0))
                        .collect::<Vec<_>>()
                };
                pad(a) >= pad(b)
            }
            (Self::Build(a), Self::Build(b)) => a >= b,
            _ => false,
        }
    }
}

/// The version in a token like "v1.0.21.23831" or "Build 1234".
fn parse_version(token: &str) -> Option<Version> {
    versions_in(token).into_iter().next()
}

/// Every version mentioned in `text`.
fn versions_in(text: &str) -> Vec<Version> {
    let words: Vec<&str> = text
        .split(|c: char| !(c.is_alphanumeric() || c == '.'))
        .filter(|w| !w.is_empty())
        .collect();
    let mut out = Vec::new();
    for (i, w) in words.iter().enumerate() {
        if w.eq_ignore_ascii_case("build")
            && let Some(n) = words.get(i + 1).and_then(|n| n.parse().ok())
        {
            out.push(Version::Build(n));
            continue;
        }
        let is_size = words.get(i + 1).is_some_and(|u| {
            ["kb", "mb", "gb", "tb"].contains(&u.trim_matches('.').to_lowercase().as_str())
        });
        if is_size {
            continue;
        }
        let w = w.trim_matches('.');
        let w = w.strip_prefix(['v', 'V']).unwrap_or(w);
        let parts: Vec<u64> = w.split('.').filter_map(|p| p.parse().ok()).collect();
        if parts.len() >= 2 && parts.len() == w.split('.').count() && parts.len() <= 6 {
            out.push(Version::Dotted(parts));
        }
    }
    out
}

/// A patch item names itself in its title ("... 1.0.21.23831 Patch Notes"). A
/// title that does not (a sale, a tips post) still counts when its text opens as
/// patch notes; a stray "update" in a sale announcement does not.
fn is_patch_item(i: &Item) -> bool {
    let title = i.title.to_lowercase();
    if PATCH_WORDS.iter().any(|w| title.contains(w)) {
        return true;
    }
    let head: String = i
        .contents
        .chars()
        .take(400)
        .collect::<String>()
        .to_lowercase();
    head.trim_start().starts_with("version")
        || ["patch notes", "changelog", "hotfix"]
            .iter()
            .any(|w| head.contains(w))
}

fn mentions_at_least(i: &Item, wanted: &Version) -> bool {
    let all = format!("{}\n{}", i.title, i.contents);
    versions_in(&all).iter().any(|v| v.at_least(wanted))
}

/// Short, plain lines from a Steam news body (BBCode and HTML stripped).
fn bullets(contents: &str) -> Vec<String> {
    let text = contents
        .replace("[*]", "\n")
        .replace("<br>", "\n")
        .replace("<br/>", "\n");
    let mut plain = String::new();
    let mut depth_close = None;
    for c in text.chars() {
        match (depth_close, c) {
            (None, '[') => depth_close = Some(']'),
            (None, '<') => depth_close = Some('>'),
            (Some(close), c) if c == close => depth_close = None,
            (Some(_), _) => {}
            (None, c) => plain.push(c),
        }
    }
    plain
        .lines()
        .map(|l| {
            l.trim()
                .trim_start_matches(['-', '*', '\u{2022}', '\u{b7}'])
                .trim()
        })
        .flat_map(changelog_sentences)
        .filter(|l| {
            l.chars().count() >= MIN_BULLET_CHARS
                && !l.starts_with("http")
                && !l.contains("{STEAM")
                && !l.ends_with(':')
                && !(l.chars().count() < 30 && !versions_in(l).is_empty())
        })
        .map(|l| {
            if l.chars().count() > MAX_BULLET_CHARS {
                let cut: String = l.chars().take(MAX_BULLET_CHARS).collect();
                format!("{}...", cut.trim_end())
            } else {
                l.to_string()
            }
        })
        .collect()
}

/// A line too long for one bullet is notes flattened into a paragraph: keep its
/// "Fixed ..." style sentences. A line that is short, or has none, stays whole.
fn changelog_sentences(line: &str) -> Vec<&str> {
    if line.chars().count() <= MAX_BULLET_CHARS {
        return vec![line];
    }
    let sentences: Vec<&str> = line
        .split_inclusive(". ")
        .map(str::trim)
        .filter(|s| !s.ends_with("..."))
        .filter_map(from_change_verb)
        .collect();
    if sentences.is_empty() {
        vec![line]
    } else {
        sentences
    }
}

/// The sentence from its change verb on, so a heading glued to it ("Bug Fixes Fixed ...")
/// is left out. `None` when none of its first words is a change verb.
fn from_change_verb(sentence: &str) -> Option<&str> {
    let mut start = 0;
    for word in sentence.split(' ').take(4) {
        if CHANGE_VERBS.contains(&word.to_lowercase().as_str()) {
            return Some(&sentence[start..]);
        }
        start += word.len() + 1;
    }
    None
}

fn ist_date(ts: i64) -> Option<String> {
    let ist = FixedOffset::east_opt(IST_SECS)?;
    let d = ist.timestamp_opt(ts, 0).single()?;
    Some(d.format("%Y-%m-%d").to_string())
}

/// The newest patch notes at or after `latest_version` (a token such as
/// "v1.0.21.23831"). With no version token to compare, the newest patch-like
/// post. `None` when nothing in the news fits.
pub fn pick_notes(body: &str, latest_version: Option<&str>) -> Option<SteamNotes> {
    let mut items = serde_json::from_str::<Reply>(body).ok()?.appnews.newsitems;
    items.sort_by_key(|i| std::cmp::Reverse(i.date));
    let wanted = latest_version.and_then(parse_version);
    let fits =
        |i: &Item| is_patch_item(i) && wanted.as_ref().is_none_or(|v| mentions_at_least(i, v));
    let chosen: Vec<&Item> = items.iter().filter(|i| fits(i)).collect();
    let newest = chosen.first()?;
    let mut lines: Vec<String> = Vec::new();
    for item in &chosen {
        for line in bullets(&item.contents) {
            if lines.len() < MAX_BULLETS && !lines.contains(&line) {
                lines.push(line);
            }
        }
        if lines.len() >= MAX_BULLETS || wanted.is_none() {
            break;
        }
    }
    Some(SteamNotes {
        title: newest.title.trim().to_string(),
        url: newest.url.clone(),
        date: ist_date(newest.date),
        bullets: lines,
    })
}

/// The Steam news of an app, or `None` on any network or reply error.
pub async fn fetch(client: &reqwest::Client, app_id: u32) -> Option<String> {
    let result = async {
        client
            .get(NEWS_API)
            .query(&[
                ("appid", app_id.to_string()),
                ("count", NEWS_COUNT.into()),
                ("maxlength", "1500".into()),
                ("feeds", NEWS_FEED.into()),
            ])
            .timeout(TIMEOUT)
            .header(reqwest::header::USER_AGENT, USER_AGENT)
            .send()
            .await?
            .error_for_status()?
            .text()
            .await
    }
    .await;
    result
        .inspect_err(|e| warn!("Steam news for app {app_id}: {e}"))
        .ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    const NEWS: &str = r#"{"appnews":{"appid":2358720,"count":3,"newsitems":[
      {"gid":"1","title":"Summer sale","url":"https://store.steampowered.com/news/app/2358720/view/1",
       "contents":"Everything is 20% off.","date":1768500000},
      {"gid":"2","title":"Patch Notes v1.0.21.23831","url":"https://store.steampowered.com/news/app/2358720/view/2",
       "contents":"[h3]Fixes[/h3][list][*]Super Resolution settings could lower performance; fixed.[*]Crash in the Hut of Immortality fixed.[*]Controller Type setting now saves.[/list]\nhttps://example.com/more\nBug fixes:","date":1768400000},
      {"gid":"3","title":"Patch Notes v1.0.20.22023","url":"https://store.steampowered.com/news/app/2358720/view/3",
       "contents":"[list][*]An older fix that should not be listed here.[/list]","date":1760000000}]}}"#;

    #[test]
    fn the_newest_patch_notes_at_the_repack_version_are_picked() {
        let notes = pick_notes(NEWS, Some("v1.0.21.23831")).expect("notes");
        assert_eq!(notes.title, "Patch Notes v1.0.21.23831");
        assert!(notes.url.ends_with("/view/2"));
        assert_eq!(notes.date.as_deref(), Some("2026-01-14"));
        assert_eq!(
            notes.bullets,
            vec![
                "Super Resolution settings could lower performance; fixed.",
                "Crash in the Hut of Immortality fixed.",
                "Controller Type setting now saves.",
            ]
        );
    }

    #[test]
    fn notes_older_than_the_repack_are_not_shown() {
        assert!(pick_notes(NEWS, Some("v1.0.22.1")).is_none());
    }

    #[test]
    fn without_a_repack_version_the_newest_patch_post_is_used() {
        let notes = pick_notes(NEWS, None).expect("notes");
        assert_eq!(notes.title, "Patch Notes v1.0.21.23831");
        assert_eq!(notes.bullets.len(), 3);
    }

    /// Shaped like Valve's reply for Black Myth: Wukong's announcements feed (titles and
    /// openings as the live API returned them, bodies trimmed): the notes arrive as one line.
    const LIVE: &str = r#"{"appnews":{"appid":2358720,"count":4,"newsitems":[
      {"gid":"1840310314337994","title":"Black Myth: Wukong \ufffd 30% Off Coming Soon",
       "url":"https://steamstore-a.akamaihd.net/news/externalpost/steam_community_announcements/1840310314337994",
       "feedlabel":"Community Announcements","feedname":"steam_community_announcements",
       "contents":"Dear Destined Ones,With August 20, our annual traditional holiday, just around the corner. All digital editions of the game will soon be available at 30% off. For the latest news and updates, follow us.","date":1785895204},
      {"gid":"1821922921809932","title":"Black Myth: Wukong 1.0.21.23831 Patch Notes",
       "url":"https://steamstore-a.akamaihd.net/news/externalpost/steam_community_announcements/1821922921809932",
       "feedlabel":"Community Announcements","feedname":"steam_community_announcements",
       "contents":"Version: 1.0.21.23831 Update Time: January 14, 2026 16:00 (UTC+8) What to Know Before Patch Installation The patch size is approximately 2.0 GB. However, due to the platform's update mechanism, your computer will need to reserve a certain amount of free disk space. This update may require shader recompilation. Bug Fixes Fixed an issue where performance was below expectations due to a malfunctioning Super Resolution setting. Fixed an issue where Super Resolution could not be set correctly after applying Recommended Graphics Settings. Fixed incorrect water behaviour in the Heart of Birthstone area. Fixed incorrect snow interaction behaviour ...","date":1768377461},
      {"gid":"1813674388930575","title":"Black Myth: Wukong 1.0.20.22023 Patch Notes",
       "url":"https://steamstore-a.akamaihd.net/news/externalpost/steam_community_announcements/1813674388930575",
       "feedlabel":"Community Announcements","feedname":"steam_community_announcements",
       "contents":"Version: 1.0.20.22023 Update Time: October 16, 2025 The patch size is approximately 5.7 GB. Fixed an older issue.","date":1760601538},
      {"gid":"1734141601","title":"Black Myth: Wukong Patch 1.0.13.16669: Challenge, Journeyer's Chart, etc",
       "url":"https://x/1","contents":"Version 1.0.13.16669","date":1734141601}]}}"#;

    #[test]
    fn the_real_announcement_titles_are_recognised_as_patch_notes() {
        let notes = pick_notes(LIVE, Some("v1.0.21.23831")).expect("notes");
        assert_eq!(notes.title, "Black Myth: Wukong 1.0.21.23831 Patch Notes");
        assert!(notes.url.ends_with("/1821922921809932"));
        assert_eq!(notes.date.as_deref(), Some("2026-01-14"));
        assert!(notes.bullets.len() >= 3, "{:?}", notes.bullets);
        assert!(
            notes.bullets[0].starts_with("Fixed an issue where performance"),
            "{:?}",
            notes.bullets
        );
        assert!(notes.bullets.iter().all(|b| !b.ends_with("...")));
        // Without a repack version the newest patch post still beats the newer sale post.
        let any = pick_notes(LIVE, None).expect("notes");
        assert_eq!(any.title, "Black Myth: Wukong 1.0.21.23831 Patch Notes");
        // The "Patch 1.0.13" title style is a patch post too.
        assert!(pick_notes(LIVE, Some("v1.0.13.16669")).is_some());
        assert!(pick_notes(LIVE, Some("v1.0.22.1")).is_none());
    }

    #[test]
    fn bad_replies_give_nothing() {
        assert!(pick_notes("not json", Some("v1")).is_none());
        assert!(pick_notes(r#"{"appnews":{"newsitems":[]}}"#, None).is_none());
    }

    #[test]
    fn versions_compare_by_number_not_text() {
        let v = |s| parse_version(s).expect("version");
        assert!(v("v1.0.21.23831").at_least(&v("1.0.21.23831")));
        assert!(v("v1.0.100").at_least(&v("v1.0.21")));
        assert!(!v("v1.0.20.22023").at_least(&v("v1.0.21.23831")));
        assert!(v("1.2").at_least(&v("1.2.0")));
        assert!(v("Build 1300").at_least(&v("Build 1234")));
        assert!(!v("Build 1200").at_least(&v("Build 1234")));
        assert!(!v("Build 1300").at_least(&v("v1.2")));
        assert!(parse_version("Wukong").is_none());
    }

    #[test]
    fn bullets_drop_markup_links_headings_and_bare_versions() {
        let lines = bullets(
            "[b]Version 1.2[/b]\n[list][*]Fixed a crash on load[/list]\nhttp://x.y\nChanges:\n<p>Added a new map</p>",
        );
        assert_eq!(lines, vec!["Fixed a crash on load", "Added a new map"]);
        let long = "a".repeat(300);
        assert!(bullets(&long)[0].ends_with("..."));
    }
}
