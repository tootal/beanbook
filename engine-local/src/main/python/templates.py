"""Shared entry templates & recurring reminders core for Beanbook (pure Python stdlib).

100% wire-compatible with Android's `TemplateStore.kt` (`v1`/`v2` tab-separated format)
and `Reminders.kt` calendar occurrence rules (months/years always count from `first`
so Jan 31 -> Feb 28 -> Mar 31).

Zero third-party dependencies. Strictly lazy-imported (never imported by `engine.start()`).
"""

from __future__ import annotations

import calendar
from datetime import date, timedelta
import os
from pathlib import Path
import tempfile
from typing import Any

VERSION = "v2"
READABLE_VERSIONS = {"v1", VERSION}
FIELD = "\t"
MAX_PENDING = 12

UNIT_MAX = {
    "days": 366,
    "weeks": 52,
    "months": 24,
    "years": 5,
}
_EARLIEST = date(1970, 1, 1)
_LATEST = date(2200, 12, 31)


def _escape(value: str) -> str:
    return (
        value.replace("\\", "\\\\")
        .replace("\t", "\\t")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
    )


def _unescape(value: str) -> str:
    out: list[str] = []
    i = 0
    n = len(value)
    while i < n:
        ch = value[i]
        if ch == "\\" and i + 1 < n:
            nxt = value[i + 1]
            if nxt == "t":
                out.append("\t")
            elif nxt == "n":
                out.append("\n")
            elif nxt == "r":
                out.append("\r")
            elif nxt == "\\":
                out.append("\\")
            else:
                out.append(ch + nxt)
            i += 2
        else:
            out.append(ch)
            i += 1
    return "".join(out)


def _add_months(base: date, months: int) -> date:
    total = (base.year * 12 + (base.month - 1)) + months
    year, month0 = divmod(total, 12)
    month = month0 + 1
    last_day = calendar.monthrange(year, month)[1]
    return date(year, month, min(base.day, last_day))


def _parse_date(raw: str | None) -> date | None:
    if not raw:
        return None
    try:
        return date.fromisoformat(raw.strip())
    except ValueError:
        return None


def _clean_repeat(raw: dict[str, Any] | None) -> dict[str, Any] | None:
    if not isinstance(raw, dict):
        return None
    unit = str(raw.get("unit") or "").strip().lower()
    if unit not in UNIT_MAX:
        return None
    try:
        every = int(raw.get("every"))
    except (TypeError, ValueError):
        return None
    if not (1 <= every <= UNIT_MAX[unit]):
        return None
    first = _parse_date(str(raw.get("first") or ""))
    if first is None or not (_EARLIEST <= first <= _LATEST):
        return None
    handled_raw = raw.get("handled_through")
    handled = _parse_date(str(handled_raw)) if handled_raw else None
    return {
        "unit": unit,
        "every": every,
        "first": first.isoformat(),
        "handled_through": handled.isoformat() if handled else None,
    }


def occurrence(repeat: dict[str, Any], n: int) -> date:
    first = date.fromisoformat(repeat["first"])
    every = int(repeat["every"])
    unit = repeat["unit"]
    if unit == "days":
        return first + timedelta(days=n * every)
    if unit == "weeks":
        return first + timedelta(weeks=n * every)
    if unit == "months":
        return _add_months(first, n * every)
    if unit == "years":
        return _add_months(first, n * every * 12)
    raise ValueError(f"Unsupported repeat unit: {unit}")


def _index_after(repeat: dict[str, Any], target: date) -> int:
    first = date.fromisoformat(repeat["first"])
    if target < first:
        return 0
    every = int(repeat["every"])
    unit = repeat["unit"]
    if unit == "days":
        guess = (target - first).days // every
    elif unit == "weeks":
        guess = (target - first).days // (7 * every)
    elif unit == "months":
        guess = ((target.year - first.year) * 12 + (target.month - first.month)) // every
    else:
        guess = (target.year - first.year) // every
    n = max(0, guess - 1)
    while occurrence(repeat, n) <= target:
        n += 1
    return n


def pending_dates(repeat: dict[str, Any], today: date | None = None, limit: int = MAX_PENDING) -> list[str]:
    cleaned = _clean_repeat(repeat)
    if cleaned is None:
        return []
    now = today or date.today()
    handled = _parse_date(cleaned.get("handled_through"))
    n = _index_after(cleaned, handled) if handled else 0
    due: list[str] = []
    while len(due) < limit:
        occ = occurrence(cleaned, n)
        n += 1
        if occ > now:
            break
        due.append(occ.isoformat())
    return due


def decode_templates(text: str) -> list[dict[str, Any]] | None:
    lines = text.replace("\r\n", "\n").split("\n")
    if not lines or lines[0] not in READABLE_VERSIONS:
        return None
    templates: list[dict[str, Any]] = []
    current: dict[str, Any] | None = None

    for line in lines[1:]:
        if not line.strip():
            continue
        fields = [_unescape(f) for f in line.split(FIELD)]
        kind = fields[0]
        if kind == "template":
            if current is not None:
                templates.append(current)
            current = {
                "name": fields[1] if len(fields) > 1 else "",
                "currency": "",
                "flag": "*",
                "payee": "",
                "narration": "",
                "repeat": None,
                "tags": [],
                "links": [],
                "postings": [],
            }
        elif current is None:
            continue
        elif kind == "meta":
            current["currency"] = fields[1] if len(fields) > 1 else ""
            current["flag"] = fields[2] if len(fields) > 2 else "*"
            current["payee"] = fields[3] if len(fields) > 3 else ""
            current["narration"] = fields[4] if len(fields) > 4 else ""
        elif kind == "repeat" and len(fields) >= 4:
            current["repeat"] = _clean_repeat(
                {
                    "unit": fields[1],
                    "every": fields[2],
                    "first": fields[3],
                    "handled_through": fields[4] if len(fields) > 4 and fields[4] else None,
                }
            )
        elif kind == "tags":
            current["tags"] = [t for t in fields[1:] if t]
        elif kind == "links":
            current["links"] = [lk for lk in fields[1:] if lk]
        elif kind == "posting":
            def _f(idx: int) -> str:
                return fields[idx] if idx < len(fields) else ""

            current["postings"].append(
                {
                    "account": _f(1),
                    "amount": _f(2),
                    "currency": _f(3),
                    "cost_amount": _f(4),
                    "cost_currency": _f(5),
                    "cost_date": _f(6),
                    "cost_label": _f(7),
                    "price_amount": _f(8),
                    "price_currency": _f(9),
                    "details": _f(10),
                    "comment": _f(11),
                    "metadata": {},
                }
            )
        elif kind == "pmeta" and current["postings"]:
            key = fields[1] if len(fields) > 1 else ""
            val = fields[2] if len(fields) > 2 else ""
            current["postings"][-1]["metadata"][key] = val

    if current is not None:
        templates.append(current)
    return templates


def encode_templates(templates: list[dict[str, Any]]) -> str:
    def _rec(kind: str, *fields: str) -> str:
        return kind + "".join(FIELD + _escape(str(f or "")) for f in fields) + "\n"

    parts = [VERSION + "\n"]
    for tpl in templates:
        parts.append(_rec("template", tpl.get("name") or ""))
        parts.append(
            _rec(
                "meta",
                tpl.get("currency") or "",
                tpl.get("flag") or "*",
                tpl.get("payee") or "",
                tpl.get("narration") or "",
            )
        )
        rep = _clean_repeat(tpl.get("repeat"))
        if rep is not None:
            parts.append(
                _rec(
                    "repeat",
                    rep["unit"],
                    str(rep["every"]),
                    rep["first"],
                    rep.get("handled_through") or "",
                )
            )
        tags = [str(t) for t in (tpl.get("tags") or []) if str(t)]
        if tags:
            parts.append(_rec("tags", *tags))
        links = [str(lk) for lk in (tpl.get("links") or []) if str(lk)]
        if links:
            parts.append(_rec("links", *links))
        for p in tpl.get("postings") or []:
            parts.append(
                _rec(
                    "posting",
                    p.get("account") or "",
                    p.get("amount") or "",
                    p.get("currency") or "",
                    p.get("cost_amount") or "",
                    p.get("cost_currency") or "",
                    p.get("cost_date") or "",
                    p.get("cost_label") or "",
                    p.get("price_amount") or "",
                    p.get("price_currency") or "",
                    p.get("details") or "",
                    p.get("comment") or "",
                )
            )
            for mk, mv in (p.get("metadata") or {}).items():
                parts.append(_rec("pmeta", str(mk), str(mv)))
    return "".join(parts)


def _atomic_write_text(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=".bbtpl-", suffix=".tmp", dir=str(path.parent))
    try:
        with os.fdopen(fd, "wb") as handle:
            handle.write(text.encode("utf-8"))
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(tmp_name, path)
    except BaseException:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise


def load_templates(file_path: Path) -> list[dict[str, Any]]:
    if not file_path.is_file():
        return []
    decoded = decode_templates(file_path.read_text(encoding="utf-8"))
    return decoded if decoded is not None else []


def _write_templates(file_path: Path, templates: list[dict[str, Any]]) -> None:
    if file_path.is_file():
        first_line = file_path.read_text(encoding="utf-8").split("\n", 1)[0].rstrip("\r")
        if first_line not in READABLE_VERSIONS:
            raise ValueError(f"拒绝覆盖无法识别版本的模板文件: {file_path}")
    _atomic_write_text(file_path, encode_templates(templates))


def save_template(file_path: Path, template: dict[str, Any]) -> list[dict[str, Any]]:
    name = str(template.get("name") or "").strip()
    if not name:
        raise ValueError("模板名称不能为空")
    normalized = {
        "name": name,
        "currency": str(template.get("currency") or "").strip().upper(),
        "flag": "!" if str(template.get("flag") or "*") == "!" else "*",
        "payee": str(template.get("payee") or ""),
        "narration": str(template.get("narration") or ""),
        "repeat": _clean_repeat(template.get("repeat")),
        "tags": [str(t).lstrip("#").strip() for t in (template.get("tags") or []) if str(t).strip()],
        "links": [str(lk).strip() for lk in (template.get("links") or []) if str(lk).strip()],
        "postings": list(template.get("postings") or []),
    }
    kept = [t for t in load_templates(file_path) if (t.get("name") or "").lower() != name.lower()]
    kept.append(normalized)
    _write_templates(file_path, kept)
    return kept


def delete_template(file_path: Path, name: str) -> list[dict[str, Any]]:
    target = name.strip().lower()
    kept = [t for t in load_templates(file_path) if (t.get("name") or "").lower() != target]
    _write_templates(file_path, kept)
    return kept


def due_reminders(file_path: Path, today: date | None = None) -> list[dict[str, Any]]:
    seen: set[str] = set()
    out: list[dict[str, Any]] = []
    for tpl in load_templates(file_path):
        key = (tpl.get("name") or "").lower()
        if not key or key in seen:
            continue
        seen.add(key)
        rep = tpl.get("repeat")
        if not rep:
            continue
        dates = pending_dates(rep, today=today)
        if dates:
            out.append({"template": tpl, "dates": dates})
    return out


def mark_handled(file_path: Path, name: str, handled_through: str) -> list[dict[str, Any]]:
    target = name.strip().lower()
    new_date = _parse_date(handled_through)
    if new_date is None:
        raise ValueError("handled_through 必须为 YYYY-MM-DD")
    templates = load_templates(file_path)
    updated = False
    for tpl in templates:
        if (tpl.get("name") or "").lower() == target and tpl.get("repeat"):
            prev = _parse_date(tpl["repeat"].get("handled_through"))
            chosen = max(new_date, prev) if prev else new_date
            tpl["repeat"]["handled_through"] = chosen.isoformat()
            updated = True
    if updated:
        _write_templates(file_path, templates)
    return templates


def handle_request(req: dict[str, Any]) -> dict[str, Any]:
    """Uniform JSON RPC entry point for desktop ``--templates-cmd`` helper."""
    action = str(req.get("action") or "").strip()
    raw_path = str(req.get("file_path") or "").strip()
    try:
        if not raw_path:
            raise ValueError("file_path 不能为空")
        fp = Path(raw_path)
        if action == "list":
            return {"ok": True, "data": {"templates": load_templates(fp)}}
        if action == "save":
            tpl = req.get("template")
            if not isinstance(tpl, dict):
                raise ValueError("template 必须是对象")
            return {"ok": True, "data": {"templates": save_template(fp, tpl)}}
        if action == "delete":
            return {"ok": True, "data": {"templates": delete_template(fp, str(req.get("name") or ""))}}
        if action == "due":
            today = _parse_date(str(req.get("today") or "")) if req.get("today") else None
            return {"ok": True, "data": {"due": due_reminders(fp, today=today)}}
        if action == "mark_handled":
            res = mark_handled(
                fp,
                str(req.get("name") or ""),
                str(req.get("handled_through") or ""),
            )
            return {"ok": True, "data": {"templates": res}}
        return {"ok": False, "error": f"未知操作: {action}"}
    except Exception as exc:  # noqa: BLE001
        return {"ok": False, "error": str(exc)}
