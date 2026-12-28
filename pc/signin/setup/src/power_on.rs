//! The power-on service: put there, changed and taken away. Apart from the sign-in part, which works without it.

use std::collections::BTreeMap;
use std::fs;
use std::io::{self, Read};
use std::os::windows::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::Duration;

use kynthos_signin_core::events;
use kynthos_signin_core::names;
use kynthos_signin_core::reg::{self, Key};
use kynthos_signin_core::sys::wide;
use kynthos_signin_core::trust::{FILE_NAME, Summary, SummaryPhone, Trust};
use kynthos_unlock::proof;
use sha2::{Digest, Sha256};
use windows::Win32::Storage::FileSystem::FILE_ATTRIBUTE_REPARSE_POINT;
use windows::Win32::UI::WindowsAndMessaging::{
    IDYES, MB_DEFBUTTON2, MB_ICONWARNING, MB_SETFOREGROUND, MB_YESNO, MessageBoxW,
};
use windows::core::PCWSTR;
use windows_service::service::{
    ServiceAccess, ServiceErrorControl, ServiceInfo, ServiceStartType, ServiceState, ServiceType,
};
use windows_service::service_manager::{ServiceManager, ServiceManagerAccess};

use crate::machine::{
    delete_file, has_dll, program_folder, protected_folder, put_file, renew_dll, system_program,
};
use crate::problem::Problem;

const EXE: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/kynthos-wake.exe"));
const EXE_NAME: &str = "kynthos-wake.exe";
const STATE: &str = "state";
const RULE: &str = "Kynthos after power-on";
const MAX_LIST: u64 = 256 * 1024;
const NO_SUCH_SERVICE: i32 = 1060;

/// Only SYSTEM and administrators may change this folder. The service may read it, because the TLS key is in it, and
/// nobody else may even look.
fn folder_rules() -> String {
    let service = names::SERVICE_SID;
    format!("D:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1200a9;;;{service})")
}

/// The wrong tries. The service writes them itself.
fn state_rules() -> String {
    let service = names::SERVICE_SID;
    format!("D:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1301bf;;;{service})")
}

/// Every user may read what happened, only the service writes it.
fn log_rules() -> String {
    format!("{}(A;OICI;0x1200a9;;;BU)", state_rules())
}

pub fn has_program() -> bool {
    EXE.starts_with(b"MZ")
}

fn folder() -> io::Result<PathBuf> {
    Ok(program_folder()?.join("wake"))
}

/// The list Kynthos wrote. It is read once, and must be the very one Kynthos asked Windows about.
fn read_list(from: &Path, sha256: &str) -> Result<Trust, Problem> {
    let odd = |why: String| Problem::Usage(format!("The list of phones is not valid: {why}"));
    let size = fs::metadata(from).map_err(|e| odd(e.to_string()))?.len();
    if size > MAX_LIST {
        return Err(odd("too long".into()));
    }
    let bytes = fs::read(from).map_err(|e| odd(e.to_string()))?;
    if !proof::to_hex(&Sha256::digest(&bytes)).eq_ignore_ascii_case(sha256) {
        return Err(odd("it was changed".into()));
    }
    Trust::parse(&bytes).map_err(odd)
}

/// Letters, digits and a few signs, so that a name cannot pretend to be another line of the question.
fn plain_name(name: &str) -> String {
    let seen: String = name
        .chars()
        .map(|c| {
            if c.is_alphanumeric() || " -_.'()+&".contains(c) {
                c
            } else {
                '?'
            }
        })
        .collect();
    let words: Vec<&str> = seen.split_whitespace().collect();
    words.join(" ").chars().take(40).collect()
}

fn question(trust: &Trust, old: Option<&Trust>) -> String {
    let phones: Vec<String> = trust
        .phones
        .iter()
        .map(|p| {
            let known =
                old.is_some_and(|old| old.phones.iter().any(|o| o.id == p.id && o.key == p.key));
            let new = if known { "" } else { "NEW:  " };
            format!(
                "{new}{}\n    \"{}\"",
                proof::check_number(&p.key),
                plain_name(&p.name)
            )
        })
        .collect();
    let place = if trust.away {
        "at home and away through Tailscale"
    } else {
        "at home"
    };
    format!(
        "After this PC starts, these phones can sign in to Windows with a fingerprint, {place}:\n\n{}\n\n\
         NEW means: this phone was not on the list before.\n\n\
         Choose Yes only if you just changed this in Kynthos and the numbers are the ones on your phones.",
        phones.join("\n\n")
    )
}

/// Asked in this window, which has administrator rights: other programs can neither change it nor answer it.
fn person_agrees(text: &str) -> bool {
    let (text, title) = (wide(text), wide("Kynthos: sign in after power-on"));
    let style = MB_YESNO | MB_ICONWARNING | MB_DEFBUTTON2 | MB_SETFOREGROUND;
    // SAFETY: both texts end in a zero and outlive the call.
    let answer = unsafe { MessageBoxW(None, PCWSTR(text.as_ptr()), PCWSTR(title.as_ptr()), style) };
    answer == IDYES
}

pub fn install(from: &Path, sha256: &str) -> Result<String, Problem> {
    if !has_program() || !has_dll() {
        return Err(Problem::Unexpected(
            "this is a test build without the service in it".into(),
        ));
    }
    if !kynthos_signin_core::client::status().installed {
        return Err(Problem::Usage("Turn on Wake and unlock first.".into()));
    }
    if fast_startup() {
        return Err(Problem::FastStartup);
    }
    let trust = read_list(from, sha256)?;
    let old = old_list();
    if !person_agrees(&question(&trust, old.as_ref())) {
        return Err(Problem::Cancelled);
    }
    if let Err(error) = put(&trust, old.as_ref()) {
        let why = format!("the part for after power-on ({error})");
        return Err(match remove() {
            Ok(()) => Problem::Undone(why),
            Err(left) => Problem::NotClean(format!("{why}, and then: {left}")),
        });
    }
    Ok("Ready. It works from the next start of the PC.".into())
}

/// With it a "shut down" PC wakes up with its old services, so a stopped service would not start again.
fn fast_startup() -> bool {
    let is_on = |key, name| reg::read_number(key, name) == Some(1);
    is_on(
        r"SYSTEM\CurrentControlSet\Control\Session Manager\Power",
        "HiberbootEnabled",
    ) && is_on(
        r"SYSTEM\CurrentControlSet\Control\Power",
        "HibernateEnabled",
    )
}

fn old_list() -> Option<Trust> {
    Trust::parse(&fs::read(folder().ok()?.join(FILE_NAME)).ok()?).ok()
}

/// The service may write here, so a taken-over service could have put a link in its place. Then our rules would land on
/// another folder.
fn own_folder(path: &Path, rules: &str) -> io::Result<()> {
    if let Ok(found) = fs::symlink_metadata(path)
        && found.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT.0 != 0
    {
        return Err(io::Error::other("a folder was replaced by a link"));
    }
    protected_folder(path, rules)
}

/// Wrong tries stay with a phone that stays on the list. The person just confirmed the new ones.
fn keep_wrong_tries(file: &Path, old: Option<&Trust>) -> io::Result<()> {
    let Ok(bytes) = fs::read(file) else {
        return Ok(());
    };
    let mut tries: BTreeMap<String, u32> = serde_json::from_slice(&bytes).unwrap_or_default();
    tries.retain(|key, _| old.is_some_and(|old| old.phones.iter().any(|p| &p.key == key)));
    fs::write(file, serde_json::to_vec(&tries)?)
}

fn put(trust: &Trust, old_trust: Option<&Trust>) -> io::Result<()> {
    // Never answer with an old list while the parts change.
    remove_service()?;
    renew_dll()?;
    let folder = folder()?;
    protected_folder(&folder, &folder_rules())?;
    own_folder(&folder.join(STATE), &state_rules())?;
    own_folder(&folder.join(events::FOLDER), &log_rules())?;
    put_file(&folder, EXE_NAME, EXE)?;
    put_file(&folder, FILE_NAME, &serde_json::to_vec(trust)?)?;
    keep_wrong_tries(&folder.join(STATE).join("wrong-tries.json"), old_trust)?;
    let program = folder.join(EXE_NAME);
    firewall(&program, trust)?;
    make_service(&program)?;
    let key = Key::open_to_write(names::CONFIG_KEY)?;
    let mut summary = summary_of(trust);
    // Kept even when a later step fails, so that taking everything away puts Tailscale back.
    let old = read_summary()?;
    summary.tailscale_changed = old.tailscale_changed;
    key.set_string(names::VALUE_POWER_ON, &serde_json::to_string(&summary)?)?;
    if trust.away != summary.tailscale_changed {
        summary.tailscale_changed = tailscale_for(trust.away, old.tailscale_changed)?;
        key.set_string(names::VALUE_POWER_ON, &serde_json::to_string(&summary)?)?;
    }
    // Last: from here on the sign-in part listens to the service.
    let path = program.to_str().ok_or(io::ErrorKind::InvalidData)?;
    key.set_string(names::VALUE_SERVICE_PATH, path)
}

fn summary_of(trust: &Trust) -> Summary {
    let phone = |p: &kynthos_signin_core::trust::TrustedPhone| SummaryPhone {
        id: p.id.clone(),
        name: p.name.clone(),
        number: proof::check_number(&p.key),
    };
    Summary {
        away: trust.away,
        tailscale_changed: false,
        phones: trust.phones.iter().map(phone).collect(),
    }
}

pub fn read_summary() -> io::Result<Summary> {
    let text = reg::try_read_string(names::CONFIG_KEY, names::VALUE_POWER_ON)?;
    Ok(text
        .and_then(|text| serde_json::from_str(&text).ok())
        .unwrap_or_default())
}

/// "Run unattended": Tailscale then connects before anybody signs in. Answers whether we have changed it.
fn tailscale_for(away: bool, changed: bool) -> io::Result<bool> {
    if away {
        let prefs = tailscale(&["debug", "prefs"])?;
        let prefs: serde_json::Value = serde_json::from_slice(&prefs)?;
        if prefs["ForceDaemon"] == true {
            return Ok(false);
        }
        tailscale(&["set", "--unattended=true"])?;
        return Ok(true);
    }
    if changed {
        tailscale(&["set", "--unattended=false"])?;
    }
    Ok(false)
}

/// Tailscale can hang while it starts, so this waits half a minute at most.
fn tailscale(arguments: &[&str]) -> io::Result<Vec<u8>> {
    let programs = program_folder()?;
    let programs = programs.parent().ok_or(io::ErrorKind::NotFound)?;
    let mut child = Command::new(programs.join("Tailscale").join("tailscale.exe"))
        .args(arguments)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| io::Error::other(format!("Tailscale did not start: {e}")))?;
    // Read beside the waiting: a full pipe would stop it for ever.
    let mut pipe = child.stdout.take().ok_or(io::ErrorKind::BrokenPipe)?;
    let reader = std::thread::spawn(move || {
        let mut text = Vec::new();
        pipe.read_to_end(&mut text).map(|_| text)
    });
    for _ in 0..150 {
        if let Some(status) = child.try_wait()? {
            if !status.success() {
                return Err(io::Error::other("Tailscale refused the change"));
            }
            let text = reader.join();
            return text.map_err(|_| io::Error::other("Tailscale could not be read"))?;
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    let _ = child.kill();
    Err(io::Error::other("Tailscale did not answer"))
}

fn put_tailscale_back(summary: &Summary) -> io::Result<()> {
    if !summary.tailscale_changed {
        return Ok(());
    }
    tailscale_for(false, true)?;
    if !reg::exists(names::CONFIG_KEY) {
        return Ok(());
    }
    let text = serde_json::to_string(&Summary::default())?;
    Key::open_to_write(names::CONFIG_KEY)?.set_string(names::VALUE_POWER_ON, &text)
}

type Step = fn() -> io::Result<()>;

/// Works, and does nothing, when it was never there. A failure does not stop the rest.
pub fn remove() -> io::Result<()> {
    remove_known(&read_summary().unwrap_or_default())
}

/// For after the settings are gone: `summary` is what they said before.
pub fn remove_known(summary: &Summary) -> io::Result<()> {
    let steps: [(&str, Step); 4] = [
        ("the permission of the service", forget_service_path),
        ("the service", remove_service),
        ("the firewall rules", remove_firewall),
        ("the files of the service", remove_files),
    ];
    let mut left: Vec<String> = steps
        .into_iter()
        .filter_map(|(what, step)| Some(format!("{what} ({})", step().err()?)))
        .collect();
    if let Err(error) = put_tailscale_back(summary) {
        left.push(format!("the Tailscale setting ({error})"));
    }
    if left.is_empty() {
        Ok(())
    } else {
        Err(io::Error::other(left.join(", ")))
    }
}

fn forget_service_path() -> io::Result<()> {
    if reg::try_read_string(names::CONFIG_KEY, names::VALUE_SERVICE_PATH)?.is_none() {
        return Ok(());
    }
    // An empty path is no path: the sign-in part then refuses the service.
    Key::open_to_write(names::CONFIG_KEY)?.set_string(names::VALUE_SERVICE_PATH, "")
}

fn service_error(error: windows_service::Error) -> io::Error {
    match error {
        windows_service::Error::Winapi(error) => error,
        other => io::Error::other(other),
    }
}

fn make_service(program: &Path) -> io::Result<()> {
    let access = ServiceManagerAccess::CONNECT | ServiceManagerAccess::CREATE_SERVICE;
    let manager = ServiceManager::local_computer(None::<&str>, access).map_err(service_error)?;
    let info = ServiceInfo {
        name: names::SERVICE_NAME.into(),
        display_name: "Kynthos after power-on".into(),
        service_type: ServiceType::OWN_PROCESS,
        start_type: ServiceStartType::AutoStart,
        error_control: ServiceErrorControl::Ignore,
        executable_path: program.to_path_buf(),
        launch_arguments: vec![],
        dependencies: vec![],
        account_name: Some(format!(r"NT SERVICE\{}", names::SERVICE_NAME).into()),
        account_password: None,
    };
    let service = manager
        .create_service(&info, ServiceAccess::CHANGE_CONFIG)
        .map_err(service_error)?;
    service
        .set_description(
            "Lets an allowed phone do the first sign-in after a start. Stops after it.",
        )
        .map_err(service_error)
}

fn remove_service() -> io::Result<()> {
    let manager = ServiceManager::local_computer(None::<&str>, ServiceManagerAccess::CONNECT)
        .map_err(service_error)?;
    let access = ServiceAccess::QUERY_STATUS | ServiceAccess::STOP | ServiceAccess::DELETE;
    let service = match manager.open_service(names::SERVICE_NAME, access) {
        Ok(service) => service,
        Err(error) => {
            let error = service_error(error);
            return if error.raw_os_error() == Some(NO_SUCH_SERVICE) {
                Ok(())
            } else {
                Err(error)
            };
        }
    };
    let state = || service.query_status().map(|s| s.current_state);
    if state().map_err(service_error)? != ServiceState::Stopped {
        let _ = service.stop();
        for _ in 0..50 {
            if state().map_err(service_error)? == ServiceState::Stopped {
                break;
            }
            std::thread::sleep(Duration::from_millis(200));
        }
        if state().map_err(service_error)? != ServiceState::Stopped {
            return Err(io::Error::other("it does not stop"));
        }
    }
    service.delete().map_err(service_error)
}

fn netsh(arguments: &[&str]) -> io::Result<bool> {
    let program = system_program("netsh.exe")?;
    let output = Command::new(program)
        .args(["advfirewall", "firewall"])
        .args(arguments)
        .output()?;
    Ok(output.status.success())
}

fn firewall(program: &Path, trust: &Trust) -> io::Result<()> {
    remove_firewall()?;
    let program = format!("program={}", program.display());
    let (name, port) = (format!("name={RULE}"), format!("localport={}", trust.port));
    let common = [
        "add",
        "rule",
        &name,
        "dir=in",
        "action=allow",
        "protocol=TCP",
        &port,
        &program,
    ];
    let mut places = vec![["profile=private,domain", "remoteip=LocalSubnet"]];
    if trust.away {
        places.push(["profile=any", "remoteip=100.64.0.0/10"]);
    }
    for place in places {
        if !netsh(&[&common[..], &place[..]].concat())? {
            return Err(io::Error::other("Windows did not take the firewall rule"));
        }
    }
    Ok(())
}

fn remove_firewall() -> io::Result<()> {
    let name = format!("name={RULE}");
    // "No rules match" is also a failure, so look whether one is left instead of at how deleting ended.
    netsh(&["delete", "rule", &name])?;
    if netsh(&["show", "rule", &name])? {
        return Err(io::Error::other("a rule is still there"));
    }
    Ok(())
}

fn remove_files() -> io::Result<()> {
    let folder = folder()?;
    if !folder.exists() {
        return Ok(());
    }
    // The secret goes first.
    for name in [
        FILE_NAME,
        "trust.json.new",
        EXE_NAME,
        "kynthos-wake.exe.new",
    ] {
        delete_file(&folder.join(name))?;
    }
    fs::remove_dir_all(&folder)
}

#[cfg(test)]
mod tests {
    use super::*;
    use kynthos_signin_core::sys::Security;
    use kynthos_signin_core::trust::TrustedPhone;

    fn trust() -> Trust {
        Trust {
            pc_id: "pc1".into(),
            pc_name: "PC".into(),
            pc_kind: "desktop".into(),
            app_version: "1".into(),
            port: 47110,
            cert: "aa".into(),
            cert_key: "5ec4e7".into(),
            away: false,
            phones: vec![TrustedPhone {
                id: "p".into(),
                name: "S24".into(),
                token_hash: "ab".repeat(32),
                key: "04".repeat(65),
            }],
        }
    }

    #[test]
    fn the_rules_are_valid_and_normal_users_are_not_in_them() {
        assert!(Security::from_sddl(&log_rules()).is_ok());
        for rules in [folder_rules(), state_rules()] {
            assert!(Security::from_sddl(&rules).is_ok());
            assert!(!rules.contains(";;;BU)") && !rules.contains(";;;WD)"));
        }
    }

    #[test]
    fn only_the_very_list_kynthos_wrote_is_read() {
        let name = format!("kynthos-list-{}.json", std::process::id());
        let path = std::env::temp_dir().join(name);
        let bytes = serde_json::to_vec(&trust()).unwrap();
        fs::write(&path, &bytes).unwrap();
        let right = proof::to_hex(&Sha256::digest(&bytes));
        assert_eq!(read_list(&path, &right).unwrap(), trust());
        fs::write(&path, [&bytes[..], b" "].concat()).unwrap();
        assert!(read_list(&path, &right).is_err());
        fs::remove_file(&path).unwrap();
        assert!(read_list(&path, &right).is_err());
    }

    #[test]
    fn the_readable_summary_has_no_secrets() {
        let text = serde_json::to_string(&summary_of(&trust())).unwrap();
        assert!(text.contains("S24"));
        assert!(!text.contains("5ec4e7") && !text.contains("abab") && !text.contains("0404"));
    }

    #[test]
    fn the_question_names_the_phone_its_number_and_the_place() {
        let mut list = trust();
        let number = proof::check_number(&list.phones[0].key);
        let text = question(&list, None);
        assert!(text.contains("NEW:  "));
        assert!(!question(&list, Some(&trust())).contains("NEW:  "));
        let mut other_key = trust();
        other_key.phones[0].key = "05".repeat(65);
        assert!(question(&list, Some(&other_key)).contains("NEW:  "));
        assert!(text.contains("S24") && text.contains(&number) && !text.contains("Tailscale"));
        list.away = true;
        let text = question(&list, None);
        assert!(text.contains("Tailscale") && !text.contains("5ec4e7"));
    }

    #[test]
    fn a_name_cannot_fake_a_line() {
        assert_eq!(
            plain_name("S24\u{2028}  1234   5678\u{202e}\"x"),
            "S24? 1234 5678??x"
        );
        assert_eq!(plain_name(&"a".repeat(90)).len(), 40);
    }

    #[test]
    fn wrong_tries_stay_with_known_phones() {
        let path = std::env::temp_dir().join(format!("kynthos-tries-{}.json", std::process::id()));
        let key = &trust().phones[0].key;
        fs::write(&path, format!(r#"{{"{key}":5,"other":5}}"#)).unwrap();
        keep_wrong_tries(&path, Some(&trust())).unwrap();
        assert_eq!(
            fs::read_to_string(&path).unwrap(),
            format!(r#"{{"{key}":5}}"#)
        );
        keep_wrong_tries(&path, None).unwrap();
        assert_eq!(fs::read_to_string(&path).unwrap(), "{}");
        fs::remove_file(&path).unwrap();
    }
}
