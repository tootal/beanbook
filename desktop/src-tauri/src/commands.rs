use crate::config::{add_or_select_ledger, save_config, AppConfig};
use crate::engine::{self, EngineManager, EngineStatus};
use crate::python_env::{self, apply_no_window, PythonEnvReport};
use serde::{Deserialize, Serialize};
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
    crate::layout_webviews(&app, open);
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
    tauri::async_runtime::spawn_blocking(move || {
        python_env::install_managed_env(&|line| {
            let _ = app_clone.emit("setup-log", line.to_string());
        })
    })
    .await
    .map_err(|e| format!("安装任务失败: {e}"))?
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
pub fn remove_ledger(state: State<'_, AppState>, path: String) -> Result<(), String> {
    let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
    cfg.ledgers.retain(|l| l.path != path);
    if cfg.active_ledger.as_deref() == Some(path.as_str()) {
        cfg.active_ledger = cfg.ledgers.first().map(|l| l.path.clone());
    }
    save_config(&cfg)
}

#[tauri::command]
pub fn open_ledger_folder(path: String) -> Result<(), String> {
    let target = Path::new(&path)
        .parent()
        .unwrap_or_else(|| Path::new(&path));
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
    minimize_to_tray: bool,
    poll_watcher: bool,
    launch_at_startup: bool,
) -> Result<(), String> {
    apply_windows_autostart(launch_at_startup)?;
    let mut cfg = state.config.lock().map_err(|_| "配置锁失败")?;
    cfg.minimize_to_tray = minimize_to_tray;
    cfg.poll_watcher = poll_watcher;
    cfg.launch_at_startup = launch_at_startup;
    save_config(&cfg)
}

pub fn start_active_engine_internal(app: &AppHandle) -> Result<EngineStatus, String> {
    let state = app.state::<AppState>();
    let (ledger_path, plugin_dirs, override_py, last_py, custom_py, poll_watcher) = {
        let cfg = state.config.lock().map_err(|_| "配置锁失败")?;
        let active = cfg
            .active_ledger
            .clone()
            .ok_or_else(|| "尚未选择账本文件".to_string())?;
        let entry = cfg.ledgers.iter().find(|l| l.path == active);
        let plugins = entry.and_then(|l| l.plugin_dirs.clone());
        let override_py = entry.and_then(|l| l.python_override.clone());
        let last_py = entry.and_then(|l| l.last_python.clone());
        (active, plugins, override_py, last_py, cfg.custom_python.clone(), cfg.poll_watcher)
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
        if let Some(fava_wv) = app.get_webview("fava") {
            if let Ok(url) = auth_url.parse() {
                let _ = fava_wv.navigate(url);
            }
        }
    }
    Ok(status)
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
        cfg.active_ledger = Some(path);
        save_config(&cfg)?;
    }
    tauri::async_runtime::spawn_blocking(move || start_active_engine_internal(&app))
        .await
        .map_err(|e| format!("切换账本任务失败: {e}"))?
}

#[tauri::command]
pub fn navigate_fava_home(app: AppHandle, state: State<'_, AppState>) {
    if let Some(url_str) = state.engine.current_status().base_url {
        if let Some(fava_wv) = app.get_webview("fava") {
            if let Ok(url) = url_str.parse() {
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
            format!(
                "{}（{} 项未提交变更）",
                lines[0],
                lines.len() - 1
            )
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
