use crate::config::app_data_dir;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

const MAX_LOG_LINES: usize = 1000;
static LOG_LOCK: Mutex<()> = Mutex::new(());

pub fn logs_dir() -> PathBuf {
    app_data_dir().join("logs")
}

pub fn app_log_path() -> PathBuf {
    logs_dir().join("app.log")
}

fn format_utc_now() -> String {
    let secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    // Civil date conversion (Howard Hinnant algorithm) to keep zero extra crates.
    let days = (secs / 86_400) as i64;
    let tod = secs % 86_400;
    let hour = tod / 3600;
    let min = (tod % 3600) / 60;
    let sec = tod % 60;

    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = if m <= 2 { y + 1 } else { y };
    format!("{year:04}-{m:02}-{d:02}T{hour:02}:{min:02}:{sec:02}Z")
}

fn redact_token_query(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut rest = input;
    while let Some(pos) = rest.find("token=") {
        out.push_str(&rest[..pos + 6]);
        let after = &rest[pos + 6..];
        let end = after
            .find(|c: char| matches!(c, '&' | ' ' | '\t' | '\r' | '\n' | '"' | '\'' | ')'))
            .unwrap_or(after.len());
        out.push_str("[REDACTED]");
        rest = &after[end..];
    }
    out.push_str(rest);
    out
}

fn redact_auth_headers(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let lower = input.to_ascii_lowercase();
    let mut cursor = 0;
    while cursor < input.len() {
        let slice = &lower[cursor..];
        let next_bearer = slice.find("bearer ");
        let next_basic = slice.find("basic ");
        let found = match (next_bearer, next_basic) {
            (Some(a), Some(b)) => {
                if a <= b {
                    Some((a, 7))
                } else {
                    Some((b, 6))
                }
            }
            (Some(a), None) => Some((a, 7)),
            (None, Some(b)) => Some((b, 6)),
            (None, None) => None,
        };
        let Some((rel, prefix_len)) = found else {
            out.push_str(&input[cursor..]);
            break;
        };
        let start = cursor + rel;
        out.push_str(&input[cursor..start + prefix_len]);
        let after = &input[start + prefix_len..];
        let end = after
            .find(|c: char| matches!(c, ' ' | '\t' | '\r' | '\n' | '"' | '\'' | ',' | ';'))
            .unwrap_or(after.len());
        if end > 0 {
            out.push_str("[REDACTED]");
        }
        cursor = start + prefix_len + end;
    }
    out
}

fn redact_github_tokens(input: &str) -> String {
    let mut result = input.to_string();
    for prefix in ["github_pat_", "ghp_", "gho_", "ghu_", "ghs_", "ghr_"] {
        let mut out = String::with_capacity(result.len());
        let mut rest = result.as_str();
        while let Some(pos) = rest.find(prefix) {
            out.push_str(&rest[..pos]);
            let after = &rest[pos + prefix.len()..];
            let end = after
                .find(|c: char| !(c.is_ascii_alphanumeric() || c == '_'))
                .unwrap_or(after.len());
            if end >= 8 {
                out.push_str(prefix);
                out.push_str("[REDACTED]");
            } else {
                out.push_str(&rest[pos..pos + prefix.len() + end]);
            }
            rest = &after[end..];
        }
        out.push_str(rest);
        result = out;
    }
    result
}

fn redact_hex64_tokens(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = String::with_capacity(input.len());
    let mut i = 0;
    while i < bytes.len() {
        let is_hex = |b: u8| b.is_ascii_hexdigit();
        let prev_boundary = i == 0 || !bytes[i - 1].is_ascii_alphanumeric();
        if prev_boundary && is_hex(bytes[i]) {
            let mut j = i;
            while j < bytes.len() && is_hex(bytes[j]) {
                j += 1;
            }
            let next_boundary = j == bytes.len() || !bytes[j].is_ascii_alphanumeric();
            if j - i == 64 && next_boundary {
                out.push_str("[REDACTED_TOKEN]");
                i = j;
                continue;
            }
            out.push_str(&input[i..j]);
            i = j;
            continue;
        }
        let ch = input[i..].chars().next().unwrap();
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

fn redact_windows_usernames(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let lower = input.to_ascii_lowercase();
    let mut cursor = 0;
    let needle = ":\\users\\";
    while let Some(rel) = lower[cursor..].find(needle) {
        let start = cursor + rel;
        let name_start = start + needle.len();
        out.push_str(&input[cursor..name_start]);
        let after = &input[name_start..];
        let end = after
            .find(|c: char| matches!(c, '\\' | '/' | ' ' | '\t' | '\r' | '\n' | '"' | '\'' | ',' | ';'))
            .unwrap_or(after.len());
        if end > 0 {
            out.push_str("<user>");
        }
        cursor = name_start + end;
    }
    out.push_str(&input[cursor..]);
    out
}

pub fn redact_sensitive(text: &str, extra_secrets: &[&str]) -> String {
    let mut result = text.to_string();
    for secret in extra_secrets {
        let s = secret.trim();
        if s.len() >= 6 {
            result = result.replace(s, "[REDACTED]");
        }
    }
    result = redact_token_query(&result);
    result = redact_auth_headers(&result);
    result = redact_github_tokens(&result);
    result = redact_hex64_tokens(&result);
    result = redact_windows_usernames(&result);
    result
}

pub fn append_app_log_to(path: &Path, level: &str, tag: &str, message: &str) {
    let _guard = LOG_LOCK.lock().ok();
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let clean_msg = redact_sensitive(message, &[]).replace(['\r', '\n'], " ");
    let entry = format!("[{}] [{}] [{}] {}", format_utc_now(), level, tag, clean_msg);
    let mut lines: Vec<String> = fs::read_to_string(path)
        .map(|s| s.lines().map(|l| l.to_string()).collect())
        .unwrap_or_default();
    lines.push(entry);
    if lines.len() > MAX_LOG_LINES {
        let keep_from = lines.len() - MAX_LOG_LINES;
        lines = lines.split_off(keep_from);
    }
    let _ = fs::write(path, format!("{}\n", lines.join("\n")));
}

pub fn log_event(level: &str, tag: &str, message: &str) {
    append_app_log_to(&app_log_path(), level, tag, message);
}

pub fn read_app_logs() -> String {
    fs::read_to_string(app_log_path()).unwrap_or_default()
}

pub fn clear_app_logs() {
    let _guard = LOG_LOCK.lock().ok();
    let _ = fs::remove_file(app_log_path());
}

pub fn build_diagnostic_report(
    app_version: &str,
    build_mode: &str,
    engine_versions: Option<&str>,
    engine_status: &str,
    startup_logs: &str,
    app_logs: &str,
    extra_secrets: &[&str],
) -> String {
    let report = format!(
        "Beanbook Desktop Diagnostic Report\n\
         Generated: {}\n\
         Client: Beanbook Desktop {} ({})\n\
         OS: {} / {}\n\
         Engine Status: {}\n\
         Runtime Versions: {}\n\
         \n\
         --- app.log ---\n\
         {}\n\
         \n\
         --- startup.log ---\n\
         {}\n",
        format_utc_now(),
        app_version,
        build_mode,
        std::env::consts::OS,
        std::env::consts::ARCH,
        engine_status,
        engine_versions.unwrap_or("unknown"),
        if app_logs.trim().is_empty() {
            "(empty)"
        } else {
            app_logs.trim_end()
        },
        if startup_logs.trim().is_empty() {
            "(empty)"
        } else {
            startup_logs.trim_end()
        },
    );
    redact_sensitive(&report, extra_secrets)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn redacts_tokens_headers_and_windows_users() {
        let sample = concat!(
            "GET /__beanbook_auth?token=abc123def&next=/\n",
            "Authorization: Bearer super_secret_value\n",
            "ghp_1234567890abcdef123456\n",
            "session=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef\n",
            r"path=C:\Users\Alice\Documents\ledger\index.bean"
        );
        let redacted = redact_sensitive(sample, &["my_extra_secret"]);
        assert!(!redacted.contains("abc123def"));
        assert!(!redacted.contains("super_secret_value"));
        assert!(!redacted.contains("ghp_1234567890abcdef123456"));
        assert!(!redacted.contains("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"));
        assert!(!redacted.contains("Alice"));
        assert!(redacted.contains("token=[REDACTED]"));
        assert!(redacted.contains("Bearer [REDACTED]"));
        assert!(redacted.contains("ghp_[REDACTED]"));
        assert!(redacted.contains("[REDACTED_TOKEN]"));
        assert!(redacted.contains(r"C:\Users\<user>\Documents\ledger\index.bean"));
    }

    #[test]
    fn app_log_caps_at_max_lines() {
        let dir =
            std::env::temp_dir().join(format!("beanbook-diag-test-{}", rand::random::<u32>()));
        let log_file = dir.join("app.log");
        for i in 0..(MAX_LOG_LINES + 15) {
            append_app_log_to(&log_file, "INFO", "test", &format!("entry-{i}"));
        }
        let content = fs::read_to_string(&log_file).expect("log should exist");
        let lines: Vec<&str> = content.lines().collect();
        assert_eq!(lines.len(), MAX_LOG_LINES);
        assert!(lines[0].contains("entry-15"));
        assert!(lines[MAX_LOG_LINES - 1].contains(&format!("entry-{}", MAX_LOG_LINES + 14)));
        let _ = fs::remove_dir_all(&dir);
    }
}
