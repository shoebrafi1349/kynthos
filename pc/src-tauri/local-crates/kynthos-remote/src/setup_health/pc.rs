//! Setup and health checks for "wol", "lights", "temps", "art", "unlock" and "updates" (see `super`).
//! Every check is read only; only `fix` changes anything.

use super::{FixResult, Item, Status};
use crate::hw_api::{self, TakeoverOutcome};
use crate::hw_lights::{self, Found, Owner};
use crate::lights::repair;
use crate::wake_unlock::machine::SignIn;
use kynthos_apollo::{ApolloService, credentials};
use kynthos_setup::elevate::ExitOutcome;
use kynthos_setup::wake::{WakeAdapter, run_enable_script};
use kynthos_setup::wake_check::{SleepStates, read_sleep_states, verdict};
use std::sync::Arc;
use tauri::Manager;

pub(super) const WOL_TITLE: &str = "Wake from sleep";
const WOL_PURPOSE: &str =
    "Wakes this PC from sleep automatically when you tap Play on your phone or TV.";

pub(super) const LIGHTS_TITLE: &str = "Lights";
const LIGHTS_PURPOSE: &str =
    "Syncs this PC's case and keyboard lights with Kynthos and the game you are playing.";
const OPENRGB_URL: &str = "https://openrgb.org";

pub(super) const TEMPS_TITLE: &str = "Temperatures and power";
const TEMPS_PURPOSE: &str = "Shows live CPU temperature and total PC power draw while you stream.";
const LHM_URL: &str = "https://github.com/LibreHardwareMonitor/LibreHardwareMonitor";

pub(super) const ART_TITLE: &str = "Game art";
const ART_PURPOSE: &str =
    "Downloads crisp cover art, wide banners, and logos for every game in your library.";
const SGDB_API_URL: &str = "https://www.steamgriddb.com/profile/preferences/api";

pub(super) const UNLOCK_TITLE: &str = "Wake and unlock sign-in";
const UNLOCK_PURPOSE: &str =
    "Lets phones you trust wake this PC and unlock Windows after a fingerprint.";

pub(super) const UPDATES_TITLE: &str = "Updates";
const UPDATES_PURPOSE: &str =
    "Keeps Kynthos on this PC and your phone up to date with fixes and improvements.";
const RELEASES_URL: &str = "https://github.com/shoebrafi1349/kynthos-pc/releases";

/// Checks one item. Unknown ids answer a placeholder.
pub async fn check(id: &str) -> Item {
    match id {
        "wol" => check_wol().await,
        "lights" => check_lights().await,
        "temps" => check_temps().await,
        "art" => check_art().await,
        "unlock" => decide_unlock(&read_sign_in().await),
        "updates" => check_updates().await,
        _ => Item::new(id, id, "", true).status(Status::Optional, "Unknown check."),
    }
}

/// Runs one item's Fix.
pub async fn fix(id: &str) -> FixResult {
    match id {
        "wol" => fix_wol().await,
        "lights" => fix_lights().await,
        "temps" => fix_temps().await,
        "art" => fix_art().await,
        "unlock" | "updates" => FixResult::Failed(format!("{id} has no automatic fix.")),
        _ => FixResult::Failed(format!("There is no setup item called \"{id}\".")),
    }
}

// ------------------------------------------------------------------ wol

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BiosMaker {
    Asus,
    Gigabyte,
    Msi,
    Asrock,
    Other,
}

impl BiosMaker {
    /// Matches motherboard manufacturer strings from Windows case-insensitively ("Micro-Star" -> MSI).
    pub fn from_manufacturer(raw: &str) -> Self {
        let lower = raw.trim().to_ascii_lowercase();
        if lower.contains("asus") {
            Self::Asus
        } else if lower.contains("gigabyte") {
            Self::Gigabyte
        } else if lower.contains("msi") || lower.contains("micro-star") {
            Self::Msi
        } else if lower.contains("asrock") {
            Self::Asrock
        } else {
            Self::Other
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::Asus => "ASUS",
            Self::Gigabyte => "Gigabyte",
            Self::Msi => "MSI",
            Self::Asrock => "ASRock",
            Self::Other => "Other",
        }
    }

    pub fn bios_step(self) -> &'static str {
        match self {
            Self::Asus => {
                "Turn on Wake on LAN in your ASUS BIOS: Advanced -> APM Configuration -> Power On By PCI-E -> Enabled."
            }
            Self::Gigabyte => {
                "Turn on Wake on LAN in your Gigabyte BIOS: Settings -> Platform Power -> Wake on LAN -> Enabled."
            }
            Self::Msi => {
                "Turn on Wake on LAN in your MSI BIOS: Settings -> Advanced -> Wake Up Event Setup -> Resume By PCI-E Device -> Enabled."
            }
            Self::Asrock => {
                "Turn on Wake on LAN in your ASRock BIOS: Advanced -> ACPI Configuration -> PCI Devices Power On -> Enabled."
            }
            Self::Other => {
                "Turn on Wake on LAN in your BIOS: Open Power, Advanced, or Network settings and turn on Wake on LAN, Wake on PCI-E, or PME Event Wake Up."
            }
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WolProbe {
    pub adapters: Vec<WakeAdapter>,
    pub sleep_states: SleepStates,
    pub wake_armed: Vec<String>,
    pub board_maker: String,
}

/// Parses `powercfg /devicequery wake_armed` output into trimmed device names.
pub fn parse_wake_armed(output: &str) -> Vec<String> {
    output
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty() && !l.eq_ignore_ascii_case("none"))
        .map(str::to_string)
        .collect()
}

fn is_armed(adapter: &WakeAdapter, wake_armed: &[String]) -> bool {
    let desc = adapter.description.trim();
    !desc.is_empty()
        && wake_armed
            .iter()
            .any(|entry| entry.eq_ignore_ascii_case(desc))
}

fn pattern_off(adapter: &WakeAdapter) -> bool {
    matches!(adapter.wake_on_pattern.as_str(), "Disabled" | "Unsupported")
}

/// Pure decision for the `"wol"` item from probe inputs.
pub fn decide_wol(probe: &WolProbe) -> Item {
    let maker = BiosMaker::from_manufacturer(&probe.board_maker);
    let connected: Vec<&WakeAdapter> = probe.adapters.iter().filter(|a| a.connected).collect();
    let adapter_detail = if connected.is_empty() {
        "None".to_string()
    } else {
        connected
            .iter()
            .map(|a| {
                let d = a.description.trim();
                if d.is_empty() { a.name.trim() } else { d }
            })
            .collect::<Vec<_>>()
            .join(", ")
    };

    let item = Item::new("wol", WOL_TITLE, WOL_PURPOSE, false)
        .step(maker.bios_step())
        .step("Use a network cable if you can: wake over Wi-Fi works on few PCs.")
        .detail("maker", maker.label())
        .detail("adapter", adapter_detail);

    // Adapters that cannot wake the PC at all (magic packet "Unsupported") are not judged.
    let capable: Vec<&WakeAdapter> = connected
        .iter()
        .copied()
        .filter(|a| {
            matches!(
                a.wake_on_magic_packet.as_str(),
                "Enabled" | "Disabled" | "Unknown"
            )
        })
        .collect();
    let magic_ok =
        !capable.is_empty() && capable.iter().all(|a| a.wake_on_magic_packet == "Enabled");
    let pattern_ok = !capable.is_empty() && capable.iter().all(|a| pattern_off(a));
    let armed_ok = !capable.is_empty() && capable.iter().all(|a| is_armed(a, &probe.wake_armed));
    let sleep_verdict = verdict(&probe.adapters, probe.sleep_states);
    let sleep_ok = sleep_verdict.can_wake == Some(true);

    if magic_ok && pattern_ok && armed_ok && sleep_ok {
        return item.status(Status::Ready, "Your phone can wake this PC from sleep.");
    }

    let summary = if connected.is_empty() {
        "No connected physical network adapter was found."
    } else if capable.is_empty() {
        "Your network adapter cannot wake this PC from sleep. Use a network cable if you can."
    } else if !magic_ok {
        "Wake on Magic Packet is turned off on your network adapter."
    } else if capable.iter().any(|a| a.wake_on_pattern == "Enabled") {
        "Wake on Pattern Match is turned on, which can cause random wake ups."
    } else if !pattern_ok {
        "Could not confirm that Wake on Pattern Match is turned off on your network adapter."
    } else if !armed_ok {
        "Windows has not allowed your network adapter to wake this PC from sleep."
    } else {
        match sleep_verdict.reason {
            "modern_standby" | "modern_standby_connected" => {
                "This PC uses Modern Standby, so wake from sleep over the network may not work."
            }
            "wifi_only" => {
                "This PC is connected over Wi-Fi only; wake over Wi-Fi works on few PCs."
            }
            "sleep_unknown" => "Could not confirm classic sleep (S3) support on this PC.",
            _ => "This PC is not set up to wake from sleep yet.",
        }
    };

    item.status(Status::Problem, summary)
        .fix("Turn on wake from sleep", true)
}

fn read_wake_armed() -> Vec<String> {
    let exe = kynthos_setup::elevate::system32_dir().join("powercfg.exe");
    crate::pc_live::run_hidden(&exe.to_string_lossy(), &["/devicequery", "wake_armed"])
        .map(|out| parse_wake_armed(&out))
        .unwrap_or_default()
}

fn read_board_maker() -> String {
    let ps = kynthos_setup::elevate::powershell_exe();
    crate::pc_live::run_hidden(
        &ps,
        &[
            "-NoProfile",
            "-NonInteractive",
            "-Command",
            "(Get-CimInstance Win32_BaseBoard | Select-Object -First 1).Manufacturer",
        ],
    )
    .map(|out| out.trim().to_string())
    .unwrap_or_default()
}

async fn check_wol() -> Item {
    let (adapters_res, sleep_res, armed_res, maker_res) = tokio::join!(
        tokio::task::spawn_blocking(kynthos_setup::wake::read_adapters),
        tokio::task::spawn_blocking(read_sleep_states),
        tokio::task::spawn_blocking(read_wake_armed),
        tokio::task::spawn_blocking(read_board_maker),
    );
    decide_wol(&WolProbe {
        adapters: adapters_res.ok().and_then(Result::ok).unwrap_or_default(),
        sleep_states: sleep_res.unwrap_or_default(),
        wake_armed: armed_res.unwrap_or_default(),
        board_maker: maker_res.unwrap_or_default(),
    })
}

async fn fix_wol() -> FixResult {
    match run_enable_script().await {
        Ok(ExitOutcome::Success | ExitOutcome::RestartNeeded) => FixResult::Done,
        Ok(ExitOutcome::UserCancelled) => FixResult::Failed(
            "The Windows permission question was answered No. Press Fix again and choose Yes."
                .into(),
        ),
        Ok(ExitOutcome::Failed(3)) => {
            FixResult::Failed(kynthos_setup::wake::WAKE_NOT_APPLIED_MESSAGE.into())
        }
        Ok(_) => FixResult::Failed(kynthos_setup::wake::WAKE_REFUSED_MESSAGE.into()),
        Err(e) => {
            if let Some(d) = &e.details {
                tracing::warn!("setup_health/pc: enable wake from sleep: {d}");
            }
            FixResult::Failed(e.message)
        }
    }
}

// ------------------------------------------------------------------ lights

/// Pure decision for the `"lights"` item from what was found on the PC.
pub fn decide_lights(found: &Found) -> Item {
    let item = Item::new("lights", LIGHTS_TITLE, LIGHTS_PURPOSE, true);
    match hw_lights::decide_owner(
        found.sdk_reachable,
        found.vendor_running,
        found.openrgb_installed,
    ) {
        Owner::Vendor => {
            let mut item = item
                .status(
                    Status::Problem,
                    "Another lighting app (such as Gigabyte Control Center) is running the lights.",
                )
                .step("Press Let Kynthos run the lights to pause the other lighting app and start OpenRGB.")
                .fix("Let Kynthos run the lights", true);
            if !found.openrgb_installed {
                item = item.link("Get OpenRGB", OPENRGB_URL);
            }
            item
        }
        Owner::Kynthos if found.sdk_reachable => {
            item.status(Status::Ready, "Kynthos runs your PC lights through OpenRGB.")
        }
        Owner::Kynthos if found.openrgb_running => openrgb_sdk_off_item(item),
        Owner::Kynthos => item
            .status(
                Status::Problem,
                "OpenRGB is installed, but it is not running.",
            )
            .step("Press Start OpenRGB so Kynthos can control your lights.")
            .fix("Start OpenRGB", false),
        Owner::None if found.openrgb_running => openrgb_sdk_off_item(item),
        Owner::None => item
            .status(Status::Optional, "OpenRGB is not installed on this PC.")
            .step("Download and install OpenRGB 1.0 or newer from openrgb.org.")
            .step("Open OpenRGB, go to SDK Server, press Start Server, and turn on \"Start server at launch\" in Settings.")
            .link("Get OpenRGB", OPENRGB_URL),
    }
}

fn openrgb_sdk_off_item(item: Item) -> Item {
    item.status(
        Status::Problem,
        "OpenRGB is running, but its SDK server is off.",
    )
    .step("In OpenRGB open SDK Server.")
    .step("Press Start Server.")
    .step("Turn on \"Start server at launch\" in its settings.")
}

async fn check_lights() -> Item {
    let Ok(found) = tokio::task::spawn_blocking(hw_lights::look).await else {
        return Item::new("lights", LIGHTS_TITLE, LIGHTS_PURPOSE, true)
            .status(Status::Problem, "Could not check PC lights.");
    };
    with_board_health(decide_lights(&found), &repair::health())
}

/// Replaces "ready" when the board stopped answering and Kynthos could not bring it back.
fn with_board_health(item: Item, health: &repair::Health) -> Item {
    if item.status != Status::Ready {
        return item;
    }
    match health {
        repair::Health::Fine => item,
        repair::Health::NeedsHelper => item
            .status(
                Status::Problem,
                "The motherboard lights stopped obeying. The Kynthos helper can restart them, but it needs setting up again.",
            )
            .step("Press Set up the helper, then Yes when Windows asks on the PC.")
            .fix("Set up the helper", true),
        repair::Health::Stuck => item
            .status(
                Status::Problem,
                "The motherboard lights stopped obeying and restarting them did not help.",
            )
            .step("Shut the PC down fully (not Restart), wait ten seconds, then turn it on."),
    }
}

fn plain_helper_error(what: &str, e: &str) -> FixResult {
    if e.contains("not part of this Kynthos build") || e.contains("which Windows user") {
        return FixResult::Failed(e.to_string());
    }
    tracing::warn!("setup_health/pc: {what}: {e}");
    let text = match what {
        "set up the helper" => "The Kynthos helper could not be set up. Try Fix again on the PC.",
        _ => "The sensors helper could not be started. Try Fix again on the PC.",
    };
    FixResult::Failed(text.to_string())
}

async fn fix_lights() -> FixResult {
    if repair::health() == repair::Health::NeedsHelper {
        return match tokio::task::spawn_blocking(crate::hw_case_fans::start_install).await {
            Ok(Ok(())) => FixResult::WaitingOnPc(
                "Windows is asking for permission on the PC. Press Yes there.".into(),
            ),
            Ok(Err(m)) => plain_helper_error("set up the helper", &m),
            Err(e) => plain_helper_error("set up the helper", &e.to_string()),
        };
    }
    let Ok(found) = tokio::task::spawn_blocking(hw_lights::look).await else {
        return FixResult::Failed("Could not inspect the lighting setup.".into());
    };
    match hw_lights::decide_owner(
        found.sdk_reachable,
        found.vendor_running,
        found.openrgb_installed,
    ) {
        Owner::Vendor => match hw_api::takeover().await {
            Ok(TakeoverOutcome::Done) => FixResult::Done,
            Ok(TakeoverOutcome::WaitingOnPc) => FixResult::WaitingOnPc(
                "Windows is asking for permission on the PC. Press Yes there.".into(),
            ),
            Err(e) => FixResult::Failed(e.message()),
        },
        Owner::Kynthos if !found.sdk_reachable && !found.openrgb_running && found.openrgb_installed => {
            hw_lights::set_handed_back(false);
            match hw_api::start_openrgb_and_wait().await {
                Ok(()) => FixResult::Done,
                Err(m) => FixResult::Failed(m),
            }
        }
        Owner::Kynthos if found.sdk_reachable => FixResult::Done,
        Owner::Kynthos => FixResult::Failed(
            "OpenRGB is running, but its SDK server is off. In OpenRGB open SDK Server and press Start Server."
                .into(),
        ),
        Owner::None => FixResult::Failed(
            "OpenRGB is not installed on this PC. Install OpenRGB 1.0 or newer first.".into(),
        ),
    }
}

// ------------------------------------------------------------------ temps

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TempsProbe {
    pub has_battery: bool,
    pub cpu_celsius: Option<f64>,
    pub gpu_celsius: Option<f32>,
    pub helper_bundled: bool,
}

/// Pure decision for the `"temps"` item from probe inputs.
pub fn decide_temps(probe: &TempsProbe) -> Item {
    let item =
        Item::new("temps", TEMPS_TITLE, TEMPS_PURPOSE, true).link("LibreHardwareMonitor", LHM_URL);
    if probe.has_battery {
        return item.status(Status::Ready, "Windows reports this laptop's temperatures.");
    }

    let cpu = probe.cpu_celsius.filter(|c| c.is_finite());
    let gpu = probe.gpu_celsius.filter(|g| g.is_finite());

    if let Some(cpu_c) = cpu {
        let cpu_r = cpu_c.round() as i32;
        let summary = match gpu {
            Some(gpu_c) => format!("CPU {cpu_r} C, GPU {} C right now.", gpu_c.round() as i32),
            None => format!("CPU {cpu_r} C right now."),
        };
        return item.status(Status::Ready, summary);
    }

    if probe.helper_bundled {
        let summary = match gpu {
            Some(gpu_c) => format!(
                "The sensors helper is not running yet. GPU {} C right now.",
                gpu_c.round() as i32
            ),
            None => "The sensors helper is not running yet.".to_string(),
        };
        return item
            .status(Status::Needs, summary)
            .step("Press Turn on temperatures and choose Yes on the Windows permission prompt.")
            .step("Uses LibreHardwareMonitor to read desktop CPU temperatures.")
            .fix("Turn on temperatures", true);
    }

    item.status(Status::Needs, "This copy of Kynthos has no sensors helper.")
        .step("Desktop CPU temperatures need the bundled LibreHardwareMonitor helper.")
}

async fn check_temps() -> Item {
    let probe = tokio::task::spawn_blocking(|| {
        let has_battery = crate::power::has_battery();
        if has_battery {
            return TempsProbe {
                has_battery: true,
                cpu_celsius: None,
                gpu_celsius: None,
                helper_bundled: false,
            };
        }
        TempsProbe {
            has_battery: false,
            cpu_celsius: crate::hw_case_fans::status().and_then(|s| s.cpu_celsius),
            gpu_celsius: crate::hw_gpu::read_gpu().celsius,
            helper_bundled: crate::hw_case_fans::bundled_dir().is_some(),
        }
    })
    .await
    .unwrap_or(TempsProbe {
        has_battery: false,
        cpu_celsius: None,
        gpu_celsius: None,
        helper_bundled: false,
    });
    decide_temps(&probe)
}

async fn fix_temps() -> FixResult {
    let is_laptop = tokio::task::spawn_blocking(crate::power::has_battery)
        .await
        .unwrap_or(false);
    if is_laptop {
        return FixResult::Done;
    }
    match tokio::task::spawn_blocking(crate::hw_case_fans::start_install).await {
        Ok(Ok(())) => {
            let ready = tokio::task::spawn_blocking(|| {
                crate::hw_case_fans::status()
                    .and_then(|s| s.cpu_celsius)
                    .is_some()
            })
            .await
            .unwrap_or(false);
            if ready {
                FixResult::Done
            } else {
                FixResult::WaitingOnPc(
                    "Windows is asking for permission on the PC. Press Yes there.".into(),
                )
            }
        }
        Ok(Err(m)) => plain_helper_error("start the sensors helper", &m),
        Err(e) => plain_helper_error("start the sensors helper", &e.to_string()),
    }
}

// ------------------------------------------------------------------ art

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ArtProbe {
    pub key_saved: bool,
    pub with_art: usize,
    pub total: usize,
}

/// Pure decision for the `"art"` item from probe inputs. Never receives or exposes the key itself.
pub fn decide_art(probe: &ArtProbe) -> Item {
    let item = Item::new("art", ART_TITLE, ART_PURPOSE, true)
        .link("SteamGridDB API key", SGDB_API_URL)
        .detail("with_art", probe.with_art.to_string())
        .detail("total", probe.total.to_string())
        .detail("key_saved", if probe.key_saved { "yes" } else { "no" });

    if !probe.key_saved {
        return item
            .status(Status::Needs, "Add a free SteamGridDB key to download art.")
            .step("Make a free account on SteamGridDB.")
            .step("Open the API page and copy the key.")
            .step("Paste it on the PC in Setup and health > Game art.");
    }

    if probe.with_art >= probe.total {
        let summary = if probe.total == 0 {
            "SteamGridDB key is saved. No games in your library yet.".to_string()
        } else if probe.total == 1 {
            "Your 1 game has art.".to_string()
        } else {
            format!("All {} games have art.", probe.total)
        };
        return item.status(Status::Ready, summary);
    }

    item.status(
        Status::Needs,
        format!("{} of {} games have art.", probe.with_art, probe.total),
    )
    .step("Press Find missing art to download art for the rest of your library.")
    .fix("Find missing art", false)
}

fn apollo_service() -> Option<Arc<ApolloService>> {
    crate::shared()?
        .app
        .try_state::<Arc<ApolloService>>()
        .map(|s| s.inner().clone())
}

async fn check_art() -> Item {
    let probe = tokio::task::spawn_blocking(|| {
        let key_saved = credentials::steamgriddb_key().is_ok();
        let (with_art, total) = apollo_service()
            .and_then(|svc| svc.art_counts().ok())
            .unwrap_or((0, 0));
        ArtProbe {
            key_saved,
            with_art,
            total,
        }
    })
    .await
    .unwrap_or(ArtProbe {
        key_saved: false,
        with_art: 0,
        total: 0,
    });
    decide_art(&probe)
}

async fn fix_art() -> FixResult {
    let key_saved = tokio::task::spawn_blocking(|| credentials::steamgriddb_key().is_ok())
        .await
        .unwrap_or(false);
    if !key_saved {
        return FixResult::Failed("Add a free SteamGridDB key first.".into());
    }
    let Some(svc) = apollo_service() else {
        return FixResult::Failed(
            "The game library is still starting. Try again in a moment.".into(),
        );
    };
    tokio::spawn(async move {
        svc.fill_missing_art().await;
    });
    FixResult::Done
}

// ------------------------------------------------------------------ unlock

async fn read_sign_in() -> SignIn {
    tokio::task::spawn_blocking(crate::wake_unlock::machine::read_sign_in)
        .await
        .unwrap_or_default()
}

/// Pure decision for the `"unlock"` item. Turning it on is on the page's Wake and unlock tab, because
/// Windows asks for the password there.
pub fn decide_unlock(sign_in: &SignIn) -> Item {
    let (status, summary) = if sign_in.needs_new_password {
        (
            Status::Problem,
            "The Windows password changed. Enter the new one in the Wake and unlock tab.",
        )
    } else if sign_in.installed {
        (Status::Ready, "On. Phones you allowed can unlock this PC.")
    } else if sign_in.partial {
        (
            Status::Problem,
            "Only partly there. Turn it on again in the Wake and unlock tab.",
        )
    } else {
        (
            Status::Optional,
            "Off. You can turn it on in the Wake and unlock tab.",
        )
    };
    Item::new("unlock", UNLOCK_TITLE, UNLOCK_PURPOSE, true).status(status, summary)
}

// ------------------------------------------------------------------ updates

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct UpdatesProbe {
    pub version: Option<String>,
    pub host_auto_update: bool,
}

/// Pure decision for the `"updates"` item from probe inputs.
pub fn decide_updates(probe: &UpdatesProbe) -> Item {
    let auto_text = if probe.host_auto_update { "on" } else { "off" };
    let mut item = Item::new("updates", UPDATES_TITLE, UPDATES_PURPOSE, false)
        .link("Kynthos releases", RELEASES_URL)
        .detail("host_auto_update", auto_text);

    let summary = match probe
        .version
        .as_deref()
        .map(str::trim)
        .filter(|v| !v.is_empty())
    {
        Some(v) => {
            item = item.detail("version", v);
            format!("Kynthos {v}. Streaming host updates are {auto_text}.")
        }
        None => format!("Kynthos is installed. Streaming host updates are {auto_text}."),
    };

    item.status(Status::Ready, summary)
}

async fn check_updates() -> Item {
    let version = crate::shared().map(|s| s.pair.info.version.clone());
    let host_auto_update =
        tokio::task::spawn_blocking(kynthos_health::service::auto_update_enabled)
            .await
            .unwrap_or(false);
    decide_updates(&UpdatesProbe {
        version,
        host_auto_update,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wired_adapter(up: bool) -> WakeAdapter {
        WakeAdapter {
            name: "Ethernet".into(),
            description: "Realtek Gaming 2.5GbE Family Controller".into(),
            connected: up,
            mac: "AA:BB:CC:DD:EE:FF".into(),
            wake_on_magic_packet: "Enabled".into(),
            wake_on_pattern: "Disabled".into(),
        }
    }

    fn s3_sleep() -> SleepStates {
        SleepStates {
            s3: true,
            s0_modern: false,
            s0_network_connected: false,
            hibernate: true,
            fast_startup: false,
            known: true,
        }
    }

    fn good_wol_probe() -> WolProbe {
        WolProbe {
            adapters: vec![wired_adapter(true)],
            sleep_states: s3_sleep(),
            wake_armed: vec!["Realtek Gaming 2.5GbE Family Controller".into()],
            board_maker: "Gigabyte Technology Co., Ltd.".into(),
        }
    }

    #[test]
    fn bios_maker_matches_case_insensitively_and_maps_micro_star_to_msi() {
        assert_eq!(
            BiosMaker::from_manufacturer("ASUSTeK COMPUTER INC."),
            BiosMaker::Asus
        );
        assert_eq!(BiosMaker::from_manufacturer("asus"), BiosMaker::Asus);
        assert_eq!(
            BiosMaker::from_manufacturer("Gigabyte Technology Co., Ltd."),
            BiosMaker::Gigabyte
        );
        assert_eq!(
            BiosMaker::from_manufacturer("Micro-Star International Co., Ltd."),
            BiosMaker::Msi
        );
        assert_eq!(BiosMaker::from_manufacturer("msi"), BiosMaker::Msi);
        assert_eq!(BiosMaker::from_manufacturer("ASRock"), BiosMaker::Asrock);
        assert_eq!(BiosMaker::from_manufacturer("Dell Inc."), BiosMaker::Other);
        assert_eq!(BiosMaker::from_manufacturer(""), BiosMaker::Other);
    }

    #[test]
    fn wake_armed_parser_skips_none_and_blank_lines() {
        assert_eq!(parse_wake_armed("NONE\r\n"), Vec::<String>::new());
        assert_eq!(
            parse_wake_armed(
                "  HID Keyboard Device \r\n\nRealtek Gaming 2.5GbE Family Controller\r\n"
            ),
            vec![
                "HID Keyboard Device",
                "Realtek Gaming 2.5GbE Family Controller"
            ]
        );
    }

    #[test]
    fn wol_ready_when_connected_adapter_and_sleep_are_all_good() {
        let mut p = good_wol_probe();
        // An unplugged adapter with pattern wake on must not break Ready.
        let mut unplugged = wired_adapter(false);
        unplugged.wake_on_magic_packet = "Disabled".into();
        unplugged.wake_on_pattern = "Enabled".into();
        p.adapters.push(unplugged);

        let item = decide_wol(&p);
        assert_eq!(item.status, Status::Ready);
        assert!(!item.optional);
        assert!(item.fix.is_none());
        assert_eq!(item.summary, "Your phone can wake this PC from sleep.");
        assert_eq!(
            item.detail.get("maker").map(String::as_str),
            Some("Gigabyte")
        );
        assert_eq!(
            item.detail.get("adapter").map(String::as_str),
            Some("Realtek Gaming 2.5GbE Family Controller")
        );
        assert!(item.steps[0].contains("Platform Power -> Wake on LAN -> Enabled"));
        assert_eq!(
            item.steps[1],
            "Use a network cable if you can: wake over Wi-Fi works on few PCs."
        );
    }

    #[test]
    fn wol_is_problem_with_admin_fix_if_pattern_enabled_or_not_armed_or_magic_off_or_modern_standby()
     {
        let mut pattern_on = good_wol_probe();
        pattern_on.adapters[0].wake_on_pattern = "Enabled".into();
        let item = decide_wol(&pattern_on);
        assert_eq!(item.status, Status::Problem);
        let fix = item.fix.unwrap();
        assert_eq!(fix.label, "Turn on wake from sleep");
        assert!(fix.admin);

        let mut not_armed = good_wol_probe();
        not_armed.wake_armed.clear();
        let item = decide_wol(&not_armed);
        assert_eq!(item.status, Status::Problem);
        assert!(item.fix.unwrap().admin);

        let mut magic_off = good_wol_probe();
        magic_off.adapters[0].wake_on_magic_packet = "Disabled".into();
        let item = decide_wol(&magic_off);
        assert_eq!(item.status, Status::Problem);
        assert!(item.fix.unwrap().admin);

        let mut modern = good_wol_probe();
        modern.sleep_states = SleepStates {
            s3: false,
            s0_modern: true,
            s0_network_connected: false,
            hibernate: false,
            fast_startup: false,
            known: true,
        };
        let item = decide_wol(&modern);
        assert_eq!(item.status, Status::Problem);
        assert!(item.summary.contains("Modern Standby"));
        assert!(item.fix.unwrap().admin);
    }

    fn wifi_adapter(up: bool, magic: &str) -> WakeAdapter {
        WakeAdapter {
            name: "Wi-Fi".into(),
            description: "MediaTek Wi-Fi 6E MT7902 Adapter".into(),
            connected: up,
            mac: "11:22:33:44:55:66".into(),
            wake_on_magic_packet: magic.into(),
            wake_on_pattern: "Unsupported".into(),
        }
    }

    #[test]
    fn wol_ready_when_wifi_cannot_wake_but_ethernet_is_armed() {
        let mut p = good_wol_probe();
        p.adapters.push(wifi_adapter(true, "Unsupported"));
        p.wake_armed.push("MediaTek Wi-Fi 6E MT7902 Adapter".into());

        let item = decide_wol(&p);
        assert_eq!(item.status, Status::Ready);
        assert_eq!(item.summary, "Your phone can wake this PC from sleep.");
    }

    #[test]
    fn wol_says_adapter_cannot_wake_when_only_wifi_is_connected() {
        let mut p = good_wol_probe();
        p.adapters = vec![wifi_adapter(true, "Unsupported")];
        p.wake_armed = vec!["MediaTek Wi-Fi 6E MT7902 Adapter".into()];

        let item = decide_wol(&p);
        assert_ne!(item.status, Status::Ready);
        assert!(item.summary.contains("cannot wake"));
    }

    #[test]
    fn lights_decisions_cover_all_five_states() {
        let ready = decide_lights(&Found {
            sdk_reachable: true,
            vendor_running: false,
            openrgb_running: true,
            openrgb_installed: true,
        });
        assert_eq!(ready.status, Status::Ready);
        assert!(ready.optional);
        assert!(ready.fix.is_none());

        let vendor = decide_lights(&Found {
            sdk_reachable: false,
            vendor_running: true,
            openrgb_running: false,
            openrgb_installed: true,
        });
        assert_eq!(vendor.status, Status::Problem);
        let fix = vendor.fix.unwrap();
        assert_eq!(fix.label, "Let Kynthos run the lights");
        assert!(fix.admin);

        let not_running = decide_lights(&Found {
            sdk_reachable: false,
            vendor_running: false,
            openrgb_running: false,
            openrgb_installed: true,
        });
        assert_eq!(not_running.status, Status::Problem);
        let fix = not_running.fix.unwrap();
        assert_eq!(fix.label, "Start OpenRGB");
        assert!(!fix.admin);

        let sdk_off = decide_lights(&Found {
            sdk_reachable: false,
            vendor_running: false,
            openrgb_running: true,
            openrgb_installed: true,
        });
        assert_eq!(sdk_off.status, Status::Problem);
        assert!(sdk_off.fix.is_none());
        assert!(
            sdk_off
                .steps
                .iter()
                .any(|s| s.contains("Start server at launch"))
        );

        let not_installed = decide_lights(&Found {
            sdk_reachable: false,
            vendor_running: false,
            openrgb_running: false,
            openrgb_installed: false,
        });
        assert_eq!(not_installed.status, Status::Optional);
        assert!(not_installed.fix.is_none());
        assert_eq!(not_installed.links[0].url, OPENRGB_URL);
        assert!(not_installed.steps.iter().any(|s| s.contains("1.0")));
    }

    #[test]
    fn a_board_that_does_not_answer_is_a_problem_only_when_the_rest_is_ready() {
        let ready = || Item::new("lights", "", "", true).status(Status::Ready, "ok");
        assert_eq!(
            with_board_health(ready(), &repair::Health::Fine).status,
            Status::Ready
        );
        let helper = with_board_health(ready(), &repair::Health::NeedsHelper);
        assert_eq!(helper.status, Status::Problem);
        assert!(helper.fix.unwrap().admin);
        let stuck = with_board_health(ready(), &repair::Health::Stuck);
        assert_eq!(stuck.status, Status::Problem);
        assert!(stuck.fix.is_none());
        let off = Item::new("lights", "", "", true).status(Status::Optional, "not installed");
        assert_eq!(
            with_board_health(off, &repair::Health::Stuck).status,
            Status::Optional
        );
    }

    #[test]
    fn temps_decisions_cover_laptop_and_desktop_states() {
        let laptop = decide_temps(&TempsProbe {
            has_battery: true,
            cpu_celsius: None,
            gpu_celsius: None,
            helper_bundled: false,
        });
        assert_eq!(laptop.status, Status::Ready);
        assert!(laptop.optional);
        assert!(laptop.fix.is_none());
        assert_eq!(
            laptop.summary,
            "Windows reports this laptop's temperatures."
        );
        assert_eq!(laptop.links[0].url, LHM_URL);

        let desktop_cpu_only = decide_temps(&TempsProbe {
            has_battery: false,
            cpu_celsius: Some(54.2),
            gpu_celsius: None,
            helper_bundled: true,
        });
        assert_eq!(desktop_cpu_only.status, Status::Ready);
        assert!(desktop_cpu_only.fix.is_none());
        assert_eq!(desktop_cpu_only.summary, "CPU 54 C right now.");

        let desktop_cpu_gpu = decide_temps(&TempsProbe {
            has_battery: false,
            cpu_celsius: Some(54.0),
            gpu_celsius: Some(61.0),
            helper_bundled: true,
        });
        assert_eq!(desktop_cpu_gpu.status, Status::Ready);
        assert_eq!(desktop_cpu_gpu.summary, "CPU 54 C, GPU 61 C right now.");

        let bundled = decide_temps(&TempsProbe {
            has_battery: false,
            cpu_celsius: None,
            gpu_celsius: None,
            helper_bundled: true,
        });
        assert_eq!(bundled.status, Status::Needs);
        let fix = bundled.fix.unwrap();
        assert_eq!(fix.label, "Turn on temperatures");
        assert!(fix.admin);

        let not_bundled = decide_temps(&TempsProbe {
            has_battery: false,
            cpu_celsius: None,
            gpu_celsius: Some(58.0),
            helper_bundled: false,
        });
        assert_eq!(not_bundled.status, Status::Needs);
        assert!(not_bundled.fix.is_none());
        assert_eq!(
            not_bundled.summary,
            "This copy of Kynthos has no sensors helper."
        );
    }

    #[test]
    fn art_decisions_cover_all_three_states_and_details() {
        let ready = decide_art(&ArtProbe {
            key_saved: true,
            with_art: 23,
            total: 23,
        });
        assert_eq!(ready.status, Status::Ready);
        assert!(ready.optional);
        assert!(ready.fix.is_none());
        assert_eq!(ready.summary, "All 23 games have art.");
        assert_eq!(ready.detail.get("with_art").map(String::as_str), Some("23"));
        assert_eq!(ready.detail.get("total").map(String::as_str), Some("23"));
        assert_eq!(
            ready.detail.get("key_saved").map(String::as_str),
            Some("yes")
        );

        let missing = decide_art(&ArtProbe {
            key_saved: true,
            with_art: 18,
            total: 23,
        });
        assert_eq!(missing.status, Status::Needs);
        let fix = missing.fix.unwrap();
        assert_eq!(fix.label, "Find missing art");
        assert!(!fix.admin);

        let no_key = decide_art(&ArtProbe {
            key_saved: false,
            with_art: 0,
            total: 23,
        });
        assert_eq!(no_key.status, Status::Needs);
        assert!(no_key.fix.is_none());
        assert_eq!(
            no_key.summary,
            "Add a free SteamGridDB key to download art."
        );
        assert_eq!(no_key.links[0].url, SGDB_API_URL);
        assert_eq!(
            no_key.detail.get("key_saved").map(String::as_str),
            Some("no")
        );
        assert!(
            no_key
                .steps
                .iter()
                .any(|s| s.contains("Setup and health > Game art"))
        );
    }

    #[test]
    fn unlock_says_how_it_stands_and_is_never_needed() {
        let of = |installed, partial, needs_new_password| {
            decide_unlock(&SignIn {
                installed,
                partial,
                needs_new_password,
                ..SignIn::default()
            })
        };
        assert_eq!(of(true, false, false).status, Status::Ready);
        assert_eq!(of(true, false, true).status, Status::Problem);
        assert_eq!(of(false, true, false).status, Status::Problem);
        let item = of(false, false, false);
        assert_eq!(item.id, "unlock");
        assert!(item.optional);
        assert_eq!(item.status, Status::Optional);
        assert!(item.fix.is_none());
        assert!(item.links.is_empty());
    }

    #[test]
    fn updates_is_ready_with_version_auto_update_and_releases_link() {
        let on = decide_updates(&UpdatesProbe {
            version: Some("4.2.0".into()),
            host_auto_update: true,
        });
        assert_eq!(on.status, Status::Ready);
        assert!(!on.optional);
        assert!(on.fix.is_none());
        assert_eq!(on.summary, "Kynthos 4.2.0. Streaming host updates are on.");
        assert_eq!(on.links[0].url, RELEASES_URL);
        assert_eq!(on.detail.get("version").map(String::as_str), Some("4.2.0"));
        assert_eq!(
            on.detail.get("host_auto_update").map(String::as_str),
            Some("on")
        );

        let off = decide_updates(&UpdatesProbe {
            version: Some("4.2.0".into()),
            host_auto_update: false,
        });
        assert_eq!(
            off.summary,
            "Kynthos 4.2.0. Streaming host updates are off."
        );
    }

    #[test]
    fn enable_script_disables_pattern_and_arms_connected_adapters() {
        let script = kynthos_setup::wake::ENABLE_SCRIPT;
        assert!(script.contains("WakeOnMagicPacket Enabled"));
        assert!(script.contains("WakeOnPattern Disabled"));
        assert!(!script.contains("WakeOnPattern Enabled"));
        assert!(script.contains("/deviceenablewake"));
    }

    #[tokio::test]
    async fn unknown_id_answers_placeholder_and_failed_fix() {
        let item = check("other").await;
        assert_eq!(item.id, "other");
        assert_eq!(item.status, Status::Optional);
        assert!(matches!(fix("other").await, FixResult::Failed(_)));
    }

    #[test]
    fn plain_helper_error_hides_os_errors_and_keeps_missing_build_note() {
        let FixResult::Failed(os_err) = plain_helper_error(
            "start the sensors helper",
            "could not save the helper key: C:\\secret\\key: os error 5",
        ) else {
            panic!("expected Failed");
        };
        assert!(!os_err.contains("os error"));
        assert!(!os_err.contains("secret"));
        assert!(os_err.contains("sensors helper"));

        let FixResult::Failed(build_note) = plain_helper_error(
            "start the sensors helper",
            "The fan helper is not part of this Kynthos build, so desktop CPU temperature cannot be read yet.",
        ) else {
            panic!("expected Failed");
        };
        assert!(build_note.contains("not part of this Kynthos build"));
    }
}
