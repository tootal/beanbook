use crate::config::AppConfig;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::HashSet;
use std::fs;
use std::path::Path;

pub const SYNC_FILE_NAME: &str = ".beanbook-sync.json";
pub const NAV_CONFIG_VERSION: i64 = 2;
pub const MAX_DESKTOP_SIDEBAR_ITEMS: usize = 20;
pub const DASHBOARDS_PREFIX: &str = "extension/FavaDashboards";

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct SidebarNavItem {
    pub id: String,
    pub label: String,
    #[serde(default = "default_icon_key")]
    pub icon: String,
    /// Relative Fava subpath (e.g. `balance_sheet/`, `extension/FavaDashboards/?dashboard=_overview-`).
    /// Empty string with `builtin = Some("home")` represents the ledger default home report.
    #[serde(default)]
    pub path: String,
    #[serde(default)]
    pub builtin: Option<String>,
}

fn default_icon_key() -> String {
    "bar_chart".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct LedgerNavParsed {
    pub items: Vec<SidebarNavItem>,
    pub source_section: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SidebarNavigationState {
    pub mode: String, // "ledger" | "custom" | "global" | "default"
    pub items: Vec<SidebarNavItem>,
    pub active_source: String,
    pub has_ledger_config: bool,
    pub ledger_source_section: Option<String>,
    pub ledger_items: Vec<SidebarNavItem>,
    pub ledger_error: Option<String>,
    pub custom_items: Vec<SidebarNavItem>,
    pub global_items: Vec<SidebarNavItem>,
    pub default_items: Vec<SidebarNavItem>,
    pub sync_file_path: Option<String>,
}

pub fn normalize_nav_mode(raw: &str) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "custom" => "custom".to_string(),
        "global" => "global".to_string(),
        "default" => "default".to_string(),
        _ => "ledger".to_string(),
    }
}

pub fn normalize_icon_key(raw: &str) -> String {
    let key = raw.trim().to_ascii_lowercase();
    match key.as_str() {
        "bar_chart" | "trending_up" | "pie_chart" | "wallet" | "savings" | "show_chart"
        | "description" | "folder" | "star" | "home" | "balance_sheet" | "income" | "journal"
        | "dashboard" => key,
        _ => "bar_chart".to_string(),
    }
}

pub fn default_desktop_sidebar_items() -> Vec<SidebarNavItem> {
    vec![
        SidebarNavItem {
            id: "builtin.home".to_string(),
            label: "首页 / 默认".to_string(),
            icon: "home".to_string(),
            path: String::new(),
            builtin: Some("home".to_string()),
        },
        SidebarNavItem {
            id: "builtin.balances".to_string(),
            label: "资产负债".to_string(),
            icon: "balance_sheet".to_string(),
            path: "balance_sheet/".to_string(),
            builtin: Some("balances".to_string()),
        },
        SidebarNavItem {
            id: "builtin.income".to_string(),
            label: "损益表".to_string(),
            icon: "income".to_string(),
            path: "income_statement/".to_string(),
            builtin: Some("income".to_string()),
        },
        SidebarNavItem {
            id: "builtin.journal".to_string(),
            label: "流水明细".to_string(),
            icon: "journal".to_string(),
            path: "journal/".to_string(),
            builtin: Some("journal".to_string()),
        },
        SidebarNavItem {
            id: "builtin.dashboards".to_string(),
            label: "仪表盘".to_string(),
            icon: "dashboard".to_string(),
            path: "extension/FavaDashboards/".to_string(),
            builtin: Some("dashboards".to_string()),
        },
    ]
}

fn percent_encode_query_value(input: &str) -> String {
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

pub fn normalize_dashboard_id(raw: &str) -> String {
    let trimmed = raw.trim();
    let value = if let Some(idx) = trimmed.find("dashboard=") {
        let after = &trimmed[idx + "dashboard=".len()..];
        let after = after.split('&').next().unwrap_or(after);
        after.split('#').next().unwrap_or(after)
    } else {
        trimmed
    };
    percent_decode_utf8(value).trim().to_string()
}

fn percent_decode_utf8(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(hex) = std::str::from_utf8(&bytes[i + 1..i + 3]) {
                if let Ok(val) = u8::from_str_radix(hex, 16) {
                    out.push(val);
                    i += 3;
                    continue;
                }
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8(out).unwrap_or_else(|_| input.to_string())
}

pub fn dashboard_path(dashboard_id: &str) -> String {
    let clean = normalize_dashboard_id(dashboard_id);
    format!("{DASHBOARDS_PREFIX}/?dashboard={}", percent_encode_query_value(&clean))
}

fn standard_report_path(raw: &str) -> Option<(&'static str, &'static str, &'static str)> {
    let clean = raw.trim().trim_start_matches('/').to_ascii_lowercase();
    match clean.as_str() {
        "income_statement" | "income_statement/" => Some(("income_statement/", "损益表", "income")),
        "balance_sheet" | "balance_sheet/" => Some(("balance_sheet/", "资产负债", "balance_sheet")),
        "trial_balance" | "trial_balance/" => Some(("trial_balance/", "试算表", "bar_chart")),
        "journal" | "journal/" => Some(("journal/", "流水明细", "journal")),
        "holdings" | "holdings/" => Some(("holdings/", "持仓", "pie_chart")),
        "commodities" | "commodities/" => Some(("commodities/", "通货", "show_chart")),
        "documents" | "documents/" => Some(("documents/", "凭证文档", "folder")),
        "events" | "events/" => Some(("events/", "事件", "description")),
        "statistics" | "statistics/" => Some(("statistics/", "统计", "bar_chart")),
        "editor" | "editor/" => Some(("editor/", "编辑器", "description")),
        "query" | "query/" => Some(("query/", "查询", "description")),
        "options" | "options/" => Some(("options/", "选项", "description")),
        "dashboards" | "extension/favadashboards" | "extension/favadashboards/" => {
            Some(("extension/FavaDashboards/", "仪表盘", "dashboard"))
        }
        _ => None,
    }
}

pub fn sanitize_sidebar_items(input: Vec<SidebarNavItem>) -> Vec<SidebarNavItem> {
    let mut seen_ids = HashSet::new();
    let mut out = Vec::new();
    for (idx, item) in input.into_iter().enumerate() {
        if out.len() >= MAX_DESKTOP_SIDEBAR_ITEMS {
            break;
        }
        let label = item.label.trim().to_string();
        let path = item.path.trim().trim_start_matches('/').to_string();
        let is_home = item.builtin.as_deref() == Some("home") && path.is_empty();
        if label.is_empty() || (!is_home && path.is_empty()) {
            continue;
        }
        let mut id = item.id.trim().to_string();
        if id.is_empty() {
            id = format!("custom.item.{idx}");
        }
        if !seen_ids.insert(id.clone()) {
            continue;
        }
        out.push(SidebarNavItem {
            id,
            label,
            icon: normalize_icon_key(&item.icon),
            path,
            builtin: item.builtin.filter(|b| !b.trim().is_empty()),
        });
    }
    out
}

fn parse_nav_array(items_json: &[Value], section_name: &str) -> Result<Vec<SidebarNavItem>, String> {
    let mut parsed = Vec::new();
    for (idx, node) in items_json.iter().enumerate() {
        let obj = node
            .as_object()
            .ok_or_else(|| format!("{section_name} 第 {} 项必须是 JSON 对象", idx + 1))?;
        let raw_page = obj
            .get("page")
            .and_then(Value::as_str)
            .map(str::trim)
            .unwrap_or("");
        if raw_page.is_empty() {
            return Err(format!("{section_name} 第 {} 项缺少 page 字段", idx + 1));
        }
        let page = raw_page.to_ascii_lowercase();
        // Mobile-only "more" tab is intentionally omitted on desktop sidebar.
        if page == "more" {
            continue;
        }

        let explicit_label = obj
            .get("label")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let explicit_icon = obj
            .get("icon")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());

        let builtin_item = match page.as_str() {
            "home" => Some(SidebarNavItem {
                id: "builtin.home".to_string(),
                label: explicit_label.unwrap_or("首页 / 默认").to_string(),
                icon: normalize_icon_key(explicit_icon.unwrap_or("home")),
                path: String::new(),
                builtin: Some("home".to_string()),
            }),
            "journal" => Some(SidebarNavItem {
                id: "builtin.journal".to_string(),
                label: explicit_label.unwrap_or("流水明细").to_string(),
                icon: normalize_icon_key(explicit_icon.unwrap_or("journal")),
                path: "journal/".to_string(),
                builtin: Some("journal".to_string()),
            }),
            "balances" => Some(SidebarNavItem {
                id: "builtin.balances".to_string(),
                label: explicit_label.unwrap_or("资产负债").to_string(),
                icon: normalize_icon_key(explicit_icon.unwrap_or("balance_sheet")),
                path: "balance_sheet/".to_string(),
                builtin: Some("balances".to_string()),
            }),
            "reports" => Some(SidebarNavItem {
                id: "builtin.income".to_string(),
                label: explicit_label.unwrap_or("损益表").to_string(),
                icon: normalize_icon_key(explicit_icon.unwrap_or("income")),
                path: "income_statement/".to_string(),
                builtin: Some("income".to_string()),
            }),
            "dashboards" => Some(SidebarNavItem {
                id: "builtin.dashboards".to_string(),
                label: explicit_label.unwrap_or("仪表盘").to_string(),
                icon: normalize_icon_key(explicit_icon.unwrap_or("dashboard")),
                path: "extension/FavaDashboards/".to_string(),
                builtin: Some("dashboards".to_string()),
            }),
            _ => None,
        };
        if let Some(item) = builtin_item {
            parsed.push(item);
            continue;
        }

        let (path, fallback_label, fallback_icon) = match page.as_str() {
            "report" => {
                let raw = obj
                    .get("report")
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .unwrap_or("");
                if raw.is_empty() {
                    return Err(format!("{section_name} 第 {} 项缺少 report 字段", idx + 1));
                }
                let (p, lbl, ic) = standard_report_path(raw)
                    .ok_or_else(|| format!("{section_name} 第 {} 项未知报表 '{raw}'", idx + 1))?;
                (p.to_string(), Some(lbl), ic)
            }
            "dashboard" => {
                let id = obj
                    .get("dashboardId")
                    .or_else(|| obj.get("dashboard"))
                    .or_else(|| obj.get("id"))
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .unwrap_or("");
                if id.is_empty() {
                    return Err(format!(
                        "{section_name} 第 {} 项缺少 dashboardId 字段",
                        idx + 1
                    ));
                }
                (dashboard_path(id), None, "bar_chart")
            }
            "path" => {
                let raw = obj
                    .get("path")
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .unwrap_or("");
                if raw.is_empty() {
                    return Err(format!("{section_name} 第 {} 项缺少 path 字段", idx + 1));
                }
                (raw.trim_start_matches('/').to_string(), None, "bar_chart")
            }
            _ => {
                if raw_page.contains('/') || raw_page.contains('.') {
                    (raw_page.trim_start_matches('/').to_string(), None, "bar_chart")
                } else {
                    return Err(format!(
                        "{section_name} 第 {} 项未知 page '{raw_page}'",
                        idx + 1
                    ));
                }
            }
        };

        let label = explicit_label
            .or(fallback_label)
            .ok_or_else(|| format!("{section_name} 第 {} 项缺少 label 字段", idx + 1))?
            .to_string();
        let icon = normalize_icon_key(explicit_icon.unwrap_or(fallback_icon));
        let explicit_id = obj
            .get("tabId")
            .or_else(|| obj.get("id"))
            .or_else(|| obj.get("dashboardId"))
            .or_else(|| obj.get("dashboard"))
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let id = match explicit_id {
            Some(v) if v.starts_with("custom.") => v.to_string(),
            Some(v) => format!("custom.{v}"),
            None => format!("custom.repo.{idx}"),
        };
        parsed.push(SidebarNavItem {
            id,
            label,
            icon,
            path,
            builtin: None,
        });
    }

    let clean = sanitize_sidebar_items(parsed);
    if clean.is_empty() {
        return Err(format!("{section_name} 未包含任何可用的桌面端视图项"));
    }
    Ok(clean)
}

fn check_section_version(obj: &serde_json::Map<String, Value>, section_name: &str) -> Result<(), String> {
    if let Some(v) = obj.get("version") {
        let Some(num) = v.as_i64() else {
            return Err(format!("{section_name}.version 必须是数字"));
        };
        if num != NAV_CONFIG_VERSION {
            return Err(format!("不支持的 {section_name} 版本 {num}"));
        }
    }
    Ok(())
}

fn extract_items_array<'a>(
    obj: &'a serde_json::Map<String, Value>,
    section_name: &str,
) -> Result<&'a Vec<Value>, String> {
    obj.get("items")
        .or_else(|| obj.get("tabs"))
        .and_then(Value::as_array)
        .ok_or_else(|| format!("{section_name} 缺少 items/tabs 数组"))
}

/// Parses `.beanbook-sync.json` for Desktop sidebar navigation.
///
/// Resolution order (universal & backwards-compatible with Android `bottomTabs`):
/// 1. `navigation.desktop` (`items` or `tabs`)
/// 2. `navigation` (`items` or `tabs`)
/// 3. `desktopSidebar` (`items` or `tabs`)
/// 4. `bottomTabs` (`tabs` or `items`, skipping mobile-only `"more"`)
pub fn parse_sync_navigation(text: &str) -> Result<Option<LedgerNavParsed>, String> {
    let root_val: Value =
        serde_json::from_str(text).map_err(|e| format!("JSON 解析失败: {e}"))?;
    let root = root_val
        .as_object()
        .ok_or_else(|| "同步配置文件根节点必须是 JSON 对象".to_string())?;

    if let Some(nav_val) = root.get("navigation") {
        if !nav_val.is_null() {
            let nav_obj = nav_val
                .as_object()
                .ok_or_else(|| "navigation 必须是 JSON 对象".to_string())?;
            check_section_version(nav_obj, "navigation")?;

            if let Some(desktop_val) = nav_obj.get("desktop") {
                if !desktop_val.is_null() {
                    let desktop_obj = desktop_val
                        .as_object()
                        .ok_or_else(|| "navigation.desktop 必须是 JSON 对象".to_string())?;
                    check_section_version(desktop_obj, "navigation.desktop")?;
                    let arr = extract_items_array(desktop_obj, "navigation.desktop")?;
                    let items = parse_nav_array(arr, "navigation.desktop")?;
                    return Ok(Some(LedgerNavParsed {
                        items,
                        source_section: "navigation.desktop".to_string(),
                    }));
                }
            }

            if nav_obj.contains_key("items") || nav_obj.contains_key("tabs") {
                let arr = extract_items_array(nav_obj, "navigation")?;
                let items = parse_nav_array(arr, "navigation")?;
                return Ok(Some(LedgerNavParsed {
                    items,
                    source_section: "navigation".to_string(),
                }));
            }
        }
    }

    if let Some(ds_val) = root.get("desktopSidebar") {
        if !ds_val.is_null() {
            let ds_obj = ds_val
                .as_object()
                .ok_or_else(|| "desktopSidebar 必须是 JSON 对象".to_string())?;
            check_section_version(ds_obj, "desktopSidebar")?;
            let arr = extract_items_array(ds_obj, "desktopSidebar")?;
            let items = parse_nav_array(arr, "desktopSidebar")?;
            return Ok(Some(LedgerNavParsed {
                items,
                source_section: "desktopSidebar".to_string(),
            }));
        }
    }

    if let Some(bt_val) = root.get("bottomTabs") {
        if !bt_val.is_null() {
            let bt_obj = bt_val
                .as_object()
                .ok_or_else(|| "bottomTabs 必须是 JSON 对象".to_string())?;
            check_section_version(bt_obj, "bottomTabs")?;
            let arr = extract_items_array(bt_obj, "bottomTabs")?;
            let items = parse_nav_array(arr, "bottomTabs")?;
            return Ok(Some(LedgerNavParsed {
                items,
                source_section: "bottomTabs".to_string(),
            }));
        }
    }

    Ok(None)
}

pub fn find_sync_file_for_ledger(ledger_path: &str) -> Option<std::path::PathBuf> {
    let start = Path::new(ledger_path).parent()?;
    let mut cur = Some(start);
    for _ in 0..3 {
        let dir = cur?;
        let candidate = dir.join(SYNC_FILE_NAME);
        if candidate.is_file() {
            return Some(candidate);
        }
        cur = dir.parent();
    }
    None
}

pub fn resolve_sidebar_navigation(cfg: &AppConfig) -> SidebarNavigationState {
    let default_items = default_desktop_sidebar_items();
    let active_entry = cfg
        .active_ledger
        .as_deref()
        .and_then(|active| cfg.ledgers.iter().find(|l| l.path == active));

    let mode = active_entry
        .map(|e| normalize_nav_mode(&e.sidebar_mode))
        .unwrap_or_else(|| "ledger".to_string());
    let custom_items = active_entry
        .map(|e| sanitize_sidebar_items(e.sidebar_items.clone()))
        .unwrap_or_default();
    let global_items = sanitize_sidebar_items(cfg.global_sidebar_items.clone());

    let sync_file = cfg
        .active_ledger
        .as_deref()
        .and_then(find_sync_file_for_ledger);
    let sync_file_path = sync_file.as_ref().map(|p| p.to_string_lossy().to_string());

    let (ledger_parsed, ledger_error) = match sync_file.as_deref() {
        Some(path) => match fs::read_to_string(path) {
            Ok(text) => match parse_sync_navigation(&text) {
                Ok(parsed) => (parsed, None),
                Err(err) => (None, Some(err)),
            },
            Err(err) => (None, Some(format!("无法读取 {SYNC_FILE_NAME}: {err}"))),
        },
        None => (None, None),
    };

    let has_ledger_config = ledger_parsed.is_some();
    let ledger_source_section = ledger_parsed.as_ref().map(|p| p.source_section.clone());
    let ledger_items = ledger_parsed
        .map(|p| p.items)
        .unwrap_or_default();

    let (items, active_source) = match mode.as_str() {
        "custom" => {
            if !custom_items.is_empty() {
                (custom_items.clone(), "custom".to_string())
            } else {
                (default_items.clone(), "custom_fallback_default".to_string())
            }
        }
        "global" => {
            if !global_items.is_empty() {
                (global_items.clone(), "global".to_string())
            } else {
                (default_items.clone(), "global_fallback_default".to_string())
            }
        }
        "default" => (default_items.clone(), "default".to_string()),
        _ => {
            if !ledger_items.is_empty() {
                let sec = ledger_source_section
                    .clone()
                    .unwrap_or_else(|| "bottomTabs".to_string());
                (ledger_items.clone(), format!("ledger:{sec}"))
            } else {
                (default_items.clone(), "ledger_fallback_default".to_string())
            }
        }
    };

    SidebarNavigationState {
        mode,
        items,
        active_source,
        has_ledger_config,
        ledger_source_section,
        ledger_items,
        ledger_error,
        custom_items,
        global_items,
        default_items,
        sync_file_path,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_legacy_android_bottom_tabs_and_drops_more() {
        let json = r#"{
          "rootFile": "index.bean",
          "bottomTabs": {
            "version": 2,
            "tabs": [
              { "page": "dashboard", "dashboardId": "_overview-", "label": "总览", "icon": "bar_chart" },
              { "page": "dashboard", "dashboardId": "_investments-", "label": "投资", "icon": "trending_up" },
              { "page": "dashboard", "dashboardId": "_income-", "label": "收入", "icon": "savings" },
              { "page": "dashboard", "dashboardId": "_expenses-", "label": "支出", "icon": "wallet" },
              { "page": "more" }
            ]
          }
        }"#;
        let parsed = parse_sync_navigation(json)
            .expect("should parse")
            .expect("should have items");
        assert_eq!(parsed.source_section, "bottomTabs");
        assert_eq!(parsed.items.len(), 4);
        assert_eq!(parsed.items[0].label, "总览");
        assert_eq!(
            parsed.items[0].path,
            "extension/FavaDashboards/?dashboard=_overview-"
        );
        assert_eq!(parsed.items[1].icon, "trending_up");
    }

    #[test]
    fn prefers_universal_navigation_desktop_override_over_shared_and_bottom_tabs() {
        let json = r#"{
          "navigation": {
            "version": 2,
            "items": [
              { "page": "dashboard", "dashboardId": "_overview-", "label": "总览" }
            ],
            "desktop": {
              "items": [
                { "page": "home" },
                { "page": "dashboard", "dashboardId": "_strc_investment-strc-", "label": "STRC", "icon": "star" },
                { "page": "report", "report": "BALANCE_SHEET", "label": "资产负债" },
                { "page": "path", "path": "holdings/", "label": "持仓", "icon": "pie_chart" }
              ]
            }
          },
          "bottomTabs": {
            "version": 2,
            "tabs": [{ "page": "journal" }, { "page": "more" }]
          }
        }"#;
        let parsed = parse_sync_navigation(json)
            .expect("should parse")
            .expect("should have items");
        assert_eq!(parsed.source_section, "navigation.desktop");
        assert_eq!(parsed.items.len(), 4);
        assert_eq!(parsed.items[0].builtin.as_deref(), Some("home"));
        assert_eq!(
            parsed.items[1].path,
            "extension/FavaDashboards/?dashboard=_strc_investment-strc-"
        );
        assert_eq!(parsed.items[2].path, "balance_sheet/");
        assert_eq!(parsed.items[3].path, "holdings/");
    }

    #[test]
    fn falls_back_to_shared_navigation_items_when_desktop_override_absent() {
        let json = r#"{
          "navigation": {
            "version": 2,
            "items": [
              { "page": "dashboards" },
              { "page": "dashboard", "dashboardId": "_investments-", "label": "投资" }
            ]
          }
        }"#;
        let parsed = parse_sync_navigation(json)
            .expect("should parse")
            .expect("should have items");
        assert_eq!(parsed.source_section, "navigation");
        assert_eq!(parsed.items.len(), 2);
        assert_eq!(parsed.items[0].path, "extension/FavaDashboards/");
    }

    #[test]
    fn rejects_invalid_version_and_missing_dashboard_id() {
        assert!(parse_sync_navigation(r#"{"navigation":{"version":1,"items":[{"page":"home"}]}}"#).is_err());
        assert!(parse_sync_navigation(r#"{"bottomTabs":{"version":2,"tabs":[{"page":"dashboard","label":"X"}]}}"#).is_err());
    }
}
