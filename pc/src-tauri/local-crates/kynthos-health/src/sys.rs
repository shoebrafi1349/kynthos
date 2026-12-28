//! Thin system layer: run a command, run it elevated (UAC), find our data folder.
//! Everything that touches the PC goes through the two traits so tests use fakes.

use std::io;
use std::path::PathBuf;
use std::process::Command;

pub const CREATE_NO_WINDOW: u32 = 0x0800_0000;
/// Exit code Windows uses when the person says no to the UAC prompt.
pub const EXIT_UAC_CANCELLED: i32 = 1223;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CmdOutput {
    pub code: i32,
    pub stdout: String,
    pub stderr: String,
}

pub trait CommandRunner: Send + Sync {
    fn run(&self, program: &str, args: &[String]) -> io::Result<CmdOutput>;
}

/// Runs a program elevated through a UAC prompt and waits for its exit code.
/// (WP-A's `kynthos-setup` may offer the same; this local trait keeps WP-C independent.)
pub trait Elevator: Send + Sync {
    fn run_elevated(&self, program: &str, args: &[String]) -> io::Result<i32>;
}

pub struct SystemRunner;

pub fn hidden_command(program: &str) -> Command {
    #[allow(unused_mut)]
    let mut cmd = Command::new(program);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    cmd
}

impl CommandRunner for SystemRunner {
    fn run(&self, program: &str, args: &[String]) -> io::Result<CmdOutput> {
        let out = hidden_command(&system_program(program))
            .current_dir(kynthos_setup::elevate::system32_dir())
            .args(args)
            .output()?;
        Ok(CmdOutput {
            code: out.status.code().unwrap_or(-1),
            stdout: String::from_utf8_lossy(&out.stdout).into_owned(),
            stderr: String::from_utf8_lossy(&out.stderr).into_owned(),
        })
    }
}

/// One argument as the Windows command line wants it.
pub fn quote_arg(arg: &str) -> String {
    if !arg.is_empty() && !arg.contains([' ', '\t', '"']) {
        return arg.to_string();
    }
    let mut out = String::from("\"");
    let mut backslashes = 0;
    for c in arg.chars() {
        match c {
            '\\' => backslashes += 1,
            '"' => {
                out.push_str(&"\\".repeat(backslashes * 2 + 1));
                out.push('"');
                backslashes = 0;
            }
            _ => {
                out.push_str(&"\\".repeat(backslashes));
                out.push(c);
                backslashes = 0;
            }
        }
    }
    out.push_str(&"\\".repeat(backslashes * 2));
    out.push('"');
    out
}

/// A PowerShell single-quoted literal. PowerShell treats the curly quotes U+2018 to U+201B like
/// the plain one, so every one of them is doubled; control characters are dropped (a path or a
/// name never has them), so nothing can end the literal early or add a command.
pub fn ps_quote(text: &str) -> String {
    let mut out = String::with_capacity(text.len() + 2);
    out.push('\'');
    for c in text.chars() {
        match c {
            '\'' | '\u{2018}' | '\u{2019}' | '\u{201A}' | '\u{201B}' => {
                out.push(c);
                out.push(c);
            }
            c if c.is_control() || matches!(c, '\u{2028}' | '\u{2029}') => {}
            c => out.push(c),
        }
    }
    out.push('\'');
    out
}

/// A program name resolved to `System32` (so a planted `cmd.exe` or `sc.exe` next to Kynthos or
/// in the current folder is never picked). Names that already have a folder are left alone.
pub fn system_program(program: &str) -> String {
    if program.contains(['\\', '/', ':']) {
        return program.to_string();
    }
    if program.eq_ignore_ascii_case("powershell.exe") || program.eq_ignore_ascii_case("powershell")
    {
        return kynthos_setup::elevate::powershell_exe();
    }
    kynthos_setup::elevate::system32_dir()
        .join(program)
        .to_string_lossy()
        .into_owned()
}

/// The PowerShell script that runs `program args` through UAC and exits with its code
/// (1223 when the person cancels).
pub fn elevation_script(program: &str, args: &[String]) -> String {
    let joined = args
        .iter()
        .map(|a| quote_arg(a))
        .collect::<Vec<_>>()
        .join(" ");
    let arg_part = if joined.is_empty() {
        String::new()
    } else {
        format!(" -ArgumentList {}", ps_quote(&joined))
    };
    format!(
        "try {{ $p = Start-Process -FilePath {}{} -Verb RunAs -Wait -PassThru -WindowStyle Hidden; exit $p.ExitCode }} catch {{ exit {} }}",
        ps_quote(&system_program(program)),
        arg_part,
        EXIT_UAC_CANCELLED
    )
}

pub struct UacElevator;

impl Elevator for UacElevator {
    fn run_elevated(&self, program: &str, args: &[String]) -> io::Result<i32> {
        let script = elevation_script(program, args);
        let out = hidden_command(&kynthos_setup::elevate::powershell_exe())
            .current_dir(kynthos_setup::elevate::system32_dir())
            .args(["-NoProfile", "-NonInteractive", "-Command", &script])
            .output()?;
        Ok(out.status.code().unwrap_or(-1))
    }
}

/// `%APPDATA%\app.kynthos.pc`, or `KYNTHOS_SETUP_DATA_DIR` when set (tests, fake mode;
/// a release build ignores the variable).
pub fn data_dir() -> PathBuf {
    if kynthos_setup::dirs::test_env_allowed()
        && let Ok(dir) = std::env::var("KYNTHOS_SETUP_DATA_DIR")
        && !dir.is_empty()
    {
        return PathBuf::from(dir);
    }
    let base = std::env::var("APPDATA").unwrap_or_else(|_| ".".into());
    PathBuf::from(base).join(kynthos_paths::app_id())
}

pub fn health_dir() -> PathBuf {
    data_dir().join("health")
}

/// Writes `bytes` to a `.new` sibling, then swaps it in.
pub fn write_atomic(path: &std::path::Path, bytes: &[u8]) -> io::Result<()> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let tmp = path.with_extension("json.new");
    std::fs::write(&tmp, bytes)?;
    std::fs::rename(&tmp, path)
}

#[cfg(test)]
pub mod fakes {
    use super::*;
    use std::sync::Mutex;

    /// Records every call and answers from a queue (then with `default_code`).
    pub struct FakeRunner {
        pub calls: Mutex<Vec<String>>,
        pub answers: Mutex<Vec<io::Result<CmdOutput>>>,
    }

    impl FakeRunner {
        pub fn new(answers: Vec<io::Result<CmdOutput>>) -> Self {
            Self {
                calls: Mutex::new(vec![]),
                answers: Mutex::new(answers),
            }
        }
        pub fn ok(stdout: &str) -> io::Result<CmdOutput> {
            Ok(CmdOutput {
                code: 0,
                stdout: stdout.into(),
                stderr: String::new(),
            })
        }
        pub fn code(code: i32, stdout: &str) -> io::Result<CmdOutput> {
            Ok(CmdOutput {
                code,
                stdout: stdout.into(),
                stderr: String::new(),
            })
        }
    }

    impl CommandRunner for FakeRunner {
        fn run(&self, program: &str, args: &[String]) -> io::Result<CmdOutput> {
            self.calls
                .lock()
                .unwrap()
                .push(format!("{program} {}", args.join(" ")));
            let mut answers = self.answers.lock().unwrap();
            if answers.is_empty() {
                return FakeRunner::ok("");
            }
            answers.remove(0)
        }
    }

    pub struct FakeElevator {
        pub calls: Mutex<Vec<String>>,
        pub code: i32,
    }

    impl FakeElevator {
        pub fn new(code: i32) -> Self {
            Self {
                calls: Mutex::new(vec![]),
                code,
            }
        }
    }

    impl Elevator for FakeElevator {
        fn run_elevated(&self, program: &str, args: &[String]) -> io::Result<i32> {
            self.calls
                .lock()
                .unwrap()
                .push(format!("{program} {}", args.join(" ")));
            Ok(self.code)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn quotes_plain_and_spaced_arguments() {
        assert_eq!(quote_arg("/qn"), "/qn");
        assert_eq!(
            quote_arg(r"C:\Program Files\x.msi"),
            r#""C:\Program Files\x.msi""#
        );
        assert_eq!(quote_arg(""), "\"\"");
        assert_eq!(quote_arg(r#"a"b"#), r#""a\"b""#);
        assert_eq!(quote_arg(r"C:\dir with space\"), r#""C:\dir with space\\""#);
    }

    #[test]
    fn ps_quote_doubles_single_quotes() {
        assert_eq!(ps_quote("it's"), "'it''s'");
    }

    #[test]
    fn ps_quote_also_doubles_the_curly_quotes_and_drops_control_characters() {
        for q in ['\u{2018}', '\u{2019}', '\u{201A}', '\u{201B}'] {
            assert_eq!(
                ps_quote(&format!("a{q};calc;{q}b")),
                format!("'a{q}{q};calc;{q}{q}b'")
            );
        }
        assert_eq!(ps_quote("a\nb\u{0}c"), "'abc'");
    }

    #[test]
    fn programs_are_resolved_to_system32_unless_they_have_a_folder() {
        let sc = system_program("sc.exe");
        assert!(std::path::Path::new(&sc).is_absolute());
        assert!(sc.to_lowercase().ends_with("system32\\sc.exe"));
        assert_eq!(
            system_program(r"C:\Program Files\Tailscale\tailscale.exe"),
            r"C:\Program Files\Tailscale\tailscale.exe"
        );
        let s = elevation_script("cmd.exe", &[]);
        assert!(s.to_lowercase().contains("system32\\cmd.exe"));
    }

    #[test]
    fn elevation_script_maps_cancel_to_1223() {
        let s = elevation_script(
            "msiexec.exe",
            &["/i".into(), r"C:\a b\t.msi".into(), "/qn".into()],
        );
        assert!(s.contains("-Verb RunAs"));
        assert!(s.contains("-Wait"));
        assert!(s.contains("catch { exit 1223 }"));
        assert!(s.contains(r#"'/i "C:\a b\t.msi" /qn'"#));
    }

    #[test]
    fn atomic_write_replaces_file() {
        let dir = std::env::temp_dir().join(format!("kynthos-health-{}", uuid::Uuid::new_v4()));
        let file = dir.join("x.json");
        write_atomic(&file, b"{\"a\":1}").unwrap();
        write_atomic(&file, b"{\"a\":2}").unwrap();
        assert_eq!(std::fs::read_to_string(&file).unwrap(), "{\"a\":2}");
        let _ = std::fs::remove_dir_all(dir);
    }
}
