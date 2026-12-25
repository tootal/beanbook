"""Offline unit tests for shared engine-local/src/main/python/backup.py."""

from __future__ import annotations

import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

PYTHON_SRC = Path(__file__).resolve().parents[2] / "main" / "python"
if str(PYTHON_SRC) not in sys.path:
    sys.path.insert(0, str(PYTHON_SRC))

import backup  # noqa: E402


class BackupTests(unittest.TestCase):
    def _seed_ledger(self, root: Path) -> None:
        root.mkdir(parents=True, exist_ok=True)
        (root / "index.bean").write_text('include "accounts.bean"\n', encoding="utf-8")
        (root / "accounts.bean").write_text("2026-01-01 open Assets:Cash CNY\n", encoding="utf-8")
        (root / ".git").mkdir()
        (root / ".git" / "config").write_text("[core]\n", encoding="utf-8")
        (root / ".venv").mkdir()
        (root / ".venv" / "python.exe").write_bytes(b"fake")
        (root / "docs").mkdir()
        (root / "docs" / "receipt.txt").write_text("ok", encoding="utf-8")

    def test_plaintext_archive_round_trip_and_excludes(self):
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "src"
            arc = Path(tmp) / "out" / "ledger.bcaz"
            dst = Path(tmp) / "restored"
            self._seed_ledger(src)

            created = backup.create_archive(
                src,
                arc,
                project_id="demo",
                project_title="Demo Ledger",
                root_file="index.bean",
            )
            self.assertFalse(created["encrypted"])
            self.assertEqual(created["file_count"], 3)

            info = backup.inspect_archive(arc)
            self.assertEqual(info["project_title"], "Demo Ledger")
            self.assertEqual(info["file_count"], 3)
            self.assertFalse(info["encrypted"])
            self.assertTrue(info["supported_decrypt"])

            restored = backup.restore_archive(arc, dst)
            self.assertEqual(restored["restored_count"], 3)
            self.assertEqual(Path(restored["root_path"]).name, "index.bean")
            self.assertTrue((dst / "docs" / "receipt.txt").is_file())
            self.assertFalse((dst / ".git").exists())
            self.assertFalse((dst / ".venv").exists())

    def test_encrypted_archive_round_trip_wrong_password_and_tamper(self):
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "src"
            arc = Path(tmp) / "sealed.bcaz"
            dst = Path(tmp) / "dst"
            self._seed_ledger(src)

            created = backup.create_archive(
                src,
                arc,
                project_title="Sealed",
                root_file="index.bean",
                passphrase="correct horse battery",
            )
            self.assertTrue(created["encrypted"])

            info = backup.inspect_archive(arc)
            self.assertTrue(info["encrypted"])
            self.assertEqual(info["cipher"], backup.CIPHER_SCRYPT_CTR_HMAC)
            self.assertTrue(info["supported_decrypt"])

            with self.assertRaises(backup.BackupError):
                backup.restore_archive(arc, dst, passphrase="wrong password")

            restored = backup.restore_archive(arc, dst, passphrase="correct horse battery")
            self.assertEqual(restored["restored_count"], 3)
            self.assertIn("Assets:Cash", (dst / "accounts.bean").read_text(encoding="utf-8"))

            # Tamper with ciphertext byte
            tampered = Path(tmp) / "tampered.bcaz"
            with zipfile.ZipFile(arc, "r") as zin, zipfile.ZipFile(tampered, "w") as zout:
                for name in zin.namelist():
                    data = zin.read(name)
                    if name == backup.PAYLOAD_NAME:
                        data = bytes([data[0] ^ 0xFF]) + data[1:]
                    zout.writestr(name, data)
            with self.assertRaises(backup.BackupError):
                backup.restore_archive(tampered, Path(tmp) / "dst2", passphrase="correct horse battery")

    def test_rejects_traversal_entry_on_restore(self):
        with tempfile.TemporaryDirectory() as tmp:
            arc = Path(tmp) / "evil.bcaz"
            manifest = {
                "schema_version": 1,
                "encryption": "none",
                "files": [{"path": "../evil.bean", "size": 2, "sha256": ""}],
            }
            with zipfile.ZipFile(arc, "w") as zf:
                zf.writestr(backup.MANIFEST_NAME, json.dumps(manifest))
                zf.writestr("project/../evil.bean", b"hi")
            with self.assertRaises(backup.BackupError):
                backup.restore_archive(arc, Path(tmp) / "safe")


if __name__ == "__main__":
    unittest.main()
