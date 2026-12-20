"""Fava extension pages when the runtime's imported class has no source file.

Run from the repository root:

    python3 -m unittest discover -s engine-local/src/test/python -v
"""

import sys
import tempfile
import types
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "main" / "python"))

import engine  # noqa: E402


class ExtensionDirFallbackTest(unittest.TestCase):
    def test_module_without_file_falls_back_to_import_path(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            package = root / "ghost_extension"
            (package / "templates").mkdir(parents=True)
            (package / "__init__.py").write_text("class FavaGhost: pass\n", encoding="utf-8")

            class FavaGhost:
                pass

            FavaGhost.__module__ = "ghost_extension"
            module = types.ModuleType("ghost_extension")
            sys.modules["ghost_extension"] = module
            sys.path.insert(0, str(root))
            try:
                self.assertEqual(engine._extension_dir_from_class(FavaGhost), package)
            finally:
                sys.path.remove(str(root))
                sys.modules.pop("ghost_extension", None)

    def test_patch_keeps_normal_inspection_working(self):
        engine._install_extension_dir_fix()

        class Normal:
            pass

        self.assertEqual(
            engine._extension_dir_from_class(Normal),
            Path(__file__).resolve().parent,
        )


if __name__ == "__main__":
    unittest.main()