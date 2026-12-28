use tauri::AppHandle;
use tracing::info;

pub fn shutdown_hook(_app_handle: AppHandle) {
    tokio::spawn(async move {
        let _ = tokio::signal::ctrl_c().await;
        info!("Ctrl-C received: quitting");
        crate::bootstrap::tray::quit_now();
    });
}
