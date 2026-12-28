//! Can this PC be woken over the network at all? Combines what `wake.rs` reads from the network
//! cards (Wake on magic packet) with the PC's sleep type from `powercfg /a` (no admin needed):
//! classic standby (S3) can be woken by a magic packet, Modern Standby (S0 low power idle) usually
//! cannot. The answer goes into `/pc/info` so the phone can say it in plain words.

use crate::wake::{WakeAdapter, status_from};
use serde::{Deserialize, Serialize};

/// The sleep states `powercfg /a` lists as available.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct SleepStates {
    /// Standby (S3): the classic sleep a magic packet can wake.
    pub s3: bool,
    /// Standby (S0 low power idle): Modern Standby.
    pub s0_modern: bool,
    /// Modern Standby that keeps the network connected (some cards can wake from it).
    pub s0_network_connected: bool,
    pub hibernate: bool,
    pub fast_startup: bool,
    /// False when `powercfg` printed nothing usable.
    pub known: bool,
}

/// Reads the first block of `powercfg /a` (the "available" list; later blocks are the states that
/// are not available, in any display language). The state names are matched on their `(S3)` and
/// `(S0` tags, which are not translated; `Hibernate`, `Fast Startup` and `Network Connected` only
/// match on an English Windows.
pub fn parse_powercfg(output: &str) -> SleepStates {
    let block: Vec<&str> = output
        .lines()
        .map(str::trim_end)
        .skip_while(|l| l.trim().is_empty())
        .take_while(|l| !l.trim().is_empty())
        .skip(1)
        .collect();
    let mut s = SleepStates::default();
    for line in block {
        let line = line.trim();
        if line.contains("(S3)") {
            s.s3 = true;
        } else if line.contains("(S0") {
            s.s0_modern = true;
            s.s0_network_connected = line.contains("Network Connected");
        } else if line.eq_ignore_ascii_case("hibernate") {
            s.hibernate = true;
        } else if line.eq_ignore_ascii_case("fast startup") {
            s.fast_startup = true;
        }
    }
    s.known = s.s3 || s.s0_modern || s.hibernate || s.fast_startup;
    s
}

/// The verdict in `/pc/info`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WakeVerdict {
    /// `Some(true)` can be woken, `Some(false)` cannot as set up now, `None` not known.
    pub can_wake: Option<bool>,
    /// Short code: `ok`, `no_adapter`, `adapter_unsupported`, `wol_disabled`, `modern_standby`,
    /// `modern_standby_connected`, `wifi_only`, `sleep_unknown`.
    pub reason: &'static str,
    /// Extra facts: `hibernate_available`, `fast_startup_available`.
    pub notes: Vec<&'static str>,
}

fn is_wifi(a: &WakeAdapter) -> bool {
    let d = format!("{} {}", a.name, a.description).to_ascii_lowercase();
    d.contains("wi-fi") || d.contains("wifi") || d.contains("wireless") || d.contains("802.11")
}

/// Decides from the network cards and the sleep states. Pure.
pub fn verdict(adapters: &[WakeAdapter], sleep: SleepStates) -> WakeVerdict {
    let mut notes = Vec::new();
    if sleep.hibernate {
        notes.push("hibernate_available");
    }
    if sleep.fast_startup {
        notes.push("fast_startup_available");
    }
    let done = |can_wake, reason| WakeVerdict {
        can_wake,
        reason,
        notes: notes.clone(),
    };
    if adapters.is_empty() {
        return done(None, "no_adapter");
    }
    let state = status_from(adapters.to_vec()).state;
    match state.as_str() {
        "unsupported" => return done(Some(false), "adapter_unsupported"),
        "off" => return done(Some(false), "wol_disabled"),
        _ => {}
    }
    if sleep.s0_modern && !sleep.s3 {
        return if sleep.s0_network_connected {
            done(None, "modern_standby_connected")
        } else {
            done(Some(false), "modern_standby")
        };
    }
    if !sleep.s3 {
        return done(None, "sleep_unknown");
    }
    let connected: Vec<&WakeAdapter> = adapters.iter().filter(|a| a.connected).collect();
    if !connected.is_empty() && connected.iter().all(|a| is_wifi(a)) {
        return done(None, "wifi_only");
    }
    done(Some(true), "ok")
}

/// Runs `powercfg /a`. Blocking; call it from `spawn_blocking`.
pub fn read_sleep_states() -> SleepStates {
    crate::sys::run_hidden("powercfg", &["/a"])
        .map(|out| parse_powercfg(&out))
        .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    const MODERN: &str = "The following sleep states are available on this system:\n    Standby (S0 Low Power Idle) Network Disconnected\n    Hibernate\n\nThe following sleep states are not available on this system:\n    Standby (S3)\n\tThe system firmware does not support this standby state.\n\n    Fast Startup\n\tThis action is disabled in the current system policy.\n";
    const CLASSIC: &str = "The following sleep states are available on this system:\n    Standby (S3)\n    Hibernate\n    Hybrid Sleep\n    Fast Startup\n\nThe following sleep states are not available on this system:\n    Standby (S1)\n\tThe system firmware does not support this standby state.\n";

    fn card(name: &str, magic: &str, up: bool) -> WakeAdapter {
        WakeAdapter {
            name: name.into(),
            description: format!("{name} adapter"),
            connected: up,
            mac: "AA:BB:CC:DD:EE:FF".into(),
            wake_on_magic_packet: magic.into(),
            wake_on_pattern: "Unknown".into(),
        }
    }

    #[test]
    fn modern_standby_is_read_from_the_available_block_only() {
        let s = parse_powercfg(MODERN);
        assert!(s.s0_modern && !s.s3 && !s.s0_network_connected);
        assert!(s.hibernate);
        assert!(
            !s.fast_startup,
            "fast startup is in the not-available block"
        );
        assert!(s.known);
    }

    #[test]
    fn classic_standby_and_fast_startup_are_read() {
        let s = parse_powercfg(CLASSIC);
        assert!(s.s3 && !s.s0_modern && s.hibernate && s.fast_startup);
    }

    #[test]
    fn network_connected_modern_standby_is_noticed() {
        let text = "The following sleep states are available on this system:\r\n    Standby (S0 Low Power Idle) Network Connected\r\n\r\nx\r\n";
        assert!(parse_powercfg(text).s0_network_connected);
    }

    #[test]
    fn empty_or_odd_output_is_unknown() {
        assert!(!parse_powercfg("").known);
        assert!(!parse_powercfg("powercfg is not recognized").known);
    }

    #[test]
    fn s3_with_a_wired_card_that_wakes_is_a_yes() {
        let v = verdict(
            &[card("Ethernet", "Enabled", true)],
            parse_powercfg(CLASSIC),
        );
        assert_eq!(v.can_wake, Some(true));
        assert_eq!(v.reason, "ok");
        assert_eq!(
            v.notes,
            vec!["hibernate_available", "fast_startup_available"]
        );
    }

    #[test]
    fn modern_standby_is_a_no_and_a_connected_one_is_unknown() {
        let cards = [card("Ethernet", "Enabled", true)];
        let v = verdict(&cards, parse_powercfg(MODERN));
        assert_eq!((v.can_wake, v.reason), (Some(false), "modern_standby"));
        let mut s = parse_powercfg(MODERN);
        s.s0_network_connected = true;
        let v = verdict(&cards, s);
        assert_eq!((v.can_wake, v.reason), (None, "modern_standby_connected"));
    }

    #[test]
    fn a_card_with_wake_off_or_unsupported_is_a_no() {
        let v = verdict(
            &[card("Ethernet", "Disabled", true)],
            parse_powercfg(CLASSIC),
        );
        assert_eq!((v.can_wake, v.reason), (Some(false), "wol_disabled"));
        let v = verdict(
            &[card("Ethernet", "Unsupported", true)],
            parse_powercfg(CLASSIC),
        );
        assert_eq!((v.can_wake, v.reason), (Some(false), "adapter_unsupported"));
    }

    #[test]
    fn no_cards_and_unreadable_sleep_are_unknown() {
        let v = verdict(&[], parse_powercfg(CLASSIC));
        assert_eq!((v.can_wake, v.reason), (None, "no_adapter"));
        let v = verdict(&[card("Ethernet", "Enabled", true)], SleepStates::default());
        assert_eq!((v.can_wake, v.reason), (None, "sleep_unknown"));
    }

    #[test]
    fn wi_fi_only_is_not_promised() {
        let mut wifi = card("Wi-Fi", "Enabled", true);
        wifi.description = "Intel Wireless-AC".into();
        let v = verdict(&[wifi], parse_powercfg(CLASSIC));
        assert_eq!((v.can_wake, v.reason), (None, "wifi_only"));
    }
}
