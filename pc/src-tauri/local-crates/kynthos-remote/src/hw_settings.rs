//! What the PC controls (lights, power) remember between runs: `remote/hardware.json`.
//! Fan control was removed 2026-12-16.
//!
//! A file that cannot be read is moved aside (never silently replaced) and the defaults are used.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

/// The default colour as HSV (a light sky blue); `color` is kept as the same colour in hex.
pub const DEFAULT_HUE: u16 = 199;
pub const DEFAULT_SATURATION: u8 = 50;
pub const DEFAULT_VALUE: u8 = 99;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct LightSettings {
    pub on: bool,
    /// The colour as `#rrggbb`: always the same colour as `hue`, `saturation` and `value`.
    pub color: String,
    /// An effect id of `hw_effects::EFFECTS` (`rainbow` from older files means `colour_cycle`).
    pub effect: String,
    /// 0 to 359.
    pub hue: u16,
    /// 0 to 100.
    pub saturation: u8,
    /// 0 to 100: how bright the colour itself is.
    pub value: u8,
    /// 0 to 100: overall brightness, on top of the colour.
    pub brightness: u8,
    /// 0 (slowest) to 100 (fastest), mapped to each light's own speed range.
    pub speed: u8,
    /// 1 to 4: the motherboard's wave pattern.
    pub wave_style: u8,
    pub gpu_enabled: bool,
    /// The motherboard and its fan and cooler headers.
    pub board_enabled: bool,
    pub match_game: bool,
    pub off_at_night: bool,
    /// `HH:MM`, local time.
    pub night_from: String,
    pub night_to: String,
    /// Lights go dark while the PC sleeps.
    pub off_while_asleep: bool,
}

impl Default for LightSettings {
    fn default() -> Self {
        let rgb = crate::hw_effects::hsv_to_rgb(
            f32::from(DEFAULT_HUE),
            f32::from(DEFAULT_SATURATION) / 100.0,
            f32::from(DEFAULT_VALUE) / 100.0,
        );
        Self {
            on: true,
            color: to_hex(rgb),
            effect: "still".into(),
            hue: DEFAULT_HUE,
            saturation: DEFAULT_SATURATION,
            value: DEFAULT_VALUE,
            brightness: 70,
            speed: 50,
            wave_style: 1,
            gpu_enabled: true,
            board_enabled: true,
            match_game: false,
            off_at_night: false,
            night_from: "22:00".into(),
            night_to: "07:00".into(),
            off_while_asleep: true,
        }
    }
}

impl LightSettings {
    /// Brings an older or hand-edited file in line: `rainbow` becomes `colour_cycle`, and when
    /// the hex colour and the HSV numbers disagree the hex colour wins (it was written last by
    /// the earlier versions that only knew hex).
    pub fn migrated(mut self) -> Self {
        if self.effect == "rainbow" {
            self.effect = "colour_cycle".into();
        }
        if let Some(rgb) = parse_hex(&self.color) {
            let own = crate::hw_effects::hsv_to_rgb(
                f32::from(self.hue),
                f32::from(self.saturation) / 100.0,
                f32::from(self.value) / 100.0,
            );
            if own != rgb {
                let (h, s, v) = crate::hw_effects::rgb_to_hsv(rgb);
                self.hue = h;
                self.saturation = s;
                self.value = v;
            }
        }
        self
    }
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct PowerSettings {
    pub stay_awake_streaming: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct HwSettings {
    pub lights: LightSettings,
    pub power: PowerSettings,
    /// Games whose lights switch is OFF (legacy field; migrated into `game_prefs`).
    pub lights_off_games: Vec<String>,
    pub profiles: Vec<crate::lights::model::Profile>,
    pub default_profile_id: String,
    pub manual: Option<crate::lights::model::Look>,
    pub manual_set_at: Option<i64>,
    pub schedules: Vec<crate::lights::model::Schedule>,
    pub schedules_paused: bool,
    pub daylight_city_id: Option<String>,
    pub games_auto: bool,
    pub game_prefs: BTreeMap<String, crate::lights::model::GameLightPref>,
    pub signals: Vec<crate::lights::model::Signal>,
    pub screen_match: bool,
    pub part_names: BTreeMap<String, String>,
    pub part_hidden: BTreeMap<String, bool>,
}

impl Default for HwSettings {
    fn default() -> Self {
        Self {
            lights: LightSettings::default(),
            power: PowerSettings::default(),
            lights_off_games: Vec::new(),
            profiles: crate::lights::store::seeded_profiles(),
            default_profile_id: crate::lights::model::DEFAULT_PROFILE_ID.to_string(),
            manual: None,
            manual_set_at: None,
            schedules: Vec::new(),
            schedules_paused: false,
            daylight_city_id: None,
            games_auto: true,
            game_prefs: BTreeMap::new(),
            signals: crate::lights::store::default_signals(),
            screen_match: false,
            part_names: BTreeMap::new(),
            part_hidden: BTreeMap::new(),
        }
    }
}

impl HwSettings {
    pub fn game_lights_enabled(&self, game_key: &str) -> bool {
        if let Some(pref) = self.game_prefs.get(game_key) {
            pref.mode != crate::lights::model::GameLightMode::Off
        } else {
            !self.lights_off_games.iter().any(|k| k == game_key)
        }
    }

    pub fn with_game_lights(mut self, game_key: &str, enabled: bool) -> Self {
        self.lights_off_games.retain(|k| k != game_key);
        let next = crate::lights::store::migrate_game_enabled(
            enabled,
            self.game_prefs.get(game_key).cloned(),
        );
        self.game_prefs.insert(game_key.to_string(), next);
        self
    }
}

pub fn default_path() -> PathBuf {
    crate::lan_config::data_dir()
        .join("remote")
        .join("hardware.json")
}

/// Loads the settings; a missing file gives the defaults, a broken one is kept aside.
pub fn load(path: &Path) -> HwSettings {
    let Ok(text) = std::fs::read_to_string(path) else {
        return HwSettings::default();
    };
    match serde_json::from_str::<HwSettings>(&text) {
        Ok(mut s) => {
            s.lights = s.lights.migrated();
            crate::lights::store::migrate(&mut s);
            s
        }
        Err(e) => {
            tracing::error!("hardware.json could not be read ({e}); keeping it aside");
            let aside = path.with_extension("json.broken");
            let _ = std::fs::rename(path, aside);
            HwSettings::default()
        }
    }
}

/// Writes through a `.new` sibling so a crash never leaves half a file.
pub fn save(path: &Path, settings: &HwSettings) -> Result<(), String> {
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir).map_err(|e| format!("could not save the PC settings: {e}"))?;
    }
    let text = serde_json::to_string_pretty(settings).map_err(|e| e.to_string())?;
    let tmp = path.with_extension("json.new");
    std::fs::write(&tmp, text).map_err(|e| format!("could not save the PC settings: {e}"))?;
    std::fs::rename(&tmp, path).map_err(|e| format!("could not save the PC settings: {e}"))
}

/// Parses `#rrggbb` (also without the `#`).
pub fn parse_hex(text: &str) -> Option<[u8; 3]> {
    let t = text.trim().trim_start_matches('#');
    if t.len() != 6 || !t.is_ascii() {
        return None;
    }
    let n = u32::from_str_radix(t, 16).ok()?;
    Some([(n >> 16) as u8, (n >> 8) as u8, n as u8])
}

pub fn to_hex(rgb: [u8; 3]) -> String {
    format!("#{:02x}{:02x}{:02x}", rgb[0], rgb[1], rgb[2])
}

/// Colours cached per game cover: `remote/light-colors.json`, key `game_key`, value the colour
/// and the cover file's size and modified time, so a changed cover is measured again.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct ColorCache(pub BTreeMap<String, CachedColor>);

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CachedColor {
    pub stamp: String,
    pub color: Option<String>,
}

pub fn color_cache_path() -> PathBuf {
    crate::lan_config::data_dir()
        .join("remote")
        .join("light-colors.json")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("kynthos-hw-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir.join("hardware.json")
    }

    #[test]
    fn a_missing_file_gives_the_defaults() {
        let s = load(&temp("missing"));
        assert_eq!(s, HwSettings::default());
        assert!(s.game_lights_enabled("any"));
    }

    #[test]
    fn settings_round_trip_and_a_broken_file_is_kept_aside() {
        let p = temp("roundtrip");
        let mut s = HwSettings::default();
        s.power.stay_awake_streaming = true;
        s.lights.color = "#ff0000".into();
        s.lights = s.lights.migrated();
        assert_eq!(
            (s.lights.hue, s.lights.saturation, s.lights.value),
            (0, 100, 100)
        );
        s = s.with_game_lights("elden", false);
        save(&p, &s).unwrap();
        assert_eq!(load(&p), s);
        assert!(!s.game_lights_enabled("elden"));
        assert!(
            s.clone()
                .with_game_lights("elden", true)
                .game_lights_enabled("elden")
        );

        std::fs::write(&p, "{not json").unwrap();
        assert_eq!(load(&p), HwSettings::default());
        assert!(p.with_extension("json.broken").exists());
    }

    #[test]
    fn an_older_file_is_migrated() {
        let old =
            r##"{"lights":{"on":true,"color":"#00ff00","effect":"rainbow","brightness":40}}"##;
        let p = temp("old");
        std::fs::write(&p, old).unwrap();
        let l = load(&p).lights;
        assert_eq!(l.effect, "colour_cycle");
        assert_eq!((l.hue, l.saturation, l.value), (120, 100, 100));
        assert_eq!(
            (l.speed, l.night_from.as_str(), l.gpu_enabled),
            (50, "22:00", true)
        );
        let d = LightSettings::default();
        assert_eq!(d.clone().migrated(), d, "the default is consistent");
    }

    #[test]
    fn an_old_file_with_fans_still_loads_and_keeps_lights_and_power() {
        let old = r##"{"fans":{"profile":"cool","cool_while_streaming":true,"case_fans_enabled":true},"lights":{"on":false,"brightness":45},"power":{"stay_awake_streaming":true}}"##;
        let p = temp("old-with-fans");
        std::fs::write(&p, old).unwrap();
        let s = load(&p);
        assert!(!s.lights.on);
        assert_eq!(s.lights.brightness, 45);
        assert!(s.power.stay_awake_streaming);
    }

    #[test]
    fn colours_parse_and_print() {
        assert_eq!(parse_hex("#7dd3fc"), Some([0x7d, 0xd3, 0xfc]));
        assert_eq!(parse_hex("7DD3FC"), Some([0x7d, 0xd3, 0xfc]));
        assert_eq!(parse_hex("#fff"), None);
        assert_eq!(parse_hex("#gggggg"), None);
        assert_eq!(to_hex([1, 2, 255]), "#0102ff");
    }
}
