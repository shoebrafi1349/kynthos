//! Live, read-only checks against this PC. Run with:
//! `cargo test -p kynthos-health --test live -- --ignored --nocapture`
//! Nothing here starts, stops or changes a service, firewall rule, installer or Tailscale setting.
//! (`live_health_report_on_this_pc` reads the host's metadata with the saved host login, the same
//! way Kynthos itself does.)

use kynthos_health::engine;
use kynthos_health::repair::plan_grant_for_this_pc;
use kynthos_health::report::ServiceState;
use kynthos_health::service;
use kynthos_health::sys::SystemRunner;
use kynthos_health::tailscale::{
    self, HttpNet, Net, current_arch, parse_feed, parse_sha256, pick_msi, read_status,
};

#[test]
#[ignore = "live: runs `tailscale status --json` (read only)"]
fn live_tailscale_status() {
    let exe = tailscale::tailscale_exe_path();
    assert!(exe.exists(), "Tailscale is not installed at {exe:?}");
    let version = tailscale::installed_version(&SystemRunner, true).expect("version");
    let status = read_status(&SystemRunner).expect("tailscale status --json should answer");
    println!(
        "version {version}, backend {:?}, ips {}",
        status.backend,
        status.ips.len()
    );
    assert!(!version.is_empty());
}

#[test]
#[ignore = "live: GETs the Tailscale package feed and the .sha256 (read only)"]
fn live_tailscale_feed() {
    let feed =
        parse_feed(&HttpNet.get_text(tailscale::FEED_URL).expect("feed")).expect("parse feed");
    let choice = pick_msi(&feed, current_arch()).expect("msi for this arch");
    let sha = parse_sha256(&HttpNet.get_text(&choice.sha256_url).expect("sha256 file"))
        .expect("64 hex chars");
    println!("{} {} {sha}", choice.version, choice.file);
    assert!(choice.file.ends_with(".msi"));
}

#[test]
#[ignore = "live: sc query, web page GET, netsh show (read only)"]
fn live_engine_health() {
    assert_eq!(engine::service_state(&SystemRunner), ServiceState::Running);
    assert!(engine::web_reachable(), "host web page should answer");
    let exe = engine::host_exe();
    let version = engine::installed_version(&SystemRunner, &exe);
    println!("engine {exe:?} version {version:?}");
    assert!(version.is_some());
    let rules = engine::firewall_rules(&SystemRunner).expect("netsh rules");
    assert!(
        engine::has_allow_rule_for(&rules, &exe),
        "no inbound allow rule for the engine exe"
    );
}

#[test]
#[ignore = "live: builds the whole report for this PC (read only)"]
fn live_health_report_on_this_pc() {
    let report = service::check_now();
    for item in &report.items {
        println!(
            "[{}] {}: {} - {}",
            item.status, item.id, item.title, item.detail
        );
    }
    println!("overall {}", report.overall);
    assert_eq!(report.overall, "ok", "{report:#?}");
}

#[test]
#[ignore = "live: sc sdshow + whoami (read only); prints the plan, never runs sdset"]
fn live_grant_plan_is_built_but_not_run() {
    let plan = plan_grant_for_this_pc(&SystemRunner).expect("plan");
    for step in &plan {
        println!("WOULD RUN (elevated): {}", step.command_text());
    }
    assert!(
        plan.iter()
            .all(|s| s.program == "sc.exe" && s.args[0] == "sdset")
    );
}
