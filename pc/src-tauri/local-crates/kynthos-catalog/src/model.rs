//! The catalog's records (docs/architecture/game-catalog.md, section 3.1). Plain data: no storage here.

use chrono::{DateTime, Utc};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

/// A game's permanent Kynthos id. Never changes, whatever its title, source or host entry become.
#[derive(Debug, Clone, PartialEq, Eq, Hash, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(transparent)]
pub struct GameId(pub String);

impl GameId {
    pub fn new() -> Self {
        Self(Uuid::new_v4().to_string())
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl Default for GameId {
    fn default() -> Self {
        Self::new()
    }
}

impl std::fmt::Display for GameId {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}

/// A game, or an app that is streamed but is not a game (the desktop, Wallpaper Engine). Lists of games never
/// show apps, so nothing is listed twice.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Kind {
    Game,
    App,
}

/// Where the game came from. Decides how updates are found, not how it runs.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Source {
    /// Stored and sent as "repack": catalogs, phones and TVs already hold that value.
    #[serde(rename = "repack")]
    Repack,
    Steam,
    Epic,
    Gog,
    HoYoPlay,
    Emulator,
    /// Added by hand from a folder or program on this PC.
    Manual,
    /// Found only as a streaming-host entry Kynthos did not make (imported once).
    Host,
}

/// An emulator game: the emulator is the program, the game file is passed to it.
#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
pub struct Emulator {
    pub program: String,
    pub game_file: String,
    /// The emulator's own arguments, before the game file.
    #[serde(default)]
    pub arguments: String,
}

/// How the game runs on this PC. Everything the launcher needs, nothing about streaming.
#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize)]
pub struct Install {
    /// The game's folder (for size, uninstall and save discovery).
    pub folder: Option<String>,
    /// The program to start. For an emulator game this is unset and `emulator` is used.
    pub program: Option<String>,
    #[serde(default)]
    pub arguments: String,
    /// The working folder; the program's own folder when unset.
    pub working_folder: Option<String>,
    #[serde(default)]
    pub run_as_admin: bool,
    pub emulator: Option<Emulator>,
    pub size_bytes: Option<u64>,
    /// Backed up before a launch when the game asks for it.
    pub save_folder: Option<String>,
    #[serde(default)]
    pub backup_saves_first: bool,
    /// True when the user chose Keep while the game's files are missing on disk.
    #[serde(default)]
    pub missing_kept: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Orientation {
    #[default]
    Landscape,
    Portrait,
}

/// How the game streams. The streaming host's entry is written from these (one way).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Streaming {
    /// The host entry made for this game, once there is one.
    pub host_app_uuid: Option<String>,
    #[serde(default)]
    pub orientation: Orientation,
    /// Render scale in percent: 100, 130 or 150.
    #[serde(default = "default_boost")]
    pub resolution_boost: u16,
    #[serde(default)]
    pub quit_on_disconnect: bool,
    #[serde(default)]
    pub virtual_display: bool,
    /// Per-game stream quality profile ("good", "ok", "poor"); None = "Phone decides".
    #[serde(default)]
    pub stream_profile: Option<String>,
    /// A name shown in Kynthos only. The host entry keeps `title` (the host cannot rename its desktop app, and
    /// phones on older builds find it by that name).
    #[serde(default)]
    pub display_name: Option<String>,
    /// The SteamGridDB game to take art from, instead of the match by name.
    #[serde(default)]
    pub sgdb_game_id: Option<u64>,
}

fn default_boost() -> u16 {
    100
}

impl Default for Streaming {
    fn default() -> Self {
        Self {
            host_app_uuid: None,
            orientation: Orientation::Landscape,
            resolution_boost: default_boost(),
            quit_on_disconnect: false,
            // New games stream to a virtual screen unless the host or the person says otherwise.
            // Saved records keep their own value: the serde field default stays false.
            virtual_display: true,
            stream_profile: None,
            display_name: None,
            sgdb_game_id: None,
        }
    }
}

/// The longest display name kept, in characters.
pub const DISPLAY_NAME_MAX: usize = 80;

/// A display name as stored: trimmed, at most `DISPLAY_NAME_MAX` characters, `None` when empty.
pub fn normalise_display_name(raw: &str) -> Option<String> {
    let cut: String = raw.trim().chars().take(DISPLAY_NAME_MAX).collect();
    let cut = cut.trim_end();
    (!cut.is_empty()).then(|| cut.to_string())
}

/// Validates and normalises a stream profile value ("very_good", "good", "ok", "poor", "very_poor", or "phone"/empty -> None).
pub fn normalise_stream_profile(raw: Option<&str>) -> std::result::Result<Option<String>, String> {
    let Some(s) = raw.map(str::trim).filter(|s| !s.is_empty()) else {
        return Ok(None);
    };
    let lower = s.to_ascii_lowercase();
    match lower.as_str() {
        "phone" | "phone decides" | "auto" => Ok(None),
        "very_good" | "good" | "ok" | "poor" | "very_poor" => Ok(Some(lower)),
        _ => Err(format!(
            "stream profile must be very_good, good, ok, poor, very_poor, or phone (got {s})"
        )),
    }
}

#[cfg(test)]
mod streaming_default_tests {
    use super::*;

    #[test]
    fn new_games_default_to_the_virtual_screen() {
        let s = Streaming::default();
        assert!(s.virtual_display);
        assert_eq!(s.stream_profile, None);
    }

    #[test]
    fn saved_records_without_the_field_keep_it_off() {
        let s: Streaming = serde_json::from_str(r#"{"host_app_uuid":null}"#).unwrap();
        assert!(!s.virtual_display);
        assert_eq!(s.stream_profile, None);
        assert_eq!(s.display_name, None);
        assert_eq!(s.sgdb_game_id, None);
        let on: Streaming = serde_json::from_str(
            r#"{"host_app_uuid":null,"virtual_display":true,"stream_profile":"good"}"#,
        )
        .unwrap();
        assert!(on.virtual_display);
        assert_eq!(on.stream_profile.as_deref(), Some("good"));
    }

    #[test]
    fn a_display_name_is_trimmed_limited_and_empty_means_none() {
        assert_eq!(
            normalise_display_name("  My PC  ").as_deref(),
            Some("My PC")
        );
        assert_eq!(normalise_display_name("   "), None);
        let long = "\u{e9}".repeat(DISPLAY_NAME_MAX + 5);
        assert_eq!(
            normalise_display_name(&long).map(|n| n.chars().count()),
            Some(DISPLAY_NAME_MAX)
        );
    }

    #[test]
    fn normalise_stream_profile_accepts_known_values_and_clears_phone() {
        assert_eq!(normalise_stream_profile(None).unwrap(), None);
        assert_eq!(normalise_stream_profile(Some("")).unwrap(), None);
        assert_eq!(normalise_stream_profile(Some("phone")).unwrap(), None);
        assert_eq!(
            normalise_stream_profile(Some(" Good ")).unwrap().as_deref(),
            Some("good")
        );
        assert_eq!(
            normalise_stream_profile(Some("ok")).unwrap().as_deref(),
            Some("ok")
        );
        assert_eq!(
            normalise_stream_profile(Some("POOR")).unwrap().as_deref(),
            Some("poor")
        );
        assert_eq!(
            normalise_stream_profile(Some(" Very_Poor "))
                .unwrap()
                .as_deref(),
            Some("very_poor")
        );
        assert_eq!(
            normalise_stream_profile(Some("very_good"))
                .unwrap()
                .as_deref(),
            Some("very_good")
        );
        assert!(normalise_stream_profile(Some("ultra")).is_err());
    }
}

/// The picture for one shape (cover, wide, square, hero, logo): the person's choice wins over the automatic pick.
#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
pub struct Art {
    pub shape: String,
    pub chosen: Option<String>,
    pub auto: Option<String>,
    /// How the chosen picture is cropped; opaque to the catalog (the art service owns its meaning).
    pub crop: Option<serde_json::Value>,
}

impl Art {
    /// The picture to show: the choice, else the automatic pick.
    pub fn url(&self) -> Option<&str> {
        self.chosen.as_deref().or(self.auto.as_deref())
    }
}

/// One game in the catalog.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct GameRecord {
    pub id: GameId,
    pub title: String,
    pub kind: Kind,
    pub source: Source,
    /// Identities from before the catalog (an old library key: a download page address, `apollo:<uuid>`). Each belongs to
    /// one game only, so links from the phone, TV and widgets keep finding it. Stored as given.
    #[serde(default)]
    pub keys: Vec<String>,
    /// Other names for matching (the host entry's name, shorter titles). Several games may share a name. The
    /// title is always one of them. Stored normalised (`normalise_name`).
    #[serde(default)]
    pub names: Vec<String>,
    pub post_url: Option<String>,
    pub steam_app_id: Option<u32>,
    pub installed_version: Option<String>,
    #[serde(default)]
    pub install: Install,
    #[serde(default)]
    pub streaming: Streaming,
    #[serde(default)]
    pub art: Vec<Art>,
    #[serde(default)]
    pub hidden: bool,
    pub added_at: DateTime<Utc>,
    pub updated_at: DateTime<Utc>,
    /// The version of this record; an update must name the version it edited (see `CatalogStore::update`).
    pub rev: i64,
}

impl GameRecord {
    /// A new record that is not stored yet.
    pub fn draft(title: impl Into<String>, kind: Kind, source: Source, now: DateTime<Utc>) -> Self {
        Self {
            id: GameId::new(),
            title: title.into(),
            kind,
            source,
            keys: Vec::new(),
            names: Vec::new(),
            post_url: None,
            steam_app_id: None,
            installed_version: None,
            install: Install::default(),
            streaming: Streaming::default(),
            art: Vec::new(),
            hidden: false,
            added_at: now,
            updated_at: now,
            rev: 0,
        }
    }

    /// The picture for `shape`, if any.
    pub fn art_for(&self, shape: &str) -> Option<&str> {
        self.art
            .iter()
            .find(|a| a.shape == shape)
            .and_then(Art::url)
    }
}

/// Where a play happened: on this PC, or streamed to a device (its name).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", content = "device", rename_all = "lowercase")]
pub enum Place {
    Pc,
    Stream(String),
}

impl Place {
    pub(crate) fn to_column(&self) -> String {
        match self {
            Place::Pc => "pc".into(),
            Place::Stream(device) => format!("stream:{device}"),
        }
    }

    pub(crate) fn from_column(s: &str) -> Self {
        match s.strip_prefix("stream:") {
            Some(device) => Place::Stream(device.to_string()),
            None => Place::Pc,
        }
    }
}

/// One play of one game. Open while `ended_at` is unset.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Play {
    pub id: i64,
    pub game_id: GameId,
    pub place: Place,
    pub started_at: DateTime<Utc>,
    pub ended_at: Option<DateTime<Utc>>,
    /// The shape it streamed in, when known (plays on this PC have none).
    #[serde(default)]
    pub shape: Option<Orientation>,
}

/// What the history says about one game.
#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
pub struct Stats {
    pub plays: u32,
    /// Finished plays only; an open play counts once it ends.
    pub total_seconds: i64,
    pub last_played: Option<DateTime<Utc>>,
    pub last_place: Option<Place>,
}

/// Turns a name into the form names are stored and looked up in: lower case, single spaces, trimmed.
pub fn normalise_name(s: &str) -> String {
    s.split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
        .to_lowercase()
}

/// A download page address in one form: trimmed, lower case, `https`, one trailing slash. Empty stays empty.
pub fn normalise_href(href: &str) -> String {
    let h = href.trim().to_lowercase();
    if h.is_empty() {
        return h;
    }
    let h = h
        .strip_prefix("http://")
        .map_or(h.clone(), |rest| format!("https://{rest}"));
    format!("{}/", h.trim_end_matches('/'))
}

/// The title used for sorting: lower case, without a leading "the ".
pub fn sort_title(title: &str) -> String {
    let t = normalise_name(title);
    t.strip_prefix("the ").map(str::to_string).unwrap_or(t)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_are_compared_without_case_or_extra_spaces() {
        assert_eq!(normalise_name("  Elden   Ring "), "elden ring");
    }

    #[test]
    fn a_repack_address_has_one_form() {
        for h in [
            "https://repacks.example/elden-ring/",
            "https://repacks.example/elden-ring",
            " HTTP://Repacks.Example/Elden-Ring// ",
        ] {
            assert_eq!(normalise_href(h), "https://repacks.example/elden-ring/");
        }
        assert_eq!(normalise_href("  "), "");
    }

    #[test]
    fn sort_title_drops_a_leading_the() {
        assert_eq!(sort_title("The Witcher 3"), "witcher 3");
        assert_eq!(sort_title("Theatrhythm"), "theatrhythm");
    }

    #[test]
    fn a_choice_wins_over_the_automatic_picture() {
        let mut a = Art {
            shape: "cover".into(),
            auto: Some("auto.png".into()),
            ..Art::default()
        };
        assert_eq!(a.url(), Some("auto.png"));
        a.chosen = Some("mine.png".into());
        assert_eq!(a.url(), Some("mine.png"));
    }

    #[test]
    fn places_survive_the_round_trip_through_a_column() {
        for p in [Place::Pc, Place::Stream("Living room TV".into())] {
            assert_eq!(Place::from_column(&p.to_column()), p);
        }
    }

    #[test]
    fn new_ids_are_unique() {
        assert_ne!(GameId::new(), GameId::new());
    }

    #[test]
    fn install_missing_kept_defaults_to_false_for_older_records() {
        assert!(!Install::default().missing_kept);
        let old: Install = serde_json::from_str("{}").unwrap();
        assert!(!old.missing_kept);
        let kept: Install = serde_json::from_str(r#"{"missing_kept":true}"#).unwrap();
        assert!(kept.missing_kept);
    }
}

#[cfg(test)]
mod source_name_tests {
    #[test]
    fn the_stored_source_value_did_not_change_with_the_rename() {
        let json = serde_json::to_string(&super::Source::Repack).unwrap();
        assert_eq!(json, "\"repack\"");
    }
}
