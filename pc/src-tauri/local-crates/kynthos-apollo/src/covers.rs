//! SteamGridDB cover search, and fitting any image to Apollo's box-art size.

use crate::error::ApolloError;
use image::{DynamicImage, ImageFormat, imageops::FilterType};
use serde::{Deserialize, Serialize};
use specta::Type;
use std::io::Cursor;

/// Host and client box art is 3:4; existing covers on this machine are 528x704.
pub const COVER_WIDTH: u32 = 528;
pub const COVER_HEIGHT: u32 = 704;

const SGDB_API: &str = "https://www.steamgriddb.com/api/v2";

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
pub struct SgdbGame {
    pub id: u64,
    pub name: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, Type)]
pub struct CoverCandidate {
    pub url: String,
    pub thumb: String,
    pub width: u32,
    pub height: u32,
}

#[derive(Deserialize)]
struct SgdbResponse<T> {
    #[serde(default = "Vec::new")]
    data: Vec<T>,
}

/// The art shapes Kynthos shows: widgets and TV rows each pick the one that
/// fits (portrait 2:3 and galaxy 22:31 for the 2x4 widget, square 4x4,
/// landscape 4x2 and TV rows, hero backdrops, logos drawn over a hero).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Type)]
#[serde(rename_all = "lowercase")]
pub enum ArtShape {
    Portrait,
    Galaxy,
    Square,
    Landscape,
    Hero,
    Logo,
}

impl ArtShape {
    pub const ALL: [Self; 6] = [
        Self::Portrait,
        Self::Galaxy,
        Self::Square,
        Self::Landscape,
        Self::Hero,
        Self::Logo,
    ];

    pub fn name(self) -> &'static str {
        match self {
            Self::Portrait => "portrait",
            Self::Galaxy => "galaxy",
            Self::Square => "square",
            Self::Landscape => "landscape",
            Self::Hero => "hero",
            Self::Logo => "logo",
        }
    }

    pub fn parse(s: &str) -> Option<Self> {
        Self::ALL.into_iter().find(|shape| shape.name() == s)
    }

    /// SteamGridDB grid sizes for this shape, or `None` for heroes and logos,
    /// which are not grids and take any size.
    pub fn grid_dimensions(self) -> Option<&'static str> {
        match self {
            Self::Portrait => Some("600x900"),
            // Galaxy 2.0 grids, 22:31.
            Self::Galaxy => Some("660x930,342x482"),
            Self::Square => Some("1024x1024,512x512"),
            Self::Landscape => Some("920x430,460x215"),
            Self::Hero | Self::Logo => None,
        }
    }

    /// SteamGridDB endpoint for this shape.
    pub fn sgdb_path(self, game_id: u64) -> String {
        const FILTER: &str = "types=static&nsfw=false";
        match (self, self.grid_dimensions()) {
            (_, Some(dims)) => format!("/grids/game/{game_id}?dimensions={dims}&{FILTER}"),
            (Self::Hero, None) => format!("/heroes/game/{game_id}?{FILTER}"),
            (_, None) => format!("/logos/game/{game_id}?{FILTER}"),
        }
    }
}

/// No cover or hero is anywhere near this large.
const MAX_DOWNLOAD_BYTES: usize = 20 * 1024 * 1024;
const DOWNLOAD_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(40);
const DOWNLOAD_USER_AGENT: &str = "Kynthos";

pub struct SteamGridDb {
    http: reqwest::Client,
    key: String,
}

impl SteamGridDb {
    pub fn new(key: String) -> Self {
        Self {
            http: reqwest::Client::new(),
            key,
        }
    }

    async fn get<T: for<'de> Deserialize<'de>>(&self, path: &str) -> Result<Vec<T>, ApolloError> {
        let resp = self
            .http
            .get(format!("{SGDB_API}{path}"))
            .bearer_auth(&self.key)
            .send()
            .await?;
        if resp.status() == reqwest::StatusCode::UNAUTHORIZED {
            return Err(ApolloError::Http(
                401,
                "SteamGridDB rejected the API key".into(),
            ));
        }
        let resp = resp.error_for_status()?;
        Ok(resp.json::<SgdbResponse<T>>().await?.data)
    }

    /// SteamGridDB's game for a Steam app id (`/games/steam/{id}`); `None` when
    /// SteamGridDB does not know it.
    pub async fn by_steam_id(&self, steam_app_id: u64) -> Result<Option<SgdbGame>, ApolloError> {
        let resp = self
            .http
            .get(format!("{SGDB_API}/games/steam/{steam_app_id}"))
            .bearer_auth(&self.key)
            .send()
            .await?;
        match resp.status() {
            reqwest::StatusCode::NOT_FOUND => return Ok(None),
            reqwest::StatusCode::UNAUTHORIZED => {
                return Err(ApolloError::Http(
                    401,
                    "SteamGridDB rejected the API key".into(),
                ));
            }
            _ => {}
        }
        let body = resp.error_for_status()?.text().await?;
        Ok(parse_game_reply(&body))
    }

    /// The game to take art from: the Steam id's game when `steam_app_id` is
    /// known and SteamGridDB has it, else the top title-search result. A failed
    /// id lookup falls back to the title search rather than failing the art.
    pub async fn find_game(
        &self,
        steam_app_id: Option<u64>,
        title: &str,
    ) -> Result<Option<SgdbGame>, ApolloError> {
        let by_id = match steam_app_id {
            Some(id) => self.by_steam_id(id).await.unwrap_or_else(|e| {
                tracing::warn!("SteamGridDB lookup of Steam app {id}: {e}");
                None
            }),
            None => None,
        };
        if by_id.is_some() {
            return Ok(pick_game(by_id, Vec::new()));
        }
        Ok(pick_game(None, self.search(title).await?))
    }

    pub async fn search(&self, title: &str) -> Result<Vec<SgdbGame>, ApolloError> {
        let term = clean_title(title);
        let encoded: String = url_encode(&term);
        self.get(&format!("/search/autocomplete/{encoded}")).await
    }

    /// Portrait grids (600x900 / 342x482 / 660x930), best-scored first.
    pub async fn covers(&self, game_id: u64) -> Result<Vec<CoverCandidate>, ApolloError> {
        self.get(&format!(
            "/grids/game/{game_id}?dimensions=600x900,342x482,660x930&types=static&nsfw=false"
        ))
        .await
    }

    /// Art of one shape, best-scored first.
    pub async fn art(
        &self,
        game_id: u64,
        shape: ArtShape,
    ) -> Result<Vec<CoverCandidate>, ApolloError> {
        self.get(&shape.sgdb_path(game_id)).await
    }

    pub async fn download(&self, url: &str) -> Result<Vec<u8>, ApolloError> {
        download_picture(url).await
    }
}

/// A picture from any public https address, with the checked download (the address may come
/// from a device, so it is never fetched with a plain client).
pub async fn download_picture(url: &str) -> Result<Vec<u8>, ApolloError> {
    crate::safe_fetch::download(
        url,
        MAX_DOWNLOAD_BYTES,
        DOWNLOAD_TIMEOUT,
        DOWNLOAD_USER_AGENT,
    )
    .await
    .map_err(|e| ApolloError::Other(e.to_string()))
}

/// The `data` object of a `/games/...` reply: `{"success":true,"data":{"id":..,"name":..}}`.
fn parse_game_reply(body: &str) -> Option<SgdbGame> {
    #[derive(Deserialize)]
    struct Reply {
        data: Option<SgdbGame>,
    }
    serde_json::from_str::<Reply>(body).ok()?.data
}

/// A game found by Steam id always beats the name search, whose top result
/// can be a different game with the same name (God of War 2005 for 2018).
pub fn pick_game(by_id: Option<SgdbGame>, search: Vec<SgdbGame>) -> Option<SgdbGame> {
    by_id.or_else(|| search.into_iter().next())
}

/// repack titles carry version and edition noise ("Game - v1.2 + 5 DLCs").
pub fn clean_title(title: &str) -> String {
    let cut = [" - v", " v1", " v2", " – ", " + ", ", v", " (", " Build "]
        .iter()
        .filter_map(|p| title.find(p))
        .min()
        .unwrap_or(title.len());
    title[..cut]
        .trim()
        .trim_end_matches([',', '-', ':'])
        .trim()
        .to_string()
}

fn url_encode(s: &str) -> String {
    s.bytes()
        .map(|b| match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                (b as char).to_string()
            }
            _ => format!("%{b:02X}"),
        })
        .collect()
}

/// Centre-crops to 3:4 and resizes to 528x704 PNG.
pub fn fit_cover(bytes: &[u8]) -> Result<Vec<u8>, ApolloError> {
    let img = crate::safe_fetch::decode_limited(bytes).map_err(ApolloError::Image)?;
    let fitted = crop_to_ratio(img).resize_exact(COVER_WIDTH, COVER_HEIGHT, FilterType::Lanczos3);
    let mut out = Cursor::new(Vec::new());
    fitted
        .write_to(&mut out, ImageFormat::Png)
        .map_err(|e| ApolloError::Image(e.to_string()))?;
    Ok(out.into_inner())
}

fn crop_to_ratio(img: DynamicImage) -> DynamicImage {
    let (w, h) = (img.width() as u64, img.height() as u64);
    let (rw, rh) = (COVER_WIDTH as u64, COVER_HEIGHT as u64);
    if w * rh > h * rw {
        let new_w = h * rw / rh;
        img.crop_imm(((w - new_w) / 2) as u32, 0, new_w as u32, h as u32)
    } else {
        let new_h = w * rh / rw;
        img.crop_imm(0, ((h - new_h) / 2) as u32, w as u32, new_h as u32)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::RgbImage;

    fn png(w: u32, h: u32) -> Vec<u8> {
        let mut out = Cursor::new(Vec::new());
        DynamicImage::ImageRgb8(RgbImage::new(w, h))
            .write_to(&mut out, ImageFormat::Png)
            .unwrap();
        out.into_inner()
    }

    #[test]
    fn any_shape_becomes_528x704() {
        for (w, h) in [(600, 900), (1920, 1080), (528, 704), (100, 100)] {
            let out = image::load_from_memory(&fit_cover(&png(w, h)).unwrap()).unwrap();
            assert_eq!(
                (out.width(), out.height()),
                (COVER_WIDTH, COVER_HEIGHT),
                "{w}x{h}"
            );
        }
    }

    #[test]
    fn crop_keeps_3_to_4() {
        let c = crop_to_ratio(DynamicImage::ImageRgb8(RgbImage::new(600, 900)));
        assert_eq!((c.width(), c.height()), (600, 800));
        let c = crop_to_ratio(DynamicImage::ImageRgb8(RgbImage::new(1600, 900)));
        assert_eq!((c.width(), c.height()), (675, 900));
    }

    #[test]
    fn clean_title_drops_repack_noise() {
        assert_eq!(clean_title("Elden Ring - v1.12 + 3 DLCs"), "Elden Ring");
        assert_eq!(
            clean_title("Sekiro: Shadows Die Twice v1.06"),
            "Sekiro: Shadows Die Twice"
        );
        assert_eq!(clean_title("Witcher 3 (Complete Edition)"), "Witcher 3");
        assert_eq!(clean_title("Hades"), "Hades");
    }

    fn game(id: u64, name: &str) -> SgdbGame {
        SgdbGame {
            id,
            name: name.into(),
        }
    }

    #[test]
    fn a_game_found_by_steam_id_beats_the_name_search() {
        let search = vec![game(1, "God of War (2005)"), game(2, "God of War")];
        assert_eq!(
            pick_game(Some(game(2, "God of War")), search.clone()).map(|g| g.id),
            Some(2)
        );
        assert_eq!(pick_game(None, search).map(|g| g.id), Some(1));
        assert!(pick_game(None, Vec::new()).is_none());
    }

    #[test]
    fn the_games_reply_is_read_and_a_miss_is_none() {
        let found = r#"{"success":true,"data":{"id":5254,"name":"God of War","verified":true}}"#;
        assert_eq!(parse_game_reply(found).map(|g| g.id), Some(5254));
        assert!(parse_game_reply(r#"{"success":false,"errors":["Game not found"]}"#).is_none());
        assert!(parse_game_reply("nope").is_none());
    }

    #[test]
    fn url_encode_escapes_spaces_and_symbols() {
        assert_eq!(url_encode("Elden Ring: DLC"), "Elden%20Ring%3A%20DLC");
    }

    #[test]
    fn shapes_parse_by_name_and_back() {
        for shape in ArtShape::ALL {
            assert_eq!(ArtShape::parse(shape.name()), Some(shape));
        }
        assert_eq!(ArtShape::parse("galaxy"), Some(ArtShape::Galaxy));
        assert_eq!(ArtShape::parse("Portrait"), None);
        assert_eq!(ArtShape::parse("poster"), None);
    }

    #[test]
    fn galaxy_grids_are_split_out_of_portrait() {
        assert_eq!(
            ArtShape::Portrait.sgdb_path(7),
            "/grids/game/7?dimensions=600x900&types=static&nsfw=false"
        );
        assert_eq!(
            ArtShape::Galaxy.sgdb_path(7),
            "/grids/game/7?dimensions=660x930,342x482&types=static&nsfw=false"
        );
        assert_eq!(
            ArtShape::Square.sgdb_path(7),
            "/grids/game/7?dimensions=1024x1024,512x512&types=static&nsfw=false"
        );
        assert_eq!(
            ArtShape::Landscape.sgdb_path(7),
            "/grids/game/7?dimensions=920x430,460x215&types=static&nsfw=false"
        );
        assert_eq!(
            ArtShape::Hero.sgdb_path(7),
            "/heroes/game/7?types=static&nsfw=false"
        );
        assert_eq!(
            ArtShape::Logo.sgdb_path(7),
            "/logos/game/7?types=static&nsfw=false"
        );
    }

    #[test]
    fn invalid_image_is_an_error() {
        assert!(fit_cover(b"not an image").is_err());
    }
}
