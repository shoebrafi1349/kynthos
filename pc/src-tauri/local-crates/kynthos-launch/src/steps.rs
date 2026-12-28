//! "Before and after playing": the steps kept per game, the rules for changing them, and running one.
//!
//! Security: steps are only ever made or changed on the PC itself (Tauri commands). Programs are started
//! directly with separate arguments, never through a shell. Apps are asked to close, and one that still shows a
//! window is never forced (only one left running near the clock is). Kynthos, the streaming host, Windows' own parts and system programs can never be closed.

use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};
use std::time::Duration;

pub const DEFAULT_LIMIT_S: u32 = 30;
pub const MAX_LIMIT_S: u32 = 600;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, specta::Type)]
pub struct App {
    pub name: String,
    pub path: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, specta::Type)]
#[serde(tag = "kind", rename_all = "lowercase")]
pub enum Action {
    Close {
        app: App,
    },
    Open {
        app: App,
    },
    /// The "open it again afterwards" half of a close step.
    Reopen {
        app: App,
    },
    /// Back up saves after playing (before playing it is the game's own switch).
    Backup,
    Command {
        program: String,
        #[serde(default)]
        args: String,
        wait: bool,
        limit_s: u32,
    },
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, specta::Type)]
pub struct Step {
    pub id: u32,
    pub on: bool,
    /// Ties a close step to its reopen step.
    pub pair: Option<u32>,
    pub action: Action,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, specta::Type)]
#[serde(rename_all = "lowercase")]
pub enum Phase {
    Before,
    After,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Steps {
    #[serde(default)]
    pub next_id: u32,
    #[serde(default)]
    pub before: Vec<Step>,
    #[serde(default)]
    pub after: Vec<Step>,
    /// Steps that did not work the last time they ran.
    #[serde(default)]
    pub failed: Vec<u32>,
}

impl App {
    /// The name to show. Older versions kept a shortcut's file name ("Steam.lnk").
    fn title(&self) -> &str {
        self.name.strip_suffix(".lnk").unwrap_or(&self.name)
    }
}

impl Step {
    /// The app this step opens or closes.
    pub fn app(&self) -> Option<&App> {
        match &self.action {
            Action::Close { app } | Action::Open { app } | Action::Reopen { app } => Some(app),
            Action::Backup | Action::Command { .. } => None,
        }
    }

    /// The words on the page.
    pub fn name(&self) -> String {
        match &self.action {
            Action::Close { app } => format!("Close {}", app.title()),
            Action::Open { app } => format!("Open {}", app.title()),
            Action::Reopen { app } => format!("Open {} again", app.title()),
            Action::Backup => "Back up saves".into(),
            Action::Command { program, .. } => format!(
                "Run my own command: {}",
                program.rsplit(['\\', '/']).next().unwrap_or(program)
            ),
        }
    }

    pub fn detail(&self, phase: Phase) -> String {
        match &self.action {
            Action::Close { .. } if self.pair.is_some() => "Opens again after you stop".into(),
            Action::Close { .. } if phase == Phase::After => "After the game closes".into(),
            Action::Close { .. } => "Stays closed".into(),
            Action::Open { .. } if phase == Phase::Before => "Before the game starts".into(),
            Action::Open { .. } => "After the game closes".into(),
            Action::Reopen { app } => format!("Added with \u{201c}Close {}\u{201d}", app.title()),
            Action::Backup => "Copies the save folder".into(),
            Action::Command {
                wait: true,
                limit_s,
                ..
            } => format!("Waits up to {limit_s} s"),
            Action::Command { .. } => "Does not wait".into(),
        }
    }
}

impl Steps {
    pub fn list(&self, phase: Phase) -> &[Step] {
        match phase {
            Phase::Before => &self.before,
            Phase::After => &self.after,
        }
    }

    fn list_mut(&mut self, phase: Phase) -> &mut Vec<Step> {
        match phase {
            Phase::Before => &mut self.before,
            Phase::After => &mut self.after,
        }
    }

    pub fn any_on(&self) -> bool {
        self.before.iter().chain(&self.after).any(|s| s.on)
    }

    fn take_id(&mut self) -> u32 {
        self.next_id += 1;
        self.next_id
    }

    /// Adds a step at the end of `phase`. A close step with `reopen` also adds the step that opens it again.
    pub fn add(&mut self, phase: Phase, action: Action, reopen: bool) -> Result<(), String> {
        let action = check(phase, action)?;
        let id = self.take_id();
        let again = match (&action, reopen) {
            (Action::Close { app }, true) => Some(app.clone()),
            _ => None,
        };
        let pair = again.is_some().then_some(id);
        self.list_mut(phase).push(Step {
            id,
            on: true,
            pair,
            action,
        });
        if let Some(app) = again {
            let other = self.take_id();
            self.after.push(Step {
                id: other,
                on: true,
                pair,
                action: Action::Reopen { app },
            });
        }
        Ok(())
    }

    /// Removes a step. Removing a close step takes its reopen step with it.
    pub fn remove(&mut self, id: u32) {
        let pair = self.before.iter().find(|s| s.id == id).and_then(|s| s.pair);
        self.before.retain(|s| s.id != id);
        self.after
            .retain(|s| s.id != id && (pair.is_none() || s.pair != pair));
        // A removed reopen step leaves its close step staying closed.
        for s in &mut self.before {
            if let Some(p) = s.pair
                && !self.after.iter().any(|a| a.pair == Some(p))
            {
                s.pair = None;
            }
        }
        self.failed.retain(|f| *f != id);
    }

    /// Switches a step on or off. A close step switches its reopen step with it.
    pub fn set_on(&mut self, id: u32, on: bool) {
        let pair = self.before.iter().find(|s| s.id == id).and_then(|s| s.pair);
        for s in &mut self.before {
            if s.id == id {
                s.on = on;
            }
        }
        for s in &mut self.after {
            if s.id == id || (pair.is_some() && s.pair == pair) {
                s.on = on;
            }
        }
    }

    pub fn move_step(&mut self, id: u32, up: bool) {
        for phase in [Phase::Before, Phase::After] {
            let list = self.list_mut(phase);
            let Some(i) = list.iter().position(|s| s.id == id) else {
                continue;
            };
            let j = if up {
                i.checked_sub(1)
            } else {
                Some(i + 1).filter(|j| *j < list.len())
            };
            if let Some(j) = j {
                list.swap(i, j);
            }
        }
    }
}

/// Whether a new step is allowed, with its values tidied.
fn check(phase: Phase, action: Action) -> Result<Action, String> {
    match action {
        Action::Close { ref app } => {
            if is_protected(Path::new(&app.path), &protected_here()) {
                return Err(format!(
                    "{} is part of Windows, Kynthos or the streaming host, so it cannot be closed.",
                    app.name
                ));
            }
            a_program(&app.path)?;
            Ok(action)
        }
        Action::Open { ref app } => {
            a_program(&app.path)?;
            Ok(action)
        }
        Action::Reopen { .. } => Err("That step comes with \"Close an app\".".into()),
        Action::Backup if phase == Phase::Before => {
            Err("Before the game, use the \"Back up saves first\" switch.".into())
        }
        Action::Backup => Ok(action),
        Action::Command {
            program,
            args,
            wait,
            limit_s,
        } => {
            let program = program.trim().trim_matches('"').to_string();
            check_command(&program, &args)?;
            Ok(Action::Command {
                program,
                args: args.trim().to_string(),
                wait,
                limit_s: limit_s.clamp(1, MAX_LIMIT_S),
            })
        }
    }
}

/// An app to open or close is a program itself: a shortcut is followed when it is picked.
fn a_program(path: &str) -> Result<(), String> {
    absolute(path)?;
    if path.to_ascii_lowercase().ends_with(".exe") {
        Ok(())
    } else {
        Err("Choose a program: a file ending in .exe.".into())
    }
}

fn absolute(path: &str) -> Result<(), String> {
    let b = path.as_bytes();
    let drive = b.len() > 3 && b[0].is_ascii_alphabetic() && b[1] == b':';
    if drive || path.starts_with(r"\\") {
        Ok(())
    } else {
        Err("Choose a program first.".into())
    }
}

/// A batch file is run by Windows' command interpreter, which reads these characters as orders.
const BATCH_UNSAFE: &[char] = &['&', '|', '<', '>', '^', '%', '!', '"', '(', ')'];

pub fn check_command(program: &str, args: &str) -> Result<(), String> {
    if program.trim().is_empty() {
        return Err("Choose a program first.".into());
    }
    absolute(program)?;
    let lower = program.to_ascii_lowercase();
    let batch = lower.ends_with(".bat") || lower.ends_with(".cmd");
    if !batch && !lower.ends_with(".exe") {
        return Err("Choose a program: a file ending in .exe, .bat or .cmd.".into());
    }
    if args.chars().any(char::is_control) {
        return Err("The extra words must be on one line.".into());
    }
    if batch
        && (split_args(args).iter().any(|a| a.contains(BATCH_UNSAFE))
            || program.contains(['&', '^', '%', '!']))
    {
        return Err(
            "A .bat or .cmd file cannot be given words containing & | < > ^ % ! ( ) or quotes."
                .into(),
        );
    }
    Ok(())
}

/// The extra words as separate arguments: spaces split, double quotes keep words together, `\"` is a quote.
pub fn split_args(raw: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut word = String::new();
    let mut started = false;
    let mut quoted = false;
    let mut chars = raw.chars().peekable();
    while let Some(c) = chars.next() {
        match c {
            '\\' if chars.peek() == Some(&'"') => {
                chars.next();
                word.push('"');
                started = true;
            }
            '"' => {
                quoted = !quoted;
                started = true;
            }
            c if c.is_whitespace() && !quoted => {
                if started {
                    out.push(std::mem::take(&mut word));
                    started = false;
                }
            }
            c => {
                word.push(c);
                started = true;
            }
        }
    }
    if started {
        out.push(word);
    }
    out
}

/// What never gets closed.
#[derive(Debug, Clone, Default)]
pub struct Protected {
    pub windows_dir: String,
    /// Kynthos's own program.
    pub own: Option<PathBuf>,
}

pub fn protected_here() -> Protected {
    Protected {
        windows_dir: std::env::var("SystemRoot").unwrap_or_else(|_| r"C:\Windows".into()),
        own: std::env::current_exe().ok(),
    }
}

const PROTECTED_PROGRAMS: &[&str] = &[
    "kynthos.exe",
    "fit-launcher.exe",
    "sunshine.exe",
    "sunshinesvc.exe",
    "apollo.exe",
    "vibepollo.exe",
    "explorer.exe",
    "dwm.exe",
    "csrss.exe",
    "winlogon.exe",
    "services.exe",
    "lsass.exe",
    "svchost.exe",
    "sihost.exe",
    "taskmgr.exe",
    "ctfmon.exe",
    "shellexperiencehost.exe",
    "startmenuexperiencehost.exe",
    "searchhost.exe",
    "textinputhost.exe",
    "applicationframehost.exe",
    "lockapp.exe",
    "shellhost.exe",
    "widgets.exe",
    "securityhealthsystray.exe",
];

pub fn is_protected(path: &Path, p: &Protected) -> bool {
    let norm = |s: &str| s.replace('/', "\\").to_ascii_lowercase();
    let path_s = norm(&path.to_string_lossy());
    let name = path_s.rsplit('\\').next().unwrap_or_default();
    let windows = norm(&p.windows_dir);
    PROTECTED_PROGRAMS.contains(&name)
        || (!windows.is_empty() && path_s.starts_with(&format!("{windows}\\")))
        || p.own
            .as_ref()
            .is_some_and(|o| norm(&o.to_string_lossy()) == path_s)
        // The streaming host's own folder, whatever its helpers are called.
        || ["\\apollo\\", "\\sunshine\\", "\\vibepollo\\"]
            .iter()
            .any(|f| path_s.contains(&format!("\\program files{f}")))
}

/// What running a step needs from the PC.
pub trait Apps: Send + Sync {
    fn is_running(&self, path: &Path) -> bool;
    /// Asks the app to close and waits. An error says it did not close.
    fn close(&self, path: &Path, name: &str) -> Result<(), String>;
    fn open(&self, path: &Path) -> Result<(), String>;
    /// Starts a program; with `wait`, waits that long for it to finish.
    fn run(&self, program: &Path, args: &[String], wait: Option<Duration>) -> Result<(), String>;
    /// Whether any program inside one of these folders runs (the game).
    fn any_running_in(&self, folders: &[PathBuf]) -> bool;
}

#[cfg(test)]
mod tests {
    use super::*;

    fn app(name: &str) -> App {
        App {
            name: name.into(),
            path: format!(r"C:\Users\Example\AppData\Local\{name}\{name}.exe"),
        }
    }

    #[test]
    fn closing_with_open_again_makes_a_linked_pair() {
        let mut s = Steps::default();
        s.add(Phase::Before, Action::Close { app: app("Chat") }, true)
            .unwrap();
        assert_eq!(s.after[0].name(), "Open Chat again");
        assert_eq!(s.after[0].pair, s.before[0].pair);
        let id = s.before[0].id;
        s.set_on(id, false);
        assert!(!s.after[0].on && !s.any_on());
        s.remove(id);
        assert!(s.before.is_empty() && s.after.is_empty());
    }

    #[test]
    fn removing_only_the_reopen_step_leaves_the_app_closed() {
        let mut s = Steps::default();
        s.add(Phase::Before, Action::Close { app: app("Chat") }, true)
            .unwrap();
        s.remove(s.after[0].id);
        assert_eq!(s.before[0].detail(Phase::Before), "Stays closed");
    }

    #[test]
    fn an_app_step_needs_the_program_itself() {
        let mut s = Steps::default();
        let shortcut = App {
            name: "Steam.lnk".into(),
            path: r"C:\Users\Example\Desktop\Steam.lnk".into(),
        };
        let step = Step {
            id: 1,
            on: true,
            pair: None,
            action: Action::Open {
                app: shortcut.clone(),
            },
        };
        assert_eq!(step.name(), "Open Steam");
        assert!(
            s.add(Phase::Before, Action::Open { app: shortcut }, false)
                .is_err()
        );
        s.add(Phase::After, Action::Close { app: app("Chat") }, false)
            .unwrap();
        assert_eq!(s.after[0].detail(Phase::After), "After the game closes");
    }

    #[test]
    fn steps_move_within_their_list() {
        let mut s = Steps::default();
        for n in ["A", "B"] {
            s.add(Phase::Before, Action::Open { app: app(n) }, false)
                .unwrap();
        }
        let second = s.before[1].id;
        s.move_step(second, true);
        assert_eq!(s.before[0].name(), "Open B");
        s.move_step(second, true);
        assert_eq!(s.before[0].name(), "Open B");
    }

    #[test]
    fn kynthos_the_host_windows_and_the_shell_are_never_closed() {
        let p = Protected {
            windows_dir: r"C:\Windows".into(),
            own: Some(r"C:\Software\Kynthos\Kynthos.exe".into()),
        };
        for path in [
            r"C:\Software\Kynthos\Kynthos.exe",
            r"C:\Program Files\Apollo\sunshine.exe",
            r"C:\Program Files\Apollo\tools\helper.exe",
            r"c:\windows\system32\anything.exe",
            r"C:\Windows\explorer.exe",
        ] {
            assert!(is_protected(Path::new(path), &p), "{path}");
        }
        assert!(!is_protected(
            Path::new(r"C:\Users\Example\AppData\Local\Chat\Chat.exe"),
            &p
        ));
        let mut s = Steps::default();
        let host = App {
            name: "Host".into(),
            path: r"C:\Program Files\Apollo\sunshine.exe".into(),
        };
        assert!(
            s.add(Phase::Before, Action::Close { app: host }, true)
                .is_err()
        );
        assert!(s.before.is_empty() && s.after.is_empty());
    }

    #[test]
    fn extra_words_become_separate_arguments() {
        assert_eq!(
            split_args(r#"--level 3 "two words" say\"hi """#),
            vec!["--level", "3", "two words", "say\"hi", ""]
        );
        assert!(split_args("   ").is_empty());
    }

    #[test]
    fn only_programs_are_run_and_batch_files_get_no_shell_characters() {
        assert!(check_command(r"C:\t\a.exe", "x & y").is_ok());
        assert!(check_command(r"C:\t\a.bat", "fast 2").is_ok());
        for (p, a) in [
            ("", ""),
            ("a.exe", ""),
            (r"C:\t\a.ps1", ""),
            (r"C:\t\a.bat", "x & del y"),
            (r"C:\t\a.cmd", "%PATH%"),
        ] {
            assert!(check_command(p, a).is_err(), "{p} {a}");
        }
    }

    #[test]
    fn backup_is_an_after_step_and_a_command_limit_is_bounded() {
        let mut s = Steps::default();
        assert!(s.add(Phase::Before, Action::Backup, false).is_err());
        s.add(Phase::After, Action::Backup, false).unwrap();
        s.add(
            Phase::Before,
            Action::Command {
                program: r#""C:\t\fan.bat""#.into(),
                args: String::new(),
                wait: true,
                limit_s: 100_000,
            },
            false,
        )
        .unwrap();
        assert_eq!(s.before[0].name(), "Run my own command: fan.bat");
        assert_eq!(s.before[0].detail(Phase::Before), "Waits up to 600 s");
    }
}
