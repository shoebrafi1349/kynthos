//! `problem_report`: gathers a plain-words problem report on this PC, cleans private names,
//! addresses, tokens, and codes, and returns the finished text together with the replaced spans
//! so the page can mark them. Kynthos never sends the report anywhere.

use chrono::{DateTime, Duration, Utc};
use kynthos_apollo::{ApolloService, credentials, host};
use kynthos_catalog::ListFilter;
use kynthos_remote::Shared;
use kynthos_remote::auth::DeviceRole;
use regex::{Regex, RegexBuilder};
use serde::{Deserialize, Serialize};
use specta::{Type, specta};
use std::collections::HashSet;
use std::fmt::Write as _;
use std::net::Ipv6Addr;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration as StdDuration;
use tauri::{AppHandle, State};

/// Maximum number of lines kept from the last hour of logs.
const MAX_LOG_LINES: usize = 200;
/// Maximum time allowed for short local helper probes (host version, sc, netsh, reg).
const PROBE_TIMEOUT: StdDuration = StdDuration::from_secs(4);
/// Maximum time allowed for the setup_health check inside a report.
const HEALTH_TIMEOUT: StdDuration = StdDuration::from_secs(10);

/// The report on screen, so that saving writes the same words and not a newer log.
static LAST_SHOWN: Mutex<Option<String>> = Mutex::new(None);

/// Which optional sections to include in the report.
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq, Type)]
#[serde(rename_all = "camelCase")]
pub struct ReportParts {
    pub versions: bool,
    pub hardware: bool,
    pub recent_log: bool,
    pub health_check: bool,
}

/// One replaced span in `ProblemReport.text`, using UTF-16 code-unit offsets for JS `.slice()`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Type)]
#[serde(rename_all = "camelCase")]
pub struct ReportSpan {
    pub start: u32,
    pub end: u32,
    pub kind: String,
}

/// Finished cleaned report and the spans that were replaced.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Type)]
#[serde(rename_all = "camelCase")]
pub struct ProblemReport {
    pub text: String,
    pub spans: Vec<ReportSpan>,
    pub log_withheld: bool,
}

/// Byte-offset span inside the `String` returned by [`clean`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Span {
    pub start: usize,
    pub end: usize,
    pub kind: &'static str,
}

/// Known private values gathered from the PC that [`clean`] removes case-insensitively.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Known {
    pub account_name: Option<String>,
    pub pc_name: Option<String>,
    pub device_names: Vec<String>,
    pub game_folders: Vec<String>,
    pub wifi_names: Vec<String>,
    pub secrets: Vec<String>,
}

#[derive(Debug, Clone)]
struct Candidate {
    start: usize,
    end: usize,
    rank: u8,
    replacement: &'static str,
    kind: &'static str,
}

struct Patterns {
    user_path_slash: Regex,
    user_path_bare: Regex,
    user_path_encoded: Regex,
    url_query: Regex,
    ts_login: Regex,
    email: Regex,
    ts_net: Regex,
    mac: Regex,
    ipv4: Regex,
    ipv6: Regex,
    bearer: Regex,
    header_token: Regex,
    session_cookie: Regex,
    keyed: Regex,
    code_after: Regex,
    code_before: Regex,
    jwt: Regex,
    hex20: Regex,
    base64: Regex,
}

fn patterns() -> &'static Patterns {
    static PATTERNS: OnceLock<Patterns> = OnceLock::new();
    PATTERNS.get_or_init(|| Patterns {
        user_path_slash: Regex::new(
            r#"(?i)[A-Z]:(?:\\\\|\\|/)Users(?:\\\\|\\|/)[^\\/\r\n"']+?(?:\\\\|\\|/)"#,
        )
        .expect("user_path_slash regex"),
        user_path_bare: Regex::new(
            r#"(?i)[A-Z]:(?:\\\\|\\|/)Users(?:\\\\|\\|/)[^\\/\s"',;}\]]+"#,
        )
        .expect("user_path_bare regex"),
        user_path_encoded: Regex::new(
            r#"(?i)[A-Z](?::|%3A)(?:%5C|%2F)Users(?:%5C|%2F)[^%/\\\s"',;}\]]+(?:%20[^%/\\\s"',;}\]]+)*"#,
        )
        .expect("user_path_encoded regex"),
        url_query: Regex::new(
            r#"(?i)(?:[a-z][a-z0-9+.-]*://[^\s?#"'<>)\]}]+|/[A-Za-z0-9_.-][^\s?#"'<>)\]}]*)(\?[^\s"'<>)\]}]+)"#,
        )
        .expect("url_query regex"),
        ts_login: Regex::new(r#"(?i)(?:https?://)?login\.tailscale\.com/[^\s"'<>)\]]*"#)
            .expect("ts_login regex"),
        email: Regex::new(
            r"(?i)\b[A-Za-z0-9._%+-]+(?:@|%40)[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}\b",
        )
        .expect("email regex"),
        ts_net: Regex::new(
            r"(?i)\b[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)*\.ts\.net\b",
        )
        .expect("ts_net regex"),
        mac: Regex::new(r"(?i)\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\b").expect("mac regex"),
        ipv4: Regex::new(r"\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b").expect("ipv4 regex"),
        ipv6: Regex::new(
            r"(?i)\[[0-9a-f:]*:[0-9a-f:]*:[0-9a-f:.]*(?:%[0-9a-z._-]+)?\]|(?i)(?:[0-9a-f]{0,4}:){2,7}[0-9a-f:.]*(?:%[0-9a-z._-]+)?",
        )
        .expect("ipv6 regex"),
        bearer: Regex::new(r#"(?i)\b(?:bearer|basic)\s+([^\s"',;}\]]+)"#).expect("bearer regex"),
        header_token: Regex::new(
            r"(?i)\b(?:authorization|proxy-authorization|x-api-key|x-auth-token|x-token|x-secret|x-session-token|cookie|set-cookie)\s*:\s*([^\r\n]+)",
        )
        .expect("header_token regex"),
        session_cookie: Regex::new(r#"__Host-apollo_session=([^\s"',;}\]]+)"#)
            .expect("session_cookie regex"),
        keyed: Regex::new(
            r#"(?i)\b(?:password|passwd|pwd|passphrase|secret|token|authorization|cookie|session_id|api[_-]?key|auth_token|access_token|refresh_token|fingerprint|thumbprint)(?:["']?\s*[:=]\s*["']?)([^\s"',;}\]]+)"#,
        )
        .expect("keyed regex"),
        code_after: Regex::new(r"(?i)\b(?:code|pin|otp)\b(?:\s+is|\s*[:=]\s*|\s+)(\d{6})\b")
            .expect("code_after regex"),
        code_before: Regex::new(r"(?i)\b(\d{6})\s+(?:code|pin|otp)\b").expect("code_before regex"),
        jwt: Regex::new(r"\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}(?:\.[A-Za-z0-9_-]+)?\b")
            .expect("jwt regex"),
        hex20: Regex::new(r"\b[0-9a-fA-F]{20,}\b").expect("hex20 regex"),
        base64: Regex::new(r"[A-Za-z0-9+/]{20,}={0,2}").expect("base64 regex"),
    })
}

fn prev_char(text: &str, start: usize) -> Option<char> {
    text[..start].chars().next_back()
}

fn next_char(text: &str, end: usize) -> Option<char> {
    text[end..].chars().next()
}

fn is_word_char(c: char) -> bool {
    c.is_alphanumeric() || c == '_'
}

fn ends_with_encoded_sep(prefix: &str) -> bool {
    let bytes = prefix.as_bytes();
    if bytes.len() < 3 {
        return false;
    }
    // Bytes, not a text slice: the text may end in a letter that takes more than one byte.
    let tail = &bytes[bytes.len() - 3..];
    tail.eq_ignore_ascii_case(b"%20")
        || tail.eq_ignore_ascii_case(b"%5c")
        || tail.eq_ignore_ascii_case(b"%2f")
}

fn is_whole_word(text: &str, start: usize, end: usize, variant: &str) -> bool {
    let starts_word = variant.chars().next().is_some_and(is_word_char);
    let ends_word = variant.chars().next_back().is_some_and(is_word_char);
    let left_ok = !starts_word
        || prev_char(text, start).is_none_or(|c| !is_word_char(c))
        || ends_with_encoded_sep(&text[..start]);
    let right_ok = !ends_word || next_char(text, end).is_none_or(|c| !is_word_char(c));
    left_ok && right_ok
}

fn url_encode_rfc3986(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for b in text.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            let _ = write!(out, "%{b:02X}");
        }
    }
    out
}

fn json_escape_inner(text: &str) -> Option<String> {
    let serialized = serde_json::to_string(text).ok()?;
    let inner = serialized.strip_prefix('"')?.strip_suffix('"')?;
    (inner != text).then(|| inner.to_string())
}

fn normalize_single_backslash(path: &str) -> String {
    let mut out = String::with_capacity(path.len());
    let mut prev_slash = false;
    for ch in path.chars() {
        if ch == '\\' || ch == '/' {
            if !prev_slash {
                out.push('\\');
                prev_slash = true;
            }
        } else {
            out.push(ch);
            prev_slash = false;
        }
    }
    out
}

#[derive(Clone)]
struct KnownVariant {
    pattern: String,
    replacement: &'static str,
    kind: &'static str,
    whole_word: bool,
}

fn push_variant(
    out: &mut Vec<KnownVariant>,
    seen: &mut HashSet<String>,
    pattern: String,
    replacement: &'static str,
    kind: &'static str,
    whole_word: bool,
) {
    if pattern.is_empty() {
        return;
    }
    let key = format!("{kind}\u{0}{whole_word}\u{0}{}", pattern.to_lowercase());
    if seen.insert(key) {
        out.push(KnownVariant {
            pattern,
            replacement,
            kind,
            whole_word,
        });
    }
}

fn add_known_variants(
    out: &mut Vec<KnownVariant>,
    seen: &mut HashSet<String>,
    raw: &str,
    replacement: &'static str,
    kind: &'static str,
    is_path: bool,
) {
    let trimmed = if is_path {
        raw.trim().trim_end_matches(['\\', '/'])
    } else {
        raw.trim()
    };
    if trimmed.is_empty() {
        return;
    }
    if is_path && is_drive_root(trimmed) {
        return;
    }

    let whole_word = trimmed.chars().count() < 3;
    let mut bases = vec![trimmed.to_string()];

    if trimmed.contains('\\') || trimmed.contains('/') {
        let single_bs = normalize_single_backslash(trimmed);
        let double_bs = single_bs.replace('\\', "\\\\");
        let forward = single_bs.replace('\\', "/");
        bases.push(single_bs);
        bases.push(double_bs);
        bases.push(forward);
    }

    for base in bases {
        if base.contains(' ') {
            push_variant(
                out,
                seen,
                base.replace(' ', "%20"),
                replacement,
                kind,
                whole_word,
            );
            if !whole_word {
                push_variant(
                    out,
                    seen,
                    base.replace(' ', "+"),
                    replacement,
                    kind,
                    whole_word,
                );
            }
        }
        let encoded = url_encode_rfc3986(&base);
        if encoded != base {
            push_variant(out, seen, encoded, replacement, kind, whole_word);
        }
        if let Some(escaped) = json_escape_inner(&base) {
            push_variant(out, seen, escaped, replacement, kind, whole_word);
        }
        push_variant(out, seen, base, replacement, kind, whole_word);
    }
}

fn is_drive_root(path: &str) -> bool {
    let bytes = path.as_bytes();
    bytes.len() == 2 && bytes[0].is_ascii_alphabetic() && bytes[1] == b':'
}

fn build_known_variants(known: &Known) -> Vec<KnownVariant> {
    let mut out = Vec::new();
    let mut seen = HashSet::new();

    for folder in &known.game_folders {
        add_known_variants(
            &mut out,
            &mut seen,
            folder,
            "[game folder]",
            "gameFolder",
            true,
        );
    }
    if let Some(account) = &known.account_name {
        add_known_variants(
            &mut out,
            &mut seen,
            account,
            "[your name]",
            "account",
            false,
        );
    }
    if let Some(pc) = &known.pc_name {
        add_known_variants(&mut out, &mut seen, pc, "[your PC]", "pcName", false);
    }
    for dev in &known.device_names {
        add_known_variants(&mut out, &mut seen, dev, "[your device]", "device", false);
    }
    for wifi in &known.wifi_names {
        add_known_variants(&mut out, &mut seen, wifi, "[home Wi-Fi]", "wifi", false);
    }
    for secret in &known.secrets {
        add_known_variants(&mut out, &mut seen, secret, "[hidden]", "secret", false);
    }

    // Longest known names first so e.g. "Gaming Phone" beats "Gaming".
    out.sort_by(|a, b| {
        b.pattern
            .chars()
            .count()
            .cmp(&a.pattern.chars().count())
            .then_with(|| a.pattern.cmp(&b.pattern))
    });
    out
}

fn valid_ipv6_candidate(raw: &str) -> bool {
    let inner = raw
        .strip_prefix('[')
        .and_then(|s| s.strip_suffix(']'))
        .unwrap_or(raw);
    let addr_part = inner.split('%').next().unwrap_or(inner);
    if addr_part == "::" && !raw.starts_with('[') {
        return false;
    }
    if addr_part.parse::<Ipv6Addr>().is_err() {
        return false;
    }
    // Avoid matching 2-segment Rust hex paths such as `dead::beef` when no digits appear.
    if addr_part.contains("::") && !addr_part.starts_with("::") && !addr_part.ends_with("::") {
        let non_empty_groups = addr_part.split(':').filter(|g| !g.is_empty()).count();
        if non_empty_groups <= 2 && !addr_part.bytes().any(|b| b.is_ascii_digit()) {
            return false;
        }
    }
    true
}

fn collect_ipv6_candidates(text: &str, re: &Regex, out: &mut Vec<Candidate>) {
    for m in re.find_iter(text) {
        let raw = m.as_str();
        let start = m.start();
        let mut end = m.end();

        if !raw.starts_with('[') {
            while end > start {
                let slice = &text[start..end];
                if slice.ends_with('.') || (slice.ends_with(':') && !slice.ends_with("::")) {
                    end -= 1;
                } else {
                    break;
                }
            }
            let prev_ok = prev_char(text, start).is_none_or(|c| !is_word_char(c) && c != ':');
            let next_ok = next_char(text, end).is_none_or(|c| !is_word_char(c) && c != ':');
            if !prev_ok || !next_ok {
                continue;
            }
        }

        let candidate = &text[start..end];
        if valid_ipv6_candidate(candidate) {
            out.push(Candidate {
                start,
                end,
                rank: 4,
                replacement: "[address]",
                kind: "address",
            });
        }
    }
}

fn is_valid_code_boundary(text: &str, start: usize, end: usize) -> bool {
    if prev_char(text, start) == Some('.') {
        return false;
    }
    if next_char(text, end) == Some('.') {
        let after_dot = next_char(text, end + 1);
        if after_dot.is_some_and(|c| c.is_ascii_digit()) {
            return false;
        }
    }
    true
}

fn is_ignored_keyed_value(val: &str) -> bool {
    matches!(
        val.to_ascii_lowercase().as_str(),
        "null" | "true" | "false" | "none" | "missing" | "unset" | "empty" | "bearer" | "basic"
    )
}

fn is_base64_token(s: &str) -> bool {
    s.contains('+')
        || s.contains('=')
        || (!s.contains('/') && s.bytes().any(|b| b.is_ascii_digit()))
}

fn is_base64_boundary(c: char) -> bool {
    c.is_ascii_alphanumeric() || matches!(c, '+' | '/' | '=' | '_' | '-')
}

/// Cleans private names, paths, addresses, tokens, codes, and query strings from `text`.
/// Returns the cleaned text and the byte-offset spans of every replacement inside it.
pub fn clean(text: &str, known: &Known) -> (String, Vec<Span>) {
    if text.is_empty() {
        return (String::new(), Vec::new());
    }

    let p = patterns();
    let mut candidates: Vec<Candidate> = Vec::new();

    for m in p.user_path_slash.find_iter(text) {
        let s = m.as_str();
        let trim_len = if s.ends_with("\\\\") { 2 } else { 1 };
        let end = m.end() - trim_len;
        if end > m.start() {
            candidates.push(Candidate {
                start: m.start(),
                end,
                rank: 1,
                replacement: "[user folder]",
                kind: "userFolder",
            });
        }
    }
    for m in p.user_path_bare.find_iter(text) {
        candidates.push(Candidate {
            start: m.start(),
            end: m.end(),
            rank: 1,
            replacement: "[user folder]",
            kind: "userFolder",
        });
    }
    for m in p.user_path_encoded.find_iter(text) {
        candidates.push(Candidate {
            start: m.start(),
            end: m.end(),
            rank: 1,
            replacement: "[user folder]",
            kind: "userFolder",
        });
    }

    for cap in p.url_query.captures_iter(text) {
        if let Some(q) = cap.get(1) {
            let start = q.start() + 1;
            let mut end = q.end();
            if next_char(text, end).is_none_or(char::is_whitespace) {
                while end > start
                    && matches!(text[..end].chars().next_back(), Some('.' | ',' | ';'))
                {
                    end -= 1;
                }
            }
            if end > start {
                candidates.push(Candidate {
                    start,
                    end,
                    rank: 2,
                    replacement: "[query]",
                    kind: "query",
                });
            }
        }
    }

    for m in p.ts_login.find_iter(text) {
        candidates.push(Candidate {
            start: m.start(),
            end: m.end(),
            rank: 2,
            replacement: "[sign-in link]",
            kind: "signInLink",
        });
    }
    for m in p.email.find_iter(text) {
        candidates.push(Candidate {
            start: m.start(),
            end: m.end(),
            rank: 3,
            replacement: "[email]",
            kind: "email",
        });
    }
    for m in p.ts_net.find_iter(text) {
        candidates.push(Candidate {
            start: m.start(),
            end: m.end(),
            rank: 3,
            replacement: "[tailnet]",
            kind: "tailnet",
        });
    }
    for m in p.mac.find_iter(text) {
        let prev_ok = prev_char(text, m.start())
            .is_none_or(|c| !c.is_ascii_hexdigit() && c != ':' && c != '-');
        let next_ok =
            next_char(text, m.end()).is_none_or(|c| !c.is_ascii_hexdigit() && c != ':' && c != '-');
        if prev_ok && next_ok {
            candidates.push(Candidate {
                start: m.start(),
                end: m.end(),
                rank: 4,
                replacement: "[MAC]",
                kind: "mac",
            });
        }
    }
    for cap in p.ipv4.captures_iter(text) {
        let (Some(m), Some(a), Some(b), Some(c), Some(d)) =
            (cap.get(0), cap.get(1), cap.get(2), cap.get(3), cap.get(4))
        else {
            continue;
        };
        if prev_char(text, m.start()) == Some('.') || next_char(text, m.end()) == Some('.') {
            continue;
        }
        let valid = [a.as_str(), b.as_str(), c.as_str(), d.as_str()]
            .into_iter()
            .all(|part| part.parse::<u8>().is_ok());
        if valid {
            candidates.push(Candidate {
                start: m.start(),
                end: m.end(),
                rank: 4,
                replacement: "[address]",
                kind: "address",
            });
        }
    }
    collect_ipv6_candidates(text, &p.ipv6, &mut candidates);

    for cap in p.bearer.captures_iter(text) {
        if let Some(tok) = cap.get(1) {
            candidates.push(Candidate {
                start: tok.start(),
                end: tok.end(),
                rank: 5,
                replacement: "[token]",
                kind: "token",
            });
        }
    }
    for cap in p.header_token.captures_iter(text) {
        if let Some(val) = cap.get(1) {
            let trimmed = val.as_str().trim();
            let lower = trimmed.to_ascii_lowercase();
            if lower.starts_with("bearer ") || lower.starts_with("basic ") {
                continue;
            }
            if !trimmed.is_empty() && !is_ignored_keyed_value(trimmed) {
                let offset = val.as_str().len() - val.as_str().trim_start().len();
                let start = val.start() + offset;
                let end = start + trimmed.len();
                candidates.push(Candidate {
                    start,
                    end,
                    rank: 5,
                    replacement: "[token]",
                    kind: "token",
                });
            }
        }
    }
    for cap in p.session_cookie.captures_iter(text) {
        if let Some(val) = cap.get(1) {
            candidates.push(Candidate {
                start: val.start(),
                end: val.end(),
                rank: 5,
                replacement: "[token]",
                kind: "token",
            });
        }
    }
    for cap in p.keyed.captures_iter(text) {
        if let Some(val) = cap.get(1)
            && !is_ignored_keyed_value(val.as_str())
        {
            candidates.push(Candidate {
                start: val.start(),
                end: val.end(),
                rank: 6,
                replacement: "[token]",
                kind: "token",
            });
        }
    }

    for re in [&p.code_after, &p.code_before] {
        for cap in re.captures_iter(text) {
            if let Some(digits) = cap.get(1)
                && is_valid_code_boundary(text, digits.start(), digits.end())
            {
                candidates.push(Candidate {
                    start: digits.start(),
                    end: digits.end(),
                    rank: 6,
                    replacement: "[code]",
                    kind: "code",
                });
            }
        }
    }

    for m in p.jwt.find_iter(text) {
        candidates.push(Candidate {
            start: m.start(),
            end: m.end(),
            rank: 7,
            replacement: "[token]",
            kind: "token",
        });
    }
    for m in p.hex20.find_iter(text) {
        candidates.push(Candidate {
            start: m.start(),
            end: m.end(),
            rank: 7,
            replacement: "[token]",
            kind: "token",
        });
    }
    for m in p.base64.find_iter(text) {
        let prev_ok = prev_char(text, m.start()).is_none_or(|c| !is_base64_boundary(c));
        let next_ok = next_char(text, m.end()).is_none_or(|c| !is_base64_boundary(c));
        if prev_ok && next_ok && is_base64_token(m.as_str()) {
            candidates.push(Candidate {
                start: m.start(),
                end: m.end(),
                rank: 8,
                replacement: "[token]",
                kind: "token",
            });
        }
    }

    for kv in build_known_variants(known) {
        let Ok(re) = RegexBuilder::new(&regex::escape(&kv.pattern))
            .case_insensitive(true)
            .build()
        else {
            continue;
        };
        for m in re.find_iter(text) {
            if kv.whole_word && !is_whole_word(text, m.start(), m.end(), &kv.pattern) {
                continue;
            }
            candidates.push(Candidate {
                start: m.start(),
                end: m.end(),
                rank: 0,
                replacement: kv.replacement,
                kind: kv.kind,
            });
        }
    }

    // Longest match wins, then earliest start, then priority rank.
    candidates.sort_by(|a, b| {
        (b.end - b.start)
            .cmp(&(a.end - a.start))
            .then_with(|| a.start.cmp(&b.start))
            .then_with(|| a.rank.cmp(&b.rank))
    });

    let mut chosen: Vec<Candidate> = Vec::new();
    for cand in candidates {
        let overlaps = chosen
            .iter()
            .any(|c| cand.start < c.end && cand.end > c.start);
        if !overlaps {
            chosen.push(cand);
        }
    }
    chosen.sort_by_key(|c| c.start);

    let mut out = String::with_capacity(text.len());
    let mut spans = Vec::with_capacity(chosen.len());
    let mut cursor = 0usize;
    for c in chosen {
        out.push_str(&text[cursor..c.start]);
        let start = out.len();
        out.push_str(c.replacement);
        let end = out.len();
        spans.push(Span {
            start,
            end,
            kind: c.kind,
        });
        cursor = c.end;
    }
    out.push_str(&text[cursor..]);
    (out, spans)
}

fn utf16_spans(text: &str, spans: &[Span]) -> Vec<ReportSpan> {
    let mut out = Vec::with_capacity(spans.len());
    let mut byte_cursor = 0usize;
    let mut utf16_cursor = 0usize;
    for s in spans {
        if s.start >= byte_cursor && s.end >= s.start && s.end <= text.len() {
            utf16_cursor += text[byte_cursor..s.start].encode_utf16().count();
            let start = utf16_cursor as u32;
            let len16 = text[s.start..s.end].encode_utf16().count();
            utf16_cursor += len16;
            byte_cursor = s.end;
            out.push(ReportSpan {
                start,
                end: start + len16 as u32,
                kind: s.kind.to_string(),
            });
        }
    }
    out
}

// ------------------------------------------------------------------ gathering facts

#[cfg(windows)]
fn quiet(program: impl AsRef<std::ffi::OsStr>) -> std::process::Command {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let mut cmd = std::process::Command::new(program);
    cmd.creation_flags(CREATE_NO_WINDOW);
    cmd
}

#[cfg(not(windows))]
fn quiet(program: impl AsRef<std::ffi::OsStr>) -> std::process::Command {
    std::process::Command::new(program)
}

fn system_exe(name: &str) -> PathBuf {
    let root = std::env::var_os("SystemRoot")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from(r"C:\Windows"));
    root.join("System32").join(name)
}

async fn run_probe<F, T>(f: F) -> Option<T>
where
    F: FnOnce() -> T + Send + 'static,
    T: Send + 'static,
{
    let handle = tokio::task::spawn_blocking(f);
    tokio::time::timeout(PROBE_TIMEOUT, handle).await.ok()?.ok()
}

fn config_dir() -> Option<PathBuf> {
    Some(
        directories::BaseDirs::new()?
            .config_dir()
            .join(kynthos_paths::app_id()),
    )
}

fn read_account_name() -> Option<String> {
    let from_env = std::env::var("USERNAME")
        .ok()
        .or_else(|| {
            if cfg!(not(windows)) {
                std::env::var("USER").ok()
            } else {
                None
            }
        })
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());
    if from_env.is_some() {
        return from_env;
    }
    directories::UserDirs::new()?
        .home_dir()
        .file_name()
        .and_then(|n| n.to_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

fn read_pc_name() -> Option<String> {
    std::env::var("COMPUTERNAME")
        .ok()
        .or_else(|| {
            if cfg!(not(windows)) {
                std::env::var("HOSTNAME").ok()
            } else {
                None
            }
        })
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
}

/// Parses `SSID : MyWifi` lines from `netsh wlan show interfaces` without matching `BSSID`.
pub fn parse_netsh_wlan_ssids(stdout: &str) -> Vec<String> {
    let mut out = Vec::new();
    for line in stdout.lines() {
        let Some((key, val)) = line.split_once(':') else {
            continue;
        };
        if key.trim().eq_ignore_ascii_case("SSID") {
            let ssid = val.trim();
            if !ssid.is_empty() && !out.iter().any(|existing| existing == ssid) {
                out.push(ssid.to_string());
            }
        }
    }
    out
}

fn is_no_wifi_output(combined_lower: &str) -> bool {
    combined_lower.contains("no wireless interface")
        || combined_lower.contains("wlansvc")
        || combined_lower.contains("wireless autoconfig")
        || combined_lower.contains("there is no wireless")
}

#[cfg(windows)]
fn read_wifi_names_blocking() -> Option<Vec<String>> {
    let output = quiet(system_exe("netsh.exe"))
        .args(["wlan", "show", "interfaces"])
        .output()
        .ok()?;
    let stdout = String::from_utf8_lossy(&output.stdout);
    if output.status.success() {
        return Some(parse_netsh_wlan_ssids(&stdout));
    }
    let stderr = String::from_utf8_lossy(&output.stderr);
    let combined = format!("{stdout}\n{stderr}").to_lowercase();
    if is_no_wifi_output(&combined) {
        return Some(Vec::new());
    }
    None
}

#[cfg(not(windows))]
fn read_wifi_names_blocking() -> Option<Vec<String>> {
    Some(Vec::new())
}

fn read_game_folders(svc: &ApolloService) -> Option<Vec<String>> {
    let mut folders = Vec::new();
    let mut push = |raw: &str| {
        let trimmed = raw.trim();
        if !trimmed.is_empty() && !folders.iter().any(|f: &String| f == trimmed) {
            folders.push(trimmed.to_string());
        }
    };

    let root = kynthos_config::games_root::games_root();
    push(&root.to_string_lossy());

    if let Some(configured) = kynthos_config::settings::commands::get_installation_settings()
        .install_path
        .as_deref()
    {
        push(configured);
    }

    push(&svc.games().saves_root.to_string_lossy());

    let store = svc.games().store();
    let records = {
        let guard = store.lock().unwrap_or_else(|e| e.into_inner());
        guard
            .list(&ListFilter {
                kind: None,
                include_hidden: true,
            })
            .ok()?
    };
    for rec in records {
        if let Some(folder) = rec.install.folder.as_deref() {
            push(folder);
        }
        if let Some(work) = rec.install.working_folder.as_deref() {
            push(work);
        }
        if let Some(prog) = rec.install.program.as_deref()
            && let Some(parent) = Path::new(prog).parent()
        {
            push(&parent.to_string_lossy());
        }
    }

    if let Some(cfg) = config_dir() {
        let scan_file = cfg.join("catalog").join("games-scan.json");
        if scan_file.exists() {
            let bytes = std::fs::read(&scan_file).ok()?;
            let val: serde_json::Value = serde_json::from_slice(&bytes).ok()?;
            if let Some(arr) = val.get("folders").and_then(|v| v.as_array()) {
                for entry in arr {
                    if let Some(s) = entry.as_str() {
                        push(s);
                    }
                }
            }
        }
    }

    Some(folders)
}

fn read_secrets_best_effort() -> Vec<String> {
    let mut out = Vec::new();
    if let Ok(key) = credentials::steamgriddb_key() {
        out.push(key);
    }
    if let Ok(Some(tok)) = credentials::vibepollo_token() {
        out.push(tok);
    }
    if let Ok(Some(tok)) = credentials::read_token() {
        out.push(tok);
    }
    if let Ok((user, pass)) = credentials::apollo_login() {
        out.push(user);
        out.push(pass);
    }
    out
}

struct GatheredKnown {
    known: Known,
    complete: bool,
}

async fn gather_known(svc: &Arc<ApolloService>, remote: &Shared) -> GatheredKnown {
    let paired = remote.devices.lock().await.devices();
    let mut device_names = Vec::new();
    for d in paired {
        if !d.name.trim().is_empty() {
            device_names.push(d.name);
        }
        if let Some(host_name) = d.host_client_name
            && !host_name.trim().is_empty()
        {
            device_names.push(host_name);
        }
    }

    let svc_folders = Arc::clone(svc);
    let (account_res, pc_res, wifi_res, folders_res, secrets_res) = tokio::join!(
        run_probe(read_account_name),
        run_probe(read_pc_name),
        run_probe(read_wifi_names_blocking),
        run_probe(move || read_game_folders(&svc_folders)),
        run_probe(read_secrets_best_effort),
    );

    let account_name = account_res.flatten();
    let pc_name = pc_res.flatten();
    let wifi_names = wifi_res.flatten();
    let game_folders = folders_res.flatten();

    let complete = account_name.is_some()
        && pc_name.is_some()
        && wifi_names.is_some()
        && game_folders.is_some();

    let known = Known {
        account_name,
        pc_name,
        device_names,
        game_folders: game_folders.unwrap_or_default(),
        wifi_names: wifi_names.unwrap_or_default(),
        secrets: secrets_res.unwrap_or_default(),
    };

    GatheredKnown { known, complete }
}

// ------------------------------------------------------------------ report sections

fn reason_label(reason: &str) -> &str {
    match reason.trim() {
        "cantConnect" => "Can't connect",
        "stutters" => "Picture stutters",
        "noSound" => "No sound",
        "wontStart" => "A game does not start",
        "other" | "" => "Something else",
        other => other,
    }
}

/// Parses `reg query` output lines like `    ValueName    REG_SZ    Value Data`.
pub fn parse_reg_values(stdout: &str, value_name: &str) -> Vec<String> {
    let mut out = Vec::new();
    for line in stdout.lines() {
        let trimmed = line.trim();
        let Some(rest) = trimmed.strip_prefix(value_name) else {
            continue;
        };
        if !rest.starts_with(char::is_whitespace) {
            continue;
        }
        let rest = rest.trim_start();
        let Some(after_type) = rest.split_once(char::is_whitespace).map(|(_, r)| r.trim()) else {
            continue;
        };
        if !after_type.is_empty() && !out.iter().any(|x| x == after_type) {
            out.push(after_type.to_string());
        }
    }
    out
}

#[cfg(windows)]
fn read_windows_version_blocking() -> Option<String> {
    let out = quiet(system_exe("reg.exe"))
        .args([
            "query",
            r"HKLM\SOFTWARE\Microsoft\Windows NT\CurrentVersion",
        ])
        .output()
        .ok()?;
    if !out.status.success() {
        return None;
    }
    let stdout = String::from_utf8_lossy(&out.stdout);
    let mut product = parse_reg_values(&stdout, "ProductName")
        .into_iter()
        .next()?;
    let display_ver = parse_reg_values(&stdout, "DisplayVersion")
        .into_iter()
        .next();
    let build = parse_reg_values(&stdout, "CurrentBuildNumber")
        .into_iter()
        .next();
    if let Some(b) = build.as_deref().and_then(|s| s.parse::<u32>().ok())
        && b >= 22000
        && product.contains("Windows 10")
    {
        product = product.replace("Windows 10", "Windows 11");
    }
    let mut line = product;
    if let Some(dv) = display_ver {
        let _ = write!(line, " {dv}");
    }
    if let Some(b) = build {
        let _ = write!(line, " (build {b})");
    }
    Some(line)
}

#[cfg(not(windows))]
fn read_windows_version_blocking() -> Option<String> {
    Some(std::env::consts::OS.to_string())
}

fn parse_host_version(stdout: &str) -> Option<String> {
    let rest = stdout.split("version:").nth(1)?;
    let token = rest.split_whitespace().next()?;
    token
        .chars()
        .next()
        .is_some_and(|c| c.is_ascii_digit())
        .then(|| token.to_string())
}

fn parse_service_running(stdout: &str) -> bool {
    stdout
        .lines()
        .any(|l| l.contains("STATE") && l.contains("RUNNING"))
}

fn read_host_summary_blocking() -> Option<String> {
    let info = host::refresh();
    let label = info.display_name();
    let install_dir = info.install_dir();
    let version = ["sunshine.exe", "apollo.exe"]
        .iter()
        .map(|exe| install_dir.join(exe))
        .find(|p| p.is_file())
        .and_then(|exe| quiet(exe).arg("--version").output().ok())
        .and_then(|o| parse_host_version(&String::from_utf8_lossy(&o.stdout)));
    let running = quiet(system_exe("sc.exe"))
        .args(["query", &info.service_name])
        .output()
        .ok()
        .map(|o| parse_service_running(&String::from_utf8_lossy(&o.stdout)));

    let mut s = label.to_string();
    if let Some(v) = version {
        let _ = write!(s, " {v}");
    }
    match running {
        Some(true) => s.push_str(" (running)"),
        Some(false) => s.push_str(" (not running)"),
        None => {}
    }
    Some(s)
}

async fn gather_versions_line(app: &AppHandle, remote: &Shared) -> Option<String> {
    let app_ver = app.package_info().version.to_string();
    let build_id = env!("KYNTHOS_BUILD_ID").trim();
    let paired = remote.devices.lock().await.devices();
    let (win_ver, host_summary, pc_name) = tokio::join!(
        run_probe(read_windows_version_blocking),
        run_probe(read_host_summary_blocking),
        run_probe(read_pc_name),
    );

    let mut parts = Vec::new();
    let mut kynthos_str = format!("Kynthos {app_ver}");
    if !build_id.is_empty() && build_id != "unknown" {
        let _ = write!(kynthos_str, " (build {build_id})");
    }
    if let Some(win) = win_ver.flatten() {
        let _ = write!(kynthos_str, " on {win}");
    }
    parts.push(kynthos_str);

    if let Some(h) = host_summary.flatten() {
        parts.push(format!("Host: {h}"));
    }
    if let Some(pc) = pc_name.flatten() {
        parts.push(format!("PC: {pc}"));
    }
    if !paired.is_empty() {
        let devs: Vec<String> = paired
            .iter()
            .map(|d| {
                let kind = match d.role {
                    DeviceRole::Phone => "phone",
                    DeviceRole::Tv => "TV",
                };
                match d.app_version.as_deref().filter(|v| !v.trim().is_empty()) {
                    Some(v) => format!("{} ({kind}, {v})", d.name),
                    None => format!("{} ({kind})", d.name),
                }
            })
            .collect();
        parts.push(format!("Devices: {}", devs.join(", ")));
    }
    Some(parts.join(" · "))
}

#[cfg(windows)]
fn read_cpu_name_blocking() -> Option<String> {
    let out = quiet(system_exe("reg.exe"))
        .args([
            "query",
            r"HKLM\HARDWARE\DESCRIPTION\System\CentralProcessor\0",
            "/v",
            "ProcessorNameString",
        ])
        .output()
        .ok()?;
    if !out.status.success() {
        return None;
    }
    let stdout = String::from_utf8_lossy(&out.stdout);
    let raw = parse_reg_values(&stdout, "ProcessorNameString")
        .into_iter()
        .next()?;
    let collapsed = raw.split_whitespace().collect::<Vec<_>>().join(" ");
    (!collapsed.is_empty()).then_some(collapsed)
}

#[cfg(not(windows))]
fn read_cpu_name_blocking() -> Option<String> {
    None
}

#[cfg(windows)]
fn read_gpu_names_blocking() -> Vec<String> {
    let Ok(out) = quiet(system_exe("reg.exe"))
        .args([
            "query",
            r"HKLM\SYSTEM\CurrentControlSet\Control\Class\{4d36e968-e325-11ce-bfc1-08002be10318}",
            "/s",
            "/v",
            "DriverDesc",
        ])
        .output()
    else {
        return Vec::new();
    };
    if !out.status.success() {
        return Vec::new();
    }
    parse_reg_values(&String::from_utf8_lossy(&out.stdout), "DriverDesc")
}

#[cfg(not(windows))]
fn read_gpu_names_blocking() -> Vec<String> {
    Vec::new()
}

fn format_gb(bytes: u64) -> String {
    let gb = bytes as f64 / (1024.0 * 1024.0 * 1024.0);
    format!("{gb:.1} GB")
}

fn read_games_space_blocking() -> Option<(String, u64)> {
    let target = kynthos_config::games_root::games_root();
    let probe = target
        .ancestors()
        .find(|p| p.exists())
        .map(Path::to_path_buf)?;
    let free = fs2::available_space(probe).ok()?;
    Some((target.display().to_string(), free))
}

async fn gather_hardware_line() -> Option<String> {
    let (cpu, gpus, space) = tokio::join!(
        run_probe(read_cpu_name_blocking),
        run_probe(read_gpu_names_blocking),
        run_probe(read_games_space_blocking),
    );
    let mut parts = Vec::new();
    if let Some(c) = cpu.flatten() {
        parts.push(format!("CPU: {c}"));
    }
    if let Some(list) = gpus
        && !list.is_empty()
    {
        parts.push(format!("GPU: {}", list.join(", ")));
    }
    if let Some((folder, bytes)) = space.flatten() {
        parts.push(format!("Free space on {folder}: {}", format_gb(bytes)));
    }
    (!parts.is_empty()).then(|| parts.join(" · "))
}

/// Keeps log lines from the last hour (`>= now - 1h`), at most `max_lines` newest lines.
pub fn extract_recent_log_lines(
    contents: &[String],
    now: DateTime<Utc>,
    max_lines: usize,
) -> Vec<String> {
    let cutoff = now - Duration::hours(1);
    let mut collected = Vec::new();

    for body in contents {
        let mut in_window = false;
        for line in body.lines() {
            let trimmed = line.trim_end_matches('\r');
            if let Some(token) = trimmed.split_whitespace().next()
                && let Ok(ts) = DateTime::parse_from_rfc3339(token)
            {
                in_window = ts.with_timezone(&Utc) >= cutoff;
            }
            if in_window {
                collected.push(trimmed.to_string());
            }
        }
    }

    if collected.len() > max_lines {
        let drop_count = collected.len() - max_lines;
        collected.drain(0..drop_count);
    }
    collected
}

fn read_recent_logs_blocking(now: DateTime<Utc>) -> Option<Vec<String>> {
    let logs_dir = config_dir()?.join("logs");
    let entries = std::fs::read_dir(&logs_dir).ok()?;
    let mut files: Vec<(std::time::SystemTime, PathBuf)> = entries
        .flatten()
        .filter_map(|e| {
            let name = e.file_name().to_string_lossy().to_lowercase();
            let path = e.path();
            if !path.is_file() || !name.starts_with("app") || !name.contains("log") {
                return None;
            }
            let modified = e.metadata().ok()?.modified().ok()?;
            Some((modified, path))
        })
        .collect();
    if files.is_empty() {
        return Some(Vec::new());
    }
    // Newest files first; inspect at most 2 in case the last hour spans midnight.
    files.sort_by_key(|a| std::cmp::Reverse(a.0));
    files.truncate(2);
    // Reverse to chronological order (older file then newer file).
    files.reverse();

    let mut contents = Vec::with_capacity(files.len());
    for (_, path) in files {
        let bytes = std::fs::read(&path).ok()?;
        contents.push(String::from_utf8_lossy(&bytes).into_owned());
    }
    Some(extract_recent_log_lines(&contents, now, MAX_LOG_LINES))
}

async fn gather_health_section() -> Option<String> {
    let report = tokio::time::timeout(HEALTH_TIMEOUT, kynthos_remote::setup_health::report(false))
        .await
        .ok()?;
    let mut out = format!(
        "Health check (checked at {}, {} of {} ready):",
        report.checked_at, report.ready, report.total
    );
    for item in &report.items {
        let status = match item.status {
            kynthos_remote::setup_health::Status::Ready => "ready",
            kynthos_remote::setup_health::Status::Needs => "needs setup",
            kynthos_remote::setup_health::Status::Problem => "problem",
            kynthos_remote::setup_health::Status::Optional => "optional",
        };
        let _ = write!(out, "\n- [{status}] {}: {}", item.title, item.summary);
    }
    Some(out)
}

#[derive(Default)]
struct ReportBuilder {
    text: String,
    spans: Vec<Span>,
}

impl ReportBuilder {
    fn push_raw(&mut self, s: &str) {
        self.text.push_str(s);
    }

    fn push_cleaned(&mut self, raw: &str, known: &Known) {
        let offset = self.text.len();
        let (cleaned, spans) = clean(raw, known);
        self.text.push_str(&cleaned);
        for s in spans {
            self.spans.push(Span {
                start: offset + s.start,
                end: offset + s.end,
                kind: s.kind,
            });
        }
    }

    fn finish(self, log_withheld: bool) -> ProblemReport {
        let spans = utf16_spans(&self.text, &self.spans);
        ProblemReport {
            text: self.text,
            spans,
            log_withheld,
        }
    }
}

#[derive(Default)]
struct ReportSources {
    versions: Option<String>,
    hardware: Option<String>,
    recent_log: Option<Vec<String>>,
    health_check: Option<String>,
    known: Known,
    known_complete: bool,
}

fn assemble_report(
    reason: &str,
    note: &str,
    parts: &ReportParts,
    sources: ReportSources,
) -> ProblemReport {
    let mut builder = ReportBuilder::default();
    let label = reason_label(reason);

    builder.push_raw("Problem: ");
    builder.push_cleaned(label, &sources.known);

    let trimmed_note = note.trim();
    if !trimmed_note.is_empty() {
        builder.push_raw("\nYour note: ");
        builder.push_cleaned(trimmed_note, &sources.known);
    }

    if parts.versions {
        builder.push_raw("\nApp and system: ");
        match sources.versions {
            Some(v) => builder.push_cleaned(&v, &sources.known),
            None => builder.push_raw("Could not read app and Windows versions."),
        }
    }

    if parts.hardware {
        builder.push_raw("\nPC parts: ");
        match sources.hardware {
            Some(h) => builder.push_cleaned(&h, &sources.known),
            None => builder.push_raw("Could not read PC parts."),
        }
    }

    let mut log_withheld = false;
    if parts.recent_log {
        if !sources.known_complete {
            log_withheld = true;
            builder.push_raw(
                "\nLast hour: Left out because some private names on this PC could not be checked.",
            );
        } else {
            match sources.recent_log {
                Some(lines) if lines.is_empty() => {
                    builder.push_raw("\nLast hour: Nothing logged in the last hour.");
                }
                Some(lines) => {
                    builder.push_raw("\nLast hour:\n");
                    builder.push_cleaned(&lines.join("\n"), &sources.known);
                }
                None => {
                    builder.push_raw("\nLast hour: Could not read recent logs.");
                }
            }
        }
    }

    if parts.health_check {
        builder.push_raw("\n");
        match sources.health_check {
            Some(h) => builder.push_cleaned(&h, &sources.known),
            None => builder.push_raw("Health check: Could not run the health check right now."),
        }
    }

    builder.finish(log_withheld)
}

async fn build_report_for_app(
    app: &AppHandle,
    svc: &Arc<ApolloService>,
    remote: &Shared,
    reason: &str,
    note: &str,
    parts: &ReportParts,
) -> ProblemReport {
    let gathered = gather_known(svc, remote).await;
    let now = Utc::now();

    let (versions, hardware, recent_log, health_check) = tokio::join!(
        async {
            if parts.versions {
                gather_versions_line(app, remote).await
            } else {
                None
            }
        },
        async {
            if parts.hardware {
                gather_hardware_line().await
            } else {
                None
            }
        },
        async {
            if parts.recent_log && gathered.complete {
                run_probe(move || read_recent_logs_blocking(now))
                    .await
                    .flatten()
            } else {
                None
            }
        },
        async {
            if parts.health_check {
                gather_health_section().await
            } else {
                None
            }
        },
    );

    assemble_report(
        reason,
        note,
        parts,
        ReportSources {
            versions,
            hardware,
            recent_log,
            health_check,
            known: gathered.known,
            known_complete: gathered.complete,
        },
    )
}

/// Builds a cleaned problem report for Settings > Help. Never sends anything over the network.
#[tauri::command]
#[specta]
pub async fn problem_report(
    app: AppHandle,
    svc: State<'_, Arc<ApolloService>>,
    remote: State<'_, Shared>,
    reason: String,
    note: String,
    parts: ReportParts,
) -> Result<ProblemReport, String> {
    let report =
        build_report_for_app(&app, svc.inner(), remote.inner(), &reason, &note, &parts).await;
    if let Ok(mut last) = LAST_SHOWN.lock() {
        *last = Some(report.text.clone());
    }
    Ok(report)
}

/// Writes the report the page shows to a file chosen in the save dialog: exactly the text the person read.
#[tauri::command]
#[specta]
pub async fn save_problem_report(path: String) -> Result<(), String> {
    let text = LAST_SHOWN
        .lock()
        .ok()
        .and_then(|last| last.clone())
        .ok_or_else(|| "There is no report to save yet.".to_string())?;
    tokio::fs::write(&path, text.as_bytes())
        .await
        .map_err(|e| format!("Could not save the report: {e}"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::TimeZone;

    fn sample_known() -> Known {
        Known {
            account_name: Some("Sam Rivers".into()),
            pc_name: Some("Sam Gaming PC".into()),
            device_names: vec!["Living room TV".into(), "Sam's Phone".into(), "TV".into()],
            game_folders: vec![r"D:\Games".into(), r"D:\Games\Elden Ring".into()],
            wifi_names: vec!["Home Fiber 5G".into()],
            secrets: vec!["my-super-secret-value".into()],
        }
    }

    #[test]
    fn cleans_windows_account_name_ignoring_case() {
        let k = Known {
            account_name: Some("Alice".into()),
            ..Default::default()
        };
        let (out, spans) = clean("signed in as ALICE and alice", &k);
        assert_eq!(out, "signed in as [your name] and [your name]");
        assert_eq!(spans.len(), 2);
        assert_eq!(&out[spans[0].start..spans[0].end], "[your name]");
    }

    #[test]
    fn cleans_pc_name_ignoring_case() {
        let k = Known {
            pc_name: Some("Desktop-Main".into()),
            ..Default::default()
        };
        let (out, _) = clean("host DESKTOP-MAIN is ready", &k);
        assert_eq!(out, "host [your PC] is ready");
    }

    #[test]
    fn cleans_paired_device_names() {
        let k = sample_known();
        let (out, _) = clean("connected to sam's phone and living room tv", &k);
        assert_eq!(out, "connected to [your device] and [your device]");
    }

    #[test]
    fn cleans_game_folder_paths_and_prefers_longest() {
        let k = sample_known();
        let (out, _) = clean(r"launching d:\games\elden ring\game.exe from D:\Games", &k);
        assert_eq!(out, r"launching [game folder]\game.exe from [game folder]");
    }

    #[test]
    fn cleans_c_users_path_even_with_spaces_and_unknown_user() {
        let k = Known::default();
        let (out, _) = clean(
            r"log at C:\Users\Someone Else\AppData\Roaming\Kynthos\app.log and C:\Users\Bob",
            &k,
        );
        assert_eq!(
            out,
            r"log at [user folder]\AppData\Roaming\Kynthos\app.log and [user folder]"
        );
    }

    #[test]
    fn cleans_wifi_name() {
        let k = sample_known();
        let (out, _) = clean("joined wifi home fiber 5g successfully", &k);
        assert_eq!(out, "joined wifi [home Wi-Fi] successfully");
    }

    #[test]
    fn cleans_names_inside_paths() {
        let k = Known {
            account_name: Some("Alice".into()),
            pc_name: Some("MyBox".into()),
            ..Default::default()
        };
        let (out, _) = clean(r"backup at D:\Backups\alice\mybox\data.zip", &k);
        assert_eq!(out, r"backup at D:\Backups\[your name]\[your PC]\data.zip");
    }

    #[test]
    fn cleans_names_with_spaces() {
        let k = sample_known();
        let (out, _) = clean("User Sam Rivers on Sam Gaming PC over Home Fiber 5G", &k);
        assert_eq!(out, "User [your name] on [your PC] over [home Wi-Fi]");
    }

    #[test]
    fn cleans_url_encoded_names() {
        let k = sample_known();
        let (out, _) = clean(
            "paired device Living%20room%20TV and Sam%27s%20Phone and D%3A%5CGames%5CElden%20Ring",
            &k,
        );
        assert_eq!(
            out,
            "paired device [your device] and [your device] and [game folder]"
        );
    }

    #[test]
    fn cleans_json_doubled_backslashes() {
        let k = sample_known();
        let (out, _) = clean(
            r#"{"home":"C:\\Users\\Someone Else\\AppData","game":"D:\\Games\\Elden Ring\\bin\\elden.exe"}"#,
            &k,
        );
        assert_eq!(
            out,
            r#"{"home":"[user folder]\\AppData","game":"[game folder]\\bin\\elden.exe"}"#
        );
    }

    #[test]
    fn cleans_ipv4_and_address_with_port() {
        let k = Known::default();
        let (out, _) = clean(
            "bound 192.168.1.44:47110 and peer 100.64.0.10:47990 and 127.0.0.1",
            &k,
        );
        assert_eq!(
            out,
            "bound [address]:47110 and peer [address]:47990 and [address]"
        );
    }

    #[test]
    fn cleans_ipv6_addresses_and_keeps_times_and_rust_paths() {
        let k = Known::default();
        let (out, _) = clean(
            "v6 2001:db8:85a3:0:0:8a2e:370:7334, [fd7a:115c:a1e0::10]:47110, fe80::1%eth0, ::1 at 10:20:30 in crate::fit::run",
            &k,
        );
        assert_eq!(
            out,
            "v6 [address], [address]:47110, [address], [address] at 10:20:30 in crate::fit::run"
        );
    }

    #[test]
    fn cleans_mac_addresses() {
        let k = Known::default();
        let (out, _) = clean("adapter AA:BB:CC:DD:EE:FF and 00-11-22-33-44-55", &k);
        assert_eq!(out, "adapter [MAC] and [MAC]");
    }

    #[test]
    fn cleans_email_addresses() {
        let k = Known::default();
        let (out, _) = clean(
            "signed in as first.last+tag@example.co.in and alt%40example.org",
            &k,
        );
        assert_eq!(out, "signed in as [email] and [email]");
    }

    #[test]
    fn cleans_ts_net_names() {
        let k = Known {
            pc_name: Some("my-pc".into()),
            ..Default::default()
        };
        let (out, _) = clean("peer my-pc.tail1234.ts.net and other.ts.net", &k);
        assert_eq!(out, "peer [tailnet] and [tailnet]");
    }

    #[test]
    fn cleans_long_hex_and_base64_tokens() {
        let k = Known::default();
        let fp = "6da8bcdb0d45a214cae0e8a88c2987ad48dec134bf04dffb9c05f1354c02b0b4";
        let b64 = "dGhpcyBpcyBhIHRva2VuIQ==";
        let alnum = "Xk3Zp9Qw2Lm8Vb5Nc7Rt4Yh6Jd1Sf0A";
        let (out, _) = clean(&format!("fp {fp} b64 {b64} tok {alnum}"), &k);
        assert_eq!(out, "fp [token] b64 [token] tok [token]");
    }

    #[test]
    fn cleans_token_in_header_line() {
        let k = Known::default();
        let raw = "Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NSJ9.abc123def456\n\
                   X-Api-Key: secretHeaderTokenValueWithoutDigits\n\
                   Cookie: __Host-apollo_session=sess123456\n\
                   Content-Type: application/json";
        let (out, _) = clean(raw, &k);
        assert_eq!(
            out,
            "Authorization: Bearer [token]\n\
             X-Api-Key: [token]\n\
             Cookie: [token]\n\
             Content-Type: application/json"
        );
    }

    #[test]
    fn cleans_six_digit_codes_next_to_code_pin_or_otp_without_breaking_versions() {
        let k = Known::default();
        let (out, _) = clean(
            "code 482917 PIN: 123456 OTP=654321 and 987654 PIN, build 261223.1509 code 261223.1509",
            &k,
        );
        assert_eq!(
            out,
            "code [code] PIN: [code] OTP=[code] and [code] PIN, build 261223.1509 code 261223.1509"
        );
    }

    #[test]
    fn cleans_url_query_strings() {
        let k = Known::default();
        let (out, _) = clean(
            "open kynthosremote://pair?v=2&host=192.168.1.20&code=482917 and /api/v1/ask?q=hello.",
            &k,
        );
        assert_eq!(
            out,
            "open kynthosremote://pair?[query] and /api/v1/ask?[query]."
        );
    }

    #[test]
    fn longest_known_name_wins_over_shorter() {
        let k = Known {
            pc_name: Some("Gaming".into()),
            device_names: vec!["Gaming Phone".into()],
            ..Default::default()
        };
        let (out, _) = clean("Gaming Phone connected to Gaming", &k);
        assert_eq!(out, "[your device] connected to [your PC]");
    }

    #[test]
    fn short_known_names_under_three_chars_replace_only_as_whole_words() {
        let k = Known {
            account_name: Some("Al".into()),
            pc_name: Some("PC".into()),
            device_names: vec!["TV".into()],
            ..Default::default()
        };
        let (out, _) = clean(
            r"All good on IPC and TV-box, Al signed in on PC and TV at D:\Al\save",
            &k,
        );
        assert_eq!(
            out,
            r"All good on IPC and [your device]-box, [your name] signed in on [your PC] and [your device] at D:\[your name]\save"
        );
    }

    #[test]
    fn cleans_person_note_and_computes_utf16_spans() {
        let k = Known {
            pc_name: Some("MY-PC".into()),
            ..Default::default()
        };
        let parts = ReportParts {
            versions: false,
            hardware: false,
            recent_log: false,
            health_check: false,
        };
        let report = assemble_report(
            "cantConnect",
            "Café 😀 on MY-PC at 192.168.1.5",
            &parts,
            ReportSources {
                known: k,
                known_complete: true,
                ..Default::default()
            },
        );
        assert_eq!(
            report.text,
            "Problem: Can't connect\nYour note: Café 😀 on [your PC] at [address]"
        );
        let utf16: Vec<u16> = report.text.encode_utf16().collect();
        let marked: Vec<String> = report
            .spans
            .iter()
            .map(|s| String::from_utf16(&utf16[s.start as usize..s.end as usize]).unwrap())
            .collect();
        assert_eq!(marked, vec!["[your PC]", "[address]"]);
    }

    #[test]
    fn text_that_must_not_change_survives() {
        let k = sample_known();
        let untouched = "Kynthos 20.2.6 (build 261223.1509) on Windows 11. \
                         GetAdaptersAddresses and LibreHardwareMonitor ready. \
                         VibepolloSetup-v2.0.0.exe (45578024 bytes). Allow this device? Port 47110.";
        let (out, spans) = clean(untouched, &k);
        assert_eq!(out, untouched);
        assert!(spans.is_empty());
    }

    #[test]
    fn leaves_recent_log_out_when_any_known_name_could_not_be_read() {
        let parts = ReportParts {
            versions: true,
            hardware: true,
            recent_log: true,
            health_check: false,
        };
        let report = assemble_report(
            "stutters",
            "",
            &parts,
            ReportSources {
                versions: Some("Kynthos 4.2.0".into()),
                hardware: None,
                recent_log: Some(vec!["secret line that must not appear".into()]),
                health_check: None,
                known: Known::default(),
                known_complete: false,
            },
        );
        assert!(report.log_withheld);
        assert!(!report.text.contains("secret line"));
        assert!(report.text.contains("could not be checked"));
        assert!(report.text.contains("PC parts: Could not read PC parts."));
    }

    #[test]
    fn recent_log_keeps_only_last_hour_and_at_most_200_lines() {
        let now = Utc.with_ymd_and_hms(2026, 12, 24, 16, 0, 0).unwrap();
        let mut lines = vec![
            "2026-12-24T14:59:59Z INFO old entry".to_string(),
            "continuation of old entry".to_string(),
        ];
        for i in 0..250 {
            lines.push(format!("2026-12-24T15:30:00Z INFO line {i}"));
        }
        let body = lines.join("\n");
        let kept = extract_recent_log_lines(&[body], now, MAX_LOG_LINES);
        assert_eq!(kept.len(), 200);
        assert_eq!(kept.first().unwrap(), "2026-12-24T15:30:00Z INFO line 50");
        assert_eq!(kept.last().unwrap(), "2026-12-24T15:30:00Z INFO line 249");
    }

    #[test]
    fn parses_netsh_wlan_ssids_and_ignores_bssid() {
        let sample = "\
There is 1 interface on the system:

    Name                   : Wi-Fi
    State                  : connected
    SSID                   : My Home Network
    BSSID                  : aa:bb:cc:dd:ee:ff
";
        assert_eq!(parse_netsh_wlan_ssids(sample), vec!["My Home Network"]);
    }

    #[test]
    fn letters_of_more_than_one_byte_before_a_name_do_not_crash() {
        let known = Known {
            pc_name: Some("MY-PC".into()),
            account_name: Some("jo".into()),
            ..Known::default()
        };
        for before in ["\u{e9}", "\u{930}\u{93e}", "\u{1f600}", "a\u{e9}"] {
            let (text, _) = clean(&format!("{before} MY-PC {before}MY-PC {before} jo"), &known);
            assert!(!text.contains(" MY-PC "), "{text}");
        }
    }
}
