//! Starts the sign-in setup program (`kynthos-signin-setup.exe`) with administrator rights.
//!
//! The program lies beside Kynthos and is about to run as administrator. So Kynthos starts it only when it
//! is exactly the file this app was built with, and keeps it open meanwhile, so nobody can swap it after
//! the check. Whether the folder of Kynthos is safe enough is asked before (`Machine::folder_problem`), and
//! the setup program checks it again itself. The DLL it installs is inside the program.

use sha2::{Digest, Sha256};
use std::fs::File;
use std::io::Read;
use std::path::{Path, PathBuf};

pub const SETUP_EXE: &str = "kynthos-signin-setup.exe";

/// Written by `build.rs`; empty when the file was not there when Kynthos was built.
const SETUP_SHA256: &str = env!("KYNTHOS_SIGNIN_SETUP_SHA256");

const NOT_IN_THIS_BUILD: &str = "Wake and unlock is not part of this Kynthos build. Run \"npm run build:signin\" in the pc folder, then build Kynthos again.";
const CHANGED: &str = "The Wake and unlock setup program is not the one Kynthos came with, so it was not started. Install Kynthos again.";

/// How the setup program ended.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Outcome {
    Done,
    /// The person said No, or closed the password window. Nothing changed.
    Cancelled,
    /// A plain sentence.
    Failed(String),
}

/// Starts things as administrator. Tests use a fake: the real program must never run in a test.
pub trait Runner: Send + Sync {
    /// Waits for the end and answers the exit code.
    fn run(&self, program: &Path, arguments: &str) -> Result<u32, String>;
}

/// What the setup program is asked to do.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Job {
    Install {
        user_sid: String,
        app: PathBuf,
    },
    Remove,
    /// Which phones may do the first sign-in: a list and what it must be.
    PowerOn {
        list: PathBuf,
        sha256: String,
    },
    PowerOff,
}

impl Job {
    fn arguments(&self) -> Result<String, String> {
        match self {
            Job::Remove => Ok("remove".into()),
            Job::PowerOff => Ok("power-off".into()),
            Job::PowerOn { list, sha256 } => {
                let list = list.display().to_string();
                if list.contains('"') || !sha256.bytes().all(|b| b.is_ascii_hexdigit()) {
                    return Err("Kynthos could not work out its own path.".into());
                }
                Ok(format!("power-on --from \"{list}\" --sha256 {sha256}"))
            }
            Job::Install { user_sid, app } => {
                let app = app.display().to_string();
                // Neither can hold a quote on Windows; refusing keeps the command line one command.
                if app.contains('"')
                    || !user_sid
                        .bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b == b'-')
                {
                    return Err("Kynthos could not work out its own path or account.".into());
                }
                Ok(format!("install --user-sid {user_sid} --app \"{app}\""))
            }
        }
    }
}

/// The setup program and what it must be.
pub struct Shipped {
    pub dir: PathBuf,
    pub sha256: String,
}

impl Shipped {
    /// Beside the app (`bundle.resources` puts them in `signin-files`).
    pub fn find() -> Result<Self, String> {
        let exe =
            std::env::current_exe().map_err(|e| format!("Kynthos did not find itself ({e})."))?;
        let dir = exe.parent().unwrap_or(Path::new("")).join("signin-files");
        Ok(Self {
            dir,
            sha256: SETUP_SHA256.into(),
        })
    }
}

/// Opens a file so that nobody can change, rename or delete it while the handle lives.
fn open_held(path: &Path) -> std::io::Result<File> {
    let mut options = std::fs::OpenOptions::new();
    options.read(true);
    #[cfg(windows)]
    {
        use std::os::windows::fs::OpenOptionsExt;
        const FILE_SHARE_READ: u32 = 1;
        options.share_mode(FILE_SHARE_READ);
    }
    options.open(path)
}

fn open_checked(path: &Path, sha256: &str) -> Result<File, String> {
    if sha256.is_empty() {
        return Err(NOT_IN_THIS_BUILD.into());
    }
    let read = || -> std::io::Result<(File, Vec<u8>)> {
        let mut file = open_held(path)?;
        let mut bytes = Vec::new();
        file.read_to_end(&mut bytes)?;
        Ok((file, bytes))
    };
    let (file, bytes) = read().map_err(|e| {
        if e.kind() == std::io::ErrorKind::NotFound {
            format!("{} is missing. Install Kynthos again.", path.display())
        } else {
            format!("{} could not be read ({e}).", path.display())
        }
    })?;
    if super::proof::to_hex(&Sha256::digest(&bytes)) != sha256 {
        return Err(CHANGED.into());
    }
    Ok(file)
}

/// The exit codes are listed in `pc/signin/README.md`.
fn outcome(code: u32, job: &Job) -> Outcome {
    const SAID_NO: u32 = 1223;
    let failed = |text: &str| Outcome::Failed(text.to_string());
    let power_on = matches!(job, Job::PowerOn { .. } | Job::PowerOff);
    match code {
        0 => Outcome::Done,
        4 | SAID_NO => Outcome::Cancelled,
        8 if power_on => failed(
            "It did not work, so no phone can do the first sign-in after a start now. Try once more.",
        ),
        9 if power_on => {
            failed("A part of it is still on this PC. Restart the PC, then try again.")
        }
        3 => failed("Windows did not give administrator rights. Try again and choose Yes."),
        5 => failed("The Windows password was wrong three times. Nothing was changed."),
        6 => failed(
            "This only works with a local Windows account. Yours signs in with a Microsoft, work or school account.",
        ),
        7 => failed(
            "Windows does not let this account sign in with a password right now. Nothing was changed.",
        ),
        8 => failed("It did not work, so everything was taken away again. Try once more."),
        9 => failed(
            "A part of Wake and unlock is still on this PC. Restart the PC, then choose Turn off again.",
        ),
        10 => failed(
            "Other accounts or programs can change the folder Kynthos is in, so Windows sign-in was left alone. Install Kynthos in its usual place and try again.",
        ),
        11 => failed(
            "Windows Fast startup is on, and then this cannot work after a shutdown. Turn it off in the Windows power options, then try again.",
        ),
        other => match job {
            Job::Install { .. } => Outcome::Failed(format!(
                "Setting it up did not work (code {other}). Nothing was changed."
            )),
            Job::PowerOn { .. } | Job::PowerOff => Outcome::Failed(format!(
                "Changing the power-on list did not work (code {other})."
            )),
            Job::Remove => Outcome::Failed(format!("Removing it did not work (code {other}).")),
        },
    }
}

/// Checks the program, starts the setup program and waits for it (the person may take a while).
pub fn run(shipped: &Shipped, job: &Job, runner: &dyn Runner) -> Outcome {
    let start = || -> Result<u32, String> {
        let arguments = job.arguments()?;
        let program = shipped.dir.join(SETUP_EXE);
        // Stays open until the program has ended.
        let _held = open_checked(&program, &shipped.sha256)?;
        runner.run(&program, &arguments)
    };
    match start() {
        Ok(code) => outcome(code, job),
        Err(why) => Outcome::Failed(why),
    }
}

/// The usual Windows permission prompt.
#[cfg(windows)]
pub struct Elevated;

#[cfg(windows)]
impl Runner for Elevated {
    fn run(&self, program: &Path, arguments: &str) -> Result<u32, String> {
        kynthos_setup::elevate::run_elevated_and_wait(&program.to_string_lossy(), arguments)
            .map_err(|e| format!("Windows did not start the setup program: {e}"))
    }
}

/// The job that sets up this Windows user and this very program.
#[cfg(windows)]
pub fn install_job() -> Result<Job, String> {
    use kynthos_signin_core::sys;
    let user = sys::my_token()
        .and_then(|token| sys::token_user(&token))
        .map_err(|e| format!("Kynthos could not tell which Windows account this is ({e})."))?;
    let app = std::env::current_exe().map_err(|e| format!("Kynthos did not find itself ({e})."))?;
    Ok(Job::Install {
        user_sid: user.as_str().to_string(),
        app,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    /// Writes down what it was asked to start, and starts nothing.
    #[derive(Default)]
    struct FakeRunner {
        code: u32,
        asked: Mutex<Vec<String>>,
        /// Tries to change this file meanwhile, as an attacker would.
        swap: Option<PathBuf>,
        swapped: Mutex<Option<bool>>,
    }

    impl Runner for FakeRunner {
        fn run(&self, program: &Path, arguments: &str) -> Result<u32, String> {
            let name = program.file_name().unwrap().to_string_lossy().into_owned();
            self.asked
                .lock()
                .unwrap()
                .push(format!("{name} {arguments}"));
            if let Some(path) = &self.swap {
                *self.swapped.lock().unwrap() = Some(std::fs::write(path, "evil").is_ok());
            }
            Ok(self.code)
        }
    }

    struct Folder(Shipped);

    impl Folder {
        fn new(name: &str) -> Self {
            let dir =
                std::env::temp_dir().join(format!("kynthos-signin-{name}-{}", std::process::id()));
            std::fs::create_dir_all(&dir).unwrap();
            std::fs::write(dir.join(SETUP_EXE), "setup").unwrap();
            Self(Shipped {
                dir,
                sha256: super::super::proof::to_hex(&Sha256::digest(b"setup")),
            })
        }
    }

    impl Drop for Folder {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0.dir);
        }
    }

    fn install() -> Job {
        Job::Install {
            user_sid: "S-1-5-21-1-2-3-1001".into(),
            app: r"C:\Some Folder\Kynthos.exe".into(),
        }
    }

    #[test]
    fn it_starts_the_shipped_program_with_the_right_words() {
        let folder = Folder::new("ok");
        let runner = FakeRunner::default();
        assert_eq!(run(&folder.0, &install(), &runner), Outcome::Done);
        assert_eq!(run(&folder.0, &Job::Remove, &runner), Outcome::Done);
        assert_eq!(
            *runner.asked.lock().unwrap(),
            [
                r#"kynthos-signin-setup.exe install --user-sid S-1-5-21-1-2-3-1001 --app "C:\Some Folder\Kynthos.exe""#,
                "kynthos-signin-setup.exe remove",
            ]
        );
    }

    #[test]
    fn a_changed_missing_or_unknown_file_is_never_started() {
        let runner = FakeRunner::default();
        let folder = Folder::new("changed");
        let program = folder.0.dir.join(SETUP_EXE);
        std::fs::write(&program, "evil").unwrap();
        let changed = run(&folder.0, &install(), &runner);
        assert_eq!(changed, Outcome::Failed(CHANGED.into()));
        std::fs::remove_file(&program).unwrap();
        let Outcome::Failed(why) = run(&folder.0, &install(), &runner) else {
            panic!("a missing file was accepted");
        };
        assert!(why.contains("missing"), "{why}");
        let mut folder = Folder::new("dev");
        folder.0.sha256 = String::new();
        assert_eq!(
            run(&folder.0, &install(), &runner),
            Outcome::Failed(NOT_IN_THIS_BUILD.into())
        );
        assert!(runner.asked.lock().unwrap().is_empty());
    }

    #[cfg(windows)]
    #[test]
    fn the_program_cannot_be_swapped_after_the_check() {
        let folder = Folder::new("swap");
        let runner = FakeRunner {
            swap: Some(folder.0.dir.join(SETUP_EXE)),
            ..FakeRunner::default()
        };
        run(&folder.0, &Job::Remove, &runner);
        assert_eq!(*runner.swapped.lock().unwrap(), Some(false));
    }

    #[test]
    fn a_quote_cannot_add_words_to_the_command() {
        let folder = Folder::new("quote");
        let runner = FakeRunner::default();
        for job in [
            Job::Install {
                user_sid: "S-1-5-21-1-2-3-1001".into(),
                app: r#"C:\a" remove"#.into(),
            },
            Job::PowerOn {
                list: r#"C:\a" --x"#.into(),
                sha256: "ab".into(),
            },
            Job::PowerOn {
                list: r"C:\a.json".into(),
                sha256: "ab remove".into(),
            },
            Job::Install {
                user_sid: "S-1 --app x".into(),
                app: r"C:\Kynthos.exe".into(),
            },
        ] {
            assert!(matches!(run(&folder.0, &job, &runner), Outcome::Failed(_)));
        }
        assert!(runner.asked.lock().unwrap().is_empty());
    }

    #[test]
    fn saying_no_is_not_an_error_and_errors_say_why() {
        assert_eq!(outcome(4, &install()), Outcome::Cancelled);
        assert_eq!(outcome(1223, &Job::Remove), Outcome::Cancelled);
        for code in [1, 2, 3, 5, 6, 7, 8, 9, 10, 77] {
            assert!(matches!(outcome(code, &install()), Outcome::Failed(t) if !t.is_empty()));
        }
    }
}
