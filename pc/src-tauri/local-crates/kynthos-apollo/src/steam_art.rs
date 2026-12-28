//! Game art without a SteamGridDB key (round 95): Steam's own pictures, which anyone
//! can fetch from Steam's public CDN. Used for every game whose Steam app id is known
//! while no key is saved. With a key the SteamGridDB path keeps working as before.

use crate::covers::ArtShape;
use std::sync::LazyLock;
use std::time::Duration;
use tracing::warn;

const CDN: &str = "https://cdn.cloudflare.steamstatic.com/steam/apps";
const CHECK_TIMEOUT: Duration = Duration::from_secs(10);
const USER_AGENT: &str = "Kynthos/1 (private game launcher)";
/// A SteamGridDB key is 32 letters and digits.
const KEY_LENGTH: usize = 32;

static HTTP: LazyLock<reqwest::Client> = LazyLock::new(|| {
    reqwest::Client::builder()
        .timeout(CHECK_TIMEOUT)
        .connect_timeout(CHECK_TIMEOUT)
        .user_agent(USER_AGENT)
        .build()
        .expect("static HTTP client")
});

/// Where a game's art comes from right now.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ArtSource {
    /// A key is saved: SteamGridDB, as before.
    SteamGridDb,
    /// No key, but the game's Steam app id is known: Steam's own pictures.
    Steam(u64),
    /// No key and not a known Steam game: no art.
    Nothing,
}

/// The no-key decision: a saved key always means SteamGridDB.
pub fn art_source(key_saved: bool, steam_app_id: Option<u64>) -> ArtSource {
    match (key_saved, steam_app_id) {
        (true, _) => ArtSource::SteamGridDb,
        (false, Some(id)) => ArtSource::Steam(id),
        (false, None) => ArtSource::Nothing,
    }
}

/// True for exactly 32 ASCII letters and digits, nothing else (no spaces, no trimming).
pub fn is_key_shaped(text: &str) -> bool {
    text.len() == KEY_LENGTH && text.bytes().all(|b| b.is_ascii_alphanumeric())
}

/// Steam's pictures for a slot, best first. Square art does not exist on Steam; the
/// 22:31 galaxy slot uses the portrait cover.
pub fn steam_art_urls(app_id: u64, shape: ArtShape) -> Vec<String> {
    let names: &[&str] = match shape {
        ArtShape::Portrait | ArtShape::Galaxy => &["library_600x900_2x.jpg", "library_600x900.jpg"],
        ArtShape::Landscape => &["header.jpg"],
        ArtShape::Hero => &["library_hero.jpg"],
        ArtShape::Logo => &["logo.png"],
        ArtShape::Square => &[],
    };
    names
        .iter()
        .map(|name| format!("{CDN}/{app_id}/{name}"))
        .collect()
}

/// True when a reply is a 200 with an image content type.
pub(crate) fn is_image_reply(status: u16, content_type: Option<&str>) -> bool {
    status == 200
        && content_type.is_some_and(|c| c.trim().to_ascii_lowercase().starts_with("image/"))
}

async fn answers_with_image(url: &str) -> bool {
    match HTTP.head(url).send().await {
        Ok(resp) => {
            let kind = resp
                .headers()
                .get(reqwest::header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok());
            is_image_reply(resp.status().as_u16(), kind)
        }
        Err(e) => {
            warn!("Could not check Steam art {url}: {e}");
            false
        }
    }
}

/// The first of Steam's pictures for the slot that really answers with an image.
pub async fn verified_url(app_id: u64, shape: ArtShape) -> Option<String> {
    for url in steam_art_urls(app_id, shape) {
        if answers_with_image(&url).await {
            return Some(url);
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn portrait_prefers_the_2x_cover_then_the_plain_one() {
        let urls = steam_art_urls(1245620, ArtShape::Portrait);
        assert_eq!(
            urls,
            vec![
                "https://cdn.cloudflare.steamstatic.com/steam/apps/1245620/library_600x900_2x.jpg",
                "https://cdn.cloudflare.steamstatic.com/steam/apps/1245620/library_600x900.jpg",
            ]
        );
    }

    #[test]
    fn other_slots_use_header_hero_and_logo() {
        let one = |shape| steam_art_urls(7, shape);
        assert!(one(ArtShape::Landscape)[0].ends_with("/7/header.jpg"));
        assert!(one(ArtShape::Hero)[0].ends_with("/7/library_hero.jpg"));
        assert!(one(ArtShape::Logo)[0].ends_with("/7/logo.png"));
        assert_eq!(one(ArtShape::Galaxy), one(ArtShape::Portrait));
    }

    #[test]
    fn square_has_no_steam_picture() {
        assert!(steam_art_urls(7, ArtShape::Square).is_empty());
    }

    #[test]
    fn key_shape_is_32_letters_and_digits() {
        assert!(is_key_shaped("0123456789abcdef0123456789ABCDEF"));
        assert!(!is_key_shaped("0123456789abcdef0123456789ABCDE"));
        assert!(!is_key_shaped("0123456789abcdef0123456789ABCDEFG"));
        assert!(!is_key_shaped("0123456789abcdef0123456789ABCDE-"));
        assert!(!is_key_shaped(" 123456789abcdef0123456789ABCDEF"));
        assert!(!is_key_shaped("0123456789abcdef0123456789ABCDE\u{e9}"));
        assert!(!is_key_shaped(""));
    }

    #[test]
    fn a_saved_key_always_means_steamgriddb() {
        assert_eq!(art_source(true, Some(5)), ArtSource::SteamGridDb);
        assert_eq!(art_source(true, None), ArtSource::SteamGridDb);
    }

    #[test]
    fn no_key_uses_steam_only_when_the_app_id_is_known() {
        assert_eq!(art_source(false, Some(5)), ArtSource::Steam(5));
        assert_eq!(art_source(false, None), ArtSource::Nothing);
    }

    #[test]
    fn only_a_200_image_counts() {
        assert!(is_image_reply(200, Some("image/jpeg")));
        assert!(is_image_reply(200, Some("IMAGE/PNG")));
        assert!(!is_image_reply(404, Some("image/jpeg")));
        assert!(!is_image_reply(200, Some("text/html")));
        assert!(!is_image_reply(200, None));
    }
}
