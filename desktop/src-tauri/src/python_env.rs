use crate::config::app_data_dir;
use serde::{Deserialize, Serialize};
use std::fs;
use std::io::{BufRead, BufReader, Read};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

#[cfg(target_os = "windows")]
use std::os::windows::process::CommandExt;

#[cfg(target_os = "windows")]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

const UV_ZIP_URL: &str =
    "https://github.com/astral-sh/uv/releases/latest/download/uv-x86_64-pc-windows-msvc.zip";

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PythonCandidate {
    pub source: String,
    pub path: String,
    pub usable: bool,
    pub python_version: Option<String>,
    pub has_cheroot: bool,
    pub has_dashboards: bool,
    pub reason: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PythonEnvReport {
    pub selected: Option<PythonCandidate>,
    pub candidates: Vec<PythonCandidate>,
    pub managed_env_dir: String,
}

pub fn managed_env_dir() -> PathBuf {
    app_data_dir().join("env").join(".venv")
}

pub fn managed_env_python() -> PathBuf {
    managed_env_dir().join("Scripts").join("python.exe")
}

pub fn managed_uv_exe() -> PathBuf {
    app_data_dir().join("bin").join("uv.exe")
}

pub fn apply_no_window(cmd: &mut Command) {
    #[cfg(target_os = "windows")]
    cmd.creation_flags(CREATE_NO_WINDOW);
}

pub fn collect_candidate_paths(
    ledger_path: Option<&str>,
    custom_python: Option<&str>,
) -> Vec<(String, PathBuf)> {
    let mut raw: Vec<(String, PathBuf)> = Vec::new();

    if let Some(ledger) = ledger_path {
        if let Some(mut dir) = Path::new(ledger).parent() {
            for level in 0..3 {
                for venv_name in [".venv", "venv"] {
                    let candidate = dir.join(venv_name).join("Scripts").join("python.exe");
                    if candidate.is_file() {
                        let label = if level == 0 {
                            format!("账本 {venv_name}")
                        } else {
                            format!("上级目录 {venv_name}")
                        };
                        raw.push((label, candidate));
                    }
                }
                match dir.parent() {
                    Some(p) => dir = p,
                    None => break,
                }
            }
        }
    }

    if let Some(custom) = custom_python {
        let trimmed = custom.trim();
        if !trimmed.is_empty() {
            raw.push(("自定义 Python".to_string(), PathBuf::from(trimmed)));
        }
    }

    if let Some(sys_python) = find_in_path("python.exe") {
        raw.push(("系统 PATH Python".to_string(), sys_python));
    }

    let managed = managed_env_python();
    if managed.is_file() {
        raw.push(("Beanbook 托管环境".to_string(), managed));
    }

    // Deduplicate case-insensitively while preserving priority order.
    let mut out: Vec<(String, PathBuf)> = Vec::new();
    for (label, path) in raw {
        let key = path.to_string_lossy().to_ascii_lowercase();
        if !out
            .iter()
            .any(|(_, p)| p.to_string_lossy().to_ascii_lowercase() == key)
        {
            out.push((label, path));
        }
    }
    out
}

pub fn find_any_python(ledger_path: Option<&str>, custom_python: Option<&str>) -> Option<String> {
    if let Some(custom) = custom_python {
        let trimmed = custom.trim();
        if !trimmed.is_empty() && Path::new(trimmed).is_file() {
            return Some(trimmed.to_string());
        }
    }
    for (_, path) in collect_candidate_paths(ledger_path, custom_python) {
        if path.is_file() {
            return Some(path.to_string_lossy().to_string());
        }
    }
    None
}

pub fn find_in_path(exe_name: &str) -> Option<PathBuf> {
    let path_var = std::env::var_os("PATH")?;
    for dir in std::env::split_paths(&path_var) {
        let candidate = dir.join(exe_name);
        if candidate.is_file() {
            return Some(candidate);
        }
    }
    None
}

fn probe_python(source: String, path: PathBuf) -> PythonCandidate {
    let path_str = path.to_string_lossy().to_string();
    if !path.is_file() {
        return PythonCandidate {
            source,
            path: path_str,
            usable: false,
            python_version: None,
            has_cheroot: false,
            has_dashboards: false,
            reason: Some("文件不存在".to_string()),
        };
    }

    let script = r#"
import importlib.util, json, platform
def has(name):
    return importlib.util.find_spec(name) is not None
print(json.dumps({
    "version": platform.python_version(),
    "beancount": has("beancount"),
    "fava": has("fava"),
    "cheroot": has("cheroot"),
    "dashboards": has("fava_dashboards"),
}))
"#;

    let mut cmd = Command::new(&path);
    cmd.args(["-c", script])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    apply_no_window(&mut cmd);

    let output = match cmd.output() {
        Ok(o) => o,
        Err(e) => {
            return PythonCandidate {
                source,
                path: path_str,
                usable: false,
                python_version: None,
                has_cheroot: false,
                has_dashboards: false,
                reason: Some(format!("无法执行: {e}")),
            }
        }
    };

    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
        return PythonCandidate {
            source,
            path: path_str,
            usable: false,
            python_version: None,
            has_cheroot: false,
            has_dashboards: false,
            reason: Some(if stderr.is_empty() {
                "执行失败".to_string()
            } else {
                stderr
            }),
        };
    }

    let stdout = String::from_utf8_lossy(&output.stdout);
    let parsed: Result<serde_json::Value, _> = serde_json::from_str(stdout.trim());
    match parsed {
        Ok(v) => {
            let has_beancount = v["beancount"].as_bool().unwrap_or(false);
            let has_fava = v["fava"].as_bool().unwrap_or(false);
            let usable = has_beancount && has_fava;
            let mut missing = Vec::new();
            if !has_beancount {
                missing.push("beancount");
            }
            if !has_fava {
                missing.push("fava");
            }
            PythonCandidate {
                source,
                path: path_str,
                usable,
                python_version: v["version"].as_str().map(|s| s.to_string()),
                has_cheroot: v["cheroot"].as_bool().unwrap_or(false),
                has_dashboards: v["dashboards"].as_bool().unwrap_or(false),
                reason: if usable {
                    None
                } else {
                    Some(format!("缺少依赖: {}", missing.join(", ")))
                },
            }
        }
        Err(e) => PythonCandidate {
            source,
            path: path_str,
            usable: false,
            python_version: None,
            has_cheroot: false,
            has_dashboards: false,
            reason: Some(format!("探测输出解析失败: {e}")),
        },
    }
}

pub fn detect_python_env(
    ledger_path: Option<&str>,
    custom_python: Option<&str>,
) -> PythonEnvReport {
    let entries = collect_candidate_paths(ledger_path, custom_python);
    let mut candidates = Vec::new();
    let mut selected = None;

    for (source, path) in entries {
        let info = probe_python(source, path);
        if selected.is_none() && info.usable {
            selected = Some(info.clone());
        }
        candidates.push(info);
    }

    PythonEnvReport {
        selected,
        candidates,
        managed_env_dir: managed_env_dir().to_string_lossy().to_string(),
    }
}

fn ensure_uv<F: Fn(&str)>(log: &F) -> Result<PathBuf, String> {
    if let Some(existing) = find_in_path("uv.exe") {
        log(&format!("复用系统已有 uv: {}", existing.display()));
        return Ok(existing);
    }

    let local_uv = managed_uv_exe();
    if local_uv.is_file() {
        log(&format!("复用已下载的 uv: {}", local_uv.display()));
        return Ok(local_uv);
    }

    if let Some(parent) = local_uv.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("无法创建 bin 目录: {e}"))?;
    }

    log("未检测到 uv，正在从 GitHub 下载独立 uv.exe…");
    let client = reqwest::blocking::Client::builder()
        .timeout(std::time::Duration::from_secs(120))
        .build()
        .map_err(|e| format!("创建下载客户端失败: {e}"))?;

    let mut resp = client
        .get(UV_ZIP_URL)
        .send()
        .map_err(|e| format!("下载 uv 失败: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("下载 uv 返回 HTTP {}", resp.status()));
    }

    let mut zip_bytes = Vec::new();
    resp.read_to_end(&mut zip_bytes)
        .map_err(|e| format!("读取 uv 压缩包失败: {e}"))?;

    let cursor = std::io::Cursor::new(zip_bytes);
    let mut archive =
        zip::ZipArchive::new(cursor).map_err(|e| format!("解析 uv zip 失败: {e}"))?;

    let mut extracted = false;
    for i in 0..archive.len() {
        let mut entry = archive
            .by_index(i)
            .map_err(|e| format!("读取 zip 条目失败: {e}"))?;
        let name = entry.name().to_string();
        if name.eq_ignore_ascii_case("uv.exe") || name.ends_with("/uv.exe") {
            let mut out_file =
                fs::File::create(&local_uv).map_err(|e| format!("创建 uv.exe 失败: {e}"))?;
            std::io::copy(&mut entry, &mut out_file)
                .map_err(|e| format!("解压 uv.exe 失败: {e}"))?;
            extracted = true;
            break;
        }
    }

    if !extracted {
        return Err("uv 压缩包中未找到 uv.exe".to_string());
    }
    log(&format!("uv.exe 已准备就绪: {}", local_uv.display()));
    Ok(local_uv)
}

fn run_streamed<F: Fn(&str)>(
    exe: &Path,
    args: &[&str],
    log: &F,
) -> Result<(), String> {
    log(&format!("> {} {}", exe.display(), args.join(" ")));
    let mut cmd = Command::new(exe);
    cmd.args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    apply_no_window(&mut cmd);

    let mut child = cmd.spawn().map_err(|e| format!("启动命令失败: {e}"))?;

    if let Some(stdout) = child.stdout.take() {
        let reader = BufReader::new(stdout);
        for line in reader.lines().map_while(Result::ok) {
            if !line.trim().is_empty() {
                log(&line);
            }
        }
    }
    if let Some(stderr) = child.stderr.take() {
        let reader = BufReader::new(stderr);
        for line in reader.lines().map_while(Result::ok) {
            if !line.trim().is_empty() {
                log(&line);
            }
        }
    }

    let status = child.wait().map_err(|e| format!("等待命令完成失败: {e}"))?;
    if !status.success() {
        return Err(format!("命令失败，退出码 {:?}", status.code()));
    }
    Ok(())
}

pub fn install_managed_env<F: Fn(&str)>(log: &F) -> Result<String, String> {
    let uv = ensure_uv(log)?;
    let env_dir = managed_env_dir();
    if let Some(parent) = env_dir.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("无法创建环境目录: {e}"))?;
    }

    let env_dir_str = env_dir.to_string_lossy().to_string();
    let py_path = managed_env_python();
    let py_str = py_path.to_string_lossy().to_string();

    log("正在安装独立 Python 3.13…");
    run_streamed(&uv, &["python", "install", "3.13"], log)?;

    log(&format!("正在创建隔离虚拟环境: {env_dir_str}"));
    run_streamed(
        &uv,
        &["venv", "--python", "3.13", "--allow-existing", &env_dir_str],
        log,
    )?;

    log("正在安装 beancount, fava, cheroot, fava-dashboards…");
    run_streamed(
        &uv,
        &[
            "pip",
            "install",
            "--python",
            &py_str,
            "beancount",
            "fava",
            "cheroot",
            "fava-dashboards",
        ],
        log,
    )?;

    Ok(py_str)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn candidate_priority_prefers_ledger_venv_before_custom() {
        let dir = std::env::temp_dir().join(format!("beanbook-env-test-{}", rand::random::<u32>()));
        let ledger_dir = dir.join("myledger");
        let venv_scripts = ledger_dir.join(".venv").join("Scripts");
        fs::create_dir_all(&venv_scripts).unwrap();
        let venv_py = venv_scripts.join("python.exe");
        fs::write(&venv_py, b"").unwrap();
        let ledger_file = ledger_dir.join("index.bean");
        fs::write(&ledger_file, b"").unwrap();

        let candidates = collect_candidate_paths(
            Some(&ledger_file.to_string_lossy()),
            Some(r"C:\custom\python.exe"),
        );
        assert_eq!(candidates[0].0, "账本 .venv");
        assert_eq!(candidates[0].1, venv_py);
        assert_eq!(candidates[1].0, "自定义 Python");

        let _ = fs::remove_dir_all(&dir);
    }
}
