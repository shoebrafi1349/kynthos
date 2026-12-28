//! Stream guard: tells when a paused game cannot be resumed because the virtual display it
//! was started on has gone. The host then logs "has no display attached to the desktop" and
//! the TV gives up after seven seconds, so Kynthos says so instead.
//!
//! The decision is a pure function (`screen_lost`); the PC is only touched through
//! `VirtualDisplayProbe`, so tests use fakes. Every unknown input answers "not lost".

use crate::client::SessionStatus;
use crate::history::GAP;
use chrono::{DateTime, Duration, Utc};
use std::time::Duration as StdDuration;

/// The probe costs about 300 ms, so it runs at most this often.
pub const PROBE_EVERY: Duration = Duration::seconds(10);
/// Probes in a row that must agree, at least `PROBE_EVERY` apart.
const PROBES_NEEDED: u32 = 2;
/// A PowerShell that has not answered by now is given up on.
const PROBE_TIMEOUT: StdDuration = StdDuration::from_secs(6);

/// What one probe saw of the virtual displays.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct DisplayState {
    /// A virtual display driver (Sunshine Virtual Display Driver, SudoVDA) is installed.
    pub driver_installed: bool,
    /// A virtual display monitor is present and working right now.
    pub monitor_present: bool,
}

pub trait VirtualDisplayProbe: Send + Sync {
    /// `None` when the answer is unknown (PowerShell failed or timed out).
    fn probe(&self) -> Option<DisplayState>;
}

/// Consecutive probes that all said "lost", and when the first of them ran.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct Streak {
    pub count: u32,
    pub first_at: Option<DateTime<Utc>>,
    pub last_at: Option<DateTime<Utc>>,
}

impl Streak {
    /// The streak after a probe at `at` whose single-probe verdict was `lost`.
    pub fn after(self, at: DateTime<Utc>, lost: bool) -> Streak {
        if !lost {
            return Streak::default();
        }
        Streak {
            count: self.count + 1,
            first_at: self.first_at.or(Some(at)),
            last_at: Some(at),
        }
    }

    fn spans_enough(&self) -> bool {
        match (self.first_at, self.last_at) {
            (Some(first), Some(last)) => last - first >= PROBE_EVERY,
            _ => false,
        }
    }
}

/// Everything the decision needs; `None` display means the probe did not run or failed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Inputs {
    pub paused: bool,
    pub app_running: bool,
    pub client_connected: bool,
    pub display: Option<DisplayState>,
    pub streak: Streak,
    /// A virtual display was seen attached to the desktop during this game's run. A game
    /// that ran on a physical screen never sets it, so it is never called lost.
    pub seen_attached: bool,
}

/// What one probe says, before the two-probe rule: the game is paused with nobody connected,
/// a virtual display driver is installed, and no virtual display monitor is present.
pub fn lost_now(
    paused: bool,
    app_running: bool,
    clients: bool,
    display: Option<DisplayState>,
) -> bool {
    paused
        && app_running
        && !clients
        && display.is_some_and(|d| d.driver_installed && !d.monitor_present)
}

/// True only when every condition holds, the verdict repeated over two probes at least
/// 10 seconds apart, and the poll is fresh (same gap rule as `Live::session`).
pub fn screen_lost(i: &Inputs, age: Duration) -> bool {
    age <= GAP
        && i.seen_attached
        && lost_now(i.paused, i.app_running, i.client_connected, i.display)
        && i.streak.count >= PROBES_NEEDED
        && i.streak.spans_enough()
}

/// The guard's memory between polls (kept in the service, one per run).
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct GuardState {
    last_probe_at: Option<DateTime<Utc>>,
    last_display: Option<DisplayState>,
    streak: Streak,
    /// Name of the app the memory below belongs to; a different name starts afresh.
    app_name: String,
    /// A virtual display was seen attached during this run of the app. Kept in memory only:
    /// after a PC app restart in the middle of a lost-screen episode it starts false, so the
    /// guard fails open (no alarm) rather than guess.
    seen_attached: bool,
}

/// The Desktop apps (the built-in one and "Windows Desktop") have no virtual display to lose;
/// they are never probed or flagged.
pub fn is_desktop(app_name: &str) -> bool {
    let n = app_name.trim();
    n.eq_ignore_ascii_case("desktop") || n.eq_ignore_ascii_case("windows desktop")
}

impl GuardState {
    /// Whether this poll should run the probe: only for a paused, running game with nobody
    /// connected, and not twice within `PROBE_EVERY`.
    pub fn wants_probe(&self, now: DateTime<Utc>, status: &SessionStatus, clients: bool) -> bool {
        gated(status, clients) && self.last_probe_at.is_none_or(|t| now - t >= PROBE_EVERY)
    }

    /// The state after this poll. `attached` is the cheap native check (`Some(true)` when a
    /// virtual display is attached to the desktop, `None` unknown), run on every poll while
    /// an app runs. `probed` is the new slow probe answer, or `None` when no probe ran (the
    /// last answer is reused) or `Some(None)` when it failed (unknown: the streak restarts).
    pub fn after_poll(
        self,
        now: DateTime<Utc>,
        status: &SessionStatus,
        clients: bool,
        attached: Option<bool>,
        probed: Option<Option<DisplayState>>,
    ) -> GuardState {
        if !status.app_running || is_desktop(&status.app_name) {
            return GuardState::default();
        }
        let same_app = self.app_name == status.app_name;
        let seen_attached = (same_app && self.seen_attached) || attached == Some(true);
        let base = GuardState {
            app_name: status.app_name.clone(),
            seen_attached,
            ..if same_app {
                self
            } else {
                GuardState::default()
            }
        };
        if !gated(status, clients) {
            return GuardState {
                app_name: base.app_name,
                seen_attached,
                ..GuardState::default()
            };
        }
        match probed {
            None => base,
            Some(display) => GuardState {
                last_probe_at: Some(now),
                last_display: display,
                streak: base.streak.after(
                    now,
                    lost_now(status.paused, status.app_running, clients, display),
                ),
                ..base
            },
        }
    }

    /// The decision inputs for `status` as of this state.
    pub fn inputs(&self, paused: bool, app_running: bool, clients: bool) -> Inputs {
        Inputs {
            paused,
            app_running,
            client_connected: clients,
            display: self.last_display,
            streak: self.streak,
            seen_attached: self.seen_attached,
        }
    }
}

fn gated(status: &SessionStatus, clients: bool) -> bool {
    status.paused
        && status.app_running
        && status.active_sessions == 0
        && !clients
        && !is_desktop(&status.app_name)
}

// ------------------------------------------------------------------ the real probe

/// One `D|name` line per present display-class device, then `END` so a cut-off answer is
/// told from an empty one.
const DRIVER_SCRIPT: &str = "Get-PnpDevice -Class Display -PresentOnly -ErrorAction Stop | ForEach-Object { 'D|' + $_.FriendlyName }; 'END'";

/// Windows' `DISPLAY_DEVICE_ATTACHED_TO_DESKTOP` state flag.
const ATTACHED_TO_DESKTOP: u32 = 0x1;

/// Ids of a virtual display monitor (Sunshine Virtual Display Driver, SudoVDA), as they
/// read after `normalise_id`.
const VIRTUAL_MONITOR_IDS: [&str; 4] = [
    "DISPLAY\\SDD",
    "DISPLAY\\SMKD1CE",
    "MONITOR\\SDD",
    "MONITOR\\SMKD1CE",
];

/// One monitor Windows lists under a display adapter.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AdapterMonitor {
    /// The adapter's `StateFlags`.
    pub adapter_flags: u32,
    /// The monitor's `DeviceID` (a `\\?\DISPLAY#SDD...` interface path or `MONITOR\SDD...`).
    pub monitor_id: String,
}

/// `\\?\DISPLAY#SDD5669#5&1&0#{guid}` and `DISPLAY\SDD5669\...` both become `DISPLAY\SDD5669...`.
fn normalise_id(id: &str) -> String {
    let id = id.trim().to_uppercase().replace('#', "\\");
    id.strip_prefix("\\\\?\\").unwrap_or(&id).to_string()
}

/// True when a virtual display monitor is ATTACHED TO THE DESKTOP: PnP can list the monitor
/// as present while Windows has dropped it from the desktop, and then it cannot be used.
pub fn virtual_monitor_attached(monitors: &[AdapterMonitor]) -> bool {
    monitors.iter().any(|m| {
        let id = normalise_id(&m.monitor_id);
        m.adapter_flags & ATTACHED_TO_DESKTOP != 0
            && VIRTUAL_MONITOR_IDS.iter().any(|p| id.starts_with(p))
    })
}

/// Like `virtual_monitor_attached`, but `None` (unknown) when no display at all is attached
/// to the desktop: `EnumDisplayDevicesW` only sees the calling Windows session (RDP, a
/// switched console), so an empty desktop says nothing about the virtual display.
pub fn virtual_attachment(monitors: &[AdapterMonitor]) -> Option<bool> {
    let any_attached = monitors
        .iter()
        .any(|m| m.adapter_flags & ATTACHED_TO_DESKTOP != 0);
    any_attached.then(|| virtual_monitor_attached(monitors))
}

/// The cheap native check run on every poll while an app runs; `None` when unknown.
#[cfg(windows)]
pub fn attached_now() -> Option<bool> {
    virtual_attachment(&adapter_monitors())
}

#[cfg(not(windows))]
pub fn attached_now() -> Option<bool> {
    None
}

/// Whether the driver script found a virtual display driver. `None` when it is cut off
/// (no `END` line).
pub fn parse_driver(output: &str) -> Option<bool> {
    let lines: Vec<&str> = output.lines().map(str::trim).collect();
    if !lines.contains(&"END") {
        return None;
    }
    Some(lines.iter().any(|l| {
        l.strip_prefix("D|")
            .is_some_and(|name| name.to_lowercase().contains("virtual display"))
    }))
}

/// Every monitor under every display adapter, from `EnumDisplayDevicesW` (read-only).
#[cfg(windows)]
pub fn adapter_monitors() -> Vec<AdapterMonitor> {
    use windows::Win32::Graphics::Gdi::{DISPLAY_DEVICEW, EnumDisplayDevicesW};
    use windows::core::PCWSTR;
    const EDD_GET_DEVICE_INTERFACE_NAME: u32 = 1;
    // Enough for any real machine; a runaway enumeration still ends.
    const MAX_DEVICES: u32 = 64;
    fn blank() -> DISPLAY_DEVICEW {
        DISPLAY_DEVICEW {
            cb: std::mem::size_of::<DISPLAY_DEVICEW>() as u32,
            ..Default::default()
        }
    }
    fn text(buf: &[u16]) -> String {
        let end = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
        String::from_utf16_lossy(&buf[..end])
    }
    let mut found = Vec::new();
    for a in 0..MAX_DEVICES {
        let mut adapter = blank();
        // SAFETY: `adapter` is a live DISPLAY_DEVICEW with `cb` set; a null device name
        // asks for adapter number `a`.
        if !unsafe { EnumDisplayDevicesW(PCWSTR::null(), a, &mut adapter, 0) }.as_bool() {
            break;
        }
        for m in 0..MAX_DEVICES {
            let mut monitor = blank();
            // SAFETY: as above; `adapter.DeviceName` is a NUL-terminated buffer.
            let more = unsafe {
                EnumDisplayDevicesW(
                    PCWSTR(adapter.DeviceName.as_ptr()),
                    m,
                    &mut monitor,
                    EDD_GET_DEVICE_INTERFACE_NAME,
                )
            };
            if !more.as_bool() {
                break;
            }
            found.push(AdapterMonitor {
                adapter_flags: adapter.StateFlags.0,
                monitor_id: text(&monitor.DeviceID),
            });
        }
    }
    found
}

/// Asks Windows, read-only: PowerShell (hidden window, short timeout) for the installed
/// driver, `EnumDisplayDevicesW` for the monitors attached to the desktop.
pub struct PnpProbe;

impl VirtualDisplayProbe for PnpProbe {
    #[cfg(windows)]
    fn probe(&self) -> Option<DisplayState> {
        let driver_installed = driver_installed()?;
        Some(DisplayState {
            driver_installed,
            monitor_present: attached_now()?,
        })
    }

    #[cfg(not(windows))]
    fn probe(&self) -> Option<DisplayState> {
        None
    }
}

/// Runs the driver script with a timeout; `None` when unknown.
#[cfg(windows)]
fn driver_installed() -> Option<bool> {
    {
        use std::io::Read;
        use std::os::windows::process::CommandExt;
        use std::process::{Command, Stdio};
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        let mut child = Command::new("powershell.exe")
            .args(["-NoProfile", "-NonInteractive", "-Command", DRIVER_SCRIPT])
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .creation_flags(CREATE_NO_WINDOW)
            .spawn()
            .ok()?;
        let mut stdout = child.stdout.take()?;
        let reader = std::thread::spawn(move || {
            let mut text = String::new();
            let _ = stdout.read_to_string(&mut text);
            text
        });
        let started = std::time::Instant::now();
        loop {
            match child.try_wait() {
                Ok(Some(status)) if status.success() => break,
                Ok(Some(_)) | Err(_) => return None,
                Ok(None) if started.elapsed() > PROBE_TIMEOUT => {
                    let _ = child.kill();
                    let _ = child.wait();
                    return None;
                }
                Ok(None) => std::thread::sleep(StdDuration::from_millis(25)),
            }
        }
        parse_driver(&reader.join().ok()?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn t(sec: i64) -> DateTime<Utc> {
        DateTime::parse_from_rfc3339("2026-10-24T20:00:00Z")
            .unwrap()
            .with_timezone(&Utc)
            + Duration::seconds(sec)
    }

    const GONE: DisplayState = DisplayState {
        driver_installed: true,
        monitor_present: false,
    };
    const THERE: DisplayState = DisplayState {
        driver_installed: true,
        monitor_present: true,
    };
    const NO_DRIVER: DisplayState = DisplayState {
        driver_installed: false,
        monitor_present: false,
    };

    fn two_probes() -> Streak {
        Streak::default().after(t(0), true).after(t(10), true)
    }

    fn lost_inputs() -> Inputs {
        Inputs {
            paused: true,
            app_running: true,
            client_connected: false,
            display: Some(GONE),
            streak: two_probes(),
            seen_attached: true,
        }
    }

    #[test]
    fn the_full_condition_is_lost() {
        assert!(screen_lost(&lost_inputs(), Duration::seconds(5)));
    }

    #[test]
    fn each_condition_false_in_turn_is_not_lost() {
        let base = lost_inputs();
        let cases = [
            Inputs {
                paused: false,
                ..base
            },
            Inputs {
                app_running: false,
                ..base
            },
            Inputs {
                client_connected: true,
                ..base
            },
            Inputs {
                display: None,
                ..base
            },
            Inputs {
                display: Some(NO_DRIVER),
                ..base
            },
            Inputs {
                display: Some(THERE),
                ..base
            },
            Inputs {
                seen_attached: false,
                ..base
            },
        ];
        for (n, case) in cases.iter().enumerate() {
            assert!(!screen_lost(case, Duration::seconds(5)), "case {n}");
        }
    }

    #[test]
    fn stale_data_is_not_lost() {
        assert!(screen_lost(&lost_inputs(), GAP));
        assert!(!screen_lost(&lost_inputs(), GAP + Duration::seconds(1)));
    }

    #[test]
    fn one_probe_or_probes_too_close_together_are_not_lost() {
        let one = Streak::default().after(t(0), true);
        let close = one.after(t(9), true);
        for streak in [Streak::default(), one, close] {
            let i = Inputs {
                streak,
                ..lost_inputs()
            };
            assert!(!screen_lost(&i, Duration::seconds(1)));
        }
    }

    #[test]
    fn a_probe_that_sees_the_monitor_resets_the_streak() {
        let s = two_probes().after(t(20), false);
        assert_eq!(s, Streak::default());
        assert_eq!(s.after(t(30), true).count, 1);
    }

    fn status(paused: bool, running: bool, sessions: u64) -> SessionStatus {
        SessionStatus {
            active_sessions: sessions,
            app_name: "Palworld".into(),
            app_running: running,
            paused,
        }
    }

    #[test]
    fn the_probe_runs_only_for_a_paused_idle_game_and_at_most_every_ten_seconds() {
        let idle = status(true, true, 0);
        let fresh = GuardState::default();
        assert!(fresh.wants_probe(t(0), &idle, false));
        assert!(!fresh.wants_probe(t(0), &status(false, true, 0), false));
        assert!(!fresh.wants_probe(t(0), &status(true, false, 0), false));
        assert!(!fresh.wants_probe(t(0), &status(true, true, 1), false));
        assert!(!fresh.wants_probe(t(0), &idle, true));
        let after = fresh.after_poll(t(0), &idle, false, Some(true), Some(Some(GONE)));
        assert!(!after.wants_probe(t(9), &idle, false));
        assert!(after.wants_probe(t(10), &idle, false));
    }

    #[test]
    fn two_polls_ten_seconds_apart_flag_the_lost_screen() {
        let idle = status(true, true, 0);
        let first =
            GuardState::default().after_poll(t(0), &idle, false, Some(true), Some(Some(GONE)));
        let i = first.inputs(true, true, false);
        assert!(!screen_lost(&i, Duration::zero()));
        let second = first.after_poll(t(10), &idle, false, Some(false), Some(Some(GONE)));
        assert!(screen_lost(
            &second.inputs(true, true, false),
            Duration::zero()
        ));
        // A poll that skipped the probe keeps the verdict.
        let skipped = second.after_poll(t(15), &idle, false, Some(false), None);
        assert!(screen_lost(
            &skipped.inputs(true, true, false),
            Duration::zero()
        ));
    }

    #[test]
    fn a_failed_probe_or_a_resumed_game_clears_the_verdict() {
        let idle = status(true, true, 0);
        let lost = GuardState::default()
            .after_poll(t(0), &idle, false, Some(true), Some(Some(GONE)))
            .after_poll(t(10), &idle, false, Some(false), Some(Some(GONE)));
        let failed = lost
            .clone()
            .after_poll(t(20), &idle, false, Some(false), Some(None));
        assert!(!screen_lost(
            &failed.inputs(true, true, false),
            Duration::zero()
        ));
        let resumed = lost.after_poll(t(20), &status(false, true, 1), true, Some(true), None);
        assert!(!screen_lost(
            &resumed.inputs(false, true, true),
            Duration::zero()
        ));
        // Resuming keeps what was learned about this run, but no streak or probe.
        assert!(resumed.inputs(false, true, true).seen_attached);
        assert_eq!(resumed.inputs(false, true, true).streak, Streak::default());
    }

    fn flagged_after(polls: &[(i64, &SessionStatus, Option<bool>)]) -> bool {
        let state = polls
            .iter()
            .fold(GuardState::default(), |s, (sec, st, attached)| {
                let probe = s.wants_probe(t(*sec), st, false).then_some(Some(GONE));
                s.after_poll(t(*sec), st, false, *attached, probe)
            });
        screen_lost(&state.inputs(true, true, false), Duration::zero())
    }

    #[test]
    fn a_game_never_seen_on_the_virtual_display_is_never_lost() {
        let idle = status(true, true, 0);
        let polls = [
            (0, &idle, Some(false)),
            (10, &idle, Some(false)),
            (20, &idle, None),
            (30, &idle, Some(false)),
        ];
        assert!(!flagged_after(&polls));
    }

    #[test]
    fn seen_attached_then_gone_is_lost_after_two_probes() {
        let playing = status(false, true, 1);
        let idle = status(true, true, 0);
        let one = [(0, &playing, Some(true)), (10, &idle, Some(false))];
        assert!(!flagged_after(&one));
        let two = [
            (0, &playing, Some(true)),
            (10, &idle, Some(false)),
            (20, &idle, Some(false)),
        ];
        assert!(flagged_after(&two));
    }

    #[test]
    fn an_app_change_or_stop_forgets_that_the_screen_was_seen() {
        let playing = status(false, true, 1);
        let idle = status(true, true, 0);
        let other = SessionStatus {
            app_name: "Sekiro".into(),
            ..idle.clone()
        };
        let stopped = status(false, false, 0);
        let changed = [
            (0, &playing, Some(true)),
            (10, &other, Some(false)),
            (20, &other, Some(false)),
        ];
        assert!(!flagged_after(&changed));
        let restarted = [
            (0, &playing, Some(true)),
            (5, &stopped, None),
            (10, &idle, Some(false)),
            (20, &idle, Some(false)),
        ];
        assert!(!flagged_after(&restarted));
    }

    #[test]
    fn the_desktop_app_is_exempt_whatever_its_case() {
        assert!(is_desktop("Desktop"));
        assert!(is_desktop("  desktop "));
        assert!(is_desktop("Windows Desktop"));
        assert!(!is_desktop("Desktop Mate"));
        let desktop = SessionStatus {
            app_name: "DESKTOP".into(),
            ..status(true, true, 0)
        };
        assert!(!GuardState::default().wants_probe(t(0), &desktop, false));
        let polls = [
            (0, &desktop, Some(true)),
            (10, &desktop, Some(false)),
            (20, &desktop, Some(false)),
        ];
        assert!(!flagged_after(&polls));
    }

    #[test]
    fn no_attached_display_at_all_is_unknown_not_lost() {
        // Another Windows session (RDP, switched console): nothing attached is listed.
        let none_attached = [monitor(0x0, "\\\\?\\DISPLAY#SDD5669#5&1#{guid}")];
        assert_eq!(virtual_attachment(&none_attached), None);
        assert_eq!(virtual_attachment(&[]), None);
        let laptop_only = [
            monitor(0x7, "\\\\?\\DISPLAY#BOE0A1B#4&1&0#{guid}"),
            monitor(0x0, "\\\\?\\DISPLAY#SDD5669#5&1#{guid}"),
        ];
        assert_eq!(virtual_attachment(&laptop_only), Some(false));
        let virtual_on = [monitor(0x1, "\\\\?\\DISPLAY#SDD5669#5&1#{guid}")];
        assert_eq!(virtual_attachment(&virtual_on), Some(true));
    }

    #[test]
    fn parses_a_machine_with_a_virtual_display_driver() {
        let out = "D|NVIDIA GeForce RTX 4070\r\nD|Virtual Display Driver by MTT\r\nEND\r\n";
        assert_eq!(parse_driver(out), Some(true));
        assert_eq!(
            parse_driver("D|SudoMaker Virtual Display Adapter\nEND\n"),
            Some(true)
        );
    }

    #[test]
    fn a_machine_without_the_driver_has_none_whatever_language_it_speaks() {
        let out = "D|Pilote d'affichage Microsoft de base\nD|Standardowa karta VGA\nEND\n";
        assert_eq!(parse_driver(out), Some(false));
        assert_eq!(parse_driver("END\n"), Some(false));
    }

    #[test]
    fn a_localised_adapter_name_still_matches_on_the_vendor_words() {
        let out = "D|\u{865a}\u{62df}\u{663e}\u{793a} Virtual Display\nEND\n";
        assert_eq!(parse_driver(out), Some(true));
    }

    #[test]
    fn driver_output_without_the_end_marker_is_unknown() {
        assert_eq!(parse_driver(""), None);
        assert_eq!(parse_driver("D|Virtual Display Driver\n"), None);
    }

    fn monitor(flags: u32, id: &str) -> AdapterMonitor {
        AdapterMonitor {
            adapter_flags: flags,
            monitor_id: id.into(),
        }
    }

    #[test]
    fn a_virtual_monitor_attached_to_the_desktop_counts_in_every_id_spelling() {
        for id in [
            "\\\\?\\DISPLAY#SDD5669#5&1a2b&0&UID4357#{e6f07b5f-ee97-4a90-b076-33f57bf4eaa7}",
            "DISPLAY\\SDD5669\\5&1A2B&0&UID4357",
            "MONITOR\\SDD5669\\{4d36e96e-e325-11ce-bfc1-08002be10318}\\0003",
            "display\\smkd1ce\\4&1&0&UID2",
        ] {
            assert!(virtual_monitor_attached(&[monitor(0x5, id)]), "{id}");
        }
    }

    #[test]
    fn a_virtual_monitor_listed_but_not_attached_to_the_desktop_does_not_count() {
        // The real failure: PnP still lists the monitor, the desktop has only the laptop panel.
        let listed = [
            monitor(0x7, "\\\\?\\DISPLAY#BOE0A1B#4&1&0&UID8#{guid}"),
            monitor(0x0, "\\\\?\\DISPLAY#SDD5669#5&1a2b&0&UID4357#{guid}"),
        ];
        assert!(!virtual_monitor_attached(&listed));
        assert!(!virtual_monitor_attached(&[]));
    }

    #[test]
    fn a_physical_monitor_attached_to_the_desktop_is_not_virtual() {
        assert!(!virtual_monitor_attached(&[monitor(
            0x5,
            "\\\\?\\DISPLAY#GSM5B09#5&1#{guid}"
        )]));
    }

    #[test]
    fn present_but_detached_gives_screen_lost_after_two_probes_and_attached_does_not() {
        let idle = status(true, true, 0);
        let driver = true;
        let detached = [monitor(0x0, "\\\\?\\DISPLAY#SDD5669#5&1#{guid}")];
        let attached = [monitor(0x1, "\\\\?\\DISPLAY#SDD5669#5&1#{guid}")];
        let state_for = |monitors: &[AdapterMonitor]| {
            let display = Some(DisplayState {
                driver_installed: driver,
                monitor_present: virtual_monitor_attached(monitors),
            });
            // The game was seen on the virtual display before it paused.
            GuardState::default()
                .after_poll(t(0), &idle, false, Some(true), Some(display))
                .after_poll(t(10), &idle, false, Some(false), Some(display))
        };
        let lost = state_for(&detached).inputs(true, true, false);
        assert!(screen_lost(&lost, Duration::zero()));
        let fine = state_for(&attached).inputs(true, true, false);
        assert!(!screen_lost(&fine, Duration::zero()));
    }

    /// Read-only look at this machine's displays; run by hand with `--ignored --nocapture`.
    #[cfg(windows)]
    #[test]
    #[ignore]
    fn live_prints_the_monitors_under_each_adapter() {
        for m in adapter_monitors() {
            println!("flags={:#x} id={}", m.adapter_flags, m.monitor_id);
        }
        println!(
            "attached virtual: {}",
            virtual_monitor_attached(&adapter_monitors())
        );
        println!("probe: {:?}", PnpProbe.probe());
    }
}
