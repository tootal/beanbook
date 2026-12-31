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
import json
import sys
import threading
import time
from http.cookies import SimpleCookie
from pathlib import Path
from urllib.parse import quote

import plugins

# Fava imports Beancount when this module starts serving. Preload it through the shared lock
# so a simultaneous ledger read cannot race the same first import in its own thread.
plugins.preload_beancount()

TOKEN_COOKIE = "bca_token"

_server = None
_thread = None
_state: dict[str, object] = {}

# What the last Fava ledger load actually did, for the startup diagnostic line. Fava's
# `create_app` is a black box in the timing report (several seconds on the phone): a cache hit
# and a full re-parse look identical unless the loader's own decisions are recorded here.
_loader_metrics_lock = threading.Lock()
_loader_metrics: dict[str, object] = {
    "refresh_calls": 0,
    "last_refresh": "",
    "last_refresh_changed": False,
    "last_miss": "",
    "parse_calls": 0,
    "parse_ms": 0.0,
    "entries": 0,
    "errors": 0,
}


def _reset_loader_metrics() -> None:
    with _loader_metrics_lock:
        _loader_metrics.update(
            {
                "refresh_calls": 0,
                "last_refresh": "",
                "last_refresh_changed": False,
                "last_miss": "",
                "parse_calls": 0,
                "parse_ms": 0.0,
                "entries": 0,
                "errors": 0,
            }
        )


def _note_refresh_decision(refresh: bool, reason: str) -> None:
    with _loader_metrics_lock:
        _loader_metrics["refresh_calls"] = int(_loader_metrics["refresh_calls"]) + 1
        _loader_metrics["last_refresh"] = reason
        _loader_metrics["last_refresh_changed"] = bool(refresh)
        if refresh:
            _loader_metrics["last_miss"] = reason


def _loader_metrics_summary() -> dict[str, object]:
    with _loader_metrics_lock:
        metrics = dict(_loader_metrics)
    if int(metrics["parse_calls"]) > 0:
        state = "parse"
        reason = str(metrics["last_miss"] or metrics["last_refresh"] or "miss")
    elif int(metrics["refresh_calls"]) > 0:
        state = "miss" if metrics["last_refresh_changed"] else "hit"
        reason = str(metrics["last_refresh"] or state)
    else:
        state = "unknown"
        reason = "unknown"
    return {
        "state": state,
        "reason": reason,
        "parse_ms": float(metrics["parse_ms"]),
        "entries": int(metrics["entries"]),
        "errors": int(metrics["errors"]),
    }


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

    _reset_loader_metrics()
    prep_done = time.monotonic()
    flask_app = create_app([path], load=True, poll_watcher=poll_watcher)
    app_ready = time.monotonic()
    fava_app_ms = (app_ready - started) * 1000
    # Hand Fava's loaded entries to the native snapshot before declaring extensions ready:
    # `ledger.inspect` has been waiting for exactly this and would otherwise load them again.
    _share_loaded_ledger(flask_app, path, plugin_dirs, fava_app_ms)
    share_done = time.monotonic()
    _record_extension_errors(flask_app)
    _install_dashboard_query_cache(flask_app)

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
    loader = _loader_metrics_summary()

    import extension_state

    extension_errors = extension_state.errors
    extension_detail = (
        " extension_errors=" + quote(json.dumps(extension_errors, ensure_ascii=False), safe="")
        if extension_errors
        else ""
    )

    return (
        f"port={port} slug={slug} "
        f"fava_app_ms={fava_app_ms:.0f} "
        f"prep_ms={(prep_done - started) * 1000:.0f} "
        f"create_app_ms={(app_ready - prep_done) * 1000:.0f} "
        f"share_ms={(share_done - app_ready) * 1000:.0f} "
        f"server_ms={(serving - share_done) * 1000:.0f} "
        f"total_ms={(serving - started) * 1000:.0f} "
        f"loader={loader['state']} loader_reason={loader['reason']} "
        f"loader_parse_ms={loader['parse_ms']:.0f} "
        f"entries={loader['entries']} errors={loader['errors']} "
        f"plugin_dirs_n={len([d for d in plugin_dirs.split(',') if d])} "
        f"extension_failures={len(extension_errors)}{extension_detail}"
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
    unstable = "unstable"
    # Bump when the cache-integrity rules change so caches written by an older build are
    # parsed again once instead of surviving with a snapshot that overlapped a sync.
    hash_prefix = "v2:"

    def source_snapshot(sources) -> dict:
        """Metadata for every ledger file under the top-level sources' folders.

        A sync rewrites files over seconds; a load that overlaps it can see a mix of old
        and new contents. Comparing this cheap snapshot before and after the parse catches
        that, including newly added include files (which an old include list would miss).
        """
        snapshot = {}
        roots = []
        for item in sources or []:
            name = item[0] if isinstance(item, (tuple, list)) else item
            try:
                roots.append(Path(name).resolve().parent)
            except (OSError, TypeError):
                continue
        for root in roots:
            for dirpath, dirnames, filenames in os.walk(root):
                dirnames[:] = [
                    d for d in dirnames
                    if not d.startswith(".")
                    and d not in ("worktrees", "node_modules", "__pycache__", "cache")
                ]
                for filename in filenames:
                    if not filename.endswith((".bean", ".beancount")):
                        continue
                    path = os.path.abspath(os.path.join(dirpath, filename))
                    try:
                        stat = os.stat(path)
                    except OSError:
                        continue
                    snapshot[path] = (
                        stat.st_size,
                        stat.st_mtime_ns,
                        getattr(stat, "st_ino", 0),
                    )
        return snapshot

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
        return hash_prefix + digest.hexdigest()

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
        refresh = False
        reason = "hit"
        if options_map is None:
            refresh, reason = True, "no-cache"
        else:
            files = options_map.get("include") or []
            stored = options_map.get("_beanbook_content_hash") or read_sidecar(files)
            # A load that overlapped a file rewrite must never be served from disk again, even
            # if its mtime/input hash happens to match the files as they ended up.
            if stored == unstable:
                refresh, reason = True, "unstable"
            # Caches written before the integrity guard carry an unversioned hash. They may
            # contain a half-synced snapshot that happened to match the final files, so give
            # them one fresh parse rather than trusting them forever.
            elif stored is not None and not stored.startswith(hash_prefix):
                refresh, reason = True, "legacy-cache"
            else:
                stale = original_needs_refresh(options_map)
                if not stale:
                    if stored is None:
                        # Legacy cache whose mtime hash still matches; record its content hash
                        # so a later touch that leaves bytes alone does not force a full parse.
                        write_sidecar(files, content_hash(files))
                    reason = "hit"
                elif stored is None:
                    refresh, reason = True, "mtime"
                elif content_hash(files) != stored:
                    refresh, reason = True, "content"
                else:
                    options_map["_beanbook_content_hash"] = stored
                    write_sidecar(files, stored)
                    reason = "content-match"
        _note_refresh_decision(refresh, reason)
        return refresh

    def load_with_content_hash(sources, *args, **kwargs):
        before = source_snapshot(sources)
        parse_started = time.monotonic()
        entries, errors, options_map = original_load(sources, *args, **kwargs)
        parse_ms = (time.monotonic() - parse_started) * 1000
        with _loader_metrics_lock:
            _loader_metrics["parse_calls"] = int(_loader_metrics["parse_calls"]) + 1
            _loader_metrics["parse_ms"] = float(_loader_metrics["parse_ms"]) + parse_ms
            _loader_metrics["entries"] = len(entries)
            _loader_metrics["errors"] = len(errors)
        try:
            files = options_map.get("include") or []
            if source_snapshot(sources) == before:
                value = content_hash(files)
                options_map["_beanbook_content_hash"] = value
                write_sidecar(files, value)
            else:
                options_map["_beanbook_content_hash"] = unstable
                write_sidecar(files, unstable)
        except Exception:  # noqa: BLE001 - bookkeeping must never fail a load
            pass
        return entries, errors, options_map

    loader.needs_refresh = needs_refresh
    loader._load = load_with_content_hash
    loader._beanbook_content_cache_installed = True  # type: ignore[attr-defined]


def discard_loader_caches(ledger_path: str = "") -> str:
    """Drops persisted loader caches before a fresh start; called after the engine stops."""
    removed = plugins.clear_loader_caches(ledger_path or None)
    return f"cleared={removed}"


def _parse_expense_bql(query):
    """Recognise the expense dashboard's BQL shapes so their shared aggregation can run.

    Returns a small descriptor for the query kinds that only inspect postings of the
    expense accounts (total, monthly/category rollups, structure, diagnostics), otherwise
    None so the caller falls back to beanquery unchanged. Fast paths are restricted to
    CNY because the shared snapshot converts once and reuses the result.
    """
    import re

    text = query.strip()
    m = re.match(r"(?is)^SELECT\s+(.*?)\s+WHERE\s+(.*)$", text)
    if m is None:
        return None
    select = re.sub(r"\s+", " ", m.group(1).strip())
    tail = m.group(2)
    group_match = re.search(r"(?is)\bGROUP\s+BY\b(.*?)(?:\bORDER\s+BY\b(.*))?$", tail)
    if group_match is not None:
        where_part = tail[: group_match.start()]
        group = re.sub(r"\s+", " ", group_match.group(1).strip()).lower()
        order = (
            re.sub(r"\s+", " ", group_match.group(2).strip()).lower()
            if group_match.group(2)
            else None
        )
    else:
        order_match = re.search(r"(?is)\bORDER\s+BY\b(.*)$", tail)
        if order_match is not None:
            where_part = tail[: order_match.start()]
            order = re.sub(r"\s+", " ", order_match.group(1).strip()).lower()
        else:
            where_part = tail
            order = None
        group = None
    where = re.sub(r"\s+", " ", where_part.strip())
    filter_match = re.fullmatch(
        r"account ~ '([^']+)'(?:\s+AND\s+NOT\s+account ~ '([^']+)')?", where
    )
    if filter_match is None:
        return None
    base = {"include": filter_match.group(1), "exclude": filter_match.group(2)}

    def kind(name, extra=None):
        result = dict(base)
        result["kind"] = name
        if extra:
            result.update(extra)
        return result

    if re.fullmatch(r"CONVERT\(SUM\(position\), 'CNY'\) AS value", select):
        return kind("total") if group is None and order is None else None
    if re.fullmatch(
        r"root\(account, 2\) AS account, CONVERT\(SUM\(position\), 'CNY'\) AS value",
        select,
    ):
        return kind("categoryL1") if group == "account" and order is None else None
    if re.fullmatch(
        r"year, month, root\(account, 2\) AS category, "
        r"CONVERT\(SUM\(position\), 'CNY', LAST\(date\)\) AS value",
        select,
    ):
        return (
            kind("categoryMonth")
            if group == "year, month, category" and order is None
            else None
        )
    if re.fullmatch(
        r"year, month, CONVERT\(SUM\(position\), 'CNY', LAST\(date\)\) AS value",
        select,
    ):
        return (
            kind("monthlyTotal")
            if group == "year, month" and order is None
            else None
        )
    if re.fullmatch(
        r"year, root\(account, 2\) AS account, "
        r"CONVERT\(SUM\(position\), 'CNY', LAST\(date\)\) AS value",
        select,
    ):
        return (
            kind("annual")
            if group in ("account, year", "year, account") and order is None
            else None
        )
    if re.fullmatch(
        r"year, month, NUMBER\(COST\(position\)\) >= 0 AS is_pos, "
        r"CONVERT\(SUM\(position\), 'CNY', LAST\(date\)\) AS amount",
        select,
    ):
        return (
            kind("monthlyPos")
            if group == "year, month, is_pos" and order in (None, "year, month")
            else None
        )
    if re.fullmatch(
        r"year, month, root\(account, 2\) AS category, "
        r"NUMBER\(COST\(position\)\) >= 0 AS is_pos, "
        r"CONVERT\(SUM\(position\), 'CNY', LAST\(date\)\) AS amount",
        select,
    ):
        return (
            kind("structure")
            if group == "year, month, category, is_pos"
            and order in (None, "year, month")
            else None
        )
    if re.fullmatch(
        r"account ~ '([^']+)' AS is_unknown, NUMBER\(COST\(position\)\) < 0 AS is_neg, "
        r"CURRENCY\(CONVERT\(position, 'CNY', date\)\) = 'CNY' AND "
        r"NUMBER\(CONVERT\(position, 'CNY', date\)\) >= (\d+) AS is_major, "
        r"CURRENCY\(CONVERT\(position, 'CNY', date\)\) = 'CNY' AS is_convertible, "
        r"COUNT\(position\) AS count, SUM\(CONVERT\(position, 'CNY', date\)\) AS amount",
        select,
    ):
        if group != "is_unknown, is_neg, is_major, is_convertible" or order is not None:
            return None
        diag = re.fullmatch(
            r"account ~ '([^']+)' AS is_unknown, NUMBER\(COST\(position\)\) < 0 AS is_neg, "
            r"CURRENCY\(CONVERT\(position, 'CNY', date\)\) = 'CNY' AND "
            r"NUMBER\(CONVERT\(position, 'CNY', date\)\) >= (\d+) AS is_major, "
            r"CURRENCY\(CONVERT\(position, 'CNY', date\)\) = 'CNY' AS is_convertible, "
            r"COUNT\(position\) AS count, SUM\(CONVERT\(position, 'CNY', date\)\) AS amount",
            select,
        )
        return kind("diagnostic", {"unknown": diag.group(1), "threshold": int(diag.group(2))})
    return None


def _build_expense_snapshot(entries, price_map, include_pattern, exclude_pattern):
    """Aggregate expense postings once for all of the expense dashboard's rollups."""
    import re

    from beancount.core import convert, data, inventory, position

    include = re.compile(include_pattern)
    exclude = re.compile(exclude_pattern) if exclude_pattern else None
    total = inventory.Inventory()
    monthly = {}
    cat_month = {}
    cat_l1 = {}
    annual = {}
    monthly_pos = {}
    structure = {}
    diag_facts = []
    posting_count = 0

    def add(directory, key, pos, date):
        record = directory.get(key)
        if record is None:
            record = [inventory.Inventory(), date]
            directory[key] = record
        record[0].add_position(pos)
        if date > record[1]:
            record[1] = date

    for entry in entries:
        if not isinstance(entry, data.Transaction):
            continue
        date = entry.date
        year = date.year
        month = date.month
        for post in entry.postings:
            account = post.account
            if not include.match(account):
                continue
            if exclude is not None and exclude.match(account):
                continue
            posting_count += 1
            pos = position.Position(post.units, post.cost)
            total.add_position(pos)
            cat_parts = account.split(":", 2)
            category = cat_parts[0] + ":" + cat_parts[1]
            add(monthly, (year, month), pos, date)
            add(cat_month, (year, month, category), pos, date)
            add(annual, (year, category), pos, date)
            l1 = cat_l1.get(category)
            if l1 is None:
                l1 = inventory.Inventory()
                cat_l1[category] = l1
            l1.add_position(pos)
            cost_number = convert.get_cost(pos).number
            is_neg = cost_number < 0
            is_pos = cost_number >= 0
            add(monthly_pos, (year, month, is_pos), pos, date)
            add(structure, (year, month, category, is_pos), pos, date)
            converted = convert.convert_position(pos, "CNY", price_map, date)
            diag_facts.append((account, is_neg, converted.currency, converted.number))
    if posting_count == 0:
        return None
    return {
        "price_map": price_map,
        "total": total,
        "monthly": monthly,
        "cat_month": cat_month,
        "cat_l1": cat_l1,
        "annual": annual,
        "monthly_pos": monthly_pos,
        "structure": structure,
        "diag_facts": diag_facts,
    }


def _expense_snapshot_result(snapshot, parsed, legacy):
    """Turn the shared expense snapshot into the exact contract legacy.exec_query returns."""
    import re

    from beancount.core import amount, convert, inventory

    price_map = snapshot["price_map"]

    def converted(inv, date):
        return inv.reduce(convert.convert_position, "CNY", price_map, date)

    kind = parsed["kind"]
    if kind == "total":
        columns = [("value", inventory.Inventory)]
        rows = [(converted(snapshot["total"], None),)]
    elif kind == "categoryL1":
        columns = [("account", str), ("value", inventory.Inventory)]
        rows = [
            (account, converted(inv, None))
            for account, inv in snapshot["cat_l1"].items()
        ]
    elif kind == "categoryMonth":
        columns = [
            ("year", int),
            ("month", int),
            ("category", str),
            ("value", inventory.Inventory),
        ]
        rows = [
            (key[0], key[1], key[2], converted(record[0], record[1]))
            for key, record in snapshot["cat_month"].items()
        ]
    elif kind == "monthlyTotal":
        columns = [("year", int), ("month", int), ("value", inventory.Inventory)]
        rows = [
            (key[0], key[1], converted(record[0], record[1]))
            for key, record in snapshot["monthly"].items()
        ]
    elif kind == "annual":
        columns = [("year", int), ("account", str), ("value", inventory.Inventory)]
        rows = [
            (key[0], key[1], converted(record[0], record[1]))
            for key, record in snapshot["annual"].items()
        ]
    elif kind in ("monthlyPos", "structure"):
        if kind == "monthlyPos":
            columns = [
                ("year", int),
                ("month", int),
                ("is_pos", bool),
                ("amount", inventory.Inventory),
            ]
            items = [
                (key[0], key[1], key[2], converted(record[0], record[1]))
                for key, record in snapshot["monthly_pos"].items()
            ]
        else:
            columns = [
                ("year", int),
                ("month", int),
                ("category", str),
                ("is_pos", bool),
                ("amount", inventory.Inventory),
            ]
            items = [
                (key[0], key[1], key[2], key[3], converted(record[0], record[1]))
                for key, record in snapshot["structure"].items()
            ]
        rows = sorted(items, key=lambda row: (row[0], row[1]))
    elif kind == "diagnostic":
        columns = [
            ("is_unknown", bool),
            ("is_neg", bool),
            ("is_major", bool),
            ("is_convertible", bool),
            ("count", int),
            ("amount", inventory.Inventory),
        ]
        unknown = re.compile(parsed["unknown"])
        threshold = parsed["threshold"]
        groups = {}
        for account, is_neg, currency, number in snapshot["diag_facts"]:
            is_unknown = bool(unknown.match(account))
            is_convertible = currency == "CNY"
            is_major = is_convertible and number >= threshold
            key = (is_unknown, is_neg, is_major, is_convertible)
            record = groups.get(key)
            if record is None:
                record = [0, {}]
                groups[key] = record
            record[0] += 1
            amounts = record[1]
            amounts[currency] = amounts.get(currency, 0) + number
        rows = []
        for key, record in groups.items():
            inv = inventory.Inventory()
            for currency, number in record[1].items():
                inv.add_amount(amount.Amount(number, currency))
            rows.append((key[0], key[1], key[2], key[3], record[0], inv))
    else:
        return None

    return _wrap_legacy_result(legacy, columns, rows)


def _wrap_legacy_result(legacy, columns, rows):
    """Build the exact (rtypes, ResultRows, QueryResultTable) contract of exec_query."""
    from collections import namedtuple
    from types import SimpleNamespace

    columns = [SimpleNamespace(name=name, datatype=dtype) for name, dtype in columns]
    querytable = legacy._serialise(columns, rows)
    ResultRow = namedtuple("ResultRow", [col.name for col in columns])
    return (
        [(col.name, col.datatype) for col in columns],
        [ResultRow(*row) for row in rows],
        querytable,
    )


_PAYROLL_BQL = " ".join((
    "SELECT date, payee, narration, account, position, id AS entry_id, "
    "ENTRY_META('payroll_period') AS payroll_period, ENTRY_META('employer') AS employer "
    "WHERE account ~ '^Income:01-劳务报酬:01-实习工资' "
    "OR account ~ '^Income:02-工资薪金:' "
    "OR ((narration ~ '工资' OR narration ~ '奖' OR narration ~ '社保养老保险费用' OR narration ~ '华南理工大学') AND ( "
    "account ~ '^Assets:02-受限资产:01-公积金:02-个人缴纳部分' "
    "OR account ~ '^Assets:02-受限资产:02-医疗保险' "
    "OR account ~ '^Assets:02-受限资产:03-养老保险' "
    "OR account ~ '^Expenses:09-保险:01-社保失业险' "
    "OR account ~ '^Expenses:12-其他:04-税费:01-预扣预缴' "
    "OR account ~ '^Assets:01-流动资产:' "
    "OR account ~ '^Assets:03-投资资产:05-字节跳动期权' "
    "OR account ~ '^Income:04-红包' "
    "OR account ~ '^Expenses:08-人情:03-捐款' "
    ")) ORDER BY date ASC"
).split())


def _normalised_query(query):
    return " ".join(query.split())


def _parse_income_bql(query):
    """Recognise the income overview's payroll and monthly investment queries.

    Returns ("payroll", None) for the exact payroll facts query, ("monthly_weight",
    account_pattern) for the two investment income/expense monthly rollups, or None
    to leave the query to beanquery.
    """
    import re

    if "".join(query.split()) == "".join(_PAYROLL_BQL.split()):
        return ("payroll", None)
    text = _normalised_query(query)
    m = re.fullmatch(
        r"SELECT year, month, CONVERT\(SUM\(weight\), 'CNY', LAST\(date\)\) AS value "
        r"WHERE account ~ '([^']+)' GROUP BY year, month",
        text,
    )
    if m is not None and m.group(1):
        return ("monthly_weight", m.group(1))
    return None


def _build_payroll_rows(entries):
    """Filter payroll postings directly instead of letting beanquery scan the whole ledger."""
    import re

    from beancount.core import compare, data, position

    labor = re.compile(r"^Income:01-劳务报酬:01-实习工资")
    salary = re.compile(r"^Income:02-工资薪金:")
    narration_match = re.compile(r"工资|奖|社保养老保险费用|华南理工大学")
    accounts = tuple(re.compile(pattern) for pattern in (
        r"^Assets:02-受限资产:01-公积金:02-个人缴纳部分",
        r"^Assets:02-受限资产:02-医疗保险",
        r"^Assets:02-受限资产:03-养老保险",
        r"^Expenses:09-保险:01-社保失业险",
        r"^Expenses:12-其他:04-税费:01-预扣预缴",
        r"^Assets:01-流动资产:",
        r"^Assets:03-投资资产:05-字节跳动期权",
        r"^Income:04-红包",
        r"^Expenses:08-人情:03-捐款",
    ))

    rows = []
    for entry in entries:
        if not isinstance(entry, data.Transaction):
            continue
        narration = entry.narration or ""
        narr_ok = narration_match.search(narration) is not None
        entry_id = None
        payroll_period = entry.meta.get("payroll_period")
        employer = entry.meta.get("employer")
        for post in entry.postings:
            account = post.account
            if not (
                labor.search(account)
                or salary.search(account)
                or (narr_ok and any(p.search(account) for p in accounts))
            ):
                continue
            if entry_id is None:
                entry_id = compare.hash_entry(entry)
            rows.append((
                entry.date,
                entry.payee,
                entry.narration,
                account,
                position.Position(post.units, post.cost),
                entry_id,
                payroll_period,
                employer,
            ))
    return rows


def _payroll_result(legacy, rows):
    from datetime import date

    from beancount.core.position import Position

    columns = [
        ("date", date),
        ("payee", str),
        ("narration", str),
        ("account", str),
        ("position", Position),
        ("entry_id", str),
        ("payroll_period", object),
        ("employer", object),
    ]
    return _wrap_legacy_result(legacy, columns, rows)


def _build_monthly_weight_snapshot(entries, pattern):
    """Aggregate SUM(weight) by year and month for one account regex."""
    import re

    from beancount.core import convert, data, inventory

    rx = re.compile(pattern)
    groups = {}
    for entry in entries:
        if not isinstance(entry, data.Transaction):
            continue
        for post in entry.postings:
            if not rx.search(post.account):
                continue
            key = (entry.date.year, entry.date.month)
            record = groups.get(key)
            if record is None:
                record = [inventory.Inventory(), entry.date]
                groups[key] = record
            record[0].add_amount(convert.get_weight(post))
            if entry.date > record[1]:
                record[1] = entry.date
    return groups


def _monthly_weight_result(snapshot, price_map, legacy):
    from beancount.core import convert, inventory

    rows = []
    for key in sorted(snapshot):
        inv, last_date = snapshot[key]
        value = inv.reduce(convert.convert_position, "CNY", price_map, last_date)
        rows.append((key[0], key[1], value))
    columns = [("year", int), ("month", int), ("value", inventory.Inventory)]
    return _wrap_legacy_result(legacy, columns, rows)


def _install_dashboard_query_cache(flask_app=None) -> None:
    """Keep fava-dashboards BQL answers for the loaded ledger and filter.

    Each dashboard tab runs its panels' BQL again every time it is opened. On the user's
    80k-entry ledger one query takes hundreds of milliseconds to several seconds, and a tab
    with several panels queues them one after another; switching back and forth repeats
    exactly the same work. Fava caches the filtered entries object and clears it on reload,
    so its identity plus the query text is a safe key: a reload or a changed filter starts
    a fresh cache. Bound the cache so a long session does not keep every query result.

    The expense dashboard fires five different beanquery polls against the same ~10k
    expense postings. Every poll parses its BQL and scans all 81k entries again, and when
    they run together they fight over the GIL for several seconds on the phone. Build one
    shared snapshot of those postings per filter instead and answer all of its canonical
    rollups from it; any query outside that exact shape falls back to beanquery untouched.
    """
    try:
        from beancount.core import data as beancount_data
        from beancount.core import prices as beancount_prices
        from fava.context import g
        from fava_dashboards import legacy
    except Exception:  # noqa: BLE001 - optional plugin; caching must never stop Fava starting
        return
    if getattr(legacy, "_beanbook_query_cache_installed", False):
        return

    original = legacy.exec_query
    lock = threading.Lock()
    snapshot_lock = threading.Lock()
    # A fresh dict/list on every ledger reload or filter change. Keeping the Filtered object
    # in state also keeps its id from being reused while the cache is still keyed by it.
    state = {
        "filtered": None,
        "cache": {},
        "order": [],
        "snapshots": {},
        "price_map": None,
        "source_ready": False,
        "payroll": None,
        "weight_monthly": {},
    }
    limit = 64

    def price_map_for(ledger, entries):
        if state["price_map"] is not None:
            return state["price_map"]
        # If fava-invest already prepared this filter's query source (normal when any
        # dashboard query ran), reuse the price map it built instead of rebuilding it.
        if state["source_ready"]:
            try:
                from fava_invest.dashboard_query import dashboard_query_connection

                connection = dashboard_query_connection(ledger)
                existing = connection.tables["prices"].price_map
                if existing is not None:
                    state["price_map"] = existing
                    return existing
            except Exception:  # noqa: BLE001 - optional accelerator; build our own below
                pass
        ledger_entries = getattr(ledger, "all_entries_by_type", None)
        price_entries = None
        if ledger_entries is not None:
            price_entries = getattr(ledger_entries, "Price", None)
        if price_entries is None:
            price_entries = [
                entry for entry in entries if isinstance(entry, beancount_data.Price)
            ]
        price_map = beancount_prices.build_price_map(price_entries)
        state["price_map"] = price_map
        return price_map

    def fast_expense_query(ledger, query, filtered):
        parsed = _parse_expense_bql(query)
        if parsed is None or filtered is None:
            return None
        key = (parsed["include"], parsed["exclude"])
        with snapshot_lock:
            if state["filtered"] is not filtered:
                return None
            snapshot = state["snapshots"].get(key)
            if snapshot is None:
                entries = filtered.entries_with_all_prices
                snapshot = _build_expense_snapshot(
                    entries,
                    price_map_for(ledger, entries),
                    parsed["include"],
                    parsed["exclude"],
                )
                if snapshot is None:
                    return None
                state["snapshots"][key] = snapshot
        return _expense_snapshot_result(snapshot, parsed, legacy)

    def fast_income_query(ledger, query, filtered):
        parsed = _parse_income_bql(query)
        if parsed is None or filtered is None:
            return None
        kind, pattern = parsed
        with snapshot_lock:
            if state["filtered"] is not filtered:
                return None
            if kind == "payroll":
                rows = state["payroll"]
                if rows is None:
                    rows = _build_payroll_rows(filtered.entries_with_all_prices)
                    state["payroll"] = rows
                snapshot = None
            else:
                rows = None
                snapshot = state["weight_monthly"].get(pattern)
                if snapshot is None:
                    entries = filtered.entries_with_all_prices
                    snapshot = _build_monthly_weight_snapshot(entries, pattern)
                    state["weight_monthly"][pattern] = snapshot
                price_map = price_map_for(ledger, filtered.entries_with_all_prices)
        if kind == "payroll":
            return _payroll_result(legacy, rows)
        return _monthly_weight_result(snapshot, price_map, legacy)

    def record_query(source: str, started: float) -> None:
        try:
            g.beanbook_query_cache = source
            g.beanbook_query_ms = int((time.monotonic() - started) * 1000)
        except Exception:  # noqa: BLE001 - outside a Flask request context there is nowhere to put it
            pass

    if flask_app is not None and hasattr(flask_app, "after_request"):

        @flask_app.after_request
        def _beanbook_query_timing(response):
            try:
                source = getattr(g, "beanbook_query_cache", None)
                if source:
                    response.headers["X-Beanbook-Query-Cache"] = str(source)
                    elapsed = getattr(g, "beanbook_query_ms", None)
                    if elapsed is not None:
                        response.headers["X-Beanbook-Query-Ms"] = str(int(elapsed))
            except Exception:  # noqa: BLE001 - telemetry must never break a response
                pass
            return response

    def cached_exec_query(ledger, query):
        query_started = time.monotonic()
        filtered = getattr(g, "filtered", None)
        with lock:
            if filtered is None or state["filtered"] is not filtered:
                state["filtered"] = filtered
                state["cache"] = {}
                state["order"] = []
                state["snapshots"] = {}
                state["price_map"] = None
                state["source_ready"] = False
                state["payroll"] = None
                state["weight_monthly"] = {}
            cache = state["cache"]
            if query in cache:
                try:
                    state["order"].remove(query)
                except ValueError:
                    pass
                state["order"].append(query)
                record_query("hit", query_started)
                return cache[query]
        source = "snapshot"
        try:
            result = fast_expense_query(ledger, query, filtered)
            if result is None:
                result = fast_income_query(ledger, query, filtered)
        except Exception:  # noqa: BLE001 - an accelerator must never break a dashboard query
            result = None
        if result is None:
            source = "miss"
            result = original(ledger, query)
            with lock:
                if state["filtered"] is filtered:
                    state["source_ready"] = True
        with lock:
            if state["filtered"] is filtered:
                cache = state["cache"]
                cache[query] = result
                state["order"].append(query)
                if len(state["order"]) > limit:
                    oldest = state["order"].pop(0)
                    cache.pop(oldest, None)
        record_query(source, query_started)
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
