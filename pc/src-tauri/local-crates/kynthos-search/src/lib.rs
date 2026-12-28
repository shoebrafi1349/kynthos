//! Typo tolerant title search for Kynthos.
//!
//! One index holds the user's own games and the repack repack catalog. A search matches
//! both at once and labels each hit with its source. The matching rules are a port of the
//! approved R3 prototype (`round-60-pc-prototype.html`): every query word must match a
//! title word by its start, by letters inside it, by letters in order, or within a small
//! typo distance, and a single short query can also match the initials of the title.
//!
//! Costs are kept in thousandths so ranking is exact integer math. Lower cost is better.
//! The public `score` is flipped so that a higher number means a better match.

use serde::Serialize;

/// Where a title comes from. `Mine` sorts before `Repack`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Source {
    Mine,
    Repack,
}

/// One searchable title.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Entry {
    pub id: String,
    pub title: String,
    pub source: Source,
}

/// One match, ready to show.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Hit {
    pub id: String,
    pub title: String,
    pub source: Source,
    /// Higher is a better match.
    pub score: u32,
    /// Byte ranges in `title` of the matched letters, on char boundaries, sorted and merged.
    pub ranges: Vec<(usize, usize)>,
}

/// The shown hits plus how many titles matched in all.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Results {
    pub hits: Vec<Hit>,
    pub total: usize,
}

// Costs in thousandths, as in the prototype (0, 1, 2.5, 2 + distance).
const COST_START: i64 = 0;
const COST_INSIDE: i64 = 1000;
const COST_SUBSEQ: i64 = 2500;
const COST_TYPO_BASE: i64 = 2000;
const COST_TYPO_STEP: i64 = 1000;
// The prototype adds title length / 200 as a tie breaker, which is 5 thousandths per char.
const COST_PER_TITLE_CHAR: i64 = 5;
const COST_INITIALS_BONUS: i64 = 1000;
const SCORE_CEILING: i64 = 200_000;
const MIN_INITIALS_LEN: usize = 2;
const MAX_SUBSEQ_EXTRA: usize = 3;
const SHORT_WORD_MAX: usize = 6;

/// One word of a title or query: normalised letters, and for titles the byte range of each
/// letter in the original text.
#[derive(Debug, Clone)]
struct Word {
    chars: Vec<char>,
    offs: Vec<(usize, usize)>,
}

#[derive(Debug, Clone)]
struct Prepared {
    entry: Entry,
    words: Vec<Word>,
    /// 1 when a leading "the" is left out of word matching, otherwise 0.
    skip: usize,
    char_len: usize,
}

/// A matching title with its cost and highlight ranges.
type Found<'a> = (i64, &'a Prepared, Vec<(usize, usize)>);

/// A search index built once from all titles.
#[derive(Debug, Clone, Default)]
pub struct Index {
    items: Vec<Prepared>,
}

fn is_apostrophe(c: char) -> bool {
    matches!(c, '\'' | '\u{2019}' | '\u{2018}' | '`')
}

/// Lower case one letter and fold common Latin accents to the plain letter.
fn fold(c: char) -> char {
    let l = c.to_lowercase().next().unwrap_or(c);
    match l {
        'à' | 'á' | 'â' | 'ã' | 'ä' | 'å' | 'ā' | 'ă' | 'ą' => 'a',
        'ç' | 'ć' | 'č' => 'c',
        'ď' => 'd',
        'è' | 'é' | 'ê' | 'ë' | 'ē' | 'ė' | 'ę' | 'ě' => 'e',
        'ì' | 'í' | 'î' | 'ï' | 'ī' | 'į' => 'i',
        'ł' => 'l',
        'ñ' | 'ń' | 'ň' => 'n',
        'ò' | 'ó' | 'ô' | 'õ' | 'ö' | 'ø' | 'ō' | 'ő' => 'o',
        'ř' => 'r',
        'ś' | 'š' => 's',
        'ť' => 't',
        'ù' | 'ú' | 'û' | 'ü' | 'ū' | 'ů' | 'ű' => 'u',
        'ý' | 'ÿ' => 'y',
        'ź' | 'ż' | 'ž' => 'z',
        other => other,
    }
}

/// Split text into words. Apostrophes are dropped without splitting a word; every other
/// non letter, non digit character separates words.
fn tokenize(s: &str) -> Vec<Word> {
    let mut words = Vec::new();
    let mut cur = Word {
        chars: Vec::new(),
        offs: Vec::new(),
    };
    for (i, c) in s.char_indices() {
        if is_apostrophe(c) {
            continue;
        }
        if c.is_alphanumeric() {
            cur.chars.push(fold(c));
            cur.offs.push((i, i + c.len_utf8()));
        } else if !cur.chars.is_empty() {
            words.push(std::mem::replace(
                &mut cur,
                Word {
                    chars: Vec::new(),
                    offs: Vec::new(),
                },
            ));
        }
    }
    if !cur.chars.is_empty() {
        words.push(cur);
    }
    words
}

/// How a query word matched a title word.
#[derive(Debug, Clone, Copy)]
enum Kind {
    Start,
    Inside(usize),
    Subseq,
    Typo,
}

fn find_sub(hay: &[char], needle: &[char]) -> Option<usize> {
    if needle.len() > hay.len() {
        return None;
    }
    hay.windows(needle.len()).position(|w| w == needle)
}

/// Letters typed in order, same first letter, at most three letters missing.
fn is_subseq(w: &[char], tw: &[char]) -> bool {
    if w[0] != tw[0] || tw.len() < w.len() || tw.len() - w.len() > MAX_SUBSEQ_EXTRA {
        return false;
    }
    let mut i = 0;
    for &c in tw {
        if i < w.len() && c == w[i] {
            i += 1;
        }
    }
    i == w.len()
}

/// Edit distance, reusing `row` as scratch space.
fn lev(a: &[char], b: &[char], row: &mut Vec<usize>) -> usize {
    row.clear();
    row.extend(0..=b.len());
    for i in 1..=a.len() {
        let mut diag = row[0];
        row[0] = i;
        for j in 1..=b.len() {
            let up = row[j];
            let cost = usize::from(a[i - 1] != b[j - 1]);
            row[j] = (up + 1).min(row[j - 1] + 1).min(diag + cost);
            diag = up;
        }
    }
    row[b.len()]
}

/// Best way `w` matches one title word, as (cost, kind). Ties keep the first found.
fn match_word(w: &[char], tw: &[char], row: &mut Vec<usize>) -> Option<(i64, Kind)> {
    if tw.starts_with(w) {
        return Some((COST_START, Kind::Start));
    }
    if let Some(p) = find_sub(tw, w) {
        return Some((COST_INSIDE, Kind::Inside(p)));
    }
    if is_subseq(w, tw) {
        return Some((COST_SUBSEQ, Kind::Subseq));
    }
    let allowed = if w.len() <= SHORT_WORD_MAX { 1 } else { 2 };
    // Cheap lower bounds first: distance is at least the length difference.
    let prefix = &tw[..w.len().min(tw.len())];
    let mut best = usize::MAX;
    if w.len().abs_diff(prefix.len()) <= allowed {
        best = lev(w, prefix, row);
    }
    if w.len().abs_diff(tw.len()) <= allowed {
        best = best.min(lev(w, tw, row));
    }
    (best <= allowed).then(|| (COST_TYPO_BASE + COST_TYPO_STEP * best as i64, Kind::Typo))
}

/// Indices of the title word letters that were matched.
fn matched_letters(w: &[char], tw: &[char], kind: Kind) -> Vec<usize> {
    match kind {
        Kind::Start => (0..w.len()).collect(),
        Kind::Inside(p) => (p..p + w.len()).collect(),
        Kind::Typo => (0..w.len().min(tw.len())).collect(),
        Kind::Subseq => {
            let mut out = Vec::with_capacity(w.len());
            let mut i = 0;
            for (j, &c) in tw.iter().enumerate() {
                if i < w.len() && c == w[i] {
                    out.push(j);
                    i += 1;
                }
            }
            out
        }
    }
}

/// Sort byte ranges and join the ones that touch.
fn merge_ranges(mut r: Vec<(usize, usize)>) -> Vec<(usize, usize)> {
    r.sort_unstable();
    let mut out: Vec<(usize, usize)> = Vec::with_capacity(r.len());
    for (s, e) in r {
        match out.last_mut() {
            Some(last) if s <= last.1 => last.1 = last.1.max(e),
            _ => out.push((s, e)),
        }
    }
    out
}

impl Prepared {
    fn new(entry: Entry) -> Self {
        let words = tokenize(&entry.title);
        let skip = usize::from(words.len() > 1 && words[0].chars.iter().copied().eq("the".chars()));
        let char_len = entry.title.chars().count();
        Prepared {
            entry,
            words,
            skip,
            char_len,
        }
    }

    /// Initials match: the query is the start of the title's initials. Returns the word
    /// count matched, counting from `from`.
    fn initials_from(&self, q: &[char], from: usize) -> Option<usize> {
        let words = &self.words[from..];
        if words.len() < q.len() {
            return None;
        }
        words
            .iter()
            .zip(q)
            .all(|(w, &c)| w.chars[0] == c)
            .then_some(from)
    }

    fn score(&self, qs: &[Word], row: &mut Vec<usize>) -> Option<(i64, Vec<(usize, usize)>)> {
        let len_cost = self.char_len as i64 * COST_PER_TITLE_CHAR;
        if qs.len() == 1 && qs[0].chars.len() >= MIN_INITIALS_LEN {
            let q = &qs[0].chars;
            let from = self.initials_from(q, self.skip).or_else(|| {
                if self.skip == 1 {
                    self.initials_from(q, 0)
                } else {
                    None
                }
            });
            if let Some(from) = from {
                let ranges = self.words[from..from + q.len()]
                    .iter()
                    .map(|w| w.offs[0])
                    .collect();
                return Some((len_cost - COST_INITIALS_BONUS, merge_ranges(ranges)));
            }
        }
        let words = &self.words[self.skip..];
        let mut total = len_cost;
        let mut ranges = Vec::new();
        for q in qs {
            let mut best: Option<(i64, Kind, &Word)> = None;
            for tw in words {
                if let Some((c, k)) = match_word(&q.chars, &tw.chars, row)
                    && best.as_ref().is_none_or(|b| c < b.0)
                {
                    best = Some((c, k, tw));
                }
            }
            let (c, k, tw) = best?;
            total += c;
            for i in matched_letters(&q.chars, &tw.chars, k) {
                ranges.push(tw.offs[i]);
            }
        }
        Some((total, merge_ranges(ranges)))
    }
}

impl Index {
    /// Build the index. Do this once, then search as often as needed.
    pub fn new(entries: Vec<Entry>) -> Self {
        Index {
            items: entries.into_iter().map(Prepared::new).collect(),
        }
    }

    /// Number of titles in the index.
    pub fn len(&self) -> usize {
        self.items.len()
    }

    pub fn is_empty(&self) -> bool {
        self.items.is_empty()
    }

    /// Find titles matching `query`, best first, at most `limit` of them. `total` counts
    /// every match, including the ones cut off by `limit`.
    pub fn search(&self, query: &str, limit: usize) -> Results {
        let qs = tokenize(query);
        if qs.is_empty() {
            return Results {
                hits: Vec::new(),
                total: 0,
            };
        }
        let mut row = Vec::new();
        let mut found: Vec<Found> = Vec::new();
        for p in &self.items {
            if let Some((cost, ranges)) = p.score(&qs, &mut row) {
                found.push((cost, p, ranges));
            }
        }
        let total = found.len();
        found.sort_unstable_by(|a, b| {
            a.0.cmp(&b.0)
                .then(a.1.entry.source.cmp(&b.1.entry.source))
                .then_with(|| a.1.entry.title.cmp(&b.1.entry.title))
                .then_with(|| a.1.entry.id.cmp(&b.1.entry.id))
        });
        let hits = found
            .into_iter()
            .take(limit)
            .map(|(cost, p, ranges)| Hit {
                id: p.entry.id.clone(),
                title: p.entry.title.clone(),
                source: p.entry.source,
                score: (SCORE_CEILING - cost).clamp(0, SCORE_CEILING) as u32,
                ranges,
            })
            .collect();
        Results { hits, total }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn e(id: &str, title: &str, source: Source) -> Entry {
        Entry {
            id: id.into(),
            title: title.into(),
            source,
        }
    }

    fn repacks(titles: &[&str]) -> Index {
        Index::new(
            titles
                .iter()
                .enumerate()
                .map(|(i, t)| e(&i.to_string(), t, Source::Repack))
                .collect(),
        )
    }

    fn top(idx: &Index, q: &str) -> Option<String> {
        idx.search(q, 1).hits.first().map(|h| h.title.clone())
    }

    fn sample() -> Index {
        repacks(&[
            "Elden Ring",
            "God of War",
            "The Witcher 3: Wild Hunt",
            "Red Dead Redemption 2",
            "Breath of the Wild",
            "Sekiro: Shadows Die Twice",
        ])
    }

    fn marked(h: &Hit) -> String {
        h.ranges
            .iter()
            .map(|&(s, e)| &h.title[s..e])
            .collect::<Vec<_>>()
            .join("|")
    }

    #[test]
    fn typo_query_finds_elden_ring() {
        assert_eq!(top(&sample(), "eldn rng").as_deref(), Some("Elden Ring"));
    }

    #[test]
    fn initials_find_elden_ring_in_any_case() {
        assert_eq!(top(&sample(), "er").as_deref(), Some("Elden Ring"));
        assert_eq!(top(&sample(), "ER").as_deref(), Some("Elden Ring"));
        assert_eq!(
            top(&sample(), "rdr").as_deref(),
            Some("Red Dead Redemption 2")
        );
        assert_eq!(
            top(&sample(), "botw").as_deref(),
            Some("Breath of the Wild")
        );
    }

    #[test]
    fn witcher_with_typo_and_number() {
        assert_eq!(
            top(&sample(), "witchr 3").as_deref(),
            Some("The Witcher 3: Wild Hunt")
        );
    }

    #[test]
    fn word_start_finds_god_of_war() {
        assert_eq!(top(&sample(), "god").as_deref(), Some("God of War"));
    }

    #[test]
    fn leading_the_is_ignored_for_matching() {
        let idx = repacks(&["The Witcher 3", "Witch Hunter"]);
        // Initials "w3" work because the leading "the" is left out.
        assert_eq!(top(&idx, "w3").as_deref(), Some("The Witcher 3"));
        // Initials with the "the" included still work too.
        assert_eq!(top(&idx, "tw3").as_deref(), Some("The Witcher 3"));
    }

    #[test]
    fn one_typo_per_word_is_allowed_but_two_are_not() {
        let idx = repacks(&["Cyberpunk 2077"]);
        // One wrong letter is fine.
        assert_eq!(idx.search("cybxrpunk", 5).total, 1);
        // Words longer than six letters get two edits, three is too many.
        assert_eq!(idx.search("cxbxrpunk", 5).total, 1);
        assert_eq!(idx.search("cxbxrpxnk", 5).total, 0);
        // Short words (six letters or fewer) get one edit only.
        assert_eq!(repacks(&["Portal"]).search("pxrxal", 5).total, 0);
    }

    #[test]
    fn letters_in_order_match() {
        let idx = repacks(&["Witcher", "Wolf"]);
        assert_eq!(top(&idx, "wtchr").as_deref(), Some("Witcher"));
        // A subsequence needs the same first letter.
        assert_eq!(repacks(&["Witcher"]).search("tchr", 5).total, 0);
    }

    #[test]
    fn subsequence_with_too_many_missing_letters_fails() {
        // "wr" in "warrior" would miss five letters.
        assert_eq!(repacks(&["Warrior"]).search("wr", 5).total, 1); // initials of one word
        assert_eq!(repacks(&["Warrior Kings"]).search("wrx", 5).total, 0);
    }

    #[test]
    fn word_start_beats_typo_and_subsequence() {
        let idx = repacks(&["Alien Isolation", "Aliun Rage", "Alixen Zone"]);
        let r = idx.search("alien", 10);
        assert_eq!(r.hits[0].title, "Alien Isolation");
        assert_eq!(r.hits[1].title, "Alixen Zone"); // subsequence
        assert_eq!(r.hits[2].title, "Aliun Rage"); // one typo
        assert!(r.hits[0].score > r.hits[1].score);
        assert!(r.hits[1].score >= r.hits[2].score);
    }

    #[test]
    fn initials_rank_first() {
        let idx = repacks(&["Eldritch Rogue", "Elden Ring"]);
        // "er" starts both "Eldritch" (no: needs letters) so initials of both win by length.
        let r = idx.search("er", 5);
        assert_eq!(r.hits.len(), 2);
        let other = repacks(&["Erosion", "Elden Ring"]);
        assert_eq!(top(&other, "er").as_deref(), Some("Elden Ring"));
    }

    #[test]
    fn mine_ranks_above_repack_at_equal_score() {
        let idx = Index::new(vec![
            e("r", "Hades", Source::Repack),
            e("m", "Hades", Source::Mine),
        ]);
        let r = idx.search("hades", 5);
        assert_eq!(r.hits[0].source, Source::Mine);
        assert_eq!(r.hits[1].source, Source::Repack);
        assert_eq!(r.hits[0].score, r.hits[1].score);
    }

    #[test]
    fn ranges_cover_the_matched_letters() {
        let idx = repacks(&["Elden Ring"]);
        let h = &idx.search("eldn rng", 1).hits[0];
        assert_eq!(marked(h), "Eld|n|R|ng");
        let p = &idx.search("ring", 1).hits[0];
        assert_eq!(marked(p), "Ring");
        let i = &idx.search("er", 1).hits[0];
        assert_eq!(marked(i), "E|R");
    }

    #[test]
    fn ranges_are_valid_for_non_ascii_titles() {
        let idx = repacks(&[
            "Pokémon Café",
            "Ōkami HD",
            "Ni no Kuni: Wrath of the White Witch™",
        ]);
        for q in ["pokemon", "cafe", "okami", "pkmn", "ni wrath", "wht"] {
            for h in idx.search(q, 10).hits {
                for &(s, e) in &h.ranges {
                    assert!(h.title.is_char_boundary(s) && h.title.is_char_boundary(e));
                    assert!(s < e);
                }
            }
        }
        let h = &idx.search("pokemon", 1).hits[0];
        assert_eq!(marked(h), "Pokémon");
        let c = &idx.search("cafe", 1).hits[0];
        assert_eq!(marked(c), "Café");
    }

    #[test]
    fn apostrophes_do_not_split_words() {
        let idx = repacks(&["Assassin’s Creed", "Baldur's Gate"]);
        assert_eq!(top(&idx, "assassins").as_deref(), Some("Assassin’s Creed"));
        assert_eq!(top(&idx, "baldurs gate").as_deref(), Some("Baldur's Gate"));
        assert_eq!(top(&idx, "sekiro:").as_deref(), None);
    }

    #[test]
    fn limit_and_total() {
        let titles: Vec<String> = (0..20).map(|i| format!("Resident Evil {i}")).collect();
        let refs: Vec<&str> = titles.iter().map(String::as_str).collect();
        let r = repacks(&refs).search("resident", 5);
        assert_eq!(r.hits.len(), 5);
        assert_eq!(r.total, 20);
        let none = repacks(&refs).search("resident", 0);
        assert!(none.hits.is_empty());
        assert_eq!(none.total, 20);
    }

    #[test]
    fn empty_and_blank_queries_give_nothing() {
        let idx = sample();
        for q in ["", "   ", "\t\n", ":-'", "!!"] {
            let r = idx.search(q, 10);
            assert!(r.hits.is_empty());
            assert_eq!(r.total, 0);
        }
    }

    #[test]
    fn order_is_deterministic() {
        let idx = Index::new(vec![
            e("2", "Beta Game", Source::Repack),
            e("1", "Alpha Game", Source::Repack),
            e("3", "Gamma Game", Source::Mine),
        ]);
        let a = idx.search("game", 10);
        let b = idx.search("game", 10);
        assert_eq!(a, b);
    }

    #[test]
    fn six_thousand_titles_search_completes() {
        let words = [
            "Dark",
            "Soul",
            "Crimson",
            "Legend",
            "Ancient",
            "Quest",
            "Shadow",
            "Empire",
            "Storm",
            "Forgotten",
            "Realm",
            "Iron",
            "Vanguard",
            "Neon",
            "Echo",
        ];
        let entries: Vec<Entry> = (0..6000)
            .map(|i| {
                let t = format!(
                    "{} {} {} {}",
                    words[i % 15],
                    words[(i / 15) % 15],
                    words[(i / 225) % 15],
                    i
                );
                e(
                    &i.to_string(),
                    &t,
                    if i % 50 == 0 {
                        Source::Mine
                    } else {
                        Source::Repack
                    },
                )
            })
            .collect();
        let idx = Index::new(entries);
        assert_eq!(idx.len(), 6000);
        for q in ["dk sl", "crimsn lgnd", "ds", "shadow 12", "frgotn realm"] {
            let r = idx.search(q, 20);
            assert!(r.hits.len() <= 20);
            assert!(r.total >= r.hits.len());
        }
        assert!(idx.search("dark", 1).total > 0);
    }
}
