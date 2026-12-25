mod commands;
mod config;
mod credentials;
mod diagnostics;
mod engine;
mod navigation;
mod python_env;

use commands::AppState;
use config::load_config;
use engine::EngineManager;
use std::sync::{Arc, Mutex};
use tauri::menu::{Menu, MenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::webview::WebviewBuilder;
use tauri::{
    AppHandle, Emitter, LogicalPosition, LogicalSize, Manager, WebviewUrl, WindowBuilder,
    WindowEvent,
};

const TOPBAR_HEIGHT: f64 = 44.0;
const SIDEBAR_EXPANDED_WIDTH: f64 = 184.0;
const SIDEBAR_COLLAPSED_WIDTH: f64 = 52.0;

pub fn layout_webviews(app: &AppHandle, overlay_open: bool, sidebar_collapsed: bool) {
    let Some(window) = app.get_window("main") else {
        return;
    };
    let Ok(phys_size) = window.inner_size() else {
        return;
    };
    let scale = window.scale_factor().unwrap_or(1.0);
    let logical = phys_size.to_logical::<f64>(scale);
    let w = logical.width.max(1.0);
    let h = logical.height.max(TOPBAR_HEIGHT + 1.0);
    let sidebar_w = if sidebar_collapsed {
        SIDEBAR_COLLAPSED_WIDTH
    } else {
        SIDEBAR_EXPANDED_WIDTH
    };

    // Chrome always fills the window so it renders topbar + left sidebar + overlay content.
    if let Some(chrome) = app.get_webview("chrome") {
        let _ = chrome.set_position(LogicalPosition::new(0.0, 0.0));
        let _ = chrome.set_size(LogicalSize::new(w, h));
    }

    if let Some(fava) = app.get_webview("fava") {
        if overlay_open {
            let _ = fava.hide();
        } else {
            let fava_w = (w - sidebar_w).max(1.0);
            let fava_h = (h - TOPBAR_HEIGHT).max(1.0);
            let _ = fava.set_position(LogicalPosition::new(sidebar_w, TOPBAR_HEIGHT));
            let _ = fava.set_size(LogicalSize::new(fava_w, fava_h));
            let _ = fava.show();
        }
    }
}

fn setup_tray(app: &AppHandle) -> Result<(), Box<dyn std::error::Error>> {
    let show_item = MenuItem::with_id(app, "show", "显示窗口", true, None::<&str>)?;
    let reload_item = MenuItem::with_id(app, "reload", "重新加载账本", true, None::<&str>)?;
    let settings_item = MenuItem::with_id(app, "settings", "设置与环境", true, None::<&str>)?;
    let quit_item = MenuItem::with_id(app, "quit", "彻底退出 Beanbook", true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&show_item, &reload_item, &settings_item, &quit_item])?;

    let mut builder = TrayIconBuilder::new()
        .menu(&menu)
        .tooltip("Beanbook Desktop")
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id().as_ref() {
            "show" => {
                if let Some(w) = app.get_window("main") {
                    let _ = w.show();
                    let _ = w.unminimize();
                    let _ = w.set_focus();
                }
            }
            "reload" => {
                let handle = app.clone();
                tauri::async_runtime::spawn_blocking(move || {
                    let _ = commands::reload_active_engine_internal(&handle);
                });
            }
            "settings" => {
                if let Some(w) = app.get_window("main") {
                    let _ = w.show();
                    let _ = w.unminimize();
                    let _ = w.set_focus();
                }
                let _ = app.emit("open-panel", "settings");
            }
            "quit" => {
                app.state::<AppState>().engine.stop();
                app.exit(0);
            }
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                let app = tray.app_handle();
                if let Some(w) = app.get_window("main") {
                    let _ = w.show();
                    let _ = w.unminimize();
                    let _ = w.set_focus();
                }
            }
        });

    if let Some(icon) = app.default_window_icon() {
        builder = builder.icon(icon.clone());
    }

    builder.build(app)?;
    Ok(())
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    diagnostics::log_event(
        "INFO",
        "app",
        &format!("Beanbook Desktop {} starting", env!("CARGO_PKG_VERSION")),
    );
    let initial_config = load_config();
    let initial_collapsed = initial_config.sidebar_collapsed;
    let app_state = AppState {
        config: Mutex::new(initial_config),
        engine: Arc::new(EngineManager::default()),
        overlay_open: Mutex::new(false),
        sidebar_collapsed: Mutex::new(initial_collapsed),
    };

    let app = tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            if let Some(w) = app.get_window("main") {
                let _ = w.show();
                let _ = w.unminimize();
                let _ = w.set_focus();
            }
        }))
        .plugin(tauri_plugin_dialog::init())
        .manage(app_state)
        .invoke_handler(tauri::generate_handler![
            commands::get_state,
            commands::get_sidebar_navigation,
            commands::save_sidebar_navigation,
            commands::get_fava_current_target,
            commands::set_overlay_open,
            commands::set_sidebar_collapsed,
            commands::detect_python_env,
            commands::install_managed_env,
            commands::pick_and_add_ledger,
            commands::pick_python_exe,
            commands::pick_directory,
            commands::remove_ledger,
            commands::update_ledger_settings,
            commands::open_ledger_folder,
            commands::open_path_in_explorer,
            commands::set_custom_python,
            commands::update_preferences,
            commands::start_engine,
            commands::reload_engine,
            commands::switch_ledger,
            commands::navigate_fava_home,
            commands::navigate_fava_path,
            commands::run_bean_check,
            commands::get_startup_logs,
            commands::clear_startup_logs,
            commands::get_about_info,
            commands::get_diagnostics_logs,
            commands::clear_diagnostics_logs,
            commands::build_diagnostics_report,
            commands::export_diagnostics_report,
            commands::get_storage_info,
            commands::clear_storage_cache,
            commands::share_status,
            commands::share_start,
            commands::share_stop,
            commands::git_status,
            commands::git_pull,
            commands::git_push,
            commands::git_commit,
            commands::github_get_state,
            commands::github_save_config,
            commands::github_save_pat,
            commands::github_clear_auth,
            commands::github_device_start,
            commands::github_device_poll,
            commands::github_list_repos,
            commands::github_cloud_status,
            commands::github_sync_now,
            commands::remote_list,
            commands::remote_save,
            commands::remote_delete,
            commands::remote_test,
            commands::remote_connect,
            commands::remote_disconnect,
            commands::backup_pick_save_path,
            commands::backup_pick_open_path,
            commands::backup_create,
            commands::backup_inspect,
            commands::backup_restore,
            commands::entry_meta,
            commands::entry_append,
            commands::pick_python_script,
            commands::script_run,
            commands::script_cancel,
            commands::open_in_editor,
            commands::document_pick_file,
            commands::document_file_copy,
            commands::templates_list,
            commands::templates_save,
            commands::templates_delete,
            commands::templates_due,
            commands::templates_mark_handled,
            commands::sync_fava_theme,
        ])
        .setup(|app| {
            let init_w = 1280.0;
            let init_h = 820.0;
            let start_minimized = std::env::args().any(|a| a == "--minimized");
            let collapsed = app
                .state::<AppState>()
                .sidebar_collapsed
                .lock()
                .map(|g| *g)
                .unwrap_or(false);
            let sidebar_w = if collapsed {
                SIDEBAR_COLLAPSED_WIDTH
            } else {
                SIDEBAR_EXPANDED_WIDTH
            };

            let window = WindowBuilder::new(app, "main")
                .title("Beanbook Desktop")
                .inner_size(init_w, init_h)
                .min_inner_size(900.0, 580.0)
                .visible(!start_minimized)
                .center()
                .build()?;

            // Start the active ledger engine immediately in parallel with WebView2 loading.
            let should_autostart = app
                .state::<AppState>()
                .config
                .lock()
                .ok()
                .and_then(|c| c.active_ledger.clone())
                .map(|p| std::path::Path::new(&p).is_file())
                .unwrap_or(false);

            // Chrome control shell webview (trusted Tauri IPC).
            let chrome_builder = WebviewBuilder::new("chrome", WebviewUrl::App("index.html".into()));
            window.add_child(
                chrome_builder,
                LogicalPosition::new(0.0, 0.0),
                LogicalSize::new(init_w, init_h),
            )?;

            // Isolated Fava webview (no Tauri IPC capabilities granted).
            let handle_for_nav = app.handle().clone();
            let fava_builder = WebviewBuilder::new(
                "fava",
                WebviewUrl::External("about:blank".parse().expect("valid about:blank")),
            )
            .on_navigation(move |url| {
                let base = handle_for_nav
                    .state::<AppState>()
                    .engine
                    .current_status()
                    .base_url;
                if let Some(subpath) = commands::extract_fava_subpath(url.as_str(), base.as_deref())
                {
                    let _ = handle_for_nav.emit("fava-location-changed", subpath);
                }
                true
            });
            let fava_wv = window.add_child(
                fava_builder,
                LogicalPosition::new(sidebar_w, TOPBAR_HEIGHT),
                LogicalSize::new((init_w - sidebar_w).max(1.0), (init_h - TOPBAR_HEIGHT).max(1.0)),
            )?;
            if should_autostart {
                if let Ok(mut guard) = app.state::<AppState>().overlay_open.lock() {
                    *guard = true;
                }
                let _ = fava_wv.hide();
            }

            let handle_for_events = app.handle().clone();
            window.on_window_event(move |event| match event {
                WindowEvent::Resized(_) => {
                    let state = handle_for_events.state::<AppState>();
                    let open = state.overlay_open.lock().map(|g| *g).unwrap_or(false);
                    let collapsed = state.sidebar_collapsed.lock().map(|g| *g).unwrap_or(false);
                    layout_webviews(&handle_for_events, open, collapsed);
                }
                WindowEvent::CloseRequested { api, .. } => {
                    let minimize = handle_for_events
                        .state::<AppState>()
                        .config
                        .lock()
                        .map(|c| c.minimize_to_tray)
                        .unwrap_or(true);
                    if minimize {
                        api.prevent_close();
                        if let Some(w) = handle_for_events.get_window("main") {
                            let _ = w.hide();
                        }
                    } else {
                        handle_for_events.state::<AppState>().engine.stop();
                    }
                }
                _ => {}
            });

            setup_tray(app.handle())?;

            if should_autostart {
                app.state::<AppState>().engine.mark_starting(app.handle());
                let handle = app.handle().clone();
                tauri::async_runtime::spawn_blocking(move || {
                    let _ = commands::start_active_engine_internal(&handle);
                });
            }
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("error while building Beanbook Desktop");

    app.run(|app_handle, event| {
        if let tauri::RunEvent::Exit = event {
            app_handle.state::<AppState>().engine.stop();
        }
    });
}
