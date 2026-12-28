//! `read_clipboard_key`: the one place Kynthos reads the clipboard (round 95). The page asks only
//! while the "paste your SteamGridDB key" steps are open, right after the window regains focus.
//! Anything that is not exactly a 32-letter-and-digit key is dropped here and never reaches
//! the page, so ordinary copied text stays on this side.

use kynthos_apollo::steam_art::is_key_shaped;
use specta::specta;

/// The key-shaped text on the clipboard, or `None` (empty, not text, or not a key).
fn key_from(text: Option<String>) -> Option<String> {
    text.map(|t| t.trim().to_string())
        .filter(|t| is_key_shaped(t))
}

#[tauri::command]
#[specta]
pub async fn read_clipboard_key() -> Option<String> {
    #[cfg(windows)]
    {
        key_from(clipboard_win::get_clipboard_string().ok())
    }
    #[cfg(not(windows))]
    {
        key_from(None)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const KEY: &str = "0123456789abcdef0123456789ABCDEF";

    #[test]
    fn only_a_key_gets_through() {
        assert_eq!(key_from(Some(format!(" {KEY}\r\n"))), Some(KEY.to_string()));
        assert_eq!(key_from(Some("my password is hunter2".into())), None);
        assert_eq!(key_from(None), None);
    }
}
