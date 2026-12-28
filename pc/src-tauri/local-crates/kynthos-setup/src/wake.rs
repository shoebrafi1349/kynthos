//! Wake on LAN support: which physical network adapters can wake this PC from standby with a
//! Magic Packet, and the one elevated step that turns that on.
//!
//! Reading is read only (`Get-NetAdapter` and `Get-NetAdapterPowerManagement`). Waking from
//! Hibernate over Wi-Fi is not possible, so the TV's "Sleep the PC" uses standby.

use crate::commands::SetupError;
use crate::elevate::{ExitOutcome, map_exit_code, powershell_exe, run_elevated_and_wait};
use crate::install_engine::powershell_params;
use serde::{Deserialize, Serialize};
use specta::{Type, specta};
use std::net::Ipv4Addr;

/// Read-only script: one JSON object (or array) per physical adapter. Kynthos runs as a normal user, and
/// `Get-NetAdapterPowerManagement` can then fail for every adapter because of one; the adapter's own
/// standard settings give the same answer (no such setting: it cannot wake the PC).
const READ_SCRIPT: &str = "$ErrorActionPreference='SilentlyContinue'; \
$pm = @(Get-NetAdapterPowerManagement); \
$adv = @(Get-NetAdapterAdvancedProperty -AllProperties); \
function Read-Wake($n, $known, $key) { if ($known) { return [string]$known }; \
$v = $adv | Where-Object { $_.Name -eq $n -and $_.RegistryKeyword -eq $key } | Select-Object -First 1; \
if (-not $v) { if ($adv.Count) { return 'Unsupported' } else { return '' } }; \
if ([string]@($v.RegistryValue)[0] -eq '1') { 'Enabled' } else { 'Disabled' } }; \
$rows = @(Get-NetAdapter -Physical | ForEach-Object { \
$n = $_.Name; $p = $pm | Where-Object { $_.Name -eq $n } | Select-Object -First 1; \
[pscustomobject]@{ name=$n; description=$_.InterfaceDescription; up=($_.Status -eq 'Up'); \
mac=$_.MacAddress; \
magic=(Read-Wake $n $p.WakeOnMagicPacket '*WakeOnMagicPacket'); pattern=(Read-Wake $n $p.WakeOnPattern '*WakeOnPattern') } }); \
ConvertTo-Json -InputObject $rows -Compress";

/// The one elevated step: turns on Magic Packet and turns off pattern match (which causes random
/// wake ups) on physical adapters, and arms each connected physical adapter in powercfg so it can
/// wake the PC. Applying the change restarts the adapter for a moment, so a Wi-Fi link may blip.
/// It then reads the setting back and exits 3 when a connected adapter that can wake the PC still
/// says Disabled (an unplugged card does not count).
pub const ENABLE_SCRIPT: &str = "$ErrorActionPreference='Continue'; $bad=$false; Get-NetAdapter -Physical | ForEach-Object { $n = $_.Name; $desc = $_.InterfaceDescription; $up = ($_.Status -eq 'Up'); try { Set-NetAdapterPowerManagement -Name $n -WakeOnMagicPacket Enabled -ErrorAction Stop } catch { }; try { Set-NetAdapterPowerManagement -Name $n -WakeOnPattern Disabled -ErrorAction Stop } catch { }; if ($up -and $desc) { try { & \"$env:SystemRoot\\System32\\powercfg.exe\" /deviceenablewake \"$desc\" 2>$null | Out-Null } catch { } }; $p = Get-NetAdapterPowerManagement -Name $n -ErrorAction SilentlyContinue; if ($up -and $p -and [string]$p.WakeOnMagicPacket -eq 'Disabled') { $bad=$true } }; if ($bad) { exit 3 } else { exit 0 }";

/// One physical adapter as Windows reports it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct WakeAdapter {
    pub name: String,
    pub description: String,
    /// Connected right now.
    pub connected: bool,
    /// Upper-case, colon-separated; empty when Windows gave none.
    pub mac: String,
    /// "Enabled" | "Disabled" | "Unsupported" | "Unknown"
    pub wake_on_magic_packet: String,
    /// "Enabled" | "Disabled" | "Unsupported" | "Unknown"
    pub wake_on_pattern: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Type)]
#[serde(rename_all = "camelCase")]
pub struct WakeStatus {
    /// "on" (every adapter that can wake the PC has it enabled), "off" (at least one that can
    /// has it disabled) or "unsupported" (none can, or Windows did not say).
    pub state: String,
    pub adapters: Vec<WakeAdapter>,
}

#[derive(Debug, Deserialize)]
struct RawAdapter {
    #[serde(default)]
    name: String,
    #[serde(default)]
    description: String,
    #[serde(default)]
    up: bool,
    #[serde(default)]
    mac: String,
    #[serde(default)]
    magic: String,
    #[serde(default)]
    pattern: String,
}

/// `AA-BB-CC-DD-EE-FF` (or with colons, any case) to `AA:BB:CC:DD:EE:FF`; `None` when it is not
/// six hex pairs.
pub fn normalize_mac(raw: &str) -> Option<String> {
    let parts: Vec<&str> = raw.trim().split(['-', ':']).collect();
    if parts.len() != 6
        || !parts
            .iter()
            .all(|p| p.len() == 2 && p.chars().all(|c| c.is_ascii_hexdigit()))
    {
        return None;
    }
    Some(parts.join(":").to_ascii_uppercase())
}

fn state_word(raw: &str) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "enabled" => "Enabled",
        "disabled" => "Disabled",
        "unsupported" => "Unsupported",
        _ => "Unknown",
    }
    .into()
}

/// Parses the read script's output (a JSON array, or a lone object, possibly with other lines
/// around it).
pub fn parse_adapters(output: &str) -> Vec<WakeAdapter> {
    let json = output
        .lines()
        .rev()
        .map(str::trim)
        .find(|l| l.starts_with('[') || l.starts_with('{'));
    let Some(json) = json else {
        return Vec::new();
    };
    let raws: Vec<RawAdapter> = match serde_json::from_str::<Vec<RawAdapter>>(json) {
        Ok(list) => list,
        Err(_) => match serde_json::from_str::<RawAdapter>(json) {
            Ok(one) => vec![one],
            Err(_) => return Vec::new(),
        },
    };
    raws.into_iter()
        .filter(|r| !r.name.is_empty())
        .map(|r| WakeAdapter {
            name: r.name,
            description: r.description,
            connected: r.up,
            mac: normalize_mac(&r.mac).unwrap_or_default(),
            wake_on_magic_packet: state_word(&r.magic),
            wake_on_pattern: state_word(&r.pattern),
        })
        .collect()
}

/// Only connected adapters count (an unplugged Ethernet card that is switched off must not make
/// a working Wi-Fi link look off). With nothing connected, every adapter counts.
pub fn status_from(adapters: Vec<WakeAdapter>) -> WakeStatus {
    let can_wake = |a: &&WakeAdapter| {
        matches!(
            a.wake_on_magic_packet.as_str(),
            "Enabled" | "Disabled" | "Unknown"
        )
    };
    let mut capable: Vec<&WakeAdapter> = adapters
        .iter()
        .filter(|a| a.connected)
        .filter(can_wake)
        .collect();
    if capable.is_empty() {
        capable = adapters.iter().filter(can_wake).collect();
    }
    let state = if capable.is_empty() {
        "unsupported"
    } else if capable.iter().all(|a| a.wake_on_magic_packet == "Enabled") {
        "on"
    } else {
        "off"
    };
    WakeStatus {
        state: state.into(),
        adapters,
    }
}

/// The directed broadcast address of an interface (`ip | !mask`).
pub fn directed_broadcast(ip: Ipv4Addr, mask: Ipv4Addr) -> Ipv4Addr {
    Ipv4Addr::from(u32::from(ip) | !u32::from(mask))
}

/// Physical adapters as Windows reports them. Blocking; call it from `spawn_blocking`.
pub fn read_adapters() -> Result<Vec<WakeAdapter>, String> {
    let params = powershell_params(READ_SCRIPT);
    let args: Vec<&str> = params.split(' ').collect();
    let out = crate::sys::run_hidden(&powershell_exe(), &args)
        .ok_or_else(|| "PowerShell did not start".to_string())?;
    Ok(parse_adapters(&out))
}

fn error(code: &str, message: &str, details: Option<String>) -> SetupError {
    SetupError {
        code: code.into(),
        message: message.into(),
        details,
    }
}

/// Whether the network adapters can wake this PC, read only.
#[tauri::command]
#[specta]
pub async fn setup_wake_status() -> Result<WakeStatus, SetupError> {
    let adapters = tokio::task::spawn_blocking(read_adapters)
        .await
        .map_err(|e| {
            error(
                "wake_read",
                "Kynthos could not check this.",
                Some(e.to_string()),
            )
        })?
        .map_err(|e| error("wake_read", "Kynthos could not check this.", Some(e)))?;
    Ok(status_from(adapters))
}

/// Runs the elevated wake-enable script and returns its mapped exit outcome.
pub async fn run_enable_script() -> Result<ExitOutcome, SetupError> {
    let params = powershell_params(ENABLE_SCRIPT);
    let code =
        tokio::task::spawn_blocking(move || run_elevated_and_wait(&powershell_exe(), &params))
            .await
            .map_err(|e| {
                error(
                    "wake_enable",
                    "Kynthos could not change this.",
                    Some(e.to_string()),
                )
            })?
            .map_err(|e| {
                error(
                    "wake_enable",
                    "Kynthos could not change this.",
                    Some(e.to_string()),
                )
            })?;
    Ok(map_exit_code(code))
}

/// Turns on Wake on Magic Packet for the physical adapters with one Windows permission question,
/// then reads the state again.
#[tauri::command]
#[specta]
pub async fn setup_wake_enable() -> Result<WakeStatus, SetupError> {
    let outcome = run_enable_script().await?;
    match enable_failure(outcome) {
        None => setup_wake_status().await,
        Some(e) => Err(e),
    }
}

/// Said when the elevated step was refused, so nothing changed.
pub const WAKE_CANCELLED_MESSAGE: &str =
    "The permission question was answered No, so nothing changed.";

/// Said when the card still refuses after Kynthos applied the setting. The `message` of the
/// `wake_not_applied` error, so the screen can show these exact steps.
pub const WAKE_NOT_APPLIED_MESSAGE: &str = "Windows asked and Kynthos applied it, but this network card still says it cannot wake the PC. Open Device Manager, the card's Power Management tab, and tick \"Allow this device to wake the computer\" and \"Only allow a magic packet to wake the computer\". Turning this on restarts the network card for a moment, so your connection may drop briefly.";

/// Said when Windows did not allow the change. The card restarts when it is applied.
pub const WAKE_REFUSED_MESSAGE: &str =
    "Windows did not allow the change. Turning this on restarts the network card for a moment.";

/// The error for an outcome of the elevated step; `None` when it worked.
pub fn enable_failure(outcome: ExitOutcome) -> Option<SetupError> {
    match outcome {
        ExitOutcome::Success | ExitOutcome::RestartNeeded => None,
        ExitOutcome::UserCancelled => Some(error("cancelled", WAKE_CANCELLED_MESSAGE, None)),
        ExitOutcome::Failed(3) => Some(error("wake_not_applied", WAKE_NOT_APPLIED_MESSAGE, None)),
        other => Some(error(
            "wake_enable",
            WAKE_REFUSED_MESSAGE,
            Some(format!("{other:?}")),
        )),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Today's PC with placeholder names: Wi-Fi off and unsupported pattern, Ethernet on but
    /// unplugged.
    const FIXTURE: &str = r#"[{"name":"Wireless","description":"Placeholder Wi-Fi Adapter","up":true,"mac":"AA-BB-CC-00-11-22","magic":"Disabled","pattern":"Unsupported"},{"name":"Wired","description":"Placeholder Ethernet Adapter","up":false,"mac":"AA-BB-CC-33-44-55","magic":"Enabled","pattern":"Enabled"}]"#;

    #[test]
    fn parses_two_adapters() {
        let a = parse_adapters(FIXTURE);
        assert_eq!(a.len(), 2);
        assert_eq!(a[0].name, "Wireless");
        assert!(a[0].connected);
        assert_eq!(a[0].mac, "AA:BB:CC:00:11:22");
        assert_eq!(a[0].wake_on_magic_packet, "Disabled");
        assert_eq!(a[0].wake_on_pattern, "Unsupported");
        assert!(!a[1].connected);
        assert_eq!(a[1].wake_on_magic_packet, "Enabled");
    }

    #[test]
    fn a_disabled_adapter_that_can_wake_means_off() {
        assert_eq!(status_from(parse_adapters(FIXTURE)).state, "off");
    }

    #[test]
    fn an_unplugged_disabled_card_does_not_turn_a_working_wifi_off() {
        let json = r#"[{"name":"Wireless","description":"w","up":true,"mac":"AA-BB-CC-00-11-22","magic":"Enabled","pattern":"Unsupported"},{"name":"Wired","description":"e","up":false,"mac":"AA-BB-CC-33-44-55","magic":"Disabled","pattern":"Disabled"}]"#;
        assert_eq!(status_from(parse_adapters(json)).state, "on");
    }

    #[test]
    fn with_nothing_connected_every_adapter_counts() {
        let json = r#"[{"name":"Wired","description":"e","up":false,"mac":"","magic":"Disabled","pattern":""}]"#;
        assert_eq!(status_from(parse_adapters(json)).state, "off");
    }

    #[test]
    fn the_device_manager_steps_reach_the_command_result() {
        let e = enable_failure(ExitOutcome::Failed(3)).unwrap();
        assert_eq!(e.code, "wake_not_applied");
        assert!(e.message.contains("Device Manager"));
        assert!(e.message.contains("Allow this device to wake the computer"));
        assert!(e.message.contains("restarts the network card"));
    }

    #[test]
    fn other_outcomes_map_to_plain_errors_and_success_to_none() {
        assert!(enable_failure(ExitOutcome::Success).is_none());
        assert!(enable_failure(ExitOutcome::RestartNeeded).is_none());
        assert_eq!(
            enable_failure(ExitOutcome::UserCancelled).unwrap().code,
            "cancelled"
        );
        let other = enable_failure(ExitOutcome::Failed(7)).unwrap();
        assert_eq!(other.code, "wake_enable");
        assert!(other.message.contains("restarts the network card"));
    }

    #[test]
    fn all_enabled_means_on() {
        let json = FIXTURE.replace("\"Disabled\"", "\"Enabled\"");
        assert_eq!(status_from(parse_adapters(&json)).state, "on");
    }

    #[test]
    fn unsupported_adapters_are_ignored_and_none_left_means_unsupported() {
        let json = FIXTURE.replace("\"Disabled\"", "\"Unsupported\"");
        // The wired one is still enabled, so the state is on.
        assert_eq!(status_from(parse_adapters(&json)).state, "on");
        let none = json.replace("\"Enabled\"", "\"Unsupported\"");
        assert_eq!(status_from(parse_adapters(&none)).state, "unsupported");
        assert_eq!(status_from(Vec::new()).state, "unsupported");
    }

    #[test]
    fn a_lone_object_and_noise_lines_still_parse() {
        let one = r#"{"name":"Wireless","description":"d","up":true,"mac":"aa:bb:cc:00:11:22","magic":"enabled","pattern":""}"#;
        let a = parse_adapters(&format!("warning text\n{one}\n"));
        assert_eq!(a.len(), 1);
        assert_eq!(a[0].mac, "AA:BB:CC:00:11:22");
        assert_eq!(a[0].wake_on_magic_packet, "Enabled");
        assert_eq!(a[0].wake_on_pattern, "Unknown");
    }

    #[test]
    fn garbage_gives_no_adapters() {
        assert!(parse_adapters("").is_empty());
        assert!(parse_adapters("[not json").is_empty());
        assert!(parse_adapters("[]").is_empty());
    }

    #[test]
    fn macs_are_normalised_or_refused() {
        assert_eq!(
            normalize_mac("aa-bb-cc-dd-ee-0f").as_deref(),
            Some("AA:BB:CC:DD:EE:0F")
        );
        assert_eq!(normalize_mac("AABBCCDDEEFF"), None);
        assert_eq!(normalize_mac("AA-BB-CC-DD-EE"), None);
        assert_eq!(normalize_mac("GG-BB-CC-DD-EE-FF"), None);
    }

    #[test]
    fn broadcast_follows_the_mask() {
        let b = directed_broadcast(
            Ipv4Addr::new(192, 168, 1, 23),
            Ipv4Addr::new(255, 255, 255, 0),
        );
        assert_eq!(b, Ipv4Addr::new(192, 168, 1, 255));
        let b = directed_broadcast(Ipv4Addr::new(10, 1, 2, 3), Ipv4Addr::new(255, 255, 252, 0));
        assert_eq!(b, Ipv4Addr::new(10, 1, 3, 255));
    }

    #[test]
    fn enable_script_turns_pattern_off_arms_up_adapters_and_keeps_exit_codes() {
        assert!(ENABLE_SCRIPT.contains("-WakeOnMagicPacket Enabled"));
        assert!(ENABLE_SCRIPT.contains("-WakeOnPattern Disabled"));
        assert!(!ENABLE_SCRIPT.contains("-WakeOnPattern Enabled"));
        assert!(ENABLE_SCRIPT.contains("powercfg"));
        assert!(ENABLE_SCRIPT.contains("/deviceenablewake"));
        assert!(ENABLE_SCRIPT.contains("InterfaceDescription"));
        assert!(ENABLE_SCRIPT.contains("if ($up -and $desc)"));
        assert!(ENABLE_SCRIPT.contains("exit 3"));
        assert!(ENABLE_SCRIPT.contains("exit 0"));
    }
}
