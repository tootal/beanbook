"""Shared GitHub repository sync & OAuth Device Flow core for Beanbook.

Pure Python standard library only (zero third-party pip dependencies), designed
for lazy import on both Android (Chaquopy) and Windows desktop without adding
any startup overhead to ``engine.start()``.

Protocol & manifest layout are 100% compatible with Android's
``core-data/src/main/kotlin/.../github/`` implementation:
  * ``.beanbook-sync.json`` repo-side config overrides
  * ``.beanbook-entry.bean`` filtered entry generation (``skipIncludes`` / ``skipPlugins``)
  * Manifest JSON: ``{"treeSha": "...", "syncedAtEpochMs": 0, "files": {"path": "sha"}}``
"""

from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass, field
from datetime import datetime
import json
import os
from pathlib import Path
import re
import ssl
import tempfile
import threading
import time
from typing import Any, Callable, Protocol
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlencode
from urllib.request import Request, urlopen

GITHUB_API_BASE = "https://api.github.com"
GITHUB_OAUTH_BASE = "https://github.com"
DEFAULT_GITHUB_APP_CLIENT_ID = "Iv23liyyRDKi0QUFBMeQ"
DEFAULT_GITHUB_APP_SLUG = "beanbook-ledger-sync"
DEFAULT_PROJECT_ID = "github-ledger"
DEFAULT_ROOT_FILE = "index.bean"
FILTERED_ENTRY_FILE = ".beanbook-entry.bean"
REPO_CONFIG_FILE = ".beanbook-sync.json"

DEVICE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
USER_AGENT = "Beanbook-Sync/1.0"

_REPO_RE = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
_INCLUDE_LINE_RE = re.compile(r'^\s*include\s+"([^"]+)"(?:\s*;.*)?\s*$')
_PLUGIN_LINE_RE = re.compile(r'^\s*plugin\s+"([^"]+)"(?:\s+"[^"]*")?(?:\s*;.*)?\s*$')
_RESERVED_SEGMENTS = {".", ".."}
_MAX_COMMITS_PER_PAGE = 30
_MAX_CONCURRENT_BLOBS = 4
_CHECKPOINT_INTERVAL = 25


class GitHubSyncError(RuntimeError):
    """Base error raised for GitHub sync / auth failures."""


class GitHubUnauthorizedError(GitHubSyncError):
    """Raised when GitHub rejects a credential with HTTP 401."""


class GitHubHttpError(GitHubSyncError):
    """Raised on non-2xx HTTP responses."""

    def __init__(self, code: int, message: str):
        super().__init__(message)
        self.code = code


def install_app_url(slug: str = DEFAULT_GITHUB_APP_SLUG) -> str:
    clean = (slug or "").strip() or DEFAULT_GITHUB_APP_SLUG
    return f"https://github.com/apps/{clean}/installations/new"


def effective_client_id(custom_client_id: str | None) -> str:
    clean = (custom_client_id or "").strip()
    return clean if clean else DEFAULT_GITHUB_APP_CLIENT_ID


def is_safe_relative_path(path: str) -> bool:
    if not path or path.startswith("/") or "\\" in path or "\x00" in path:
        return False
    segments = path.split("/")
    return all(seg and seg not in _RESERVED_SEGMENTS for seg in segments)


def _partition_prefixes(raw_prefixes: list[str]) -> tuple[list[str], list[str]]:
    excludes: list[str] = []
    includes: list[str] = []
    for raw in raw_prefixes:
        trimmed = raw.strip()
        if trimmed.startswith("!"):
            clean = trimmed[1:].strip().strip("/")
            if clean:
                includes.append(clean)
        else:
            clean = trimmed.strip("/")
            if clean:
                excludes.append(clean)
    return excludes, includes


def _matches_prefix(path: str, prefix: str) -> bool:
    return path == prefix or path.startswith(f"{prefix}/")


def should_include_path(path: str, exclude_prefixes: list[str]) -> bool:
    if not is_safe_relative_path(path):
        return False
    if path == ".git" or path.startswith(".git/"):
        return False
    excludes, includes = _partition_prefixes(exclude_prefixes)
    if any(_matches_prefix(path, p) for p in includes):
        return True
    return not any(_matches_prefix(path, p) for p in excludes)


def should_traverse_directory(path: str, exclude_prefixes: list[str]) -> bool:
    if should_include_path(path, exclude_prefixes):
        return True
    if not is_safe_relative_path(path) or path == ".git" or path.startswith(".git/"):
        return False
    _, includes = _partition_prefixes(exclude_prefixes)
    return any(p.startswith(f"{path}/") for p in includes)


def _matches_include(target: str, pattern: str) -> bool:
    clean_target = target.strip()
    if clean_target.startswith("./"):
        clean_target = clean_target[2:]
    clean_pattern = pattern.strip()
    if clean_pattern.startswith("./"):
        clean_pattern = clean_pattern[2:]
    if clean_target == clean_pattern:
        return True
    prefix = clean_pattern.rstrip("/")
    return clean_target.startswith(f"{prefix}/")


def build_filtered_entry(
    original_text: str,
    skip_includes: list[str],
    skip_plugins: list[str] | None = None,
) -> str:
    include_patterns = [p.strip() for p in skip_includes if p.strip()]
    plugin_patterns = [p.strip() for p in (skip_plugins or []) if p.strip()]
    if not include_patterns and not plugin_patterns:
        return original_text
    lines = original_text.replace("\r\n", "\n").split("\n")
    out: list[str] = []
    for line in lines:
        inc_m = _INCLUDE_LINE_RE.match(line)
        plug_m = None if inc_m else _PLUGIN_LINE_RE.match(line)
        if inc_m and any(_matches_include(inc_m.group(1), pat) for pat in include_patterns):
            out.append(f"; [github-sync skipped] {line}")
        elif plug_m and any(plug_m.group(1).strip() == pat for pat in plugin_patterns):
            out.append(f"; [github-sync skipped] {line}")
        else:
            out.append(line)
    return "\n".join(out)


def parse_repo_config(json_text: str) -> dict[str, Any]:
    parsed = json.loads(json_text)
    if not isinstance(parsed, dict):
        raise ValueError(f"Invalid {REPO_CONFIG_FILE}: expected a JSON object")

    def opt_str(key: str) -> str | None:
        raw = parsed.get(key)
        if raw is None:
            return None
        if not isinstance(raw, str):
            raise ValueError(f"Invalid {REPO_CONFIG_FILE}: '{key}' must be a string")
        return raw

    def opt_str_list(key: str) -> list[str] | None:
        raw = parsed.get(key)
        if raw is None:
            return None
        if not isinstance(raw, list) or not all(isinstance(i, str) for i in raw):
            raise ValueError(f"Invalid {REPO_CONFIG_FILE}: '{key}' must be an array of strings")
        return [i.strip() for i in raw if i.strip()]

    return {
        "rootFile": opt_str("rootFile"),
        "excludePrefixes": opt_str_list("excludePrefixes"),
        "skipIncludes": opt_str_list("skipIncludes"),
        "skipPlugins": opt_str_list("skipPlugins"),
        "pythonDirs": opt_str_list("pythonDirs"),
        "requiredPlugins": opt_str_list("requiredPlugins"),
    }


@dataclass
class SyncConfig:
    repo: str
    branch: str = "main"
    project_id: str = DEFAULT_PROJECT_ID
    root_file: str = DEFAULT_ROOT_FILE
    exclude_prefixes: list[str] = field(default_factory=list)
    skip_includes: list[str] = field(default_factory=list)
    skip_plugins: list[str] = field(default_factory=list)
    python_dirs: list[str] = field(default_factory=list)
    required_plugins: list[str] = field(default_factory=list)
    custom_client_id: str = ""

    def validate_owner_and_repo(self) -> tuple[str, str]:
        trimmed = (self.repo or "").strip()
        if not _REPO_RE.match(trimmed):
            raise ValueError("Repository must be in owner/repo format")
        owner, name = trimmed.split("/", 1)
        if owner in _RESERVED_SEGMENTS or name in _RESERVED_SEGMENTS:
            raise ValueError("Invalid repository name")
        clean_branch = (self.branch or "").strip()
        if not clean_branch or any(ch.isspace() for ch in clean_branch) or ".." in clean_branch:
            raise ValueError("Branch must not be empty or contain spaces or '..'")
        if not is_safe_relative_path((self.root_file or "").strip()):
            raise ValueError("Root file must be a relative path inside the project")
        if not all(is_safe_relative_path(d.strip()) for d in self.python_dirs):
            raise ValueError("Python extension directories must be safe relative paths")
        return owner, name

    def apply_repo_config(self, repo_cfg: dict[str, Any] | None) -> "SyncConfig":
        if not repo_cfg:
            return self
        root_override = (repo_cfg.get("rootFile") or "").strip()
        return SyncConfig(
            repo=self.repo,
            branch=self.branch,
            project_id=self.project_id,
            root_file=root_override if root_override else self.root_file,
            exclude_prefixes=repo_cfg["excludePrefixes"]
            if repo_cfg.get("excludePrefixes") is not None
            else list(self.exclude_prefixes),
            skip_includes=repo_cfg["skipIncludes"]
            if repo_cfg.get("skipIncludes") is not None
            else list(self.skip_includes),
            skip_plugins=repo_cfg["skipPlugins"]
            if repo_cfg.get("skipPlugins") is not None
            else list(self.skip_plugins),
            python_dirs=repo_cfg["pythonDirs"]
            if repo_cfg.get("pythonDirs") is not None
            else list(self.python_dirs),
            required_plugins=repo_cfg["requiredPlugins"]
            if repo_cfg.get("requiredPlugins") is not None
            else list(self.required_plugins),
            custom_client_id=self.custom_client_id,
        )


def read_manifest(path: Path) -> dict[str, Any] | None:
    if not path.is_file():
        return None
    try:
        parsed = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return None
    if not isinstance(parsed, dict):
        return None
    tree_sha = parsed.get("treeSha")
    raw_files = parsed.get("files")
    if not isinstance(tree_sha, str) or not isinstance(raw_files, dict):
        return None
    files = {
        k: v for k, v in raw_files.items() if isinstance(k, str) and isinstance(v, str) and is_safe_relative_path(k)
    }
    return {
        "treeSha": tree_sha,
        "syncedAtEpochMs": int(parsed.get("syncedAtEpochMs") or 0),
        "files": files,
    }


def write_manifest(path: Path, tree_sha: str, files: dict[str, str], synced_at_ms: int | None = None) -> None:
    payload = {
        "treeSha": tree_sha,
        "syncedAtEpochMs": int(synced_at_ms if synced_at_ms is not None else time.time() * 1000),
        "files": dict(sorted(files.items())),
    }
    _atomic_write_bytes(path, json.dumps(payload, ensure_ascii=False, indent=2).encode("utf-8"))


def _atomic_write_bytes(target: Path, data: bytes) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=".bbgh-", suffix=".tmp", dir=str(target.parent))
    try:
        with os.fdopen(fd, "wb") as handle:
            handle.write(data)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(tmp_name, target)
    except BaseException:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise


def _resolve_inside(canonical_root: Path, rel_path: str) -> Path:
    if not is_safe_relative_path(rel_path):
        raise ValueError(f"Unsafe relative path: {rel_path}")
    resolved = (canonical_root / rel_path).resolve()
    try:
        resolved.relative_to(canonical_root)
    except ValueError as exc:
        raise ValueError(f"Path escapes project root: {rel_path}") from exc
    if resolved == canonical_root:
        raise ValueError(f"Path resolves to project root: {rel_path}")
    return resolved


def _prune_empty_parents(start: Path | None, canonical_root: Path) -> None:
    current = start
    while current is not None and current != canonical_root:
        try:
            if any(current.iterdir()):
                break
            current.rmdir()
            current = current.parent
        except OSError:
            break


def _encode_path_segments(ref: str) -> str:
    return "/".join(quote(seg, safe="") for seg in ref.split("/"))


def _parse_iso_epoch_ms(raw: str | None) -> int:
    if not raw:
        return 0
    text = raw.strip()
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    try:
        return int(datetime.fromisoformat(text).timestamp() * 1000)
    except ValueError:
        return 0


class GitHubTransport(Protocol):
    def get_tree(self, owner: str, repo: str, ref: str, recursive: bool, token: str | None) -> dict[str, Any]: ...
    def get_blob(self, owner: str, repo: str, sha: str, token: str | None) -> bytes: ...
    def get_commits(self, owner: str, repo: str, ref: str, per_page: int, token: str | None) -> list[dict[str, Any]]: ...
    def get_branch_tree_sha(self, owner: str, repo: str, branch: str, token: str | None) -> str: ...
    def request_device_code(self, client_id: str) -> dict[str, Any]: ...
    def poll_device_token(self, client_id: str, device_code: str) -> dict[str, Any]: ...
    def refresh_access_token(self, client_id: str, refresh_token: str) -> dict[str, Any]: ...
    def fetch_user(self, token: str) -> dict[str, Any]: ...
    def fetch_authorized_repositories(self, token: str) -> list[dict[str, Any]]: ...


class HttpsGitHubTransport:
    """HTTPS-only transport using Python's stdlib ``urllib`` with platform TLS."""

    def __init__(
        self,
        api_base_url: str = GITHUB_API_BASE,
        oauth_base_url: str = GITHUB_OAUTH_BASE,
    ):
        if not api_base_url.startswith("https://"):
            raise ValueError("GitHub API transport requires HTTPS")
        if not oauth_base_url.startswith("https://"):
            raise ValueError("GitHub auth transport requires HTTPS")
        self.api_base_url = api_base_url.rstrip("/")
        self.oauth_base_url = oauth_base_url.rstrip("/")
        self._ssl_ctx = ssl.create_default_context()

    def _request(
        self,
        url: str,
        method: str = "GET",
        headers: dict[str, str] | None = None,
        data: bytes | None = None,
        timeout: float = 20.0,
        max_attempts: int = 3,
    ) -> bytes:
        hdrs = {"User-Agent": USER_AGENT}
        if headers:
            hdrs.update(headers)
        last_err: Exception | None = None
        for attempt in range(max_attempts):
            req = Request(url, data=data, headers=hdrs, method=method)
            try:
                with urlopen(req, timeout=timeout, context=self._ssl_ctx) as resp:
                    return resp.read()
            except HTTPError as exc:
                raw_body = b""
                try:
                    raw_body = exc.read()
                except OSError:
                    pass
                detail = _extract_error_message(raw_body) or exc.reason or f"HTTP {exc.code}"
                if exc.code == 401:
                    raise GitHubUnauthorizedError(f"GitHub 鉴权失败 (401): {detail}") from exc
                if exc.code == 429 or 500 <= exc.code <= 599:
                    last_err = GitHubHttpError(exc.code, f"GitHub HTTP {exc.code}: {detail}")
                    if attempt + 1 < max_attempts:
                        time.sleep(0.5 * (2**attempt))
                        continue
                    raise last_err from exc
                raise GitHubHttpError(exc.code, f"GitHub HTTP {exc.code}: {detail}") from exc
            except (URLError, TimeoutError, OSError) as exc:
                last_err = GitHubSyncError(f"网络请求失败: {exc}")
                if attempt + 1 < max_attempts:
                    time.sleep(0.4 * (2**attempt))
                    continue
                raise last_err from exc
        raise last_err or GitHubSyncError("GitHub 请求失败")

    def _api_headers(self, token: str | None, accept: str = "application/vnd.github+json") -> dict[str, str]:
        hdrs = {
            "Accept": accept,
            "X-GitHub-Api-Version": "2022-11-28",
        }
        if token:
            hdrs["Authorization"] = f"Bearer {token.strip()}"
        return hdrs

    def _post_form(self, url: str, fields: dict[str, str]) -> dict[str, Any]:
        body = urlencode(fields).encode("utf-8")
        raw = self._request(
            url,
            method="POST",
            headers={
                "Accept": "application/json",
                "Content-Type": "application/x-www-form-urlencoded",
            },
            data=body,
            timeout=15.0,
            max_attempts=2,
        )
        parsed = json.loads(raw.decode("utf-8"))
        if not isinstance(parsed, dict):
            raise GitHubSyncError("GitHub OAuth 返回了无效 JSON")
        return parsed

    def get_tree(self, owner: str, repo: str, ref: str, recursive: bool, token: str | None) -> dict[str, Any]:
        suffix = "?recursive=1" if recursive else ""
        url = (
            f"{self.api_base_url}/repos/{quote(owner, safe='')}/{quote(repo, safe='')}"
            f"/git/trees/{_encode_path_segments(ref)}{suffix}"
        )
        raw = self._request(url, headers=self._api_headers(token))
        parsed = json.loads(raw.decode("utf-8"))
        return {
            "sha": str(parsed.get("sha") or ""),
            "truncated": bool(parsed.get("truncated", False)),
            "entries": [
                {
                    "path": str(item.get("path") or ""),
                    "type": str(item.get("type") or ""),
                    "sha": str(item.get("sha") or ""),
                }
                for item in (parsed.get("tree") or [])
                if isinstance(item, dict)
            ],
        }

    def get_blob(self, owner: str, repo: str, sha: str, token: str | None) -> bytes:
        url = (
            f"{self.api_base_url}/repos/{quote(owner, safe='')}/{quote(repo, safe='')}"
            f"/git/blobs/{quote(sha, safe='')}"
        )
        return self._request(url, headers=self._api_headers(token, accept="application/vnd.github.raw+json"))

    def get_commits(self, owner: str, repo: str, ref: str, per_page: int, token: str | None) -> list[dict[str, Any]]:
        limit = max(1, min(per_page, _MAX_COMMITS_PER_PAGE))
        url = (
            f"{self.api_base_url}/repos/{quote(owner, safe='')}/{quote(repo, safe='')}"
            f"/commits?sha={quote(ref, safe='')}&per_page={limit}"
        )
        raw = self._request(url, headers=self._api_headers(token), timeout=12.0, max_attempts=2)
        items = json.loads(raw.decode("utf-8"))
        out: list[dict[str, Any]] = []
        if not isinstance(items, list):
            return out
        for item in items:
            if not isinstance(item, dict):
                continue
            commit = item.get("commit") or {}
            author_obj = commit.get("author") or {}
            tree_obj = commit.get("tree") or {}
            msg = str(commit.get("message") or "")
            title = msg.splitlines()[0].strip() if msg else ""
            out.append(
                {
                    "sha": str(item.get("sha") or ""),
                    "title": title,
                    "author": str(author_obj.get("name") or (item.get("author") or {}).get("login") or ""),
                    "committed_at_ms": _parse_iso_epoch_ms(author_obj.get("date")),
                    "tree_sha": str(tree_obj.get("sha") or ""),
                }
            )
        return out

    def get_branch_tree_sha(self, owner: str, repo: str, branch: str, token: str | None) -> str:
        url = (
            f"{self.api_base_url}/repos/{quote(owner, safe='')}/{quote(repo, safe='')}"
            f"/branches/{_encode_path_segments(branch)}"
        )
        raw = self._request(url, headers=self._api_headers(token), timeout=12.0, max_attempts=2)
        parsed = json.loads(raw.decode("utf-8"))
        commit = parsed.get("commit") or {}
        inner = commit.get("commit") or {}
        tree = inner.get("tree") or {}
        sha = str(tree.get("sha") or "")
        if not sha:
            raise GitHubSyncError("GitHub 分支响应缺少 tree sha")
        return sha

    def request_device_code(self, client_id: str) -> dict[str, Any]:
        cid = effective_client_id(client_id)
        data = self._post_form(f"{self.oauth_base_url}/login/device/code", {"client_id": cid})
        if "device_code" not in data or "user_code" not in data:
            raise GitHubSyncError(data.get("error_description") or data.get("error") or "获取设备授权码失败")
        return {
            "device_code": str(data["device_code"]),
            "user_code": str(data["user_code"]),
            "verification_uri": str(data.get("verification_uri") or "https://github.com/login/device"),
            "expires_in": int(data.get("expires_in") or 900),
            "interval": int(data.get("interval") or 5),
        }

    def poll_device_token(self, client_id: str, device_code: str) -> dict[str, Any]:
        cid = effective_client_id(client_id)
        data = self._post_form(
            f"{self.oauth_base_url}/login/oauth/access_token",
            {
                "client_id": cid,
                "device_code": device_code,
                "grant_type": DEVICE_GRANT_TYPE,
            },
        )
        return _parse_device_poll(data)

    def refresh_access_token(self, client_id: str, refresh_token: str) -> dict[str, Any]:
        cid = effective_client_id(client_id)
        data = self._post_form(
            f"{self.oauth_base_url}/login/oauth/access_token",
            {
                "client_id": cid,
                "grant_type": "refresh_token",
                "refresh_token": refresh_token,
            },
        )
        if not data.get("access_token"):
            err = data.get("error_description") or data.get("error") or "刷新 GitHub 令牌失败"
            raise GitHubUnauthorizedError(err)
        return _token_dict(data)

    def fetch_user(self, token: str) -> dict[str, Any]:
        raw = self._request(f"{self.api_base_url}/user", headers=self._api_headers(token))
        parsed = json.loads(raw.decode("utf-8"))
        login = str(parsed.get("login") or "").strip()
        if not login:
            raise GitHubSyncError("GitHub 用户响应缺少 login")
        return {"login": login, "name": parsed.get("name")}

    def fetch_authorized_repositories(self, token: str) -> list[dict[str, Any]]:
        collected: list[dict[str, Any]] = []
        # Prefer GitHub App installation repositories (for OAuth tokens).
        try:
            raw = self._request(
                f"{self.api_base_url}/user/installations?per_page=100",
                headers=self._api_headers(token),
                max_attempts=1,
            )
            installations = (json.loads(raw.decode("utf-8")).get("installations")) or []
            for inst in installations:
                inst_id = inst.get("id")
                if not inst_id:
                    continue
                r_raw = self._request(
                    f"{self.api_base_url}/user/installations/{inst_id}/repositories?per_page=100",
                    headers=self._api_headers(token),
                    max_attempts=1,
                )
                for repo in json.loads(r_raw.decode("utf-8")).get("repositories") or []:
                    collected.append(_repo_summary(repo))
        except GitHubUnauthorizedError:
            raise
        except GitHubSyncError:
            # Fine-grained/classic PATs may not allow /user/installations; fall back below.
            pass

        if not collected:
            raw = self._request(
                f"{self.api_base_url}/user/repos?per_page=100&sort=updated",
                headers=self._api_headers(token),
            )
            repos = json.loads(raw.decode("utf-8"))
            if isinstance(repos, list):
                for repo in repos:
                    if isinstance(repo, dict):
                        collected.append(_repo_summary(repo))

        dedup: dict[str, dict[str, Any]] = {}
        for item in collected:
            full = item["full_name"]
            if full:
                dedup[full.lower()] = item
        return sorted(dedup.values(), key=lambda r: r["full_name"].lower())


def _extract_error_message(raw_body: bytes) -> str:
    if not raw_body:
        return ""
    try:
        parsed = json.loads(raw_body.decode("utf-8"))
        if isinstance(parsed, dict):
            return str(parsed.get("message") or parsed.get("error_description") or parsed.get("error") or "")
    except Exception:  # noqa: BLE001
        pass
    return raw_body[:200].decode("utf-8", errors="ignore").strip()


def _token_dict(data: dict[str, Any]) -> dict[str, Any]:
    return {
        "access_token": str(data.get("access_token") or ""),
        "expires_in": data.get("expires_in"),
        "refresh_token": data.get("refresh_token"),
        "refresh_token_expires_in": data.get("refresh_token_expires_in"),
        "token_type": str(data.get("token_type") or "bearer"),
        "scope": str(data.get("scope") or ""),
    }


def _repo_summary(repo: dict[str, Any]) -> dict[str, Any]:
    return {
        "full_name": str(repo.get("full_name") or ""),
        "default_branch": str(repo.get("default_branch") or "main"),
        "is_private": bool(repo.get("private", False)),
    }


def _parse_device_poll(data: dict[str, Any]) -> dict[str, Any]:
    if data.get("access_token"):
        return {"status": "authorized", "token": _token_dict(data)}
    err = str(data.get("error") or "")
    if err == "authorization_pending":
        return {"status": "pending"}
    if err == "slow_down":
        return {"status": "slow_down", "interval": data.get("interval")}
    if err == "expired_token":
        return {"status": "expired"}
    if err == "access_denied":
        return {"status": "denied"}
    return {
        "status": "error",
        "code": err or "unknown",
        "message": str(data.get("error_description") or err or "授权轮询失败"),
    }


def _walk_tree(
    transport: GitHubTransport,
    owner: str,
    repo: str,
    ref: str,
    exclude_prefixes: list[str],
    token: str | None,
) -> tuple[str, dict[str, str]]:
    """Resolve filtered blob map ``{rel_path: sha}`` using recursive fetch with fallback."""
    root_tree = transport.get_tree(owner, repo, ref, True, token)
    if not root_tree.get("truncated"):
        files: dict[str, str] = {}
        for entry in root_tree.get("entries") or []:
            if entry.get("type") == "blob":
                rel = entry["path"]
                if should_include_path(rel, exclude_prefixes):
                    files[rel] = entry["sha"]
        return root_tree["sha"], files

    # Fallback: walk directory-by-directory respecting exclude prefixes.
    files = {}

    def _visit(tree_sha: str, prefix: str) -> None:
        node = transport.get_tree(owner, repo, tree_sha, False, token)
        for entry in node.get("entries") or []:
            name = entry["path"]
            rel = f"{prefix}/{name}" if prefix else name
            if entry.get("type") == "blob":
                if should_include_path(rel, exclude_prefixes):
                    files[rel] = entry["sha"]
            elif entry.get("type") == "tree":
                if should_traverse_directory(rel, exclude_prefixes):
                    _visit(entry["sha"], rel)

    _visit(root_tree["sha"], "")
    return root_tree["sha"], files


def _try_fetch_repo_config(
    transport: GitHubTransport,
    owner: str,
    repo: str,
    branch: str,
    token: str | None,
) -> dict[str, Any] | None:
    root_tree = transport.get_tree(owner, repo, branch, False, token)
    for entry in root_tree.get("entries") or []:
        if entry.get("type") == "blob" and entry.get("path") == REPO_CONFIG_FILE:
            raw = transport.get_blob(owner, repo, entry["sha"], token)
            return parse_repo_config(raw.decode("utf-8"))
    return None


def sync_repository(
    config: SyncConfig,
    token: str | None,
    target_dir: Path,
    manifest_path: Path,
    transport: GitHubTransport | None = None,
    on_progress: Callable[[str, int, int], None] | None = None,
) -> dict[str, Any]:
    """Incrementally sync a GitHub repository into ``target_dir``."""
    tx = transport or HttpsGitHubTransport()
    owner, repo_name = config.validate_owner_and_repo()
    branch = config.branch.strip()

    if on_progress:
        on_progress("正在读取仓库配置与文件索引…", 0, 0)
    repo_cfg = _try_fetch_repo_config(tx, owner, repo_name, branch, token)
    effective = config.apply_repo_config(repo_cfg)
    effective.validate_owner_and_repo()

    tree_sha, remote_files = _walk_tree(tx, owner, repo_name, branch, effective.exclude_prefixes, token)
    norm_root = effective.root_file.strip()
    if norm_root not in remote_files:
        raise GitHubSyncError(f"在 {owner}/{repo_name} 中找不到根文件 '{norm_root}'（或它被排除了）")

    previous = read_manifest(manifest_path)
    old_files: dict[str, str] = previous["files"] if previous else {}
    previous_tree_sha = previous["treeSha"] if previous else ""

    target_dir.mkdir(parents=True, exist_ok=True)
    canonical_root = target_dir.resolve()

    to_download = [
        (rel, sha)
        for rel, sha in remote_files.items()
        if old_files.get(rel) != sha or not _resolve_inside(canonical_root, rel).is_file()
    ]
    to_delete = [rel for rel in old_files if rel not in remote_files]
    skipped = len(remote_files) - len(to_download)

    synced_files = dict(old_files)
    checkpoint_lock = threading.Lock()
    done_count = 0

    def _download_one(rel: str, blob_sha: str) -> str:
        data = tx.get_blob(owner, repo_name, blob_sha, token)
        dest = _resolve_inside(canonical_root, rel)
        _atomic_write_bytes(dest, data)
        return rel

    if to_download:
        total_dl = len(to_download)
        with ThreadPoolExecutor(max_workers=_MAX_CONCURRENT_BLOBS) as pool:
            futures = {pool.submit(_download_one, rel, sha): (rel, sha) for rel, sha in to_download}
            for fut in as_completed(futures):
                rel, sha = futures[fut]
                fut.result()
                with checkpoint_lock:
                    synced_files[rel] = sha
                    done_count += 1
                    if done_count % _CHECKPOINT_INTERVAL == 0:
                        write_manifest(manifest_path, previous_tree_sha, synced_files)
                    if on_progress:
                        on_progress("正在下载文件…", done_count, total_dl)

    for rel in to_delete:
        dest = _resolve_inside(canonical_root, rel)
        if dest.is_file():
            dest.unlink()
            _prune_empty_parents(dest.parent, canonical_root)

    clean_skip_inc = [p.strip() for p in effective.skip_includes if p.strip()]
    clean_skip_plug = [p.strip() for p in effective.skip_plugins if p.strip()]
    filtered_path = _resolve_inside(canonical_root, FILTERED_ENTRY_FILE)
    if clean_skip_inc or clean_skip_plug:
        orig_text = _resolve_inside(canonical_root, norm_root).read_text(encoding="utf-8")
        rewritten = build_filtered_entry(orig_text, clean_skip_inc, clean_skip_plug)
        _atomic_write_bytes(filtered_path, rewritten.encode("utf-8"))
        effective_root = FILTERED_ENTRY_FILE
    else:
        if filtered_path.is_file():
            filtered_path.unlink()
        effective_root = norm_root

    synced_at_ms = int(time.time() * 1000)
    write_manifest(manifest_path, tree_sha, remote_files, synced_at_ms=synced_at_ms)

    return {
        "tree_sha": tree_sha,
        "synced_at_ms": synced_at_ms,
        "downloaded": len(to_download),
        "skipped": skipped,
        "deleted": len(to_delete),
        "total_files": len(remote_files),
        "root_file": norm_root,
        "effective_root": effective_root,
        "effective_root_path": str(_resolve_inside(canonical_root, effective_root)),
        "python_dirs": [str(_resolve_inside(canonical_root, d)) for d in effective.python_dirs],
        "used_repo_config": repo_cfg is not None,
    }


def handle_request(req: dict[str, Any], transport: GitHubTransport | None = None) -> dict[str, Any]:
    """Uniform JSON RPC entry point for desktop ``--github-cmd`` helper."""
    tx = transport or HttpsGitHubTransport()
    action = str(req.get("action") or "").strip()
    try:
        if action == "device_start":
            res = tx.request_device_code(str(req.get("client_id") or ""))
            res["install_app_url"] = install_app_url()
            return {"ok": True, "data": res}

        if action == "device_poll":
            res = tx.poll_device_token(
                str(req.get("client_id") or ""),
                str(req.get("device_code") or ""),
            )
            return {"ok": True, "data": res}

        if action == "refresh_token":
            res = tx.refresh_access_token(
                str(req.get("client_id") or ""),
                str(req.get("refresh_token") or ""),
            )
            return {"ok": True, "data": res}

        if action == "user":
            token = str(req.get("token") or "")
            return {"ok": True, "data": tx.fetch_user(token)}

        if action == "list_repos":
            token = str(req.get("token") or "")
            repos = tx.fetch_authorized_repositories(token)
            return {"ok": True, "data": {"repos": repos, "install_app_url": install_app_url()}}

        if action == "cloud_status":
            cfg = SyncConfig(
                repo=str(req.get("repo") or ""),
                branch=str(req.get("branch") or "main"),
            )
            owner, repo_name = cfg.validate_owner_and_repo()
            token = req.get("token") or None
            head_sha = tx.get_branch_tree_sha(owner, repo_name, cfg.branch.strip(), token)
            commits = tx.get_commits(
                owner,
                repo_name,
                cfg.branch.strip(),
                int(req.get("per_page") or 10),
                token,
            )
            return {"ok": True, "data": {"head_tree_sha": head_sha, "commits": commits}}

        if action == "sync":
            cfg = SyncConfig(
                repo=str(req.get("repo") or ""),
                branch=str(req.get("branch") or "main"),
                project_id=str(req.get("project_id") or DEFAULT_PROJECT_ID),
                root_file=str(req.get("root_file") or DEFAULT_ROOT_FILE),
                exclude_prefixes=list(req.get("exclude_prefixes") or []),
                skip_includes=list(req.get("skip_includes") or []),
                skip_plugins=list(req.get("skip_plugins") or []),
                python_dirs=list(req.get("python_dirs") or []),
            )
            target_dir = Path(str(req.get("target_dir") or ""))
            manifest_path = Path(str(req.get("manifest_path") or ""))
            if not str(req.get("target_dir") or "").strip():
                raise ValueError("target_dir 不能为空")
            if not str(req.get("manifest_path") or "").strip():
                raise ValueError("manifest_path 不能为空")
            token = req.get("token") or None
            result = sync_repository(cfg, token, target_dir, manifest_path, transport=tx)
            return {"ok": True, "data": result}

        return {"ok": False, "error": f"未知操作: {action}"}
    except GitHubUnauthorizedError as exc:
        return {"ok": False, "unauthorized": True, "error": str(exc)}
    except Exception as exc:  # noqa: BLE001
        return {"ok": False, "error": str(exc)}
