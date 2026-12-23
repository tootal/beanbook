"""Windows desktop launcher wrapping Beanbook's embedded Fava engine.

Reuses ``engine-local/src/main/python/*.py`` directly (TokenGate, content-hash
Beancount cache, dashboard BQL query cache, source_saves routing) without
requiring Chaquopy or Android APIs.

Protocol:
  * Starts Fava on 127.0.0.1:<ephemeral port> behind TokenGate.
  * Exposes a one-time ``/__beanbook_auth?token=<t>&next=/<slug>/`` endpoint
    that sets the HttpOnly SameSite=Strict cookie and redirects into Fava.
  * Writes a single flushed line ``BEANBOOK_READY:{...}`` to stdout.
  * Monitors stdin; when the parent process closes stdin (or exits), stops
    Fava cleanly and exits so no orphan process remains.
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import sys
import tempfile
import threading
import types
from pathlib import Path
from urllib.parse import parse_qs, quote

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))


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
    """Wrap engine.TokenGate so /__beanbook_auth exchanges query token for cookie."""
    base_gate = engine_mod.TokenGate
    token_cookie = engine_mod.TOKEN_COOKIE

    class BootstrapTokenGate(base_gate):  # type: ignore[misc,valid-type]
        def __call__(self, environ, start_response):
            if (
                environ.get("PATH_INFO") == "/__beanbook_auth"
                and environ.get("REQUEST_METHOD", "GET") == "GET"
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
            return super().__call__(environ, start_response)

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
        "--no-poll-watcher",
        action="store_true",
        help="Use watchfiles/OS watcher instead of polling",
    )
    args = parser.parse_args()

    _ensure_cheroot_compat()

    try:
        import engine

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

        _emit(
            "BEANBOOK_READY:",
            {
                "port": port,
                "slug": slug,
                "auth_url": auth_url,
                "base_url": f"http://127.0.0.1:{port}{next_path}",
                "fava_app_ms": int(info.get("fava_app_ms", "0")),
                "total_ms": int(info.get("total_ms", "0")),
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
