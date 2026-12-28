//! The picture picker's side of `ApolloService`: pictures for a slot and
//! other sizes, saved crops, and local copies of art (round-10 mock-up, 2a/2b).

use crate::art_cache::{cropped_file, is_steamgriddb, local_copy};
use crate::covers::{ArtShape, CoverCandidate, SgdbGame, SteamGridDb};
use crate::credentials;
use crate::crop::{ArtCrop, Fit, auto_crop, classify, slot_aspect, validate};
use crate::error::ApolloError;
use crate::links::AppLink;
use crate::service::ApolloService;
use crate::steam;
use serde::Serialize;
use specta::Type;
use std::collections::HashSet;
use std::path::PathBuf;
use tokio::task::JoinSet;
use tracing::warn;

type Result<T> = std::result::Result<T, ApolloError>;

/// Pictures shown made for the slot itself.
const FOR_SLOT_SHOWN: usize = 12;
/// Pictures shown per other size.
const OTHER_SHOWN: usize = 8;

/// One SteamGridDB picture, with how well it fits the slot being edited.
#[derive(Debug, Clone, Serialize, Type)]
pub struct ArtOption {
    pub url: String,
    pub thumb: String,
    pub width: u32,
    pub height: u32,
    pub fit: Fit,
    /// The kind of SteamGridDB art it was listed under.
    pub family: ArtShape,
}

#[derive(Debug, Clone, Serialize, Type)]
pub struct ArtOptions {
    /// Pictures made for this slot, best first.
    pub for_slot: Vec<ArtOption>,
    /// Pictures of other sizes, which need a crop unless they happen to fit.
    pub other: Vec<ArtOption>,
}

fn option(c: CoverCandidate, slot: ArtShape, family: ArtShape) -> ArtOption {
    ArtOption {
        fit: classify(c.width, c.height, slot),
        url: c.url,
        thumb: c.thumb,
        width: c.width,
        height: c.height,
        family,
    }
}

/// The kinds of art a slot's "other sizes" come from: every other grid or
/// hero. Logos are free-shaped and have no other sizes.
fn other_families(slot: ArtShape) -> Vec<ArtShape> {
    if slot == ArtShape::Logo {
        return Vec::new();
    }
    ArtShape::ALL
        .into_iter()
        .filter(|s| *s != slot && *s != ArtShape::Logo)
        .collect()
}

/// The SteamGridDB game to take a library game's art from: the one for its
/// Steam app id when that is known, else the best title match.
pub(crate) async fn sgdb_game(
    sgdb: &SteamGridDb,
    game_key: &str,
    title: &str,
) -> Result<Option<SgdbGame>> {
    let steam_id = steam::resolve(game_key, &[title], None).await;
    sgdb.find_game(steam_id, title).await
}

impl ApolloService {
    /// The SteamGridDB game for a library game: the id set on it, else the match by Steam id or name
    /// (never for the desktop).
    pub(crate) async fn sgdb_game_for(
        &self,
        sgdb: &SteamGridDb,
        game_key: &str,
        title: &str,
    ) -> Result<Option<SgdbGame>> {
        let chosen = self
            .game_record(game_key)
            .ok()
            .and_then(|r| r.streaming.sgdb_game_id);
        if let Some(id) = chosen {
            return Ok(Some(SgdbGame {
                id,
                name: title.to_string(),
            }));
        }
        // "Windows Desktop" is no game: a name match would give it some other game's pictures.
        if crate::screen_guard::is_desktop(title) {
            return Ok(None);
        }
        sgdb_game(sgdb, game_key, title).await
    }

    /// Pictures for `shape` plus other sizes, from one SteamGridDB game match.
    pub async fn art_options(&self, game_key: &str, shape: ArtShape) -> Result<ArtOptions> {
        let link = self.link(game_key).await?;
        let key = credentials::steamgriddb_key()?;
        let sgdb = SteamGridDb::new(key.clone());
        let Some(game) = self.sgdb_game_for(&sgdb, game_key, &link.title).await? else {
            return Ok(ArtOptions {
                for_slot: Vec::new(),
                other: Vec::new(),
            });
        };
        let game_id = game.id;
        let mut jobs = JoinSet::new();
        for family in std::iter::once(shape).chain(other_families(shape)) {
            let sgdb = SteamGridDb::new(key.clone());
            jobs.spawn(async move { (family, sgdb.art(game_id, family).await) });
        }
        let mut found = Vec::new();
        while let Some(done) = jobs.join_next().await {
            found.push(done.map_err(|e| ApolloError::Other(e.to_string()))?);
        }
        let mut for_slot = Vec::new();
        let mut other = Vec::new();
        let mut seen = HashSet::new();
        for family in std::iter::once(shape).chain(other_families(shape)) {
            let Some((_, result)) = found.iter().find(|(f, _)| *f == family) else {
                continue;
            };
            let list = match result {
                Ok(list) => list.clone(),
                Err(e) if family == shape => return Err(ApolloError::Other(e.to_string())),
                Err(e) => {
                    warn!("No {} art among the other sizes: {e}", family.name());
                    continue;
                }
            };
            let (shown, target) = if family == shape {
                (FOR_SLOT_SHOWN, &mut for_slot)
            } else {
                (OTHER_SHOWN, &mut other)
            };
            for c in list
                .into_iter()
                .filter(|c| seen.insert(c.url.clone()))
                .take(shown)
            {
                target.push(option(c, shape, family));
            }
        }
        Ok(ArtOptions { for_slot, other })
    }

    /// Saves a crop of a picture as the slot's art. The picture becomes the
    /// chosen art; the crop applies wherever the slot is shown.
    pub async fn set_art_crop(&self, game_key: &str, shape: ArtShape, crop: ArtCrop) -> Result<()> {
        if !is_steamgriddb(&crop.url) {
            return Err(ApolloError::Other(
                "Crops are made from game pictures only".into(),
            ));
        }
        let source = tokio::fs::read(local_copy(&crop.url).await?).await?;
        let (w, h) = crate::safe_fetch::decode_limited(&source)
            .map(|i| (i.width(), i.height()))
            .map_err(ApolloError::Image)?;
        validate(&crop, w, h, shape).map_err(ApolloError::Other)?;
        // Render now: a crop that cannot be drawn is refused instead of saved.
        cropped_file(&crop, shape).await?;
        self.catalog_set_art(game_key, shape.name(), &crop.url, Some(&crop))
    }

    /// "Back to automatic": forgets the slot's chosen picture and its crop.
    pub async fn clear_art(&self, game_key: &str, shape: ArtShape) -> Result<()> {
        self.catalog_clear_art(game_key, shape.name())
    }

    /// The rendered crop of a game's slot: a manual crop matching the chosen picture,
    /// else an automatic crop centred on the game's focus point when set. A crop that
    /// cannot be drawn falls back to the plain picture (`None`) after a warning.
    pub async fn art_crop_file(&self, game_key: &str, shape: ArtShape) -> Result<Option<PathBuf>> {
        let link = self.link(game_key).await?;
        let crop = match link.crop_for(shape).cloned() {
            Some(c) => Some(c),
            None => self.auto_focus_crop(game_key, &link, shape).await,
        };
        let Some(crop) = crop else {
            return Ok(None);
        };
        match cropped_file(&crop, shape).await {
            Ok(path) => Ok(Some(path)),
            Err(e) => {
                warn!("Crop of {} for {game_key} unusable: {e}", shape.name());
                Ok(None)
            }
        }
    }

    async fn auto_focus_crop(
        &self,
        game_key: &str,
        link: &AppLink,
        shape: ArtShape,
    ) -> Option<ArtCrop> {
        let focus = link.focus?;
        slot_aspect(shape)?;
        let url = match link.art_for(shape) {
            Some(u) => u.to_string(),
            None => self.art_url(game_key, shape).await.ok().flatten()?,
        };
        if !is_steamgriddb(&url) {
            return None;
        }
        let path = local_copy(&url).await.ok()?;
        let bytes = tokio::fs::read(&path).await.ok()?;
        auto_focus_crop_from_bytes(&url, &bytes, shape, Some(focus))
    }

    /// Saves the game's Art studio focus point (0..1 each) for automatic crops and hero framing.
    pub async fn set_focus(&self, game_key: &str, x: f32, y: f32) -> Result<AppLink> {
        if !x.is_finite() || !y.is_finite() {
            return Err(ApolloError::Other(
                "Focus coordinates must be finite numbers".into(),
            ));
        }
        self.catalog_set_focus(game_key, Some([x.clamp(0.0, 1.0), y.clamp(0.0, 1.0)]))
    }

    /// Clears the game's focus point, returning automatic framing to centre.
    pub async fn clear_focus(&self, game_key: &str) -> Result<AppLink> {
        self.catalog_set_focus(game_key, None)
    }

    /// Saves the game's logo style ("shadow", "glow", or None/"original" for default).
    pub async fn set_logo_style(&self, game_key: &str, style: Option<String>) -> Result<AppLink> {
        let normalized = normalize_logo_style(style.as_deref())?;
        self.catalog_set_logo_style(game_key, normalized)
    }

    /// What a screen should show for a slot: the cropped image, else a local
    /// copy of the picture, else (download failed) the picture's URL.
    /// Local results are file paths; the URL starts with `https://`.
    pub async fn art_src(&self, game_key: &str, shape: ArtShape) -> Result<Option<String>> {
        let Some(url) = self.art_url(game_key, shape).await? else {
            return Ok(None);
        };
        if let Some(path) = self.art_crop_file(game_key, shape).await? {
            return Ok(Some(path.display().to_string()));
        }
        match local_copy(&url).await {
            Ok(path) => Ok(Some(path.display().to_string())),
            Err(e) => {
                warn!("Using the picture's own URL, no local copy of {url}: {e}");
                Ok(Some(url))
            }
        }
    }

    /// The saved crop of a slot, for the crop step to start from.
    pub async fn art_crop(&self, game_key: &str, shape: ArtShape) -> Result<Option<ArtCrop>> {
        Ok(self.link(game_key).await?.crop_for(shape).cloned())
    }

    /// The game's cropped portrait as PNG bytes, when its portrait crop was
    /// made from `url`: what Apollo's cover is built from instead of the original.
    pub(crate) async fn cropped_portrait(&self, game_key: &str, url: &str) -> Option<Vec<u8>> {
        let crop = self.art_crop(game_key, ArtShape::Portrait).await.ok()??;
        if crop.url != url {
            return None;
        }
        let path = cropped_file(&crop, ArtShape::Portrait).await.ok()?;
        tokio::fs::read(path).await.ok()
    }
}

pub fn normalize_logo_style(style: Option<&str>) -> Result<Option<String>> {
    match style.map(str::trim).filter(|s| !s.is_empty()) {
        None => Ok(None),
        Some(s) if s.eq_ignore_ascii_case("original") || s.eq_ignore_ascii_case("none") => Ok(None),
        Some(s) if s.eq_ignore_ascii_case("shadow") => Ok(Some("shadow".to_string())),
        Some(s) if s.eq_ignore_ascii_case("glow") => Ok(Some("glow".to_string())),
        Some(other) => Err(ApolloError::Other(format!(
            "Unknown logo style '{other}'; use shadow, glow, or original"
        ))),
    }
}

fn auto_focus_crop_from_bytes(
    url: &str,
    bytes: &[u8],
    shape: ArtShape,
    focus: Option<[f32; 2]>,
) -> Option<ArtCrop> {
    let img = crate::safe_fetch::decode_limited(bytes).ok()?;
    auto_crop(url, img.width(), img.height(), shape, focus)
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::Utc;
    use image::{DynamicImage, ImageFormat, RgbImage};
    use kynthos_catalog::{GameRecord, Kind, Source};
    use std::io::Cursor;

    fn service_with_game() -> ApolloService {
        let svc = ApolloService::new();
        let mut r = GameRecord::draft("Witcher 3", Kind::Game, Source::Manual, Utc::now());
        r.keys = vec!["apollo:W3".into()];
        r.streaming.host_app_uuid = Some("W3".into());
        svc.games.lock().insert(&r, Utc::now()).unwrap();
        svc
    }

    #[tokio::test]
    async fn focus_and_logo_style_round_trip_through_catalog() {
        let svc = service_with_game();
        let link = svc.set_focus("apollo:W3", 0.3, 1.5).await.unwrap();
        assert_eq!(link.focus, Some([0.3, 1.0]));
        assert_eq!(svc.link("apollo:W3").await.unwrap().focus, Some([0.3, 1.0]));

        let link = svc
            .set_logo_style("apollo:W3", Some("shadow".into()))
            .await
            .unwrap();
        assert_eq!(link.logo_style.as_deref(), Some("shadow"));

        let link = svc
            .set_logo_style("apollo:W3", Some("original".into()))
            .await
            .unwrap();
        assert_eq!(link.logo_style, None);

        let link = svc.clear_focus("apollo:W3").await.unwrap();
        assert_eq!(link.focus, None);
    }

    #[tokio::test]
    async fn invalid_focus_and_logo_style_are_rejected() {
        let svc = service_with_game();
        assert!(svc.set_focus("apollo:W3", f32::NAN, 0.5).await.is_err());
        assert!(
            svc.set_logo_style("apollo:W3", Some("neon".into()))
                .await
                .is_err()
        );
    }

    fn desktop_service() -> std::sync::Arc<ApolloService> {
        let svc = ApolloService::new();
        let mut r = GameRecord::draft("Windows Desktop", Kind::App, Source::Host, Utc::now());
        r.keys = vec!["apollo:D1".into()];
        r.streaming.host_app_uuid = Some("D1".into());
        r.art = vec![kynthos_catalog::Art {
            shape: "hero".into(),
            chosen: Some("mine.png".into()),
            auto: Some("auto.png".into()),
            crop: None,
        }];
        svc.games.lock().insert(&r, Utc::now()).unwrap();
        std::sync::Arc::new(svc)
    }

    #[tokio::test]
    async fn a_chosen_steamgriddb_id_wins_over_the_name_match() {
        let svc = desktop_service();
        svc.catalog_set_kynthos_fields("D1", None, Some(42))
            .unwrap();
        // No request is made for a chosen id, so the made-up key is never used.
        let sgdb = SteamGridDb::new("unused".into());
        let game = svc
            .sgdb_game_for(&sgdb, "apollo:D1", "Windows Desktop")
            .await
            .unwrap();
        assert_eq!(game.map(|g| g.id), Some(42));

        svc.catalog_set_kynthos_fields("D1", None, Some(0)).unwrap();
        let none = svc
            .sgdb_game_for(&sgdb, "apollo:D1", "Windows Desktop")
            .await
            .unwrap();
        assert!(none.is_none(), "without an id no name match is made");
    }

    #[tokio::test]
    async fn kynthos_fields_save_without_the_host_and_keep_picked_pictures() {
        let svc = desktop_service();
        let patch = crate::apps::AppPatch {
            display_name: Some("  My PC ".into()),
            sgdb_game_id: Some(42),
            ..Default::default()
        };
        let outcome = svc.save_app_edit(Some("D1".into()), patch).await.unwrap();
        assert_eq!(outcome, crate::apps::SaveOutcome::Saved);
        let link = svc.link("apollo:D1").await.unwrap();
        assert_eq!(link.title, "Windows Desktop");
        assert_eq!(link.display_name.as_deref(), Some("My PC"));
        assert_eq!(link.sgdb_game_id, Some(42));
        assert_eq!(link.art["hero"], "mine.png");
        assert!(link.art_auto.is_empty());
        assert_eq!(svc.shown_name("D1", "Windows Desktop"), "My PC");

        svc.catalog_set_kynthos_fields("D1", Some(""), Some(0))
            .unwrap();
        let link = svc.link("apollo:D1").await.unwrap();
        assert_eq!((link.display_name, link.sgdb_game_id), (None, None));
        assert_eq!(svc.shown_name("D1", "Windows Desktop"), "Windows Desktop");
    }

    #[test]
    fn a_desktop_entry_is_never_renamed_on_the_host() {
        let patch = crate::apps::AppPatch {
            name: Some("My PC".into()),
            ..Default::default()
        };
        let desktop = serde_json::json!({"name": "Windows Desktop"});
        assert_eq!(
            crate::apps::keeping_desktop_name(&desktop, &patch).name,
            None
        );
        let game = serde_json::json!({"name": "Desktop Dungeons"});
        assert_eq!(
            crate::apps::keeping_desktop_name(&game, &patch).name,
            patch.name
        );
        assert!(crate::screen_guard::is_desktop("Desktop"));
        assert!(!crate::screen_guard::is_desktop("Desktop Dungeons"));
    }

    #[test]
    fn auto_focus_crop_from_bytes_uses_focus_point() {
        let mut out = Cursor::new(Vec::new());
        DynamicImage::ImageRgb8(RgbImage::new(200, 100))
            .write_to(&mut out, ImageFormat::Png)
            .unwrap();
        let bytes = out.into_inner();
        let crop = auto_focus_crop_from_bytes(
            "https://cdn2.steamgriddb.com/grid/a.png",
            &bytes,
            ArtShape::Square,
            Some([0.75, 0.5]),
        )
        .unwrap();
        assert!((crop.x + crop.w / 2.0 - 0.75).abs() < 1e-5);
    }
}
