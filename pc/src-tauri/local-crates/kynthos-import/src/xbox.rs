//! Xbox app (PC Game Pass): each game lives in `<drive>:\XboxGames\<Game>\Content` with a
//! `MicrosoftGame.config` XML manifest.

use std::path::{Path, PathBuf};

use chrono::{DateTime, Utc};
use kynthos_catalog::Source;

use crate::Found;
use crate::common::{make_found, tidy_title, win_path};

/// Fields extracted from `MicrosoftGame.config`.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct XboxConfig {
    pub display_name: Option<String>,
    pub executable: Option<String>,
    pub identity_name: Option<String>,
}

/// Removes XML `<!-- ... -->` comments without panicking on unclosed comments.
fn strip_xml_comments(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut rest = input;
    while let Some(start) = rest.find("<!--") {
        out.push_str(&rest[..start]);
        let after = &rest[start + 4..];
        match after.find("-->") {
            Some(end) => rest = &after[end + 3..],
            None => return out,
        }
    }
    out.push_str(rest);
    out
}

fn unescape_xml(raw: &str) -> String {
    raw.replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
}

/// Finds the end index of a tag starting at `<` (respecting quoted attribute values).
fn find_tag_end(s: &str) -> Option<usize> {
    let mut quote: Option<char> = None;
    for (idx, ch) in s.char_indices() {
        match (quote, ch) {
            (Some(q), c) if c == q => quote = None,
            (Some(_), _) => {}
            (None, '"' | '\'') => quote = Some(ch),
            (None, '>') => return Some(idx),
            _ => {}
        }
    }
    None
}

/// Extracts `attr_name="value"` or `attr_name='value'` from inside a tag body (case-insensitive name).
fn tag_attribute(tag_body: &str, attr_name: &str) -> Option<String> {
    let mut bytes = tag_body;
    while !bytes.is_empty() {
        bytes = bytes.trim_start();
        if bytes.is_empty() || bytes.starts_with('/') {
            break;
        }
        let name_end = bytes
            .find(|c: char| c.is_whitespace() || c == '=' || c == '/')
            .unwrap_or(bytes.len());
        let name = &bytes[..name_end];
        bytes = bytes[name_end..].trim_start();
        if !bytes.starts_with('=') {
            // Skip stray token without '='.
            continue;
        }
        bytes = bytes[1..].trim_start();
        let Some(quote) = bytes.chars().next().filter(|c| *c == '"' || *c == '\'') else {
            // Unquoted token: advance to next whitespace.
            let end = bytes.find(char::is_whitespace).unwrap_or(bytes.len());
            bytes = &bytes[end..];
            continue;
        };
        let after_quote = &bytes[quote.len_utf8()..];
        let Some(close) = after_quote.find(quote) else {
            break;
        };
        let raw_val = &after_quote[..close];
        bytes = &after_quote[close + quote.len_utf8()..];
        if name.eq_ignore_ascii_case(attr_name) {
            let val = unescape_xml(raw_val).trim().to_string();
            return (!val.is_empty()).then_some(val);
        }
    }
    None
}

/// Parses a `MicrosoftGame.config` XML string into `XboxConfig`.
pub fn parse_microsoft_game_config(xml: &str) -> Option<XboxConfig> {
    let cleaned = strip_xml_comments(xml.trim_start_matches('\u{feff}'));
    let mut cfg = XboxConfig::default();
    let mut executables: Vec<String> = Vec::new();
    let mut has_game_tag = false;

    let mut pos = 0usize;
    while let Some(rel_open) = cleaned[pos..].find('<') {
        let open = pos + rel_open;
        let after_open = &cleaned[open + 1..];
        let Some(rel_end) = find_tag_end(after_open) else {
            break;
        };
        let tag_inner = after_open[..rel_end].trim();
        pos = open + 1 + rel_end + 1;

        if tag_inner.starts_with('/') || tag_inner.starts_with('?') || tag_inner.starts_with('!') {
            continue;
        }
        let name_end = tag_inner
            .find(|c: char| c.is_whitespace() || c == '/')
            .unwrap_or(tag_inner.len());
        let tag_name = &tag_inner[..name_end];
        let attrs = &tag_inner[name_end..];

        if tag_name.eq_ignore_ascii_case("Game") {
            has_game_tag = true;
        } else if tag_name.eq_ignore_ascii_case("ShellVisuals") {
            if cfg.display_name.is_none()
                && let Some(name) = tag_attribute(attrs, "DefaultDisplayName")
                && !name.to_ascii_lowercase().starts_with("ms-resource:")
            {
                cfg.display_name = Some(name);
            }
        } else if tag_name.eq_ignore_ascii_case("Identity") {
            if cfg.identity_name.is_none() {
                cfg.identity_name = tag_attribute(attrs, "Name");
            }
        } else if tag_name.eq_ignore_ascii_case("Executable")
            && let Some(exe) = tag_attribute(attrs, "Name")
        {
            executables.push(exe);
        }
    }

    cfg.executable = executables
        .iter()
        .find(|e| e.to_ascii_lowercase().ends_with(".exe"))
        .cloned()
        .or_else(|| executables.into_iter().next());

    let found_any = has_game_tag
        || cfg.display_name.is_some()
        || cfg.executable.is_some()
        || cfg.identity_name.is_some();
    found_any.then_some(cfg)
}

/// Every fixed drive root on Windows (for example `C:\`, `D:\`). Empty off Windows.
#[cfg(windows)]
pub fn fixed_drive_roots() -> Vec<PathBuf> {
    use windows::Win32::Storage::FileSystem::{GetDriveTypeW, GetLogicalDrives};
    use windows::core::PCWSTR;
    const DRIVE_FIXED: u32 = 3;

    // SAFETY: GetLogicalDrives takes no arguments and has no preconditions.
    let mask = unsafe { GetLogicalDrives() };
    (0..26u8)
        .filter(|i| mask & (1 << i) != 0)
        .filter_map(|i| {
            let root = format!("{}:\\", (b'A' + i) as char);
            let wide: Vec<u16> = root.encode_utf16().chain(std::iter::once(0)).collect();
            // SAFETY: `wide` is NUL-terminated and outlives the call.
            let kind = unsafe { GetDriveTypeW(PCWSTR(wide.as_ptr())) };
            (kind == DRIVE_FIXED).then(|| PathBuf::from(root))
        })
        .collect()
}

#[cfg(not(windows))]
pub fn fixed_drive_roots() -> Vec<PathBuf> {
    Vec::new()
}

/// `<drive>:\XboxGames` folders that exist on fixed drives.
pub fn xbox_game_roots() -> Vec<PathBuf> {
    fixed_drive_roots()
        .into_iter()
        .map(|d| d.join("XboxGames"))
        .filter(|p| p.is_dir())
        .collect()
}

fn read_xbox_game(game_dir: &Path, now: DateTime<Utc>) -> Option<Found> {
    let folder_name = game_dir.file_name()?.to_string_lossy().into_owned();
    let content_dir = game_dir.join("Content");
    let config_path = content_dir.join("MicrosoftGame.config");
    if !content_dir.is_dir() || !config_path.is_file() {
        return None;
    }
    let raw = std::fs::read_to_string(&config_path).ok()?;
    let cfg = parse_microsoft_game_config(&raw)?;
    let title = cfg
        .display_name
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| tidy_title(&folder_name));
    let program = cfg
        .executable
        .as_deref()
        .map(|exe| content_dir.join(win_path(exe)));
    let mut found = make_found(
        &title,
        Source::Manual,
        "Xbox",
        "xbox",
        &content_dir,
        program,
        now,
    );
    let key_part = cfg
        .identity_name
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(folder_name);
    found
        .record
        .keys
        .push(format!("xbox:{}", key_part.trim().to_lowercase()));
    Some(found)
}

/// Every installed Xbox app game under a single `XboxGames` folder.
pub fn xbox_in(xbox_games_dir: &Path) -> Vec<Found> {
    let now = Utc::now();
    let Ok(entries) = std::fs::read_dir(xbox_games_dir) else {
        return Vec::new();
    };
    let mut dirs: Vec<PathBuf> = entries
        .flatten()
        .map(|e| e.path())
        .filter(|p| p.is_dir())
        .collect();
    dirs.sort();
    dirs.iter()
        .filter_map(|dir| read_xbox_game(dir, now))
        .collect()
}

/// Every installed Xbox app game across all fixed drives (`<drive>:\XboxGames`).
pub fn xbox() -> Vec<Found> {
    xbox_game_roots()
        .iter()
        .flat_map(|root| xbox_in(root))
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::common::testutil::TempDir;

    #[test]
    fn parses_display_name_identity_and_executable() {
        let xml = r#"<?xml version="1.0" encoding="utf-8"?>
<Game configVersion="1">
  <Identity Name="Pocketpair.Palworld" Publisher="CN=Pocketpair" Version="1.0.0.0"/>
  <ExecutableList>
    <Executable Name="Palworld.exe" Id="Game"/>
  </ExecutableList>
  <ShellVisuals DefaultDisplayName="Palworld &amp; Friends" Square150x150Logo="Assets\Logo.png"/>
</Game>"#;
        let cfg = parse_microsoft_game_config(xml).unwrap();
        assert_eq!(cfg.display_name.as_deref(), Some("Palworld & Friends"));
        assert_eq!(cfg.executable.as_deref(), Some("Palworld.exe"));
        assert_eq!(cfg.identity_name.as_deref(), Some("Pocketpair.Palworld"));
    }

    #[test]
    fn skips_comments_and_ms_resource_and_handles_single_quotes() {
        let xml = r#"
<!-- <ShellVisuals DefaultDisplayName="Commented Out"/> -->
<Game configVersion='1'>
  <ExecutableList>
    <Executable Name='HelperTool' Id='Helper'/>
    <Executable Name='Binaries\WinGDK\Shipping.exe' Id='Game'/>
  </ExecutableList>
  <ShellVisuals DefaultDisplayName='ms-resource:DisplayName' />
</Game>"#;
        let cfg = parse_microsoft_game_config(xml).unwrap();
        assert_eq!(cfg.display_name, None);
        assert_eq!(
            cfg.executable.as_deref(),
            Some(r"Binaries\WinGDK\Shipping.exe")
        );
    }

    #[test]
    fn non_xml_returns_none() {
        assert_eq!(parse_microsoft_game_config("not xml at all"), None);
        assert_eq!(parse_microsoft_game_config(""), None);
    }

    #[test]
    fn reads_games_in_xbox_games_folder_and_falls_back_to_folder_name() {
        let t = TempDir::new();
        t.write(
            "XboxGames/Palworld/Content/MicrosoftGame.config",
            r#"<Game configVersion="1">
                <Identity Name="Pocketpair.Palworld"/>
                <ExecutableList><Executable Name="Palworld.exe"/></ExecutableList>
                <ShellVisuals DefaultDisplayName="Palworld"/>
            </Game>"#,
        );
        t.exe("XboxGames/Palworld/Content/Palworld.exe", 2_000_000);

        t.write(
            "XboxGames/Forza_Horizon_5/Content/MicrosoftGame.config",
            r#"<Game configVersion="1">
                <ExecutableList><Executable Name="ForzaHorizon5.exe"/></ExecutableList>
                <ShellVisuals DefaultDisplayName="ms-resource:AppName"/>
            </Game>"#,
        );
        t.exe(
            "XboxGames/Forza_Horizon_5/Content/ForzaHorizon5.exe",
            3_000_000,
        );

        t.exe("XboxGames/NotAnXboxGame/Content/foo.exe", 2_000_000);

        let found = xbox_in(&t.path().join("XboxGames"));
        assert_eq!(found.len(), 2);
        assert_eq!(found[0].record.title, "Forza Horizon 5");
        assert_eq!(found[0].store, "Xbox");
        assert_eq!(found[0].store_id, "xbox");
        assert_eq!(found[0].record.keys, vec!["xbox:forza_horizon_5"]);
        assert_eq!(found[1].record.title, "Palworld");
        assert_eq!(found[1].record.keys, vec!["xbox:pocketpair.palworld"]);
        assert!(
            found[1]
                .record
                .install
                .program
                .as_deref()
                .unwrap()
                .ends_with("Palworld.exe")
        );
    }

    #[test]
    fn missing_xbox_folder_gives_nothing() {
        assert!(xbox_in(Path::new("Z:\\no\\such\\XboxGames")).is_empty());
    }
}
