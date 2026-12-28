//! `GET /pc/power`: the PC's battery and mains state, for the phone's power warnings
//! (on battery, low battery, charging). A desktop with no battery reads as "on mains".

use axum::{Json, Router, routing::get};
use serde::Serialize;

use crate::Shared;

/// `GetSystemPowerStatus` says "unknown" with these.
const UNKNOWN_BYTE: u8 = 255;
const UNKNOWN_SECONDS: u32 = u32::MAX;
/// `BatteryFlag` bits: 8 = charging, 128 = no system battery.
const FLAG_CHARGING: u8 = 8;
const FLAG_NO_BATTERY: u8 = 128;
const AC_OFFLINE: u8 = 0;

/// The raw numbers from `SYSTEM_POWER_STATUS`.
#[derive(Debug, Clone, Copy)]
pub(crate) struct RawPower {
    pub ac_line_status: u8,
    pub battery_flag: u8,
    pub battery_percent: u8,
    pub battery_life_seconds: u32,
}

#[derive(Debug, Serialize, PartialEq)]
pub(crate) struct PowerState {
    has_battery: bool,
    charging: bool,
    on_battery: bool,
    battery_percent: Option<u8>,
    minutes_left: Option<u32>,
}

/// The state a machine with no battery (or no answer from Windows) reports.
fn mains_only() -> PowerState {
    PowerState {
        has_battery: false,
        charging: true,
        on_battery: false,
        battery_percent: None,
        minutes_left: None,
    }
}

pub(crate) fn map_power(raw: RawPower) -> PowerState {
    let has_battery = raw.battery_flag != UNKNOWN_BYTE && raw.battery_flag & FLAG_NO_BATTERY == 0;
    if !has_battery {
        return mains_only();
    }
    PowerState {
        has_battery,
        charging: raw.battery_flag & FLAG_CHARGING != 0,
        on_battery: raw.ac_line_status == AC_OFFLINE,
        battery_percent: (raw.battery_percent <= 100).then_some(raw.battery_percent),
        minutes_left: (raw.battery_life_seconds != UNKNOWN_SECONDS)
            .then_some(raw.battery_life_seconds / 60),
    }
}

#[cfg(windows)]
fn read_raw() -> Option<RawPower> {
    use windows::Win32::System::Power::{GetSystemPowerStatus, SYSTEM_POWER_STATUS};
    let mut st = SYSTEM_POWER_STATUS::default();
    // SAFETY: `st` is a valid SYSTEM_POWER_STATUS to fill.
    unsafe { GetSystemPowerStatus(&mut st) }.ok()?;
    Some(RawPower {
        ac_line_status: st.ACLineStatus,
        battery_flag: st.BatteryFlag,
        battery_percent: st.BatteryLifePercent,
        battery_life_seconds: st.BatteryLifeTime,
    })
}

#[cfg(not(windows))]
fn read_raw() -> Option<RawPower> {
    None
}

/// Whether this PC has a battery (a laptop). Unknown counts as no battery.
pub(crate) fn has_battery() -> bool {
    read_raw().is_some_and(|raw| map_power(raw).has_battery)
}

async fn power_state() -> Json<PowerState> {
    Json(read_raw().map_or_else(mains_only, map_power))
}

pub fn routes() -> Router<Shared> {
    Router::new().route("/pc/power", get(power_state))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn raw(ac: u8, flag: u8, pct: u8, secs: u32) -> RawPower {
        RawPower {
            ac_line_status: ac,
            battery_flag: flag,
            battery_percent: pct,
            battery_life_seconds: secs,
        }
    }

    fn state(has: bool, chg: bool, on: bool, pct: Option<u8>, min: Option<u32>) -> PowerState {
        PowerState {
            has_battery: has,
            charging: chg,
            on_battery: on,
            battery_percent: pct,
            minutes_left: min,
        }
    }

    #[test]
    fn raw_values_map_to_the_phone_shape() {
        let table = [
            // desktop, no battery
            (
                raw(1, 128, 255, UNKNOWN_SECONDS),
                state(false, true, false, None, None),
            ),
            // flag unknown
            (
                raw(255, 255, 255, UNKNOWN_SECONDS),
                state(false, true, false, None, None),
            ),
            // on battery, 55 percent, 90 minutes
            (
                raw(0, 1, 55, 5400),
                state(true, false, true, Some(55), Some(90)),
            ),
            // plugged in and charging, time unknown
            (
                raw(1, 9, 40, UNKNOWN_SECONDS),
                state(true, true, false, Some(40), None),
            ),
            // plugged in, full, not charging
            (
                raw(1, 1, 100, UNKNOWN_SECONDS),
                state(true, false, false, Some(100), None),
            ),
            // percent unknown
            (
                raw(0, 2, 255, 600),
                state(true, false, true, None, Some(10)),
            ),
        ];
        for (input, want) in table {
            assert_eq!(map_power(input), want, "{input:?}");
        }
    }

    #[test]
    fn get_joins_the_existing_post_route_without_clashing() {
        // Router::merge panics when two routers claim the same method on a path.
        let _ = Router::<Shared>::new()
            .merge(crate::pc::routes())
            .merge(routes());
    }

    #[test]
    fn json_uses_snake_case_keys_and_nulls() {
        let v = serde_json::to_value(map_power(raw(1, 128, 255, UNKNOWN_SECONDS))).unwrap();
        assert_eq!(
            v,
            serde_json::json!({
                "has_battery": false, "charging": true, "on_battery": false,
                "battery_percent": null, "minutes_left": null
            })
        );
    }
}
