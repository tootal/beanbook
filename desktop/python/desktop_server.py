"""Windows desktop launcher wrapping Beanbook's embedded Fava engine.

Reuses ``engine-local/src/main/python/*.py`` directly (TokenGate, content-hash
Beancount cache, dashboard BQL query cache, source_saves routing) without
requiring Chaquopy or Android APIs.

Desktop optimizations:
  * Prefers a fixed loopback port (default 18500) so WebView2 keeps its HTTP
    and V8 bytecode caches across restarts; falls back to an ephemeral port if
    busy.
  * Patches ``FavaDashboards.js`` on the fly in WSGI to short-circuit Babel
    when the config carries ``/* beanbook-precompiled-cjs */``, and serves it
    with ETag / Cache-Control so repeated loads skip re-downloading and
    re-transpiling.
  * Persists a fingerprint-scoped disk cache for ``/api/query``,
    ``/extension/FavaDashboards/{query,v2_config,v2_ledger}``, and
    ``/extension/FavaInvest/*`` so repeated cold starts skip recomputing
    multi-second BQL and investment summaries while invalidating immediately on
    any ledger or dashboard file change.
  * Emits ``BEANBOOK_READY:{...}`` and per-request ``BEANBOOK_REQ:{...}`` lines
    to stdout for Rust-side logging into ``startup.log``.
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import importlib.metadata
import inspect
import ipaddress
import json
import os
import re
import socket
import sys
import tempfile
import threading
import time
import types
from pathlib import Path
from urllib.parse import parse_qs, quote

_ENTRY_MONOTONIC = time.monotonic()

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

_BABEL_TRANSFORM_RE = re.compile(
    r'\(0,([A-Za-z0-9_$]+)\.transform\)\(([A-Za-z0-9_$]+),'
    r'(\{sourceType:"module",filename:"dashboard\.tsx",'
    r'presets:\["react","typescript"\],'
    r'plugins:\["transform-modules-commonjs"\]\})\)'
)
_PRECOMPILED_MARKER = "beanbook-precompiled-cjs"
_DASHBOARDS_CACHE_LOCK = threading.Lock()
_DASHBOARDS_CACHE: dict[str, tuple[bytes, str, bool]] = {}
_MAX_API_BODY_BYTES = 65536
_SHARE_STATE_LOCK = threading.Lock()
_SHARE_STATE: dict[str, object] = {}


def _is_private_ipv4(ip_str: str) -> bool:
    try:
        addr = ipaddress.ip_address(ip_str)
    except ValueError:
        return False
    return isinstance(addr, ipaddress.IPv4Address) and addr.is_private and not addr.is_loopback


def _detect_private_ipv4() -> str:
    """Best-effort detection of this machine's LAN IPv4 address without sending packets."""
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect(("10.255.255.255", 1))
        ip = sock.getsockname()[0]
        if _is_private_ipv4(ip):
            return ip
    except OSError:
        pass
    finally:
        sock.close()

    try:
        _, _, addrs = socket.gethostbyname_ex(socket.gethostname())
        for ip in addrs:
            if _is_private_ipv4(ip):
                return ip
    except OSError:
        pass
    return ""


def _read_json_body(environ) -> dict[str, object]:
    raw_len = (environ.get("CONTENT_LENGTH") or "0").strip()
    try:
        length = int(raw_len)
    except ValueError as exc:
        raise ValueError("invalid Content-Length") from exc
    if length < 0 or length > _MAX_API_BODY_BYTES:
        raise ValueError(f"request body too large (max {_MAX_API_BODY_BYTES} bytes)")
    if length == 0:
        return {}
    data = environ["wsgi.input"].read(length)
    if not data:
        return {}
    parsed = json.loads(data.decode("utf-8"))
    if not isinstance(parsed, dict):
        raise ValueError("JSON body must be an object")
    return parsed


def _json_response(start_response, status: str, payload: dict[str, object]):
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    start_response(
        status,
        [
            ("Content-Type", "application/json; charset=utf-8"),
            ("Content-Length", str(len(body))),
            ("Cache-Control", "no-store"),
        ],
    )
    return [body]


def _handle_share_api(engine_mod, environ, start_response, path_info: str, method: str):
    if path_info == "/__beanbook_api/share/status" and method == "GET":
        import sharing

        stats = sharing.stats()
        with _SHARE_STATE_LOCK:
            info = dict(_SHARE_STATE)
        active = stats.startswith("share=on")
        if not active:
            info = {}
        return _json_response(
            start_response,
            "200 OK",
            {
                "active": active,
                "stats": stats,
                "host": info.get("host"),
                "port": info.get("port"),
                "url": info.get("url"),
                "username": info.get("username"),
                "allow_edits": bool(info.get("allow_edits", False)),
                "detected_host": _detect_private_ipv4(),
            },
        )

    if path_info == "/__beanbook_api/share/start" and method == "POST":
        try:
            body = _read_json_body(environ)
            host = str(body.get("host") or "").strip() or _detect_private_ipv4()
            if not host:
                return _json_response(
                    start_response,
                    "400 Bad Request",
                    {"ok": False, "error": "未能自动探测到局域网 IPv4 地址，请手动填写主机 IP"},
                )
            raw_port = body.get("port", 5001)
            port = int(raw_port) if raw_port is not None and str(raw_port).strip() != "" else 5001
            if port < 0 or port > 65535:
                return _json_response(
                    start_response,
                    "400 Bad Request",
                    {"ok": False, "error": "端口必须在 0–65535 之间"},
                )
            username = str(body.get("username") or "").strip()
            password = str(body.get("password") or "")
            allow_edits = bool(body.get("allow_edits", False))
            if not username or not password:
                return _json_response(
                    start_response,
                    "400 Bad Request",
                    {"ok": False, "error": "用户名和密码不能为空"},
                )

            import sharing

            pw_hash = sharing.hash_password(password)
            diag = engine_mod.share_start(
                host=host,
                port=port,
                username=username,
                password_hash=pw_hash,
                allow_edits=allow_edits,
            )
            kv = _parse_kv(diag)
            bound_host = kv.get("host", host)
            bound_port = int(kv.get("port", str(port)))
            slug = str(engine_mod._state.get("slug", ""))
            encoded_slug = quote(slug, safe="") if slug else ""
            suffix = f"/{encoded_slug}/" if encoded_slug else "/"
            url = f"http://{bound_host}:{bound_port}{suffix}"
            with _SHARE_STATE_LOCK:
                _SHARE_STATE.clear()
                _SHARE_STATE.update(
                    {
                        "host": bound_host,
                        "port": bound_port,
                        "url": url,
                        "username": username,
                        "allow_edits": allow_edits,
                    }
                )
            return _json_response(
                start_response,
                "200 OK",
                {
                    "ok": True,
                    "host": bound_host,
                    "port": bound_port,
                    "url": url,
                    "username": username,
                    "allow_edits": allow_edits,
                },
            )
        except Exception as exc:  # noqa: BLE001
            with _SHARE_STATE_LOCK:
                _SHARE_STATE.clear()
            return _json_response(
                start_response,
                "400 Bad Request",
                {"ok": False, "error": str(exc)},
            )

    if path_info == "/__beanbook_api/share/stop" and method == "POST":
        engine_mod.share_stop()
        with _SHARE_STATE_LOCK:
            _SHARE_STATE.clear()
        return _json_response(start_response, "200 OK", {"ok": True})

    return _json_response(
        start_response,
        "404 Not Found",
        {"ok": False, "error": f"unknown control route: {method} {path_info}"},
    )

_DISK_CACHE_DIR: Path | None = None
_LEDGER_FINGERPRINT: str = ""
_FINGERPRINT_LOCK = threading.Lock()
_FINGERPRINT_CACHE: tuple[float, list[str], str] | None = None  # (checked_at, files, fp)
_FINGERPRINT_TTL_SEC = 1.0
_TRACKED_FILES: list[str] = []
_FAVA_EXTENSION_RE = re.compile(
    r'^\s*\d{4}-\d{2}-\d{2}\s+custom\s+"fava-extension"\s+"([A-Za-z_][A-Za-z0-9_.]*)"',
    re.MULTILINE,
)
_TRACKED_EXT_SUFFIXES = frozenset({".py", ".js", ".mjs", ".cjs"})
_SKIP_TRACKED_DIRS = frozenset({"__pycache__", ".git", "node_modules", "tests", ".venv", "venv"})
_MAX_EXTENSION_FILES_PER_DIR = 500


def _discover_local_vendor_plugin_dirs(ledger_path: Path) -> list[str]:
    """Find ledger-local ``vendor/*`` roots providing declared Fava extensions.

    Many Beancount repositories vendor bespoke Fava extensions (e.g.
    ``vendor/fava-invest``) alongside ``index.bean`` and install them into
    ``.venv`` as non-editable copies. Preferring the live ``vendor/*`` package
    when it directly provides a declared ``custom "fava-extension"`` prevents
    front-end dashboards from drifting out of sync with a stale ``site-packages``
    copy after pulling ledger updates.
    """
    vendor_root = ledger_path.parent / "vendor"
    if not vendor_root.is_dir():
        return []
    try:
        text = ledger_path.read_text(encoding="utf-8", errors="ignore")
    except OSError:
        return []

    declared_pkgs = {
        match.group(1).split(".", 1)[0]
        for match in _FAVA_EXTENSION_RE.finditer(text)
    }
    if not declared_pkgs:
        return []

    discovered: list[str] = []
    try:
        children = sorted(vendor_root.iterdir(), key=lambda p: p.name.lower())
    except OSError:
        return []
    for child in children:
        if not child.is_dir():
            continue
        if any(
            (child / pkg / "__init__.py").is_file() or (child / f"{pkg}.py").is_file()
            for pkg in declared_pkgs
        ):
            discovered.append(str(child.resolve()))
    return discovered


def _merge_plugin_dirs(explicit_plugin_dirs: str, auto_dirs: list[str]) -> str:
    """Combine auto-discovered vendor dirs with explicit user plugin_dirs.

    ``engine._start`` inserts each comma-separated directory at ``sys.path[0]``
    in order, so later items gain higher import priority. Placing auto-discovered
    dirs before explicit dirs ensures explicit user overrides win over vendor
    dirs, and vendor dirs win over ``site-packages``.
    """
    explicit = [item.strip() for item in explicit_plugin_dirs.split(",") if item.strip()]
    seen: set[str] = set()

    def _norm(raw: str) -> str:
        try:
            return os.path.normcase(str(Path(raw).resolve()))
        except OSError:
            return os.path.normcase(raw)

    for item in explicit:
        seen.add(_norm(item))

    merged: list[str] = []
    for item in auto_dirs:
        key = _norm(item)
        if key not in seen:
            seen.add(key)
            merged.append(item)
    merged.extend(explicit)
    return ",".join(merged)


def _walk_tracked_code_files(
    root: Path,
    out: set[str],
    limit: int = _MAX_EXTENSION_FILES_PER_DIR,
) -> None:
    count = 0
    try:
        for dirpath, dirnames, filenames in os.walk(root):
            dirnames[:] = [d for d in dirnames if d not in _SKIP_TRACKED_DIRS]
            for name in filenames:
                if Path(name).suffix.lower() in _TRACKED_EXT_SUFFIXES:
                    out.add(str(Path(dirpath) / name))
                    count += 1
                    if count >= limit:
                        return
    except OSError:
        pass


def _resolve_extension_file(ext: object) -> Path | None:
    cls = ext if isinstance(ext, type) else type(ext)
    candidates: list[str | None] = []
    try:
        candidates.append(inspect.getfile(cls))
    except (TypeError, OSError):
        pass
    mod = sys.modules.get(getattr(cls, "__module__", ""))
    if mod is not None:
        candidates.append(getattr(mod, "__file__", None))
    for raw in candidates:
        if not raw:
            continue
        try:
            resolved = Path(raw).resolve()
            if resolved.is_file():
                return resolved
        except OSError:
            continue
    return None


def _is_relative_to(path: Path, parent: Path) -> bool:
    try:
        path.relative_to(parent)
        return True
    except ValueError:
        return False


def _collect_extension_files(flask_app, plugin_dirs: list[str]) -> set[str]:
    """Collect loaded Fava extension source files so plugin updates invalidate disk cache."""
    files: set[str] = set()
    try:
        self_file = Path(__file__).resolve()
        if self_file.is_file():
            files.add(str(self_file))
        engine_file = SCRIPT_DIR / "engine.py"
        if engine_file.is_file():
            files.add(str(engine_file.resolve()))
    except OSError:
        pass

    resolved_plugin_dirs: list[Path] = []
    for raw in plugin_dirs:
        try:
            p = Path(raw).resolve()
            if p.is_dir():
                resolved_plugin_dirs.append(p)
        except OSError:
            continue

    seen_roots: set[str] = set()
    try:
        ledgers = flask_app.config.get("LEDGERS") or {}
        items = ledgers.items() if hasattr(ledgers, "items") else ()
        for _slug, ledger in items:
            ext_mgr = getattr(ledger, "extensions", None)
            if ext_mgr is None:
                continue
            ext_objs: list[object] = []
            instances = getattr(ext_mgr, "_instances", None)
            if isinstance(instances, dict):
                ext_objs.extend(instances.values())
            exts_attr = getattr(ext_mgr, "_exts", None)
            if isinstance(exts_attr, (list, tuple, set)):
                ext_objs.extend(exts_attr)

            for ext in ext_objs:
                ext_file = _resolve_extension_file(ext)
                if ext_file is None:
                    continue
                is_pkg = ext_file.name == "__init__.py" or (ext_file.parent / "__init__.py").is_file()
                if is_pkg:
                    pkg_root = ext_file.parent
                    root_key = os.path.normcase(str(pkg_root))
                    if root_key not in seen_roots:
                        seen_roots.add(root_key)
                        _walk_tracked_code_files(pkg_root, files)
                else:
                    files.add(str(ext_file))
                    pkg_root = ext_file.parent

                matched_pdir = next(
                    (pdir for pdir in resolved_plugin_dirs if _is_relative_to(ext_file, pdir)),
                    None,
                )
                if matched_pdir is not None:
                    # Also track companion packages in the same plugin dir (e.g. ledger_investment_core).
                    try:
                        for sibling in matched_pdir.iterdir():
                            if sibling.is_dir() and (sibling / "__init__.py").is_file():
                                sib_key = os.path.normcase(str(sibling.resolve()))
                                if sib_key not in seen_roots:
                                    seen_roots.add(sib_key)
                                    _walk_tracked_code_files(sibling.resolve(), files)
                    except OSError:
                        pass
                else:
                    # O(1) distribution lookup to capture companion packages installed alongside the extension.
                    cls = ext if isinstance(ext, type) else type(ext)
                    top_pkg = getattr(cls, "__module__", "").split(".", 1)[0]
                    parent_root = pkg_root.parent if is_pkg else pkg_root
                    for dist_name in (top_pkg, top_pkg.replace("_", "-")):
                        if not dist_name:
                            continue
                        try:
                            dist = importlib.metadata.distribution(dist_name)
                        except importlib.metadata.PackageNotFoundError:
                            continue
                        except Exception:  # noqa: BLE001
                            break
                        for rel_file in dist.files or ():
                            if Path(str(rel_file)).suffix.lower() not in _TRACKED_EXT_SUFFIXES:
                                continue
                            try:
                                full = Path(dist.locate_file(rel_file)).resolve()
                                if full.is_file() and _is_relative_to(full, parent_root):
                                    files.add(str(full))
                            except OSError:
                                continue
                        break
    except Exception:  # noqa: BLE001
        pass

    return files


def _default_cache_dir() -> Path:
    configured = os.environ.get("BEANBOOK_DESKTOP_CACHE_DIR", "").strip()
    if configured:
        return Path(configured)
    local_app = os.environ.get("LOCALAPPDATA", "").strip()
    if local_app:
        return Path(local_app) / "BeanbookDesktop" / "cache" / "responses"
    return Path(tempfile.gettempdir()) / "beanbook-desktop-cache"


def _compute_files_fingerprint(files: list[str]) -> str:
    digest = hashlib.sha256()
    for raw in sorted(set(files)):
        digest.update(raw.encode("utf-8") + b"\0")
        try:
            st = os.stat(raw)
            digest.update(f"{st.st_mtime_ns}:{st.st_size}\0".encode("ascii"))
        except OSError:
            digest.update(b"missing\0")
    return digest.hexdigest()[:16]


def _collect_tracked_files(
    flask_app,
    ledger_path: Path,
    plugin_dirs: list[str] | None = None,
) -> list[str]:
    files: set[str] = {str(ledger_path)}
    try:
        ledgers = flask_app.config.get("LEDGERS") or {}
        if hasattr(ledgers, "items"):
            for _slug, ledger in ledgers.items():
                opts = getattr(ledger, "options", None) or {}
                for inc in opts.get("include") or ():
                    files.add(str(inc))
    except Exception:  # noqa: BLE001
        pass

    base_dir = ledger_path.parent
    for extra in (
        base_dir / "dashboards.tsx",
        base_dir / "dashboards.ts",
        base_dir / "dashboards.yaml",
        base_dir / "dashboards" / "dashboards.tsx",
    ):
        if extra.is_file():
            files.add(str(extra))

    files.update(_collect_extension_files(flask_app, plugin_dirs or []))
    return sorted(files)


def _current_fingerprint() -> str:
    global _FINGERPRINT_CACHE
    now = time.monotonic()
    with _FINGERPRINT_LOCK:
        if _FINGERPRINT_CACHE is not None and (now - _FINGERPRINT_CACHE[0]) < _FINGERPRINT_TTL_SEC:
            return _FINGERPRINT_CACHE[2]
        fp = _compute_files_fingerprint(_TRACKED_FILES)
        _FINGERPRINT_CACHE = (now, _TRACKED_FILES, fp)
        return fp


def _prune_stale_disk_cache(cache_dir: Path, keep_fp: str) -> None:
    def _runner() -> None:
        try:
            if not cache_dir.is_dir():
                return
            prefix = f"{keep_fp}_"
            for entry in cache_dir.iterdir():
                if entry.is_file() and entry.name.endswith(".cache") and not entry.name.startswith(prefix):
                    try:
                        entry.unlink()
                    except OSError:
                        pass
        except OSError:
            pass

    threading.Thread(target=_runner, name="beanbook-cache-prune", daemon=True).start()


def _is_cacheable_path(path_info: str) -> bool:
    if path_info.endswith("/api/query"):
        return True
    if path_info.endswith("/extension/FavaDashboards/query"):
        return True
    if path_info.endswith("/extension/FavaDashboards/v2_config"):
        return True
    if path_info.endswith("/extension/FavaDashboards/v2_ledger"):
        return True
    if "/extension/FavaInvest/" in path_info:
        return True
    return False


def _is_logged_path(path_info: str) -> bool:
    if _is_cacheable_path(path_info):
        return True
    if path_info.endswith("/extension/FavaDashboards/"):
        return True
    if path_info.endswith("/extension_js_module/FavaDashboards.js"):
        return True
    return False


def _short_query_label(query_string: str) -> str:
    if not query_string:
        return ""
    params = parse_qs(query_string, keep_blank_values=False)
    for key in ("query_string", "bql"):
        vals = params.get(key)
        if vals and vals[0]:
            compact = re.sub(r"\s+", " ", vals[0]).strip()
            return compact[:60]
    return query_string[:60]


def _short_path_label(path_info: str) -> str:
    for marker in (
        "/api/query",
        "/extension/FavaDashboards/query",
        "/extension/FavaDashboards/v2_config",
        "/extension/FavaDashboards/v2_ledger",
        "/extension/FavaDashboards/",
        "/extension_js_module/FavaDashboards.js",
    ):
        if path_info.endswith(marker):
            return marker
    idx = path_info.find("/extension/FavaInvest/")
    if idx != -1:
        return path_info[idx:]
    return path_info[-48:]


def _read_disk_cache(cache_file: Path) -> tuple[str, bytes] | None:
    try:
        raw = cache_file.read_bytes()
    except OSError:
        return None
    nl = raw.find(b"\n")
    if nl <= 0:
        return None
    try:
        meta = json.loads(raw[:nl].decode("utf-8"))
        content_type = str(meta.get("content_type") or "application/json")
    except Exception:  # noqa: BLE001
        return None
    return content_type, raw[nl + 1 :]


def _write_disk_cache(cache_file: Path, content_type: str, body: bytes) -> None:
    try:
        cache_file.parent.mkdir(parents=True, exist_ok=True)
        header = json.dumps({"content_type": content_type}).encode("utf-8") + b"\n"
        fd, tmp_name = tempfile.mkstemp(
            prefix=".bbcache-", suffix=".tmp", dir=str(cache_file.parent)
        )
        try:
            with os.fdopen(fd, "wb") as handle:
                handle.write(header)
                handle.write(body)
            os.replace(tmp_name, cache_file)
        except BaseException:
            try:
                os.unlink(tmp_name)
            except OSError:
                pass
            raise
    except OSError:
        pass


def _patch_fava_dashboards_js(raw: bytes) -> tuple[bytes, bool]:
    """Inject the precompiled-CJS Babel fast path when absent."""
    text = raw.decode("utf-8", errors="ignore")
    if _PRECOMPILED_MARKER in text:
        return raw, True
    patched, count = _BABEL_TRANSFORM_RE.subn(
        r'(typeof \2==="string"&&\2.indexOf("/* beanbook-precompiled-cjs */")!==-1?'
        r'{code:\2}:(0,\1.transform)(\2,\3))',
        text,
        count=1,
    )
    if count == 0:
        return raw, False
    return patched.encode("utf-8"), True


def _ensure_cheroot_compat() -> None:
    """Provide a minimal cheroot.wsgi.Server shim backed by werkzeug if absent."""
    try:
        import cheroot.wsgi  # noqa: F401
        return
    except ImportError:
        pass

    from werkzeug.serving import make_server

    class _WerkzeugServerShim:
        def __init__(self, bind_addr, wsgi_app, numthreads=4):
            self._host, self._port = bind_addr
            self._app = wsgi_app
            self._http = None
            self.bind_addr = bind_addr

        def prepare(self) -> None:
            self._http = make_server(
                self._host,
                self._port,
                self._app,
                threaded=True,
            )
            addr = self._http.server_address
            self.bind_addr = (addr[0], addr[1])

        def serve(self) -> None:
            if self._http is None:
                self.prepare()
            assert self._http is not None
            self._http.serve_forever()

        def stop(self) -> None:
            if self._http is not None:
                self._http.shutdown()
                self._http.server_close()
                self._http = None

    cheroot_mod = types.ModuleType("cheroot")
    wsgi_mod = types.ModuleType("cheroot.wsgi")
    wsgi_mod.Server = _WerkzeugServerShim  # type: ignore[attr-defined]
    cheroot_mod.wsgi = wsgi_mod  # type: ignore[attr-defined]
    sys.modules["cheroot"] = cheroot_mod
    sys.modules["cheroot.wsgi"] = wsgi_mod


def _install_preferred_port_server(preferred_port: int) -> dict[str, str]:
    """Patch cheroot.wsgi.Server.prepare to try preferred_port before port 0."""
    state = {"port_mode": "ephemeral"}
    if preferred_port <= 0:
        return state

    import cheroot.wsgi as wsgi_mod

    server_cls = wsgi_mod.Server
    if getattr(server_cls, "_beanbook_preferred_port_wrapped", False):
        return state

    orig_prepare = server_cls.prepare

    def _patched_prepare(self) -> None:
        requested = self.bind_addr
        if (
            isinstance(requested, tuple)
            and len(requested) == 2
            and requested[1] == 0
            and preferred_port > 0
        ):
            self.bind_addr = (requested[0], preferred_port)
            try:
                orig_prepare(self)
                state["port_mode"] = "fixed"
                return
            except OSError:
                self.bind_addr = requested
        orig_prepare(self)
        state["port_mode"] = "ephemeral"

    server_cls.prepare = _patched_prepare  # type: ignore[method-assign]
    server_cls._beanbook_preferred_port_wrapped = True  # type: ignore[attr-defined]
    return state


class DesktopWriteSink:
    """Atomic file writer sink for Fava's editor saves on desktop."""

    def commit(
        self,
        target_path: str,
        content_path: str,
        expected_sha256: str,
        operation: str,
        via_share: bool,
    ) -> str:
        target = Path(target_path)
        source = Path(content_path)
        try:
            data = source.read_bytes()
        except OSError as exc:
            return f"error: failed to read staged content: {exc}"

        try:
            if target.exists():
                current_hash = hashlib.sha256(target.read_bytes()).hexdigest()
                if expected_sha256 and current_hash != expected_sha256:
                    return (
                        "error: file was modified externally while editing; "
                        "reload before saving"
                    )
            elif expected_sha256:
                return "error: file no longer exists on disk"

            target.parent.mkdir(parents=True, exist_ok=True)
            fd, tmp_name = tempfile.mkstemp(
                prefix=".beanbook-", suffix=".tmp", dir=str(target.parent)
            )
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
            return "ok"
        except OSError as exc:
            return f"error: {exc}"


_EMIT_LOCK = threading.Lock()


def _emit(prefix: str, payload: dict[str, object]) -> None:
    line = f"{prefix}{json.dumps(payload, ensure_ascii=False)}\n"
    encoded = line.encode("utf-8")
    with _EMIT_LOCK:
        sys.stdout.buffer.write(encoded)
        sys.stdout.buffer.flush()


def _emit_req(
    method: str,
    path_info: str,
    query_string: str,
    status: int,
    cache_state: str,
    elapsed_ms: int,
    num_bytes: int,
) -> None:
    try:
        _emit(
            "BEANBOOK_REQ:",
            {
                "method": method,
                "path": _short_path_label(path_info),
                "cache": cache_state,
                "status": status,
                "ms": elapsed_ms,
                "bytes": num_bytes,
                "q": _short_query_label(query_string),
            },
        )
    except Exception:  # noqa: BLE001
        pass


def _current_ledger_context(engine_mod):
    gate = engine_mod._state.get("gate")
    flask_app = getattr(gate, "_app", None)
    if flask_app is None:
        raise RuntimeError("Fava 应用尚未就绪")
    ledgers = flask_app.config.get("LEDGERS") or {}
    slug = str(engine_mod._state.get("slug") or "")
    ledger = None
    if hasattr(ledgers, "get"):
        ledger = ledgers.get(slug)
        if ledger is None and len(ledgers):
            ledger = next(iter(ledgers.values()))
    if ledger is None:
        raise RuntimeError("当前没有已加载的账本")
    return ledger


def _format_beancount_entry(payload: dict[str, object]) -> str:
    def _esc(val: str) -> str:
        return val.replace("\\", "\\\\").replace('"', '\\"').replace("\r", " ").replace("\n", " ").strip()

    date_str = str(payload.get("date") or "").strip()
    if not re.match(r"^\d{4}-\d{2}-\d{2}$", date_str):
        raise ValueError("日期格式必须为 YYYY-MM-DD")
    flag = str(payload.get("flag") or "*").strip()
    if flag not in ("*", "!"):
        flag = "*"
    payee = _esc(str(payload.get("payee") or ""))
    narration = _esc(str(payload.get("narration") or ""))
    raw_tags = payload.get("tags") or []
    tags: list[str] = []
    if isinstance(raw_tags, str):
        raw_tags = re.split(r"[\s,]+", raw_tags)
    for t in raw_tags:
        clean = re.sub(r"[^A-Za-z0-9_\-./]", "", str(t).lstrip("#").strip())
        if clean:
            tags.append(f"#{clean}")

    header = f"{date_str} {flag}"
    if payee:
        header += f' "{payee}"'
    header += f' "{narration}"'
    if tags:
        header += " " + " ".join(tags)

    raw_postings = payload.get("postings") or []
    if not isinstance(raw_postings, list) or len(raw_postings) < 2:
        raise ValueError("至少需要 2 条分录（Posting）")

    lines = [header]
    for idx, p in enumerate(raw_postings, start=1):
        if not isinstance(p, dict):
            raise ValueError(f"第 {idx} 条分录格式无效")
        account = str(p.get("account") or "").strip()
        if not account:
            raise ValueError(f"第 {idx} 条分录缺少账户名")
        amount = str(p.get("amount") or "").strip()
        currency = str(p.get("currency") or "").strip().upper()
        if amount:
            if not currency:
                raise ValueError(f"第 {idx} 条分录填写金额后必须指定币种")
            lines.append(f"  {account}  {amount} {currency}")
        else:
            lines.append(f"  {account}")
    return "\n".join(lines)


def _handle_entry_api(engine_mod, environ, start_response, path_info: str, method: str):
    if path_info == "/__beanbook_api/entry/meta" and method == "GET":
        try:
            ledger = _current_ledger_context(engine_mod)
            main_file = Path(str(ledger.beancount_file_path)).resolve()
            root_dir = main_file.parent

            accounts = sorted(str(a) for a in (getattr(ledger, "accounts", None) or ()))
            opts = getattr(ledger, "options", None) or {}
            currencies = [str(c) for c in (opts.get("operating_currency") or [])]

            payees_seen: set[str] = set()
            payees: list[str] = []
            ccy_seen: set[str] = set(currencies)
            all_entries = getattr(ledger, "all_entries", None) or []
            for entry in reversed(all_entries):
                payee = getattr(entry, "payee", None)
                if payee and payee not in payees_seen:
                    payees_seen.add(payee)
                    payees.append(str(payee))
                    if len(payees) >= 200:
                        break
                if len(currencies) < 12:
                    for posting in getattr(entry, "postings", None) or ():
                        units = getattr(posting, "units", None)
                        cur = getattr(units, "currency", None)
                        if cur and cur not in ccy_seen:
                            ccy_seen.add(cur)
                            currencies.append(str(cur))

            files: list[str] = []
            seen_files: set[str] = set()
            for raw_inc in [str(main_file), *(opts.get("include") or ())]:
                p = Path(raw_inc).resolve()
                if p.is_file() and p.suffix.lower() in {".bean", ".beancount"}:
                    try:
                        p.relative_to(root_dir)
                    except ValueError:
                        continue
                    sp = str(p)
                    if sp not in seen_files:
                        seen_files.add(sp)
                        files.append(sp)

            return _json_response(
                start_response,
                "200 OK",
                {
                    "ok": True,
                    "accounts": accounts,
                    "currencies": currencies or ["CNY", "USD"],
                    "payees": payees,
                    "files": files,
                    "default_file": str(main_file),
                    "ledger_dir": str(root_dir),
                },
            )
        except Exception as exc:  # noqa: BLE001
            return _json_response(start_response, "500 Internal Server Error", {"ok": False, "error": str(exc)})

    if path_info == "/__beanbook_api/entry/append" and method == "POST":
        try:
            body = _read_json_body(environ)
            ledger = _current_ledger_context(engine_mod)
            main_file = Path(str(ledger.beancount_file_path)).resolve()
            root_dir = main_file.parent

            raw_target = str(body.get("target_file") or str(main_file)).strip()
            target = Path(raw_target).resolve()
            try:
                target.relative_to(root_dir)
            except ValueError as exc:
                raise ValueError("目标文件必须位于当前账本目录内") from exc
            if target.suffix.lower() not in {".bean", ".beancount"}:
                raise ValueError("目标文件必须是 .bean 或 .beancount")
            if not target.is_file():
                raise ValueError(f"目标文件不存在: {target}")

            entry_text = _format_beancount_entry(body)

            import writer

            original = writer.read_text(str(target))
            expected_sha = hashlib.sha256(original.encode("utf-8")).hexdigest()
            eol = "\r\n" if "\r\n" in original else "\n"
            formatted = entry_text.replace("\n", eol)
            if not original:
                updated = formatted + eol
            elif original.endswith(eol + eol):
                updated = original + formatted + eol
            elif original.endswith(eol):
                updated = original + eol + formatted + eol
            else:
                updated = original + eol + eol + formatted + eol

            with tempfile.TemporaryDirectory(prefix="bb-entry-") as td:
                td_path = Path(td)
                text_tmp = td_path / "candidate.bean"
                err_tmp = td_path / "errors.json"
                text_tmp.write_bytes(updated.encode("utf-8"))
                writer.check_source(str(text_tmp), str(target), str(main_file), str(err_tmp))
                errors = json.loads(err_tmp.read_text(encoding="utf-8"))
                if errors:
                    first = errors[0]
                    msg = f"语法校验未通过（第 {first.get('line')} 行）: {first.get('message')}"
                    return _json_response(
                        start_response,
                        "400 Bad Request",
                        {"ok": False, "error": msg, "errors": errors},
                    )
                status = DesktopWriteSink().commit(
                    str(target), str(text_tmp), expected_sha, "append", False
                )
                if status != "ok":
                    return _json_response(
                        start_response,
                        "409 Conflict",
                        {"ok": False, "error": status},
                    )

            return _json_response(
                start_response,
                "200 OK",
                {"ok": True, "entry_text": entry_text, "target_file": str(target)},
            )
        except Exception as exc:  # noqa: BLE001
            return _json_response(start_response, "400 Bad Request", {"ok": False, "error": str(exc)})

    return _json_response(
        start_response,
        "404 Not Found",
        {"ok": False, "error": f"unknown entry route: {method} {path_info}"},
    )


def _handle_script_api(engine_mod, environ, start_response, path_info: str, method: str):
    if path_info == "/__beanbook_api/script/run" and method == "POST":
        try:
            body = _read_json_body(environ)
            script_path = str(body.get("script_path") or "").strip()
            if not script_path:
                raise ValueError("script_path 不能为空")
            sp = Path(script_path).resolve()
            if not sp.is_file() or sp.suffix.lower() != ".py":
                raise ValueError(f"脚本文件不存在或不是 .py 文件: {script_path}")

            timeout_s = float(body.get("timeout_seconds", 30.0))
            handle = str(body.get("handle") or f"desktop-{int(time.time() * 1000)}")
            ledger_path = ""
            try:
                ledger = _current_ledger_context(engine_mod)
                ledger_path = str(ledger.beancount_file_path)
            except Exception:  # noqa: BLE001
                pass

            import plugins

            res = plugins.run_script(
                script_path=str(sp),
                ledger_path=ledger_path,
                timeout_seconds=timeout_s,
                allow_bridge=True,
                handle=handle,
            )
            return _json_response(start_response, "200 OK", {"ok": True, "result": res})
        except Exception as exc:  # noqa: BLE001
            return _json_response(start_response, "400 Bad Request", {"ok": False, "error": str(exc)})

    if path_info == "/__beanbook_api/script/cancel" and method == "POST":
        try:
            body = _read_json_body(environ)
            handle = str(body.get("handle") or "").strip()
            import plugins

            plugins.cancel_script(handle)
            return _json_response(start_response, "200 OK", {"ok": True})
        except Exception as exc:  # noqa: BLE001
            return _json_response(start_response, "400 Bad Request", {"ok": False, "error": str(exc)})

    return _json_response(
        start_response,
        "404 Not Found",
        {"ok": False, "error": f"unknown script route: {method} {path_info}"},
    )


def _install_auth_bootstrap(engine_mod) -> None:
    """Wrap engine.TokenGate for cookie bootstrap, Babel fast path, and disk cache."""
    base_gate = engine_mod.TokenGate
    token_cookie = engine_mod.TOKEN_COOKIE

    class BootstrapTokenGate(base_gate):  # type: ignore[misc,valid-type]
        def __call__(self, environ, start_response):
            path_info = environ.get("PATH_INFO", "")
            method = environ.get("REQUEST_METHOD", "GET")
            query_string = environ.get("QUERY_STRING", "")

            if (
                path_info == "/__beanbook_auth"
                and method == "GET"
                and environ.get("HTTP_HOST", "") in self.expected_hosts
            ):
                params = parse_qs(query_string, keep_blank_values=False)
                supplied = (params.get("token") or [""])[0]
                if supplied and hmac.compare_digest(
                    supplied.encode("utf-8"), self._token.encode("utf-8")
                ):
                    target = (params.get("next") or ["/"])[0]
                    if not target.startswith("/") or target.startswith("//"):
                        target = "/"
                    # Ensure non-ASCII ledger slugs are valid ASCII HTTP Location headers.
                    target = quote(target, safe="/:@!$&'()*+,;=-._~%?#")
                    cookie = (
                        f"{token_cookie}={self._token}; "
                        "HttpOnly; SameSite=Strict; Path=/"
                    )
                    start_response(
                        "302 Found",
                        [
                            ("Location", target),
                            ("Set-Cookie", cookie),
                            ("Cache-Control", "no-store"),
                            ("Content-Length", "0"),
                        ],
                    )
                    return [b""]

            if path_info.startswith("/__beanbook_api/"):
                if environ.get("HTTP_HOST", "") not in self.expected_hosts:
                    return _json_response(
                        start_response,
                        "403 Forbidden",
                        {"ok": False, "error": "forbidden host"},
                    )
                header_token = environ.get("HTTP_X_BEANBOOK_TOKEN", "")
                token_ok = bool(header_token) and hmac.compare_digest(
                    header_token.encode("utf-8"), self._token.encode("utf-8")
                )
                if not (token_ok or self._authorised(environ)):
                    return _json_response(
                        start_response,
                        "401 Unauthorized",
                        {"ok": False, "error": "unauthorized"},
                    )
                if path_info.startswith("/__beanbook_api/entry/"):
                    return _handle_entry_api(engine_mod, environ, start_response, path_info, method)
                if path_info.startswith("/__beanbook_api/script/"):
                    return _handle_script_api(engine_mod, environ, start_response, path_info, method)
                return _handle_share_api(engine_mod, environ, start_response, path_info, method)

            if method == "GET" and self._authorised(environ):
                if path_info.endswith("/FavaDashboards.js"):
                    return self._serve_patched_dashboards_js(
                        environ, start_response, path_info, query_string
                    )
                if _is_cacheable_path(path_info) and _DISK_CACHE_DIR is not None:
                    return self._serve_disk_cached(
                        environ, start_response, path_info, query_string
                    )
                if _is_logged_path(path_info):
                    return self._serve_timed(
                        environ, start_response, path_info, query_string
                    )

            return super().__call__(environ, start_response)

        def _serve_timed(self, environ, start_response, path_info: str, query_string: str):
            t0 = time.monotonic()
            meta = {"status": 500, "bytes": 0}

            def _wrap_start(status, headers, exc_info=None):
                try:
                    meta["status"] = int(str(status).split(" ", 1)[0])
                except ValueError:
                    meta["status"] = 0
                return start_response(status, headers, exc_info)

            chunks = super().__call__(environ, _wrap_start)
            try:
                body = b"".join(chunks)
            finally:
                close = getattr(chunks, "close", None)
                if callable(close):
                    close()
            meta["bytes"] = len(body)
            _emit_req(
                "GET",
                path_info,
                query_string,
                meta["status"],
                "BYPASS",
                int((time.monotonic() - t0) * 1000),
                meta["bytes"],
            )
            return [body]

        def _serve_disk_cached(self, environ, start_response, path_info: str, query_string: str):
            t0 = time.monotonic()
            fp = _current_fingerprint()
            key_hash = hashlib.sha256(f"{path_info}\0{query_string}".encode("utf-8")).hexdigest()[:24]
            assert _DISK_CACHE_DIR is not None
            cache_file = _DISK_CACHE_DIR / f"{fp}_{key_hash}.cache"

            cached = _read_disk_cache(cache_file)
            if cached is not None:
                content_type, body = cached
                start_response(
                    "200 OK",
                    [
                        ("Content-Type", content_type),
                        ("Content-Length", str(len(body))),
                        ("X-Beanbook-Cache", "HIT"),
                        ("Cache-Control", "no-store"),
                    ],
                )
                _emit_req(
                    "GET",
                    path_info,
                    query_string,
                    200,
                    "HIT",
                    int((time.monotonic() - t0) * 1000),
                    len(body),
                )
                return [body]

            # Ask downstream for uncompressed bytes so we store canonical response data.
            upstream_env = dict(environ)
            upstream_env.pop("HTTP_ACCEPT_ENCODING", None)
            captured: dict[str, object] = {"status": "500 Internal Server Error", "headers": []}

            def _capture(status, headers, exc_info=None):
                captured["status"] = status
                captured["headers"] = list(headers)

            chunks = super().__call__(upstream_env, _capture)
            try:
                body = b"".join(chunks)
            finally:
                close = getattr(chunks, "close", None)
                if callable(close):
                    close()

            status_str = str(captured["status"])
            headers = list(captured["headers"])  # type: ignore[arg-type]
            try:
                status_code = int(status_str.split(" ", 1)[0])
            except ValueError:
                status_code = 0

            content_type = "application/json"
            for hk, hv in headers:
                if str(hk).lower() == "content-type":
                    content_type = str(hv)
                    break

            if status_code == 200:
                _write_disk_cache(cache_file, content_type, body)
                out_headers = [
                    (hk, hv)
                    for hk, hv in headers
                    if str(hk).lower() not in ("content-length", "content-encoding")
                ]
                out_headers.append(("Content-Length", str(len(body))))
                out_headers.append(("X-Beanbook-Cache", "MISS"))
                start_response(status_str, out_headers)
            else:
                start_response(status_str, headers)

            _emit_req(
                "GET",
                path_info,
                query_string,
                status_code,
                "MISS" if status_code == 200 else "ERR",
                int((time.monotonic() - t0) * 1000),
                len(body),
            )
            return [body]

        def _serve_patched_dashboards_js(
            self, environ, start_response, cache_key: str, query_string: str
        ):
            t0 = time.monotonic()
            with _DASHBOARDS_CACHE_LOCK:
                cached = _DASHBOARDS_CACHE.get(cache_key)

            cache_state = "MEM"
            if cached is None:
                cache_state = "MISS"
                # Request uncompressed full body from downstream once.
                upstream_env = dict(environ)
                upstream_env.pop("HTTP_IF_NONE_MATCH", None)
                upstream_env.pop("HTTP_IF_MODIFIED_SINCE", None)
                upstream_env.pop("HTTP_ACCEPT_ENCODING", None)

                captured: dict[str, object] = {"status": "500 Internal Server Error", "headers": []}

                def _capture(status, headers, exc_info=None):
                    captured["status"] = status
                    captured["headers"] = list(headers)

                chunks = super().__call__(upstream_env, _capture)
                try:
                    raw = b"".join(chunks)
                finally:
                    close = getattr(chunks, "close", None)
                    if callable(close):
                        close()

                status_str = str(captured["status"])
                if not status_str.startswith("200"):
                    start_response(status_str, captured["headers"])  # type: ignore[arg-type]
                    return [raw]

                patched_bytes, fastpath_ok = _patch_fava_dashboards_js(raw)
                etag = f'"bb-{hashlib.sha256(patched_bytes).hexdigest()[:16]}"'
                with _DASHBOARDS_CACHE_LOCK:
                    _DASHBOARDS_CACHE[cache_key] = (patched_bytes, etag, fastpath_ok)
                cached = (patched_bytes, etag, fastpath_ok)

            body, etag, fastpath_ok = cached
            inm = environ.get("HTTP_IF_NONE_MATCH", "")
            common_headers = [
                ("Cache-Control", "public, max-age=86400"),
                ("ETag", etag),
                ("X-Beanbook-Babel-Fastpath", "1" if fastpath_ok else "0"),
            ]
            if inm and etag in inm:
                start_response("304 Not Modified", common_headers)
                _emit_req(
                    "GET",
                    cache_key,
                    query_string,
                    304,
                    "304",
                    int((time.monotonic() - t0) * 1000),
                    0,
                )
                return [b""]

            start_response(
                "200 OK",
                [
                    ("Content-Type", "application/javascript; charset=utf-8"),
                    ("Content-Length", str(len(body))),
                    *common_headers,
                ],
            )
            _emit_req(
                "GET",
                cache_key,
                query_string,
                200,
                cache_state,
                int((time.monotonic() - t0) * 1000),
                len(body),
            )
            return [body]

    engine_mod.TokenGate = BootstrapTokenGate


def _parse_kv(diag: str) -> dict[str, str]:
    result: dict[str, str] = {}
    for item in diag.split():
        if "=" in item:
            key, val = item.split("=", 1)
            result[key] = val
    return result


def _watch_stdin(engine_mod) -> None:
    def _runner() -> None:
        try:
            while True:
                chunk = sys.stdin.buffer.read(64)
                if not chunk:
                    break
        except Exception:  # noqa: BLE001
            pass
        try:
            engine_mod.stop()
        except Exception:  # noqa: BLE001
            pass
        os._exit(0)

    thread = threading.Thread(target=_runner, name="beanbook-stdin-watch", daemon=True)
    thread.start()


def main() -> int:
    global _DISK_CACHE_DIR, _TRACKED_FILES, _LEDGER_FINGERPRINT, _FINGERPRINT_CACHE

    parser = argparse.ArgumentParser(description="Beanbook desktop Fava engine launcher")
    parser.add_argument(
        "--github-cmd",
        action="store_true",
        help="Run a single stdlib-only GitHub sync JSON request from stdin and exit",
    )
    parser.add_argument(
        "--backup-cmd",
        action="store_true",
        help="Run a single stdlib-only .bcaz backup JSON request from stdin and exit",
    )
    parser.add_argument(
        "--templates-cmd",
        action="store_true",
        help="Run a single stdlib-only entry templates JSON request from stdin and exit",
    )
    parser.add_argument("--ledger", required=False, default="", help="Path to main .bean/.beancount file")
    parser.add_argument("--token", required=False, default="", help="Per-process session token")
    parser.add_argument("--plugin-dirs", default="", help="Comma-separated plugin directories")
    parser.add_argument(
        "--preferred-port",
        type=int,
        default=18500,
        help="Preferred fixed loopback port (0 to disable)",
    )
    parser.add_argument(
        "--no-poll-watcher",
        action="store_true",
        help="Use watchfiles/OS watcher instead of polling",
    )
    args = parser.parse_args()

    if args.github_cmd:
        # Lightweight helper mode: never imports fava, beancount, or engine.
        import github_sync

        try:
            raw = sys.stdin.buffer.read().decode("utf-8-sig")
            req = json.loads(raw) if raw.strip() else {}
            resp = github_sync.handle_request(req)
        except Exception as exc:  # noqa: BLE001
            resp = {"ok": False, "error": str(exc)}
        sys.stdout.buffer.write((json.dumps(resp, ensure_ascii=False) + "\n").encode("utf-8"))
        sys.stdout.buffer.flush()
        return 0 if resp.get("ok") else 1

    if args.backup_cmd:
        import backup

        try:
            raw = sys.stdin.buffer.read().decode("utf-8-sig")
            req = json.loads(raw) if raw.strip() else {}
            resp = backup.handle_request(req)
        except Exception as exc:  # noqa: BLE001
            resp = {"ok": False, "error": str(exc)}
        sys.stdout.buffer.write((json.dumps(resp, ensure_ascii=False) + "\n").encode("utf-8"))
        sys.stdout.buffer.flush()
        return 0 if resp.get("ok") else 1

    if args.templates_cmd:
        import templates

        try:
            raw = sys.stdin.buffer.read().decode("utf-8-sig")
            req = json.loads(raw) if raw.strip() else {}
            resp = templates.handle_request(req)
        except Exception as exc:  # noqa: BLE001
            resp = {"ok": False, "error": str(exc)}
        sys.stdout.buffer.write((json.dumps(resp, ensure_ascii=False) + "\n").encode("utf-8"))
        sys.stdout.buffer.flush()
        return 0 if resp.get("ok") else 1

    if not args.ledger or not args.token:
        parser.error("--ledger and --token are required unless --github-cmd, --backup-cmd, or --templates-cmd is set")

    _ensure_cheroot_compat()
    port_state = _install_preferred_port_server(args.preferred_port)
    _DISK_CACHE_DIR = _default_cache_dir()

    try:
        import engine

        import_ms = int((time.monotonic() - _ENTRY_MONOTONIC) * 1000)

        _install_auth_bootstrap(engine)
        engine.set_source_sink(DesktopWriteSink())

        ledger_resolved = Path(args.ledger).resolve()
        auto_plugin_dirs = _discover_local_vendor_plugin_dirs(ledger_resolved)
        effective_plugin_dirs = _merge_plugin_dirs(args.plugin_dirs, auto_plugin_dirs)
        diag = engine.start(
            ledger_path=str(ledger_resolved),
            token=args.token,
            poll_watcher=not args.no_poll_watcher,
            plugin_dirs=effective_plugin_dirs,
        )
        gate = engine._state.get("gate")
        flask_app = getattr(gate, "_app", None)
        if flask_app is not None:
            tracked_plugin_dirs = [d for d in effective_plugin_dirs.split(",") if d]
            _TRACKED_FILES = _collect_tracked_files(
                flask_app, ledger_resolved, plugin_dirs=tracked_plugin_dirs
            )
            _LEDGER_FINGERPRINT = _compute_files_fingerprint(_TRACKED_FILES)
            with _FINGERPRINT_LOCK:
                _FINGERPRINT_CACHE = (time.monotonic(), _TRACKED_FILES, _LEDGER_FINGERPRINT)
            _prune_stale_disk_cache(_DISK_CACHE_DIR, _LEDGER_FINGERPRINT)

        info = _parse_kv(diag)
        port = int(info["port"])
        slug = info.get("slug", "")
        encoded_slug = quote(slug, safe="") if slug else ""
        next_path = f"/{encoded_slug}/" if encoded_slug else "/"
        auth_url = f"http://127.0.0.1:{port}/__beanbook_auth?token={quote(args.token, safe='')}&next={quote(next_path, safe='')}"
        total_ms = int((time.monotonic() - _ENTRY_MONOTONIC) * 1000)

        _emit(
            "BEANBOOK_READY:",
            {
                "port": port,
                "port_mode": port_state["port_mode"],
                "slug": slug,
                "auth_url": auth_url,
                "base_url": f"http://127.0.0.1:{port}{next_path}",
                "import_ms": import_ms,
                "fava_app_ms": int(info.get("fava_app_ms", "0")),
                "total_ms": total_ms,
                "babel_fastpath_enabled": True,
                "disk_cache_fp": _LEDGER_FINGERPRINT,
                "tracked_files": len(_TRACKED_FILES),
                "auto_plugin_dirs": auto_plugin_dirs,
                "versions": engine.versions(),
            },
        )
        _watch_stdin(engine)

        # Keep main thread alive until stdin closes or interrupted.
        stop_event = threading.Event()
        try:
            stop_event.wait()
        except KeyboardInterrupt:
            pass
        engine.stop()
        return 0
    except Exception as exc:  # noqa: BLE001
        import traceback

        _emit(
            "BEANBOOK_ERROR:",
            {
                "error": str(exc),
                "traceback": traceback.format_exc(),
            },
        )
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
