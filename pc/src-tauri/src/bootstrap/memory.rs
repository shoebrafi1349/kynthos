//! Lets WebView2 release memory while Fit sits hidden in the tray (it usually
//! does during long downloads), and restores normal behaviour when shown.

use std::time::Duration;
use tauri::{AppHandle, Manager};
use tracing::info;

const CHECK_EVERY: Duration = Duration::from_secs(15);

#[cfg(windows)]
fn set_low_memory(window: &tauri::WebviewWindow, low: bool) {
    use webview2_com::Microsoft::Web::WebView2::Win32::{
        COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW, COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_NORMAL,
        ICoreWebView2_19,
    };
    use windows_core::Interface;

    let _ = window.with_webview(move |webview| unsafe {
        let Ok(core) = webview.controller().CoreWebView2() else {
            return;
        };
        if let Ok(core19) = core.cast::<ICoreWebView2_19>() {
            let level = if low {
                COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW
            } else {
                COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_NORMAL
            };
            let _ = core19.SetMemoryUsageTargetLevel(level);
        }
    });
}

#[cfg(not(windows))]
fn set_low_memory(_: &tauri::WebviewWindow, _: bool) {}

/// Watches the main window and switches WebView2's memory target on changes.
pub fn spawn_memory_watcher(app: AppHandle) {
    tauri::async_runtime::spawn(async move {
        let mut low = false;
        loop {
            tokio::time::sleep(CHECK_EVERY).await;
            let Some(main) = app.get_webview_window("main") else {
                continue;
            };
            let hidden = !main.is_visible().unwrap_or(true) || main.is_minimized().unwrap_or(false);
            if hidden != low {
                low = hidden;
                info!(
                    "WebView2 memory target: {}",
                    if low { "low" } else { "normal" }
                );
                set_low_memory(&main, low);
            }
        }
    });
}
