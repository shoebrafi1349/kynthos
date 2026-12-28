//! Commands of the Kynthos redesign that belong to the app itself rather than a
//! crate: the theme icon of the window and tray, and the start-up task status.

use crate::bootstrap::autostart::StartupStatus;
use crate::bootstrap::tray::TRAY_ID;
use specta::specta;
use tauri::image::Image;
use tauri::{AppHandle, Manager};
use tracing::warn;

/// One colour pair's icon in the four designs: the controller has the plain name.
macro_rules! theme_icons {
    ($($key:literal),+ $(,)?) => {
        [$(
            ($key, include_bytes!(concat!("../../src/assets/themes/kynthos-", $key, ".png"))),
            (concat!($key, "-blocks"), include_bytes!(concat!("../../src/assets/themes/kynthos-", $key, "-blocks.png"))),
            (concat!($key, "-valley"), include_bytes!(concat!("../../src/assets/themes/kynthos-", $key, "-valley.png"))),
            (concat!($key, "-world"), include_bytes!(concat!("../../src/assets/themes/kynthos-", $key, "-world.png"))),
        )+]
    };
}

/// Eight colour pairs in four designs, Gold and ice first (the desktop shortcut's and
/// the one for colours of your own).
const THEME_ICONS: [(&str, &[u8]); 32] = theme_icons!(
    "ice", "violet", "mint", "ember", "rose", "gold", "crimson", "mono",
);

/// The icon bytes for a name ("ice", "mint-valley"...); anything else gets the first one.
pub fn theme_icon_png(theme: &str) -> &'static [u8] {
    let key = theme.trim().to_ascii_lowercase();
    THEME_ICONS
        .iter()
        .find(|(k, _)| *k == key)
        .map_or(THEME_ICONS[0].1, |(_, png)| *png)
}

fn decode(png: &[u8]) -> Result<Image<'static>, String> {
    let rgba = image::load_from_memory(png)
        .map_err(|e| format!("Theme icon: {e}"))?
        .to_rgba8();
    let (w, h) = rgba.dimensions();
    Ok(Image::new_owned(rgba.into_raw(), w, h))
}

/// Puts the theme's icon on the main window and the tray icon. The desktop
/// shortcut and the installer keep Ice.
#[tauri::command]
#[specta]
pub fn kynthos_set_theme_icon(app: AppHandle, theme: String) -> Result<(), String> {
    let icon = decode(theme_icon_png(&theme))?;
    if let Some(win) = app.get_webview_window("main")
        && let Err(e) = win.set_icon(icon.clone())
    {
        warn!("Window icon for {theme}: {e}");
    }
    if let Some(tray) = app.tray_by_id(TRAY_ID) {
        tray.set_icon(Some(icon)).map_err(|e| e.to_string())?;
    }
    Ok(())
}

/// Whether Kynthos starts with Windows, for Settings > Start-up.
#[tauri::command]
#[specta]
pub async fn kynthos_startup_status() -> StartupStatus {
    tokio::task::spawn_blocking(crate::bootstrap::autostart::startup_status)
        .await
        .unwrap_or_else(|_| crate::bootstrap::autostart::startup_status_unknown())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_theme_has_its_own_icon() {
        for (key, _) in THEME_ICONS {
            assert!(decode(theme_icon_png(key)).is_ok());
        }
        assert_ne!(theme_icon_png("violet"), theme_icon_png("ice"));
    }

    #[test]
    fn unknown_and_custom_colours_use_ice() {
        assert_eq!(theme_icon_png("custom"), theme_icon_png("ice"));
        assert_ne!(theme_icon_png("mint-valley"), theme_icon_png("mint"));
        assert_eq!(theme_icon_png(" Mint "), theme_icon_png("mint"));
    }
}
