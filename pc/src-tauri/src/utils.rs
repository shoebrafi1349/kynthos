use specta::specta;
use tauri::{AppHandle, Manager};
use tracing::info;

#[tauri::command]
#[specta]
pub fn open_devtools(app: AppHandle) {
    let webview_window = app.get_webview_window("main").unwrap();
    webview_window.open_devtools();
}

#[tauri::command]
#[specta]
pub fn quit_app() {
    info!("quit_app called - quitting through the shared quit path");
    crate::bootstrap::tray::quit_now();
}
