//! Which Fit library game is which Apollo app, persisted as JSON.
//!
//! Sync rule: fields Fit edits are pushed to Apollo right away, on top of
//! Apollo's current entry, so a Fit edit always lands after any earlier
//! Apollo edit. Periodic pulls adopt Apollo-side edits. Together that is
//! "last edit wins" per field. Covers always follow Apollo.

use crate::covers::ArtShape;
use crate::crop::ArtCrop;
use crate::profile::{LandscapeSettings, Orientation};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use specta::Type;
use std::collections::HashMap;
use std::path::PathBuf;

/// The Apollo fields Fit shows and edits.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize, Type)]
pub struct SyncedFields {
    pub name: String,
    pub cmd: String,
    pub working_dir: String,
    pub image_path: String,
}

impl SyncedFields {
    pub fn read(app: &Value) -> Self {
        let s = |k: &str| {
            app.get(k)
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_string()
        };
        Self {
            name: s("name"),
            cmd: s("cmd"),
            working_dir: s("working-dir"),
            image_path: s("image-path"),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
pub struct AppLink {
    /// Chosen SteamGridDB art URL per shape name (see covers::ArtShape).
    #[serde(default)]
    pub art: HashMap<String, String>,
    /// SteamGridDB's top art per shape name, picked automatically for shapes
    /// without a choice. Kept apart from `art` so a choice always wins.
    #[serde(default)]
    pub art_auto: HashMap<String, String>,
    /// How the chosen picture is cropped, per shape name; only applies while it
    /// is still the chosen picture (see `crop_for`). Absent in older files.
    #[serde(default)]
    pub crops: HashMap<String, ArtCrop>,
    /// Focal point (0..1 x, 0..1 y) for automatic crops and hero framing; None means centre.
    #[serde(default)]
    pub focus: Option<[f32; 2]>,
    /// Logo drop-shadow preset ("shadow" or "glow"); None means original.
    #[serde(default)]
    pub logo_style: Option<String>,
    pub apollo_uuid: String,
    /// Library identity: the game's download page address, or `apollo:<uuid>` for apps imported from Apollo.
    pub game_key: String,
    /// The name the host knows it by.
    pub title: String,
    /// The name to show in Kynthos instead of `title`, when one is set.
    #[serde(default)]
    pub display_name: Option<String>,
    /// The SteamGridDB game its art comes from, when chosen by id.
    #[serde(default)]
    pub sgdb_game_id: Option<u64>,
    pub orientation: Orientation,
    pub landscape: LandscapeSettings,
    /// Apollo's fields as of the last sync, to tell which side changed.
    pub last_synced: SyncedFields,
}

impl AppLink {
    /// Takes over the art choices, automatic picks and crops of `other`; this link's own win.
    fn restore_art_from(&mut self, other: AppLink) {
        for (shape, url) in other.art {
            self.art.entry(shape).or_insert(url);
        }
        for (shape, url) in other.art_auto {
            self.art_auto.entry(shape).or_insert(url);
        }
        for (shape, crop) in other.crops {
            self.crops.entry(shape).or_insert(crop);
        }
        if self.focus.is_none() {
            self.focus = other.focus;
        }
        if self.logo_style.is_none() {
            self.logo_style = other.logo_style;
        }
    }

    /// The art URL for `shape`: the saved choice, else the automatic pick.
    pub fn art_for(&self, shape: ArtShape) -> Option<&str> {
        self.art
            .get(shape.name())
            .or_else(|| self.art_auto.get(shape.name()))
            .map(String::as_str)
    }

    /// The crop saved for `shape`, if it was made from the picture now chosen.
    pub fn crop_for(&self, shape: ArtShape) -> Option<&ArtCrop> {
        let chosen = self.art.get(shape.name())?;
        self.crops.get(shape.name()).filter(|c| &c.url == chosen)
    }
}

/// A game held back from auto-add because its exe was not obvious.
#[derive(Debug, Clone, Serialize, Deserialize, Type)]
pub struct PendingExe {
    pub game_key: String,
    pub title: String,
    pub candidates: Vec<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct LinkStore {
    /// Keyed by `game_key`.
    pub links: HashMap<String, AppLink>,
    /// Keyed by `game_key`.
    #[serde(default)]
    pub pending: HashMap<String, PendingExe>,
    /// Landscape display settings of Apollo apps Fit has no link for (such as
    /// Desktop), keyed by Apollo uuid. Recorded the first time a one-off
    /// launch changes them, so switching back restores them exactly.
    #[serde(default)]
    pub unlinked_landscape: HashMap<String, crate::profile::LandscapeSettings>,
    /// Links of hidden games, keyed by `game_key`, kept so the art choices come back when the
    /// game is shown again (`shelve`, and `take_over` puts them back). Absent in older files.
    #[serde(default)]
    pub shelved: HashMap<String, AppLink>,
}

pub fn store_path() -> PathBuf {
    directories::BaseDirs::new()
        .expect("Could not determine base directories")
        .config_dir()
        .join(kynthos_paths::app_id())
        .join("apollo")
        .join("links.json")
}

impl LinkStore {
    pub fn load() -> Self {
        std::fs::read(store_path())
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default()
    }

    /// Writes to a sibling file first, so a failed write never truncates the store.
    pub fn save(&self) -> std::io::Result<()> {
        let path = store_path();
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let tmp = path.with_extension("json.new");
        std::fs::write(&tmp, serde_json::to_vec_pretty(self)?)?;
        std::fs::rename(tmp, path)
    }

    pub fn by_uuid(&self, uuid: &str) -> Option<&AppLink> {
        self.links.values().find(|l| l.apollo_uuid == uuid)
    }

    /// Stores `link` under its game key. A host app already imported as an
    /// `apollo:<uuid>` link is taken over: that link goes away and its art
    /// choices carry over (the new link's own choices win). An app linked to
    /// another real library game is refused.
    pub fn take_over(&mut self, mut link: AppLink) -> Result<AppLink, String> {
        let other = self
            .by_uuid(&link.apollo_uuid)
            .filter(|o| o.game_key != link.game_key)
            .cloned();
        if let Some(other) = other {
            if !other.game_key.starts_with("apollo:") {
                return Err(format!("That app is already linked to {}.", other.title));
            }
            self.links.remove(&other.game_key);
            link.restore_art_from(other);
        }
        Ok(self.insert_fresh(link))
    }

    /// Stores a newly made link, taking back the art of a shelved one with the same key
    /// (this link's own choices win) so a stale shelved entry is used up once.
    pub fn insert_fresh(&mut self, mut link: AppLink) -> AppLink {
        if let Some(kept) = self.shelved.remove(&link.game_key) {
            link.restore_art_from(kept);
        }
        self.pending.remove(&link.game_key);
        self.links.insert(link.game_key.clone(), link.clone());
        link
    }

    /// Takes the link out of use but keeps it aside, so hiding a game never loses its art
    /// choices. An older shelved entry for the same game is merged in (the newest choices
    /// win, older ones stay where the newer has none). Returns whether there was a link.
    pub fn shelve(&mut self, game_key: &str) -> bool {
        let Some(mut link) = self.links.remove(game_key) else {
            return false;
        };
        if let Some(older) = self.shelved.remove(game_key) {
            link.restore_art_from(older);
        }
        self.shelved.insert(game_key.to_string(), link);
        true
    }

    /// Drops the shelved link of a game that is gone for good. Returns whether there was one.
    pub fn forget_shelved(&mut self, game_key: &str) -> bool {
        self.shelved.remove(game_key).is_some()
    }
}

/// What a pull should do with one link.
#[derive(Debug, Clone, PartialEq)]
pub enum PullAction {
    Unchanged,
    /// Apollo's entry changed since the last sync: adopt it.
    AdoptApollo(SyncedFields),
    /// The app was deleted in Apollo: drop the link.
    Unlink,
}

pub fn pull_action(link: &AppLink, current: Option<&Value>) -> PullAction {
    match current {
        None => PullAction::Unlink,
        Some(app) => {
            let now = SyncedFields::read(app);
            if now == link.last_synced {
                PullAction::Unchanged
            } else {
                PullAction::AdoptApollo(now)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn link(fields: SyncedFields) -> AppLink {
        AppLink {
            apollo_uuid: "U1".into(),
            game_key: "https://repacks.example/elden-ring/".into(),
            title: "Elden Ring".into(),
            display_name: None,
            sgdb_game_id: None,
            orientation: Orientation::Landscape,
            landscape: LandscapeSettings {
                virtual_display: false,
                scale_factor: 100,
            },
            last_synced: fields,
            art: HashMap::new(),
            art_auto: HashMap::new(),
            crops: HashMap::new(),
            focus: None,
            logo_style: None,
        }
    }

    fn app(name: &str, cmd: &str) -> Value {
        json!({"uuid": "U1", "name": name, "cmd": cmd, "working-dir": "\"D:\\g\"", "image-path": "c.png"})
    }

    #[test]
    fn unchanged_app_is_left_alone() {
        let a = app("Elden Ring", "\"D:\\g\\er.exe\"");
        let l = link(SyncedFields::read(&a));
        assert_eq!(pull_action(&l, Some(&a)), PullAction::Unchanged);
    }

    #[test]
    fn apollo_side_rename_is_adopted() {
        let l = link(SyncedFields::read(&app("Elden Ring", "x")));
        let renamed = app("ER - Reforged", "x");
        assert_eq!(
            pull_action(&l, Some(&renamed)),
            PullAction::AdoptApollo(SyncedFields::read(&renamed))
        );
    }

    #[test]
    fn deleted_app_unlinks() {
        let l = link(SyncedFields::default());
        assert_eq!(pull_action(&l, None), PullAction::Unlink);
    }

    #[test]
    fn saved_art_choice_beats_auto_pick() {
        let mut l = link(SyncedFields::default());
        assert_eq!(l.art_for(ArtShape::Logo), None);
        l.art_auto
            .insert("logo".into(), "https://auto/logo.png".into());
        assert_eq!(l.art_for(ArtShape::Logo), Some("https://auto/logo.png"));
        l.art
            .insert("logo".into(), "https://chosen/logo.png".into());
        assert_eq!(l.art_for(ArtShape::Logo), Some("https://chosen/logo.png"));
        assert_eq!(l.art_for(ArtShape::Hero), None);
    }

    #[test]
    fn old_links_without_auto_picks_still_load() {
        let mut v = serde_json::to_value(link(SyncedFields::default())).unwrap();
        v.as_object_mut().unwrap().remove("art_auto");
        v["art"] = json!({"portrait": "https://chosen/p.png"});
        let l: AppLink = serde_json::from_value(v).unwrap();
        assert!(l.art_auto.is_empty());
        assert_eq!(l.art_for(ArtShape::Portrait), Some("https://chosen/p.png"));
        assert_eq!(l.art_for(ArtShape::Galaxy), None);
    }

    fn crop(url: &str) -> ArtCrop {
        ArtCrop {
            url: url.into(),
            x: 0.1,
            y: 0.0,
            w: 0.7,
            h: 1.0,
            mode: crate::crop::FitMode::Fill,
        }
    }

    #[test]
    fn links_saved_before_crops_still_load() {
        let mut v = serde_json::to_value(link(SyncedFields::default())).unwrap();
        v.as_object_mut().unwrap().remove("crops");
        let l: AppLink = serde_json::from_value(v).unwrap();
        assert!(l.crops.is_empty());
        assert!(l.crop_for(ArtShape::Galaxy).is_none());
    }

    #[test]
    fn a_whole_store_from_before_crops_loads() {
        let old = r#"{"links":{"k":{"art":{"galaxy":"https://a/g.png"},"apollo_uuid":"U","game_key":"k",
            "title":"T","orientation":"landscape","landscape":{"virtual_display":false,"scale_factor":100},
            "last_synced":{"name":"T","cmd":"","working_dir":"","image_path":""}}}}"#;
        let store: LinkStore = serde_json::from_str(old).unwrap();
        let l = &store.links["k"];
        assert_eq!(l.art_for(ArtShape::Galaxy), Some("https://a/g.png"));
        assert!(l.crops.is_empty());
    }

    #[test]
    fn crops_survive_a_save_and_load() {
        let mut l = link(SyncedFields::default());
        l.art.insert("galaxy".into(), "https://a/g.png".into());
        l.crops.insert("galaxy".into(), crop("https://a/g.png"));
        let back: AppLink = serde_json::from_str(&serde_json::to_string(&l).unwrap()).unwrap();
        assert_eq!(
            back.crop_for(ArtShape::Galaxy),
            Some(&crop("https://a/g.png"))
        );
    }

    #[test]
    fn a_crop_only_applies_to_the_picture_it_was_made_from() {
        let mut l = link(SyncedFields::default());
        l.crops.insert("galaxy".into(), crop("https://a/g.png"));
        // No chosen picture: the crop is dormant.
        assert!(l.crop_for(ArtShape::Galaxy).is_none());
        l.art.insert("galaxy".into(), "https://a/g.png".into());
        assert!(l.crop_for(ArtShape::Galaxy).is_some());
        // Another picture was chosen since.
        l.art.insert("galaxy".into(), "https://a/other.png".into());
        assert!(l.crop_for(ArtShape::Galaxy).is_none());
        assert!(l.crop_for(ArtShape::Square).is_none());
    }

    #[test]
    fn a_crop_missing_fields_defaults_to_the_whole_picture() {
        let c: ArtCrop = serde_json::from_str(r#"{"url":"https://a/g.png"}"#).unwrap();
        assert_eq!((c.x, c.y, c.w, c.h), (0.0, 0.0, 1.0, 1.0));
        assert_eq!(c.mode, crate::crop::FitMode::Fill);
    }

    fn imported(uuid: &str) -> AppLink {
        let mut l = link(SyncedFields::default());
        l.apollo_uuid = uuid.into();
        l.game_key = format!("apollo:{uuid}");
        l
    }

    #[test]
    fn a_library_game_takes_over_an_imported_host_link_and_keeps_its_art() {
        let mut store = LinkStore::default();
        let mut old = imported("U1");
        old.art.insert("galaxy".into(), "https://a/g.png".into());
        store.links.insert(old.game_key.clone(), old);
        let mut fresh = link(SyncedFields::default());
        fresh.art.insert("logo".into(), "https://a/l.png".into());
        let key = fresh.game_key.clone();
        let done = store.take_over(fresh).unwrap();
        assert_eq!(store.links.len(), 1);
        assert!(!store.links.contains_key("apollo:U1"));
        assert_eq!(store.links[&key].apollo_uuid, "U1");
        assert_eq!(done.art["galaxy"], "https://a/g.png");
        assert_eq!(done.art["logo"], "https://a/l.png");
    }

    #[test]
    fn taking_over_refuses_an_app_linked_to_another_library_game() {
        let mut store = LinkStore::default();
        let mut other = link(SyncedFields::default());
        other.game_key = "https://repacks.example/other/".into();
        other.title = "Other".into();
        store.links.insert(other.game_key.clone(), other);
        let err = store.take_over(link(SyncedFields::default())).unwrap_err();
        assert!(err.contains("Other"));
        assert_eq!(store.links.len(), 1);
    }

    #[test]
    fn relinking_the_same_game_just_replaces_its_link() {
        let mut store = LinkStore::default();
        store.take_over(link(SyncedFields::default())).unwrap();
        store.take_over(link(SyncedFields::default())).unwrap();
        assert_eq!(store.links.len(), 1);
    }

    #[test]
    fn a_hidden_game_gets_its_art_choices_back_when_shown_again() {
        let mut store = LinkStore::default();
        let mut l = link(SyncedFields::default());
        l.art.insert("galaxy".into(), "https://a/g.png".into());
        l.crops.insert("galaxy".into(), crop("https://a/g.png"));
        let key = l.game_key.clone();
        store.links.insert(key.clone(), l);
        assert!(store.shelve(&key));
        assert!(store.links.is_empty());
        // A fresh link from the host app has no choices of its own, except one new pick.
        let mut fresh = link(SyncedFields::default());
        fresh.art.insert("logo".into(), "https://a/l.png".into());
        let back = store.take_over(fresh).unwrap();
        assert_eq!(back.art["galaxy"], "https://a/g.png");
        assert_eq!(back.art["logo"], "https://a/l.png");
        assert!(back.crop_for(ArtShape::Galaxy).is_some());
        assert!(store.shelved.is_empty());
    }

    #[test]
    fn shelving_an_unknown_game_does_nothing_and_old_files_load() {
        let mut store = LinkStore::default();
        assert!(!store.shelve("nope"));
        assert!(store.shelved.is_empty());
        let old: LinkStore = serde_json::from_str(r#"{"links":{}}"#).unwrap();
        assert!(old.shelved.is_empty());
    }

    #[test]
    fn a_new_choice_made_after_unhiding_wins_over_the_shelved_one() {
        let mut store = LinkStore::default();
        let mut l = link(SyncedFields::default());
        l.art.insert("galaxy".into(), "https://old/g.png".into());
        let key = l.game_key.clone();
        store.links.insert(key.clone(), l);
        store.shelve(&key);
        let mut fresh = link(SyncedFields::default());
        fresh
            .art
            .insert("galaxy".into(), "https://new/g.png".into());
        assert_eq!(
            store.take_over(fresh).unwrap().art["galaxy"],
            "https://new/g.png"
        );
    }

    #[test]
    fn hiding_twice_keeps_the_older_art_and_the_newest_choice_wins() {
        let mut store = LinkStore::default();
        let mut first = link(SyncedFields::default());
        first
            .art
            .insert("galaxy".into(), "https://old/g.png".into());
        first.art.insert("logo".into(), "https://old/l.png".into());
        let key = first.game_key.clone();
        store.links.insert(key.clone(), first);
        store.shelve(&key);
        // Re-added without going through take_over, with a newer galaxy pick only.
        let mut again = link(SyncedFields::default());
        again
            .art
            .insert("galaxy".into(), "https://new/g.png".into());
        store.links.insert(key.clone(), again);
        assert!(store.shelve(&key));
        let kept = &store.shelved[&key];
        assert_eq!(kept.art["galaxy"], "https://new/g.png");
        assert_eq!(kept.art["logo"], "https://old/l.png");
    }

    #[test]
    fn adding_a_game_again_uses_up_its_shelved_art() {
        let mut store = LinkStore::default();
        let mut old = link(SyncedFields::default());
        old.art.insert("galaxy".into(), "https://old/g.png".into());
        let key = old.game_key.clone();
        store.links.insert(key.clone(), old);
        store.shelve(&key);
        let back = store.insert_fresh(link(SyncedFields::default()));
        assert_eq!(back.art["galaxy"], "https://old/g.png");
        assert!(
            store.shelved.is_empty(),
            "no stale entry is left to resurrect later"
        );
    }

    #[test]
    fn a_gone_game_can_drop_its_shelved_link() {
        let mut store = LinkStore::default();
        let l = link(SyncedFields::default());
        let key = l.game_key.clone();
        store.links.insert(key.clone(), l);
        store.shelve(&key);
        assert!(store.forget_shelved(&key));
        assert!(!store.forget_shelved(&key));
        assert!(store.shelved.is_empty());
    }

    #[test]
    fn synced_fields_tolerate_missing_keys() {
        let f = SyncedFields::read(&json!({"name": "Desktop"}));
        assert_eq!(f.name, "Desktop");
        assert_eq!(f.cmd, "");
    }

    #[test]
    fn links_json_loads_without_focus_and_logo_style_and_round_trips_with_them() {
        let without = r#"{"links":{"k":{"apollo_uuid":"U","game_key":"k","title":"T",
            "orientation":"landscape","landscape":{"virtual_display":false,"scale_factor":100},
            "last_synced":{"name":"T","cmd":"","working_dir":"","image_path":""}}}}"#;
        let old_store: LinkStore = serde_json::from_str(without).unwrap();
        let old_link = &old_store.links["k"];
        assert_eq!(old_link.focus, None);
        assert_eq!(old_link.logo_style, None);

        let mut with_fields = link(SyncedFields::default());
        with_fields.focus = Some([0.3, 0.25]);
        with_fields.logo_style = Some("glow".into());
        let mut store = LinkStore::default();
        store
            .links
            .insert(with_fields.game_key.clone(), with_fields);

        let json = serde_json::to_string(&store).unwrap();
        let loaded: LinkStore = serde_json::from_str(&json).unwrap();
        let back = &loaded.links["https://repacks.example/elden-ring/"];
        assert_eq!(back.focus, Some([0.3, 0.25]));
        assert_eq!(back.logo_style.as_deref(), Some("glow"));
    }
}
