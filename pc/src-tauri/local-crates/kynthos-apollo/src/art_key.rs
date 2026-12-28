//! The SteamGridDB key, made easy (round 95): checking a key with one real call before it is
//! saved, checking the saved one, removing it, and filling in art for games that have none.
//! The key is a secret: it is never logged and only ever stored in Credential Manager.

use crate::covers::{ArtShape, SteamGridDb};
use crate::credentials;
use crate::error::ApolloError;
use crate::service::ApolloService;
use crate::steam_art::is_key_shaped;
use tracing::{info, warn};

type Result<T> = std::result::Result<T, ApolloError>;

/// The slots filled in for games without art once a key is saved.
const FILL_SHAPES: [ArtShape; 3] = [ArtShape::Portrait, ArtShape::Landscape, ArtShape::Hero];
/// Any well-known game will do for the one test search.
const TEST_SEARCH: &str = "Portal";

const NOT_A_KEY: &str =
    "That does not look like a key. It is 32 letters and digits, from the Copy button.";
const WRONG_KEY: &str = "SteamGridDB says that key is not right. Copy it again from the key page.";
const OFFLINE: &str = "Could not reach SteamGridDB. Check that this PC is online, then try again.";
const SGDB_TROUBLE: &str = "SteamGridDB had a problem. Try again in a minute.";

/// Trims the text and requires the shape of a key; the plain error otherwise.
pub fn clean_key(text: &str) -> Result<String> {
    let key = text.trim();
    if is_key_shaped(key) {
        Ok(key.to_string())
    } else {
        Err(ApolloError::Other(NOT_A_KEY.into()))
    }
}

/// Plain words for a failed test call. The error is looked at, never printed with the key.
fn explain(e: &ApolloError) -> ApolloError {
    let text = match e {
        ApolloError::Http(401 | 403, _) => WRONG_KEY,
        ApolloError::Network(re) if re.status().is_some() => SGDB_TROUBLE,
        ApolloError::Network(_) => OFFLINE,
        _ => SGDB_TROUBLE,
    };
    ApolloError::Other(text.into())
}

/// One real SteamGridDB search: proves the key works.
async fn prove(key: &str) -> Result<()> {
    SteamGridDb::new(key.to_string())
        .search(TEST_SEARCH)
        .await
        .map(|_| ())
        .map_err(|e| explain(&e))
}

impl ApolloService {
    /// Checks a pasted key (shape, then one SteamGridDB call), saves it in Credential
    /// Manager only if it works, then starts fetching art for games that have none.
    pub async fn save_steamgriddb_key(self: &std::sync::Arc<Self>, text: &str) -> Result<()> {
        let key = clean_key(text)?;
        prove(&key).await?;
        credentials::set_steamgriddb_key(&key)?;
        self.forget_art_misses();
        let svc = self.clone();
        tauri::async_runtime::spawn(async move {
            svc.fill_missing_art().await;
        });
        Ok(())
    }

    /// Checks the saved key with one SteamGridDB call.
    pub async fn check_saved_steamgriddb_key(&self) -> Result<()> {
        let key = credentials::steamgriddb_key()
            .map_err(|_| ApolloError::Other("No key is saved yet.".into()))?;
        prove(&key).await
    }

    /// Deletes the key. Pictures already saved stay.
    pub fn remove_steamgriddb_key(&self) -> Result<()> {
        credentials::set_steamgriddb_key("")?;
        self.forget_art_misses();
        Ok(())
    }

    /// Looks up art for every library game that has none, one at a time, in the background.
    pub async fn fill_missing_art(&self) {
        let records = match self
            .games
            .lock()
            .list(&kynthos_catalog::ListFilter::default())
        {
            Ok(r) => r,
            Err(e) => {
                warn!("Could not list games to fill in art: {e}");
                return;
            }
        };
        let mut filled = 0_u32;
        for rec in records.iter().filter(|r| crate::views::listed(r)) {
            let game_key = self.game_view(rec).game_key;
            for shape in FILL_SHAPES {
                let Ok(link) = self.link(&game_key).await else {
                    break;
                };
                if link.art_for(shape).is_some() {
                    continue;
                }
                if matches!(self.art_url(&game_key, shape).await, Ok(Some(_))) {
                    filled += 1;
                }
            }
        }
        info!("Filled in {filled} pictures after the SteamGridDB key was saved");
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const KEY: &str = "0123456789abcdef0123456789ABCDEF";

    #[test]
    fn clean_key_trims_and_accepts_a_key() {
        assert_eq!(clean_key(&format!("  {KEY}\r\n")).unwrap(), KEY);
    }

    #[test]
    fn clean_key_gives_the_plain_message_for_anything_else() {
        for bad in ["", "short", "0123456789abcdef0123456789ABCDE!", "a b"] {
            let e = clean_key(bad).unwrap_err().to_string();
            assert_eq!(e, NOT_A_KEY);
        }
    }

    #[test]
    fn a_rejected_key_is_explained_in_plain_words() {
        let e = explain(&ApolloError::Http(401, "x".into())).to_string();
        assert_eq!(e, WRONG_KEY);
    }
}
