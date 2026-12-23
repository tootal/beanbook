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
  * Reports per-phase startup timings (import_ms, fava_app_ms, total_ms).
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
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


def _install_auth_bootstrap(engine_mod) -> None:
    """Wrap engine.TokenGate for cookie bootstrap and FavaDashboards.js fast path."""
    base_gate = engine_mod.TokenGate
    token_cookie = engine_mod.TOKEN_COOKIE

    class BootstrapTokenGate(base_gate):  # type: ignore[misc,valid-type]
        def __call__(self, environ, start_response):
            path_info = environ.get("PATH_INFO", "")
            method = environ.get("REQUEST_METHOD", "GET")

            if (
                path_info == "/__beanbook_auth"
                and method == "GET"
                and environ.get("HTTP_HOST", "") in self.expected_hosts
            ):
                params = parse_qs(environ.get("QUERY_STRING", ""), keep_blank_values=False)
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
                return _handle_share_api(engine_mod, environ, start_response, path_info, method)

            if (
                method == "GET"
                and path_info.endswith("/FavaDashboards.js")
                and self._authorised(environ)
            ):
                return self._serve_patched_dashboards_js(environ, start_response, path_info)

            return super().__call__(environ, start_response)

        def _serve_patched_dashboards_js(self, environ, start_response, cache_key: str):
            with _DASHBOARDS_CACHE_LOCK:
                cached = _DASHBOARDS_CACHE.get(cache_key)

            if cached is None:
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
                return [b""]

            start_response(
                "200 OK",
                [
                    ("Content-Type", "application/javascript; charset=utf-8"),
                    ("Content-Length", str(len(body))),
                    *common_headers,
                ],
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


def _emit(prefix: str, payload: dict[str, object]) -> None:
    line = f"{prefix}{json.dumps(payload, ensure_ascii=False)}\n"
    sys.stdout.buffer.write(line.encode("utf-8"))
    sys.stdout.buffer.flush()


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
    parser = argparse.ArgumentParser(description="Beanbook desktop Fava engine launcher")
    parser.add_argument("--ledger", required=True, help="Path to main .bean/.beancount file")
    parser.add_argument("--token", required=True, help="Per-process session token")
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

    _ensure_cheroot_compat()
    port_state = _install_preferred_port_server(args.preferred_port)

    try:
        import engine

        import_ms = int((time.monotonic() - _ENTRY_MONOTONIC) * 1000)

        _install_auth_bootstrap(engine)
        engine.set_source_sink(DesktopWriteSink())

        diag = engine.start(
            ledger_path=str(Path(args.ledger).resolve()),
            token=args.token,
            poll_watcher=not args.no_poll_watcher,
            plugin_dirs=args.plugin_dirs,
        )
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
