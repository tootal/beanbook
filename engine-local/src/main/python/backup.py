"""Shared .bcaz backup & restore core for Beanbook (pure Python stdlib).

Produces and inspects `.bcaz` ZIP archives compatible with Android's
`BackupArchive.kt` manifest layout:
  * `manifest.json` is ALWAYS stored in plaintext so any archive can be
    inspected without a passphrase.
  * Plaintext archives (`encryption: "none"`, default) store files under
    `project/<rel_path>` and are 100% interoperable with Android.
  * Optional passphrase encryption uses stdlib `hashlib.scrypt` + SHA-256 CTR
    stream + Encrypt-then-MAC (`HMAC-SHA256`), storing the sealed payload zip
    in `project.enc`.

Zero third-party dependencies. Strictly lazy-imported (never imported by
`engine.start()`).
"""

from __future__ import annotations

import base64
from datetime import datetime, timezone
import hashlib
import hmac
import io
import json
import os
from pathlib import Path
import secrets
import tempfile
from typing import Any
import zipfile

MANIFEST_NAME = "manifest.json"
PROJECT_PREFIX = "project/"
PAYLOAD_NAME = "project.enc"
SCHEMA_VERSION = 2

CIPHER_SCRYPT_CTR_HMAC = "SCRYPT-SHA256-CTR-HMAC"
CIPHER_ANDROID_GCM_CHUNKED = "AES-256-GCM-CHUNKED"
CIPHER_ANDROID_GCM = "AES-256-GCM"

_SCRYPT_N = 16384
_SCRYPT_R = 8
_SCRYPT_P = 1
_SCRYPT_MAX_MEM = 64 * 1024 * 1024
_KEY_BYTES = 32
_SALT_BYTES = 16
_NONCE_BYTES = 12
_MAC_BYTES = 32
_CHUNK_BYTES = 64 * 1024

_EXCLUDED_DIRS = {".git", ".venv", "venv", "__pycache__", "node_modules"}
_EXCLUDED_SUFFIXES = {".tmp", ".pyc"}


class BackupError(RuntimeError):
    """Raised when creating, inspecting, or restoring a .bcaz backup fails."""


def _is_safe_rel_path(rel: str) -> bool:
    if not rel or rel.startswith("/") or "\\" in rel or "\x00" in rel:
        return False
    parts = rel.split("/")
    return all(p and p not in {".", ".."} for p in parts)


def _should_skip_file(rel_parts: tuple[str, ...], name: str) -> bool:
    for part in rel_parts[:-1]:
        if part in _EXCLUDED_DIRS:
            return True
    if name in _EXCLUDED_DIRS:
        return True
    lower = name.lower()
    return any(lower.endswith(suf) for suf in _EXCLUDED_SUFFIXES)


def _sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while True:
            chunk = f.read(_CHUNK_BYTES)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def _atomic_write_bytes(target: Path, data: bytes) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=".bbbak-", suffix=".tmp", dir=str(target.parent))
    try:
        with os.fdopen(fd, "wb") as handle:
            handle.write(data)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(tmp_name, target)
    except BaseException:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise


def _derive_keys(passphrase: str, salt: bytes, n: int, r: int, p: int) -> tuple[bytes, bytes]:
    if not passphrase:
        raise BackupError("加密或解密需要提供口令")
    if n <= 0 or (n & (n - 1)) != 0 or n > 1048576:
        raise BackupError("无效的 scrypt n 参数")
    if r <= 0 or r > 64 or p <= 0 or p > 16:
        raise BackupError("无效的 scrypt r/p 参数")
    raw = hashlib.scrypt(
        passphrase.encode("utf-8"),
        salt=salt,
        n=n,
        r=r,
        p=p,
        maxmem=_SCRYPT_MAX_MEM,
        dklen=_KEY_BYTES * 2,
    )
    return raw[:_KEY_BYTES], raw[_KEY_BYTES:]


def _ctr_xor(data: bytes, enc_key: bytes, nonce: bytes) -> bytes:
    """Apply deterministic SHA-256 CTR keystream XOR (symmetric encrypt/decrypt)."""
    out = bytearray(len(data))
    offset = 0
    counter = 0
    total = len(data)
    while offset < total:
        block = hashlib.sha256(enc_key + nonce + counter.to_bytes(8, "big")).digest()
        take = min(32, total - offset)
        for i in range(take):
            out[offset + i] = data[offset + i] ^ block[i]
        offset += take
        counter += 1
    return bytes(out)


def _seal_payload(plaintext: bytes, passphrase: str) -> tuple[bytes, dict[str, Any]]:
    salt = secrets.token_bytes(_SALT_BYTES)
    nonce = secrets.token_bytes(_NONCE_BYTES)
    enc_key, mac_key = _derive_keys(passphrase, salt, _SCRYPT_N, _SCRYPT_R, _SCRYPT_P)
    ciphertext = _ctr_xor(plaintext, enc_key, nonce)
    tag = hmac.new(mac_key, nonce + ciphertext, hashlib.sha256).digest()
    enc_meta = {
        "cipher": CIPHER_SCRYPT_CTR_HMAC,
        "kdf": "scrypt",
        "salt": base64.b64encode(salt).decode("ascii"),
        "nonce": base64.b64encode(nonce).decode("ascii"),
        "n": _SCRYPT_N,
        "r": _SCRYPT_R,
        "p": _SCRYPT_P,
    }
    return ciphertext + tag, enc_meta


def _open_payload(blob: bytes, enc_meta: dict[str, Any], passphrase: str) -> bytes:
    cipher = str(enc_meta.get("cipher") or "")
    if cipher in {CIPHER_ANDROID_GCM_CHUNKED, CIPHER_ANDROID_GCM}:
        raise BackupError(
            f"此备份使用 Android 端的 {cipher} 加密格式；当前纯标准库解码器暂不支持解密该格式（明文 .bcaz 备份可双端互通）。"
        )
    if cipher != CIPHER_SCRYPT_CTR_HMAC:
        raise BackupError(f"不支持的备份加密算法: {cipher}")
    if len(blob) < _MAC_BYTES:
        raise BackupError("加密载荷已损坏（长度不足）")
    try:
        salt = base64.b64decode(str(enc_meta["salt"]))
        nonce = base64.b64decode(str(enc_meta["nonce"]))
        n = int(enc_meta.get("n") or _SCRYPT_N)
        r = int(enc_meta.get("r") or _SCRYPT_R)
        p = int(enc_meta.get("p") or _SCRYPT_P)
    except Exception as exc:  # noqa: BLE001
        raise BackupError(f"加密参数无效: {exc}") from exc

    enc_key, mac_key = _derive_keys(passphrase, salt, n, r, p)
    ciphertext, tag = blob[:-_MAC_BYTES], blob[-_MAC_BYTES:]
    expected = hmac.new(mac_key, nonce + ciphertext, hashlib.sha256).digest()
    if not hmac.compare_digest(tag, expected):
        raise BackupError("口令错误或备份文件已被篡改（HMAC 校验失败）")
    return _ctr_xor(ciphertext, enc_key, nonce)


def _collect_ledger_files(source_dir: Path) -> list[tuple[str, Path]]:
    collected: list[tuple[str, Path]] = []
    root = source_dir.resolve()
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(d for d in dirnames if d not in _EXCLUDED_DIRS)
        cur = Path(dirpath)
        for fname in sorted(filenames):
            fpath = cur / fname
            if not fpath.is_file():
                continue
            rel = fpath.relative_to(root)
            if _should_skip_file(rel.parts, fname):
                continue
            rel_posix = rel.as_posix()
            if _is_safe_rel_path(rel_posix):
                collected.append((rel_posix, fpath))
    return collected


def create_archive(
    source_dir: Path,
    output_path: Path,
    *,
    project_id: str = "desktop-ledger",
    project_title: str = "Ledger",
    root_file: str | None = None,
    app_version: str = "0.1.0",
    engine_versions: dict[str, str] | None = None,
    passphrase: str | None = None,
) -> dict[str, Any]:
    """Pack ``source_dir`` into a ``.bcaz`` ZIP archive."""
    if not source_dir.is_dir():
        raise BackupError(f"账本目录不存在: {source_dir}")
    files = _collect_ledger_files(source_dir)
    if not files:
        raise BackupError("账本目录中没有可备份的文件")

    entries: list[dict[str, Any]] = []
    total_bytes = 0
    for rel, fpath in files:
        size = fpath.stat().st_size
        total_bytes += size
        entries.append(
            {
                "path": rel,
                "size": size,
                "sha256": _sha256_file(fpath),
            }
        )

    schema = 1 if (root_file is None or root_file == "main.beancount") else SCHEMA_VERSION
    manifest: dict[str, Any] = {
        "schema_version": schema,
        "app_version": app_version,
        "engine_versions": dict(engine_versions or {}),
        "created_at": datetime.now(timezone.utc).isoformat(),
        "project_id": project_id,
        "project_title": project_title,
        "encryption": "none",
        "files": entries,
    }
    if root_file:
        manifest["root_file"] = root_file

    output_path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=".bbbcaz-", suffix=".tmp", dir=str(output_path.parent))
    os.close(fd)
    try:
        clean_pass = (passphrase or "").strip()
        if clean_pass:
            inner_buf = io.BytesIO()
            with zipfile.ZipFile(inner_buf, "w", compression=zipfile.ZIP_DEFLATED) as inner_zf:
                for rel, fpath in files:
                    inner_zf.write(fpath, arcname=f"{PROJECT_PREFIX}{rel}")
            sealed, enc_meta = _seal_payload(inner_buf.getvalue(), clean_pass)
            manifest["encryption"] = enc_meta
            with zipfile.ZipFile(tmp_name, "w", compression=zipfile.ZIP_STORED) as outer_zf:
                outer_zf.writestr(MANIFEST_NAME, json.dumps(manifest, ensure_ascii=False, indent=2).encode("utf-8"))
                outer_zf.writestr(PAYLOAD_NAME, sealed)
        else:
            with zipfile.ZipFile(tmp_name, "w", compression=zipfile.ZIP_DEFLATED) as zf:
                zf.writestr(MANIFEST_NAME, json.dumps(manifest, ensure_ascii=False, indent=2).encode("utf-8"))
                for rel, fpath in files:
                    zf.write(fpath, arcname=f"{PROJECT_PREFIX}{rel}")
        os.replace(tmp_name, output_path)
    except BaseException:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise

    return {
        "output_path": str(output_path),
        "file_count": len(entries),
        "total_bytes": total_bytes,
        "archive_bytes": output_path.stat().st_size,
        "encrypted": bool((passphrase or "").strip()),
        "created_at": manifest["created_at"],
        "project_title": project_title,
        "root_file": root_file,
    }


def _read_manifest_from_zip(zf: zipfile.ZipFile) -> dict[str, Any]:
    if MANIFEST_NAME not in zf.namelist():
        raise BackupError(f"归档中缺少 {MANIFEST_NAME}")
    try:
        parsed = json.loads(zf.read(MANIFEST_NAME).decode("utf-8"))
    except Exception as exc:  # noqa: BLE001
        raise BackupError(f"解析 {MANIFEST_NAME} 失败: {exc}") from exc
    if not isinstance(parsed, dict):
        raise BackupError(f"{MANIFEST_NAME} 格式无效")
    return parsed


def inspect_archive(archive_path: Path) -> dict[str, Any]:
    """Read plaintext ``manifest.json`` without requiring a passphrase."""
    if not archive_path.is_file():
        raise BackupError(f"备份文件不存在: {archive_path}")
    try:
        with zipfile.ZipFile(archive_path, "r") as zf:
            manifest = _read_manifest_from_zip(zf)
    except zipfile.BadZipFile as exc:
        raise BackupError(f"不是有效的 .bcaz ZIP 归档: {exc}") from exc

    enc = manifest.get("encryption")
    encrypted = isinstance(enc, dict)
    cipher = str(enc.get("cipher") or "") if encrypted else "none"
    files = manifest.get("files") or []
    total_bytes = sum(int(item.get("size") or 0) for item in files if isinstance(item, dict))
    return {
        "archive_path": str(archive_path),
        "archive_bytes": archive_path.stat().st_size,
        "schema_version": int(manifest.get("schema_version") or 1),
        "app_version": str(manifest.get("app_version") or ""),
        "created_at": str(manifest.get("created_at") or ""),
        "project_id": str(manifest.get("project_id") or ""),
        "project_title": str(manifest.get("project_title") or ""),
        "root_file": manifest.get("root_file"),
        "file_count": len(files),
        "total_bytes": total_bytes,
        "encrypted": encrypted,
        "cipher": cipher,
        "supported_decrypt": (not encrypted) or cipher == CIPHER_SCRYPT_CTR_HMAC,
    }


def _resolve_safe_dest(canonical_root: Path, rel_posix: str) -> Path:
    if not _is_safe_rel_path(rel_posix):
        raise BackupError(f"检测到不安全的归档路径: {rel_posix}")
    dest = (canonical_root / rel_posix).resolve()
    try:
        dest.relative_to(canonical_root)
    except ValueError as exc:
        raise BackupError(f"归档路径试图逃逸目标目录: {rel_posix}") from exc
    if dest == canonical_root:
        raise BackupError(f"无效的归档路径: {rel_posix}")
    return dest


def restore_archive(
    archive_path: Path,
    target_dir: Path,
    passphrase: str | None = None,
) -> dict[str, Any]:
    """Verify SHA-256 checksums and restore a ``.bcaz`` archive into ``target_dir``."""
    if not archive_path.is_file():
        raise BackupError(f"备份文件不存在: {archive_path}")
    target_dir.mkdir(parents=True, exist_ok=True)
    canonical_root = target_dir.resolve()

    with zipfile.ZipFile(archive_path, "r") as zf:
        manifest = _read_manifest_from_zip(zf)
        expected_hashes: dict[str, str] = {}
        for item in manifest.get("files") or []:
            if not isinstance(item, dict):
                continue
            rel = str(item.get("path") or "")
            sha = str(item.get("sha256") or "")
            if not _is_safe_rel_path(rel):
                raise BackupError(f"清单中包含不安全路径: {rel}")
            if sha:
                expected_hashes[rel] = sha.lower()

        enc = manifest.get("encryption")
        if isinstance(enc, dict):
            if PAYLOAD_NAME not in zf.namelist():
                raise BackupError(f"加密备份缺少 {PAYLOAD_NAME}")
            sealed = zf.read(PAYLOAD_NAME)
            inner_bytes = _open_payload(sealed, enc, (passphrase or "").strip())
            with zipfile.ZipFile(io.BytesIO(inner_bytes), "r") as inner_zf:
                restored_count = _extract_project_entries(inner_zf, canonical_root, expected_hashes)
        else:
            restored_count = _extract_project_entries(zf, canonical_root, expected_hashes)

    root_file = manifest.get("root_file")
    root_path: str | None = None
    if isinstance(root_file, str) and _is_safe_rel_path(root_file):
        candidate = _resolve_safe_dest(canonical_root, root_file)
        if candidate.is_file():
            root_path = str(candidate)
    if root_path is None:
        for fallback in ("index.bean", "main.beancount", "main.bean"):
            candidate = canonical_root / fallback
            if candidate.is_file():
                root_path = str(candidate)
                break

    return {
        "target_dir": str(canonical_root),
        "restored_count": restored_count,
        "root_file": root_file,
        "root_path": root_path,
        "project_title": str(manifest.get("project_title") or ""),
    }


def _extract_project_entries(
    zf: zipfile.ZipFile,
    canonical_root: Path,
    expected_hashes: dict[str, str],
) -> int:
    count = 0
    for info in zf.infolist():
        if info.is_dir():
            continue
        arcname = info.filename
        if not arcname.startswith(PROJECT_PREFIX):
            continue
        rel = arcname[len(PROJECT_PREFIX) :]
        dest = _resolve_safe_dest(canonical_root, rel)
        data = zf.read(info)
        expected = expected_hashes.get(rel)
        if expected:
            actual = _sha256_bytes(data)
            if actual != expected:
                raise BackupError(f"文件校验失败（SHA-256 不匹配）: {rel}")
        _atomic_write_bytes(dest, data)
        count += 1
    return count


def handle_request(req: dict[str, Any]) -> dict[str, Any]:
    """Uniform JSON RPC entry point for desktop ``--backup-cmd`` helper."""
    action = str(req.get("action") or "").strip()
    try:
        if action == "create":
            source_dir = Path(str(req.get("source_dir") or ""))
            output_path = Path(str(req.get("output_path") or ""))
            if not str(req.get("source_dir") or "").strip():
                raise BackupError("source_dir 不能为空")
            if not str(req.get("output_path") or "").strip():
                raise BackupError("output_path 不能为空")
            res = create_archive(
                source_dir,
                output_path,
                project_id=str(req.get("project_id") or "desktop-ledger"),
                project_title=str(req.get("project_title") or "Ledger"),
                root_file=req.get("root_file") or None,
                app_version=str(req.get("app_version") or "0.1.0"),
                engine_versions=req.get("engine_versions") or {},
                passphrase=req.get("passphrase") or None,
            )
            return {"ok": True, "data": res}

        if action == "inspect":
            archive_path = Path(str(req.get("archive_path") or ""))
            return {"ok": True, "data": inspect_archive(archive_path)}

        if action == "restore":
            archive_path = Path(str(req.get("archive_path") or ""))
            target_dir = Path(str(req.get("target_dir") or ""))
            if not str(req.get("target_dir") or "").strip():
                raise BackupError("target_dir 不能为空")
            res = restore_archive(
                archive_path,
                target_dir,
                passphrase=req.get("passphrase") or None,
            )
            return {"ok": True, "data": res}

        return {"ok": False, "error": f"未知操作: {action}"}
    except Exception as exc:  # noqa: BLE001
        return {"ok": False, "error": str(exc)}
