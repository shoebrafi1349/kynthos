//! One place that makes game titles comparable. download page titles arrive with
//! typographic dashes (sometimes damaged into a replacement character), edition
//! names and repack noise ("v1.0.21 + 4 DLCs/Bonuses"); Steam and the library
//! write the same game differently ("Black Myth: Wukong", "Black Myth - Wukong").
//! Titles shown or compared go through these helpers.

/// Words that only qualify an edition ("Digital Deluxe Edition").
const EDITION_WORDS: [&str; 15] = [
    "digital",
    "deluxe",
    "ultimate",
    "complete",
    "definitive",
    "premium",
    "gold",
    "standard",
    "goty",
    "collectors",
    "special",
    "legendary",
    "founders",
    "enhanced",
    "anniversary",
];

const MOJIBAKE: [(&str, &str); 4] = [
    ("\u{e2}\u{20ac}\u{201c}", "-"),
    ("\u{e2}\u{20ac}\u{201d}", "-"),
    ("\u{e2}\u{20ac}\u{2122}", "'"),
    ("\u{e2}\u{20ac}\u{02dc}", "'"),
];

/// Plain ASCII punctuation: every dash kind becomes "-", curly quotes become
/// "'", and a replacement character left by a bad decode becomes "-" when it
/// stands alone between spaces and "'" inside a word. Whitespace is squashed.
pub fn tidy_title(title: &str) -> String {
    let mut s = title.to_string();
    for (bad, good) in MOJIBAKE {
        s = s.replace(bad, good);
    }
    let chars: Vec<char> = s.chars().collect();
    let mut out = String::with_capacity(s.len());
    for (i, c) in chars.iter().enumerate() {
        match c {
            '\u{2010}'..='\u{2015}' | '\u{2212}' => out.push('-'),
            '\u{2018}' | '\u{2019}' => out.push('\''),
            '\u{fffd}' => {
                let space = |j: Option<usize>| j.is_none_or(|j| chars[j].is_whitespace());
                let before = space(i.checked_sub(1));
                let after = space((i + 1 < chars.len()).then_some(i + 1));
                out.push(if before && after { '-' } else { '\'' });
            }
            c => out.push(*c),
        }
    }
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Lowercase words only: "Black Myth: Wukong" and "black myth - WUKONG" agree.
pub fn normalise(title: &str) -> String {
    tidy_title(title)
        .to_lowercase()
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .collect::<Vec<_>>()
        .join(" ")
}

/// The game's own name: edition names, versions, "+ N DLCs" and the like are
/// dropped. "Black Myth: Wukong - Digital Deluxe Edition, v1.0.21 + 4 DLCs"
/// gives "Black Myth: Wukong"; "Black Myth - Wukong" stays as it is.
pub fn base_title(title: &str) -> String {
    let tidy = tidy_title(title);
    let mut kept: Vec<String> = Vec::new();
    for seg in segments(&tidy) {
        if !kept.is_empty() && is_noise_segment(&seg) {
            break;
        }
        kept.push(seg);
    }
    let Some(last) = kept.pop() else {
        return String::new();
    };
    kept.push(strip_edition(&last));
    kept.join(" - ")
        .trim()
        .trim_end_matches([':', ',', '-'])
        .trim()
        .to_string()
}

/// Splits at " - ", " + ", after a comma, before "(", "v1.2", "Build 12" and "Version".
fn segments(tidy: &str) -> Vec<String> {
    let words: Vec<&str> = tidy.split(' ').collect();
    let mut out: Vec<Vec<&str>> = vec![Vec::new()];
    for (i, w) in words.iter().enumerate() {
        let lower = w.to_lowercase();
        let next_digit = words
            .get(i + 1)
            .is_some_and(|n| n.chars().next().is_some_and(|c| c.is_ascii_digit()));
        let starts_version = is_version_word(&lower)
            || lower == "version" && next_digit
            || lower == "build" && next_digit;
        if matches!(*w, "-" | "+") || w.starts_with('(') && !out.last().is_some_and(Vec::is_empty) {
            out.push(Vec::new());
            if matches!(*w, "-" | "+") {
                continue;
            }
        } else if starts_version && !out.last().is_some_and(Vec::is_empty) {
            out.push(Vec::new());
        }
        let seg = out.last_mut().expect("one segment exists");
        seg.push(w);
        if w.ends_with(',') {
            out.push(Vec::new());
        }
    }
    out.into_iter()
        .map(|s| {
            s.join(" ")
                .trim_matches(|c: char| c == ',' || c.is_whitespace())
                .to_string()
        })
        .filter(|s| !s.is_empty())
        .collect()
}

fn is_version_word(lower: &str) -> bool {
    lower
        .strip_prefix('v')
        .is_some_and(|r| r.chars().next().is_some_and(|c| c.is_ascii_digit()))
}

fn is_noise_segment(seg: &str) -> bool {
    let lower = seg.to_lowercase();
    let words: Vec<&str> = lower
        .split(|c: char| !c.is_alphanumeric() && c != '.')
        .filter(|w| !w.is_empty())
        .collect();
    let Some(first) = words.first() else {
        return true;
    };
    let counts_extras = first.chars().all(|c| c.is_ascii_digit())
        && words
            .get(1)
            .is_some_and(|w| w.starts_with("dlc") || w.starts_with("bonus"));
    is_version_word(first)
        || [
            "build", "version", "update", "patch", "hotfix", "dlc", "dlcs", "bonus",
        ]
        .contains(first)
        || counts_extras
        || words.last() == Some(&"edition")
        || words.iter().all(|w| EDITION_WORDS.contains(w))
}

/// "Elden Ring Deluxe Edition" gives "Elden Ring".
fn strip_edition(seg: &str) -> String {
    let mut words: Vec<&str> = seg.split(' ').collect();
    let is_edition = |w: &str| w.eq_ignore_ascii_case("edition");
    if words.len() < 2 || !words.last().is_some_and(|w| is_edition(w)) {
        return seg.to_string();
    }
    words.pop();
    let lower: Vec<String> = words.iter().map(|w| w.to_lowercase()).collect();
    if lower.ends_with(&["game", "of", "the", "year"].map(String::from)) {
        words.truncate(words.len() - 4);
    }
    while words.len() > 1
        && words.last().is_some_and(|w| {
            let l = w.to_lowercase().replace('\'', "");
            EDITION_WORDS.contains(&l.as_str())
        })
    {
        words.pop();
    }
    words.join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    const BLACK_MYTH_POST: &str =
        "Black Myth: Wukong \u{2013} Digital Deluxe Edition, v1.0.21.23831 + 4 DLCs/Bonuses";

    #[test]
    fn dashes_and_a_damaged_dash_become_ascii() {
        assert_eq!(tidy_title("A \u{2013} B \u{2014} C"), "A - B - C");
        assert_eq!(
            tidy_title("Black Myth: Wukong \u{fffd} Digital"),
            "Black Myth: Wukong - Digital"
        );
        assert_eq!(tidy_title("Baldur\u{fffd}s Gate"), "Baldur's Gate");
        assert_eq!(tidy_title("Baldur\u{2019}s  Gate"), "Baldur's Gate");
        assert_eq!(
            tidy_title("Wukong \u{e2}\u{20ac}\u{201c} Deluxe"),
            "Wukong - Deluxe"
        );
    }

    #[test]
    fn the_real_titles_reduce_to_one_name() {
        let post = base_title(BLACK_MYTH_POST);
        assert_eq!(post, "Black Myth: Wukong");
        assert_eq!(
            normalise(&post),
            normalise(&base_title("Black Myth - Wukong"))
        );
        let damaged = BLACK_MYTH_POST.replace('\u{2013}', "\u{fffd}");
        assert_eq!(base_title(&damaged), "Black Myth: Wukong");
    }

    #[test]
    fn editions_versions_and_extras_are_dropped() {
        for (raw, base) in [
            ("Elden Ring - v1.12 + 3 DLCs", "Elden Ring"),
            ("Elden Ring Deluxe Edition v1.12.3", "Elden Ring"),
            (
                "Elden Ring: Shadow of the Erdtree - Deluxe Edition, v1.12",
                "Elden Ring: Shadow of the Erdtree",
            ),
            ("Elden Ring \u{2013} Ultimate Edition", "Elden Ring"),
            (
                "The Witcher 3: Wild Hunt - Complete Edition",
                "The Witcher 3: Wild Hunt",
            ),
            ("Fallout 4: Game of the Year Edition", "Fallout 4"),
            (
                "Sekiro: Shadows Die Twice v1.06",
                "Sekiro: Shadows Die Twice",
            ),
            ("Game Build 1234 + 2 DLCs", "Game"),
            ("Witcher 3 (Complete Edition)", "Witcher 3"),
            ("Hades", "Hades"),
            ("Hades II - v1.0", "Hades II"),
            (
                "Marvel's Spider-Man Remastered",
                "Marvel's Spider-Man Remastered",
            ),
        ] {
            assert_eq!(base_title(raw), base, "{raw}");
        }
    }

    #[test]
    fn different_games_stay_different() {
        assert_ne!(
            normalise(&base_title("Hades")),
            normalise(&base_title("Hades II"))
        );
        assert_ne!(
            normalise(&base_title("God of War")),
            normalise(&base_title("God of War Ragnarok"))
        );
        assert_eq!(base_title(""), "");
    }
}
