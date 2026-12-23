"""The embedded Fava engine: in-process, loopback-only, token-gated.

Security properties (docs/architecture.md 4, docs/threat-model.md 3.3):
  * binds 127.0.0.1 on an ephemeral port, never 0.0.0.0 and never a LAN interface. The one
    exception is sharing on Wi-Fi, a separate server in `sharing.py` that exists only
    while the user has turned it on, and answers only a signed-in browser on a private
    network
  * a 256-bit per-process token, supplied by the Kotlin side, is required on every request
  * the Host header must match the address we actually bound
  * requests failing either check get 403, whatever they ask for

Nothing here creates or modifies ledger content: it serves a project that already exists.
"""

from __future__ import annotations

import hmac
import importlib
import inspect
import sys
import threading
import time
from http.cookies import SimpleCookie
from pathlib import Path

import plugins

# Fava imports Beancount when this module starts serving. Preload it through the shared lock
# so a simultaneous ledger read cannot race the same first import in its own thread.
plugins.preload_beancount()

TOKEN_COOKIE = "bca_token"

_server = None
_thread = None
_state: dict[str, object] = {}


class TokenGate:
    """WSGI middleware. No valid token, no access."""

    def __init__(self, app, token: str) -> None:
        self._app = app
        self._token = token
        self.expected_hosts: set[str] = set()
        self.allowed = 0
        self.rejected = 0

    def __call__(self, environ, start_response):
        if not self._authorised(environ):
            self.rejected += 1
            body = b"403 forbidden"
            start_response(
                "403 Forbidden",
                [
                    ("Content-Type", "text/plain; charset=utf-8"),
                    ("Content-Length", str(len(body))),
                ],
            )
            return [body]
        self.allowed += 1
        return self._app(environ, start_response)

    def _authorised(self, environ) -> bool:
        if environ.get("HTTP_HOST", "") not in self.expected_hosts:
            return False
        raw = environ.get("HTTP_COOKIE", "")
        if not raw:
            return False
        try:
            cookie = SimpleCookie()
            cookie.load(raw)
        except Exception:  # noqa: BLE001 - malformed cookie is simply unauthorised
            return False
        morsel = cookie.get(TOKEN_COOKIE)
        if morsel is None:
            return False
        # Bytes, not str: `compare_digest` raises for a str with a character outside ASCII, which a
        # cookie from anywhere can have, and that was a server error where a refusal belongs.
        return hmac.compare_digest(morsel.value.encode("utf-8"), self._token.encode("utf-8"))


def start(
    ledger_path: str,
    token: str,
    poll_watcher: bool = True,
    plugin_dirs: str = "",
) -> str:
    """Serve ``ledger_path`` on loopback.

    Returns a space-separated diagnostic string (``port=… slug=… total_ms=…``) rather
    than a structure, because it crosses the Chaquopy boundary and is also logged.

    ``poll_watcher`` defaults to True: both watchers work on Android, and polling avoids
    inotify's battery cost and per-app watch limits.
    """
    # A server already running belongs to a caller that has gone: the app's own process can be
    # ended by Android while this one lives on, and the app that comes back has a new token
    # and no way to reach the old server. Refusing ("already started") left the app unable to
    # show anything until it was restarted, so the old server is stopped and this one takes
    # its place.
    if _server is not None:
        stop()

    import extension_state

    extension_state.starting = True
    try:
        return _start(ledger_path, token, poll_watcher, plugin_dirs)
    except BaseException:
        # `starting` is what makes `ledger.inspect` wait for Fava to finish loading. Left set
        # by a start that failed, every later inspect waited out its full timeout for a load
        # that was never going to happen.
        extension_state.starting = False
        raise


def _start(ledger_path: str, token: str, poll_watcher: bool, plugin_dirs: str) -> str:
    global _server, _thread

    path = Path(ledger_path)
    if not path.is_file():
        raise FileNotFoundError(f"no such ledger file: {ledger_path}")

    started = time.monotonic()

    # Fava imports an extension by module name when it loads the ledger, so anything the user
    # installed has to be importable *before* create_app. The parse path has always done this
    # (see plugins.activated); the serving path never did, so every Fava extension installed
    # through the app failed with "No module named …" and its route 404ed
    # (a Fava extension installed through the app 404ed on every route).
    for directory in filter(None, plugin_dirs.split(",")):
        if directory not in sys.path:
            sys.path.insert(0, directory)
    # Required, not defensive: a plugin directory is created while this process is already
    # running, and Python caches each path entry's directory listing. Without invalidating
    # that cache the import fails with "No module named …" even though the directory is on
    # `sys.path` and the package is plainly in it — which is exactly what it did, and what
    # sent this looking at the path for an hour. `plugins.activated` has always done this;
    # the serving path had no reason to until now.
    importlib.invalidate_caches()

    # Fava's loads read Beancount's pickle cache too; name it for these plugins.
    import plugins

    plugins.use_loader_cache(list(filter(None, plugin_dirs.split(","))))
    # numpy and friends link against libraries fetched beside them; this process has to load
    # those itself before Fava imports an extension that needs them.
    plugins.preload_companion_libraries(plugin_dirs)

    import source_saves

    source_saves.install()

    _install_extension_dir_fix()
    _use_cached_fava_loads()

    import fava.application as fava_application
    from fava.application import create_app

    # The APK keeps Babel locale data and Fava translations for English and Chinese only
    # (engine-local/build.gradle.kts). Fava otherwise matches Accept-Language against its
    # full LOCALES list and would ask Babel for a locale whose .dat file is no longer
    # bundled; offer only Chinese, with English as the fallback.
    fava_application.LOCALES = ["zh", "zh_Hant_TW"]

    flask_app = create_app([path], load=True, poll_watcher=poll_watcher)
    app_ready = time.monotonic()
    fava_app_ms = (app_ready - started) * 1000
    # Hand Fava's loaded entries to the native snapshot before declaring extensions ready:
    # `ledger.inspect` has been waiting for exactly this and would otherwise load them again.
    _share_loaded_ledger(flask_app, path, plugin_dirs, fava_app_ms)
    _record_extension_errors(flask_app)
    _install_dashboard_query_cache()

    gate = TokenGate(flask_app, token)

    from cheroot.wsgi import Server

    server = Server(("127.0.0.1", 0), gate, numthreads=4)
    server.prepare()
    port = server.bind_addr[1]
    gate.expected_hosts = {f"127.0.0.1:{port}"}

    thread = threading.Thread(target=server.serve, name="fava-loopback", daemon=True)
    thread.start()

    _server, _thread = server, thread
    _state.update({"gate": gate, "port": port, "ledger": str(path)})

    slug = _discover_slug(flask_app, path)
    _state["slug"] = slug
    serving = time.monotonic()

    return (
        f"port={port} slug={slug} "
        f"fava_app_ms={fava_app_ms:.0f} "
        f"total_ms={(serving - started) * 1000:.0f}"
    )


def _use_content_hashed_load_cache(loader) -> None:
    """Validate Beancount's pickle cache by file content, not only mtimes.

    Beancount's `compute_input_hash` folds in each include's mtime and size. A sync or a
    checkout that rewrites the same text changes the mtime, so every launch after it parses
    all 80k entries again (6 s on the phone) even though the native snapshot's content hash
    says nothing changed. Keep Beancount's original mtime hash for compatibility with caches
    written before this patch, and also remember a SHA-256 of the content: when mtimes move
    but the bytes are identical the cache still hits; when bytes change the hash differs and
    the ledger is reloaded. The small sidecar lets an older cache adopt the content hash
    without rewriting the large pickle on its first hit.
    """
    if getattr(loader, "_beanbook_content_cache_installed", False):
        return
    import hashlib
    import os
    import tempfile

    original_needs_refresh = loader.needs_refresh
    original_load = loader._load

    def content_hash(files) -> str:
        digest = hashlib.sha256()
        for name in sorted(str(item) for item in files):
            digest.update(name.encode("utf-8") + b"\0")
            try:
                stat = os.stat(name)
                digest.update(str(stat.st_size).encode("ascii") + b"\0")
                with open(name, "rb") as handle:
                    for chunk in iter(lambda: handle.read(1 << 20), b""):
                        digest.update(chunk)
            except OSError:
                digest.update(b"\0missing")
        return digest.hexdigest()

    def sidecar(files):
        directories = []
        configured = os.environ.get("BEANBOOK_LOADER_CACHE_DIR")
        if configured:
            directories.append(configured)
        if hasattr(sys, "getandroidapilevel"):
            directories.append(os.path.join(tempfile.gettempdir(), "loader-cache"))
        directories.append(os.path.join(tempfile.gettempdir(), "beanbook-loader-content"))
        directory = directories[0]
        try:
            os.makedirs(directory, exist_ok=True)
        except OSError:
            return None
        key = hashlib.sha256("\0".join(sorted(str(f) for f in files)).encode("utf-8")).hexdigest()[:24]
        return Path(directory) / f"content-{key}"

    def read_sidecar(files):
        path = sidecar(files)
        if path is None:
            return None
        try:
            value = path.read_text(encoding="ascii").strip()
            return value or None
        except OSError:
            return None

    def write_sidecar(files, value: str) -> None:
        path = sidecar(files)
        if path is None:
            return
        try:
            temporary = path.with_name(path.name + ".part")
            temporary.write_text(value, encoding="ascii")
            temporary.replace(path)
        except OSError:
            pass

    def needs_refresh(options_map) -> bool:
        if options_map is None:
            return True
        files = options_map.get("include") or []
        stored = options_map.get("_beanbook_content_hash") or read_sidecar(files)
        stale = original_needs_refresh(options_map)
        if not stale:
            if stored is None:
                # Legacy cache whose mtime hash still matches; record its content hash so a
                # later touch that leaves bytes alone does not force a full parse.
                write_sidecar(files, content_hash(files))
            return False
        if stored is None:
            return True
        if content_hash(files) != stored:
            return True
        options_map["_beanbook_content_hash"] = stored
        write_sidecar(files, stored)
        return False

    def load_with_content_hash(sources, *args, **kwargs):
        entries, errors, options_map = original_load(sources, *args, **kwargs)
        try:
            files = options_map.get("include") or []
            value = content_hash(files)
            options_map["_beanbook_content_hash"] = value
            write_sidecar(files, value)
        except Exception:  # noqa: BLE001 - bookkeeping must never fail a load
            pass
        return entries, errors, options_map

    loader.needs_refresh = needs_refresh
    loader._load = load_with_content_hash
    loader._beanbook_content_cache_installed = True  # type: ignore[attr-defined]
def _install_dashboard_query_cache() -> None:
    """Keep fava-dashboards BQL answers for the loaded ledger and filter.

    Each dashboard tab runs its panels' BQL again every time it is opened. On the user's
    80k-entry ledger one query takes hundreds of milliseconds to several seconds, and a tab
    with several panels queues them one after another; switching back and forth repeats
    exactly the same work. Fava caches the filtered entries object and clears it on reload,
    so its identity plus the query text is a safe key: a reload or a changed filter starts
    a fresh cache. Bound the cache so a long session does not keep every query result.
    """
    try:
        from fava.context import g
        from fava_dashboards import legacy
    except Exception:  # noqa: BLE001 - optional plugin; caching must never stop Fava starting
        return
    if getattr(legacy, "_beanbook_query_cache_installed", False):
        return

    original = legacy.exec_query
    lock = threading.Lock()
    # A fresh dict/list on every ledger reload or filter change. Keeping the Filtered object
    # in state also keeps its id from being reused while the cache is still keyed by it.
    state = {"filtered": None, "cache": {}, "order": []}
    limit = 64

    def cached_exec_query(ledger, query):
        filtered = getattr(g, "filtered", None)
        with lock:
            if filtered is None or state["filtered"] is not filtered:
                state["filtered"] = filtered
                state["cache"] = {}
                state["order"] = []
            cache = state["cache"]
            if query in cache:
                try:
                    state["order"].remove(query)
                except ValueError:
                    pass
                state["order"].append(query)
                return cache[query]
        result = original(ledger, query)
        with lock:
            if state["filtered"] is filtered:
                cache = state["cache"]
                cache[query] = result
                state["order"].append(query)
                if len(state["order"]) > limit:
                    oldest = state["order"].pop(0)
                    cache.pop(oldest, None)
        return result

    legacy.exec_query = cached_exec_query
    legacy._beanbook_query_cache_installed = True  # type: ignore[attr-defined]
def _use_cached_fava_loads() -> None:
    """Let Fava read Beancount's pickle cache, as `ledger.inspect` already does.

    Fava's `load_uncached` calls `loader._load` directly, skipping the cache named for the
    current plugin set (`plugins.use_loader_cache`). On a large ledger that is a full parse
    on every start. The cached loader validates the same include files' mtimes; edits still
    reload, but an unchanged ledger starts from the pickled entries instead.
    """
    try:
        from beancount import loader
        import fava.beans.load as fava_load

        _use_content_hashed_load_cache(loader)

        def load_file(beancount_file_path: str, *, is_encrypted: bool = False):
            # `loader.load_file` handles encrypted files itself and validates the cache.
            return loader.load_file(beancount_file_path)

        fava_load.load_uncached = load_file  # type: ignore[assignment]
        # `fava.core` imports the function by name; replace it there too if it is already loaded.
        core = sys.modules.get("fava.core")
        if core is not None:
            core.load_uncached = load_file  # type: ignore[attr-defined]
    except Exception:  # noqa: BLE001 - no cache still works, just slower
        pass


def _share_loaded_ledger(flask_app, path: Path, plugin_dirs: str, load_ms: float) -> None:
    try:
        import loaded_ledger

        ledgers = flask_app.config.get("LEDGERS")
        items = ledgers.items() if hasattr(ledgers, "items") else ()
        wanted = path.resolve()
        for _slug, ledger_obj in items:
            if Path(ledger_obj.beancount_file_path).resolve() != wanted:
                continue
            loaded_ledger.store(
                str(path),
                ledger_obj.all_entries,
                ledger_obj.load_errors,
                ledger_obj.options,
                plugin_dirs=plugin_dirs,
                allow_bridge=True,
                load_ms=load_ms,
            )
            return
    except Exception:  # noqa: BLE001 - sharing is an optimisation, never a start-up failure
        pass

def _extension_dir_from_class(cls) -> Path:
    """Directory holding a Fava extension's templates and JS module.

    Fava asks ``inspect.getfile(self.__class__)``. In the app's Chaquopy runtime an extension
    installed from the catalogue can be imported by a loader that leaves the module without
    ``__file__`` (or without a usable ``sys.modules`` entry), and ``inspect`` then raises
    ``TypeError: <class ...> is a built-in class``. Every request for that extension's page
    became HTTP 500, which the WebView retried until the whole engine was restarted. The fall
    back asks the module spec/loader, then the import path, where the package plainly is.
    """
    try:
        return Path(inspect.getfile(cls)).parent
    except (TypeError, OSError):
        pass

    module = sys.modules.get(cls.__module__)
    candidates = [
        getattr(module, "__file__", None),
        getattr(getattr(module, "__spec__", None), "origin", None),
    ]
    loader = getattr(module, "__loader__", None)
    get_filename = getattr(loader, "get_filename", None)
    if callable(get_filename):
        try:
            candidates.append(get_filename(cls.__module__))
        except Exception:  # noqa: BLE001 - a loader may refuse; the sys.path fallback remains
            pass
    for candidate in candidates:
        if not candidate or candidate in ("built-in", "frozen"):
            continue
        path = Path(candidate)
        if path.parent.name == "__pycache__":
            return path.parent.parent
        return path.parent

    parts = cls.__module__.split(".")
    for entry in sys.path:
        root = Path(entry or ".")
        package = root.joinpath(*parts)
        if (package / "__init__.py").is_file() or (package / "__init__.pyc").is_file():
            return package
        module_file = package.with_suffix(".py")
        if module_file.is_file():
            return module_file.parent
        if package.is_dir() and (package / "templates").is_dir():
            return package
    raise TypeError(f"{cls!r} is a built-in class")


def _install_extension_dir_fix() -> None:
    """Give Fava's extension base the fallback above, once per engine process."""
    from fava.ext import FavaExtensionBase

    current = getattr(FavaExtensionBase, "extension_dir", None)
    if getattr(current, "fget", None) is not None and getattr(
        current.fget, "_beanbook_fallback", False
    ):
        return

    def extension_dir(self) -> Path:
        return _extension_dir_from_class(type(self))

    extension_dir._beanbook_fallback = True  # type: ignore[attr-defined]
    FavaExtensionBase.extension_dir = property(extension_dir)  # type: ignore[assignment]


def _record_extension_errors(flask_app) -> None:
    """Remembers which Fava extensions failed to load, from Fava's own error list."""
    import re

    import extension_state

    found: dict = {}
    try:
        ledgers = flask_app.config.get("LEDGERS") or {}
        # Fava wraps this in `_LedgerSlugLoader`, which has `.items()` but no `.values()`.
        # Calling `.values()` raised AttributeError, caught below, leaving every declared
        # extension looking healthy (`None`) even when Fava had recorded its import error.
        entries = ledgers.items() if hasattr(ledgers, "items") else ()
        for _slug, ledger in entries:
            for error in getattr(ledger, "errors", None) or []:
                message = str(getattr(error, "message", error))
                named = re.match(r'Importing module "([^"]+)" failed', message) or re.match(
                    r'Module "([^"]+)" contains no extensions', message
                )
                if named:
                    reason = re.search(r'Error: "(.*?)"\s*$', message, re.S)
                    found[named.group(1)] = (reason.group(1) if reason else message).strip()[:400]
    except Exception:  # noqa: BLE001 - health is information; it must never stop Fava starting
        pass
    extension_state.errors = found
    extension_state.ready = True
    extension_state.starting = False


def _discover_slug(flask_app, path: Path) -> str:
    """Fava namespaces every route by ledger slug. Ask, never guess."""
    ledgers = flask_app.config.get("LEDGERS")
    if ledgers:
        for slug, ledger in ledgers.items():
            if Path(getattr(ledger, "beancount_file_path", "")) == path:
                return slug
        return next(iter(ledgers))
    return path.stem


def set_source_sink(sink) -> None:
    """The app's handler for the editor's save; see ``source_saves``."""
    import source_saves

    source_saves.set_sink(sink)


def stop() -> str:
    """Shut the server down.

    Required, not optional: cheroot's worker threads are not daemon threads, so an engine
    that is never stopped keeps the process alive.
    """
    global _server, _thread

    import extension_state

    extension_state.ready = False
    extension_state.starting = False
    extension_state.errors = {}

    # Sharing serves the same Fava application, so it cannot outlive it.
    import sharing

    sharing.stop()
    if _server is None:
        return "stop=noop"
    started = time.monotonic()
    _server.stop()
    if _thread is not None:
        _thread.join(timeout=10)
    alive = _thread.is_alive() if _thread is not None else False
    _server, _thread = None, None
    _state.clear()
    return f"stop=ok ms={(time.monotonic() - started) * 1000:.0f} thread_alive={alive}"


def share_start(host: str, port: int, username: str, password_hash: str, allow_edits: bool = False) -> str:
    """Serves the running Fava on [host] for other devices, behind a sign-in.

    [allow_edits] lets a signed-in browser save in Fava's editor; read only unless it is set.
    """
    import sharing

    gate = _state.get("gate")
    if gate is None:
        raise RuntimeError("Reports are not running, so there is nothing to share")
    return sharing.start(
        gate._app, host, int(port), username, password_hash,
        allow_edits=bool(allow_edits), slug=str(_state.get("slug", "")),
    )


def share_stop() -> str:
    import sharing

    return sharing.stop()


def versions() -> str:
    """What is actually running, for the backup manifest and diagnostics.

    Read from the installed packages rather than hard-coded, so an archive records the
    engine that wrote it even after an upgrade changes the pins.
    """
    import platform

    parts = [f"python={platform.python_version()}"]
    for name in ("beancount", "fava", "beanquery"):
        try:
            module = __import__(name)
            parts.append(f"{name}={getattr(module, '__version__', 'unknown')}")
        except Exception:  # noqa: BLE001 - a missing package is information, not a failure
            parts.append(f"{name}=absent")
    return " ".join(parts)


def stats() -> str:
    """Gate counters, for diagnostics. Never includes the token itself."""
    gate = _state.get("gate")
    if gate is None:
        return "engine=stopped"
    return f"engine=serving port={_state['port']} allowed={gate.allowed} rejected={gate.rejected}"
