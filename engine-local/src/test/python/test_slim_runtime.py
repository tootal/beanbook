"""Guard against APK size trimming removing modules the embedded engine needs.

The Android package only ships a pruned Python stdlib. Two previous trims shipped a build
that could not start Fava: one removed _pyio (cheroot imports it), and another removed
dis/xml/asyncio startup modules (Chaquopy's Java bootstrap could not start Python at all).
This test reads the same prune lists app/build.gradle.kts uses, hides those modules in a
fresh interpreter, then starts the real engine and requests a ledger page.
"""

import json
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
BUILD_GRADLE = ROOT / "app" / "build.gradle.kts"
PROBE = Path(__file__).with_name("slim_runtime_probe.py")

LEDGER = """\
2024-01-01 open Assets:Cash USD
2024-01-01 open Expenses:Food USD
2024-01-01 open Equity:Opening USD

2024-01-02 * "Opening"
  Assets:Cash      100.00 USD
  Equity:Opening  -100.00 USD

2024-01-03 * "Lunch"
  Expenses:Food      5.00 USD
  Assets:Cash       -5.00 USD
"""


def _kotlin_string_list(source, name):
    """Return the string literals from `val <name> = setOf(...)` / `listOf(...)`."""
    source = re.sub(r"//[^\n]*", "", source)
    match = re.search(
        rf"\bval\s+{re.escape(name)}\s*=\s*(?:setOf|listOf)\s*\(",
        source,
    )
    if not match:
        raise AssertionError(f"could not find val {name} in {BUILD_GRADLE}")
    start = match.end()
    depth = 1
    i = start
    quote_char = None
    while i < len(source):
        ch = source[i]
        if quote_char:
            if ch == "\\":
                i += 2
                continue
            if ch == quote_char:
                quote_char = None
        elif ch in "\"'":
            quote_char = ch
        elif ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                break
        i += 1
    if depth:
        raise AssertionError(f"unterminated val {name} in {BUILD_GRADLE}")
    return re.findall(r'"([^"]*)"', source[start:i])


def _module_name(entry):
    if entry.endswith("/"):
        return entry.rstrip("/").replace("/", ".")
    if entry.endswith(".pyc"):
        entry = entry[:-4]
    elif entry.endswith(".py"):
        entry = entry[:-3]
    parts = entry.split("/")
    if parts[-1] == "__init__":
        parts = parts[:-1]
    return ".".join(parts)


def _pruning_config():
    source = BUILD_GRADLE.read_text(encoding="utf-8")
    common_prefixes = [
        _module_name(entry)
        for entry in _kotlin_string_list(source, "prunedStdlibCommonPrefixes")
    ]
    # Fava installed from PyPI still eagerly imports watchfiles -> multiprocessing from
    # its unused WatchfilesWatcher. The APK patches that import to be lazy and removes
    # watchfiles/anyio; verifyPersonalReleaseApk checks the patched artifact. Leaving
    # multiprocessing importable in this host probe keeps the probe on Android's real
    # startup path instead of failing on the unpatched pip copy alone.
    common_prefixes = [name for name in common_prefixes if name != "multiprocessing"]
    return {
        "blocked_prefixes": common_prefixes,
        "blocked_exact": [
            _module_name(entry)
            for entry in _kotlin_string_list(source, "prunedStdlibCommonExact")
        ],
        "keep_exact": [
            _module_name(entry)
            for entry in _kotlin_string_list(source, "keptStdlibCommonExact")
        ],
        "kept_encodings": [
            entry[:-4]
            for entry in _kotlin_string_list(source, "keptStdlibEncodings")
            if entry.endswith(".pyc") and entry != "__init__.pyc"
        ],
        "blocked_arm64": [
            _module_name(entry)
            for entry in _kotlin_string_list(source, "prunedStdlibArm64Prefixes")
        ],
    }


class SlimStdlibRuntimeTest(unittest.TestCase):
    def test_engine_starts_and_serves_ledger_with_apk_stdlib_pruning(self):
        config = _pruning_config()
        # Fail if the parser ever silently reads nothing from a reshaped build script.
        self.assertIn("unittest", config["blocked_prefixes"])
        self.assertIn("dis", config["keep_exact"])
        self.assertIn("xml.parsers.expat", config["keep_exact"])

        with tempfile.TemporaryDirectory() as tmp:
            temp_dir = Path(tmp)
            ledger = temp_dir / "main.beancount"
            ledger.write_text(LEDGER, encoding="utf-8")
            config_path = temp_dir / "pruning.json"
            config_path.write_text(json.dumps(config), encoding="utf-8")

            result = subprocess.run(
                [sys.executable, str(PROBE), str(config_path), str(ledger)],
                capture_output=True,
                text=True,
                timeout=180,
            )
            if result.returncode != 0:
                self.fail(
                    "engine failed with the APK's pruned stdlib\n"
                    f"stdout:\n{result.stdout}\n"
                    f"stderr:\n{result.stderr}"
                )
            self.assertIn("SLIM_RUNTIME_OK", result.stdout)


if __name__ == "__main__":
    unittest.main()