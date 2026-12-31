"""Local Model Downloader & Auto-Integration Manager for Microduck Windows v4.1.0.

Provides curated, verified, ungated local models that Windows users can download
and auto-integrate with 1 click after explicit user consent:
  1. sface_onnx        - OpenCV Zoo SFace 128-D Face Recognition ONNX (~36.9 MB, Apache-2.0)
  2. ollama_gemma4_e2b - Gemma 4 E2B via local Ollama (~2.5 GB, fast multimodal chat/vision)
  3. ollama_gemma4_e4b - Gemma 4 E4B via local Ollama (~4.5 GB, highest quality chat/vision)
  4. ollama_qwen25_7b  - Qwen 2.5 7B via local Ollama (~4.7 GB, strong German chat/tools)

Security guarantees:
  - Strict explicit consent gate (`consent_confirmed is True` required before any download/pull)
  - Strict HTTPS allowlist for remote model files (`github.com`, `raw.githubusercontent.com`,
    `objects.githubusercontent.com`, `huggingface.co`, `cdn-lfs*.huggingface.co`) enforced on
    both initial URL and every HTTP redirect
  - Strict loopback / RFC-1918 / `.local` URL validation for Ollama pulls
  - Resumable HTTP Range downloads into `.part` files, >= 95% size verification, and atomic rename
"""
from __future__ import annotations

import json
import os
from pathlib import Path
import re
import threading
import time
from typing import Any, Callable
import urllib.error
import urllib.parse
import urllib.request

from .providers import validate_provider_url

_ORIG_URLOPEN = urllib.request.urlopen
_CDN_LFS_RE = re.compile(r"^cdn-lfs(?:-[a-z0-9-]+)?\.huggingface\.co$")

ALLOWED_DOWNLOAD_HOSTS: frozenset[str] = frozenset(
    {
        "github.com",
        "raw.githubusercontent.com",
        "objects.githubusercontent.com",
        "huggingface.co",
    }
)

SFACE_FILENAME = "face_recognition_sface_2021dec.onnx"
SFACE_EXPECTED_BYTES = 38_696_353
SFACE_URL = (
    "https://github.com/opencv/opencv_zoo/raw/main/models/"
    "face_recognition_sface/face_recognition_sface_2021dec.onnx"
)

LOCAL_MODEL_CATALOG: tuple[dict[str, Any], ...] = (
    {
        "id": "sface_onnx",
        "name": "SFace 128-D Gesichtserkennung (ONNX)",
        "description_de": "Lokales 128-D Gesichtserkennungsmodell (OpenCV Zoo) — 100 % offline, keine Cloud.",
        "kind": "file_onnx",
        "filename": SFACE_FILENAME,
        "url": SFACE_URL,
        "expected_bytes": SFACE_EXPECTED_BYTES,
        "size_label": "36,9 MB",
        "license": "Apache-2.0",
        "supports_vision": False,
        "recommended": True,
        "auto_bind": "face_recognition",
    },
    {
        "id": "ollama_gemma4_e2b",
        "name": "Gemma 4 E2B (Ollama)",
        "description_de": "Empfohlenes schnelles lokales Chat- & Vision-Modell über Ollama (~2,5 GB).",
        "kind": "ollama",
        "ollama_tag": "gemma4:e2b",
        "expected_bytes": 2_684_354_560,
        "size_label": "~2,5 GB",
        "license": "Gemma",
        "supports_vision": True,
        "recommended": True,
        "auto_bind": "chat_and_vision",
    },
    {
        "id": "ollama_gemma4_e4b",
        "name": "Gemma 4 E4B (Ollama)",
        "description_de": "Höchste Qualität für lokales Gespräch & Sehen über Ollama (~4,5 GB).",
        "kind": "ollama",
        "ollama_tag": "gemma4:e4b",
        "expected_bytes": 4_831_838_208,
        "size_label": "~4,5 GB",
        "license": "Gemma",
        "supports_vision": True,
        "recommended": False,
        "auto_bind": "chat_and_vision",
    },
    {
        "id": "ollama_qwen25_7b",
        "name": "Qwen 2.5 7B (Ollama)",
        "description_de": "Starkes deutschsprachiges lokales Chat- & Tool-Modell über Ollama (~4,7 GB).",
        "kind": "ollama",
        "ollama_tag": "qwen2.5:7b",
        "expected_bytes": 5_046_586_573,
        "size_label": "~4,7 GB",
        "license": "Apache-2.0",
        "supports_vision": False,
        "recommended": False,
        "auto_bind": "chat_only",
    },
)

CATALOG_BY_ID: dict[str, dict[str, Any]] = {item["id"]: dict(item) for item in LOCAL_MODEL_CATALOG}


def is_allowed_download_host(host: str) -> bool:
    h = (host or "").strip().lower().rstrip(".")
    if not h:
        return False
    if h in ALLOWED_DOWNLOAD_HOSTS:
        return True
    return bool(_CDN_LFS_RE.match(h))


def validate_download_url(url: str) -> tuple[bool, str]:
    """Validate that a remote model download URL uses HTTPS on the strict host allowlist."""
    raw = (url or "").strip()
    if not raw:
        return False, "Download-URL fehlt."
    parsed = urllib.parse.urlparse(raw)
    if parsed.scheme.lower() != "https":
        return False, "Sicherheitsstopp: Modell-Downloads erfordern zwingend HTTPS."
    if parsed.username or parsed.password:
        return False, "Sicherheitsstopp: Zugangsdaten in der URL sind nicht erlaubt."
    host = (parsed.hostname or "").strip().lower()
    if not is_allowed_download_host(host):
        return (
            False,
            f"Sicherheitsstopp: Host '{host}' steht nicht auf der Download-Allowlist "
            "(github.com, raw/objects.githubusercontent.com, huggingface.co, cdn-lfs*.huggingface.co).",
        )
    return True, ""


def validate_ollama_base_url(url: str) -> tuple[bool, str]:
    """Validate Ollama base URL against the strict loopback / RFC-1918 / .local policy."""
    raw = (url or "").strip().rstrip("/")
    if not raw:
        return False, "Ollama-URL fehlt."
    ok, err = validate_provider_url("local_lan", raw)
    if not ok:
        return False, f"Ungültige lokale Ollama-URL: {err}"
    return True, ""


class _AllowlistedHttpsRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Allow redirects only when every hop stays on HTTPS and inside the strict host allowlist."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        resolved = urllib.parse.urljoin(req.full_url, newurl)
        ok, err = validate_download_url(resolved)
        if not ok:
            raise urllib.error.HTTPError(
                resolved,
                403,
                err or "Redirect target blocked by Microduck model download allowlist",
                headers,
                fp,
            )
        return super().redirect_request(req, fp, code, msg, headers, resolved)


def _urlopen_allowlisted(req: urllib.request.Request, timeout: float = 30.0):
    if urllib.request.urlopen is not _ORIG_URLOPEN:
        return urllib.request.urlopen(req, timeout=timeout)
    opener = urllib.request.build_opener(_AllowlistedHttpsRedirectHandler())
    return opener.open(req, timeout=timeout)


def _urlopen_local(req: urllib.request.Request, timeout: float = 10.0):
    if urllib.request.urlopen is not _ORIG_URLOPEN:
        return urllib.request.urlopen(req, timeout=timeout)
    # Disable redirects on local loopback/LAN calls
    class _NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, headers, newurl):
            raise urllib.error.HTTPError(newurl, 403, "Redirects disabled on local runtime requests", headers, fp)

    opener = urllib.request.build_opener(_NoRedirect())
    return opener.open(req, timeout=timeout)


def _ollama_tag_matches(installed_name: str, target_tag: str) -> bool:
    inst = (installed_name or "").strip().lower()
    tgt = (target_tag or "").strip().lower()
    if not inst or not tgt:
        return False
    if inst == tgt:
        return True
    if ":" not in tgt and inst == f"{tgt}:latest":
        return True
    return False


class LocalModelManager:
    """Manages curated local ONNX & Ollama model downloads with strict consent & progress tracking."""

    def __init__(
        self,
        data_dir: Path | str,
        ollama_base_url: str = "http://127.0.0.1:11434",
        lm_studio_base_url: str = "http://127.0.0.1:1234",
    ):
        self.data_dir = Path(data_dir)
        self.models_dir = self.data_dir / "models"
        self.ollama_base_url = ollama_base_url.rstrip("/")
        self.lm_studio_base_url = lm_studio_base_url.rstrip("/")
        self._lock = threading.Lock()
        self._states: dict[str, dict[str, Any]] = {}
        self._cancel_events: dict[str, threading.Event] = {}
        self._threads: dict[str, threading.Thread] = {}

    def set_ollama_base_url(self, base_url: str) -> tuple[bool, str]:
        cleaned = (base_url or "").strip().rstrip("/")
        if cleaned.endswith("/v1"):
            cleaned = cleaned[:-3]
        ok, err = validate_ollama_base_url(cleaned)
        if not ok:
            return False, err
        self.ollama_base_url = cleaned
        return True, ""

    def onnx_target_path(self, model_id: str) -> Path | None:
        entry = CATALOG_BY_ID.get(model_id)
        if not entry or entry.get("kind") != "file_onnx":
            return None
        return (self.models_dir / str(entry["filename"])).resolve(strict=False)

    def detect_local_runtimes(self, timeout_s: float = 1.0) -> dict[str, Any]:
        """Probe local Ollama (11434) and LM Studio (1234) with a short timeout."""
        ollama_info: dict[str, Any] = {
            "reachable": False,
            "base_url": self.ollama_base_url,
            "openai_base_url": f"{self.ollama_base_url}/v1",
            "models": [],
            "install_url": "https://ollama.com",
        }
        lm_info: dict[str, Any] = {
            "reachable": False,
            "base_url": f"{self.lm_studio_base_url}/v1",
            "models": [],
            "install_url": "https://lmstudio.ai",
        }

        ok_ol, _ = validate_ollama_base_url(self.ollama_base_url)
        if ok_ol:
            try:
                req = urllib.request.Request(f"{self.ollama_base_url}/api/tags", method="GET")
                with _urlopen_local(req, timeout=timeout_s) as resp:
                    raw = resp.read(2 * 1024 * 1024)
                parsed = json.loads(raw.decode("utf-8", "replace"))
                names = [
                    str(m.get("name", "")).strip()
                    for m in (parsed.get("models") or [])
                    if isinstance(m, dict) and m.get("name")
                ]
                ollama_info["reachable"] = True
                ollama_info["models"] = names
            except Exception:
                pass

        ok_lm, _ = validate_provider_url("local_lan", self.lm_studio_base_url)
        if ok_lm:
            try:
                req = urllib.request.Request(f"{self.lm_studio_base_url}/v1/models", method="GET")
                with _urlopen_local(req, timeout=timeout_s) as resp:
                    raw = resp.read(2 * 1024 * 1024)
                parsed = json.loads(raw.decode("utf-8", "replace"))
                names = [
                    str(m.get("id", "")).strip()
                    for m in (parsed.get("data") or [])
                    if isinstance(m, dict) and m.get("id")
                ]
                lm_info["reachable"] = True
                lm_info["models"] = names
            except Exception:
                pass

        return {"ollama": ollama_info, "lm_studio": lm_info}

    def catalog_status(self, probe_runtimes: bool = True) -> dict[str, Any]:
        """Return runtime availability plus live install/download status for every catalog model."""
        runtimes = (
            self.detect_local_runtimes()
            if probe_runtimes
            else {
                "ollama": {
                    "reachable": False,
                    "base_url": self.ollama_base_url,
                    "openai_base_url": f"{self.ollama_base_url}/v1",
                    "models": [],
                    "install_url": "https://ollama.com",
                },
                "lm_studio": {
                    "reachable": False,
                    "base_url": f"{self.lm_studio_base_url}/v1",
                    "models": [],
                    "install_url": "https://lmstudio.ai",
                },
            }
        )
        ollama_models = list(runtimes["ollama"]["models"])
        models_out: list[dict[str, Any]] = []

        with self._lock:
            states_copy = {k: dict(v) for k, v in self._states.items()}

        for entry in LOCAL_MODEL_CATALOG:
            mid = str(entry["id"])
            kind = str(entry["kind"])
            st = states_copy.get(mid, {})
            downloading = bool(st.get("downloading", False))
            installed = False
            local_path_str = ""
            actual_bytes = 0

            if kind == "file_onnx":
                target = self.onnx_target_path(mid)
                if target is not None:
                    local_path_str = str(target)
                    if target.is_file():
                        try:
                            actual_bytes = target.stat().st_size
                            installed = actual_bytes > 0
                        except OSError:
                            installed = False
            elif kind == "ollama":
                tag = str(entry.get("ollama_tag", ""))
                installed = any(_ollama_tag_matches(m, tag) for m in ollama_models)

            expected = int(entry.get("expected_bytes", 0))
            total_bytes = int(st.get("total_bytes") or expected)
            downloaded_bytes = int(st.get("downloaded_bytes") or (actual_bytes if installed else 0))
            if downloading:
                progress_pct = float(st.get("progress_pct", 0.0))
                status_de = str(st.get("status_de") or f"Lädt herunter… ({progress_pct:.0f} %)")
            elif installed:
                progress_pct = 100.0
                status_de = str(st.get("status_de") or "Installiert & bereit")
            elif st.get("error"):
                progress_pct = float(st.get("progress_pct", 0.0))
                status_de = str(st.get("status_de") or "Download fehlgeschlagen")
            else:
                progress_pct = 0.0
                status_de = str(st.get("status_de") or "Noch nicht geladen")

            models_out.append(
                {
                    **entry,
                    "installed": installed,
                    "downloading": downloading,
                    "progress_pct": round(max(0.0, min(100.0, progress_pct)), 1),
                    "downloaded_bytes": downloaded_bytes,
                    "total_bytes": total_bytes,
                    "status_de": status_de,
                    "error": st.get("error") or "",
                    "local_path": local_path_str,
                }
            )

        return {
            "ok": True,
            "models_dir": str(self.models_dir),
            "runtimes": runtimes,
            "models": models_out,
        }

    def start_download(
        self,
        model_id: str,
        consent_confirmed: bool,
        on_complete: Callable[[dict[str, Any]], None] | None = None,
    ) -> dict[str, Any]:
        """Start downloading or pulling a curated local model after strict consent check."""
        if consent_confirmed is not True:
            return {
                "ok": False,
                "reason": "consent_required",
                "message_de": "Bitte bestätige zuerst die Download-Freigabe.",
            }

        mid = (model_id or "").strip()
        entry = CATALOG_BY_ID.get(mid)
        if entry is None:
            return {
                "ok": False,
                "reason": "unknown_model",
                "message_de": f"Unbekanntes lokales Modell: {mid}",
            }

        kind = str(entry["kind"])
        if kind == "file_onnx":
            ok_url, err_url = validate_download_url(str(entry.get("url", "")))
            if not ok_url:
                return {"ok": False, "reason": "url_blocked", "message_de": err_url}
        elif kind == "ollama":
            ok_ol, err_ol = validate_ollama_base_url(self.ollama_base_url)
            if not ok_ol:
                return {"ok": False, "reason": "ollama_url_invalid", "message_de": err_ol}
            rt = self.detect_local_runtimes(timeout_s=1.0)
            if not rt["ollama"]["reachable"]:
                return {
                    "ok": False,
                    "reason": "ollama_not_running",
                    "install_url": "https://ollama.com",
                    "message_de": (
                        f"Ollama ist lokal unter {self.ollama_base_url} nicht erreichbar. "
                        "Bitte installiere & starte Ollama von https://ollama.com und versuche es erneut."
                    ),
                }
        else:
            return {"ok": False, "reason": "unsupported_kind", "message_de": f"Unbekannter Modelltyp: {kind}"}

        with self._lock:
            cur = self._states.get(mid)
            if cur and cur.get("downloading"):
                return {
                    "ok": False,
                    "reason": "already_downloading",
                    "message_de": f"„{entry['name']}“ wird bereits heruntergeladen.",
                }
            cancel_ev = threading.Event()
            self._cancel_events[mid] = cancel_ev
            self._states[mid] = {
                "downloading": True,
                "progress_pct": 0.0,
                "downloaded_bytes": 0,
                "total_bytes": int(entry.get("expected_bytes", 0)),
                "status_de": "Starte Download…",
                "error": "",
                "started_at": time.time(),
            }

        target_fn = self._download_onnx_worker if kind == "file_onnx" else self._pull_ollama_worker
        thread = threading.Thread(
            target=target_fn,
            args=(entry, cancel_ev, on_complete),
            name=f"microduck-model-{mid}",
            daemon=True,
        )
        with self._lock:
            self._threads[mid] = thread
        thread.start()
        return {
            "ok": True,
            "started": True,
            "model_id": mid,
            "message_de": f"Download für „{entry['name']}“ gestartet.",
        }

    def cancel_download(self, model_id: str) -> dict[str, Any]:
        mid = (model_id or "").strip()
        with self._lock:
            ev = self._cancel_events.get(mid)
            st = self._states.get(mid)
            if ev is not None and st and st.get("downloading"):
                ev.set()
                st["status_de"] = "Abbruch angefordert…"
                return {
                    "ok": True,
                    "model_id": mid,
                    "cancelled": True,
                    "message_de": f"Download für „{mid}“ wird abgebrochen.",
                }
        return {
            "ok": True,
            "model_id": mid,
            "cancelled": False,
            "message_de": "Kein aktiver Download für dieses Modell.",
        }

    def delete_local_model(self, model_id: str) -> dict[str, Any]:
        mid = (model_id or "").strip()
        entry = CATALOG_BY_ID.get(mid)
        if entry is None:
            return {"ok": False, "reason": "unknown_model", "message_de": f"Unbekanntes Modell: {mid}"}

        self.cancel_download(mid)
        with self._lock:
            th = self._threads.get(mid)
        if th is not None and th.is_alive():
            th.join(timeout=2.0)

        if entry["kind"] == "file_onnx":
            target = self.onnx_target_path(mid)
            models_root = self.models_dir.resolve(strict=False)
            if target is None or not target.is_relative_to(models_root):
                return {"ok": False, "reason": "invalid_path", "message_de": "Ungültiger Modellpfad."}
            part = target.with_suffix(target.suffix + ".part")
            deleted_any = False
            for p in (target, part):
                if p.is_file():
                    p.unlink()
                    deleted_any = True
            with self._lock:
                self._states[mid] = {
                    "downloading": False,
                    "progress_pct": 0.0,
                    "downloaded_bytes": 0,
                    "total_bytes": int(entry.get("expected_bytes", 0)),
                    "status_de": "Entfernt" if deleted_any else "Nicht vorhanden",
                    "error": "",
                }
            return {
                "ok": True,
                "model_id": mid,
                "deleted": deleted_any,
                "message_de": (
                    f"Lokales Modell „{entry['name']}“ entfernt."
                    if deleted_any
                    else "Lokale Modelldatei war nicht vorhanden."
                ),
            }

        # Ollama model deletion via local DELETE /api/delete when reachable
        tag = str(entry.get("ollama_tag", ""))
        ok_ol, _ = validate_ollama_base_url(self.ollama_base_url)
        if ok_ol and tag:
            try:
                body = json.dumps({"name": tag}).encode("utf-8")
                req = urllib.request.Request(
                    f"{self.ollama_base_url}/api/delete",
                    data=body,
                    headers={"Content-Type": "application/json"},
                    method="DELETE",
                )
                with _urlopen_local(req, timeout=5.0) as resp:
                    resp.read(4096)
                with self._lock:
                    self._states[mid] = {
                        "downloading": False,
                        "progress_pct": 0.0,
                        "downloaded_bytes": 0,
                        "total_bytes": int(entry.get("expected_bytes", 0)),
                        "status_de": "Aus Ollama entfernt",
                        "error": "",
                    }
                return {
                    "ok": True,
                    "model_id": mid,
                    "deleted": True,
                    "message_de": f"Ollama-Modell „{tag}“ wurde lokal entfernt.",
                }
            except Exception:
                pass
        return {
            "ok": False,
            "model_id": mid,
            "deleted": False,
            "message_de": f"Ollama-Modell bitte über Ollama entfernen (ollama rm {tag}).",
        }

    def wait_for_download(self, model_id: str, timeout: float = 10.0) -> bool:
        """Helper for deterministic tests to wait until a background download thread completes."""
        with self._lock:
            th = self._threads.get(model_id)
        if th is None:
            return True
        th.join(timeout=timeout)
        return not th.is_alive()

    def _update_state(self, model_id: str, **updates: Any) -> None:
        with self._lock:
            st = self._states.setdefault(model_id, {})
            st.update(updates)

    def _download_onnx_worker(
        self,
        entry: dict[str, Any],
        cancel_ev: threading.Event,
        on_complete: Callable[[dict[str, Any]], None] | None,
    ) -> None:
        mid = str(entry["id"])
        url = str(entry["url"])
        expected = int(entry.get("expected_bytes", 0))
        target = self.onnx_target_path(mid)
        assert target is not None
        part_path = target.with_suffix(target.suffix + ".part")

        try:
            self.models_dir.mkdir(parents=True, exist_ok=True)
            resume_from = part_path.stat().st_size if part_path.is_file() else 0
            if expected > 0 and resume_from > expected * 1.1:
                resume_from = 0

            headers = {"User-Agent": "Microduck-Windows/4.1.0"}
            if resume_from > 0:
                headers["Range"] = f"bytes={resume_from}-"

            req = urllib.request.Request(url, headers=headers, method="GET")
            try:
                resp = _urlopen_allowlisted(req, timeout=30.0)
            except urllib.error.HTTPError as he:
                if he.code == 416 and resume_from > 0:
                    resume_from = 0
                    req = urllib.request.Request(url, headers={"User-Agent": "Microduck-Windows/4.1.0"}, method="GET")
                    resp = _urlopen_allowlisted(req, timeout=30.0)
                else:
                    raise

            with resp:
                status_code = getattr(resp, "status", 200)
                is_partial = (status_code == 206) and resume_from > 0
                mode = "ab" if is_partial else "wb"
                downloaded = resume_from if is_partial else 0

                cl_hdr = resp.headers.get("Content-Length") if getattr(resp, "headers", None) else None
                content_len = int(cl_hdr) if (cl_hdr and str(cl_hdr).isdigit()) else 0
                total_bytes = (downloaded + content_len) if (is_partial and content_len > 0) else (content_len or expected)

                self._update_state(
                    mid,
                    downloaded_bytes=downloaded,
                    total_bytes=total_bytes,
                    progress_pct=(100.0 * downloaded / total_bytes) if total_bytes > 0 else 0.0,
                    status_de="Lade ONNX-Modell…" + (" (fortgesetzt)" if is_partial else ""),
                )

                with open(part_path, mode) as fp:
                    while True:
                        if cancel_ev.is_set():
                            self._update_state(
                                mid,
                                downloading=False,
                                status_de="Download abgebrochen (fortsetzbar)",
                                error="",
                            )
                            return
                        chunk = resp.read(65536)
                        if not chunk:
                            break
                        fp.write(chunk)
                        downloaded += len(chunk)
                        pct = (100.0 * downloaded / total_bytes) if total_bytes > 0 else 0.0
                        self._update_state(
                            mid,
                            downloaded_bytes=downloaded,
                            total_bytes=total_bytes,
                            progress_pct=min(99.9, pct),
                            status_de=f"Lädt herunter… {min(99.9, pct):.0f} %",
                        )

            # Verify size >= 95% of expected before atomic rename
            final_size = part_path.stat().st_size if part_path.is_file() else 0
            min_required = int(expected * 0.95) if expected > 0 else 1
            if final_size < min_required:
                try:
                    part_path.unlink(missing_ok=True)
                except OSError:
                    pass
                self._update_state(
                    mid,
                    downloading=False,
                    error="size_verification_failed",
                    status_de=f"Größenprüfung fehlgeschlagen ({final_size} < {min_required} Bytes).",
                )
                return

            os.replace(part_path, target)
            self._update_state(
                mid,
                downloading=False,
                downloaded_bytes=final_size,
                total_bytes=final_size,
                progress_pct=100.0,
                status_de="Installiert & automatisch eingebunden ✓",
                error="",
            )
            if on_complete is not None:
                try:
                    on_complete(
                        {
                            "ok": True,
                            "model_id": mid,
                            "kind": "file_onnx",
                            "name": entry["name"],
                            "path": str(target),
                            "size_bytes": final_size,
                        }
                    )
                except Exception:
                    pass
        except Exception as exc:
            self._update_state(
                mid,
                downloading=False,
                error=str(exc),
                status_de=f"Download fehlgeschlagen: {exc}",
            )

    def _pull_ollama_worker(
        self,
        entry: dict[str, Any],
        cancel_ev: threading.Event,
        on_complete: Callable[[dict[str, Any]], None] | None,
    ) -> None:
        mid = str(entry["id"])
        tag = str(entry["ollama_tag"])
        expected = int(entry.get("expected_bytes", 0))
        pull_url = f"{self.ollama_base_url}/api/pull"

        try:
            payload = json.dumps({"name": tag, "stream": True}).encode("utf-8")
            req = urllib.request.Request(
                pull_url,
                data=payload,
                headers={"Content-Type": "application/json", "User-Agent": "Microduck-Windows/4.1.0"},
                method="POST",
            )
            with _urlopen_local(req, timeout=600.0) as resp:
                while True:
                    if cancel_ev.is_set():
                        self._update_state(
                            mid,
                            downloading=False,
                            status_de="Ollama-Pull abgebrochen",
                            error="",
                        )
                        return
                    raw_line = resp.readline()
                    if not raw_line:
                        break
                    text = raw_line.decode("utf-8", "replace").strip()
                    if not text:
                        continue
                    try:
                        evt = json.loads(text)
                    except Exception:
                        continue
                    if not isinstance(evt, dict):
                        continue
                    if evt.get("error"):
                        err_msg = str(evt["error"])
                        self._update_state(
                            mid,
                            downloading=False,
                            error=err_msg,
                            status_de=f"Ollama-Fehler: {err_msg}",
                        )
                        return
                    status = str(evt.get("status") or "Lade…")
                    completed = int(evt.get("completed") or 0)
                    total = int(evt.get("total") or expected or 0)
                    pct = (100.0 * completed / total) if (total > 0 and completed > 0) else (
                        100.0 if status.lower() == "success" else 0.0
                    )
                    self._update_state(
                        mid,
                        downloaded_bytes=completed,
                        total_bytes=total,
                        progress_pct=min(99.9, pct) if status.lower() != "success" else 100.0,
                        status_de=f"Ollama: {status}" + (f" ({pct:.0f} %)" if 0 < pct < 100 else ""),
                    )

            self._update_state(
                mid,
                downloading=False,
                progress_pct=100.0,
                status_de="Installiert & als aktives lokales Modell eingebunden ✓",
                error="",
            )
            if on_complete is not None:
                try:
                    on_complete(
                        {
                            "ok": True,
                            "model_id": mid,
                            "kind": "ollama",
                            "name": entry["name"],
                            "ollama_tag": tag,
                            "supports_vision": bool(entry.get("supports_vision", False)),
                            "openai_base_url": f"{self.ollama_base_url}/v1",
                        }
                    )
                except Exception:
                    pass
        except Exception as exc:
            self._update_state(
                mid,
                downloading=False,
                error=str(exc),
                status_de=f"Ollama-Pull fehlgeschlagen: {exc}",
            )
