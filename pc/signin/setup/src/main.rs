//! `kynthos-signin-setup.exe`: puts the Kynthos sign-in part on the PC and takes it away again.
//!
//! Kynthos starts it with administrator rights for `install` and `remove`. Exit code 0 means done, the others are in
//! [`problem`] and in the README.

mod account;
mod cli;
mod machine;
mod password;
mod power_on;
mod problem;
mod steps;

#[cfg(not(any(target_feature = "crt-static", debug_assertions)))]
compile_error!("run cargo from pc/signin, so .cargo/config.toml builds the C runtime in");

use std::path::Path;
use std::process::ExitCode;

use cli::Command;
use kynthos_signin_core::config::Config;
use kynthos_signin_core::folder::{self, AppFolderError};
use machine::{Plan, ThisPc};
use problem::Problem;

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args_os()
        .skip(1)
        .map(|arg| arg.to_string_lossy().into_owned())
        .collect();
    match cli::parse(&args).map_err(Problem::Usage).and_then(run) {
        Ok(text) => {
            println!("{text}");
            ExitCode::SUCCESS
        }
        Err(problem) => {
            eprintln!("{problem}");
            ExitCode::from(problem.exit_code())
        }
    }
}

fn run(command: Command) -> Result<String, Problem> {
    match command {
        Command::Status => serde_json::to_string(&machine::status())
            .map_err(|e| Problem::Unexpected(e.to_string())),
        Command::Install(config) => {
            need_admin()?;
            install(config)
        }
        Command::Remove => {
            need_admin()?;
            // First: it must not be able to ask any more. The rest goes on if it fails.
            let service = power_on::remove();
            let mut pc = ThisPc::new(None).map_err(unexpected)?;
            steps::remove(&mut pc)?;
            service.map_err(|e| Problem::NotClean(e.to_string()))?;
            Ok(done("Removed.", &pc))
        }
        Command::PowerOn { list, sha256 } => {
            need_admin()?;
            power_on::install(&list, &sha256)
        }
        Command::PowerOff => {
            need_admin()?;
            power_on::remove().map_err(|e| Problem::NotClean(e.to_string()))?;
            Ok("Removed.".to_owned())
        }
    }
}

fn install(config: Config) -> Result<String, Problem> {
    if !machine::has_dll() {
        return Err(Problem::Unexpected(
            "this is a test build without the sign-in part in it".to_owned(),
        ));
    }
    // The real path is what the sign-in screen will see, also when a link or a `subst` drive was given.
    let app = folder::check(Path::new(config.app.as_str()), &config.user).map_err(|e| match e {
        AppFolderError::NotFound => Problem::Usage(e.to_string()),
        AppFolderError::OpenToOthers(_) | AppFolderError::Unreadable(..) => {
            Problem::UnsafeFolder(e.to_string())
        }
    })?;
    let config = Config { app, ..config };
    let account = account::find(&config.user)?;
    let password = password::ask_until_right(
        |wrong| password::prompt(&account, wrong),
        |password| password::check(&account, &config.user, password),
    )?;
    let same_owner = kynthos_signin_core::client::status().installed
        && Config::load().is_some_and(|old| old.user == config.user);
    let plan = Plan::new(config, password);
    let mut pc = ThisPc::new(Some(plan)).map_err(unexpected)?;
    // Only a new password for the same person keeps the power-on service.
    let before = power_on::read_summary().unwrap_or_default();
    if !same_owner {
        power_on::remove().map_err(|e| Problem::NotClean(e.to_string()))?;
    }
    if let Err(problem) = steps::install(&mut pc) {
        // The settings are gone now. The service must not stay behind without them.
        return Err(match power_on::remove_known(&before) {
            Ok(()) => problem,
            Err(left) => Problem::NotClean(format!("{problem} Also left: {left}")),
        });
    }
    Ok(done(
        "Ready. It works from the next time the PC is locked.",
        &pc,
    ))
}

fn done(text: &str, pc: &ThisPc) -> String {
    if pc.restart_needed {
        format!("{text} An old file goes away at the next restart.")
    } else {
        text.to_owned()
    }
}

fn need_admin() -> Result<(), Problem> {
    match machine::is_elevated() {
        Ok(true) => Ok(()),
        Ok(false) => Err(Problem::NotElevated),
        Err(error) => Err(unexpected(error)),
    }
}

fn unexpected(error: std::io::Error) -> Problem {
    Problem::Unexpected(error.to_string())
}
