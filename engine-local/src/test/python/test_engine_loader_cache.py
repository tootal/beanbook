"""Tests for the Beancount load-cache guards around Fava.

Run from the repository root:

    python3 -m unittest discover -s engine-local/src/test/python -v
"""

import os
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "main" / "python"))

import engine  # noqa: E402
import plugins  # noqa: E402


class _FakeLoader:
    def __init__(self, on_load=None):
        self.on_load = on_load
        self.loads = 0

    def needs_refresh(self, options_map):
        return False

    def _load(self, sources, *args, **kwargs):
        self.loads += 1
        main = Path(sources[0][0])
        text = main.read_text(encoding="utf-8")
        if self.on_load is not None:
            self.on_load(self.loads)
        return [text], [], {"include": [str(main)]}


class ContentHashLoadCacheTest(unittest.TestCase):
    def setUp(self):
        self.work = Path(tempfile.mkdtemp())
        self.addCleanup(lambda: shutil.rmtree(self.work, ignore_errors=True))
        self.cache_dir = self.work / "app-cache"
        self.cache_dir.mkdir()
        self.previous = os.environ.get("BEANBOOK_LOADER_CACHE_DIR")
        os.environ["BEANBOOK_LOADER_CACHE_DIR"] = str(self.cache_dir)
        self.addCleanup(self._restore_env)

    def _restore_env(self):
        if self.previous is None:
            os.environ.pop("BEANBOOK_LOADER_CACHE_DIR", None)
        else:
            os.environ["BEANBOOK_LOADER_CACHE_DIR"] = self.previous

    def test_a_stable_load_records_a_reusable_hash(self):
        main = self.work / "main.bean"
        main.write_text("2020-01-01 open Assets:Cash\n", encoding="utf-8")
        loader = _FakeLoader()
        engine._use_content_hashed_load_cache(loader)

        _entries, _errors, options = loader._load([(str(main), True)])

        self.assertNotEqual("unstable", options["_beanbook_content_hash"])
        self.assertFalse(loader.needs_refresh(options))

    def test_loader_metrics_distinguish_cache_hit_miss_and_parse(self):
        main = self.work / "main.bean"
        main.write_text("2020-01-01 open Assets:Cash\n", encoding="utf-8")
        loader = _FakeLoader()
        engine._use_content_hashed_load_cache(loader)

        engine._reset_loader_metrics()
        _entries, _errors, options = loader._load([(str(main), True)])
        parsed = engine._loader_metrics_summary()
        self.assertEqual("parse", parsed["state"])
        self.assertEqual(1, parsed["entries"])

        engine._reset_loader_metrics()
        self.assertFalse(loader.needs_refresh(options))
        hit = engine._loader_metrics_summary()
        self.assertEqual("hit", hit["state"])

        engine._reset_loader_metrics()
        legacy = dict(options)
        legacy["_beanbook_content_hash"] = "a" * 64
        self.assertTrue(loader.needs_refresh(legacy))
        miss = engine._loader_metrics_summary()
        self.assertEqual("miss", miss["state"])
        self.assertEqual("legacy-cache", miss["reason"])

    def test_an_unversioned_cache_from_an_older_build_is_refreshed_once(self):
        main = self.work / "main.bean"
        main.write_text("2020-01-01 open Assets:Cash\n", encoding="utf-8")
        loader = _FakeLoader()
        engine._use_content_hashed_load_cache(loader)
        _entries, _errors, options = loader._load([(str(main), True)])
        self.assertTrue(options["_beanbook_content_hash"].startswith("v2:"))

        # Simulate a pickle written by the previous build, before the integrity guard.
        legacy = dict(options)
        legacy["_beanbook_content_hash"] = "a" * 64
        self.assertTrue(loader.needs_refresh(legacy))
        self.assertFalse(loader.needs_refresh(options))

    def test_a_file_rewritten_during_the_load_is_not_cached_as_current(self):
        main = self.work / "main.bean"
        main.write_text("include \"prices.bean\"\n", encoding="utf-8")
        prices = self.work / "prices.bean"
        prices.write_text("2026-12-29 price SGOV 100.39 USD\n", encoding="utf-8")

        def sync_writes_a_new_price(_load_number):
            prices.write_text(
                "2026-12-29 price SGOV 100.39 USD\n2026-12-30 price SGOV 100.40 USD\n",
                encoding="utf-8",
            )

        loader = _FakeLoader(on_load=sync_writes_a_new_price)
        engine._use_content_hashed_load_cache(loader)

        _entries, _errors, torn = loader._load([(str(main), True)])
        self.assertEqual("unstable", torn["_beanbook_content_hash"])
        self.assertTrue(
            loader.needs_refresh(torn),
            "a load that overlapped a rewrite must never be served from cache",
        )

        # A fresh load after the sync has stopped sees one stable snapshot and may be cached.
        loader.on_load = None
        _entries, _errors, fresh = loader._load([(str(main), True)])
        self.assertNotEqual("unstable", fresh["_beanbook_content_hash"])
        self.assertFalse(loader.needs_refresh(fresh))

    def test_a_new_include_file_added_during_the_load_is_detected(self):
        main = self.work / "main.bean"
        main.write_text("2020-01-01 open Assets:Cash\n", encoding="utf-8")

        def add_price_file(_load_number):
            (self.work / "prices.bean").write_text(
                "2026-12-30 price SGOV 100.40 USD\n", encoding="utf-8"
            )

        loader = _FakeLoader(on_load=add_price_file)
        engine._use_content_hashed_load_cache(loader)

        _entries, _errors, options = loader._load([(str(main), True)])
        self.assertEqual("unstable", options["_beanbook_content_hash"])
        self.assertTrue(loader.needs_refresh(options))

    def test_discard_loader_caches_reports_what_it_removed(self):
        from unittest import mock

        main = self.work / "main.bean"
        main.write_text("", encoding="utf-8")
        (self.cache_dir / "content-abc").write_text("hash", encoding="ascii")

        with mock.patch("tempfile.gettempdir", return_value=str(self.work)):
            report = engine.discard_loader_caches(str(main))

        self.assertEqual("cleared=1", report)


if __name__ == "__main__":
    unittest.main()
