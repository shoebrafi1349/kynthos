//! What starting a game means, worked out from its catalog record before anything runs. Pure: no files touched.

use crate::LaunchError;
use kynthos_catalog::command::{join_command, unquote};
use kynthos_catalog::{GameId, GameRecord, Kind};
use std::path::{Path, PathBuf};

/// Everything needed to start one game and to recognise its processes afterwards.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LaunchPlan {
    pub game_id: GameId,
    pub title: String,
    /// The program Windows starts (the emulator, for an emulator game).
    pub program: PathBuf,
    /// The arguments after the program, exactly as stored (the emulator's, then the quoted game file).
    pub arguments: String,
    /// The full command line: the program quoted, then the arguments.
    pub command_line: String,
    pub working_folder: PathBuf,
    pub run_as_admin: bool,
    /// Folders whose running programs count as this game. A launcher that hands over to the real game (me3,
    /// Steam restarting a game through itself) is followed by looking here once its own processes are gone.
    pub watch_folders: Vec<PathBuf>,
    /// The save to back up before starting, when the game asks for it.
    pub save_backup: Option<PathBuf>,
}

/// Works out how to start `rec`. Refuses apps (the desktop is streamed, not started) and games with nothing to
/// start yet.
pub fn plan(rec: &GameRecord) -> Result<LaunchPlan, LaunchError> {
    if rec.kind == Kind::App {
        return Err(LaunchError::NotAGame(rec.title.clone()));
    }
    let install = &rec.install;
    let (program, arguments) = match (&install.emulator, &install.program) {
        (Some(emu), _) => {
            let game_file = unquote(&emu.game_file);
            let args = format!("{} \"{game_file}\"", emu.arguments.trim());
            (unquote(&emu.program), args.trim().to_string())
        }
        (None, Some(p)) => (unquote(p), install.arguments.trim().to_string()),
        (None, None) => return Err(LaunchError::NothingToStart(rec.title.clone())),
    };
    if program.is_empty() {
        return Err(LaunchError::NothingToStart(rec.title.clone()));
    }
    let program = PathBuf::from(program);
    let working_folder = install
        .working_folder
        .as_deref()
        .map(unquote)
        .filter(|w| !w.is_empty())
        .map(PathBuf::from)
        .or_else(|| program.parent().map(Path::to_path_buf))
        .unwrap_or_default();

    let mut watch = Vec::new();
    let mut add = |p: Option<PathBuf>| {
        if let Some(p) = p
            && !too_broad(&p)
            && !watch.iter().any(|w: &PathBuf| same_path(w, &p))
        {
            watch.push(p);
        }
    };
    let folder = install
        .folder
        .as_deref()
        .map(unquote)
        .filter(|f| !f.is_empty());
    // The program's own folder only when the game has no folder of its own: a game started through a store
    // client (steam.exe -applaunch) must not watch the whole store.
    match folder {
        Some(f) => add(Some(PathBuf::from(f))),
        None => add(program.parent().map(Path::to_path_buf)),
    }
    for exe in programs_in(&arguments) {
        add(exe.parent().map(Path::to_path_buf));
    }
    if let Some(emu) = &install.emulator {
        add(PathBuf::from(unquote(&emu.game_file))
            .parent()
            .map(Path::to_path_buf));
    }

    let save_backup = install
        .save_folder
        .as_deref()
        .map(unquote)
        .filter(|s| install.backup_saves_first && !s.is_empty())
        .map(PathBuf::from);

    Ok(LaunchPlan {
        game_id: rec.id.clone(),
        title: rec.title.clone(),
        command_line: join_command(&program.to_string_lossy(), &arguments),
        program,
        arguments,
        working_folder,
        run_as_admin: install.run_as_admin,
        watch_folders: watch,
        save_backup,
    })
}

/// Full paths to programs named inside the arguments (`--exe "D:\Games\ELDEN RING\Game\eldenring.exe"`).
fn programs_in(arguments: &str) -> Vec<PathBuf> {
    arguments
        .split('"')
        .flat_map(|part| part.split_whitespace().chain(std::iter::once(part.trim())))
        .filter(|s| {
            let lower = s.to_ascii_lowercase();
            lower.ends_with(".exe") && is_absolute_windows(s)
        })
        .map(PathBuf::from)
        .collect()
}

fn is_absolute_windows(s: &str) -> bool {
    let b = s.as_bytes();
    b.len() > 3 && b[0].is_ascii_alphabetic() && b[1] == b':' && (b[2] == b'\\' || b[2] == b'/')
}

/// Folders too wide to mean one game: a drive root, Windows itself, or the top of Program Files or the user
/// folders. Watching one would count unrelated programs as the game.
fn too_broad(p: &Path) -> bool {
    let s = p.to_string_lossy().replace('/', "\\").to_ascii_lowercase();
    let s = s.trim_end_matches('\\');
    if !is_absolute_windows(&format!("{s}\\")) {
        return true;
    }
    let parts: Vec<&str> = s.split('\\').filter(|x| !x.is_empty()).collect();
    if parts.len() < 2 {
        return true;
    }
    match parts[1] {
        "windows" => true,
        "program files" | "program files (x86)" | "programdata" => parts.len() < 3,
        // C:\Users\<name>\AppData\<Local|Roaming>\<app>; Local\Programs is a shared root too.
        "users" if parts.get(3) == Some(&"appdata") => {
            parts.len() < 6 || (parts.len() == 6 && parts[5] == "programs")
        }
        "users" => parts.len() < 4,
        _ => false,
    }
}

/// Windows paths compare without case and without a trailing separator.
pub(crate) fn same_path(a: &Path, b: &Path) -> bool {
    norm(a) == norm(b)
}

pub(crate) fn norm(p: &Path) -> String {
    p.to_string_lossy()
        .replace('/', "\\")
        .trim_end_matches('\\')
        .to_lowercase()
}

/// Whether `file` is inside `folder` (or is the folder).
pub(crate) fn inside(file: &Path, folder: &Path) -> bool {
    let f = norm(file);
    let d = norm(folder);
    f == d || f.starts_with(&format!("{d}\\"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::Utc;
    use kynthos_catalog::{Emulator, Source};

    fn game(program: &str, args: &str) -> GameRecord {
        let mut r = GameRecord::draft("Elden Ring", Kind::Game, Source::Host, Utc::now());
        r.install.program = Some(program.into());
        r.install.arguments = args.into();
        r
    }

    #[test]
    fn a_plain_game_starts_in_its_own_folder() {
        let p = plan(&game(r"D:\Games\God of War\GoW.exe", "")).unwrap();
        assert_eq!(p.command_line, r#""D:\Games\God of War\GoW.exe""#);
        assert_eq!(p.working_folder, PathBuf::from(r"D:\Games\God of War"));
        assert_eq!(p.watch_folders, vec![PathBuf::from(r"D:\Games\God of War")]);
    }

    #[test]
    fn a_launcher_is_followed_to_the_game_it_names() {
        let p = plan(&game(
            r"C:\Users\Example\AppData\Local\Programs\garyttierney\me3\bin\me3.exe",
            r#"launch -g eldenring -p eldenring-default --exe "D:\Games\ELDEN RING\Game\eldenring.exe""#,
        ))
        .unwrap();
        assert!(p.command_line.starts_with(
            r#""C:\Users\Example\AppData\Local\Programs\garyttierney\me3\bin\me3.exe" launch"#
        ));
        assert!(
            p.watch_folders
                .contains(&PathBuf::from(r"D:\Games\ELDEN RING\Game"))
        );
        assert!(p.watch_folders.contains(&PathBuf::from(
            r"C:\Users\Example\AppData\Local\Programs\garyttierney\me3\bin"
        )));
    }

    #[test]
    fn the_stored_working_folder_wins_and_loses_its_quotes() {
        let mut r = game(
            r"D:\Games\ERRv2.2.9.6\internals\launcher\ReforgedLauncher.exe",
            "--alt-save-profile-1",
        );
        r.install.working_folder = Some(r#""D:\Games\ERRv2.2.9.6""#.into());
        let p = plan(&r).unwrap();
        assert_eq!(p.working_folder, PathBuf::from(r"D:\Games\ERRv2.2.9.6"));
        assert!(p.command_line.ends_with(" --alt-save-profile-1"));
    }

    #[test]
    fn an_emulator_game_passes_the_game_file_quoted() {
        let mut r = game("", "");
        r.install.program = None;
        r.install.emulator = Some(Emulator {
            program: r"D:\Emulators\Ryujinx\Ryujinx.exe".into(),
            game_file: r"D:\Roms\Switch\Tears of the Kingdom.nsp".into(),
            arguments: "--fullscreen".into(),
        });
        let p = plan(&r).unwrap();
        assert_eq!(
            p.program,
            PathBuf::from(r"D:\Emulators\Ryujinx\Ryujinx.exe")
        );
        assert_eq!(
            p.arguments,
            r#"--fullscreen "D:\Roms\Switch\Tears of the Kingdom.nsp""#
        );
        assert!(p.watch_folders.contains(&PathBuf::from(r"D:\Roms\Switch")));
    }

    #[test]
    fn apps_and_games_without_a_program_are_refused() {
        let mut desk = game(r"C:\Windows\System32\PING.EXE", "-t 127.0.0.1");
        desk.kind = Kind::App;
        assert!(matches!(plan(&desk), Err(LaunchError::NotAGame(_))));
        let mut empty = game("", "");
        empty.install.program = None;
        assert!(matches!(plan(&empty), Err(LaunchError::NothingToStart(_))));
        assert!(matches!(
            plan(&game("  ", "")),
            Err(LaunchError::NothingToStart(_))
        ));
    }

    #[test]
    fn a_store_client_start_watches_the_game_folder_not_the_store() {
        let mut r = game(
            r"C:\Program Files (x86)\Steam\steam.exe",
            "-applaunch 250900",
        );
        r.install.folder =
            Some(r"D:\SteamLibrary\steamapps\common\The Binding of Isaac Rebirth".into());
        let p = plan(&r).unwrap();
        assert_eq!(
            p.watch_folders,
            vec![PathBuf::from(
                r"D:\SteamLibrary\steamapps\common\The Binding of Isaac Rebirth"
            )]
        );
    }

    #[test]
    fn wide_folders_are_never_watched() {
        for p in [
            r"D:\",
            r"C:\Windows\System32",
            r"C:\Program Files",
            r"C:\Users\Example",
            r"C:\Users\Example\AppData\Roaming",
            r"C:\Users\Example\AppData\Local\Programs",
            "relative\\path",
        ] {
            assert!(too_broad(Path::new(p)), "{p}");
        }
        for p in [
            r"D:\Games",
            r"C:\Program Files\Epic Games\Fortnite",
            r"C:\Users\Example\AppData\Roaming\Crystal-Launcher",
        ] {
            assert!(!too_broad(Path::new(p)), "{p}");
        }
    }

    #[test]
    fn the_save_is_backed_up_only_when_asked() {
        let mut r = game(r"D:\Games\Sekiro\sekiro.exe", "");
        r.install.save_folder = Some(r"C:\Users\Example\AppData\Roaming\Sekiro".into());
        assert_eq!(plan(&r).unwrap().save_backup, None);
        r.install.backup_saves_first = true;
        assert_eq!(
            plan(&r).unwrap().save_backup,
            Some(PathBuf::from(r"C:\Users\Example\AppData\Roaming\Sekiro"))
        );
    }

    #[test]
    fn paths_compare_without_case_or_trailing_slash() {
        assert!(inside(
            Path::new(r"d:\games\gow\GoW.exe"),
            Path::new(r"D:\Games\GoW\")
        ));
        assert!(!inside(
            Path::new(r"D:\Games\GoW2\x.exe"),
            Path::new(r"D:\Games\GoW")
        ));
    }
}
