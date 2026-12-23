use crate::config::{
    add_or_select_ledger, app_config_dir, app_data_dir, save_config, AppConfig,
};
use crate::diagnostics;
use crate::engine::{self, EngineManager, EngineStatus};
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
    FullState { config, engine }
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
    state: State<'_, AppState>,
    prefs: PreferencesInput,
) -> Result<(), String> {
    apply_windows_autostart(prefs.launch_at_startup)?;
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
    save_config(&cfg)
}

pub fn start_active_engine_internal(app: &AppHandle) -> Result<EngineStatus, String> {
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
        let nav_url = if default_report.trim().is_empty() {
            auth_url
        } else if let Some(base_url) = status.base_url.as_deref() {
            let target = build_fava_url(base_url, &default_report);
            if let Some(idx) = auth_url.find("&next=") {
                if let Ok(parsed) = reqwest::Url::parse(&target) {
                    let next_path = parsed.path();
                    format!(
                        "{}&next={}",
                        &auth_url[..idx],
                        url_encode_minimal(next_path)
                    )
                } else {
                    auth_url
                }
            } else {
                auth_url
            }
        } else {
            auth_url
        };

        if let Some(fava_wv) = app.get_webview("fava") {
            if let Ok(url) = nav_url.parse() {
                let _ = fava_wv.navigate(url);
            }
        }
    }
    Ok(status)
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
    tauri::async_runtime::spawn_blocking(move || start_active_engine_internal(&app))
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
