use crate::config::app_config_dir;
use crate::python_env::apply_no_window;
use serde::{Deserialize, Serialize};
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct GitHubCredentials {
    #[serde(default)]
    pub pat: Option<String>,
    #[serde(default)]
    pub oauth_access_token: Option<String>,
    #[serde(default)]
    pub oauth_refresh_token: Option<String>,
    #[serde(default)]
    pub remote_secrets: std::collections::HashMap<String, String>,
}

pub fn creds_file_path() -> PathBuf {
    app_config_dir().join("github_creds.dpapi")
}

#[cfg(target_os = "windows")]
fn dpapi_encrypt(plaintext: &str) -> Result<String, String> {
    let mut cmd = Command::new("powershell.exe");
    cmd.args([
        "-NoProfile",
        "-NonInteractive",
        "-Command",
        "$raw = [Console]::In.ReadToEnd(); $sec = ConvertTo-SecureString -String $raw -AsPlainText -Force; ConvertFrom-SecureString -SecureString $sec",
    ])
    .stdin(Stdio::piped())
    .stdout(Stdio::piped())
    .stderr(Stdio::piped());
    apply_no_window(&mut cmd);

    let mut child = cmd
        .spawn()
        .map_err(|e| format!("无法启动 PowerShell DPAPI 加密: {e}"))?;
    if let Some(mut stdin) = child.stdin.take() {
        stdin
            .write_all(plaintext.as_bytes())
            .map_err(|e| format!("写入加密数据失败: {e}"))?;
    }
    let out = child
        .wait_with_output()
        .map_err(|e| format!("等待 DPAPI 加密失败: {e}"))?;
    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
        return Err(format!("DPAPI 加密失败: {err}"));
    }
    let cipher = String::from_utf8_lossy(&out.stdout).trim().to_string();
    if cipher.is_empty() {
        return Err("DPAPI 加密输出为空".to_string());
    }
    Ok(cipher)
}

#[cfg(target_os = "windows")]
fn dpapi_decrypt(cipher: &str) -> Result<String, String> {
    let mut cmd = Command::new("powershell.exe");
    cmd.args([
        "-NoProfile",
        "-NonInteractive",
        "-Command",
        "$raw = [Console]::In.ReadToEnd().Trim(); $sec = ConvertTo-SecureString -String $raw; $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec); try { [Console]::Out.Write([Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr)) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }",
    ])
    .stdin(Stdio::piped())
    .stdout(Stdio::piped())
    .stderr(Stdio::piped());
    apply_no_window(&mut cmd);

    let mut child = cmd
        .spawn()
        .map_err(|e| format!("无法启动 PowerShell DPAPI 解密: {e}"))?;
    if let Some(mut stdin) = child.stdin.take() {
        stdin
            .write_all(cipher.as_bytes())
            .map_err(|e| format!("写入解密数据失败: {e}"))?;
    }
    let out = child
        .wait_with_output()
        .map_err(|e| format!("等待 DPAPI 解密失败: {e}"))?;
    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
        return Err(format!("DPAPI 解密失败: {err}"));
    }
    Ok(String::from_utf8_lossy(&out.stdout).to_string())
}

#[cfg(not(target_os = "windows"))]
fn dpapi_encrypt(plaintext: &str) -> Result<String, String> {
    Ok(plaintext.to_string())
}

#[cfg(not(target_os = "windows"))]
fn dpapi_decrypt(cipher: &str) -> Result<String, String> {
    Ok(cipher.to_string())
}

pub fn save_credentials_to(path: &Path, creds: &GitHubCredentials) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("无法创建凭据目录: {e}"))?;
    }
    let json = serde_json::to_string(creds).map_err(|e| format!("凭据序列化失败: {e}"))?;
    let cipher = dpapi_encrypt(&json)?;
    fs::write(path, cipher).map_err(|e| format!("写入加密凭据失败: {e}"))
}

pub fn load_credentials_from(path: &Path) -> GitHubCredentials {
    let Ok(cipher) = fs::read_to_string(path) else {
        return GitHubCredentials::default();
    };
    let trimmed = cipher.trim();
    if trimmed.is_empty() {
        return GitHubCredentials::default();
    }
    let Ok(plain) = dpapi_decrypt(trimmed) else {
        return GitHubCredentials::default();
    };
    serde_json::from_str(&plain).unwrap_or_default()
}

pub fn clear_credentials_at(path: &Path) {
    let _ = fs::remove_file(path);
}

pub fn load_credentials() -> GitHubCredentials {
    load_credentials_from(&creds_file_path())
}

pub fn save_credentials(creds: &GitHubCredentials) -> Result<(), String> {
    save_credentials_to(&creds_file_path(), creds)
}

pub fn clear_credentials() {
    clear_credentials_at(&creds_file_path());
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dpapi_round_trip_and_clear() {
        let dir = std::env::temp_dir().join(format!("beanbook-cred-test-{}", rand::random::<u32>()));
        let path = dir.join("github_creds.dpapi");
        let creds = GitHubCredentials {
            pat: Some("ghp_test_token_12345".to_string()),
            oauth_access_token: Some("gho_access_abc".to_string()),
            oauth_refresh_token: Some("ghr_refresh_xyz".to_string()),
            remote_secrets: std::collections::HashMap::from([(
                "srv-1".to_string(),
                "remote_pw_999".to_string(),
            )]),
        };

        save_credentials_to(&path, &creds).expect("save should succeed");
        let raw_on_disk = fs::read_to_string(&path).expect("file should exist");
        #[cfg(target_os = "windows")]
        assert!(!raw_on_disk.contains("ghp_test_token_12345"), "token must be encrypted on disk");

        let loaded = load_credentials_from(&path);
        assert_eq!(loaded.pat.as_deref(), Some("ghp_test_token_12345"));
        assert_eq!(loaded.oauth_access_token.as_deref(), Some("gho_access_abc"));
        assert_eq!(loaded.oauth_refresh_token.as_deref(), Some("ghr_refresh_xyz"));
        assert_eq!(
            loaded.remote_secrets.get("srv-1").map(String::as_str),
            Some("remote_pw_999")
        );

        clear_credentials_at(&path);
        assert!(!path.exists());
        assert!(load_credentials_from(&path).pat.is_none());

        let _ = fs::remove_dir_all(&dir);
    }
}
