//! Finding the host app that already runs a game, so "Add to the host" can link
//! it instead of creating a duplicate.

use crate::client::app_uuid;
use crate::profile;
use crate::titles::{base_title, normalise};
use serde::Serialize;
use serde_json::Value;
use specta::Type;
use std::collections::HashSet;

/// What the library knows about the game being added.
#[derive(Debug, Clone, Default)]
pub struct GameIdentity {
    pub title: String,
    /// The game's main exe, when known.
    pub exe: Option<String>,
    /// The folder the game is installed in, when known.
    pub folder: Option<String>,
}

/// One host app that may be the game.
#[derive(Debug, Clone, PartialEq, Serialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct HostAppMatch {
    pub id: String,
    pub name: String,
    pub same_program: bool,
    pub reason: String,
}

/// Apps that are never a game: the host's own utility entries.
pub fn is_system_app(name: &str) -> bool {
    let n = name.trim().to_lowercase();
    n == "desktop"
        || n == "windows desktop"
        || n == "close all games"
        || n == "remote input"
        || n == "remote monitor"
        || n.starts_with("restart")
}

/// Host app uuids that a library game already owns. An `apollo:<uuid>` import
/// is not owned: an installed library game may take it over.
pub fn taken_uuids<'a>(
    links: impl IntoIterator<Item = &'a crate::links::AppLink>,
) -> HashSet<String> {
    links
        .into_iter()
        .filter(|l| !l.game_key.starts_with("apollo:"))
        .map(|l| l.apollo_uuid.clone())
        .collect()
}

/// The one host app that surely is the game: exactly one match runs the same
/// program (same exe or same folder). Name-only matches are never confident.
pub fn confident_match(found: &[HostAppMatch]) -> Option<&HostAppMatch> {
    let mut same = found.iter().filter(|m| m.same_program);
    let first = same.next()?;
    same.next().is_none().then_some(first)
}

/// Lowercase, forward slashes become backslashes, no quotes or trailing slash.
fn path_key(p: &str) -> String {
    profile::unquote(p.trim())
        .replace('/', "\\")
        .trim_end_matches('\\')
        .to_lowercase()
}

fn parent_key(p: &str) -> Option<String> {
    let key = path_key(p);
    key.rsplit_once('\\').map(|(dir, _)| dir.to_string())
}

fn title_key(title: &str) -> String {
    normalise(&base_title(title))
}

/// Why `app` is the game, best reason first: `(rank, same_program, reason)`.
fn judge(game: &GameIdentity, app: &Value) -> Option<(u8, bool, &'static str)> {
    let name = app.get("name").and_then(Value::as_str).unwrap_or_default();
    let program = profile::cmd_exe(app).map(|c| path_key(&c));
    let work_dir = app
        .get("working-dir")
        .and_then(Value::as_str)
        .map(path_key)
        .filter(|d| !d.is_empty());
    let game_exe = game.exe.as_deref().map(path_key).filter(|e| !e.is_empty());
    let game_dirs: Vec<String> = [
        game.exe.as_deref().and_then(parent_key),
        game.folder.as_deref().map(path_key),
    ]
    .into_iter()
    .flatten()
    .filter(|d| !d.is_empty())
    .collect();

    if let (Some(a), Some(b)) = (&program, &game_exe)
        && a == b
    {
        return Some((0, true, "same program"));
    }
    if let Some(dir) = &work_dir
        && game_dirs.contains(dir)
    {
        return Some((1, true, "same folder"));
    }
    let wanted = title_key(&game.title);
    if !wanted.is_empty() && title_key(name) == wanted {
        return Some((2, false, "same name"));
    }
    None
}

/// The host apps that could be this game, best match first. `taken` holds the
/// uuids of apps another library entry already uses.
pub fn rank_matches(
    game: &GameIdentity,
    apps: &[Value],
    taken: &HashSet<String>,
) -> Vec<HostAppMatch> {
    let mut found: Vec<(u8, HostAppMatch)> = apps
        .iter()
        .filter_map(|app| {
            let id = app_uuid(app)?;
            let name = app.get("name").and_then(Value::as_str)?.to_string();
            if is_system_app(&name) || taken.contains(&id) {
                return None;
            }
            let (rank, same_program, reason) = judge(game, app)?;
            Some((
                rank,
                HostAppMatch {
                    id,
                    name,
                    same_program,
                    reason: reason.to_string(),
                },
            ))
        })
        .collect();
    found.sort_by_key(|(rank, _)| *rank);
    found.into_iter().map(|(_, m)| m).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn app(uuid: &str, name: &str, cmd: &str, dir: &str) -> Value {
        json!({ "uuid": uuid, "name": name, "cmd": format!("\"{cmd}\""), "working-dir": format!("\"{dir}\"") })
    }

    fn host_apps() -> Vec<Value> {
        vec![
            json!({ "uuid": "d", "name": "Desktop" }),
            json!({ "uuid": "c", "name": "Close All Games", "cmd": "powershell.exe -File close.ps1" }),
            json!({ "uuid": "r", "name": "Restart Computer", "cmd": "shutdown /r" }),
            app(
                "pal",
                "Palworld",
                r"D:\Games\Palworld\Pal\Binaries\Win64\Palworld-Win64-Shipping.exe",
                r"D:\Games\Palworld",
            ),
            app(
                "bmw",
                "Black Myth: Wukong",
                r"D:\Games\Black Myth - Wukong\b1\Binaries\Win64\b1-Win64-Shipping.exe",
                r"D:\Games\Black Myth - Wukong",
            ),
            app(
                "sek",
                "Sekiro",
                r"D:\Games\Sekiro\sekiro.exe",
                r"D:\Games\Sekiro",
            ),
            app(
                "elden",
                "Elden Ring Nightreign",
                r"D:\Games\Elden Ring Nightreign\nightreign.exe",
                r"D:\Games\Elden Ring Nightreign",
            ),
            app(
                "er",
                "Elden Ring",
                r"D:\Games\ELDEN RING\Game\eldenring.exe",
                r"D:\Games\ELDEN RING\Game",
            ),
        ]
    }

    fn game(title: &str, exe: Option<&str>, folder: Option<&str>) -> GameIdentity {
        GameIdentity {
            title: title.into(),
            exe: exe.map(Into::into),
            folder: folder.map(Into::into),
        }
    }

    fn none() -> HashSet<String> {
        HashSet::new()
    }

    #[test]
    fn palworld_matches_by_its_exe_with_a_repack_title() {
        let g = game(
            "Palworld \u{2013} v0.6.7 + Windows 7 Fix",
            Some(r"d:/games/palworld/pal/binaries/win64/Palworld-Win64-Shipping.exe"),
            None,
        );
        let m = rank_matches(&g, &host_apps(), &none());
        assert_eq!(m.len(), 1);
        assert_eq!(m[0].id, "pal");
        assert!(m[0].same_program);
        assert_eq!(m[0].reason, "same program");
    }

    #[test]
    fn wukong_matches_by_name_across_the_colon_and_dash_spellings() {
        let g = game("Black Myth - Wukong", None, None);
        let m = rank_matches(&g, &host_apps(), &none());
        assert_eq!(m.len(), 1);
        assert_eq!(m[0].id, "bmw");
        assert!(!m[0].same_program);
        assert_eq!(m[0].reason, "same name");
    }

    #[test]
    fn sekiro_matches_by_its_folder_when_the_exe_differs() {
        let g = game(
            "Sekiro: Shadows Die Twice - GOTY Edition",
            Some(r"D:\Games\Sekiro\launcher.exe"),
            None,
        );
        let m = rank_matches(&g, &host_apps(), &none());
        assert_eq!(m[0].id, "sek");
        assert!(m[0].same_program);
        assert_eq!(m[0].reason, "same folder");
    }

    #[test]
    fn elden_ring_is_not_confused_with_nightreign_and_the_program_wins() {
        let g = game(
            "Elden Ring - v1.16 + 5 DLCs",
            Some(r"D:\Games\ELDEN RING\Game\eldenring.exe"),
            Some(r"D:\Games\ELDEN RING"),
        );
        let m = rank_matches(&g, &host_apps(), &none());
        assert_eq!(m.len(), 1);
        assert_eq!(m[0].id, "er");
        assert_eq!(m[0].reason, "same program");
    }

    #[test]
    fn best_match_comes_first_and_system_or_taken_apps_are_left_out() {
        let g = game(
            "Elden Ring",
            Some(r"D:\Games\ELDEN RING\Game\eldenring.exe"),
            None,
        );
        let mut apps = host_apps();
        apps.push(app("dup", "Elden Ring", r"E:\other\er.exe", r"E:\other"));
        let m = rank_matches(&g, &apps, &none());
        assert_eq!(
            m.iter().map(|m| m.id.as_str()).collect::<Vec<_>>(),
            ["er", "dup"]
        );
        let taken: HashSet<String> = ["er".to_string()].into();
        let m = rank_matches(&g, &apps, &taken);
        assert_eq!(m.len(), 1);
        assert_eq!(m[0].id, "dup");
        assert!(is_system_app("Desktop"));
        assert!(is_system_app("Windows Desktop"));
        assert!(is_system_app("Restart Computer"));
        assert!(is_system_app("Remote Input"));
        assert!(is_system_app(" remote monitor "));
        assert!(!is_system_app("Elden Ring"));
    }

    #[test]
    fn imported_apollo_links_do_not_count_as_taken() {
        use crate::links::{AppLink, SyncedFields};
        use crate::profile::{LandscapeSettings, Orientation};
        let mk = |uuid: &str, key: &str| AppLink {
            art: Default::default(),
            art_auto: Default::default(),
            crops: Default::default(),
            focus: None,
            logo_style: None,
            apollo_uuid: uuid.into(),
            game_key: key.into(),
            title: "T".into(),
            display_name: None,
            sgdb_game_id: None,
            orientation: Orientation::Landscape,
            landscape: LandscapeSettings {
                virtual_display: false,
                scale_factor: 100,
            },
            last_synced: SyncedFields::default(),
        };
        let links = [mk("er", "apollo:er"), mk("sek", "https://x/sekiro/")];
        let taken = taken_uuids(&links);
        assert!(!taken.contains("er"));
        assert!(taken.contains("sek"));
        let g = game("Elden Ring", None, None);
        let m = rank_matches(&g, &host_apps(), &taken);
        assert_eq!(m[0].id, "er");
    }

    #[test]
    fn only_a_single_same_program_match_is_confident() {
        let g = game(
            "Elden Ring",
            Some(r"D:\Games\ELDEN RING\Game\eldenring.exe"),
            None,
        );
        let m = rank_matches(&g, &host_apps(), &none());
        assert_eq!(confident_match(&m).map(|m| m.id.as_str()), Some("er"));
        // Name only: not confident.
        let by_name = rank_matches(
            &game("Black Myth - Wukong", None, None),
            &host_apps(),
            &none(),
        );
        assert!(confident_match(&by_name).is_none());
        // Two apps run the same program: ambiguous.
        let mut apps = host_apps();
        apps.push(app(
            "er2",
            "Elden Ring Copy",
            r"D:\Games\ELDEN RING\Game\eldenring.exe",
            r"D:\Games\ELDEN RING\Game",
        ));
        let m = rank_matches(&g, &apps, &none());
        assert!(confident_match(&m).is_none());
        assert!(confident_match(&[]).is_none());
    }

    #[test]
    fn an_unknown_game_matches_nothing() {
        let g = game("Palworld", None, None);
        assert!(rank_matches(&g, &[], &none()).is_empty());
        let g = game("Hades", None, None);
        assert!(rank_matches(&g, &host_apps(), &none()).is_empty());
    }

    #[test]
    fn matching_works_for_any_games_root() {
        let apps = vec![
            app(
                "sek",
                "Sekiro",
                r"G:\Spiele\Sekiro\sekiro.exe",
                r"G:\Spiele\Sekiro",
            ),
            app(
                "er",
                "Elden Ring",
                r"G:\Spiele\ELDEN RING\Game\eldenring.exe",
                r"G:\Spiele\ELDEN RING\Game",
            ),
        ];
        let by_program = game("Anything", Some(r"G:/spiele/sekiro/sekiro.exe"), None);
        let m = rank_matches(&by_program, &apps, &none());
        assert_eq!(
            (m[0].id.as_str(), m[0].reason.as_str()),
            ("sek", "same program")
        );
        let by_folder = game("Zzz", Some(r"G:\Spiele\ELDEN RING\Game\launcher.exe"), None);
        let m = rank_matches(&by_folder, &apps, &none());
        assert_eq!(
            (m[0].id.as_str(), m[0].reason.as_str()),
            ("er", "same folder")
        );
    }
}
