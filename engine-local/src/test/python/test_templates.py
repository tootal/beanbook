"""Offline unit tests for shared engine-local/src/main/python/templates.py."""

from __future__ import annotations

from datetime import date
from pathlib import Path
import sys
import tempfile
import unittest

PYTHON_SRC = Path(__file__).resolve().parents[2] / "main" / "python"
if str(PYTHON_SRC) not in sys.path:
    sys.path.insert(0, str(PYTHON_SRC))

import templates as tp  # noqa: E402


class TemplatesTests(unittest.TestCase):
    def test_v2_round_trip_and_escaping(self):
        with tempfile.TemporaryDirectory() as td:
            fp = Path(td) / "demo.templates"
            tpl = {
                "name": "房租\t模板",
                "currency": "CNY",
                "flag": "*",
                "payee": "房东\\A",
                "narration": "月租\n付款",
                "tags": ["home", "fixed"],
                "links": ["lease-2026"],
                "repeat": {"unit": "months", "every": 1, "first": "2026-01-31", "handled_through": None},
                "postings": [
                    {"account": "Expenses:Rent", "amount": "3500.00", "currency": "CNY", "metadata": {"note": "x"}},
                    {"account": "Assets:Bank", "amount": "", "currency": ""},
                ],
            }
            tp.save_template(fp, tpl)
            raw = fp.read_text(encoding="utf-8")
            self.assertTrue(raw.startswith("v2\n"))

            loaded = tp.load_templates(fp)
            self.assertEqual(len(loaded), 1)
            got = loaded[0]
            self.assertEqual(got["name"], "房租\t模板")
            self.assertEqual(got["payee"], "房东\\A")
            self.assertEqual(got["narration"], "月租\n付款")
            self.assertEqual(got["tags"], ["home", "fixed"])
            self.assertEqual(got["postings"][0]["amount"], "3500.00")
            self.assertEqual(got["postings"][0]["metadata"], {"note": "x"})

    def test_month_end_clamping_and_due_lifecycle(self):
        rep = {"unit": "months", "every": 1, "first": "2026-01-31", "handled_through": None}
        self.assertEqual(tp.occurrence(rep, 0), date(2026, 1, 31))
        self.assertEqual(tp.occurrence(rep, 1), date(2026, 2, 28))
        self.assertEqual(tp.occurrence(rep, 2), date(2026, 3, 31))

        with tempfile.TemporaryDirectory() as td:
            fp = Path(td) / "demo.templates"
            tp.save_template(
                fp,
                {
                    "name": "Rent",
                    "currency": "CNY",
                    "repeat": rep,
                    "postings": [{"account": "Expenses:Rent", "amount": "100", "currency": "CNY"}],
                },
            )
            due = tp.due_reminders(fp, today=date(2026, 3, 31))
            self.assertEqual(len(due), 1)
            self.assertEqual(due[0]["dates"], ["2026-01-31", "2026-02-28", "2026-03-31"])

            tp.mark_handled(fp, "Rent", "2026-02-28")
            # Clock/input going backwards must never un-handle an already handled date
            tp.mark_handled(fp, "Rent", "2026-01-31")
            due2 = tp.due_reminders(fp, today=date(2026, 3, 31))
            self.assertEqual(due2[0]["dates"], ["2026-03-31"])

            tp.delete_template(fp, "Rent")
            self.assertEqual(tp.load_templates(fp), [])


if __name__ == "__main__":
    unittest.main()
