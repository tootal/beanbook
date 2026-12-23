"""The ledger Fava has just loaded, so the native snapshot does not parse it again.

Fava and `ledger.inspect` load the same ledger in the same engine process at start-up. Left
alone, both parse 80k entries at once (and race the same Beancount pickle cache), which is
why the first screen used to wait for the slower of two full loads. Fava keeps its loaded
entries in memory; the snapshot only needs to read them, so store them here once Fava's
`create_app` returns and let `ledger._load` reuse them while the files are unchanged.
"""

from __future__ import annotations

import os
import threading
from typing import Any

_lock = threading.Lock()
_loaded: dict[str, Any] | None = None


def _stamp(files) -> tuple:
    out = []
    for raw in sorted(str(item) for item in files):
        try:
            stat = os.stat(raw)
            out.append((raw, stat.st_mtime_ns, stat.st_size))
        except OSError:
            out.append((raw, None, None))
    return tuple(out)


def store(
    ledger_path: str,
    entries: Any,
    errors: Any,
    options_map: Any,
    *,
    plugin_dirs: str,
    allow_bridge: bool,
    load_ms: float,
) -> None:
    """Remember one successfully loaded ledger until its files change."""
    global _loaded
    files = tuple(sorted(str(item) for item in (options_map.get("include") or [ledger_path])))
    record = {
        "path": os.path.realpath(ledger_path),
        "plugin_dirs": plugin_dirs or "",
        "allow_bridge": bool(allow_bridge),
        "files": files,
        "stamp": _stamp(files),
        "entries": entries,
        "errors": errors,
        "options_map": options_map,
        "load_ms": float(load_ms),
    }
    with _lock:
        _loaded = record


def take(
    ledger_path: str,
    plugin_dirs: str,
    allow_bridge: bool,
) -> dict[str, Any] | None:
    """The stored load for this exact request, or None if it is missing or stale."""
    with _lock:
        record = _loaded
    if record is None:
        return None
    if record["path"] != os.path.realpath(ledger_path):
        return None
    if record["plugin_dirs"] != (plugin_dirs or ""):
        return None
    if record["allow_bridge"] != bool(allow_bridge):
        return None
    if record["stamp"] != _stamp(record["files"]):
        return None
    return record


def clear() -> None:
    global _loaded
    with _lock:
        _loaded = None