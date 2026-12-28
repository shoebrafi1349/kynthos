//! Installing the streaming engine with one Windows permission question.
//!
//! The elevated step is a short PowerShell script passed on the command line (no file on disk to
//! tamper with). After the permission question it copies the installer into a folder only
//! administrators can write to, checks the SHA-256 and the publisher signature of that copy,
//! installs the copy silently (see `staged`), and then, in the same elevated step: sets the
//! service to start with Windows, opens the Windows Firewall for Kynthos (home network only), and
//! lets this Windows user start and stop the engine service without another question. Only the
//! installer's exit code decides success; the extras are best effort and are checked later by the
//! health page.
//!
//! `run_extras` runs only those extras, for a PC where the engine is already installed.

use crate::elevate::{
    EXIT_STOP_OTHER_HOST, ElevateError, ExitOutcome, map_exit_code, powershell_exe, ps_quote,
    run_elevated_and_wait, system32_dir,
};
use crate::staged::{self, Kind, StagedHooks, StagedRun};
use base64::Engine as _;
use std::path::Path;

pub const SERVICE_NAME: &str = "ApolloService";
/// Plain Sunshine Windows service names (constants, never taken from input).
/// `"SunshineService"` is Sunshine's real Windows service; `"sunshinesvc"` is its old name.
pub const OTHER_SERVICE_NAMES: [&str; 2] = ["SunshineService", "sunshinesvc"];
/// Silent install, no automatic restart (the wizard offers "Restart now").
pub const INSTALLER_ARGS: [&str; 2] = ["/qn", "/norestart"];
/// Service rights granted to the Kynthos user: query status, start, stop, interrogate and read the
/// security descriptor. Nothing that changes the service. Same value as the health crate's
/// `RESTART_RIGHTS` (a test there keeps them equal).
pub const SERVICE_RIGHTS: &str = "LCRPWPLORC";
pub const REMOTE_API_PORT: u16 = 47110;
pub const MDNS_PORT: u16 = 5353;
/// UDP port of the "is anyone there" beacon (docs/family-edition-http.md).
pub const BEACON_PORT: u16 = 47111;

pub struct InstallPlan<'a> {
    pub installer: &'a Path,
    pub sha256: &'a str,
    /// Who must have signed the installer.
    pub signers: &'a [&'a str],
    pub extras: Extras<'a>,
    /// When true, stop each existing service in `OTHER_SERVICE_NAMES` and set its start type to
    /// manual before installing, and restore each on failure.
    pub stop_other_host: bool,
}

/// What is set up around the engine, with or without installing it.
#[derive(Debug, Clone, Copy, Default)]
pub struct Extras<'a> {
    /// SID of the Windows user who runs Kynthos (gets start/stop on the service).
    pub user_sid: Option<&'a str>,
    /// Full path of Kynthos.exe for the firewall rules.
    pub kynthos_exe: Option<&'a Path>,
}

/// `S-1-5-21-...` style user SID: digits and dashes only.
pub fn is_valid_sid(sid: &str) -> bool {
    sid.starts_with("S-1-")
        && sid.len() <= 80
        && sid
            .chars()
            .all(|c| c.is_ascii_digit() || c == 'S' || c == '-')
}

/// The firewall rules for Kynthos itself: the remote API, discovery and the beacon. The API rule
/// ("Kynthos") admits both the local subnet and Tailscale's CGNAT range (`100.64.0.0/10`); discovery
/// and beacon stay local-subnet only (Private, Domain and Public profiles, because Windows often
/// files a home Wi-Fi as Public). Nothing is opened to the internet.
pub fn firewall_lines(kynthos_exe: &Path, pad: &str) -> Result<String, String> {
    let prog = ps_quote(&kynthos_exe.to_string_lossy())?;
    let netsh = system_tool("netsh.exe")?;
    let rules = [
        (
            "Kynthos",
            "tcp",
            REMOTE_API_PORT,
            "localsubnet,100.64.0.0/10",
        ),
        ("Kynthos discovery", "udp", MDNS_PORT, "localsubnet"),
        ("Kynthos beacon", "udp", BEACON_PORT, "localsubnet"),
    ];
    let mut s = String::new();
    for (name, proto, port, remote_ip) in rules {
        s.push_str(&format!(
            "{pad}try {{ & {netsh} advfirewall firewall delete rule name=\"{name}\" | Out-Null }} catch {{}}\n"
        ));
        s.push_str(&format!(
            "{pad}try {{ & {netsh} advfirewall firewall add rule name=\"{name}\" dir=in action=allow \
             program=$({prog}) profile=private,domain,public remoteip={remote_ip} protocol={proto} localport={port} | Out-Null }} catch {{}}\n"
        ));
    }
    Ok(s)
}

/// A PowerShell-quoted absolute path of a Windows program in System32 (a planted program in the
/// current folder is never picked in an elevated script).
fn system_tool(name: &str) -> Result<String, String> {
    ps_quote(&system32_dir().join(name).to_string_lossy())
}

/// A script that only opens the firewall for Kynthos (LAN mode needs it).
pub fn build_firewall_script(kynthos_exe: &Path) -> Result<String, String> {
    let mut s = String::from("$ErrorActionPreference = 'Continue'\n");
    s.push_str(&firewall_lines(kynthos_exe, "")?);
    s.push_str("exit 0\n");
    Ok(s)
}

/// Opens the firewall for Kynthos with one permission question.
pub async fn run_firewall(kynthos_exe: &Path) -> Result<ExitOutcome, ElevateError> {
    let script = build_firewall_script(kynthos_exe).map_err(ElevateError::Start)?;
    run_script(script).await
}

/// The PowerShell lines of the extras, indented by `pad`. Rules only admit the home network.
pub fn extras_lines(extras: &Extras<'_>, pad: &str) -> Result<String, String> {
    if let Some(sid) = extras.user_sid
        && !is_valid_sid(sid)
    {
        return Err("the user SID looks wrong".into());
    }
    let sc = system_tool("sc.exe")?;
    let mut s = String::new();
    let mut line = |text: String| {
        s.push_str(pad);
        s.push_str(&text);
        s.push('\n');
    };
    line(format!(
        "try {{ & {sc} config {SERVICE_NAME} start= auto | Out-Null }} catch {{}}"
    ));
    if let Some(kynthos) = extras.kynthos_exe {
        s.push_str(&firewall_lines(kynthos, pad)?);
    }
    let mut line = |text: String| {
        s.push_str(pad);
        s.push_str(&text);
        s.push('\n');
    };
    if let Some(sid) = extras.user_sid {
        line(format!(
            "try {{ $sd = (& {sc} sdshow {SERVICE_NAME} | Out-String).Trim(); \
             if ($sd -and $sd -notmatch '{sid}') {{ $ace = '(A;;{SERVICE_RIGHTS};;;{sid})'; \
             $i = $sd.IndexOf('S:'); if ($i -ge 0) {{ $new = $sd.Insert($i, $ace) }} else {{ $new = $sd + $ace }}; \
             & {sc} sdset {SERVICE_NAME} $new | Out-Null }} }} catch {{}}"
        ));
    }
    Ok(s)
}

/// PowerShell lines to stop each existing service in `OTHER_SERVICE_NAMES` and switch its start
/// type to manual before installing our own engine, keeping the old start type and running state
/// per service for rollback. If stopping or updating any existing service fails, sets `$beforeOk =
/// $false` and `$code = EXIT_STOP_OTHER_HOST` so the installer never runs and already-stopped
/// services are restored.
pub fn stop_other_host_lines(pad: &str) -> Result<String, String> {
    let sc = system_tool("sc.exe")?;
    let names = OTHER_SERVICE_NAMES
        .iter()
        .map(|n| ps_quote(n))
        .collect::<Result<Vec<_>, _>>()?
        .join(",");
    let mut s = String::new();
    let mut line = |text: String| {
        s.push_str(pad);
        s.push_str(&text);
        s.push('\n');
    };
    line("$stoppedOthers = @()".into());
    line(format!("foreach ($otherSvc in @({names})) {{"));
    line("  try {".into());
    line("    $svcObj = Get-Service -Name $otherSvc -ErrorAction SilentlyContinue".into());
    line("    if ($svcObj) {".into());
    line(
        "      $otherWasRunning = ($svcObj.Status -eq 'Running' -or $svcObj.Status -eq 'StartPending')"
            .into(),
    );
    line("      $otherOldStart = $null".into());
    line(
        "      $cim = Get-CimInstance -ClassName Win32_Service -Filter (\"Name='\" + $otherSvc + \"'\") -ErrorAction SilentlyContinue"
            .into(),
    );
    line("      if ($cim) {".into());
    line(
        "        if ($cim.StartMode -eq 'Auto') { $otherOldStart = if ($cim.DelayedAutoStart) { 'delayed-auto' } else { 'auto' } }"
            .into(),
    );
    line("        elseif ($cim.StartMode -eq 'Manual') { $otherOldStart = 'demand' }".into());
    line("        elseif ($cim.StartMode -eq 'Disabled') { $otherOldStart = 'disabled' }".into());
    line("      }".into());
    line("      if (-not $otherOldStart) {".into());
    line(format!("        $qc = (& {sc} qc $otherSvc | Out-String)"));
    line(
        "        if ($qc -match 'AUTO_START.*DELAYED') { $otherOldStart = 'delayed-auto' }".into(),
    );
    line("        elseif ($qc -match 'AUTO_START') { $otherOldStart = 'auto' }".into());
    line("        elseif ($qc -match 'DEMAND_START') { $otherOldStart = 'demand' }".into());
    line("        elseif ($qc -match 'DISABLED') { $otherOldStart = 'disabled' }".into());
    line("      }".into());
    line(
        "      $stoppedOthers += @{ Name = $otherSvc; OldStart = $otherOldStart; WasRunning = $otherWasRunning }"
            .into(),
    );
    line(
        "      if ($svcObj.Status -ne 'Stopped') { Stop-Service -Name $otherSvc -Force -ErrorAction Stop }"
            .into(),
    );
    line("      $svcCheck = Get-Service -Name $otherSvc -ErrorAction SilentlyContinue".into());
    line(
        "      if ($svcCheck -and $svcCheck.Status -ne 'Stopped') { throw \"Could not stop $otherSvc\" }"
            .into(),
    );
    line(format!(
        "      & {sc} config $otherSvc start= demand | Out-Null"
    ));
    line(
        "      if ($LASTEXITCODE -ne 0) { throw \"Could not change $otherSvc start type\" }".into(),
    );
    line("    }".into());
    line("  } catch {".into());
    line(format!("    $code = {EXIT_STOP_OTHER_HOST}"));
    line("    $beforeOk = $false".into());
    line("    break".into());
    line("  }".into());
    line("}".into());
    Ok(s)
}

/// PowerShell lines to restore each stopped service's old start type and start it again if our
/// engine install failed (or stopping another service failed).
pub fn restore_other_host_lines(pad: &str) -> Result<String, String> {
    let sc = system_tool("sc.exe")?;
    let mut s = String::new();
    let mut line = |text: String| {
        s.push_str(pad);
        s.push_str(&text);
        s.push('\n');
    };
    line("foreach ($entry in $stoppedOthers) {".into());
    line("  if ($entry.OldStart) {".into());
    line(format!(
        "    try {{ & {sc} config $entry.Name start= $entry.OldStart | Out-Null }} catch {{}}"
    ));
    line("  }".into());
    line("  if ($entry.WasRunning) {".into());
    line(
        "    try { Start-Service -Name $entry.Name -ErrorAction SilentlyContinue } catch {}".into(),
    );
    line("  }".into());
    line("}".into());
    Ok(s)
}

pub fn build_script(plan: &InstallPlan<'_>) -> Result<String, String> {
    let before = if plan.stop_other_host {
        stop_other_host_lines("      ")?
    } else {
        String::new()
    };
    let after = extras_lines(&plan.extras, "        ")?;
    let failure = if plan.stop_other_host {
        restore_other_host_lines("        ")?
    } else {
        String::new()
    };
    let id = staged::new_stage_id();
    staged::build_script_with_hooks(
        &StagedRun {
            source: plan.installer,
            sha256: plan.sha256,
            signers: plan.signers,
            kind: Kind::Exe,
            args: &INSTALLER_ARGS,
            after_success: &after,
            stage_id: &id,
        },
        &StagedHooks {
            before_install: &before,
            after_failure: &failure,
        },
    )
}

/// A script that only does the extras (no installer): used where the engine is already there.
pub fn build_extras_script(extras: &Extras<'_>) -> Result<String, String> {
    let mut s = String::from("$ErrorActionPreference = 'Continue'\n");
    s.push_str(&extras_lines(extras, "")?);
    s.push_str("exit 0\n");
    Ok(s)
}

/// PowerShell's `-EncodedCommand` format: base64 of UTF-16LE.
pub fn encode_command(script: &str) -> String {
    let bytes: Vec<u8> = script
        .encode_utf16()
        .flat_map(|u| u.to_le_bytes())
        .collect();
    base64::engine::general_purpose::STANDARD.encode(bytes)
}

pub fn powershell_params(script: &str) -> String {
    format!(
        "-NoProfile -NonInteractive -ExecutionPolicy Bypass -EncodedCommand {}",
        encode_command(script)
    )
}

/// `whoami /user /fo csv /nh` prints `"DOMAIN\name","S-1-5-21-..."`.
pub fn parse_whoami_sid(output: &str) -> Option<String> {
    let last = output.trim().rsplit(',').next()?;
    let sid = last.trim().trim_matches('"');
    is_valid_sid(sid).then(|| sid.to_string())
}

pub fn current_user_sid() -> Option<String> {
    use std::os::windows::process::CommandExt;
    let out = std::process::Command::new(system32_dir().join("whoami.exe"))
        .args(["/user", "/fo", "csv", "/nh"])
        .creation_flags(0x0800_0000)
        .output()
        .ok()?;
    parse_whoami_sid(&String::from_utf8_lossy(&out.stdout))
}

async fn run_script(script: String) -> Result<ExitOutcome, ElevateError> {
    let params = powershell_params(&script);
    let code =
        tokio::task::spawn_blocking(move || run_elevated_and_wait(&powershell_exe(), &params))
            .await
            .map_err(|e| ElevateError::Wait(e.to_string()))??;
    Ok(map_exit_code(code))
}

/// Runs the install (one permission question) and maps the exit code.
pub async fn run(plan: InstallPlan<'_>) -> Result<ExitOutcome, ElevateError> {
    let script = build_script(&plan).map_err(ElevateError::Start)?;
    run_script(script).await
}

/// Runs only the extras (service start type, firewall, service rights) with one permission
/// question. For a PC whose engine was installed by hand, or when LAN mode is turned on.
pub async fn run_extras(extras: Extras<'_>) -> Result<ExitOutcome, ElevateError> {
    let script = build_extras_script(&extras).map_err(ElevateError::Start)?;
    run_script(script).await
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    const SHA: &str = "7b3500ec0c774644ce5a435a48f61c046c48494d0f18b67afa0b3561931794b7";
    const SID: &str = "S-1-5-21-1111111111-2222222222-3333333333-1001";

    fn plan<'a>(p: &'a Path, e: &'a Path) -> InstallPlan<'a> {
        InstallPlan {
            installer: p,
            sha256: SHA,
            signers: &["SignPath Foundation"],
            extras: Extras {
                user_sid: Some(SID),
                kynthos_exe: Some(e),
            },
            stop_other_host: false,
        }
    }

    #[test]
    fn the_script_checks_the_staged_copy_before_it_runs_the_installer() {
        let p = PathBuf::from(r"C:\ProgramData\Kynthos\engine\2.0.0\setup.exe");
        let e = PathBuf::from(r"C:\Program Files\Kynthos\Kynthos.exe");
        let s = build_script(&plan(&p, &e)).unwrap();
        let hash_at = s.find("Get-FileHash").unwrap();
        let sig_at = s.find("Get-AuthenticodeSignature").unwrap();
        let run_at = s.find("Start-Process").unwrap();
        assert!(hash_at < sig_at && sig_at < run_at);
        assert!(s.contains(SHA));
        assert!(s.contains("'/qn','/norestart'"));
        assert!(s.contains("$code = 9001"));
        assert!(s.trim_end().ends_with("exit $code"));
    }

    #[test]
    fn the_extras_only_run_after_a_successful_install() {
        let p = PathBuf::from("a.exe");
        let e = PathBuf::from("Kynthos.exe");
        let s = build_script(&plan(&p, &e)).unwrap();
        let gate = s.find("if ($code -eq 0 -or $code -eq 3010)").unwrap();
        for needle in [
            "config ApolloService start= auto",
            "firewall add rule",
            "sdset",
        ] {
            assert!(s.find(needle).unwrap() > gate, "{needle}");
        }
        assert!(s.contains(&format!("localport={REMOTE_API_PORT}")));
        assert!(s.contains(&format!("localport={MDNS_PORT}")));
        assert!(s.contains(&format!("localport={BEACON_PORT}")));
        assert!(s.contains(SID));
    }

    #[test]
    fn firewall_rules_admit_only_the_home_network() {
        let e = PathBuf::from("Kynthos.exe");
        let lines = extras_lines(
            &Extras {
                user_sid: None,
                kynthos_exe: Some(&e),
            },
            "",
        )
        .unwrap();
        let adds: Vec<&str> = lines.lines().filter(|l| l.contains("add rule")).collect();
        assert_eq!(adds.len(), 3);
        for l in &adds {
            assert!(l.contains("profile=private,domain,public"), "{l}");
            if l.contains("name=\"Kynthos\"") {
                assert!(l.contains("remoteip=localsubnet,100.64.0.0/10 "), "{l}");
            } else {
                assert!(l.contains("remoteip=localsubnet "), "{l}");
                assert!(!l.contains("100.64.0.0/10"), "{l}");
            }
        }
    }

    #[test]
    fn system_programs_in_the_elevated_script_are_absolute() {
        let e = PathBuf::from("Kynthos.exe");
        let s = build_extras_script(&Extras {
            user_sid: Some(SID),
            kynthos_exe: Some(&e),
        })
        .unwrap();
        assert!(!s.contains("& netsh") && !s.contains("& sc.exe"));
        assert!(s.contains("netsh.exe' advfirewall") && s.contains("sc.exe' sdset"));
    }

    #[test]
    fn the_firewall_only_script_touches_nothing_but_the_firewall() {
        let e = PathBuf::from(r"C:\Program Files\Kynthos\Kynthos.exe");
        let s = build_firewall_script(&e).unwrap();
        assert!(
            s.contains("firewall add rule")
                && s.contains("remoteip=localsubnet,100.64.0.0/10 ")
                && s.contains("remoteip=localsubnet protocol=udp")
        );
        for other in ["sc.exe", "sdset", "Start-Process", "Copy-Item"] {
            assert!(!s.contains(other), "{other}");
        }
        assert!(s.trim_end().ends_with("exit 0"));
    }

    #[test]
    fn the_extras_script_has_no_installer_in_it() {
        let e = PathBuf::from("Kynthos.exe");
        let s = build_extras_script(&Extras {
            user_sid: Some(SID),
            kynthos_exe: Some(&e),
        })
        .unwrap();
        assert!(!s.contains("Start-Process") && !s.contains("Copy-Item"));
        assert!(s.contains("firewall add rule") && s.contains("sdset"));
        assert!(s.trim_end().ends_with("exit 0"));
    }

    #[test]
    fn quotes_in_paths_are_escaped() {
        let p = PathBuf::from("C:\\Bob's\\a.exe");
        let s = build_script(&InstallPlan {
            installer: &p,
            sha256: SHA,
            signers: &["SignPath Foundation"],
            extras: Extras::default(),
            stop_other_host: false,
        })
        .unwrap();
        assert!(s.contains("'C:\\Bob''s\\a.exe'"));
        assert!(!s.contains("sdset") && !s.contains("firewall"));
    }

    #[test]
    fn a_curly_quote_in_the_firewall_program_path_is_escaped_too() {
        let e = PathBuf::from("C:\\x\u{2019};calc;\u{2019}\\Kynthos.exe");
        let lines = extras_lines(
            &Extras {
                user_sid: None,
                kynthos_exe: Some(&e),
            },
            "",
        )
        .unwrap();
        assert!(lines.contains("x\u{2019}\u{2019};calc;\u{2019}\u{2019}"));
    }

    #[test]
    fn bad_hash_or_sid_is_refused() {
        let p = PathBuf::from("a.exe");
        let bad_hash = InstallPlan {
            installer: &p,
            sha256: "abc",
            signers: &["x"],
            extras: Extras::default(),
            stop_other_host: false,
        };
        assert!(build_script(&bad_hash).is_err());
        let bad_sid = InstallPlan {
            installer: &p,
            sha256: SHA,
            signers: &["x"],
            extras: Extras {
                user_sid: Some("S-1-5-21-1'; calc"),
                kynthos_exe: None,
            },
            stop_other_host: false,
        };
        assert!(build_script(&bad_sid).is_err());
    }

    #[test]
    fn the_encoded_command_round_trips_as_utf16le() {
        let enc = encode_command("exit 3");
        let raw = base64::engine::general_purpose::STANDARD
            .decode(enc)
            .unwrap();
        let units: Vec<u16> = raw
            .chunks(2)
            .map(|c| u16::from_le_bytes([c[0], c[1]]))
            .collect();
        assert_eq!(String::from_utf16(&units).unwrap(), "exit 3");
        assert!(powershell_params("x").contains("-EncodedCommand"));
    }

    #[test]
    fn whoami_output_gives_the_sid() {
        let out = format!("\"PC\\someone\",\"{SID}\"\r\n");
        assert_eq!(parse_whoami_sid(&out).as_deref(), Some(SID));
        assert_eq!(parse_whoami_sid("garbage"), None);
        assert!(is_valid_sid(SID));
        assert!(!is_valid_sid("S-1-5-21-1;calc"));
    }

    #[test]
    fn stopping_both_other_services_happens_before_install_and_restores_per_service_on_failure() {
        let p = PathBuf::from("a.exe");
        let e = PathBuf::from("Kynthos.exe");
        let mut pl = plan(&p, &e);
        pl.stop_other_host = true;
        let s = build_script(&pl).unwrap();
        let sig = s.find("Get-AuthenticodeSignature").unwrap();
        let stop = s
            .find("Stop-Service -Name $otherSvc -Force -ErrorAction Stop")
            .unwrap();
        let manual = s.find("config $otherSvc start= demand").unwrap();
        let start_proc = s.find("Start-Process").unwrap();
        let gate = s.find("if ($code -eq 0 -or $code -eq 3010)").unwrap();
        let restore_start = s.find("config $entry.Name start= $entry.OldStart").unwrap();
        let restart = s.find("Start-Service -Name $entry.Name").unwrap();

        for name in OTHER_SERVICE_NAMES {
            assert!(s.contains(&format!("'{name}'")), "missing {name}");
        }
        assert!(s.contains("$stoppedOthers += @{ Name = $otherSvc"));
        assert!(s.contains(&format!("$code = {EXIT_STOP_OTHER_HOST}")));
        assert!(s.contains("$beforeOk = $false"));
        assert!(!s.contains("Stop-Service -Name $otherSvc -Force -ErrorAction SilentlyContinue"));
        assert!(sig < stop && stop < manual && manual < start_proc && start_proc < gate);
        assert!(gate < restore_start && restore_start < restart);
        assert!(!s.to_lowercase().contains("uninstall"));
        assert!(!s.contains("Remove-Item -LiteralPath $otherSvc"));

        let without = build_script(&plan(&p, &e)).unwrap();
        for name in OTHER_SERVICE_NAMES {
            assert!(!without.contains(name), "unexpected {name}");
        }
    }
}
