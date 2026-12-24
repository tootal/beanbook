"""Runs the real engine with the slim APK's pruned stdlib hidden.

Invoked in a fresh subprocess by test_slim_runtime.py so none of the modules under test
can already be cached in sys.modules. The JSON config is produced from
app/build.gradle.kts by the test, so a new prune entry is exercised automatically.
"""

import http.client
import json
import sys
import traceback
from pathlib import Path
from urllib.parse import quote


class PrunedStdlibBlocker:
    def __init__(self, config):
        self.keep_exact = set(config["keep_exact"])
        self.blocked_exact = set(config["blocked_exact"])
        self.blocked_prefixes = tuple(config["blocked_prefixes"])
        self.kept_encodings = set(config["kept_encodings"])
        self.blocked_arm64 = tuple(config["blocked_arm64"])

    def _blocked(self, fullname):
        # Mirrors shouldKeepImyEntry(): an explicit keep wins over a directory prefix,
        # which is how dis.pyc and the small xml.parsers.expat chain survive.
        if fullname in self.keep_exact:
            return False
        if fullname in self.blocked_exact:
            return True
        if any(fullname == root or fullname.startswith(root + ".") for root in self.blocked_prefixes):
            return True
        if fullname.startswith("encodings."):
            leaf = fullname.split(".", 1)[1]
            return leaf not in self.kept_encodings
        return any(
            fullname == root or fullname.startswith(root + ".")
            for root in self.blocked_arm64
        )

    def find_spec(self, fullname, path=None, target=None):
        if self._blocked(fullname):
            print(f"BLOCKED IMPORT: {fullname}", file=sys.stderr, flush=True)
            raise ModuleNotFoundError(
                f"No module named {fullname!r} (pruned from the slim APK stdlib)",
                name=fullname,
            )
        return None


def _get(port, path, token):
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=120)
    try:
        conn.request(
            "GET",
            path,
            headers={"Host": f"127.0.0.1:{port}", "Cookie": f"bca_token={token}"},
        )
        response = conn.getresponse()
        body = response.read()
        return response.status, body
    finally:
        conn.close()


def main():
    config_path = Path(sys.argv[1])
    ledger_path = Path(sys.argv[2])
    config = json.loads(config_path.read_text(encoding="utf-8"))
    sys.meta_path.insert(0, PrunedStdlibBlocker(config))

    # Chaquopy's Java bridge imports inspect (which imports dis at module level) and
    # pkg_resources/plistlib (which needs xml.parsers.expat). Any of these missing is
    # reported by Chaquopy only as "Python startup previously failed".
    import dis  # noqa: F401
    import inspect
    import plistlib

    assert inspect.getmodulename("ledger.py") == "ledger"
    assert plistlib.loads(plistlib.dumps({"ok": True})) == {"ok": True}

    sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "main" / "python"))
    import engine  # noqa: E402

    token = "slim-runtime-audit"
    try:
        info = engine.start(str(ledger_path), token, poll_watcher=True, plugin_dirs="")
        port = int(info.split("port=", 1)[1].split()[0])
        slug = engine._state.get("slug") or ""
        prefix = "/" + quote(slug, safe="") if slug else ""

        for path in (f"{prefix}/income_statement/", f"{prefix}/api/income_statement"):
            status, body = _get(port, path, token)
            if status != 200 or not body:
                raise AssertionError(f"GET {path} returned {status} with {len(body)} bytes")

        print(f"SLIM_RUNTIME_OK port={port} slug={slug}", flush=True)
    except Exception:
        traceback.print_exc()
        return 1
    finally:
        try:
            engine.stop()
        except Exception:
            traceback.print_exc()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())