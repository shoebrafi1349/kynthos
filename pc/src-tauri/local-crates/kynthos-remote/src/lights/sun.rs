//! Offline NOAA sunrise/sunset calculator and IANA timezone offsets for the city list.
//!
//! No external tz database is in `Cargo.lock`, so `tz_offset_minutes` uses a bundled table of
//! standard UTC offsets for every zone in `cities.rs`, plus US/Canada, EU/UK, and Australian DST
//! transition rules where applicable. Other zones use their fixed standard offset.

use chrono::{Datelike, NaiveDate};

/// Sunrise and sunset in minutes after local midnight `[0, 1440)`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SunTimes {
    pub sunrise_min: u32,
    pub sunset_min: u32,
}

/// Formats minutes after midnight as `"HH:MM"`.
pub fn format_hhmm(minutes: u32) -> String {
    let m = minutes % 1440;
    format!("{:02}:{:02}", m / 60, m % 60)
}

/// NOAA General Solar Position sunrise and sunset for `(lat, lon)` on `date` at `tz_minutes`.
/// Returns `None` during polar day or polar night (where the sun does not cross -0.833 deg).
pub fn sun_times(lat: f64, lon: f64, date: NaiveDate, tz_minutes: i32) -> Option<SunTimes> {
    let epoch = NaiveDate::from_ymd_opt(1970, 1, 1)?;
    let days_since_epoch = date.signed_duration_since(epoch).num_days() as f64;
    // Julian Day at local solar noon.
    let jd = 2440587.5 + days_since_epoch + 0.5 - (f64::from(tz_minutes) / 1440.0);
    let jc = (jd - 2451545.0) / 36525.0;

    let l0 = (280.46646 + jc * (36000.76983 + jc * 0.0003032)).rem_euclid(360.0);
    let m_deg = 357.52911 + jc * (35999.05029 - 0.0001537 * jc);
    let m_rad = m_deg.to_radians();
    let e = 0.016708634 - jc * (0.000042037 + 0.0000001267 * jc);

    let eq_center = m_rad.sin() * (1.914602 - jc * (0.004817 + 0.000014 * jc))
        + (2.0 * m_rad).sin() * (0.019993 - 0.000101 * jc)
        + (3.0 * m_rad).sin() * 0.000289;
    let true_long = l0 + eq_center;
    let omega = 125.04 - 1934.136 * jc;
    let app_long = true_long - 0.00569 - 0.00478 * omega.to_radians().sin();

    let mean_obliq =
        23.0 + (26.0 + (21.448 - jc * (46.8150 + jc * (0.00059 - jc * 0.001813))) / 60.0) / 60.0;
    let obliq_corr = mean_obliq + 0.00256 * omega.to_radians().cos();

    let decl_rad = (obliq_corr.to_radians().sin() * app_long.to_radians().sin()).asin();
    let var_y = (obliq_corr.to_radians() / 2.0).tan().powi(2);

    let l0_rad = l0.to_radians();
    let eq_time_min = 4.0
        * (var_y * (2.0 * l0_rad).sin() - 2.0 * e * m_rad.sin()
            + 4.0 * e * var_y * m_rad.sin() * (2.0 * l0_rad).cos()
            - 0.5 * var_y * var_y * (4.0 * l0_rad).sin()
            - 1.25 * e * e * (2.0 * m_rad).sin())
        .to_degrees();

    let lat_rad = lat.to_radians();
    let zenith_rad = 90.833_f64.to_radians();
    let denom = lat_rad.cos() * decl_rad.cos();
    if denom.abs() < 1e-12 {
        return None;
    }
    let cos_ha = (zenith_rad.cos() / denom) - lat_rad.tan() * decl_rad.tan();
    if !(-1.0..=1.0).contains(&cos_ha) {
        return None;
    }
    let ha_deg = cos_ha.acos().to_degrees();

    let solar_noon = 720.0 - 4.0 * lon - eq_time_min + f64::from(tz_minutes);
    let sunrise = (solar_noon - 4.0 * ha_deg).round() as i32;
    let sunset = (solar_noon + 4.0 * ha_deg).round() as i32;
    Some(SunTimes {
        sunrise_min: sunrise.rem_euclid(1440) as u32,
        sunset_min: sunset.rem_euclid(1440) as u32,
    })
}

/// Computes `sun_times` for a city on `date`.
pub fn sun_times_for_city(city: &super::model::City, date: NaiveDate) -> Option<SunTimes> {
    let tz = tz_offset_minutes(&city.tz, date)?;
    sun_times(city.lat, city.lon, date, tz)
}

#[derive(Debug, Clone, Copy)]
enum DstRule {
    None,
    /// US/Canada: 2nd Sunday of March to 1st Sunday of November.
    Us,
    /// EU/UK: last Sunday of March to last Sunday of October.
    Eu,
    /// Southern Australia: 1st Sunday of October to 1st Sunday of April.
    Au,
    /// New Zealand: last Sunday of September to 1st Sunday of April.
    Nz,
}

fn nth_sunday(year: i32, month: u32, nth: u32) -> Option<NaiveDate> {
    let first = NaiveDate::from_ymd_opt(year, month, 1)?;
    let offset = (7 - first.weekday().num_days_from_sunday()) % 7;
    first.checked_add_days(chrono::Days::new(u64::from(offset + 7 * (nth - 1))))
}

fn last_sunday(year: i32, month: u32) -> Option<NaiveDate> {
    let next_month = if month == 12 {
        NaiveDate::from_ymd_opt(year + 1, 1, 1)?
    } else {
        NaiveDate::from_ymd_opt(year, month + 1, 1)?
    };
    let last_day = next_month.pred_opt()?;
    let back = last_day.weekday().num_days_from_sunday();
    last_day.checked_sub_days(chrono::Days::new(u64::from(back)))
}

fn is_dst(rule: DstRule, date: NaiveDate) -> bool {
    let y = date.year();
    match rule {
        DstRule::None => false,
        DstRule::Us => match (nth_sunday(y, 3, 2), nth_sunday(y, 11, 1)) {
            (Some(start), Some(end)) => date >= start && date < end,
            _ => false,
        },
        DstRule::Eu => match (last_sunday(y, 3), last_sunday(y, 10)) {
            (Some(start), Some(end)) => date >= start && date < end,
            _ => false,
        },
        DstRule::Au => match (nth_sunday(y, 4, 1), nth_sunday(y, 10, 1)) {
            (Some(end_april), Some(start_oct)) => date < end_april || date >= start_oct,
            _ => false,
        },
        DstRule::Nz => match (nth_sunday(y, 4, 1), last_sunday(y, 9)) {
            (Some(end_april), Some(start_sep)) => date < end_april || date >= start_sep,
            _ => false,
        },
    }
}

/// UTC offset in minutes for an IANA timezone name used in `cities.rs`.
pub fn tz_offset_minutes(tz: &str, date: NaiveDate) -> Option<i32> {
    let (std_min, rule) = match tz {
        // India & South Asia (no DST)
        "Asia/Kolkata" => (330, DstRule::None),
        "Asia/Colombo" => (330, DstRule::None),
        "Asia/Kathmandu" => (345, DstRule::None),
        "Asia/Dhaka" => (360, DstRule::None),
        "Asia/Karachi" => (300, DstRule::None),
        "Asia/Thimphu" => (360, DstRule::None),
        "Asia/Kabul" => (270, DstRule::None),
        "Indian/Maldives" => (300, DstRule::None),

        // East & Southeast Asia (no DST)
        "Asia/Tokyo" | "Asia/Seoul" => (540, DstRule::None),
        "Asia/Shanghai" | "Asia/Hong_Kong" | "Asia/Taipei" | "Asia/Singapore"
        | "Asia/Kuala_Lumpur" | "Asia/Manila" | "Asia/Makassar" => (480, DstRule::None),
        "Asia/Bangkok" | "Asia/Ho_Chi_Minh" | "Asia/Jakarta" | "Asia/Phnom_Penh" => {
            (420, DstRule::None)
        }
        "Asia/Yangon" => (390, DstRule::None),
        "Asia/Almaty" | "Asia/Tashkent" => (300, DstRule::None),
        "Asia/Ulaanbaatar" => (480, DstRule::None),
        "Asia/Jayapura" => (540, DstRule::None),

        // Middle East & Caucasus
        "Asia/Dubai" | "Asia/Muscat" | "Asia/Baku" | "Asia/Tbilisi" | "Asia/Yerevan" => {
            (240, DstRule::None)
        }
        "Asia/Riyadh" | "Asia/Qatar" | "Asia/Kuwait" | "Asia/Baghdad" | "Asia/Bahrain" => {
            (180, DstRule::None)
        }
        "Asia/Tehran" => (210, DstRule::None),
        "Asia/Jerusalem" => (120, DstRule::Eu),
        "Asia/Amman" | "Asia/Beirut" => (180, DstRule::None),

        // Europe
        "Europe/London" | "Europe/Dublin" | "Europe/Lisbon" | "Atlantic/Reykjavik" => {
            let r = if tz == "Atlantic/Reykjavik" {
                DstRule::None
            } else {
                DstRule::Eu
            };
            (0, r)
        }
        "Europe/Paris" | "Europe/Berlin" | "Europe/Madrid" | "Europe/Rome" | "Europe/Amsterdam"
        | "Europe/Brussels" | "Europe/Vienna" | "Europe/Zurich" | "Europe/Prague"
        | "Europe/Warsaw" | "Europe/Budapest" | "Europe/Stockholm" | "Europe/Oslo"
        | "Europe/Copenhagen" | "Europe/Belgrade" | "Europe/Zagreb" | "Europe/Bratislava" => {
            (60, DstRule::Eu)
        }
        "Europe/Athens" | "Europe/Bucharest" | "Europe/Sofia" | "Europe/Helsinki"
        | "Europe/Riga" | "Europe/Tallinn" | "Europe/Vilnius" | "Europe/Kyiv"
        | "Europe/Chisinau" => (120, DstRule::Eu),
        "Europe/Istanbul" | "Europe/Moscow" | "Europe/Minsk" => (180, DstRule::None),

        // Africa
        "Africa/Casablanca" => (60, DstRule::None),
        "Africa/Algiers" | "Africa/Tunis" | "Africa/Lagos" => (60, DstRule::None),
        "Africa/Accra" | "Africa/Dakar" => (0, DstRule::None),
        "Africa/Cairo" | "Africa/Johannesburg" | "Africa/Harare" | "Africa/Maputo" => {
            (120, DstRule::None)
        }
        "Africa/Nairobi" | "Africa/Addis_Ababa" | "Africa/Dar_es_Salaam" | "Africa/Kampala" => {
            (180, DstRule::None)
        }

        // Americas
        "America/St_Johns" => (-210, DstRule::Us),
        "America/Halifax" => (-240, DstRule::Us),
        "America/New_York" | "America/Toronto" | "America/Detroit" => (-300, DstRule::Us),
        "America/Chicago" | "America/Winnipeg" => (-360, DstRule::Us),
        "America/Denver" | "America/Edmonton" => (-420, DstRule::Us),
        "America/Phoenix" => (-420, DstRule::None),
        "America/Los_Angeles" | "America/Vancouver" => (-480, DstRule::Us),
        "America/Anchorage" => (-540, DstRule::Us),
        "Pacific/Honolulu" => (-600, DstRule::None),
        "America/Mexico_City" | "America/Monterrey" | "America/Guatemala" | "America/San_Jose" => {
            (-360, DstRule::None)
        }
        "America/Bogota" | "America/Lima" | "America/Guayaquil" | "America/Panama" => {
            (-300, DstRule::None)
        }
        "America/Havana" => (-300, DstRule::Us),
        "America/Caracas" | "America/La_Paz" | "America/Santo_Domingo" => (-240, DstRule::None),
        "America/Santiago" => (-240, DstRule::None),
        "America/Sao_Paulo"
        | "America/Argentina/Buenos_Aires"
        | "America/Montevideo"
        | "America/Asuncion" => (-180, DstRule::None),

        // Oceania
        "Australia/Perth" => (480, DstRule::None),
        "Australia/Brisbane" => (600, DstRule::None),
        "Australia/Adelaide" => (570, DstRule::Au),
        "Australia/Sydney" | "Australia/Melbourne" => (600, DstRule::Au),
        "Pacific/Auckland" => (720, DstRule::Nz),
        "Pacific/Fiji" => (720, DstRule::None),

        _ => return None,
    };
    Some(if is_dst(rule, date) {
        std_min + 60
    } else {
        std_min
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sun_times_match_published_noaa_values() {
        // Published values for a city in India (23.0225 N, 72.5714 E, Asia/Kolkata +05:30):
        // - 2026-06-21 (summer solstice): sunrise 05:55 IST (355 min), sunset 19:28 IST (1168 min)
        // - 2026-12-21 (winter solstice): sunrise 07:16 IST (436 min), sunset 18:00 IST (1080 min)
        let tz = tz_offset_minutes(
            "Asia/Kolkata",
            NaiveDate::from_ymd_opt(2026, 6, 21).unwrap(),
        )
        .unwrap();
        assert_eq!(tz, 330);

        let june = sun_times(
            23.0225,
            72.5714,
            NaiveDate::from_ymd_opt(2026, 6, 21).unwrap(),
            tz,
        )
        .unwrap();
        assert!(
            june.sunrise_min.abs_diff(355) <= 2,
            "June sunrise got {} ({})",
            june.sunrise_min,
            format_hhmm(june.sunrise_min)
        );
        assert!(
            june.sunset_min.abs_diff(1168) <= 2,
            "June sunset got {} ({})",
            june.sunset_min,
            format_hhmm(june.sunset_min)
        );

        let dec = sun_times(
            23.0225,
            72.5714,
            NaiveDate::from_ymd_opt(2026, 12, 21).unwrap(),
            tz,
        )
        .unwrap();
        assert!(
            dec.sunrise_min.abs_diff(436) <= 2,
            "Dec sunrise got {} ({})",
            dec.sunrise_min,
            format_hhmm(dec.sunrise_min)
        );
        assert!(
            dec.sunset_min.abs_diff(1080) <= 2,
            "Dec sunset got {} ({})",
            dec.sunset_min,
            format_hhmm(dec.sunset_min)
        );
    }

    #[test]
    fn polar_day_and_polar_night_return_none() {
        let june = NaiveDate::from_ymd_opt(2026, 6, 21).unwrap();
        let dec = NaiveDate::from_ymd_opt(2026, 12, 21).unwrap();
        // Tromso, Norway (69.65 N)
        assert!(sun_times(69.6492, 18.9553, june, 120).is_none());
        assert!(sun_times(69.6492, 18.9553, dec, 60).is_none());
    }

    #[test]
    fn dst_offsets_shift_in_summer() {
        let jan = NaiveDate::from_ymd_opt(2026, 1, 15).unwrap();
        let jul = NaiveDate::from_ymd_opt(2026, 7, 15).unwrap();
        assert_eq!(tz_offset_minutes("America/New_York", jan), Some(-300));
        assert_eq!(tz_offset_minutes("America/New_York", jul), Some(-240));
        assert_eq!(tz_offset_minutes("Europe/London", jan), Some(0));
        assert_eq!(tz_offset_minutes("Europe/London", jul), Some(60));
        assert_eq!(tz_offset_minutes("Australia/Sydney", jan), Some(660));
        assert_eq!(tz_offset_minutes("Australia/Sydney", jul), Some(600));
    }
}
