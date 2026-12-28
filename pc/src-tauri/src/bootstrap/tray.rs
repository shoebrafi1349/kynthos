use std::sync::atomic::{AtomicBool, Ordering};
use tauri::Result as TauriResult;
use tauri::menu::{Menu, MenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{App, AppHandle, Manager};
use tracing::info;

/// The tray icon's id, so its icon can follow the theme (kynthos.rs).
pub const TRAY_ID: &str = "kynthos";

/// Global flag to signal intentional quit (bypasses hide-to-tray behavior)
pub static QUITTING: AtomicBool = AtomicBool::new(false);

/// How long a normal exit may take before the process is ended anyway.
const EXIT_WATCHDOG: std::time::Duration = std::time::Duration::from_secs(10);

fn spawn_exit_watchdog() {
    std::thread::spawn(|| {
        std::thread::sleep(EXIT_WATCHDOG);
        info!("Exit took too long, ending the process");
        std::process::exit(0);
    });
}

/// The app handle `quit_now` exits through (set once the tray is built).
static APP: std::sync::OnceLock<tauri::AppHandle> = std::sync::OnceLock::new();
/// Whether a quit already started (so the watchdog is started once).
static QUIT_STARTED: AtomicBool = AtomicBool::new(false);

/// The one way to quit: sets `QUITTING` (so `ExitRequested` is not prevented), starts the exit
/// watchdog once, then asks Tauri to exit. `RunEvent::Exit` (setup.rs) then saves the download
/// jobs and shuts librqbit down. Without an app handle (before setup) it ends the process.
pub fn quit_now() {
    QUITTING.store(true, Ordering::Release);
    if !QUIT_STARTED.swap(true, Ordering::AcqRel) {
        spawn_exit_watchdog();
    }
    match APP.get() {
        Some(app) => app.exit(0),
        None => std::process::exit(0),
    }
}

/// Shows the main window and brings it to the front (left click and "Open Kynthos").
fn show_main(app: &AppHandle) {
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.show();
        let _ = win.unminimize();
        let _ = win.set_focus();
    }
}

/// Alt+F4 and "Close window" on the taskbar do what the app's own X does. Left alone they would
/// destroy the window while the app keeps running, and the tray would have nothing to open.
pub fn close_main(app: &AppHandle) {
    if !kynthos_config::settings::commands::get_gamehub_settings().close_to_tray {
        quit_now();
    } else if let Some(win) = app.get_webview_window("main") {
        let _ = win.hide();
    }
}

pub fn setup_tray(app: &App) -> TauriResult<()> {
    let _ = APP.set(app.handle().clone());
    let quit_i = MenuItem::with_id(app, "quit", "Quit Kynthos", true, None::<&str>)?;
    let show_app_i = MenuItem::with_id(app, "show_app", "Open Kynthos", true, None::<&str>)?;
    let hide_app_i = MenuItem::with_id(app, "hide_app", "Hide Kynthos", true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&show_app_i, &hide_app_i, &quit_i])?;

    TrayIconBuilder::with_id(TRAY_ID)
        .icon(app.default_window_icon().unwrap().clone())
        .tooltip("Kynthos")
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_tray_icon_event(|tray, event| {
            // One click sends a press and a release: act on the release only.
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                show_main(tray.app_handle());
            }
        })
        .on_menu_event(|app, event| match event.id.as_ref() {
            "quit" => {
                // A watchdog ends the process if a step hangs.
                info!("quit menu item clicked... shutting down...");
                quit_now();
            }
            "show_app" => {
                info!("show_app menu item clicked");
                show_main(app);
            }
            "hide_app" => {
                info!("hide_app menu item clicked");
                if let Some(win) = app.get_webview_window("main")
                    && win.is_visible().unwrap_or(false)
                {
                    let _ = win.hide();
                }
            }
            _ => {
                info!("unhandled tray menu id: {}", event.id.0);
            }
        })
        .build(app)?;

    Ok(())
}
