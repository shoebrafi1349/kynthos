//! Repairs a motherboard lighting chip that stopped obeying (A18, seen after some boots).
//!
//! The sign of it: OpenRGB still answers its controller count, but reading the board's data never
//! ends. Restarting OpenRGB alone does not help, so Kynthos closes OpenRGB, asks the elevated helper
//! to restart the USB lighting chip, starts OpenRGB again and lets the engine repaint.
//!
//! `Watch` holds the pure rules; `spawn_watcher` runs them.

use crate::hw_case_fans::{self, HelperError};
use crate::hw_lights::{self, LightsEngine};
use crate::openrgb::{OpenRgb, ProbeOutcome};
use std::sync::Mutex;
use std::time::{Duration, Instant};

/// Silent answers in a row before a repair, so one slow answer never causes one.
pub const SILENT_PROBES_NEEDED: u32 = 2;
/// The shortest time between two repairs.
pub const REPAIR_COOLDOWN: Duration = Duration::from_secs(600);
/// Repairs per run of Kynthos.
pub const MAX_REPAIRS: u32 = 3;

const PROBE_EVERY: Duration = Duration::from_secs(30);
const PROBE_AGAIN: Duration = Duration::from_secs(5);
/// How long OpenRGB gets to find the devices again after a start.
const BACK_WAIT: Duration = Duration::from_secs(25);

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Probe {
    Healthy,
    BoardSilent,
    /// OpenRGB itself does not answer; the engine and the keeper look after that.
    Unreachable,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Step {
    Nothing,
    ProbeAgainSoon,
    Repair,
    GiveUp,
}

/// What Setup and health says about the last repair.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Health {
    Fine,
    /// The helper is missing or older than Kynthos: only the person at the PC can set it up.
    NeedsHelper,
    /// Repairs did not bring the lights back.
    Stuck,
}

/// Whether the lights are Kynthos's to repair right now.
pub fn may_repair(sleeping: bool, handed_back: bool, vendor_running: bool) -> bool {
    !(sleeping || handed_back || vendor_running)
}

#[derive(Debug, Default, Clone)]
pub struct Watch {
    silent: u32,
    repairs: u32,
    last_repair: Option<Instant>,
    gave_up: bool,
}

impl Watch {
    pub fn on_probe(&mut self, probe: Probe, now: Instant) -> Step {
        match probe {
            Probe::Healthy => {
                self.silent = 0;
                self.gave_up = false;
                return Step::Nothing;
            }
            Probe::Unreachable => {
                self.silent = 0;
                return Step::Nothing;
            }
            Probe::BoardSilent => self.silent = self.silent.saturating_add(1),
        }
        if self.gave_up {
            return Step::Nothing;
        }
        if self.silent < SILENT_PROBES_NEEDED {
            return Step::ProbeAgainSoon;
        }
        if self.repairs >= MAX_REPAIRS {
            self.gave_up = true;
            return Step::GiveUp;
        }
        if self
            .last_repair
            .is_some_and(|at| now.saturating_duration_since(at) < REPAIR_COOLDOWN)
        {
            return Step::Nothing;
        }
        Step::Repair
    }

    pub fn repair_started(&mut self, now: Instant) {
        self.repairs = self.repairs.saturating_add(1);
        self.last_repair = Some(now);
        self.silent = 0;
    }
}

static HEALTH: Mutex<Health> = Mutex::new(Health::Fine);

pub fn health() -> Health {
    HEALTH.lock().unwrap_or_else(|e| e.into_inner()).clone()
}

fn set_health(h: Health) {
    *HEALTH.lock().unwrap_or_else(|e| e.into_inner()) = h;
}

async fn probe() -> (Probe, u32) {
    match OpenRgb::probe_controllers(hw_lights::sdk_addr()).await {
        ProbeOutcome::Healthy { device_count } => (Probe::Healthy, device_count),
        ProbeOutcome::ControllerDataTimeout => (Probe::BoardSilent, 0),
        ProbeOutcome::Unreachable => (Probe::Unreachable, 0),
    }
}

/// Watches the board for as long as Kynthos runs; call once.
pub fn spawn_watcher(engine: LightsEngine) {
    tauri::async_runtime::spawn(async move {
        let mut watch = Watch::default();
        let mut usual_devices = 0;
        let mut wait = PROBE_EVERY;
        loop {
            tokio::time::sleep(wait).await;
            wait = PROBE_EVERY;
            if !may_repair(engine.is_sleeping(), hw_lights::is_handed_back(), false) {
                continue;
            }
            let (answer, devices) = probe().await;
            if answer == Probe::Healthy {
                usual_devices = usual_devices.max(devices);
                set_health(Health::Fine);
            }
            match watch.on_probe(answer, Instant::now()) {
                Step::Nothing => {}
                Step::ProbeAgainSoon => wait = PROBE_AGAIN,
                Step::GiveUp => {
                    tracing::warn!("lights: the board still does not answer, no more repairs");
                    set_health(Health::Stuck);
                }
                Step::Repair => {
                    let vendor = tokio::task::spawn_blocking(|| hw_lights::look().vendor_running)
                        .await
                        .unwrap_or(true);
                    // Asked again: the PC may have gone to sleep while the probe waited.
                    if !may_repair(engine.is_sleeping(), hw_lights::is_handed_back(), vendor) {
                        continue;
                    }
                    watch.repair_started(Instant::now());
                    tracing::warn!("lights: the board stopped answering, repairing it");
                    set_health(repair(&engine, usual_devices).await);
                }
            }
        }
    });
}

/// One repair. The engine is paused by a guard that always lets it go again.
async fn repair(engine: &LightsEngine, usual_devices: u32) -> Health {
    // Checked first, so a PC without the helper does not lose OpenRGB for nothing.
    let helper = tokio::task::spawn_blocking(hw_case_fans::call_status).await;
    if !matches!(helper, Ok(Ok(_))) {
        tracing::warn!("lights: cannot repair the board, the Kynthos helper does not answer");
        return Health::NeedsHelper;
    }
    let _paused = engine.pause_for_repair();
    // Closed first: Windows cannot restart a USB device that a program still holds open.
    let reset = tokio::task::spawn_blocking(|| {
        hw_lights::stop_openrgb();
        std::thread::sleep(Duration::from_secs(1));
        let reset = hw_case_fans::reset_lights();
        std::thread::sleep(Duration::from_secs(2));
        reset
    })
    .await;
    let failed = match reset {
        Ok(Ok(n)) => {
            tracing::info!("lights: restarted {n} lighting chip(s)");
            None
        }
        Ok(Err(HelperError::HelperTooOld)) => Some(Health::NeedsHelper),
        Ok(Err(e)) => {
            tracing::warn!("lights: the chip did not restart: {}", e.message());
            Some(Health::Stuck)
        }
        Err(e) => {
            tracing::warn!("lights: the repair stopped: {e}");
            Some(Health::Stuck)
        }
    };
    let mut devices = start_and_wait(usual_devices).await;
    if failed.is_none() && devices < usual_devices {
        tracing::info!("lights: {devices} of {usual_devices} devices are back, one more start");
        let _ = tokio::task::spawn_blocking(hw_lights::stop_openrgb).await;
        devices = start_and_wait(usual_devices).await;
    }
    match failed {
        Some(h) => h,
        None if devices > 0 => {
            tracing::info!("lights: the board answers again");
            Health::Fine
        }
        None => Health::Stuck,
    }
}

/// Starts OpenRGB and gives the number of devices that answer, waiting for the usual number.
async fn start_and_wait(usual_devices: u32) -> u32 {
    if let Ok(Err(m)) = tokio::task::spawn_blocking(hw_lights::start_openrgb).await {
        tracing::warn!("lights: {m}");
        return 0;
    }
    let until = Instant::now() + BACK_WAIT;
    let mut best = 0;
    while Instant::now() < until {
        tokio::time::sleep(Duration::from_secs(1)).await;
        if let (Probe::Healthy, n) = probe().await {
            best = n;
            if n > 0 && n >= usual_devices {
                break;
            }
        }
    }
    best
}

#[cfg(test)]
mod tests {
    use super::*;

    fn silent_twice(w: &mut Watch, now: Instant) -> Step {
        assert_eq!(w.on_probe(Probe::BoardSilent, now), Step::ProbeAgainSoon);
        w.on_probe(Probe::BoardSilent, now)
    }

    #[test]
    fn two_silent_answers_in_a_row_are_needed() {
        let now = Instant::now();
        assert_eq!(silent_twice(&mut Watch::default(), now), Step::Repair);
        for between in [Probe::Healthy, Probe::Unreachable] {
            let mut w = Watch::default();
            assert_eq!(w.on_probe(Probe::BoardSilent, now), Step::ProbeAgainSoon);
            assert_eq!(w.on_probe(between, now), Step::Nothing);
            assert_eq!(w.on_probe(Probe::BoardSilent, now), Step::ProbeAgainSoon);
        }
    }

    #[test]
    fn the_cooldown_holds_a_second_repair_back() {
        let start = Instant::now();
        let mut w = Watch::default();
        assert_eq!(silent_twice(&mut w, start), Step::Repair);
        w.repair_started(start);
        let early = start + REPAIR_COOLDOWN - Duration::from_secs(1);
        assert_eq!(silent_twice(&mut w, early), Step::Nothing);
        assert_eq!(
            w.on_probe(Probe::BoardSilent, start + REPAIR_COOLDOWN),
            Step::Repair
        );
    }

    #[test]
    fn it_gives_up_once_and_a_healthy_board_clears_that() {
        let mut now = Instant::now();
        let mut w = Watch::default();
        for _ in 0..MAX_REPAIRS {
            assert_eq!(silent_twice(&mut w, now), Step::Repair);
            w.repair_started(now);
            now += REPAIR_COOLDOWN;
        }
        assert_eq!(silent_twice(&mut w, now), Step::GiveUp);
        assert_eq!(w.on_probe(Probe::BoardSilent, now), Step::Nothing);
        assert_eq!(w.on_probe(Probe::Healthy, now), Step::Nothing);
        assert!(!w.gave_up);
    }

    #[test]
    fn lights_that_are_not_kynthos_to_run_are_left_alone() {
        assert!(may_repair(false, false, false));
        assert!(!may_repair(true, false, false));
        assert!(!may_repair(false, true, false));
        assert!(!may_repair(false, false, true));
    }
}
