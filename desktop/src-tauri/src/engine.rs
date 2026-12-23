use crate::config::app_data_dir;
use crate::python_env::apply_no_window;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use std::fs;
use std::io::{BufRead, BufReader};
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::{Arc, Mutex};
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
        "desktop_server.py",
        include_str!("../../python/desktop_server.py"),
    ),
];

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EngineStatus {
    pub status: String, // "idle" | "starting" | "ready" | "error"
    pub port: Option<u16>,
    pub slug: Option<String>,
    pub auth_url: Option<String>,
    pub base_url: Option<String>,
    pub python_path: Option<String>,
    pub versions: Option<String>,
    pub total_ms: Option<u64>,
    pub message: Option<String>,
}

impl Default for EngineStatus {
    fn default() -> Self {
        Self {
            status: "idle".to_string(),
            port: None,
            slug: None,
            auth_url: None,
            base_url: None,
            python_path: None,
            versions: None,
            total_ms: None,
            message: None,
        }
    }
}

struct RunningProcess {
    child: Child,
    stdin: Option<ChildStdin>,
}

#[derive(Default)]
pub struct EngineManager {
    inner: Mutex<Option<RunningProcess>>,
    pub status: Mutex<EngineStatus>,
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
        if let Ok(mut st) = self.status.lock() {
            *st = EngineStatus::default();
        }
    }

    pub fn start(
        self: &Arc<Self>,
        app: &AppHandle,
        python_path: &str,
        ledger_path: &str,
        plugin_dirs: Option<&str>,
        poll_watcher: bool,
    ) -> Result<EngineStatus, String> {
        self.stop();

        let launcher = extract_engine_files(&engine_dir())?;
        let token = generate_token();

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
        cmd.env("PYTHONUTF8", "1");
        cmd.env("PYTHONIOENCODING", "utf-8");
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

        // Keep draining stdout so prints from plugins/Fava never hit BrokenPipeError.
        std::thread::spawn(move || {
            let mut discard = String::new();
            while let Ok(n) = reader.read_line(&mut discard) {
                if n == 0 {
                    break;
                }
                discard.clear();
            }
        });

        if let Some(v) = ready_payload {
            let status = EngineStatus {
                status: "ready".to_string(),
                port: v["port"].as_u64().map(|p| p as u16),
                slug: v["slug"].as_str().map(|s| s.to_string()),
                auth_url: v["auth_url"].as_str().map(|s| s.to_string()),
                base_url: v["base_url"].as_str().map(|s| s.to_string()),
                python_path: Some(python_path.to_string()),
                versions: v["versions"].as_str().map(|s| s.to_string()),
                total_ms: v["total_ms"].as_u64(),
                message: None,
            };

            if let Ok(mut guard) = self.inner.lock() {
                *guard = Some(RunningProcess { child, stdin });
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
        let _ = fs::remove_dir_all(&dir);
    }
}
