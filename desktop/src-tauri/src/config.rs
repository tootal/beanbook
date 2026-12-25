use crate::navigation::{normalize_nav_mode, SidebarNavItem};
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LedgerEntry {
    pub name: String,
    pub path: String,
    #[serde(default)]
    pub python_override: Option<String>,
    #[serde(default)]
    pub last_python: Option<String>,
    #[serde(default)]
    pub plugin_dirs: Option<String>,
    #[serde(default = "default_sidebar_mode")]
    pub sidebar_mode: String,
    #[serde(default)]
    pub sidebar_items: Vec<SidebarNavItem>,
}

fn default_sidebar_mode() -> String {
    "ledger".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GitHubConfig {
    #[serde(default = "default_github_auth_mode")]
    pub auth_mode: String, // "none" | "oauth" | "pat"
    #[serde(default)]
    pub oauth_login: Option<String>,
    #[serde(default)]
    pub repo: String,
    #[serde(default = "default_branch")]
    pub branch: String,
    #[serde(default = "default_root_file")]
    pub root_file: String,
    #[serde(default)]
    pub target_dir: String,
    #[serde(default)]
    pub custom_client_id: String,
    #[serde(default)]
    pub last_synced_tree: Option<String>,
    #[serde(default)]
    pub last_synced_at_ms: Option<i64>,
}

fn default_github_auth_mode() -> String {
    "none".to_string()
}

fn default_branch() -> String {
    "main".to_string()
}

fn default_root_file() -> String {
    "index.bean".to_string()
}

impl Default for GitHubConfig {
    fn default() -> Self {
        Self {
            auth_mode: default_github_auth_mode(),
            oauth_login: None,
            repo: String::new(),
            branch: default_branch(),
            root_file: default_root_file(),
            target_dir: String::new(),
            custom_client_id: String::new(),
            last_synced_tree: None,
            last_synced_at_ms: None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RemoteFavaEntry {
    pub id: String,
    pub name: String,
    pub url: String,
    #[serde(default)]
    pub username: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AppConfig {
    #[serde(default)]
    pub ledgers: Vec<LedgerEntry>,
    #[serde(default)]
    pub active_ledger: Option<String>,
    #[serde(default)]
    pub custom_python: Option<String>,
    #[serde(default = "default_true")]
    pub minimize_to_tray: bool,
    #[serde(default = "default_true")]
    pub poll_watcher: bool,
    #[serde(default)]
    pub launch_at_startup: bool,
    #[serde(default = "default_true")]
    pub fixed_port: bool,
    #[serde(default = "default_theme")]
    pub theme: String,
    #[serde(default = "default_language")]
    pub language: String,
    #[serde(default)]
    pub default_report: String,
    #[serde(default)]
    pub sidebar_collapsed: bool,
    #[serde(default)]
    pub global_sidebar_items: Vec<SidebarNavItem>,
    #[serde(default)]
    pub github: GitHubConfig,
    #[serde(default)]
    pub remote_servers: Vec<RemoteFavaEntry>,
    #[serde(default)]
    pub active_remote_id: Option<String>,
}

fn default_true() -> bool {
    true
}

fn default_theme() -> String {
    "system".to_string()
}

fn default_language() -> String {
    "zh-CN".to_string()
}

impl Default for AppConfig {
    fn default() -> Self {
        Self {
            ledgers: Vec::new(),
            active_ledger: None,
            custom_python: None,
            minimize_to_tray: true,
            poll_watcher: true,
            launch_at_startup: false,
            fixed_port: true,
            theme: default_theme(),
            language: default_language(),
            default_report: String::new(),
            sidebar_collapsed: false,
            global_sidebar_items: Vec::new(),
            github: GitHubConfig::default(),
            remote_servers: Vec::new(),
            active_remote_id: None,
        }
    }
}

pub fn app_config_dir() -> PathBuf {
    dirs::config_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("BeanbookDesktop")
}

pub fn app_data_dir() -> PathBuf {
    dirs::data_local_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("BeanbookDesktop")
}

pub fn config_file_path() -> PathBuf {
    app_config_dir().join("config.json")
}

pub fn load_config() -> AppConfig {
    load_config_from(&config_file_path())
}

pub fn load_config_from(path: &Path) -> AppConfig {
    match fs::read_to_string(path) {
        Ok(content) => serde_json::from_str(&content).unwrap_or_default(),
        Err(_) => AppConfig::default(),
    }
}

pub fn save_config(cfg: &AppConfig) -> Result<(), String> {
    save_config_to(&config_file_path(), cfg)
}

pub fn save_config_to(path: &Path, cfg: &AppConfig) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("无法创建配置目录: {e}"))?;
    }
    let json = serde_json::to_string_pretty(cfg).map_err(|e| format!("配置序列化失败: {e}"))?;
    fs::write(path, json).map_err(|e| format!("无法写入配置: {e}"))
}

pub fn derive_ledger_name(path: &Path) -> String {
    let stem = path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("ledger");
    if stem.eq_ignore_ascii_case("index") || stem.eq_ignore_ascii_case("main") {
        if let Some(parent_name) = path
            .parent()
            .and_then(|p| p.file_name())
            .and_then(|s| s.to_str())
        {
            return format!("{parent_name} ({stem})");
        }
    }
    stem.to_string()
}

pub fn add_or_select_ledger(cfg: &mut AppConfig, raw_path: &str) -> LedgerEntry {
    let normalized = PathBuf::from(raw_path)
        .canonicalize()
        .map(|p| clean_windows_verbatim(p))
        .unwrap_or_else(|_| PathBuf::from(raw_path));
    let path_str = normalized.to_string_lossy().to_string();

    if let Some(existing) = cfg
        .ledgers
        .iter()
        .find(|l| l.path.eq_ignore_ascii_case(&path_str))
        .cloned()
    {
        cfg.active_ledger = Some(existing.path.clone());
        return existing;
    }

    let entry = LedgerEntry {
        name: derive_ledger_name(&normalized),
        path: path_str.clone(),
        python_override: None,
        last_python: None,
        plugin_dirs: None,
        sidebar_mode: normalize_nav_mode("ledger"),
        sidebar_items: Vec::new(),
    };
    cfg.ledgers.push(entry.clone());
    cfg.active_ledger = Some(path_str);
    entry
}

pub fn clean_windows_verbatim(path: PathBuf) -> PathBuf {
    let s = path.to_string_lossy();
    if let Some(stripped) = s.strip_prefix(r"\\?\") {
        PathBuf::from(stripped)
    } else {
        path
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip_config_file() {
        let dir = std::env::temp_dir().join(format!("beanbook-cfg-test-{}", rand::random::<u32>()));
        let path = dir.join("config.json");
        let mut cfg = AppConfig::default();
        add_or_select_ledger(&mut cfg, r"C:\tmp\myledger\index.bean");
        cfg.ledgers[0].last_python = Some(r"C:\tmp\myledger\.venv\Scripts\python.exe".to_string());
        cfg.minimize_to_tray = false;
        cfg.launch_at_startup = true;

        save_config_to(&path, &cfg).expect("save should succeed");
        let loaded = load_config_from(&path);
        assert_eq!(loaded.ledgers.len(), 1);
        assert_eq!(loaded.ledgers[0].name, "myledger (index)");
        assert_eq!(
            loaded.ledgers[0].last_python.as_deref(),
            Some(r"C:\tmp\myledger\.venv\Scripts\python.exe")
        );
        assert!(!loaded.minimize_to_tray);
        assert!(loaded.poll_watcher);
        assert!(loaded.launch_at_startup);
        assert!(loaded.fixed_port);
        assert_eq!(loaded.theme, "system");
        assert_eq!(loaded.language, "zh-CN");
        assert_eq!(loaded.default_report, "");
        assert!(!loaded.sidebar_collapsed);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn deserializes_legacy_config_with_new_defaults() {
        let legacy = r#"{
            "ledgers": [],
            "active_ledger": null,
            "custom_python": null,
            "minimize_to_tray": false,
            "poll_watcher": true
        }"#;
        let loaded: AppConfig = serde_json::from_str(legacy).expect("legacy json should parse");
        assert!(!loaded.minimize_to_tray);
        assert!(loaded.poll_watcher);
        assert!(loaded.fixed_port);
        assert_eq!(loaded.theme, "system");
        assert_eq!(loaded.language, "zh-CN");
        assert_eq!(loaded.default_report, "");
        assert!(!loaded.sidebar_collapsed);
    }

    #[test]
    fn derive_name_prefers_parent_for_index_bean() {
        assert_eq!(
            derive_ledger_name(Path::new(r"C:\Users\me\ledger\index.bean")),
            "ledger (index)"
        );
        assert_eq!(
            derive_ledger_name(Path::new(r"C:\Users\me\family.bean")),
            "family"
        );
    }
}
