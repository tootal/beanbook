use crate::config::{
    add_or_select_ledger, app_config_dir, app_data_dir, save_config, AppConfig, GitHubConfig,
    RemoteFavaEntry,
};
use crate::credentials::{self, GitHubCredentials};
use crate::diagnostics;
use crate::engine::{self, EngineManager, EngineStatus};
use crate::navigation::{
    normalize_nav_mode, resolve_sidebar_navigation, sanitize_sidebar_items, SidebarNavItem,
    SidebarNavigationState,
};
use crate::python_env::{self, apply_no_window, PythonEnvReport};
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::Path;
use std::process::{Command, Stdio};
use std::sync::{Arc, Mutex};
use std::time::Instant;
use tauri::{AppHandle, Emitter, Manager, State};
use tauri_plugin_dialog::DialogExt;

pub struct AppState {
    pub config: Mutex<AppConfig>,
    pub engine: Arc<EngineManager>,
    pub overlay_open: Mutex<bool>,
    pub sidebar_collapsed: Mutex<bool>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FullState {
    pub config: AppConfig,
    pub engine: EngineStatus,
    pub navigation: SidebarNavigationState,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CheckResult {
    pub ok: bool,
    pub exit_code: i32,
    pub duration_ms: u64,
    pub python_path: String,
    pub output: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GitStatusResult {
    pub available: bool,
    pub repo_dir: Option<String>,
    pub summary: Option<String>,
    pub status_output: Option<String>,
    pub message: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CommandResult {
    pub ok: bool,
    pub output: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PreferencesInput {
    pub minimize_to_tray: bool,
    pub poll_watcher: bool,
    #[serde(default)]
    pub launch_at_startup: bool,
    pub fixed_port: bool,
    pub theme: String,
    pub language: String,
    pub default_report: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LicenceEntry {
    pub name: String,
    pub licence: String,
    pub url: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AboutInfo {
    pub version: String,
    pub build_mode: String,
    pub os: String,
    pub arch: String,
    pub repo_url: String,
    pub engine_versions: Option<String>,
    pub licences: Vec<LicenceEntry>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DiagnosticsLogs {
    pub app_log: String,
    pub startup_log: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StorageEntry {
    pub key: String,
    pub label: String,
    pub path: String,
    pub bytes: u64,
    pub exists: bool,
    pub clearable: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StorageInfo {
    pub total_bytes: u64,
    pub entries: Vec<StorageEntry>,
}

fn dir_size(path: &Path) -> u64 {
    if !path.exists() {
        return 0;
    }
    if path.is_file() {
        return fs::metadata(path).map(|m| m.len()).unwrap_or(0);
    }
    let mut total = 0u64;
    if let Ok(read) = fs::read_dir(path) {
        for entry in read.flatten() {
            let p = entry.path();
            if p.is_dir() {
                total = total.saturating_add(dir_size(&p));
            } else if let Ok(meta) = entry.metadata() {
                total = total.saturating_add(meta.len());
            }
        }
    }
    total
}

fn current_layout_flags(state: &State<'_, AppState>) -> (bool, bool) {
    let open = state.overlay_open.lock().map(|g| *g).unwrap_or(false);
    let collapsed = state.sidebar_collapsed.lock().map(|g| *g).unwrap_or(false);
    (open, collapsed)
}

fn build_fava_url(base_url: &str, subpath: &str) -> String {
    let trimmed_base = base_url.trim_end_matches('/');
    let trimmed_sub = subpath.trim().trim_start_matches('/');
    if trimmed_sub.is_empty() {
        format!("{trimmed_base}/")
    } else {
        format!("{trimmed_base}/{trimmed_sub}")
    }
}

#[tauri::command]
pub fn get_state(state: State<'_, AppState>) -> FullState {
    let config = state.config.lock().map(|c| c.clone()).unwrap_or_default();
    let engine = state.engine.current_status();
    let navigation = resolve_sidebar_navigation(&config);
    FullState {
        config,
        engine,
        navigation,
    }
}

#[tauri::command]
pub fn get_sidebar_navigation(state: State<'_, AppState>) -> SidebarNavigationState {
    let config = state.config.lock().map(|c| c.clone()).unwrap_or_default();
    resolve_sidebar_navigation(&config)
}

#[tauri::command]
pub fn save_sidebar_navigation(
    state: State<'_, AppState>,
    mode: String,
    items: Option<Vec<SidebarNavItem>>,
) -> Result<SidebarNavigationState, String> {
    let clean_mode = normalize_nav_mode(&mode);
    let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
    let active_path = cfg.active_ledger.clone();

    if let Some(active) = active_path.as_deref() {
        if let Some(entry) = cfg.ledgers.iter_mut().find(|l| l.path == active) {
            entry.sidebar_mode = clean_mode.clone();
            if clean_mode == "custom" {
                if let Some(list) = items.clone() {
                    entry.sidebar_items = sanitize_sidebar_items(list);
                }
            }
        }
    }

    if clean_mode == "global" {
        if let Some(list) = items {
            cfg.global_sidebar_items = sanitize_sidebar_items(list);
        }
    }

    save_config(&cfg)?;
    Ok(resolve_sidebar_navigation(&cfg))
}

#[tauri::command]
pub fn get_fava_current_target(app: AppHandle, state: State<'_, AppState>) -> Option<String> {
    let base_url = state.engine.current_status().base_url;
    let url = app.get_webview("fava").and_then(|wv| wv.url().ok())?;
    extract_fava_subpath(url.as_str(), base_url.as_deref())
}

#[tauri::command]
pub fn set_overlay_open(app: AppHandle, state: State<'_, AppState>, open: bool) {
    if let Ok(mut guard) = state.overlay_open.lock() {
        *guard = open;
    }
    let (_, collapsed) = current_layout_flags(&state);
    crate::layout_webviews(&app, open, collapsed);
}

#[tauri::command]
pub fn set_sidebar_collapsed(
    app: AppHandle,
    state: State<'_, AppState>,
    collapsed: bool,
) -> Result<(), String> {
    if let Ok(mut guard) = state.sidebar_collapsed.lock() {
        *guard = collapsed;
    }
    {
        let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        cfg.sidebar_collapsed = collapsed;
        save_config(&cfg)?;
    }
    let (open, _) = current_layout_flags(&state);
    crate::layout_webviews(&app, open, collapsed);
    Ok(())
}

#[tauri::command]
pub async fn detect_python_env(state: State<'_, AppState>) -> Result<PythonEnvReport, String> {
    let (ledger_path, custom_py) = {
        let cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        let active = cfg.active_ledger.clone();
        let custom = active
            .as_deref()
            .and_then(|p| cfg.ledgers.iter().find(|l| l.path == p))
            .and_then(|l| l.python_override.clone())
            .or_else(|| cfg.custom_python.clone());
        (active, custom)
    };
    tauri::async_runtime::spawn_blocking(move || {
        python_env::detect_python_env(ledger_path.as_deref(), custom_py.as_deref())
    })
    .await
    .map_err(|e| format!("环境检测任务失败: {e}"))
}

#[tauri::command]
pub async fn install_managed_env(app: AppHandle) -> Result<String, String> {
    let app_clone = app.clone();
    diagnostics::log_event("INFO", "setup", "starting managed Python env install via uv");
    let res = tauri::async_runtime::spawn_blocking(move || {
        python_env::install_managed_env(&|line| {
            let _ = app_clone.emit("setup-log", line.to_string());
        })
    })
    .await
    .map_err(|e| format!("安装任务失败: {e}"))?;
    match &res {
        Ok(p) => diagnostics::log_event("INFO", "setup", &format!("managed env ready: {p}")),
        Err(e) => diagnostics::log_event("ERROR", "setup", &format!("managed env failed: {e}")),
    }
    res
}

#[tauri::command]
pub async fn pick_and_add_ledger(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<bool, String> {
    let picked = tauri::async_runtime::spawn_blocking(move || {
        app.dialog()
            .file()
            .add_filter("Beancount 账本", &["bean", "beancount"])
            .blocking_pick_file()
    })
    .await
    .map_err(|e| format!("文件选择失败: {e}"))?;

    let Some(file_path) = picked else {
        return Ok(false);
    };
    let path_str = file_path.to_string();

    let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
    add_or_select_ledger(&mut cfg, &path_str);
    save_config(&cfg)?;
    diagnostics::log_event("INFO", "ledger", &format!("added/selected {path_str}"));
    Ok(true)
}

#[tauri::command]
pub async fn pick_python_exe(app: AppHandle) -> Result<Option<String>, String> {
    let picked = tauri::async_runtime::spawn_blocking(move || {
        app.dialog()
            .file()
            .add_filter("Python 可执行文件", &["exe"])
            .blocking_pick_file()
    })
    .await
    .map_err(|e| format!("文件选择失败: {e}"))?;

    Ok(picked.map(|p| p.to_string()))
}

#[tauri::command]
pub async fn pick_directory(app: AppHandle) -> Result<Option<String>, String> {
    let picked = tauri::async_runtime::spawn_blocking(move || {
        app.dialog().file().blocking_pick_folder()
    })
    .await
    .map_err(|e| format!("目录选择失败: {e}"))?;

    Ok(picked.map(|p| p.to_string()))
}

#[tauri::command]
pub fn remove_ledger(state: State<'_, AppState>, path: String) -> Result<(), String> {
    let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
    cfg.ledgers.retain(|l| l.path != path);
    if cfg.active_ledger.as_deref() == Some(path.as_str()) {
        cfg.active_ledger = cfg.ledgers.first().map(|l| l.path.clone());
    }
    save_config(&cfg)?;
    diagnostics::log_event("INFO", "ledger", &format!("removed from list: {path}"));
    Ok(())
}

#[tauri::command]
pub fn update_ledger_settings(
    state: State<'_, AppState>,
    path: String,
    name: String,
    plugin_dirs: Option<String>,
    python_override: Option<String>,
) -> Result<(), String> {
    let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
    let entry = cfg
        .ledgers
        .iter_mut()
        .find(|l| l.path == path)
        .ok_or_else(|| "未找到对应账本".to_string())?;
    let trimmed_name = name.trim();
    if !trimmed_name.is_empty() {
        entry.name = trimmed_name.to_string();
    }
    entry.plugin_dirs = plugin_dirs.and_then(|s| {
        let t = s.trim().to_string();
        if t.is_empty() { None } else { Some(t) }
    });
    entry.python_override = python_override.and_then(|s| {
        let t = s.trim().to_string();
        if t.is_empty() { None } else { Some(t) }
    });
    save_config(&cfg)?;
    diagnostics::log_event("INFO", "ledger", &format!("updated settings for {path}"));
    Ok(())
}

#[tauri::command]
pub fn open_ledger_folder(path: String) -> Result<(), String> {
    let target = Path::new(&path)
        .parent()
        .unwrap_or_else(|| Path::new(&path));
    open_path_in_explorer(target.to_string_lossy().to_string())
}

#[tauri::command]
pub fn open_path_in_explorer(path: String) -> Result<(), String> {
    let p = Path::new(&path);
    let target = if p.is_file() {
        p.parent().unwrap_or(p)
    } else {
        p
    };
    Command::new("explorer.exe")
        .arg(target)
        .spawn()
        .map_err(|e| format!("无法打开文件夹: {e}"))?;
    Ok(())
}

#[tauri::command]
pub fn set_custom_python(
    state: State<'_, AppState>,
    path: Option<String>,
) -> Result<(), String> {
    let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
    cfg.custom_python = path.and_then(|p| {
        let t = p.trim().to_string();
        if t.is_empty() { None } else { Some(t) }
    });
    save_config(&cfg)
}

fn apply_windows_autostart(enabled: bool) -> Result<(), String> {
    #[cfg(target_os = "windows")]
    {
        let key = r"HKCU\Software\Microsoft\Windows\CurrentVersion\Run";
        let value_name = "BeanbookDesktop";
        let mut cmd = Command::new("reg.exe");
        if enabled {
            let exe = std::env::current_exe()
                .map_err(|e| format!("无法获取当前程序路径: {e}"))?;
            let data = format!("\"{}\" --minimized", exe.display());
            cmd.args([
                "add",
                key,
                "/v",
                value_name,
                "/t",
                "REG_SZ",
                "/d",
                &data,
                "/f",
            ]);
        } else {
            cmd.args(["delete", key, "/v", value_name, "/f"]);
        }
        cmd.stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());
        apply_no_window(&mut cmd);
        let out = cmd
            .output()
            .map_err(|e| format!("调用 reg.exe 失败: {e}"))?;
        // Deleting a non-existent Run entry returns non-zero; ignore that safely.
        if enabled && !out.status.success() {
            let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
            return Err(format!("写入开机自启失败: {err}"));
        }
    }
    #[cfg(not(target_os = "windows"))]
    let _ = enabled;
    Ok(())
}

#[tauri::command]
pub fn update_preferences(
    app: AppHandle,
    state: State<'_, AppState>,
    prefs: PreferencesInput,
) -> Result<(), String> {
    apply_windows_autostart(prefs.launch_at_startup)?;
    let theme = {
        let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        cfg.minimize_to_tray = prefs.minimize_to_tray;
        cfg.poll_watcher = prefs.poll_watcher;
        cfg.launch_at_startup = prefs.launch_at_startup;
        cfg.fixed_port = prefs.fixed_port;
        cfg.theme = match prefs.theme.as_str() {
            "light" | "dark" | "system" => prefs.theme,
            _ => "system".to_string(),
        };
        cfg.language = match prefs.language.as_str() {
            "en" | "zh-CN" => prefs.language,
            _ => "zh-CN".to_string(),
        };
        cfg.default_report = prefs.default_report.trim().to_string();
        save_config(&cfg)?;
        cfg.theme.clone()
    };
    apply_fava_theme_to_webview(&app, &theme);
    Ok(())
}

pub fn start_active_engine_internal(app: &AppHandle) -> Result<EngineStatus, String> {
    start_active_engine_with_preserved(app, None)
}

pub fn reload_active_engine_internal(app: &AppHandle) -> Result<EngineStatus, String> {
    let old_base_url = app.state::<AppState>().engine.current_status().base_url;
    let preserved = app
        .get_webview("fava")
        .and_then(|wv| wv.url().ok())
        .and_then(|url| extract_fava_relative_target(url.as_str(), old_base_url.as_deref()))
        .map(|target| (target, old_base_url));
    start_active_engine_with_preserved(app, preserved)
}

fn start_active_engine_with_preserved(
    app: &AppHandle,
    preserved: Option<(String, Option<String>)>,
) -> Result<EngineStatus, String> {
    let state = app.state::<AppState>();
    let (ledger_path, plugin_dirs, override_py, last_py, custom_py, poll_watcher, fixed_port, default_report) = {
        let cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        let active = cfg
            .active_ledger
            .clone()
            .ok_or_else(|| "尚未选择账本文件".to_string())?;
        let entry = cfg.ledgers.iter().find(|l| l.path == active);
        let plugins = entry.and_then(|l| l.plugin_dirs.clone());
        let override_py = entry.and_then(|l| l.python_override.clone());
        let last_py = entry.and_then(|l| l.last_python.clone());
        (
            active,
            plugins,
            override_py,
            last_py,
            cfg.custom_python.clone(),
            cfg.poll_watcher,
            cfg.fixed_port,
            cfg.default_report.clone(),
        )
    };

    if !Path::new(&ledger_path).is_file() {
        return Err(format!("账本文件不存在: {ledger_path}"));
    }

    // Fast path: reuse remembered Python directly with 0ms subprocess probing.
    let fast_candidate = [override_py.as_deref(), last_py.as_deref(), custom_py.as_deref()]
        .into_iter()
        .flatten()
        .map(str::trim)
        .find(|p| !p.is_empty() && Path::new(p).is_file())
        .map(|s| s.to_string());

    let (chosen_py, status) = if let Some(py_path) = fast_candidate {
        match state.engine.start(
            app,
            &py_path,
            &ledger_path,
            plugin_dirs.as_deref(),
            poll_watcher,
            fixed_port,
        ) {
            Ok(st) => (py_path, st),
            Err(_) => {
                // Fall back to full environment detection if remembered Python broke.
                let report = python_env::detect_python_env(
                    Some(&ledger_path),
                    override_py.as_deref().or(custom_py.as_deref()),
                );
                let selected = report.selected.ok_or_else(|| {
                    "未找到可用的 Python 环境（需要安装 beancount 与 fava）。请在设置中指定或一键安装。"
                        .to_string()
                })?;
                let st = state.engine.start(
                    app,
                    &selected.path,
                    &ledger_path,
                    plugin_dirs.as_deref(),
                    poll_watcher,
                    fixed_port,
                )?;
                (selected.path, st)
            }
        }
    } else {
        let report = python_env::detect_python_env(
            Some(&ledger_path),
            override_py.as_deref().or(custom_py.as_deref()),
        );
        let selected = report.selected.ok_or_else(|| {
            "未找到可用的 Python 环境（需要安装 beancount 与 fava）。请在设置中指定或一键安装。"
                .to_string()
        })?;
        let st = state.engine.start(
            app,
            &selected.path,
            &ledger_path,
            plugin_dirs.as_deref(),
            poll_watcher,
            fixed_port,
        )?;
        (selected.path, st)
    };

    // Persist last working Python for instant subsequent launches.
    if let Ok(mut cfg) = state.config.lock() {
        if let Some(entry) = cfg.ledgers.iter_mut().find(|l| l.path == ledger_path) {
            if entry.last_python.as_deref() != Some(chosen_py.as_str()) {
                entry.last_python = Some(chosen_py);
                let _ = save_config(&cfg);
            }
        }
    }

    if let Some(auth_url) = status.auth_url.clone() {
        let rebased_target = preserved.as_ref().map(|(target, old_base)| {
            rebase_preserved_target(target, old_base.as_deref(), status.base_url.as_deref())
        });
        let nav_url = build_auth_nav_url(
            &auth_url,
            status.base_url.as_deref(),
            rebased_target.as_deref(),
            &default_report,
        );

        if let Some(fava_wv) = app.get_webview("fava") {
            if let Ok(url) = nav_url.parse() {
                let _ = fava_wv.navigate(url);
            }
        }
    }
    Ok(status)
}

fn is_loopback_host(host: Option<&str>) -> bool {
    matches!(host, Some("127.0.0.1") | Some("localhost") | Some("[::1]"))
}

fn extract_fava_relative_target(
    current_url: &str,
    expected_base_url: Option<&str>,
) -> Option<String> {
    let parsed = reqwest::Url::parse(current_url).ok()?;
    if parsed.scheme() != "http" || !is_loopback_host(parsed.host_str()) {
        return None;
    }
    if let Some(expected) = expected_base_url.and_then(|b| reqwest::Url::parse(b).ok()) {
        if !is_loopback_host(expected.host_str())
            || parsed.port_or_known_default() != expected.port_or_known_default()
        {
            return None;
        }
    }
    let path = parsed.path();
    if !path.starts_with('/')
        || path.starts_with("//")
        || path == "/"
        || path.starts_with("/__beanbook_auth")
        || path.starts_with("/__beanbook_api")
    {
        return None;
    }
    let mut rel = path.to_string();
    if let Some(q) = parsed.query() {
        if !q.is_empty() {
            rel.push('?');
            rel.push_str(q);
        }
    }
    if let Some(frag) = parsed.fragment() {
        if !frag.is_empty() {
            rel.push('#');
            rel.push_str(frag);
        }
    }
    Some(rel)
}

fn normalize_base_prefix(base_url: Option<&str>) -> Option<String> {
    let parsed = reqwest::Url::parse(base_url?).ok()?;
    let path = parsed.path();
    if !path.starts_with('/') || path == "/" {
        return None;
    }
    if path.ends_with('/') {
        Some(path.to_string())
    } else {
        Some(format!("{path}/"))
    }
}

/// Extracts the Fava subpath relative to the active ledger slug prefix (e.g.
/// `extension/FavaDashboards/?dashboard=_strc_investment-strc-`, or `""` for the ledger root).
pub fn extract_fava_subpath(
    current_url: &str,
    expected_base_url: Option<&str>,
) -> Option<String> {
    let rel = extract_fava_relative_target(current_url, expected_base_url)?;
    if let Some(prefix) = normalize_base_prefix(expected_base_url) {
        if let Some(rest) = rel.strip_prefix(&prefix) {
            return Some(rest.to_string());
        }
        let no_slash = prefix.trim_end_matches('/');
        if rel == no_slash {
            return Some(String::new());
        }
        if let Some(rest) = rel.strip_prefix(no_slash) {
            if rest.starts_with('?') || rest.starts_with('#') {
                return Some(rest.to_string());
            }
        }
    }
    // Fallback: strip the first path segment (`/<slug>/...`).
    let trimmed = rel.trim_start_matches('/');
    if let Some(idx) = trimmed.find('/') {
        Some(trimmed[idx + 1..].to_string())
    } else {
        Some(String::new())
    }
}

fn rebase_preserved_target(
    preserved: &str,
    old_base_url: Option<&str>,
    new_base_url: Option<&str>,
) -> String {
    let Some(old_prefix) = normalize_base_prefix(old_base_url) else {
        return preserved.to_string();
    };
    let Some(new_prefix) = normalize_base_prefix(new_base_url) else {
        return preserved.to_string();
    };
    if old_prefix == new_prefix {
        return preserved.to_string();
    }
    if let Some(rest) = preserved.strip_prefix(&old_prefix) {
        return format!("{new_prefix}{rest}");
    }
    let old_no_slash = old_prefix.trim_end_matches('/');
    if preserved == old_no_slash
        || preserved.starts_with(&format!("{old_no_slash}?"))
        || preserved.starts_with(&format!("{old_no_slash}#"))
    {
        let suffix = &preserved[old_no_slash.len()..];
        return format!("{}{}", new_prefix.trim_end_matches('/'), suffix);
    }
    preserved.to_string()
}

fn build_auth_nav_url(
    auth_url: &str,
    new_base_url: Option<&str>,
    preserved_target: Option<&str>,
    default_report: &str,
) -> String {
    let Some(idx) = auth_url.find("&next=") else {
        return auth_url.to_string();
    };
    let next_target = if let Some(target) = preserved_target {
        if target.starts_with('/') && !target.starts_with("//") {
            Some(target.to_string())
        } else {
            None
        }
    } else if !default_report.trim().is_empty() {
        new_base_url.and_then(|base_url| {
            let target = build_fava_url(base_url, default_report);
            reqwest::Url::parse(&target).ok().map(|parsed| {
                let mut rel = parsed.path().to_string();
                if let Some(q) = parsed.query() {
                    if !q.is_empty() {
                        rel.push('?');
                        rel.push_str(q);
                    }
                }
                if let Some(frag) = parsed.fragment() {
                    if !frag.is_empty() {
                        rel.push('#');
                        rel.push_str(frag);
                    }
                }
                rel
            })
        })
    } else {
        None
    };

    if let Some(target) = next_target {
        format!("{}&next={}", &auth_url[..idx], url_encode_minimal(&target))
    } else {
        auth_url.to_string()
    }
}

fn url_encode_minimal(input: &str) -> String {
    let mut out = String::with_capacity(input.len() * 2);
    for b in input.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

#[tauri::command]
pub fn get_startup_logs() -> String {
    engine::read_startup_logs_from(&engine::startup_log_path())
}

#[tauri::command]
pub fn clear_startup_logs() {
    engine::clear_startup_logs_at(&engine::startup_log_path());
}

#[tauri::command]
pub async fn start_engine(app: AppHandle) -> Result<EngineStatus, String> {
    let existing = app.state::<AppState>().engine.current_status();
    if existing.status == "starting" || existing.status == "ready" {
        return Ok(existing);
    }
    tauri::async_runtime::spawn_blocking(move || start_active_engine_internal(&app))
        .await
        .map_err(|e| format!("启动任务失败: {e}"))?
}

#[tauri::command]
pub async fn reload_engine(app: AppHandle) -> Result<EngineStatus, String> {
    tauri::async_runtime::spawn_blocking(move || reload_active_engine_internal(&app))
        .await
        .map_err(|e| format!("重载任务失败: {e}"))?
}

#[tauri::command]
pub async fn switch_ledger(app: AppHandle, path: String) -> Result<EngineStatus, String> {
    {
        let state = app.state::<AppState>();
        let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        cfg.active_ledger = Some(path.clone());
        save_config(&cfg)?;
    }
    diagnostics::log_event("INFO", "ledger", &format!("switched to {path}"));
    tauri::async_runtime::spawn_blocking(move || start_active_engine_internal(&app))
        .await
        .map_err(|e| format!("切换账本任务失败: {e}"))?
}

#[tauri::command]
pub fn navigate_fava_home(app: AppHandle, state: State<'_, AppState>) {
    let default_report = state
        .config
        .lock()
        .map(|c| c.default_report.clone())
        .unwrap_or_default();
    if let Some(url_str) = state.engine.current_status().base_url {
        let target = build_fava_url(&url_str, &default_report);
        if let Some(fava_wv) = app.get_webview("fava") {
            if let Ok(url) = target.parse() {
                let _ = fava_wv.navigate(url);
            }
        }
    }
}

#[tauri::command]
pub fn navigate_fava_path(app: AppHandle, state: State<'_, AppState>, subpath: String) {
    if let Some(url_str) = state.engine.current_status().base_url {
        let target = build_fava_url(&url_str, &subpath);
        if let Some(fava_wv) = app.get_webview("fava") {
            if let Ok(url) = target.parse() {
                let _ = fava_wv.navigate(url);
            }
        }
    }
}

#[tauri::command]
pub async fn run_bean_check(state: State<'_, AppState>) -> Result<CheckResult, String> {
    let (ledger_path, custom_py) = {
        let cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        let active = cfg
            .active_ledger
            .clone()
            .ok_or_else(|| "尚未选择账本文件".to_string())?;
        let py = cfg
            .ledgers
            .iter()
            .find(|l| l.path == active)
            .and_then(|l| l.python_override.clone())
            .or_else(|| cfg.custom_python.clone());
        (active, py)
    };

    tauri::async_runtime::spawn_blocking(move || {
        let report = python_env::detect_python_env(Some(&ledger_path), custom_py.as_deref());
        let selected = report
            .selected
            .ok_or_else(|| "未找到可用的 Python 环境".to_string())?;

        let started = Instant::now();
        let mut cmd = Command::new(&selected.path);
        cmd.args(["-m", "beancount.scripts.check", &ledger_path])
            .env("PYTHONUTF8", "1")
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());
        apply_no_window(&mut cmd);

        let out = cmd
            .output()
            .map_err(|e| format!("执行 bean-check 失败: {e}"))?;
        let duration_ms = started.elapsed().as_millis() as u64;
        let combined = format!(
            "{}{}",
            String::from_utf8_lossy(&out.stdout),
            String::from_utf8_lossy(&out.stderr)
        )
        .trim()
        .to_string();

        diagnostics::log_event(
            if out.status.success() { "INFO" } else { "WARN" },
            "bean-check",
            &format!(
                "exit={} duration_ms={}",
                out.status.code().unwrap_or(-1),
                duration_ms
            ),
        );

        Ok(CheckResult {
            ok: out.status.success(),
            exit_code: out.status.code().unwrap_or(-1),
            duration_ms,
            python_path: selected.path,
            output: combined,
        })
    })
    .await
    .map_err(|e| format!("校验任务失败: {e}"))?
}

fn ledger_dir(state: &State<'_, AppState>) -> Result<std::path::PathBuf, String> {
    let cfg = state.config.lock().map_err(|_| "配置锁失败")?;
    let active = cfg
        .active_ledger
        .as_deref()
        .ok_or_else(|| "尚未选择账本文件".to_string())?;
    Path::new(active)
        .parent()
        .map(|p| p.to_path_buf())
        .ok_or_else(|| "无法确定账本目录".to_string())
}

fn run_git(dir: &Path, args: &[&str]) -> Result<CommandResult, String> {
    let mut cmd = Command::new("git");
    cmd.current_dir(dir)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    apply_no_window(&mut cmd);

    let out = cmd.output().map_err(|e| format!("无法执行 git: {e}"))?;
    let combined = format!(
        "{}\n{}",
        String::from_utf8_lossy(&out.stdout).trim_end(),
        String::from_utf8_lossy(&out.stderr).trim_end()
    )
    .trim()
    .to_string();

    diagnostics::log_event(
        if out.status.success() { "INFO" } else { "WARN" },
        "git",
        &format!("args={:?} ok={}", args, out.status.success()),
    );

    Ok(CommandResult {
        ok: out.status.success(),
        output: combined,
    })
}

#[tauri::command]
pub async fn git_status(state: State<'_, AppState>) -> Result<GitStatusResult, String> {
    let dir = ledger_dir(&state)?;
    tauri::async_runtime::spawn_blocking(move || {
        if python_env::find_in_path("git.exe").is_none() {
            return Ok(GitStatusResult {
                available: false,
                repo_dir: None,
                summary: None,
                status_output: None,
                message: Some("未在系统 PATH 中检测到 git.exe。".to_string()),
            });
        }
        let root_res = run_git(&dir, &["rev-parse", "--show-toplevel"])?;
        if !root_res.ok {
            return Ok(GitStatusResult {
                available: false,
                repo_dir: None,
                summary: None,
                status_output: None,
                message: Some("当前账本目录不是 Git 仓库。".to_string()),
            });
        }
        let repo_dir = root_res.output;
        let st = run_git(&dir, &["status", "-sb"])?;
        let lines: Vec<&str> = st.output.lines().collect();
        let summary = if lines.len() <= 1 {
            format!("{}（工作区干净）", lines.first().copied().unwrap_or(""))
        } else {
            format!("{}（{} 项未提交变更）", lines[0], lines.len() - 1)
        };
        Ok(GitStatusResult {
            available: true,
            repo_dir: Some(repo_dir),
            summary: Some(summary),
            status_output: Some(st.output),
            message: None,
        })
    })
    .await
    .map_err(|e| format!("Git 状态查询失败: {e}"))?
}

#[tauri::command]
pub async fn git_pull(state: State<'_, AppState>) -> Result<CommandResult, String> {
    let dir = ledger_dir(&state)?;
    tauri::async_runtime::spawn_blocking(move || run_git(&dir, &["pull", "--ff-only"]))
        .await
        .map_err(|e| format!("Git pull 失败: {e}"))?
}

#[tauri::command]
pub async fn git_push(state: State<'_, AppState>) -> Result<CommandResult, String> {
    let dir = ledger_dir(&state)?;
    tauri::async_runtime::spawn_blocking(move || run_git(&dir, &["push"]))
        .await
        .map_err(|e| format!("Git push 失败: {e}"))?
}

#[tauri::command]
pub async fn git_commit(
    state: State<'_, AppState>,
    message: String,
) -> Result<CommandResult, String> {
    let msg = message.trim().to_string();
    if msg.is_empty() {
        return Err("提交信息不能为空".to_string());
    }
    let dir = ledger_dir(&state)?;
    tauri::async_runtime::spawn_blocking(move || {
        let add_res = run_git(&dir, &["add", "-A"])?;
        if !add_res.ok {
            return Ok(add_res);
        }
        run_git(&dir, &["commit", "-m", &msg])
    })
    .await
    .map_err(|e| format!("Git commit 失败: {e}"))?
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GitHubUiState {
    pub config: GitHubConfig,
    pub has_pat: bool,
    pub has_oauth: bool,
    pub has_token: bool,
    pub install_app_url: String,
    pub default_target_dir: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GitHubSaveConfigInput {
    pub repo: String,
    pub branch: String,
    pub root_file: String,
    pub target_dir: String,
    pub custom_client_id: String,
}

fn default_github_target_dir() -> String {
    app_data_dir()
        .join("ledgers")
        .join("github-ledger")
        .to_string_lossy()
        .to_string()
}

fn github_manifest_path() -> String {
    app_data_dir()
        .join("github-sync")
        .join("github-ledger.json")
        .to_string_lossy()
        .to_string()
}

fn active_github_token(auth_mode: &str, creds: &GitHubCredentials) -> Option<String> {
    match auth_mode {
        "oauth" => creds
            .oauth_access_token
            .clone()
            .or_else(|| creds.pat.clone()),
        "pat" => creds
            .pat
            .clone()
            .or_else(|| creds.oauth_access_token.clone()),
        _ => creds
            .oauth_access_token
            .clone()
            .or_else(|| creds.pat.clone()),
    }
}

fn find_helper_python(state: &AppState) -> Result<String, String> {
    let (active, custom) = {
        let cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        (cfg.active_ledger.clone(), cfg.custom_python.clone())
    };
    python_env::find_any_python(active.as_deref(), custom.as_deref())
        .ok_or_else(|| "未检测到任何可用的 Python 3。请先在「设置中心 → Python 环境」指定路径或一键安装。".to_string())
}

fn call_github_with_refresh(
    py_path: &str,
    auth_mode: &str,
    custom_client_id: &str,
    mut build_payload: impl FnMut(Option<&str>) -> serde_json::Value,
) -> Result<serde_json::Value, String> {
    let mut creds = credentials::load_credentials();
    let token = active_github_token(auth_mode, &creds);
    let resp = engine::run_github_helper(py_path, build_payload(token.as_deref()))?;
    if resp["ok"].as_bool() == Some(true) {
        return Ok(resp["data"].clone());
    }

    // On 401 with OAuth refresh token, refresh once transparently and retry.
    let unauthorized = resp["unauthorized"].as_bool() == Some(true);
    if unauthorized {
        if let Some(refresh_tok) = creds.oauth_refresh_token.clone() {
            diagnostics::log_event("INFO", "github-sync", "access token expired, attempting refresh");
            let refresh_resp = engine::run_github_helper(
                py_path,
                serde_json::json!({
                    "action": "refresh_token",
                    "client_id": custom_client_id,
                    "refresh_token": refresh_tok,
                }),
            )?;
            if refresh_resp["ok"].as_bool() == Some(true) {
                let data = &refresh_resp["data"];
                if let Some(new_access) = data["access_token"].as_str() {
                    creds.oauth_access_token = Some(new_access.to_string());
                    if let Some(new_ref) = data["refresh_token"].as_str() {
                        if !new_ref.is_empty() {
                            creds.oauth_refresh_token = Some(new_ref.to_string());
                        }
                    }
                    let _ = credentials::save_credentials(&creds);
                    let retry = engine::run_github_helper(py_path, build_payload(Some(new_access)))?;
                    if retry["ok"].as_bool() == Some(true) {
                        return Ok(retry["data"].clone());
                    }
                    return Err(retry["error"].as_str().unwrap_or("GitHub 请求失败").to_string());
                }
            }
        }
    }

    Err(resp["error"].as_str().unwrap_or("GitHub 请求失败").to_string())
}

#[tauri::command]
pub fn github_get_state(state: State<'_, AppState>) -> Result<GitHubUiState, String> {
    let mut cfg = state
        .config
        .lock()
        .map_err(|_| "配置锁失败")?
        .github
        .clone();
    if cfg.target_dir.trim().is_empty() {
        cfg.target_dir = default_github_target_dir();
    }
    let creds = credentials::load_credentials();
    let has_pat = creds.pat.as_deref().is_some_and(|s| !s.is_empty());
    let has_oauth = creds
        .oauth_access_token
        .as_deref()
        .is_some_and(|s| !s.is_empty());
    Ok(GitHubUiState {
        has_token: active_github_token(&cfg.auth_mode, &creds).is_some(),
        has_pat,
        has_oauth,
        install_app_url: "https://github.com/apps/beanbook-ledger-sync/installations/new"
            .to_string(),
        default_target_dir: default_github_target_dir(),
        config: cfg,
    })
}

#[tauri::command]
pub fn github_save_config(
    state: State<'_, AppState>,
    input: GitHubSaveConfigInput,
) -> Result<(), String> {
    let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
    cfg.github.repo = input.repo.trim().to_string();
    cfg.github.branch = if input.branch.trim().is_empty() {
        "main".to_string()
    } else {
        input.branch.trim().to_string()
    };
    cfg.github.root_file = if input.root_file.trim().is_empty() {
        "index.bean".to_string()
    } else {
        input.root_file.trim().to_string()
    };
    cfg.github.target_dir = input.target_dir.trim().to_string();
    cfg.github.custom_client_id = input.custom_client_id.trim().to_string();
    save_config(&cfg)
}

#[tauri::command]
pub async fn github_save_pat(app: AppHandle, token: String) -> Result<GitHubUiState, String> {
    let trimmed = token.trim().to_string();
    if trimmed.is_empty() {
        return Err("PAT 令牌不能为空".to_string());
    }
    let mut creds = credentials::load_credentials();
    creds.pat = Some(trimmed);
    credentials::save_credentials(&creds)?;
    {
        let state = app.state::<AppState>();
        let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        cfg.github.auth_mode = "pat".to_string();
        save_config(&cfg)?;
    }
    diagnostics::log_event("INFO", "github-sync", "saved PAT credential (DPAPI encrypted)");
    github_get_state(app.state::<AppState>())
}

#[tauri::command]
pub fn github_clear_auth(state: State<'_, AppState>) -> Result<(), String> {
    credentials::clear_credentials();
    let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
    cfg.github.auth_mode = "none".to_string();
    cfg.github.oauth_login = None;
    save_config(&cfg)?;
    diagnostics::log_event("INFO", "github-sync", "cleared GitHub credentials");
    Ok(())
}

#[tauri::command]
pub async fn github_device_start(
    app: AppHandle,
    custom_client_id: Option<String>,
) -> Result<serde_json::Value, String> {
    let py = find_helper_python(&app.state::<AppState>())?;
    let cid = custom_client_id.unwrap_or_default();
    tauri::async_runtime::spawn_blocking(move || {
        let resp = engine::run_github_helper(
            &py,
            serde_json::json!({
                "action": "device_start",
                "client_id": cid,
            }),
        )?;
        if resp["ok"].as_bool() == Some(true) {
            Ok(resp["data"].clone())
        } else {
            Err(resp["error"].as_str().unwrap_or("发起设备授权失败").to_string())
        }
    })
    .await
    .map_err(|e| format!("设备授权任务失败: {e}"))?
}

#[tauri::command]
pub async fn github_device_poll(
    app: AppHandle,
    device_code: String,
    custom_client_id: Option<String>,
) -> Result<serde_json::Value, String> {
    let py = find_helper_python(&app.state::<AppState>())?;
    let cid = custom_client_id.unwrap_or_default();
    let app_clone = app.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let resp = engine::run_github_helper(
            &py,
            serde_json::json!({
                "action": "device_poll",
                "client_id": cid,
                "device_code": device_code,
            }),
        )?;
        if resp["ok"].as_bool() != Some(true) {
            return Err(resp["error"].as_str().unwrap_or("轮询授权失败").to_string());
        }
        let data = resp["data"].clone();
        if data["status"].as_str() == Some("authorized") {
            let tok = &data["token"];
            let access = tok["access_token"].as_str().unwrap_or("").to_string();
            let refresh = tok["refresh_token"]
                .as_str()
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string());
            let mut creds = credentials::load_credentials();
            creds.oauth_access_token = Some(access.clone());
            creds.oauth_refresh_token = refresh;
            credentials::save_credentials(&creds)?;

            let login = engine::run_github_helper(
                &py,
                serde_json::json!({
                    "action": "user",
                    "token": access,
                }),
            )
            .ok()
            .and_then(|u| u["data"]["login"].as_str().map(|s| s.to_string()));

            {
                let state = app_clone.state::<AppState>();
                let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
                cfg.github.auth_mode = "oauth".to_string();
                cfg.github.oauth_login = login.clone();
                save_config(&cfg)?;
            }
            diagnostics::log_event(
                "INFO",
                "github-sync",
                &format!("OAuth authorized login={}", login.as_deref().unwrap_or("unknown")),
            );
            return Ok(serde_json::json!({
                "status": "authorized",
                "login": login,
            }));
        }
        Ok(data)
    })
    .await
    .map_err(|e| format!("轮询任务失败: {e}"))?
}

#[tauri::command]
pub async fn github_list_repos(app: AppHandle) -> Result<serde_json::Value, String> {
    let state = app.state::<AppState>();
    let py = find_helper_python(&state)?;
    let (auth_mode, custom_cid) = {
        let cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        (cfg.github.auth_mode.clone(), cfg.github.custom_client_id.clone())
    };
    tauri::async_runtime::spawn_blocking(move || {
        call_github_with_refresh(&py, &auth_mode, &custom_cid, |tok| {
            serde_json::json!({
                "action": "list_repos",
                "token": tok.unwrap_or(""),
            })
        })
    })
    .await
    .map_err(|e| format!("拉取仓库列表失败: {e}"))?
}

#[tauri::command]
pub async fn github_cloud_status(app: AppHandle) -> Result<serde_json::Value, String> {
    let state = app.state::<AppState>();
    let py = find_helper_python(&state)?;
    let gh = state.config.lock().map_err(|_| "配置锁失败")?.github.clone();
    if gh.repo.trim().is_empty() {
        return Err("请先配置 GitHub 仓库（owner/repo）".to_string());
    }
    tauri::async_runtime::spawn_blocking(move || {
        call_github_with_refresh(&py, &gh.auth_mode, &gh.custom_client_id, |tok| {
            serde_json::json!({
                "action": "cloud_status",
                "repo": gh.repo,
                "branch": gh.branch,
                "per_page": 10,
                "token": tok,
            })
        })
    })
    .await
    .map_err(|e| format!("获取云端状态失败: {e}"))?
}

#[tauri::command]
pub async fn github_sync_now(app: AppHandle) -> Result<serde_json::Value, String> {
    let state = app.state::<AppState>();
    let py = find_helper_python(&state)?;
    let gh = state.config.lock().map_err(|_| "配置锁失败")?.github.clone();
    if gh.repo.trim().is_empty() {
        return Err("请先配置 GitHub 仓库（owner/repo）".to_string());
    }
    let target_dir = if gh.target_dir.trim().is_empty() {
        default_github_target_dir()
    } else {
        gh.target_dir.trim().to_string()
    };
    let manifest_path = github_manifest_path();
    let app_clone = app.clone();

    let result = tauri::async_runtime::spawn_blocking(move || {
        call_github_with_refresh(&py, &gh.auth_mode, &gh.custom_client_id, |tok| {
            serde_json::json!({
                "action": "sync",
                "repo": gh.repo,
                "branch": gh.branch,
                "root_file": gh.root_file,
                "target_dir": target_dir,
                "manifest_path": manifest_path,
                "token": tok,
            })
        })
    })
    .await
    .map_err(|e| format!("同步任务失败: {e}"))??;

    // Register synced ledger as active and persist tree metadata + plugin_dirs.
    let tree_sha = result["tree_sha"].as_str().map(|s| s.to_string());
    let synced_at_ms = result["synced_at_ms"].as_i64();
    let effective_root_path = result["effective_root_path"]
        .as_str()
        .map(|s| s.to_string());
    let plugin_dirs_joined = result["python_dirs"]
        .as_array()
        .map(|arr| {
            arr.iter()
                .filter_map(|v| v.as_str())
                .collect::<Vec<_>>()
                .join(",")
        })
        .filter(|s| !s.is_empty());

    {
        let st = app_clone.state::<AppState>();
        let mut cfg = st.config.lock().map_err(|_| "配置锁失败")?;
        cfg.github.last_synced_tree = tree_sha.clone();
        cfg.github.last_synced_at_ms = synced_at_ms;
        if let Some(root_path) = effective_root_path.as_deref() {
            let entry = add_or_select_ledger(&mut cfg, root_path);
            if let Some(target) = cfg.ledgers.iter_mut().find(|l| l.path == entry.path) {
                if let Some(pd) = plugin_dirs_joined {
                    target.plugin_dirs = Some(pd);
                }
            }
        }
        save_config(&cfg)?;
    }

    diagnostics::log_event(
        "INFO",
        "github-sync",
        &format!(
            "sync complete tree={} downloaded={} skipped={} deleted={}",
            tree_sha.as_deref().unwrap_or(""),
            result["downloaded"].as_u64().unwrap_or(0),
            result["skipped"].as_u64().unwrap_or(0),
            result["deleted"].as_u64().unwrap_or(0),
        ),
    );
    Ok(result)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RemoteServerView {
    pub id: String,
    pub name: String,
    pub url: String,
    pub username: Option<String>,
    pub has_secret: bool,
    pub active: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RemoteTestResult {
    pub ok: bool,
    pub status: Option<u16>,
    pub latency_ms: u64,
    pub message: String,
}

fn validate_remote_url(raw: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    let parsed = reqwest::Url::parse(trimmed).map_err(|e| format!("无效 URL: {e}"))?;
    match parsed.scheme() {
        "https" => Ok(trimmed.to_string()),
        "http" => {
            let host = parsed.host_str().unwrap_or("");
            let is_local = host.eq_ignore_ascii_case("localhost")
                || host == "127.0.0.1"
                || host.starts_with("192.168.")
                || host.starts_with("10.")
                || host.starts_with("172.");
            if is_local {
                Ok(trimmed.to_string())
            } else {
                Err("公网远程 Fava 连接必须使用 https://".to_string())
            }
        }
        other => Err(format!("不支持的协议: {other}（请使用 https://）")),
    }
}

#[tauri::command]
pub fn remote_list(state: State<'_, AppState>) -> Result<Vec<RemoteServerView>, String> {
    let cfg = state.config.lock().map_err(|_| "配置锁失败")?;
    let creds = credentials::load_credentials();
    let active_id = cfg.active_remote_id.as_deref();
    Ok(cfg
        .remote_servers
        .iter()
        .map(|s| RemoteServerView {
            id: s.id.clone(),
            name: s.name.clone(),
            url: s.url.clone(),
            username: s.username.clone(),
            has_secret: creds
                .remote_secrets
                .get(&s.id)
                .is_some_and(|v| !v.is_empty()),
            active: active_id == Some(s.id.as_str()),
        })
        .collect())
}

#[tauri::command]
pub fn remote_save(
    state: State<'_, AppState>,
    id: Option<String>,
    name: String,
    url: String,
    username: Option<String>,
    secret: Option<String>,
) -> Result<String, String> {
    let clean_name = name.trim().to_string();
    if clean_name.is_empty() {
        return Err("服务器名称不能为空".to_string());
    }
    let clean_url = validate_remote_url(&url)?;
    let clean_user = username.and_then(|u| {
        let t = u.trim().to_string();
        if t.is_empty() { None } else { Some(t) }
    });
    let server_id = id
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("remote-{}", rand::random::<u32>()));

    {
        let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        if let Some(existing) = cfg.remote_servers.iter_mut().find(|s| s.id == server_id) {
            existing.name = clean_name;
            existing.url = clean_url;
            existing.username = clean_user;
        } else {
            cfg.remote_servers.push(RemoteFavaEntry {
                id: server_id.clone(),
                name: clean_name,
                url: clean_url,
                username: clean_user,
            });
        }
        save_config(&cfg)?;
    }

    if let Some(sec) = secret {
        let trimmed = sec.trim().to_string();
        if !trimmed.is_empty() {
            let mut creds = credentials::load_credentials();
            creds.remote_secrets.insert(server_id.clone(), trimmed);
            credentials::save_credentials(&creds)?;
        }
    }
    diagnostics::log_event("INFO", "remote", &format!("saved remote server {server_id}"));
    Ok(server_id)
}

#[tauri::command]
pub fn remote_delete(state: State<'_, AppState>, id: String) -> Result<(), String> {
    {
        let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        cfg.remote_servers.retain(|s| s.id != id);
        if cfg.active_remote_id.as_deref() == Some(id.as_str()) {
            cfg.active_remote_id = None;
        }
        save_config(&cfg)?;
    }
    let mut creds = credentials::load_credentials();
    if creds.remote_secrets.remove(&id).is_some() {
        let _ = credentials::save_credentials(&creds);
    }
    diagnostics::log_event("INFO", "remote", &format!("deleted remote server {id}"));
    Ok(())
}

#[tauri::command]
pub async fn remote_test(
    url: String,
    username: Option<String>,
    secret: Option<String>,
    id: Option<String>,
) -> Result<RemoteTestResult, String> {
    let clean_url = validate_remote_url(&url)?;
    let resolved_secret = secret
        .filter(|s| !s.trim().is_empty())
        .or_else(|| {
            id.and_then(|sid| credentials::load_credentials().remote_secrets.get(&sid).cloned())
        });
    tauri::async_runtime::spawn_blocking(move || {
        let client = reqwest::blocking::Client::builder()
            .timeout(std::time::Duration::from_secs(10))
            .build()
            .map_err(|e| format!("无法创建 HTTP 客户端: {e}"))?;
        let started = Instant::now();
        let mut req = client.get(&clean_url);
        if let Some(u) = username.as_deref().filter(|s| !s.trim().is_empty()) {
            req = req.basic_auth(u, resolved_secret.as_deref());
        } else if let Some(tok) = resolved_secret.as_deref().filter(|s| !s.trim().is_empty()) {
            req = req.bearer_auth(tok);
        }
        match req.send() {
            Ok(resp) => {
                let code = resp.status().as_u16();
                let ms = started.elapsed().as_millis() as u64;
                let ok = resp.status().is_success() || code == 401 || code == 302;
                Ok(RemoteTestResult {
                    ok,
                    status: Some(code),
                    latency_ms: ms,
                    message: if code == 401 {
                        "服务可达，但需要认证或凭据不正确 (401)".to_string()
                    } else if resp.status().is_success() {
                        format!("连接成功 (HTTP {code})")
                    } else {
                        format!("收到响应 (HTTP {code})")
                    },
                })
            }
            Err(e) => Ok(RemoteTestResult {
                ok: false,
                status: None,
                latency_ms: started.elapsed().as_millis() as u64,
                message: format!("连接失败: {e}"),
            }),
        }
    })
    .await
    .map_err(|e| format!("测试任务失败: {e}"))?
}

#[tauri::command]
pub fn remote_connect(app: AppHandle, state: State<'_, AppState>, id: String) -> Result<(), String> {
    let target_url = {
        let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        let entry = cfg
            .remote_servers
            .iter()
            .find(|s| s.id == id)
            .ok_or_else(|| "未找到该远程服务器".to_string())?;
        let url = validate_remote_url(&entry.url)?;
        cfg.active_remote_id = Some(id.clone());
        save_config(&cfg)?;
        url
    };
    if let Some(fava_wv) = app.get_webview("fava") {
        let parsed = target_url
            .parse()
            .map_err(|e| format!("无效目标 URL: {e}"))?;
        let _ = fava_wv.navigate(parsed);
    }
    diagnostics::log_event("INFO", "remote", &format!("connected to remote {id}"));
    Ok(())
}

#[tauri::command]
pub fn remote_disconnect(app: AppHandle, state: State<'_, AppState>) -> Result<(), String> {
    {
        let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        cfg.active_remote_id = None;
        save_config(&cfg)?;
    }
    navigate_fava_home(app, state);
    diagnostics::log_event("INFO", "remote", "disconnected remote Fava");
    Ok(())
}

#[tauri::command]
pub async fn backup_pick_save_path(
    app: AppHandle,
    default_name: Option<String>,
) -> Result<Option<String>, String> {
    let file_name = default_name
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| "beanbook-backup.bcaz".to_string());
    let picked = tauri::async_runtime::spawn_blocking(move || {
        app.dialog()
            .file()
            .set_file_name(&file_name)
            .add_filter("Beanbook 备份归档", &["bcaz"])
            .blocking_save_file()
    })
    .await
    .map_err(|e| format!("保存对话框失败: {e}"))?;
    Ok(picked.map(|p| p.to_string()))
}

#[tauri::command]
pub async fn backup_pick_open_path(app: AppHandle) -> Result<Option<String>, String> {
    let picked = tauri::async_runtime::spawn_blocking(move || {
        app.dialog()
            .file()
            .add_filter("Beanbook 备份归档", &["bcaz", "zip"])
            .blocking_pick_file()
    })
    .await
    .map_err(|e| format!("打开对话框失败: {e}"))?;
    Ok(picked.map(|p| p.to_string()))
}

#[tauri::command]
pub async fn backup_create(
    app: AppHandle,
    output_path: String,
    passphrase: Option<String>,
) -> Result<serde_json::Value, String> {
    let state = app.state::<AppState>();
    let py = find_helper_python(&state)?;
    let (ledger_path, ledger_title, engine_versions) = {
        let cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        let active = cfg
            .active_ledger
            .clone()
            .ok_or_else(|| "尚未选择要备份的本地账本".to_string())?;
        let title = cfg
            .ledgers
            .iter()
            .find(|l| l.path == active)
            .map(|l| l.name.clone())
            .unwrap_or_else(|| "Ledger".to_string());
        let vers = state.engine.current_status().versions;
        (active, title, vers)
    };
    let source_dir = Path::new(&ledger_path)
        .parent()
        .ok_or_else(|| "无法确定账本目录".to_string())?
        .to_string_lossy()
        .to_string();
    let root_file = Path::new(&ledger_path)
        .file_name()
        .map(|s| s.to_string_lossy().to_string());

    let mut versions_map = serde_json::Map::new();
    if let Some(vstr) = engine_versions {
        for part in vstr.split_whitespace() {
            if let Some((k, v)) = part.split_once('=') {
                versions_map.insert(k.to_string(), serde_json::Value::String(v.to_string()));
            }
        }
    }

    let payload = serde_json::json!({
        "action": "create",
        "source_dir": source_dir,
        "output_path": output_path.trim(),
        "project_id": "desktop-ledger",
        "project_title": ledger_title,
        "root_file": root_file,
        "app_version": env!("CARGO_PKG_VERSION"),
        "engine_versions": versions_map,
        "passphrase": passphrase.filter(|s| !s.trim().is_empty()),
    });

    let resp = tauri::async_runtime::spawn_blocking(move || {
        engine::run_backup_helper(&py, payload)
    })
    .await
    .map_err(|e| format!("备份任务失败: {e}"))??;

    if resp["ok"].as_bool() == Some(true) {
        diagnostics::log_event("INFO", "backup", "created .bcaz archive");
        Ok(resp["data"].clone())
    } else {
        Err(resp["error"].as_str().unwrap_or("创建备份失败").to_string())
    }
}

#[tauri::command]
pub async fn backup_inspect(
    app: AppHandle,
    archive_path: String,
) -> Result<serde_json::Value, String> {
    let py = find_helper_python(&app.state::<AppState>())?;
    let payload = serde_json::json!({
        "action": "inspect",
        "archive_path": archive_path.trim(),
    });
    let resp = tauri::async_runtime::spawn_blocking(move || {
        engine::run_backup_helper(&py, payload)
    })
    .await
    .map_err(|e| format!("读取备份清单失败: {e}"))??;

    if resp["ok"].as_bool() == Some(true) {
        Ok(resp["data"].clone())
    } else {
        Err(resp["error"].as_str().unwrap_or("读取备份清单失败").to_string())
    }
}

#[tauri::command]
pub async fn backup_restore(
    app: AppHandle,
    archive_path: String,
    target_dir: String,
    passphrase: Option<String>,
    add_as_ledger: bool,
) -> Result<serde_json::Value, String> {
    let py = find_helper_python(&app.state::<AppState>())?;
    let payload = serde_json::json!({
        "action": "restore",
        "archive_path": archive_path.trim(),
        "target_dir": target_dir.trim(),
        "passphrase": passphrase.filter(|s| !s.trim().is_empty()),
    });
    let resp = tauri::async_runtime::spawn_blocking(move || {
        engine::run_backup_helper(&py, payload)
    })
    .await
    .map_err(|e| format!("恢复备份失败: {e}"))??;

    if resp["ok"].as_bool() != Some(true) {
        return Err(resp["error"].as_str().unwrap_or("恢复备份失败").to_string());
    }
    let data = resp["data"].clone();
    if add_as_ledger {
        if let Some(root_path) = data["root_path"].as_str() {
            let state = app.state::<AppState>();
            let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
            add_or_select_ledger(&mut cfg, root_path);
            save_config(&cfg)?;
        }
    }
    diagnostics::log_event("INFO", "backup", "restored .bcaz archive");
    Ok(data)
}

#[tauri::command]
pub fn get_about_info(state: State<'_, AppState>) -> AboutInfo {
    let build_mode = if cfg!(debug_assertions) {
        "debug"
    } else {
        "release"
    }
    .to_string();
    let engine_versions = state.engine.current_status().versions;
    let licences = vec![
        LicenceEntry {
            name: "Beanbook".to_string(),
            licence: "GPL-3.0-or-later".to_string(),
            url: "https://github.com/PintoFi/beanbook".to_string(),
        },
        LicenceEntry {
            name: "Tauri".to_string(),
            licence: "MIT / Apache-2.0".to_string(),
            url: "https://github.com/tauri-apps/tauri".to_string(),
        },
        LicenceEntry {
            name: "Beancount".to_string(),
            licence: "GPL-2.0-only".to_string(),
            url: "https://github.com/beancount/beancount".to_string(),
        },
        LicenceEntry {
            name: "Fava".to_string(),
            licence: "MIT".to_string(),
            url: "https://github.com/beancount/fava".to_string(),
        },
        LicenceEntry {
            name: "reqwest".to_string(),
            licence: "MIT / Apache-2.0".to_string(),
            url: "https://github.com/seanmonstar/reqwest".to_string(),
        },
        LicenceEntry {
            name: "serde / serde_json".to_string(),
            licence: "MIT / Apache-2.0".to_string(),
            url: "https://github.com/serde-rs/serde".to_string(),
        },
    ];
    AboutInfo {
        version: env!("CARGO_PKG_VERSION").to_string(),
        build_mode,
        os: std::env::consts::OS.to_string(),
        arch: std::env::consts::ARCH.to_string(),
        repo_url: "https://github.com/PintoFi/beanbook".to_string(),
        engine_versions,
        licences,
    }
}

#[tauri::command]
pub fn get_diagnostics_logs() -> DiagnosticsLogs {
    DiagnosticsLogs {
        app_log: diagnostics::read_app_logs(),
        startup_log: engine::read_startup_logs_from(&engine::startup_log_path()),
    }
}

#[tauri::command]
pub fn clear_diagnostics_logs() {
    diagnostics::clear_app_logs();
    engine::clear_startup_logs_at(&engine::startup_log_path());
    diagnostics::log_event("INFO", "diagnostics", "logs cleared by user");
}

#[tauri::command]
pub fn build_diagnostics_report(state: State<'_, AppState>) -> String {
    let status = state.engine.current_status();
    let token = state.engine.current_token();
    let extra: Vec<&str> = token.as_deref().into_iter().collect();
    let build_mode = if cfg!(debug_assertions) {
        "debug"
    } else {
        "release"
    };
    diagnostics::build_diagnostic_report(
        env!("CARGO_PKG_VERSION"),
        build_mode,
        status.versions.as_deref(),
        &status.status,
        &engine::read_startup_logs_from(&engine::startup_log_path()),
        &diagnostics::read_app_logs(),
        &extra,
    )
}

#[tauri::command]
pub async fn export_diagnostics_report(app: AppHandle) -> Result<Option<String>, String> {
    let report = {
        let state = app.state::<AppState>();
        build_diagnostics_report(state)
    };
    let app_for_dialog = app.clone();
    let saved = tauri::async_runtime::spawn_blocking(move || {
        app_for_dialog
            .dialog()
            .file()
            .set_file_name("beanbook-desktop-diagnostics.txt")
            .add_filter("文本报告", &["txt"])
            .blocking_save_file()
    })
    .await
    .map_err(|e| format!("保存对话框失败: {e}"))?;

    let Some(file_path) = saved else {
        return Ok(None);
    };
    let path_str = file_path.to_string();
    fs::write(&path_str, report).map_err(|e| format!("写入诊断报告失败: {e}"))?;
    diagnostics::log_event("INFO", "diagnostics", &format!("exported report to {path_str}"));
    Ok(Some(path_str))
}

#[tauri::command]
pub async fn get_storage_info() -> Result<StorageInfo, String> {
    tauri::async_runtime::spawn_blocking(|| {
        let cfg_dir = app_config_dir();
        let eng_dir = engine::engine_dir();
        let managed_dir = app_data_dir().join("env");
        let log_dir = diagnostics::logs_dir();
        let wv2_dir = app_data_dir().join("EBWebView");

        let specs = [
            ("config", "配置文件", cfg_dir, false),
            ("engine", "释放的共享引擎", eng_dir, true),
            ("managed_env", "托管 Python 环境", managed_dir, false),
            ("logs", "日志目录", log_dir, true),
            ("webview2", "WebView2 缓存", wv2_dir, false),
        ];

        let mut total_bytes = 0u64;
        let mut entries = Vec::with_capacity(specs.len());
        for (key, label, path, clearable) in specs {
            let exists = path.exists();
            let bytes = if exists { dir_size(&path) } else { 0 };
            total_bytes = total_bytes.saturating_add(bytes);
            entries.push(StorageEntry {
                key: key.to_string(),
                label: label.to_string(),
                path: path.to_string_lossy().to_string(),
                bytes,
                exists,
                clearable,
            });
        }
        StorageInfo {
            total_bytes,
            entries,
        }
    })
    .await
    .map_err(|e| format!("统计存储占用失败: {e}"))
}

#[tauri::command]
pub fn clear_storage_cache(target: String) -> Result<(), String> {
    match target.as_str() {
        "logs" => {
            diagnostics::clear_app_logs();
            engine::clear_startup_logs_at(&engine::startup_log_path());
            Ok(())
        }
        "engine" => {
            let dir = engine::engine_dir();
            if dir.exists() {
                fs::remove_dir_all(&dir).map_err(|e| format!("清理引擎缓存失败: {e}"))?;
            }
            diagnostics::log_event("INFO", "storage", "cleared engine cache");
            Ok(())
        }
        other => Err(format!("不允许清理的目标: {other}")),
    }
}

#[tauri::command]
pub async fn share_status(app: AppHandle) -> Result<serde_json::Value, String> {
    let eng = app.state::<AppState>().engine.clone();
    tauri::async_runtime::spawn_blocking(move || eng.control_api("GET", "share/status", None))
        .await
        .map_err(|e| format!("查询共享状态失败: {e}"))?
}

#[tauri::command]
pub async fn share_start(
    app: AppHandle,
    host: Option<String>,
    port: Option<u16>,
    username: String,
    password: String,
    allow_edits: bool,
) -> Result<serde_json::Value, String> {
    let eng = app.state::<AppState>().engine.clone();
    let payload = serde_json::json!({
        "host": host.unwrap_or_default(),
        "port": port.unwrap_or(5001),
        "username": username,
        "password": password,
        "allow_edits": allow_edits,
    });
    let res = tauri::async_runtime::spawn_blocking(move || {
        eng.control_api("POST", "share/start", Some(payload))
    })
    .await
    .map_err(|e| format!("启动共享失败: {e}"))?;
    if res.is_ok() {
        diagnostics::log_event("INFO", "share", "LAN sharing started");
    }
    res
}

#[tauri::command]
pub async fn share_stop(app: AppHandle) -> Result<serde_json::Value, String> {
    let eng = app.state::<AppState>().engine.clone();
    let res = tauri::async_runtime::spawn_blocking(move || {
        eng.control_api("POST", "share/stop", Some(serde_json::json!({})))
    })
    .await
    .map_err(|e| format!("停止共享失败: {e}"))?;
    if res.is_ok() {
        diagnostics::log_event("INFO", "share", "LAN sharing stopped");
    }
    res
}

#[tauri::command]
pub async fn entry_meta(app: AppHandle) -> Result<serde_json::Value, String> {
    let eng = app.state::<AppState>().engine.clone();
    tauri::async_runtime::spawn_blocking(move || eng.control_api("GET", "entry/meta", None))
        .await
        .map_err(|e| format!("读取记账元数据失败: {e}"))?
}

#[tauri::command]
pub async fn entry_append(
    app: AppHandle,
    payload: serde_json::Value,
) -> Result<serde_json::Value, String> {
    let eng = app.state::<AppState>().engine.clone();
    let res = tauri::async_runtime::spawn_blocking(move || {
        eng.control_api("POST", "entry/append", Some(payload))
    })
    .await
    .map_err(|e| format!("写入分录失败: {e}"))?;
    if res.is_ok() {
        diagnostics::log_event("INFO", "quickadd", "appended transaction entry");
    }
    res
}

#[tauri::command]
pub async fn pick_python_script(app: AppHandle) -> Result<Option<String>, String> {
    let picked = tauri::async_runtime::spawn_blocking(move || {
        app.dialog()
            .file()
            .add_filter("Python 脚本", &["py"])
            .blocking_pick_file()
    })
    .await
    .map_err(|e| format!("文件选择失败: {e}"))?;
    Ok(picked.map(|p| p.to_string()))
}

#[tauri::command]
pub async fn script_run(
    app: AppHandle,
    script_path: String,
    timeout_seconds: f64,
    handle: String,
) -> Result<serde_json::Value, String> {
    let eng = app.state::<AppState>().engine.clone();
    let http_timeout = if timeout_seconds <= 0.0 {
        600u64
    } else {
        (timeout_seconds.ceil() as u64).saturating_add(30).max(30)
    };
    let payload = serde_json::json!({
        "script_path": script_path,
        "timeout_seconds": timeout_seconds,
        "handle": handle,
    });
    let res = tauri::async_runtime::spawn_blocking(move || {
        eng.control_api_with_timeout("POST", "script/run", Some(payload), http_timeout)
    })
    .await
    .map_err(|e| format!("运行脚本失败: {e}"))?;
    diagnostics::log_event("INFO", "script", &format!("script finished ok={}", res.is_ok()));
    res
}

#[tauri::command]
pub async fn script_cancel(app: AppHandle, handle: String) -> Result<serde_json::Value, String> {
    let eng = app.state::<AppState>().engine.clone();
    let payload = serde_json::json!({ "handle": handle });
    tauri::async_runtime::spawn_blocking(move || {
        eng.control_api("POST", "script/cancel", Some(payload))
    })
    .await
    .map_err(|e| format!("取消脚本失败: {e}"))?
}

#[tauri::command]
pub fn open_in_editor(path: String, editor: Option<String>) -> Result<(), String> {
    let target = Path::new(&path);
    if !target.exists() {
        return Err(format!("路径不存在: {path}"));
    }
    if editor.as_deref() == Some("vscode") {
        let code_bin = python_env::find_in_path("code.cmd")
            .or_else(|| python_env::find_in_path("code.exe"));
        let Some(bin) = code_bin else {
            return Err("未在系统 PATH 中找到 VS Code（code.cmd / code.exe）。".to_string());
        };
        let mut cmd = Command::new(bin);
        cmd.arg(target);
        apply_no_window(&mut cmd);
        cmd.spawn()
            .map_err(|e| format!("无法启动 VS Code: {e}"))?;
        return Ok(());
    }
    #[cfg(target_os = "windows")]
    {
        let mut cmd = Command::new("cmd.exe");
        cmd.args(["/C", "start", "", &path]);
        apply_no_window(&mut cmd);
        cmd.spawn()
            .map_err(|e| format!("无法使用默认程序打开: {e}"))?;
    }
    Ok(())
}

#[tauri::command]
pub async fn document_pick_file(app: AppHandle) -> Result<Option<String>, String> {
    let picked = tauri::async_runtime::spawn_blocking(move || {
        app.dialog()
            .file()
            .add_filter(
                "票据与文档",
                &["pdf", "png", "jpg", "jpeg", "webp", "txt", "csv"],
            )
            .blocking_pick_file()
    })
    .await
    .map_err(|e| format!("文件选择失败: {e}"))?;
    Ok(picked.map(|p| p.to_string()))
}

fn sanitize_filename(name: &str) -> String {
    let cleaned: String = name
        .chars()
        .map(|c| {
            if matches!(c, '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*') || c.is_control()
            {
                '_'
            } else {
                c
            }
        })
        .collect();
    let trimmed = cleaned.trim().trim_matches('.');
    if trimmed.is_empty() {
        "document".to_string()
    } else {
        trimmed.to_string()
    }
}

#[tauri::command]
pub fn document_file_copy(
    state: State<'_, AppState>,
    source_path: String,
    account: String,
    date: String,
) -> Result<serde_json::Value, String> {
    let src = Path::new(source_path.trim());
    if !src.is_file() {
        return Err(format!("源文件不存在: {source_path}"));
    }
    let clean_date = date.trim();
    let date_ok = clean_date.len() == 10
        && clean_date.as_bytes()[4] == b'-'
        && clean_date.as_bytes()[7] == b'-'
        && clean_date
            .bytes()
            .enumerate()
            .all(|(i, b)| i == 4 || i == 7 || b.is_ascii_digit());
    if !date_ok {
        return Err("日期格式必须为 YYYY-MM-DD".to_string());
    }
    let segs: Vec<String> = account
        .trim()
        .split(':')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| {
            if s == "." || s == ".." {
                Err("账户名不能包含 . 或 ..".to_string())
            } else {
                Ok(sanitize_filename(s))
            }
        })
        .collect::<Result<Vec<_>, _>>()?;
    if segs.is_empty() {
        return Err("请填写有效的目标账户名（如 Expenses:Food）".to_string());
    }

    let base_dir = ledger_dir(&state)?;
    let mut dest_dir = base_dir.join("documents");
    for seg in &segs {
        dest_dir = dest_dir.join(seg);
    }
    fs::create_dir_all(&dest_dir).map_err(|e| format!("无法创建归档目录: {e}"))?;

    let orig_name = src
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("receipt.pdf");
    let safe_name = sanitize_filename(orig_name);
    let base_file_name = format!("{clean_date}.{safe_name}");
    let mut dest_path = dest_dir.join(&base_file_name);

    if dest_path.exists() {
        let stem = Path::new(&safe_name)
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("file");
        let ext = Path::new(&safe_name)
            .extension()
            .and_then(|s| s.to_str())
            .map(|e| format!(".{e}"))
            .unwrap_or_default();
        let mut idx = 2u32;
        while dest_path.exists() && idx < 1000 {
            dest_path = dest_dir.join(format!("{clean_date}.{stem}-{idx}{ext}"));
            idx += 1;
        }
    }

    fs::copy(src, &dest_path).map_err(|e| format!("复制文件失败: {e}"))?;
    let rel = dest_path
        .strip_prefix(&base_dir)
        .unwrap_or(&dest_path)
        .to_string_lossy()
        .replace('\\', "/");
    diagnostics::log_event("INFO", "documents", &format!("filed document -> {rel}"));
    Ok(serde_json::json!({
        "dest_path": dest_path.to_string_lossy().to_string(),
        "dest_dir": dest_dir.to_string_lossy().to_string(),
        "relative_path": rel,
    }))
}

fn ledger_templates_file(state: &AppState) -> Result<String, String> {
    let active = state
        .config
        .lock()
        .map_err(|_| "配置锁失败")?
        .active_ledger
        .clone()
        .ok_or_else(|| "尚未选择账本文件".to_string())?;
    let mut hash = 14695981039346656037u64; // FNV-1a 64-bit
    for b in active.to_ascii_lowercase().bytes() {
        hash ^= b as u64;
        hash = hash.wrapping_mul(1099511628211);
    }
    let path = app_data_dir()
        .join("templates")
        .join(format!("{hash:016x}.templates"));
    Ok(path.to_string_lossy().to_string())
}

async fn call_templates_action(
    app: &AppHandle,
    mut payload: serde_json::Value,
) -> Result<serde_json::Value, String> {
    let state = app.state::<AppState>();
    let py = find_helper_python(&state)?;
    let fp = ledger_templates_file(&state)?;
    if let Some(obj) = payload.as_object_mut() {
        obj.insert("file_path".to_string(), serde_json::Value::String(fp));
    }
    let resp = tauri::async_runtime::spawn_blocking(move || {
        engine::run_templates_helper(&py, payload)
    })
    .await
    .map_err(|e| format!("模板任务失败: {e}"))??;
    if resp["ok"].as_bool() == Some(true) {
        Ok(resp["data"].clone())
    } else {
        Err(resp["error"].as_str().unwrap_or("模板操作失败").to_string())
    }
}

#[tauri::command]
pub async fn templates_list(app: AppHandle) -> Result<serde_json::Value, String> {
    call_templates_action(&app, serde_json::json!({ "action": "list" })).await
}

#[tauri::command]
pub async fn templates_save(
    app: AppHandle,
    template: serde_json::Value,
) -> Result<serde_json::Value, String> {
    call_templates_action(
        &app,
        serde_json::json!({ "action": "save", "template": template }),
    )
    .await
}

#[tauri::command]
pub async fn templates_delete(app: AppHandle, name: String) -> Result<serde_json::Value, String> {
    call_templates_action(
        &app,
        serde_json::json!({ "action": "delete", "name": name }),
    )
    .await
}

#[tauri::command]
pub async fn templates_due(app: AppHandle) -> Result<serde_json::Value, String> {
    call_templates_action(&app, serde_json::json!({ "action": "due" })).await
}

#[tauri::command]
pub async fn templates_mark_handled(
    app: AppHandle,
    name: String,
    handled_through: String,
) -> Result<serde_json::Value, String> {
    call_templates_action(
        &app,
        serde_json::json!({
            "action": "mark_handled",
            "name": name,
            "handled_through": handled_through,
        }),
    )
    .await
}

fn apply_fava_theme_to_webview(app: &AppHandle, theme: &str) {
    let Some(fava_wv) = app.get_webview("fava") else {
        return;
    };
    let dark_rules = "html{filter:invert(0.9) hue-rotate(180deg);background:#141210;}img,svg,canvas,video{filter:invert(1) hue-rotate(180deg);}";
    let js = match theme {
        "dark" => format!(
            "(()=>{{let s=document.getElementById('beanbook-fava-theme');if(!s){{s=document.createElement('style');s.id='beanbook-fava-theme';(document.head||document.documentElement).appendChild(s);}}s.textContent={:?};}})();",
            dark_rules
        ),
        "system" => format!(
            "(()=>{{let s=document.getElementById('beanbook-fava-theme');if(!s){{s=document.createElement('style');s.id='beanbook-fava-theme';(document.head||document.documentElement).appendChild(s);}}s.textContent={:?};}})();",
            format!("@media (prefers-color-scheme: dark){{{dark_rules}}}")
        ),
        _ => "(()=>{const s=document.getElementById('beanbook-fava-theme');if(s)s.remove();})();".to_string(),
    };
    let _ = fava_wv.eval(&js);
}

#[tauri::command]
pub fn sync_fava_theme(app: AppHandle, state: State<'_, AppState>) {
    let theme = state
        .config
        .lock()
        .map(|c| c.theme.clone())
        .unwrap_or_else(|_| "system".to_string());
    apply_fava_theme_to_webview(&app, &theme);
}

#[cfg(test)]
mod reload_nav_tests {
    use super::*;

    #[test]
    fn extracts_dashboard_path_query_and_fragment_for_matching_local_engine() {
        let base = "http://127.0.0.1:51234/%E5%A4%A7%E8%81%AA%E6%98%8E/";
        let current = "http://127.0.0.1:51234/%E5%A4%A7%E8%81%AA%E6%98%8E/extension/FavaDashboards/?dashboard=_strc_investment-strc-&time=2026-12-24#top";
        assert_eq!(
            extract_fava_relative_target(current, Some(base)).as_deref(),
            Some("/%E5%A4%A7%E8%81%AA%E6%98%8E/extension/FavaDashboards/?dashboard=_strc_investment-strc-&time=2026-12-24#top")
        );
    }

    #[test]
    fn rejects_non_local_mismatched_port_blank_and_internal_auth_urls() {
        let base = Some("http://127.0.0.1:51234/ledger/");
        assert_eq!(extract_fava_relative_target("about:blank", base), None);
        assert_eq!(
            extract_fava_relative_target("https://remote.example.com/ledger/balance_sheet/", base),
            None
        );
        assert_eq!(
            extract_fava_relative_target("http://127.0.0.1:59999/ledger/balance_sheet/", base),
            None
        );
        assert_eq!(
            extract_fava_relative_target("http://127.0.0.1:51234/__beanbook_auth?token=abc&next=/ledger/", base),
            None
        );
        assert_eq!(
            extract_fava_relative_target("http://127.0.0.1:51234/__beanbook_api/health", base),
            None
        );
        assert_eq!(
            extract_fava_relative_target("http://127.0.0.1:51234/", base),
            None
        );
    }

    #[test]
    fn rebases_preserved_target_when_ledger_slug_changes() {
        let old_base = Some("http://127.0.0.1:51234/old-slug/");
        let new_base = Some("http://127.0.0.1:54321/new-slug/");
        assert_eq!(
            rebase_preserved_target(
                "/old-slug/extension/FavaDashboards/?dashboard=_strc_investment-strc-",
                old_base,
                new_base
            ),
            "/new-slug/extension/FavaDashboards/?dashboard=_strc_investment-strc-"
        );
    }

    #[test]
    fn builds_auth_nav_url_preferring_preserved_target_over_default_report() {
        let auth = "http://127.0.0.1:54321/__beanbook_auth?token=tok123&next=%2Fslug%2F";
        let base = Some("http://127.0.0.1:54321/slug/");
        let preserved = Some("/slug/extension/FavaDashboards/?dashboard=_strc_investment-strc-&time=2026-12-24");

        let with_preserved = build_auth_nav_url(auth, base, preserved, "balance_sheet/");
        assert_eq!(
            with_preserved,
            format!(
                "http://127.0.0.1:54321/__beanbook_auth?token=tok123&next={}",
                url_encode_minimal(preserved.unwrap())
            )
        );

        let fallback = build_auth_nav_url(auth, base, None, "balance_sheet/");
        assert_eq!(
            fallback,
            format!(
                "http://127.0.0.1:54321/__beanbook_auth?token=tok123&next={}",
                url_encode_minimal("/slug/balance_sheet/")
            )
        );
    }

    #[test]
    fn extracts_fava_subpath_relative_to_ledger_slug() {
        let base = Some("http://127.0.0.1:18500/%E5%A4%A7%E8%81%AA%E6%98%8E/");
        assert_eq!(
            extract_fava_subpath(
                "http://127.0.0.1:18500/%E5%A4%A7%E8%81%AA%E6%98%8E/extension/FavaDashboards/?dashboard=_strc_investment-strc-&time=2026-12-24",
                base
            )
            .as_deref(),
            Some("extension/FavaDashboards/?dashboard=_strc_investment-strc-&time=2026-12-24")
        );
        assert_eq!(
            extract_fava_subpath(
                "http://127.0.0.1:18500/%E5%A4%A7%E8%81%AA%E6%98%8E/",
                base
            )
            .as_deref(),
            Some("")
        );
        assert_eq!(
            extract_fava_subpath(
                "http://127.0.0.1:18500/%E5%A4%A7%E8%81%AA%E6%98%8E/balance_sheet/",
                base
            )
            .as_deref(),
            Some("balance_sheet/")
        );
    }
}
