use crate::about::*;
use crate::bootstrap::hooks::shutdown_hook;
use crate::clipboard_key::*;
use crate::finder::*;
use crate::game_info::*;
use crate::kynthos::*;
use crate::library_tools::*;
use crate::problem_report::*;
use crate::utils::*;
use lru::LruCache;
use std::{num::NonZeroUsize, sync::Arc};
use tauri::{Emitter, Manager, async_runtime::spawn};
use tokio::sync::Mutex;
use tracing::{error, info};

pub async fn start_app() -> anyhow::Result<()> {
    info!("start_app: starting");

    #[cfg(debug_assertions)]
    {
        use specta_typescript::Typescript;
        use tauri_helper::specta_collect_commands;

        let specta_builder =
            tauri_specta::Builder::<tauri::Wry>::new().commands(specta_collect_commands!());

        let path = "../src/bindings.ts";
        specta_builder
            .export(
                Typescript::default()
                    .bigint(specta_typescript::BigIntExportBehavior::Number)
                    .formatter(|path| {
                        eprintln!(
                            "format: {:?}",
                            std::process::Command::new(if cfg!(windows) {
                                "npx.cmd"
                            } else {
                                "npx"
                            })
                            .arg("eslint")
                            .arg("--fix")
                            .arg(path)
                            .status()
                        );
                        Ok(())
                    }),
                path,
            )
            .expect("Failed to export TS bindings");
    }

    // Started at sign-in: no splash and no window, just the tray icon.
    let start_hidden =
        crate::bootstrap::autostart::has_arg(crate::bootstrap::autostart::HIDDEN_ARG);

    let image_cache = Arc::new(Mutex::new(LruCache::<String, Vec<String>>::new(
        NonZeroUsize::new(30).unwrap(),
    )));

    // CRITICAL: single-instance plugin MUST be the FIRST plugin registered.
    // Otherwise it may not work reliably on Windows.
    let builder = tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, args, cwd| {
            info!(
                "Single instance: Another instance attempted with args={:?} cwd={:?}",
                args, cwd
            );

            // Focus logic must be tolerant to hidden or partially initialized windows.
            if let Some(main) = app.get_webview_window("main") {
                info!("Single instance: Focusing main window");
                let _ = main.show();
                let _ = main.unminimize();
                let _ = main.set_focus();
            } else if let Some(splash) = app.get_webview_window("splashscreen") {
                info!("Single instance: Focusing splashscreen");
                let _ = splash.show();
                let _ = splash.unminimize();
                let _ = splash.set_focus();
            } else {
                info!("Single instance: No windows found to focus");
            }
        }))
        // Register remaining plugins after single-instance
        .plugin(tauri_plugin_store::Builder::new().build())
        .plugin(tauri_plugin_process::init());

    let app = builder
        .setup({
            let image_cache = image_cache;

            move |app| {
                let app_handle = app.handle().clone();

                // Initialize state here to ensure it only runs on the primary instance.
                app.manage(image_cache);

                // The game catalog, the one-way host sync and the launcher (bootstrap/catalog.rs).
                let apollo = crate::bootstrap::catalog::start(&app_handle);
                // Stream history for Continue playing, playtime and the TV, and
                // `session::changed` for devices.
                spawn(apollo.run_history(app_handle.clone()));

                shutdown_hook(app_handle.clone());
                crate::bootstrap::memory::spawn_memory_watcher(app_handle.clone());

                if start_hidden {
                    if let Some(splash) = app.get_webview_window("splashscreen") {
                        let _ = splash.close();
                    }
                    info!("Started hidden; open Kynthos from the tray");
                }
                std::thread::spawn(crate::bootstrap::autostart::ensure_logon_task);
                crate::bootstrap::housekeeping::spawn();
                // Family edition crates start themselves here; later packages edit only their crate.
                kynthos_setup::init(app_handle.clone());
                kynthos_health::init(app_handle.clone());

                for create_fn in [
                    kynthos_config::settings::creation::create_installation_settings_file,
                    kynthos_config::settings::creation::create_gamehub_settings_file,
                    kynthos_config::settings::creation::create_image_cache_file,
                ] {
                    if let Err(err) = create_fn() {
                        error!("Error creating settings: {:#?}", err);
                    }
                }

                // The phone and TV API.
                app.manage(kynthos_remote::start(app_handle.clone()));

                // Nothing to scrape or index any more: show the window right away.
                if let Some(splash) = app_handle.get_window("splashscreen") {
                    let _ = splash.close();
                }
                if let Some(main) = app_handle.get_window("main") {
                    if !start_hidden {
                        let _ = main.show();
                    }
                    let _ = main.emit("backend-ready", ());
                }

                if let Err(e) = crate::bootstrap::tray::setup_tray(app) {
                    error!("Tray setup failed: {:#?}", e);
                }

                Ok(())
            }
        })
        .plugin(tauri_plugin_fs::init())
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_shell::init())
        .plugin(tauri_plugin_notification::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .invoke_handler(tauri_helper::tauri_collect_commands!());

    let mut context = tauri::generate_context!();
    if kynthos_paths::app_id() != kynthos_paths::APP_ID {
        // The data could not be moved: the webview, the lock and $APPDATA follow the old id too.
        context.config_mut().identifier = kynthos_paths::app_id().into();
    }
    let app = app.build(context)?;

    app.run(|app_handle, event| {
        match event {
            tauri::RunEvent::ExitRequested { api, .. } => {
                // Tray-based UX requires suppressing implicit exits unless explicitly quitting.
                if crate::bootstrap::tray::QUITTING.load(std::sync::atomic::Ordering::Acquire) {
                    return;
                }

                if let Some(main) = app_handle.get_webview_window("main") {
                    let _ = main.hide();
                }
                api.prevent_exit();
            }
            tauri::RunEvent::WindowEvent {
                label,
                event: tauri::WindowEvent::CloseRequested { api, .. },
                ..
            } if label == "main" => {
                if !crate::bootstrap::tray::QUITTING.load(std::sync::atomic::Ordering::Acquire) {
                    api.prevent_close();
                    crate::bootstrap::tray::close_main(app_handle);
                }
            }
            tauri::RunEvent::Exit => {
                info!("RunEvent::Exit - shutting down");
                kynthos_remote::shutdown_lights();
                info!("Subsystems shut down, process exiting");
            }
            _ => {}
        }
    });

    Ok(())
}
