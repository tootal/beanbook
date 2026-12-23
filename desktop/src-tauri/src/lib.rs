mod commands;
mod config;
mod engine;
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

pub fn layout_webviews(app: &AppHandle, overlay_open: bool) {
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

    if let Some(chrome) = app.get_webview("chrome") {
        let chrome_h = if overlay_open { h } else { TOPBAR_HEIGHT };
        let _ = chrome.set_position(LogicalPosition::new(0.0, 0.0));
        let _ = chrome.set_size(LogicalSize::new(w, chrome_h));
    }

    if let Some(fava) = app.get_webview("fava") {
        if overlay_open {
            let _ = fava.hide();
        } else {
            let _ = fava.set_position(LogicalPosition::new(0.0, TOPBAR_HEIGHT));
            let _ = fava.set_size(LogicalSize::new(w, (h - TOPBAR_HEIGHT).max(1.0)));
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
                    let _ = commands::start_active_engine_internal(&handle);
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
    let initial_config = load_config();
    let app_state = AppState {
        config: Mutex::new(initial_config),
        engine: Arc::new(EngineManager::default()),
        overlay_open: Mutex::new(false),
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
            commands::set_overlay_open,
            commands::detect_python_env,
            commands::install_managed_env,
            commands::pick_and_add_ledger,
            commands::pick_python_exe,
            commands::remove_ledger,
            commands::open_ledger_folder,
            commands::set_custom_python,
            commands::update_preferences,
            commands::start_engine,
            commands::reload_engine,
            commands::switch_ledger,
            commands::navigate_fava_home,
            commands::run_bean_check,
            commands::get_startup_logs,
            commands::clear_startup_logs,
            commands::git_status,
            commands::git_pull,
            commands::git_push,
        ])
        .setup(|app| {
            let init_w = 1280.0;
            let init_h = 820.0;
            let start_minimized = std::env::args().any(|a| a == "--minimized");

            let window = WindowBuilder::new(app, "main")
                .title("Beanbook Desktop")
                .inner_size(init_w, init_h)
                .min_inner_size(860.0, 560.0)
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

            // Chrome control bar webview (trusted Tauri IPC).
            // When auto-starting a ledger, open chrome full-height immediately so the
            // user sees the warm skeleton splash instead of an about:blank white flash.
            let chrome_init_h = if should_autostart { init_h } else { TOPBAR_HEIGHT };
            let chrome_builder = WebviewBuilder::new("chrome", WebviewUrl::App("index.html".into()));
            window.add_child(
                chrome_builder,
                LogicalPosition::new(0.0, 0.0),
                LogicalSize::new(init_w, chrome_init_h),
            )?;

            // Isolated Fava webview (no Tauri IPC capabilities granted).
            let fava_builder = WebviewBuilder::new(
                "fava",
                WebviewUrl::External("about:blank".parse().expect("valid about:blank")),
            );
            let fava_wv = window.add_child(
                fava_builder,
                LogicalPosition::new(0.0, TOPBAR_HEIGHT),
                LogicalSize::new(init_w, init_h - TOPBAR_HEIGHT),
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
                    let open = handle_for_events
                        .state::<AppState>()
                        .overlay_open
                        .lock()
                        .map(|g| *g)
                        .unwrap_or(false);
                    layout_webviews(&handle_for_events, open);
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
