//! The command line. A password is never part of it.

use std::path::{Path, PathBuf};

use kynthos_signin_core::config::Config;

pub const USAGE: &str = "\
Sets up or removes the Kynthos part of the Windows sign-in screen.

  kynthos-signin-setup install --user-sid <SID> --app <full path of Kynthos.exe>
  kynthos-signin-setup remove
  kynthos-signin-setup power-on --from <list> --sha256 <of the list>
  kynthos-signin-setup power-off
  kynthos-signin-setup status

All but status need administrator rights. install asks for the Windows password in its own window.";

#[derive(Debug, PartialEq, Eq)]
pub enum Command {
    Install(Config),
    Remove,
    /// Which phones may do the first sign-in after a start.
    PowerOn {
        list: PathBuf,
        sha256: String,
    },
    PowerOff,
    Status,
}

pub fn parse(args: &[String]) -> Result<Command, String> {
    let words: Vec<&str> = args.iter().map(String::as_str).collect();
    match words.as_slice() {
        ["remove"] => Ok(Command::Remove),
        ["status"] => Ok(Command::Status),
        ["power-off"] => Ok(Command::PowerOff),
        ["power-on", "--from", list, "--sha256", sha256]
            if Path::new(list).is_absolute()
                && sha256.len() == 64
                && sha256.bytes().all(|b| b.is_ascii_hexdigit()) =>
        {
            Ok(Command::PowerOn {
                list: list.into(),
                sha256: (*sha256).to_owned(),
            })
        }
        ["install", "--user-sid", sid, "--app", app]
        | ["install", "--app", app, "--user-sid", sid] => Config::from_values(Some(sid), Some(app))
            .map(Command::Install)
            .ok_or_else(|| "The account id or the program path is not valid.".to_owned()),
        _ => Err(USAGE.to_owned()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const SID: &str = "S-1-5-21-1-2-3-1001";
    const APP: &str = r"C:\Program Files\Kynthos\Kynthos.exe";

    fn run(words: &[&str]) -> Result<Command, String> {
        parse(&words.iter().map(|w| (*w).to_owned()).collect::<Vec<_>>())
    }

    #[test]
    fn good_commands() {
        assert_eq!(run(&["remove"]), Ok(Command::Remove));
        assert_eq!(run(&["status"]), Ok(Command::Status));
        assert_eq!(run(&["power-off"]), Ok(Command::PowerOff));
        let hash = "ab".repeat(32);
        let on = run(&["power-on", "--from", r"C:\list.json", "--sha256", &hash]);
        assert!(matches!(on, Ok(Command::PowerOn { .. })));
        let install = Command::Install(Config::from_values(Some(SID), Some(APP)).unwrap());
        assert_eq!(
            run(&["install", "--user-sid", SID, "--app", APP]),
            Ok(install)
        );
        assert!(run(&["install", "--app", APP, "--user-sid", SID]).is_ok());
    }

    #[test]
    fn everything_else_is_refused() {
        for words in [
            &[][..],
            &["Install"],
            &["install"],
            &["install", "--user-sid", SID],
            &[
                "install",
                "--user-sid",
                SID,
                "--app",
                APP,
                "--password",
                "x",
            ],
            &["install", "--user-sid", "me", "--app", APP],
            &["install", "--user-sid", "S-1-5-18", "--app", APP],
            &["install", "--user-sid", SID, "--app", "Kynthos.exe"],
            &["remove", "now"],
            &["power-on"],
            &["power-on", "--from", r"C:\list.json", "--sha256", "ab"],
            &["status", "--json"],
        ] {
            assert!(run(words).is_err(), "{words:?}");
        }
    }
}
