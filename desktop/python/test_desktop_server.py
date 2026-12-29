"""Unit tests for desktop_server vendor plugin discovery and extension cache fingerprinting."""

from __future__ import annotations

import importlib.util
import os
import sys
import tempfile
import types
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import desktop_server  # noqa: E402


class VendorDiscoveryTests(unittest.TestCase):
    def test_discovers_only_vendor_dirs_providing_declared_extensions(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ledger = root / "index.bean"
            ledger.write_text(
                '\n'.join(
                    [
                        '2000-01-01 custom "fava-extension" "fava_dashboards" "{}"',
                        '2000-01-01 custom "fava-extension" "fava_invest" "{}"',
                        '; 2000-01-01 custom "fava-extension" "commented_ext" "{}"',
                    ]
                ),
                encoding="utf-8",
            )
            # Valid vendor package matching fava_invest.
            (root / "vendor" / "fava-invest" / "fava_invest").mkdir(parents=True)
            (root / "vendor" / "fava-invest" / "fava_invest" / "__init__.py").write_text("", encoding="utf-8")
            # src-layout or stale dir without direct package should NOT shadow PyPI fava_dashboards.
            (root / "vendor" / "fava-dashboards" / "src" / "fava_dashboards").mkdir(parents=True)
            # Commented-out extension should NOT be discovered.
            (root / "vendor" / "commented" / "commented_ext").mkdir(parents=True)
            (root / "vendor" / "commented" / "commented_ext" / "__init__.py").write_text("", encoding="utf-8")
            # Unrelated vendor folder should NOT be discovered.
            (root / "vendor" / "other-tool" / "other_tool").mkdir(parents=True)
            (root / "vendor" / "other-tool" / "other_tool" / "__init__.py").write_text("", encoding="utf-8")

            found = desktop_server._discover_local_vendor_plugin_dirs(ledger)
            self.assertEqual(found, [str((root / "vendor" / "fava-invest").resolve())])

    def test_merge_plugin_dirs_keeps_explicit_highest_priority(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            auto_a = str((root / "auto_a").resolve())
            user_b = str((root / "user_b").resolve())
            merged = desktop_server._merge_plugin_dirs(user_b, [auto_a, user_b])
            # engine._start inserts each directory at sys.path[0], so later = higher priority.
            self.assertEqual(merged.split(","), [auto_a, user_b])


class ExtensionFingerprintTests(unittest.TestCase):
    def test_fingerprint_changes_when_extension_or_companion_package_changes(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ledger_file = root / "index.bean"
            ledger_file.write_text('option "title" "test"\n', encoding="utf-8")

            plugin_root = root / "vendor" / "my-ext"
            ext_pkg = plugin_root / "my_test_ext"
            core_pkg = plugin_root / "my_test_core"
            ext_pkg.mkdir(parents=True)
            core_pkg.mkdir(parents=True)
            ext_init = ext_pkg / "__init__.py"
            ext_sub = ext_pkg / "overview.py"
            core_init = core_pkg / "__init__.py"
            core_calc = core_pkg / "calc.py"
            ext_init.write_text("class DummyExt:\n    pass\n", encoding="utf-8")
            ext_sub.write_text("VALUE = 1\n", encoding="utf-8")
            core_init.write_text("", encoding="utf-8")
            core_calc.write_text("RATE = 0.03\n", encoding="utf-8")

            mod_name = "_bb_test_ext_pkg"
            spec = importlib.util.spec_from_file_location(mod_name, ext_init)
            assert spec is not None and spec.loader is not None
            mod = importlib.util.module_from_spec(spec)
            sys.modules[mod_name] = mod
            try:
                spec.loader.exec_module(mod)
                ext_inst = mod.DummyExt()
                fake_ledger = types.SimpleNamespace(
                    options={"include": [str(ledger_file)]},
                    extensions=types.SimpleNamespace(_instances={"DummyExt": ext_inst}),
                )
                fake_app = types.SimpleNamespace(config={"LEDGERS": {"test": fake_ledger}})

                tracked = desktop_server._collect_tracked_files(
                    fake_app, ledger_file, plugin_dirs=[str(plugin_root.resolve())]
                )
                norm_tracked = {os.path.normcase(p) for p in tracked}
                self.assertIn(os.path.normcase(str(ext_sub.resolve())), norm_tracked)
                self.assertIn(os.path.normcase(str(core_calc.resolve())), norm_tracked)

                fp1 = desktop_server._compute_files_fingerprint(tracked)
                ext_sub.write_text("VALUE = 22222\n", encoding="utf-8")
                fp2 = desktop_server._compute_files_fingerprint(tracked)
                self.assertNotEqual(fp1, fp2)

                core_calc.write_text("RATE = 0.045\n", encoding="utf-8")
                fp3 = desktop_server._compute_files_fingerprint(tracked)
                self.assertNotEqual(fp2, fp3)
            finally:
                sys.modules.pop(mod_name, None)


if __name__ == "__main__":
    unittest.main()
