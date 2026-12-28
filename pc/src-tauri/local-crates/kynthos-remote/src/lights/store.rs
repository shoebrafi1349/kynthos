//! Seed profiles/signals and one-time migrations for `HwSettings` in `hardware.json`.

use super::model::{
    DEFAULT_PROFILE_ID, GameLightMode, GameLightPref, Look, OFF_PROFILE_ID, PartLook, Profile,
    Schedule, Signal, WAVE_STYLES, still_look, unique_slug, validate_hhmm,
};
use crate::hw_settings::HwSettings;
use std::collections::BTreeMap;

/// The four built-in profiles seeded on first load.
pub fn seeded_profiles() -> Vec<Profile> {
    let mut party_parts = BTreeMap::new();
    party_parts.insert(
        "default".to_string(),
        PartLook {
            on: true,
            colors: Vec::new(),
        },
    );
    let mut sunset_parts = BTreeMap::new();
    sunset_parts.insert(
        "default".to_string(),
        PartLook {
            on: true,
            colors: vec!["#FF6B35".to_string(), "#F7C59F".to_string()],
        },
    );
    let mut off_parts = BTreeMap::new();
    off_parts.insert(
        "default".to_string(),
        PartLook {
            on: false,
            colors: vec!["#000000".to_string()],
        },
    );

    vec![
        Profile {
            id: DEFAULT_PROFILE_ID.to_string(),
            name: "Chill blue".to_string(),
            look: still_look("#3B82F6", 80),
            built_in: true,
        },
        Profile {
            id: "party_wave".to_string(),
            name: "Party wave".to_string(),
            look: Look {
                effect: "wave".to_string(),
                brightness: 85,
                speed: 60,
                wave_style: Some(WAVE_STYLES[0].to_string()),
                parts: party_parts,
            },
            built_in: true,
        },
        Profile {
            id: "sunset".to_string(),
            name: "Sunset".to_string(),
            look: Look {
                effect: "gradient".to_string(),
                brightness: 80,
                speed: 40,
                wave_style: None,
                parts: sunset_parts,
            },
            built_in: true,
        },
        Profile {
            id: OFF_PROFILE_ID.to_string(),
            name: "Off".to_string(),
            look: Look {
                effect: "still".to_string(),
                brightness: 0,
                speed: 50,
                wave_style: None,
                parts: off_parts,
            },
            built_in: true,
        },
    ]
}

/// The four built-in event signals with their contract defaults.
pub fn default_signals() -> Vec<Signal> {
    vec![
        Signal {
            id: "download_done".to_string(),
            name: "Download finished".to_string(),
            color: "#4CD6A0".to_string(),
            enabled: true,
        },
        Signal {
            id: "pc_hot".to_string(),
            name: "PC is too hot".to_string(),
            color: "#F2B84B".to_string(),
            enabled: true,
        },
        Signal {
            id: "stream_joined".to_string(),
            name: "Someone joined your stream".to_string(),
            color: "#38BDF8".to_string(),
            enabled: false,
        },
    ]
}

/// Ensures built-in profiles (at least `"off"` and defaults if empty) and every signal exists.
pub fn ensure_seeded(s: &mut HwSettings) {
    if s.profiles.is_empty() {
        s.profiles = seeded_profiles();
    } else if !s.profiles.iter().any(|p| p.id == OFF_PROFILE_ID)
        && let Some(off) = seeded_profiles()
            .into_iter()
            .find(|p| p.id == OFF_PROFILE_ID)
    {
        s.profiles.push(off);
    }

    if !s.profiles.iter().any(|p| p.id == s.default_profile_id) {
        s.default_profile_id = s
            .profiles
            .iter()
            .find(|p| p.id == DEFAULT_PROFILE_ID)
            .or_else(|| s.profiles.iter().find(|p| p.id != OFF_PROFILE_ID))
            .or_else(|| s.profiles.first())
            .map(|p| p.id.clone())
            .unwrap_or_else(|| DEFAULT_PROFILE_ID.to_string());
    }

    let defaults = default_signals();
    let existing = std::mem::take(&mut s.signals);
    s.signals = defaults
        .into_iter()
        .map(|mut def| {
            if let Some(prev) = existing.iter().find(|x| x.id == def.id) {
                def.enabled = prev.enabled;
            }
            def
        })
        .collect();
}

/// Migrates legacy `off_at_night` + `night_from` / `night_to` into an everyday `"Night"` schedule
/// with `profile_id: None`, clearing `off_at_night` so it runs once.
pub fn migrate_night_schedule(s: &mut HwSettings) {
    if !s.lights.off_at_night {
        return;
    }
    let start = validate_hhmm(&s.lights.night_from).unwrap_or_else(|_| "22:00".to_string());
    let end = validate_hhmm(&s.lights.night_to).unwrap_or_else(|_| "07:00".to_string());
    let id = unique_slug("night", s.schedules.iter().map(|row| row.id.as_str()));
    s.schedules.push(Schedule {
        id,
        name: "Night".to_string(),
        days: vec![0, 1, 2, 3, 4, 5, 6],
        start,
        end,
        profile_id: None,
    });
    s.lights.off_at_night = false;
}

/// Migrates legacy `lights_off_games` entries into `game_prefs` with `mode: Off`.
pub fn migrate_lights_off_games(s: &mut HwSettings) {
    for key in std::mem::take(&mut s.lights_off_games) {
        s.game_prefs.entry(key).or_insert(GameLightPref {
            mode: GameLightMode::Off,
            color: None,
            profile_id: None,
        });
    }
}

/// Converts a legacy per-game `enabled` boolean into a `GameLightPref`.
pub fn migrate_game_enabled(enabled: bool, prev: Option<GameLightPref>) -> GameLightPref {
    let mut pref = prev.unwrap_or_default();
    pref.mode = if enabled {
        if pref.mode == GameLightMode::Off {
            GameLightMode::Auto
        } else {
            pref.mode
        }
    } else {
        GameLightMode::Off
    };
    pref
}

/// Runs all seeding and migrations in order on a loaded `HwSettings`.
pub fn migrate(s: &mut HwSettings) {
    ensure_seeded(s);
    migrate_night_schedule(s);
    migrate_lights_off_games(s);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::lights::model::validate_look;

    #[test]
    fn seeded_profiles_are_all_valid_and_named_per_contract() {
        let profiles = seeded_profiles();
        let names: Vec<&str> = profiles.iter().map(|p| p.name.as_str()).collect();
        assert_eq!(names, vec!["Chill blue", "Party wave", "Sunset", "Off"]);
        for p in &profiles {
            assert!(p.built_in);
            assert!(validate_look(&p.look).is_ok(), "invalid seed {}", p.id);
        }
        assert!(!profiles[3].look.parts["default"].on);
    }

    #[test]
    fn default_signals_match_contract() {
        let sigs = default_signals();
        assert_eq!(
            sigs.iter()
                .map(|s| (s.id.as_str(), s.enabled))
                .collect::<Vec<_>>(),
            vec![
                ("download_done", true),
                ("pc_hot", true),
                ("stream_joined", false),
            ]
        );
    }

    #[test]
    fn night_migration_creates_schedule_once_and_clears_flag() {
        let mut s = HwSettings::default();
        s.lights.off_at_night = true;
        s.lights.night_from = "23:15".into();
        s.lights.night_to = "06:45".into();

        migrate(&mut s);
        assert!(!s.lights.off_at_night);
        assert_eq!(s.schedules.len(), 1);
        let sched = &s.schedules[0];
        assert_eq!(sched.name, "Night");
        assert_eq!(sched.days, vec![0, 1, 2, 3, 4, 5, 6]);
        assert_eq!(sched.start, "23:15");
        assert_eq!(sched.end, "06:45");
        assert_eq!(sched.profile_id, None);

        // Running again is a no-op.
        migrate(&mut s);
        assert_eq!(s.schedules.len(), 1);
    }

    #[test]
    fn lights_off_games_and_legacy_enabled_migrate_to_game_prefs() {
        let mut s = HwSettings {
            lights_off_games: vec!["elden_ring".into(), "hades".into()],
            ..HwSettings::default()
        };
        migrate_lights_off_games(&mut s);
        assert!(s.lights_off_games.is_empty());
        assert_eq!(s.game_prefs["elden_ring"].mode, GameLightMode::Off);
        assert_eq!(s.game_prefs["hades"].mode, GameLightMode::Off);

        let reenabled = migrate_game_enabled(true, Some(s.game_prefs["hades"].clone()));
        assert_eq!(reenabled.mode, GameLightMode::Auto);
        let disabled = migrate_game_enabled(false, Some(reenabled));
        assert_eq!(disabled.mode, GameLightMode::Off);
    }
}
