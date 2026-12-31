"""Windows DPAPI per-user secret storage for API keys and robot credentials.

Uses native Windows CryptProtectData / CryptUnprotectData via ctypes (no external dependencies).
Secrets are encrypted to the current Windows user account, stored under private/windows_data/
(gitignored), and NEVER exported in .mduck sync bundles or printed in logs.
"""
from __future__ import annotations

import base64
import ctypes
import hashlib
import hmac
import json
import os
from pathlib import Path
import secrets as py_secrets
import threading
import time
from typing import Any

if os.name == "nt":
    from ctypes import wintypes

    class _DATA_BLOB(ctypes.Structure):
        _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]

KEYED_PROVIDERS: tuple[str, ...] = (
    "openai",
    "gemini",
    "anthropic",
    "openrouter",
    "groq",
    "mistral",
    "local_lan",
)

ROBOT_SETUP_CODE_KEY = "robot_setup_code"
_POSIX_MAGIC = b"MDV1"


def _posix_vault_key() -> bytes:
    """Return or create a per-user 32-byte key (chmod 0600) for non-Windows hosts/CI."""
    cfg_root = Path(os.environ.get("XDG_CONFIG_HOME") or (Path.home() / ".config"))
    key_path = cfg_root / "microduck" / "vault.key"
    if key_path.is_file():
        raw = key_path.read_bytes().strip()
        if len(raw) == 64:
            try:
                return bytes.fromhex(raw.decode("ascii"))
            except Exception:
                pass
    key = py_secrets.token_bytes(32)
    key_path.parent.mkdir(parents=True, exist_ok=True)
    key_path.write_text(key.hex(), encoding="ascii")
    try:
        os.chmod(key_path, 0o600)
    except Exception:
        pass
    return key


def _posix_xor_stream(key: bytes, nonce: bytes, data: bytes) -> bytes:
    out = bytearray(len(data))
    counter = 0
    pos = 0
    while pos < len(data):
        block = hashlib.sha256(key + nonce + counter.to_bytes(4, "big")).digest()
        n = min(len(block), len(data) - pos)
        for i in range(n):
            out[pos + i] = data[pos + i] ^ block[i]
        pos += n
        counter += 1
    return bytes(out)


def _posix_protect(plaintext: bytes) -> bytes:
    key = _posix_vault_key()
    nonce = py_secrets.token_bytes(12)
    try:
        from cryptography.hazmat.primitives.ciphers.aead import ChaCha20Poly1305

        ct = ChaCha20Poly1305(key).encrypt(nonce, plaintext, _POSIX_MAGIC)
        return _POSIX_MAGIC + b"\x01" + nonce + ct
    except Exception:
        ct = _posix_xor_stream(key, nonce, plaintext)
        mac = hmac.new(key, _POSIX_MAGIC + b"\x02" + nonce + ct, hashlib.sha256).digest()
        return _POSIX_MAGIC + b"\x02" + nonce + mac + ct


def _posix_unprotect(ciphertext: bytes) -> bytes:
    if len(ciphertext) < 20 or not ciphertext.startswith(_POSIX_MAGIC):
        raise ValueError("Invalid POSIX secret vault header")
    key = _posix_vault_key()
    ver = ciphertext[4]
    nonce = ciphertext[5:17]
    body = ciphertext[17:]
    if ver == 1:
        from cryptography.hazmat.primitives.ciphers.aead import ChaCha20Poly1305

        return ChaCha20Poly1305(key).decrypt(nonce, body, _POSIX_MAGIC)
    if ver == 2:
        if len(body) < 32:
            raise ValueError("Truncated POSIX vault MAC")
        mac = body[:32]
        ct = body[32:]
        expected = hmac.new(key, _POSIX_MAGIC + b"\x02" + nonce + ct, hashlib.sha256).digest()
        if not hmac.compare_digest(mac, expected):
            raise ValueError("POSIX vault MAC mismatch")
        return _posix_xor_stream(key, nonce, ct)
    raise ValueError(f"Unsupported POSIX vault version: {ver}")


def _dpapi_protect(plaintext: bytes) -> bytes:
    if os.name != "nt":
        return _posix_protect(plaintext)
    crypt32 = ctypes.windll.crypt32
    kernel32 = ctypes.windll.kernel32
    buf = ctypes.create_string_buffer(plaintext, len(plaintext))
    in_blob = _DATA_BLOB(len(plaintext), buf)
    out_blob = _DATA_BLOB()
    if not crypt32.CryptProtectData(
        ctypes.byref(in_blob), "MicroduckSecrets", None, None, None, 0, ctypes.byref(out_blob)
    ):
        raise OSError("Windows DPAPI CryptProtectData failed")
    try:
        return ctypes.string_at(out_blob.pbData, out_blob.cbData)
    finally:
        kernel32.LocalFree(out_blob.pbData)


def _dpapi_unprotect(ciphertext: bytes) -> bytes:
    if os.name != "nt":
        return _posix_unprotect(ciphertext)
    crypt32 = ctypes.windll.crypt32
    kernel32 = ctypes.windll.kernel32
    buf = ctypes.create_string_buffer(ciphertext, len(ciphertext))
    in_blob = _DATA_BLOB(len(ciphertext), buf)
    out_blob = _DATA_BLOB()
    if not crypt32.CryptUnprotectData(
        ctypes.byref(in_blob), None, None, None, None, 0, ctypes.byref(out_blob)
    ):
        raise OSError("Windows DPAPI CryptUnprotectData failed")
    try:
        return ctypes.string_at(out_blob.pbData, out_blob.cbData)
    finally:
        kernel32.LocalFree(out_blob.pbData)


def mask_secret(value: str | None) -> str:
    if not value:
        return ""
    if len(value) <= 8:
        return "••••"
    return f"{value[:4]}…{value[-4:]}"


class WindowsSecretStore:
    def __init__(self, file_path: Path):
        self.file_path = Path(file_path)
        self.file_path.parent.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()
        self.last_quarantined_path: Path | None = None

    def _quarantine_corrupt_file(self) -> Path | None:
        if not self.file_path.is_file():
            return None
        ts = int(time.time() * 1000)
        corrupt_path = self.file_path.with_name(f"{self.file_path.name}.corrupt.{ts}")
        try:
            os.replace(self.file_path, corrupt_path)
            self.last_quarantined_path = corrupt_path
            return corrupt_path
        except Exception:
            return None

    def _load_all(self, *, quarantine_on_corrupt: bool = False) -> dict[str, str]:
        if not self.file_path.is_file():
            return {}
        try:
            raw = base64.b64decode(self.file_path.read_bytes(), validate=True)
            plain = _dpapi_unprotect(raw)
            data = json.loads(plain.decode("utf-8"))
            if not isinstance(data, dict):
                raise ValueError("DPAPI vault payload must be a JSON object")
            return {str(k): str(v) for k, v in data.items()}
        except Exception:
            if quarantine_on_corrupt:
                self._quarantine_corrupt_file()
            return {}

    def _save_all(self, data: dict[str, str]) -> None:
        plain = json.dumps(data, ensure_ascii=False).encode("utf-8")
        enc = _dpapi_protect(plain)
        payload = base64.b64encode(enc)
        self.file_path.parent.mkdir(parents=True, exist_ok=True)
        tmp_path = self.file_path.with_name(
            f"{self.file_path.name}.{os.getpid()}.{threading.get_ident()}.tmp"
        )
        try:
            tmp_path.write_bytes(payload)
            os.replace(tmp_path, self.file_path)
        finally:
            if tmp_path.exists():
                try:
                    tmp_path.unlink()
                except Exception:
                    pass

    def set_secret(self, key_name: str, value: str) -> None:
        with self._lock:
            data = self._load_all(quarantine_on_corrupt=True)
            clean = value.strip()
            if clean:
                data[key_name] = clean
            else:
                data.pop(key_name, None)
            self._save_all(data)

    def get_secret(self, key_name: str) -> str | None:
        with self._lock:
            return self._load_all(quarantine_on_corrupt=False).get(key_name)

    def delete_secret(self, key_name: str) -> None:
        with self._lock:
            self.set_secret(key_name, "")

    def status(self) -> dict[str, Any]:
        """Return configuration status and masked hints for all 7 keyed providers + robot setup code.

        Never returns any raw secret value.
        """
        with self._lock:
            data = self._load_all(quarantine_on_corrupt=False)
            out: dict[str, Any] = {}
            for prov in KEYED_PROVIDERS:
                val = data.get(f"{prov}_api_key")
                out[f"{prov}_configured"] = bool(val)
                out[f"{prov}_masked"] = mask_secret(val)
            out["robot_setup_code_configured"] = bool(data.get(ROBOT_SETUP_CODE_KEY))
            return out
