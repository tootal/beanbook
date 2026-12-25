use crate::config::app_data_dir;
use crate::diagnostics;
use crate::python_env::apply_no_window;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use std::fs;
use std::io::{BufRead, BufReader};
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::{Arc, Mutex};
use std::time::{Instant, SystemTime, UNIX_EPOCH};
use tauri::{AppHandle, Emitter};

/// Embedded single-source-of-truth Python engine files from Beanbook Android's engine-local.
const ENGINE_FILES: &[(&str, &str)] = &[
    (
        "engine.py",
        include_str!("../../../engine-local/src/main/python/engine.py"),
    ),
    (
        "extension_state.py",
        include_str!("../../../engine-local/src/main/python/extension_state.py"),
    ),
    (
        "ledger.py",
        include_str!("../../../engine-local/src/main/python/ledger.py"),
    ),
    (
        "loaded_ledger.py",
        include_str!("../../../engine-local/src/main/python/loaded_ledger.py"),
    ),
    (
        "plugins.py",
        include_str!("../../../engine-local/src/main/python/plugins.py"),
    ),
    (
        "sharing.py",
        include_str!("../../../engine-local/src/main/python/sharing.py"),
    ),
    (
        "source_saves.py",
        include_str!("../../../engine-local/src/main/python/source_saves.py"),
    ),
    (
        "writer.py",
        include_str!("../../../engine-local/src/main/python/writer.py"),
    ),
    (
        "_nossl.py",
        include_str!("../../../engine-local/src/main/python/_nossl.py"),
    ),
    (
        "backup.py",
        include_str!("../../../engine-local/src/main/python/backup.py"),
    ),
    (
        "templates.py",
        include_str!("../../../engine-local/src/main/python/templates.py"),
    ),
    (
        "github_sync.py",
        include_str!("../../../engine-local/src/main/python/github_sync.py"),
    ),
    (
        "desktop_server.py",
        include_str!("../../python/desktop_server.py"),
    ),
];

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EngineStatus {
    pub status: String, // "idle" | "starting" | "ready" | "error"
    pub port: Option<u16>,
    pub port_mode: Option<String>,
    pub slug: Option<String>,
    pub auth_url: Option<String>,
    pub base_url: Option<String>,
    pub python_path: Option<String>,
    pub versions: Option<String>,
    pub import_ms: Option<u64>,
    pub fava_app_ms: Option<u64>,
    pub total_ms: Option<u64>,
    pub message: Option<String>,
}

impl Default for EngineStatus {
    fn default() -> Self {
        Self {
            status: "idle".to_string(),
            port: None,
            port_mode: None,
            slug: None,
            auth_url: None,
            base_url: None,
            python_path: None,
            versions: None,
            import_ms: None,
            fava_app_ms: None,
            total_ms: None,
            message: None,
        }
    }
}

pub fn startup_log_path() -> PathBuf {
    app_data_dir().join("logs").join("startup.log")
}

pub fn append_startup_log_to(path: &Path, line: &str) {
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let mut lines: Vec<String> = fs::read_to_string(path)
        .map(|s| s.lines().map(|l| l.to_string()).collect())
        .unwrap_or_default();
    lines.push(line.to_string());
    if lines.len() > 150 {
        let keep_from = lines.len() - 150;
        lines = lines.split_off(keep_from);
    }
    let _ = fs::write(path, format!("{}\n", lines.join("\n")));
}

pub fn read_startup_logs_from(path: &Path) -> String {
    fs::read_to_string(path).unwrap_or_default()
}

pub fn clear_startup_logs_at(path: &Path) {
    let _ = fs::remove_file(path);
}

fn unix_timestamp_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

struct RunningProcess {
    child: Child,
    stdin: Option<ChildStdin>,
}

#[derive(Default)]
pub struct EngineManager {
    start_lock: Mutex<()>,
    inner: Mutex<Option<RunningProcess>>,
    pub status: Mutex<EngineStatus>,
    session_token: Mutex<Option<String>>,
}

pub fn engine_dir() -> PathBuf {
    app_data_dir().join("engine")
}

pub fn extract_engine_files(target_dir: &Path) -> Result<PathBuf, String> {
    fs::create_dir_all(target_dir).map_err(|e| format!("无法创建引擎目录: {e}"))?;
    for (name, content) in ENGINE_FILES {
        let dest = target_dir.join(name);
        // Avoid rewriting identical bytes so Python bytecode cache stays valid.
        let needs_write = match fs::read_to_string(&dest) {
            Ok(existing) => existing != *content,
            Err(_) => true,
        };
        if needs_write {
            fs::write(&dest, content)
                .map_err(|e| format!("无法释放引擎文件 {name}: {e}"))?;
        }
    }
    Ok(target_dir.join("desktop_server.py"))
}

/// Runs a single stdlib-only helper action (`--github-cmd` or `--backup-cmd`) via stdin JSON.
pub fn run_helper_cmd(
    python_path: &str,
    flag: &str,
    payload: serde_json::Value,
    tag: &str,
) -> Result<serde_json::Value, String> {
    use std::io::Write;
    let launcher = extract_engine_files(&engine_dir())?;
    let mut cmd = Command::new(python_path);
    cmd.arg(&launcher)
        .arg(flag)
        .env("PYTHONUTF8", "1")
        .env("PYTHONIOENCODING", "utf-8")
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    apply_no_window(&mut cmd);

    let mut child = cmd
        .spawn()
        .map_err(|e| format!("无法启动 Python 助手 ({flag}, {python_path}): {e}"))?;
    let body = serde_json::to_vec(&payload).map_err(|e| format!("请求序列化失败: {e}"))?;
    if let Some(mut stdin) = child.stdin.take() {
        stdin
            .write_all(&body)
            .map_err(|e| format!("写入助手请求失败: {e}"))?;
    }
    let out = child
        .wait_with_output()
        .map_err(|e| format!("等待 Python 助手失败: {e}"))?;
    let stdout = String::from_utf8_lossy(&out.stdout).trim().to_string();
    let stderr = String::from_utf8_lossy(&out.stderr).trim().to_string();
    if stdout.is_empty() {
        let msg = if stderr.is_empty() {
            format!("{tag} 助手未返回输出")
        } else {
            format!("{tag} 助手异常退出：{stderr}")
        };
        diagnostics::log_event("ERROR", tag, &msg);
        return Err(msg);
    }
    let parsed: serde_json::Value = serde_json::from_str(&stdout).map_err(|e| {
        let msg = format!("解析 {tag} 响应失败: {e} ({stdout})");
        diagnostics::log_event("ERROR", tag, &msg);
        msg
    })?;
    Ok(parsed)
}

/// Runs a single stdlib-only GitHub sync action via `desktop_server.py --github-cmd`.
/// Payload is sent over stdin so tokens never appear on the process command line.
pub fn run_github_helper(
    python_path: &str,
    payload: serde_json::Value,
) -> Result<serde_json::Value, String> {
    run_helper_cmd(python_path, "--github-cmd", payload, "github-sync")
}

/// Runs a single stdlib-only `.bcaz` backup action via `desktop_server.py --backup-cmd`.
pub fn run_backup_helper(
    python_path: &str,
    payload: serde_json::Value,
) -> Result<serde_json::Value, String> {
    run_helper_cmd(python_path, "--backup-cmd", payload, "backup")
}

/// Runs a single stdlib-only entry templates action via `desktop_server.py --templates-cmd`.
pub fn run_templates_helper(
    python_path: &str,
    payload: serde_json::Value,
) -> Result<serde_json::Value, String> {
    run_helper_cmd(python_path, "--templates-cmd", payload, "templates")
}

fn generate_token() -> String {
    let mut bytes = [0u8; 32];
    rand::rng().fill_bytes(&mut bytes);
    let mut s = String::with_capacity(64);
    for b in bytes {
        s.push_str(&format!("{b:02x}"));
    }
    s
}

impl EngineManager {
    pub fn current_status(&self) -> EngineStatus {
        self.status
            .lock()
            .map(|s| s.clone())
            .unwrap_or_default()
    }

    pub fn mark_starting(&self, app: &AppHandle) {
        if let Ok(mut st) = self.status.lock() {
            *st = EngineStatus {
                status: "starting".to_string(),
                message: Some("正在加载账本…".to_string()),
                ..Default::default()
            };
            let _ = app.emit("engine-status", st.clone());
        }
    }

    pub fn stop(&self) {
        if let Ok(mut guard) = self.inner.lock() {
            if let Some(mut proc) = guard.take() {
                // Closing stdin triggers graceful shutdown inside desktop_server.py.
                drop(proc.stdin.take());
                // Give it a brief moment, then ensure termination.
                for _ in 0..10 {
                    if let Ok(Some(_)) = proc.child.try_wait() {
                        break;
                    }
                    std::thread::sleep(std::time::Duration::from_millis(80));
                }
                let _ = proc.child.kill();
                let _ = proc.child.wait();
            }
        }
        if let Ok(mut tok) = self.session_token.lock() {
            *tok = None;
        }
        if let Ok(mut st) = self.status.lock() {
            *st = EngineStatus::default();
        }
    }

    pub fn current_token(&self) -> Option<String> {
        self.session_token.lock().ok().and_then(|g| g.clone())
    }

    pub fn control_api(
        &self,
        method: &str,
        path: &str,
        body: Option<serde_json::Value>,
    ) -> Result<serde_json::Value, String> {
        self.control_api_with_timeout(method, path, body, 15)
    }

    pub fn control_api_with_timeout(
        &self,
        method: &str,
        path: &str,
        body: Option<serde_json::Value>,
        timeout_secs: u64,
    ) -> Result<serde_json::Value, String> {
        let port = self
            .current_status()
            .port
            .ok_or_else(|| "引擎尚未启动，无法执行控制操作".to_string())?;
        let token = self
            .current_token()
            .ok_or_else(|| "引擎会话令牌不可用".to_string())?;
        let clean_path = path.trim_start_matches('/');
        let url = format!("http://127.0.0.1:{port}/__beanbook_api/{clean_path}");
        let client = reqwest::blocking::Client::builder()
            .timeout(std::time::Duration::from_secs(timeout_secs.max(5)))
            .no_proxy()
            .build()
            .map_err(|e| format!("无法创建本地控制客户端: {e}"))?;

        let mut req = match method {
            "GET" => client.get(&url),
            "POST" => client.post(&url),
            other => return Err(format!("不支持的方法: {other}")),
        };
        req = req.header("X-Beanbook-Token", &token);
        if let Some(payload) = body {
            let text = serde_json::to_string(&payload).map_err(|e| format!("序列化失败: {e}"))?;
            req = req
                .header("Content-Type", "application/json; charset=utf-8")
                .body(text);
        }

        let resp = req.send().map_err(|e| format!("请求本地引擎 API 失败: {e}"))?;
        let status = resp.status();
        let raw = resp
            .text()
            .map_err(|e| format!("读取本地引擎响应失败: {e}"))?;
        let parsed: serde_json::Value = serde_json::from_str(&raw)
            .unwrap_or_else(|_| serde_json::json!({ "ok": status.is_success(), "error": raw }));
        if !status.is_success() {
            let msg = parsed["error"]
                .as_str()
                .unwrap_or("本地引擎操作失败")
                .to_string();
            diagnostics::log_event(
                "WARN",
                "control-api",
                &format!("{method} /{clean_path} -> {status}: {msg}"),
            );
            return Err(msg);
        }
        Ok(parsed)
    }

    pub fn start(
        self: &Arc<Self>,
        app: &AppHandle,
        python_path: &str,
        ledger_path: &str,
        plugin_dirs: Option<&str>,
        poll_watcher: bool,
        fixed_port: bool,
    ) -> Result<EngineStatus, String> {
        let _start_guard = self.start_lock.lock().map_err(|_| "启动锁失败")?;
        self.stop();

        let rust_started = Instant::now();
        let launcher = extract_engine_files(&engine_dir())?;
        let token = generate_token();
        diagnostics::log_event(
            "INFO",
            "engine",
            &format!("starting ledger={ledger_path} python={python_path} poll={poll_watcher} fixed_port={fixed_port}"),
        );

        {
            let mut st = self.status.lock().map_err(|_| "状态锁失败")?;
            *st = EngineStatus {
                status: "starting".to_string(),
                python_path: Some(python_path.to_string()),
                message: Some("正在加载账本…".to_string()),
                ..Default::default()
            };
            let _ = app.emit("engine-status", st.clone());
        }

        let mut cmd = Command::new(python_path);
        cmd.arg(&launcher)
            .arg("--ledger")
            .arg(ledger_path)
            .arg("--token")
            .arg(&token)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());

        if let Some(dirs) = plugin_dirs {
            if !dirs.trim().is_empty() {
                cmd.arg("--plugin-dirs").arg(dirs.trim());
            }
        }
        if !poll_watcher {
            cmd.arg("--no-poll-watcher");
        }
        if !fixed_port {
            cmd.arg("--preferred-port").arg("0");
        }
        cmd.env("PYTHONUTF8", "1");
        cmd.env("PYTHONIOENCODING", "utf-8");
        cmd.env(
            "BEANBOOK_DESKTOP_CACHE_DIR",
            app_data_dir().join("cache").join("responses"),
        );
        apply_no_window(&mut cmd);

        let mut child = cmd.spawn().map_err(|e| {
            let msg = format!("无法启动 Python 引擎 ({python_path}): {e}");
            self.set_error(app, &msg);
            msg
        })?;

        let stdin = child.stdin.take();
        let stdout = child.stdout.take().ok_or_else(|| {
            let _ = child.kill();
            "无法读取引擎输出".to_string()
        })?;
        let stderr = child.stderr.take();

        let stderr_buf = Arc::new(Mutex::new(String::new()));
        if let Some(err_stream) = stderr {
            let buf_clone = stderr_buf.clone();
            std::thread::spawn(move || {
                let reader = BufReader::new(err_stream);
                for line in reader.lines().map_while(Result::ok) {
                    let trimmed = line.trim();
                    if !trimmed.is_empty() {
                        diagnostics::log_event("WARN", "python-stderr", trimmed);
                    }
                    if let Ok(mut b) = buf_clone.lock() {
                        if b.len() < 8192 {
                            b.push_str(&line);
                            b.push('\n');
                        }
                    }
                }
            });
        }

        let mut reader = BufReader::new(stdout);
        let mut ready_payload: Option<serde_json::Value> = None;
        let mut error_payload: Option<String> = None;
        let mut line = String::new();

        while let Ok(n) = reader.read_line(&mut line) {
            if n == 0 {
                break;
            }
            let trimmed = line.trim_end();
            if let Some(json_str) = trimmed.strip_prefix("BEANBOOK_READY:") {
                ready_payload = serde_json::from_str(json_str).ok();
                break;
            }
            if let Some(json_str) = trimmed.strip_prefix("BEANBOOK_ERROR:") {
                if let Ok(v) = serde_json::from_str::<serde_json::Value>(json_str) {
                    let e = v["error"].as_str().unwrap_or("未知错误");
                    let tb = v["traceback"].as_str().unwrap_or("");
                    error_payload = Some(format!("{e}\n{tb}").trim().to_string());
                } else {
                    error_payload = Some(json_str.to_string());
                }
                break;
            }
            line.clear();
        }

        // Drain stdout and record structured request timing lines into startup.log.
        std::thread::spawn(move || {
            let mut buf = String::new();
            while let Ok(n) = reader.read_line(&mut buf) {
                if n == 0 {
                    break;
                }
                if let Some(json_str) = buf.trim_end().strip_prefix("BEANBOOK_REQ:") {
                    if let Ok(v) = serde_json::from_str::<serde_json::Value>(json_str) {
                        let method = v["method"].as_str().unwrap_or("GET");
                        let path = v["path"].as_str().unwrap_or("");
                        let cache = v["cache"].as_str().unwrap_or("?");
                        let status = v["status"].as_i64().unwrap_or(0);
                        let ms = v["ms"].as_u64().unwrap_or(0);
                        let bytes = v["bytes"].as_u64().unwrap_or(0);
                        let q = v["q"].as_str().unwrap_or("");
                        let line = if q.is_empty() {
                            format!(
                                "[{}] REQ {} {} status={} cache={} ms={} bytes={}",
                                unix_timestamp_secs(),
                                method,
                                path,
                                status,
                                cache,
                                ms,
                                bytes
                            )
                        } else {
                            format!(
                                "[{}] REQ {} {} status={} cache={} ms={} bytes={} q={}",
                                unix_timestamp_secs(),
                                method,
                                path,
                                status,
                                cache,
                                ms,
                                bytes,
                                q
                            )
                        };
                        append_startup_log_to(&startup_log_path(), &line);
                    }
                }
                buf.clear();
            }
        });

        if let Some(v) = ready_payload {
            let rust_wall_ms = rust_started.elapsed().as_millis() as u64;
            let status = EngineStatus {
                status: "ready".to_string(),
                port: v["port"].as_u64().map(|p| p as u16),
                port_mode: v["port_mode"].as_str().map(|s| s.to_string()),
                slug: v["slug"].as_str().map(|s| s.to_string()),
                auth_url: v["auth_url"].as_str().map(|s| s.to_string()),
                base_url: v["base_url"].as_str().map(|s| s.to_string()),
                python_path: Some(python_path.to_string()),
                versions: v["versions"].as_str().map(|s| s.to_string()),
                import_ms: v["import_ms"].as_u64(),
                fava_app_ms: v["fava_app_ms"].as_u64(),
                total_ms: v["total_ms"].as_u64(),
                message: None,
            };

            let ledger_name = Path::new(ledger_path)
                .file_name()
                .and_then(|s| s.to_str())
                .unwrap_or(ledger_path);
            let log_line = format!(
                "[{}] READY ledger={} port={}({}) import_ms={} fava_app_ms={} engine_total_ms={} rust_wall_ms={} python={}",
                unix_timestamp_secs(),
                ledger_name,
                status.port.unwrap_or(0),
                status.port_mode.as_deref().unwrap_or("unknown"),
                status.import_ms.unwrap_or(0),
                status.fava_app_ms.unwrap_or(0),
                status.total_ms.unwrap_or(0),
                rust_wall_ms,
                python_path
            );
            append_startup_log_to(&startup_log_path(), &log_line);
            diagnostics::log_event(
                "INFO",
                "engine",
                &format!(
                    "ready port={}({}) total_ms={} rust_wall_ms={} versions={}",
                    status.port.unwrap_or(0),
                    status.port_mode.as_deref().unwrap_or("unknown"),
                    status.total_ms.unwrap_or(0),
                    rust_wall_ms,
                    status.versions.as_deref().unwrap_or("unknown")
                ),
            );

            if let Ok(mut guard) = self.inner.lock() {
                *guard = Some(RunningProcess { child, stdin });
            }
            if let Ok(mut tok) = self.session_token.lock() {
                *tok = Some(token);
            }
            if let Ok(mut st) = self.status.lock() {
                *st = status.clone();
            }
            let _ = app.emit("engine-status", status.clone());
            return Ok(status);
        }

        let _ = child.kill();
        let _ = child.wait();
        let err_tail = stderr_buf
            .lock()
            .map(|b| b.clone())
            .unwrap_or_default();
        let msg = error_payload.unwrap_or_else(|| {
            if err_tail.trim().is_empty() {
                "引擎进程提前退出，未返回就绪信号。".to_string()
            } else {
                format!("引擎进程启动失败：\n{err_tail}")
            }
        });
        self.set_error(app, &msg);
        Err(msg)
    }

    fn set_error(&self, app: &AppHandle, message: &str) {
        diagnostics::log_event("ERROR", "engine", message);
        if let Ok(mut st) = self.status.lock() {
            *st = EngineStatus {
                status: "error".to_string(),
                message: Some(message.to_string()),
                ..Default::default()
            };
            let _ = app.emit("engine-status", st.clone());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracts_all_embedded_engine_files() {
        let dir =
            std::env::temp_dir().join(format!("beanbook-extract-test-{}", rand::random::<u32>()));
        let launcher = extract_engine_files(&dir).expect("extract should succeed");
        assert!(launcher.is_file());
        assert!(dir.join("engine.py").is_file());
        assert!(dir.join("plugins.py").is_file());
        assert!(dir.join("source_saves.py").is_file());
        assert!(dir.join("_nossl.py").is_file());
        assert!(dir.join("backup.py").is_file());
        assert!(dir.join("templates.py").is_file());
        assert!(dir.join("github_sync.py").is_file());
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn startup_log_caps_at_150_lines_and_clears() {
        let dir =
            std::env::temp_dir().join(format!("beanbook-log-test-{}", rand::random::<u32>()));
        let log_file = dir.join("logs").join("startup.log");
        for i in 0..160 {
            append_startup_log_to(&log_file, &format!("line-{i}"));
        }
        let content = read_startup_logs_from(&log_file);
        let lines: Vec<&str> = content.lines().collect();
        assert_eq!(lines.len(), 150);
        assert_eq!(lines[0], "line-10");
        assert_eq!(lines[149], "line-159");

        clear_startup_logs_at(&log_file);
        assert!(read_startup_logs_from(&log_file).is_empty());
        let _ = fs::remove_dir_all(&dir);
    }
}
