//! "Fix it for me": the ordered repair steps, and the exact text of the privileged steps.
//!
//! Anything that changes the PC (service, firewall, installer) runs through the `CommandRunner`,
//! `Elevator` and `EngineInstaller` traits. Tests use fakes; `grant_restart_rights_plan` only
//! returns the steps, it never runs them.

use crate::engine::{
    SERVICE_NAME, firewall_rules, has_allow_rule_for, has_lan_rule, service_state_for,
};
use crate::report::ServiceState;
use crate::sys::{CommandRunner, EXIT_UAC_CANCELLED, Elevator, quote_arg};
use crate::types::{FixRun, FixStep, HealthError};
use std::path::Path;

// ---------------------------------------------------------------------------------------------
// One-time elevated step (Decision 2): let the Kynthos user start and stop ApolloService
// ---------------------------------------------------------------------------------------------

/// Service rights granted: query config (LC), start (RP), stop (WP), query status (LO), read the
/// security descriptor (RC). Nothing that changes the service itself.
pub const RESTART_RIGHTS: &str = "LCRPWPLORC";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PlanStep {
    pub description: String,
    pub program: String,
    pub args: Vec<String>,
}

impl PlanStep {
    /// The command as a person would type it (for "copy details" and review).
    pub fn command_text(&self) -> String {
        std::iter::once(self.program.clone())
            .chain(self.args.iter().map(|a| quote_arg(a)))
            .collect::<Vec<_>>()
            .join(" ")
    }
}

pub fn is_valid_sid(sid: &str) -> bool {
    let Some(rest) = sid.strip_prefix("S-1-") else {
        return false;
    };
    let parts: Vec<&str> = rest.split('-').collect();
    parts.len() >= 2
        && parts
            .iter()
            .all(|p| !p.is_empty() && p.len() <= 10 && p.chars().all(|c| c.is_ascii_digit()))
}

pub fn grant_ace(sid: &str) -> String {
    format!("(A;;{RESTART_RIGHTS};;;{sid})")
}

fn rights_tokens(rights: &str) -> Vec<&str> {
    rights
        .as_bytes()
        .chunks(2)
        .filter_map(|c| std::str::from_utf8(c).ok())
        .collect()
}

/// True when the descriptor already lets `sid` start and stop the service.
fn already_granted(dacl: &str, sid: &str) -> bool {
    dacl.split('(').skip(1).any(|ace| {
        let f: Vec<&str> = ace.trim_end_matches(')').split(';').collect();
        f.len() >= 6 && f[0] == "A" && f[5] == sid && {
            let tokens = rights_tokens(f[2]);
            tokens.contains(&"RP") && tokens.contains(&"WP")
        }
    })
}

/// Adds the start/stop ACE for `sid` to a service security descriptor (as printed by `sc sdshow`).
/// Keeps every existing entry and the audit (S:) section; adding twice changes nothing.
pub fn add_service_grant(current_sddl: &str, sid: &str) -> Result<String, String> {
    if !is_valid_sid(sid) {
        return Err(format!("not a valid SID: {sid}"));
    }
    let sddl = current_sddl.trim();
    if !sddl.starts_with("D:") {
        return Err("security descriptor does not start with D:".into());
    }
    let (dacl, sacl) = match sddl.find("S:") {
        Some(i) => (&sddl[..i], &sddl[i..]),
        None => (sddl, ""),
    };
    if already_granted(dacl, sid) {
        return Ok(sddl.to_string());
    }
    Ok(format!("{dacl}{}{sacl}", grant_ace(sid)))
}

/// The privileged steps of the one-time grant, exactly as they will run elevated.
pub fn grant_restart_rights_plan(sid: &str, current_sddl: &str) -> Result<Vec<PlanStep>, String> {
    let new_sddl = add_service_grant(current_sddl, sid)?;
    if new_sddl == current_sddl.trim() {
        return Ok(vec![]);
    }
    Ok(vec![PlanStep {
        description:
            "Let this Windows user start and stop the streaming engine without asking again".into(),
        program: "sc.exe".into(),
        args: vec!["sdset".into(), SERVICE_NAME.into(), new_sddl],
    }])
}

fn is_safe_service_name(name: &str) -> bool {
    !name.is_empty()
        && name
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '-'))
}

/// True when the current Windows user already has start and stop rights on `service_name`.
pub fn has_restart_rights_for(runner: &dyn CommandRunner, service_name: &str) -> bool {
    if !is_safe_service_name(service_name) {
        return false;
    }
    let Ok(show) = runner.run("sc.exe", &["sdshow".into(), service_name.into()]) else {
        return false;
    };
    let Ok(sid) = current_user_sid(runner) else {
        return false;
    };
    grant_restart_rights_plan(&sid, show.stdout.trim()).is_ok_and(|plan| plan.is_empty())
}

/// Reads (does not change) the current descriptor and the user's SID, then builds the plan.
pub fn plan_grant_for_this_pc(runner: &dyn CommandRunner) -> Result<Vec<PlanStep>, HealthError> {
    let show = runner
        .run("sc.exe", &["sdshow".into(), SERVICE_NAME.into()])
        .map_err(HealthError::internal)?;
    let sid = current_user_sid(runner)?;
    grant_restart_rights_plan(&sid, show.stdout.trim()).map_err(|e| {
        HealthError::new("sddl", "Kynthos could not prepare the permission change.").with_details(e)
    })
}

pub fn parse_whoami_sid(csv: &str) -> Option<String> {
    let last = csv.trim().rsplit(',').next()?.trim().trim_matches('"');
    is_valid_sid(last).then(|| last.to_string())
}

pub fn current_user_sid(runner: &dyn CommandRunner) -> Result<String, HealthError> {
    let out = runner
        .run(
            "whoami.exe",
            &["/user".into(), "/fo".into(), "csv".into(), "/nh".into()],
        )
        .map_err(HealthError::internal)?;
    parse_whoami_sid(&out.stdout).ok_or_else(|| {
        HealthError::new(
            "noSid",
            "Kynthos could not tell which Windows user you are.",
        )
    })
}

/// Runs plan steps through UAC. For WP-A's one-time elevated step; not called by Health itself.
pub fn apply_plan(elevator: &dyn Elevator, plan: &[PlanStep]) -> Result<(), HealthError> {
    for step in plan {
        let code = elevator
            .run_elevated(&step.program, &step.args)
            .map_err(|e| {
                HealthError::new("cannotStart", "Windows would not start the step.")
                    .with_details(e.to_string())
            })?;
        match code {
            0 => {}
            EXIT_UAC_CANCELLED => {
                return Err(HealthError::new(
                    "cancelled",
                    "You chose not to allow it. No changes were made.",
                ));
            }
            other => {
                return Err(HealthError::new("stepFailed", "A step did not finish.")
                    .with_details(format!("{} exited with {other}", step.command_text())));
            }
        }
    }
    Ok(())
}

pub fn restart_plan() -> Vec<PlanStep> {
    ["stop", "start"]
        .iter()
        .map(|verb| PlanStep {
            description: format!(
                "{} the streaming engine",
                if *verb == "stop" { "Stop" } else { "Start" }
            ),
            program: "sc.exe".into(),
            args: vec![(*verb).into(), SERVICE_NAME.into()],
        })
        .collect()
}

/// Folders a program may live in for Kynthos to open the firewall for it as administrator.
fn program_files_roots() -> Vec<std::path::PathBuf> {
    let mut roots: Vec<std::path::PathBuf> = ["ProgramFiles", "ProgramFiles(x86)", "ProgramW6432"]
        .iter()
        .filter_map(std::env::var_os)
        .map(std::path::PathBuf::from)
        .collect();
    if roots.is_empty() {
        roots.push(std::path::PathBuf::from(r"C:\Program Files"));
    }
    roots
}

/// The engine program the firewall step may open: named `sunshine.exe`, inside Program Files
/// (which only administrators can write), and made of plain path characters.
pub fn is_trusted_engine_exe(exe: &Path) -> bool {
    let name_ok = exe
        .file_name()
        .is_some_and(|n| n.eq_ignore_ascii_case("sunshine.exe"));
    let text = exe.to_string_lossy();
    let chars_ok = text.chars().all(|c| {
        c.is_ascii_alphanumeric() || matches!(c, ' ' | '\\' | ':' | '.' | '-' | '_' | '(' | ')')
    });
    let lower = text.to_ascii_lowercase();
    let no_up = !lower.contains("..");
    let inside = program_files_roots().iter().any(|root| {
        let r = root.to_string_lossy().to_ascii_lowercase();
        let r = r.trim_end_matches('\\');
        lower.starts_with(&format!("{r}\\"))
    });
    name_ok && chars_ok && no_up && inside
}

/// The one elevated step that adds the engine's firewall rules. The commands are written out
/// here (no script from the engine's folder is ever run as administrator), and only for an
/// engine program that passes `is_trusted_engine_exe`.
pub fn firewall_repair_plan(engine_exe: &Path) -> Result<Vec<PlanStep>, String> {
    if !is_trusted_engine_exe(engine_exe) {
        return Err(
            "Kynthos only repairs the firewall for an engine installed in Program Files.".into(),
        );
    }
    let program = kynthos_setup::elevate::ps_quote(&engine_exe.to_string_lossy())?;
    let netsh = kynthos_setup::elevate::ps_quote(
        &kynthos_setup::elevate::system32_dir()
            .join("netsh.exe")
            .to_string_lossy(),
    )?;
    let mut script = String::new();
    for proto in ["tcp", "udp"] {
        script.push_str(&format!(
            "& {netsh} advfirewall firewall add rule name=Apollo dir=in action=allow protocol={proto} program=$({program}) enable=yes | Out-Null; if ($LASTEXITCODE -ne 0) {{ exit $LASTEXITCODE }}\n"
        ));
    }
    script.push_str("exit 0\n");
    Ok(vec![powershell_step(
        "Add the Windows Firewall rule for the streaming engine",
        &script,
    )])
}

/// One elevated step that runs a written-out script with the absolute Windows PowerShell.
fn powershell_step(description: &str, script: &str) -> PlanStep {
    PlanStep {
        description: description.into(),
        program: kynthos_setup::elevate::powershell_exe(),
        args: vec![
            "-NoProfile".into(),
            "-NonInteractive".into(),
            "-ExecutionPolicy".into(),
            "Bypass".into(),
            "-EncodedCommand".into(),
            kynthos_setup::install_engine::encode_command(script),
        ],
    }
}

/// A program the Kynthos firewall rules may name: an absolute `.exe` path made of plain path
/// characters (letters, digits, spaces and `\ : . - _ ( )`), with no `..`.
pub fn is_plausible_kynthos_exe(exe: &Path) -> bool {
    let text = exe.to_string_lossy();
    let ends_ok = text.to_ascii_lowercase().ends_with(".exe");
    let chars_ok = text.chars().all(|c| {
        c.is_alphanumeric() || matches!(c, ' ' | '\\' | ':' | '.' | '-' | '_' | '(' | ')')
    });
    exe.is_absolute() && ends_ok && chars_ok && !text.contains("..")
}

/// The one elevated step that adds the Kynthos rules (remote API, discovery, beacon). The script is
/// the same one the LAN switch runs (`kynthos-setup`), with absolute system program paths.
pub fn kynthos_firewall_plan(kynthos_exe: &Path) -> Result<Vec<PlanStep>, String> {
    if !is_plausible_kynthos_exe(kynthos_exe) {
        return Err("Kynthos could not tell where its own program is.".into());
    }
    let script = kynthos_setup::install_engine::build_firewall_script(kynthos_exe)?;
    Ok(vec![powershell_step(
        "Add the Windows Firewall rules for phones and TVs",
        &script,
    )])
}

fn kynthos_rules_in_place(runner: &dyn CommandRunner, kynthos_exe: &Path) -> Option<bool> {
    let rules = firewall_rules(runner)?;
    Some(
        ["Kynthos", "Kynthos beacon", "Kynthos discovery"]
            .iter()
            .all(|name| has_lan_rule(&rules, name, Some(kynthos_exe))),
    )
}

/// Adds the Kynthos home network rules (one prompt) when they are missing, then checks they exist.
pub fn repair_kynthos_firewall(
    runner: &dyn CommandRunner,
    elevator: &dyn Elevator,
    kynthos_exe: &Path,
) -> StepResult {
    match kynthos_rules_in_place(runner, kynthos_exe) {
        None => return StepResult::failed("Windows Firewall could not be read."),
        Some(true) => return StepResult::ok("The rules for phones and TVs are already in place."),
        Some(false) => {}
    }
    let plan = match kynthos_firewall_plan(kynthos_exe) {
        Ok(plan) => plan,
        Err(why) => return StepResult::failed(why),
    };
    match apply_plan(elevator, &plan) {
        Err(e) => StepResult::failed(e.message),
        Ok(()) if kynthos_rules_in_place(runner, kynthos_exe) == Some(true) => {
            StepResult::ok("Added the missing firewall rules for phones and TVs.")
        }
        Ok(()) => StepResult::failed("The firewall rules for phones and TVs could not be added."),
    }
}

/// The firewall step of "Fix it for me": the engine rule always, and the Kynthos rules when
/// `kynthos_exe` is given (the caller passes it only when LAN mode is on and those rules are bad).
/// Stops at the first failure so the person is not asked a second question for nothing.
pub fn repair_firewall_rules(
    runner: &dyn CommandRunner,
    elevator: &dyn Elevator,
    engine_exe: &Path,
    kynthos_exe: Option<&Path>,
) -> StepResult {
    let engine = repair_firewall(runner, elevator, engine_exe);
    let Some(kynthos) = kynthos_exe else {
        return engine;
    };
    if !engine.ok {
        return engine;
    }
    repair_kynthos_firewall(runner, elevator, kynthos)
}

// ---------------------------------------------------------------------------------------------
// Engine installer seam (WP-A's `install_engine`)
// ---------------------------------------------------------------------------------------------

pub trait EngineInstaller: Send + Sync {
    /// Installs (or reinstalls) the pinned engine version.
    fn install(&self, version: &str) -> Result<(), HealthError>;
}

/// Reinstalls through the setup engine (`kynthos-setup`), so it works the same in fake
/// mode (`KYNTHOS_SETUP_MODE=fake`, a pretend installer) and real mode (one Windows question).
/// Blocking: call it from a plain or blocking thread, never from async code.
pub struct SetupInstaller;

impl EngineInstaller for SetupInstaller {
    fn install(&self, version: &str) -> Result<(), HealthError> {
        let Some(rt) = kynthos_setup::runtime() else {
            return Err(HealthError::new(
                "installerUnavailable",
                "Reinstalling is not available right now. Close and open Kynthos again.",
            ));
        };
        tauri::async_runtime::block_on(rt.reinstall_engine(version))
            .map(|_restart_needed| {
                // A reinstalled engine may have a new certificate: trust it afresh.
                kynthos_apollo::host_pin::clear_pin();
            })
            .map_err(|e| HealthError::new(e.code, e.message))
    }
}

// ---------------------------------------------------------------------------------------------
// Fix it for me
// ---------------------------------------------------------------------------------------------

pub const FIX_STEP_IDS: [&str; 4] = [
    "restartEngine",
    "checkFirewall",
    "checkPhoneReach",
    "reinstallEngine",
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StepResult {
    pub ok: bool,
    pub message: String,
}

impl StepResult {
    pub fn ok(message: impl Into<String>) -> Self {
        Self {
            ok: true,
            message: message.into(),
        }
    }
    pub fn failed(message: impl Into<String>) -> Self {
        Self {
            ok: false,
            message: message.into(),
        }
    }
}

pub trait FixEnv {
    fn restart_engine(&self) -> StepResult;
    fn check_firewall(&self) -> StepResult;
    fn check_phone_reach(&self) -> StepResult;
    fn reinstall_engine(&self) -> StepResult;
    /// True while something fixable is still wrong.
    fn needs_fix(&self) -> bool;
}

pub fn new_run(id: String) -> FixRun {
    FixRun {
        id,
        steps: FIX_STEP_IDS
            .iter()
            .map(|id| FixStep {
                id: (*id).into(),
                status: "todo".into(),
                message: String::new(),
            })
            .collect(),
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FixOutcome {
    /// Nothing fixable is wrong any more.
    pub fixed: bool,
    /// Id of the step after which everything worked (None if nothing was needed or nothing helped).
    pub fixed_by: Option<String>,
}

fn set_step(
    run: &mut FixRun,
    index: usize,
    status: &str,
    message: &str,
    on_progress: &mut dyn FnMut(&FixStep),
) {
    run.steps[index].status = status.into();
    run.steps[index].message = message.into();
    on_progress(&run.steps[index]);
}

/// Runs the steps in order and stops as soon as nothing fixable is wrong; the rest are skipped.
pub fn run_fix(
    env: &dyn FixEnv,
    run: &mut FixRun,
    on_progress: &mut dyn FnMut(&FixStep),
) -> FixOutcome {
    if !env.needs_fix() {
        for i in 0..run.steps.len() {
            set_step(run, i, "skipped", "Nothing needed fixing.", on_progress);
        }
        return FixOutcome {
            fixed: true,
            fixed_by: None,
        };
    }
    for i in 0..run.steps.len() {
        set_step(run, i, "active", "", on_progress);
        let result = match run.steps[i].id.as_str() {
            "restartEngine" => env.restart_engine(),
            "checkFirewall" => env.check_firewall(),
            "checkPhoneReach" => env.check_phone_reach(),
            _ => env.reinstall_engine(),
        };
        set_step(
            run,
            i,
            if result.ok { "done" } else { "failed" },
            &result.message,
            on_progress,
        );
        if !env.needs_fix() {
            let fixed_by = run.steps[i].id.clone();
            for j in (i + 1)..run.steps.len() {
                set_step(
                    run,
                    j,
                    "skipped",
                    "Not needed, everything works now.",
                    on_progress,
                );
            }
            return FixOutcome {
                fixed: true,
                fixed_by: Some(fixed_by),
            };
        }
    }
    FixOutcome {
        fixed: false,
        fixed_by: None,
    }
}

/// The line "What Kynthos fixed on its own" shows for a successful run.
pub fn history_title(step_id: &str) -> &'static str {
    match step_id {
        "restartEngine" => "Restarted the streaming engine",
        "checkFirewall" => "Fixed the Windows Firewall rule",
        "checkPhoneReach" => "Fixed the phone and TV connection",
        _ => "Reinstalled the streaming engine",
    }
}

// ---------------------------------------------------------------------------------------------
// Real step implementations (all through the traits)
// ---------------------------------------------------------------------------------------------

fn wait_for_state(
    runner: &dyn CommandRunner,
    service_name: &str,
    want: ServiceState,
    attempts: u32,
    sleep: &dyn Fn(),
) -> bool {
    for attempt in 0..attempts {
        if service_state_for(runner, service_name) == want {
            return true;
        }
        if attempt + 1 < attempts {
            sleep();
        }
    }
    false
}

const ACCESS_DENIED: i32 = 5;
const SERVICE_NOT_ACTIVE: i32 = 1062;

/// Restart without a prompt when the grant from Decision 2 is in place; one UAC prompt if not.
pub fn restart_service(
    runner: &dyn CommandRunner,
    elevator: &dyn Elevator,
    attempts: u32,
    sleep: &dyn Fn(),
) -> StepResult {
    restart_service_named(runner, elevator, SERVICE_NAME, attempts, sleep)
}

/// Restart `service_name` without a prompt when restart rights are granted; one UAC prompt if not.
pub fn restart_service_named(
    runner: &dyn CommandRunner,
    elevator: &dyn Elevator,
    service_name: &str,
    attempts: u32,
    sleep: &dyn Fn(),
) -> StepResult {
    if !is_safe_service_name(service_name) {
        return StepResult::failed("The streaming host service name looks wrong.");
    }
    let verbs = |verb: &str| runner.run("sc.exe", &[verb.into(), service_name.into()]);
    let stop = verbs("stop");
    let denied = matches!(&stop, Ok(o) if o.code == ACCESS_DENIED);
    if denied {
        return restart_elevated(runner, elevator, service_name, attempts, sleep);
    }
    match stop {
        Ok(o) if o.code == 0 || o.code == SERVICE_NOT_ACTIVE => {}
        Ok(o) => {
            return StepResult::failed(format!(
                "Windows would not stop the engine (code {}).",
                o.code
            ));
        }
        Err(e) => return StepResult::failed(format!("Could not talk to Windows services: {e}")),
    }
    if !wait_for_state(runner, service_name, ServiceState::Stopped, attempts, sleep) {
        return StepResult::failed("The engine did not stop in time.");
    }
    match verbs("start") {
        Ok(o) if o.code == 0 => {}
        Ok(o) if o.code == ACCESS_DENIED => {
            return restart_elevated(runner, elevator, service_name, attempts, sleep);
        }
        Ok(o) => {
            return StepResult::failed(format!(
                "Windows would not start the engine (code {}).",
                o.code
            ));
        }
        Err(e) => return StepResult::failed(format!("Could not talk to Windows services: {e}")),
    }
    if wait_for_state(runner, service_name, ServiceState::Running, attempts, sleep) {
        StepResult::ok("Restarted the streaming engine.")
    } else {
        StepResult::failed("The engine did not start in time.")
    }
}

fn restart_elevated(
    runner: &dyn CommandRunner,
    elevator: &dyn Elevator,
    service_name: &str,
    attempts: u32,
    sleep: &dyn Fn(),
) -> StepResult {
    let args = vec![
        "/c".to_string(),
        format!("net stop {service_name} & net start {service_name}"),
    ];
    match elevator.run_elevated("cmd.exe", &args) {
        Ok(0) => {
            if wait_for_state(runner, service_name, ServiceState::Running, attempts, sleep) {
                StepResult::ok("Restarted the streaming engine (you approved one prompt).")
            } else {
                StepResult::failed("The engine did not start in time.")
            }
        }
        Ok(EXIT_UAC_CANCELLED) => {
            StepResult::failed("You chose not to allow it. No changes were made.")
        }
        Ok(code) => StepResult::failed(format!(
            "Windows would not restart the engine (code {code})."
        )),
        Err(e) => StepResult::failed(format!("Windows would not start the step: {e}")),
    }
}

/// Makes sure Windows Firewall has an allow rule for the engine; adds it (one prompt) if missing.
pub fn repair_firewall(
    runner: &dyn CommandRunner,
    elevator: &dyn Elevator,
    engine_exe: &Path,
) -> StepResult {
    let Some(rules) = firewall_rules(runner) else {
        return StepResult::failed("Windows Firewall could not be read.");
    };
    if has_allow_rule_for(&rules, engine_exe) {
        return StepResult::ok("The firewall rule is already in place.");
    }
    let plan = match firewall_repair_plan(engine_exe) {
        Ok(plan) => plan,
        Err(why) => return StepResult::failed(why),
    };
    match apply_plan(elevator, &plan) {
        Err(e) => StepResult::failed(e.message),
        Ok(()) => match firewall_rules(runner) {
            Some(after) if has_allow_rule_for(&after, engine_exe) => {
                StepResult::ok("Added the missing firewall rule.")
            }
            _ => StepResult::failed("The firewall rule could not be added."),
        },
    }
}

/// The seam for the cheap certificate repair (a fake in tests, the real pin and web probe in use).
pub trait PinRecovery {
    /// True when the engine's web page is refused because its certificate is not the trusted one.
    fn pin_mismatch(&self) -> bool;
    /// Forgets the trusted certificate; the next connection trusts whatever the engine shows.
    fn clear_pin(&self);
}

/// "The security certificate changed": forget the old one and ask again, which trusts the new one.
/// None when the engine is not refused for its certificate (go on with the normal repair) or when
/// asking again is refused too (a restart or a reinstall may still help); otherwise the finished step.
pub fn recover_pin(env: &dyn PinRecovery) -> Option<StepResult> {
    if !env.pin_mismatch() {
        return None;
    }
    env.clear_pin();
    if env.pin_mismatch() {
        return None;
    }
    Some(StepResult::ok(
        "Kynthos now trusts the streaming engine's new security certificate.",
    ))
}

pub fn phone_reach_result(api_answers: bool) -> StepResult {
    if api_answers {
        StepResult::ok("Kynthos is ready for phones and TVs.")
    } else {
        StepResult::failed("Kynthos is not answering phones and TVs. Close and open Kynthos again.")
    }
}

pub fn reinstall_result(installer: &dyn EngineInstaller, version: &str) -> StepResult {
    match installer.install(version) {
        Ok(()) => StepResult::ok("Reinstalled the streaming engine."),
        Err(e) => StepResult::failed(e.message),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::sys::fakes::{FakeElevator, FakeRunner};
    use std::cell::{Cell, RefCell};

    const SC_ACL: &str = "D:(A;;CCLCSWRPWPDTLOCRRC;;;SY)(A;;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;BA)(A;;CCLCSWLOCRRC;;;IU)(A;;CCLCSWLOCRRC;;;SU)S:(AU;FA;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;WD)";
    const SID: &str = "S-1-5-21-1111111111-2222222222-3333333333-1001";

    /// Answers `pin_mismatch` from a script (one answer per call) and records the calls.
    struct FakePin {
        answers: RefCell<Vec<bool>>,
        calls: RefCell<Vec<&'static str>>,
    }

    impl FakePin {
        fn new(answers: &[bool]) -> Self {
            Self {
                answers: RefCell::new(answers.to_vec()),
                calls: RefCell::new(vec![]),
            }
        }
    }

    impl PinRecovery for FakePin {
        fn pin_mismatch(&self) -> bool {
            self.calls.borrow_mut().push("probe");
            self.answers.borrow_mut().remove(0)
        }
        fn clear_pin(&self) {
            self.calls.borrow_mut().push("clear");
        }
    }

    #[test]
    fn a_changed_certificate_is_fixed_by_clearing_the_pin_and_asking_again() {
        let env = FakePin::new(&[true, false]);
        let done = recover_pin(&env).expect("the pin step should finish the fix");
        assert!(done.ok);
        assert!(done.message.contains("new security certificate"));
        assert_eq!(*env.calls.borrow(), vec!["probe", "clear", "probe"]);
    }

    #[test]
    fn without_a_certificate_problem_the_pin_is_left_alone() {
        let env = FakePin::new(&[false]);
        assert_eq!(recover_pin(&env), None);
        assert_eq!(*env.calls.borrow(), vec!["probe"]);
    }

    #[test]
    fn a_certificate_still_refused_after_clearing_goes_on_to_restart_and_reinstall() {
        let env = FakePin::new(&[true, true]);
        assert_eq!(recover_pin(&env), None);
        assert_eq!(*env.calls.borrow(), vec!["probe", "clear", "probe"]);
    }

    #[test]
    fn the_grant_in_the_install_step_uses_the_same_rights() {
        assert_eq!(
            RESTART_RIGHTS,
            kynthos_setup::install_engine::SERVICE_RIGHTS
        );
    }

    #[test]
    fn validates_sids() {
        assert!(is_valid_sid(SID));
        assert!(is_valid_sid("S-1-5-18"));
        assert!(!is_valid_sid("S-1-5-21-abc"));
        assert!(!is_valid_sid("S-1-"));
        assert!(!is_valid_sid("S-1-5-21-1)(A;;GA;;;WD"));
        assert!(!is_valid_sid(""));
    }

    #[test]
    fn inserts_ace_before_audit_section() {
        let out = add_service_grant(SC_ACL, SID).unwrap();
        let ace = format!("(A;;LCRPWPLORC;;;{SID})");
        assert!(out.contains(&ace));
        let ace_at = out.find(&ace).unwrap();
        let audit_at = out.find("S:(AU").unwrap();
        assert!(ace_at < audit_at, "ACE must sit inside the DACL");
        assert!(out.starts_with("D:(A;;CCLCSWRPWPDTLOCRRC;;;SY)"));
        assert!(out.ends_with("S:(AU;FA;CCDCLCSWRPWPDTLOCRSDRCWDWO;;;WD)"));
    }

    #[test]
    fn appends_when_there_is_no_audit_section() {
        let out = add_service_grant("D:(A;;CCLCSWLOCRRC;;;IU)", SID).unwrap();
        assert_eq!(
            out,
            format!("D:(A;;CCLCSWLOCRRC;;;IU)(A;;LCRPWPLORC;;;{SID})")
        );
    }

    #[test]
    fn adding_twice_changes_nothing() {
        let once = add_service_grant(SC_ACL, SID).unwrap();
        assert_eq!(add_service_grant(&once, SID).unwrap(), once);
    }

    #[test]
    fn existing_full_rights_count_as_granted() {
        let acl = format!("D:(A;;CCLCSWRPWPDTLOCRRC;;;{SID})");
        assert_eq!(add_service_grant(&acl, SID).unwrap(), acl);
        let weak = format!("D:(A;;CCLCSWLOCRRC;;;{SID})");
        assert_ne!(add_service_grant(&weak, SID).unwrap(), weak);
    }

    #[test]
    fn rejects_bad_input() {
        assert!(add_service_grant(SC_ACL, "S-1-5-21-1)(A;;GA;;;WD").is_err());
        assert!(add_service_grant("garbage", SID).is_err());
        assert!(add_service_grant("", SID).is_err());
    }

    #[test]
    fn grant_plan_is_one_exact_sdset_step() {
        let plan = grant_restart_rights_plan(SID, SC_ACL).unwrap();
        assert_eq!(plan.len(), 1);
        assert_eq!(plan[0].program, "sc.exe");
        assert_eq!(plan[0].args[0], "sdset");
        assert_eq!(plan[0].args[1], "ApolloService");
        assert!(plan[0].args[2].contains(&format!("(A;;LCRPWPLORC;;;{SID})")));
        assert!(
            plan[0]
                .command_text()
                .starts_with("sc.exe sdset ApolloService D:(A;;")
        );
        let again = grant_restart_rights_plan(SID, &plan[0].args[2]).unwrap();
        assert!(again.is_empty(), "nothing to do when already granted");
    }

    #[test]
    fn plan_for_this_pc_reads_only() {
        let runner = FakeRunner::new(vec![
            FakeRunner::ok(&format!("{SC_ACL}\r\n")),
            FakeRunner::ok(&format!("\"pc\\user\",\"{SID}\"\r\n")),
        ]);
        let plan = plan_grant_for_this_pc(&runner).unwrap();
        assert_eq!(plan.len(), 1);
        let calls = runner.calls.lock().unwrap();
        assert!(calls[0].starts_with("sc.exe sdshow"));
        assert!(calls[1].starts_with("whoami.exe"));
        assert!(calls.iter().all(|c| !c.contains("sdset")));
    }

    #[test]
    fn parses_whoami_output() {
        assert_eq!(
            parse_whoami_sid(&format!("\"pc\\user\",\"{SID}\"\r\n")).as_deref(),
            Some(SID)
        );
        assert_eq!(parse_whoami_sid("nonsense"), None);
    }

    #[test]
    fn apply_plan_maps_exit_codes() {
        let plan = restart_plan();
        let ok = FakeElevator::new(0);
        assert!(apply_plan(&ok, &plan).is_ok());
        assert_eq!(ok.calls.lock().unwrap().len(), 2);
        assert_eq!(
            apply_plan(&FakeElevator::new(1223), &plan)
                .unwrap_err()
                .code,
            "cancelled"
        );
        assert_eq!(
            apply_plan(&FakeElevator::new(5), &plan).unwrap_err().code,
            "stepFailed"
        );
    }

    #[test]
    fn restart_and_firewall_plans_have_exact_commands() {
        let r = restart_plan();
        assert_eq!(r[0].command_text(), "sc.exe stop ApolloService");
        assert_eq!(r[1].command_text(), "sc.exe start ApolloService");
        let f = firewall_repair_plan(Path::new(r"C:\Program Files\Apollo\sunshine.exe")).unwrap();
        assert_eq!(f.len(), 1, "one permission question");
        assert!(f[0].program.to_lowercase().ends_with("powershell.exe"));
        assert!(std::path::Path::new(&f[0].program).is_absolute());
        assert_eq!(f[0].args[4], "-EncodedCommand");
    }

    fn decode(step: &PlanStep) -> String {
        use base64::Engine as _;
        let raw = base64::engine::general_purpose::STANDARD
            .decode(&step.args[5])
            .unwrap();
        let units: Vec<u16> = raw
            .chunks(2)
            .map(|c| u16::from_le_bytes([c[0], c[1]]))
            .collect();
        String::from_utf16(&units).unwrap()
    }

    #[test]
    fn the_firewall_plan_writes_the_commands_out_and_runs_no_script_from_the_engine_folder() {
        let exe = Path::new(r"C:\Program Files\Apollo\sunshine.exe");
        let script = decode(&firewall_repair_plan(exe).unwrap()[0]);
        assert!(script.contains("protocol=tcp") && script.contains("protocol=udp"));
        assert!(script.contains(r"C:\Program Files\Apollo\sunshine.exe"));
        assert!(!script.contains(".bat") && !script.contains("cmd.exe"));
    }

    #[test]
    fn only_an_engine_in_program_files_can_be_opened_in_the_firewall() {
        for bad in [
            r"C:\Users\x\evil\sunshine.exe",
            r"C:\Program Files\Apollo\evil.exe",
            r"C:\Program Files\..\Users\x\sunshine.exe",
            r"D:\Apollo\sunshine.exe",
            r"C:\Program Files\A&calc\sunshine.exe",
            r"C:\Program Files\A'b\sunshine.exe",
            r"C:\Program Files Evil\sunshine.exe",
        ] {
            assert!(!is_trusted_engine_exe(Path::new(bad)), "{bad}");
            assert!(firewall_repair_plan(Path::new(bad)).is_err(), "{bad}");
        }
        assert!(is_trusted_engine_exe(Path::new(
            r"C:\Program Files\Apollo\sunshine.exe"
        )));
    }

    #[test]
    fn a_host_override_file_cannot_steer_the_elevated_firewall_step() {
        // The step is built from the engine exe only; there is no install folder argument left
        // that a user-writable override file could point at a planted script.
        let plan =
            firewall_repair_plan(Path::new(r"C:\Program Files\Apollo\sunshine.exe")).unwrap();
        assert!(!plan[0].command_text().contains("scripts"));
    }

    // -- run_fix ---------------------------------------------------------------------------

    struct FakeFix {
        /// Step id after which the problem is gone (None = never).
        cures_after: Option<&'static str>,
        needs: Cell<bool>,
        started_broken: bool,
        calls: RefCell<Vec<String>>,
        failing: Vec<&'static str>,
    }

    impl FakeFix {
        fn new(cures_after: Option<&'static str>) -> Self {
            Self {
                cures_after,
                needs: Cell::new(true),
                started_broken: true,
                calls: RefCell::new(vec![]),
                failing: vec![],
            }
        }
        fn step(&self, id: &'static str) -> StepResult {
            self.calls.borrow_mut().push(id.into());
            if self.cures_after == Some(id) {
                self.needs.set(false);
            }
            if self.failing.contains(&id) {
                StepResult::failed("no")
            } else {
                StepResult::ok("yes")
            }
        }
    }

    impl FixEnv for FakeFix {
        fn restart_engine(&self) -> StepResult {
            self.step("restartEngine")
        }
        fn check_firewall(&self) -> StepResult {
            self.step("checkFirewall")
        }
        fn check_phone_reach(&self) -> StepResult {
            self.step("checkPhoneReach")
        }
        fn reinstall_engine(&self) -> StepResult {
            self.step("reinstallEngine")
        }
        fn needs_fix(&self) -> bool {
            self.started_broken && self.needs.get()
        }
    }

    fn statuses(run: &FixRun) -> Vec<&str> {
        run.steps.iter().map(|s| s.status.as_str()).collect()
    }

    #[test]
    fn step_order_is_fixed() {
        let run = new_run("r".into());
        let ids: Vec<&str> = run.steps.iter().map(|s| s.id.as_str()).collect();
        assert_eq!(
            ids,
            [
                "restartEngine",
                "checkFirewall",
                "checkPhoneReach",
                "reinstallEngine"
            ]
        );
        assert!(run.steps.iter().all(|s| s.status == "todo"));
    }

    #[test]
    fn stops_after_the_first_step_that_cures() {
        let env = FakeFix::new(Some("restartEngine"));
        let mut run = new_run("r".into());
        let mut seen = vec![];
        let out = run_fix(&env, &mut run, &mut |s| {
            seen.push(format!("{}:{}", s.id, s.status))
        });
        assert_eq!(
            out,
            FixOutcome {
                fixed: true,
                fixed_by: Some("restartEngine".into())
            }
        );
        assert_eq!(*env.calls.borrow(), ["restartEngine"]);
        assert_eq!(statuses(&run), ["done", "skipped", "skipped", "skipped"]);
        assert_eq!(seen[0], "restartEngine:active");
        assert_eq!(seen[1], "restartEngine:done");
    }

    #[test]
    fn continues_through_failures_until_cured() {
        let mut env = FakeFix::new(Some("checkFirewall"));
        env.failing = vec!["restartEngine"];
        let mut run = new_run("r".into());
        let out = run_fix(&env, &mut run, &mut |_| {});
        assert_eq!(out.fixed_by.as_deref(), Some("checkFirewall"));
        assert_eq!(statuses(&run), ["failed", "done", "skipped", "skipped"]);
    }

    #[test]
    fn runs_every_step_when_nothing_helps() {
        let env = FakeFix::new(None);
        let mut run = new_run("r".into());
        let out = run_fix(&env, &mut run, &mut |_| {});
        assert_eq!(
            out,
            FixOutcome {
                fixed: false,
                fixed_by: None
            }
        );
        assert_eq!(env.calls.borrow().len(), 4);
        assert_eq!(env.calls.borrow().last().unwrap(), "reinstallEngine");
    }

    #[test]
    fn does_nothing_when_nothing_is_wrong() {
        let mut env = FakeFix::new(None);
        env.started_broken = false;
        let mut run = new_run("r".into());
        let out = run_fix(&env, &mut run, &mut |_| {});
        assert!(out.fixed && out.fixed_by.is_none());
        assert!(env.calls.borrow().is_empty());
        assert_eq!(statuses(&run), ["skipped"; 4]);
    }

    // -- real steps with fakes ----------------------------------------------------------------

    fn sc(state: &str) -> std::io::Result<crate::sys::CmdOutput> {
        FakeRunner::ok(&format!(
            "SERVICE_NAME: ApolloService\n        STATE              : 4  {state} \n"
        ))
    }

    #[test]
    fn restart_stops_then_starts_without_a_prompt() {
        let runner = FakeRunner::new(vec![
            FakeRunner::ok(""), // sc stop
            sc("STOPPED"),      // query
            FakeRunner::ok(""), // sc start
            sc("RUNNING"),      // query
        ]);
        let elevator = FakeElevator::new(0);
        let r = restart_service(&runner, &elevator, 3, &|| {});
        assert!(r.ok, "{}", r.message);
        assert!(elevator.calls.lock().unwrap().is_empty());
        let calls = runner.calls.lock().unwrap();
        assert_eq!(calls[0], "sc.exe stop ApolloService");
        assert_eq!(calls[2], "sc.exe start ApolloService");
    }

    #[test]
    fn restart_service_named_uses_detected_service_name() {
        let runner = FakeRunner::new(vec![
            FakeRunner::ok(""),
            FakeRunner::ok("SERVICE_NAME: sunshinesvc\n        STATE              : 1  STOPPED \n"),
            FakeRunner::ok(""),
            FakeRunner::ok("SERVICE_NAME: sunshinesvc\n        STATE              : 4  RUNNING \n"),
        ]);
        let elevator = FakeElevator::new(0);
        let r = restart_service_named(&runner, &elevator, "sunshinesvc", 3, &|| {});
        assert!(r.ok, "{}", r.message);
        let calls = runner.calls.lock().unwrap();
        assert_eq!(calls[0], "sc.exe stop sunshinesvc");
        assert_eq!(calls[2], "sc.exe start sunshinesvc");
    }

    #[test]
    fn checks_whether_restart_rights_are_granted() {
        let granted_sddl = format!("D:(A;;LCRPWPLORC;;;{SID})");
        let runner = FakeRunner::new(vec![
            FakeRunner::ok(&granted_sddl),
            FakeRunner::ok(&format!("\"pc\\user\",\"{SID}\"\r\n")),
        ]);
        assert!(has_restart_rights_for(&runner, "sunshinesvc"));

        let runner_missing = FakeRunner::new(vec![
            FakeRunner::ok(SC_ACL),
            FakeRunner::ok(&format!("\"pc\\user\",\"{SID}\"\r\n")),
        ]);
        assert!(!has_restart_rights_for(&runner_missing, "ApolloService"));
    }

    #[test]
    fn restart_falls_back_to_one_prompt_when_access_is_denied() {
        let runner = FakeRunner::new(vec![
            FakeRunner::code(5, "Access is denied."),
            sc("RUNNING"),
        ]);
        let elevator = FakeElevator::new(0);
        let r = restart_service(&runner, &elevator, 3, &|| {});
        assert!(r.ok, "{}", r.message);
        let calls = elevator.calls.lock().unwrap();
        assert_eq!(calls.len(), 1);
        assert!(calls[0].contains("net stop ApolloService & net start ApolloService"));
    }

    #[test]
    fn cancelled_prompt_is_a_plain_failure() {
        let runner = FakeRunner::new(vec![FakeRunner::code(5, "")]);
        let r = restart_service(&runner, &FakeElevator::new(1223), 3, &|| {});
        assert!(!r.ok);
        assert!(r.message.contains("No changes were made"));
    }

    #[test]
    fn restart_reports_a_service_that_never_stops() {
        let mut answers = vec![FakeRunner::ok("")];
        for _ in 0..3 {
            answers.push(sc("STOP_PENDING"));
        }
        let runner = FakeRunner::new(answers);
        let slept = Cell::new(0);
        let r = restart_service(&runner, &FakeElevator::new(0), 3, &|| {
            slept.set(slept.get() + 1)
        });
        assert!(!r.ok);
        assert_eq!(slept.get(), 2);
    }

    const NETSH_ENGINE: &str = "Rule Name: Vibepollo\nEnabled: Yes\nProgram: C:\\Program Files\\Apollo\\sunshine.exe\nAction: Allow\n";

    #[test]
    fn firewall_step_is_a_noop_when_the_rule_exists() {
        let runner = FakeRunner::new(vec![FakeRunner::ok(NETSH_ENGINE)]);
        let elevator = FakeElevator::new(0);
        let r = repair_firewall(
            &runner,
            &elevator,
            Path::new(r"C:\Program Files\Apollo\sunshine.exe"),
        );
        assert!(r.ok);
        assert!(elevator.calls.lock().unwrap().is_empty());
    }

    #[test]
    fn firewall_step_adds_the_rule_elevated_and_verifies() {
        let after = "Rule Name: Apollo\nEnabled: Yes\nProgram: C:\\Program Files\\Apollo\\sunshine.exe\nAction: Allow\n";
        let runner = FakeRunner::new(vec![
            FakeRunner::ok("No rules match the specified criteria."),
            FakeRunner::ok(after),
        ]);
        let elevator = FakeElevator::new(0);
        let r = repair_firewall(
            &runner,
            &elevator,
            Path::new(r"C:\Program Files\Apollo\sunshine.exe"),
        );
        assert!(r.ok, "{}", r.message);
        assert!(elevator.calls.lock().unwrap()[0].contains("-EncodedCommand"));
    }

    #[test]
    fn firewall_step_fails_plainly_if_the_rule_still_missing() {
        let runner = FakeRunner::new(vec![FakeRunner::ok(""), FakeRunner::ok("")]);
        let r = repair_firewall(
            &runner,
            &FakeElevator::new(0),
            Path::new(r"C:\x\sunshine.exe"),
        );
        assert!(!r.ok);
    }

    const KYNTHOS_EXE: &str = r"D:\Software\Kynthos\Kynthos.exe";

    fn lan_rules() -> String {
        ["Kynthos", "Kynthos discovery", "Kynthos beacon"]
            .iter()
            .map(|n| {
                format!(
                    "Rule Name: {n}\nEnabled: Yes\nProfiles: Domain,Private,Public\nProgram: {KYNTHOS_EXE}\nAction: Allow\nRemoteIP: LocalSubnet\n\n"
                )
            })
            .collect()
    }

    #[test]
    fn the_kynthos_rules_step_runs_the_lan_script_and_verifies() {
        let runner = FakeRunner::new(vec![FakeRunner::ok(""), FakeRunner::ok(&lan_rules())]);
        let elevator = FakeElevator::new(0);
        let r = repair_kynthos_firewall(&runner, &elevator, Path::new(KYNTHOS_EXE));
        assert!(r.ok, "{}", r.message);
        let calls = elevator.calls.lock().unwrap();
        assert_eq!(calls.len(), 1, "one permission question");
        assert!(calls[0].contains("-EncodedCommand"));
    }

    #[test]
    fn the_kynthos_rules_step_is_a_noop_when_they_exist() {
        let runner = FakeRunner::new(vec![FakeRunner::ok(&lan_rules())]);
        let elevator = FakeElevator::new(0);
        assert!(repair_kynthos_firewall(&runner, &elevator, Path::new(KYNTHOS_EXE)).ok);
        assert!(elevator.calls.lock().unwrap().is_empty());
    }

    #[test]
    fn the_kynthos_rules_script_has_absolute_programs_and_the_three_ports() {
        let plan = kynthos_firewall_plan(Path::new(KYNTHOS_EXE)).unwrap();
        assert!(Path::new(&plan[0].program).is_absolute());
        let script = decode(&plan[0]);
        for port in ["47110", "5353", "47111"] {
            assert!(script.contains(&format!("localport={port}")), "{port}");
        }
        assert!(script.contains("remoteip=localsubnet"));
        assert!(
            !script.contains("& netsh"),
            "netsh must be an absolute path"
        );
    }

    #[test]
    fn the_kynthos_rules_refuse_an_odd_program_path() {
        for bad in [
            r"relative\Kynthos.exe",
            r"D:\x\..\Kynthos.exe",
            r"D:\x\Kynthos.bat",
            r"D:\a'b\Kynthos.exe",
            r"D:\a;calc\Kynthos.exe",
        ] {
            assert!(!is_plausible_kynthos_exe(Path::new(bad)), "{bad}");
            assert!(kynthos_firewall_plan(Path::new(bad)).is_err(), "{bad}");
        }
        assert!(is_plausible_kynthos_exe(Path::new(KYNTHOS_EXE)));
    }

    #[test]
    fn a_cancelled_kynthos_rules_prompt_is_a_plain_failure() {
        let runner = FakeRunner::new(vec![FakeRunner::ok("")]);
        let r = repair_kynthos_firewall(&runner, &FakeElevator::new(1223), Path::new(KYNTHOS_EXE));
        assert!(!r.ok);
        assert!(r.message.contains("No changes were made"));
    }

    #[test]
    fn the_firewall_step_fixes_the_kynthos_rules_when_the_engine_rule_is_fine() {
        let runner = FakeRunner::new(vec![
            FakeRunner::ok(NETSH_ENGINE),
            FakeRunner::ok(NETSH_ENGINE),
            FakeRunner::ok(&lan_rules()),
        ]);
        let elevator = FakeElevator::new(0);
        let engine = Path::new(r"C:\Program Files\Apollo\sunshine.exe");
        let r = repair_firewall_rules(&runner, &elevator, engine, Some(Path::new(KYNTHOS_EXE)));
        assert!(r.ok, "{}", r.message);
        assert_eq!(elevator.calls.lock().unwrap().len(), 1);
        assert!(r.message.contains("phones and TVs"));
    }

    #[test]
    fn the_firewall_step_skips_the_kynthos_rules_when_not_asked() {
        let runner = FakeRunner::new(vec![FakeRunner::ok(NETSH_ENGINE)]);
        let elevator = FakeElevator::new(0);
        let engine = Path::new(r"C:\Program Files\Apollo\sunshine.exe");
        assert!(repair_firewall_rules(&runner, &elevator, engine, None).ok);
        assert!(elevator.calls.lock().unwrap().is_empty());
    }

    #[test]
    fn reinstall_and_reach_messages() {
        assert!(!reinstall_result(&SetupInstaller, "2.0.0").ok);
        assert!(phone_reach_result(true).ok);
        assert!(!phone_reach_result(false).ok);
        assert_eq!(
            history_title("restartEngine"),
            "Restarted the streaming engine"
        );
    }
}
