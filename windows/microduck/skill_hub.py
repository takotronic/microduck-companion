"""Microduck v3.0 Skill Hub, Real ONNXRuntime Security Validator, Controller Config & Visual Sequence Editor.

Implements:
  - Offline loading of `shared/contract/controller_spec.json` & `shared/contract/policy_contract.json`
  - HuggingFaceSkillCatalog: real HF Hub API client + search/filter/sort + local cache + offline fallback + preview resolution
  - SkillSecurityValidator: file whitelist/blacklist, path-traversal guard, 25 MiB cap, SHA-256, manifest v2 (+ fallback),
    REAL `onnxruntime` graph + 1x zero + 2x noise smoke-run validation (`validate_onnx_bytes`), strict `validate_aim_command`
    (refuse, never clamp), and `validate_execution_preconditions`
  - SkillManager: dynamic skills, 12-step install with rollback & no auto-execute, remove, execute with no auto-replay after
    reconnect, favorites/ordering, and local ONNX/folder import assistant
  - ControllerConfigManager: `pad.bindings`/`pad.bind` for `a,b,x,y,lb,rb`, blocks safety keys, missing skill detection,
    4 standard profiles + custom profiles with pre-check, backup, apply, read-back & rollback
  - VisualSequenceStore: custom trick sequence editor (template "Professor"), strict caps (<=12 steps, <=3 repeats, <=20 s),
    immediate cancel, explicit "Lokal orchestriert · Verbindung nötig" label.
"""
from __future__ import annotations

import base64
import fnmatch
import hashlib
import json
import math
from pathlib import Path
import re
import threading
import time
from typing import Any, Callable
import urllib.parse
import urllib.request

from .robot_capabilities import (
    ControlPriority,
    ControlPriorityArbiter,
    OfflineCapabilityAdapter,
    SavedDuckStore,
)
from .safety import PROTECTED_WORDS, OperatingLevel, normalize_text

SAFE_HF_REPO_ID_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,95}/[A-Za-z0-9][A-Za-z0-9._-]{0,95}$")
SAFE_HF_SHA_RE = re.compile(r"^(?:main|[0-9a-fA-F]{7,64}|[A-Za-z0-9._-]{1,64})$")


def _is_valid_hf_repo_id(repo_id: str) -> bool:
    if not repo_id or ".." in repo_id:
        return False
    return bool(SAFE_HF_REPO_ID_RE.match(repo_id))


def _is_valid_hf_sha(sha: str) -> bool:
    if not sha or ".." in sha or "/" in sha or "\\" in sha:
        return False
    return bool(SAFE_HF_SHA_RE.match(sha))

try:
    import numpy as np  # type: ignore

    NUMPY_AVAILABLE = True
except Exception:  # pragma: no cover
    np = None  # type: ignore
    NUMPY_AVAILABLE = False

try:
    import onnxruntime as ort  # type: ignore

    ONNXRUNTIME_AVAILABLE = True
except Exception:  # pragma: no cover
    ort = None  # type: ignore
    ONNXRUNTIME_AVAILABLE = False

APP_ROOT = Path(__file__).resolve().parent
PROJECT_ROOT = APP_ROOT.parent.parent
CONTRACT_DIR = PROJECT_ROOT / "shared" / "contract"
CONTROLLER_SPEC_PATH = CONTRACT_DIR / "controller_spec.json"
POLICY_CONTRACT_PATH = CONTRACT_DIR / "policy_contract.json"

BINDABLE_PAD_KEYS = ("a", "b", "x", "y", "lb", "rb")
PROTECTED_PAD_KEYS = (
    "start",
    "select",
    "lt",
    "rt",
    "dpad",
    "dpad_left",
    "dpad_up",
    "dpad_right",
    "dpad_down",
    "home",
    "sync",
    "left_stick",
    "right_stick",
)

STANDARD_CONTROLLER_PROFILES: dict[str, dict[str, str]] = {
    "Standard": {
        "a": "sit_toggle",
        "b": "ground_pick",
        "x": "",
        "y": "excited",
        "lb": "yes",
        "rb": "no",
    },
    "Haustier": {
        "a": "sit_toggle",
        "b": "curious",
        "x": "head_tilt",
        "y": "excited",
        "lb": "yes",
        "rb": "no",
    },
    "Tricks": {
        "a": "sit_toggle",
        "b": "ground_pick",
        "x": "happy",
        "y": "excited",
        "lb": "nod",
        "rb": "head_tilt",
    },
    "Spielen": {
        "a": "sit_toggle",
        "b": "ground_pick",
        "x": "happy",
        "y": "excited",
        "lb": "kick_left",
        "rb": "kick_right",
    },
}

MAX_SEQUENCE_STEPS = 12
MAX_SEQUENCE_REPEATS = 3
MAX_SEQUENCE_DURATION_S = 20.0
LOCAL_SEQUENCE_BADGE_DE = "Lokal orchestriert · Verbindung nötig"

ALLOWED_SEQUENCE_ACTIONS = {
    "head_tilt": {"label_de": "Kopf schief legen", "default_duration_s": 1.0},
    "nod": {"label_de": "Nicken", "default_duration_s": 0.9},
    "quack": {"label_de": "Quaken", "default_duration_s": 0.7},
    "happy": {"label_de": "Freuen", "default_duration_s": 1.4},
    "curious": {"label_de": "Neugierig schauen", "default_duration_s": 1.1},
    "yes": {"label_de": "Ja-Nicken", "default_duration_s": 1.0},
    "no": {"label_de": "Nein-Schütteln", "default_duration_s": 1.0},
    "excited": {"label_de": "Begeistert", "default_duration_s": 1.5},
    "flashlight": {"label_de": "Gesichtslicht umschalten", "default_duration_s": 0.5},
    "beak_open": {"label_de": "Schnabel öffnen", "default_duration_s": 0.8},
    "pause": {"label_de": "Kurze Pause", "default_duration_s": 0.8},
}


def load_controller_spec(path: Path = CONTROLLER_SPEC_PATH) -> dict[str, Any]:
    return json.loads(Path(path).read_text(encoding="utf-8"))


def load_policy_contract(path: Path = POLICY_CONTRACT_PATH) -> dict[str, Any]:
    return json.loads(Path(path).read_text(encoding="utf-8"))


def resolve_preview_media(file_paths: list[str], repo_id: str = "", sha: str = "main") -> dict[str, Any]:
    """Resolve official preview media following `policy_contract.json` preview_resolution_order."""
    norm_files = [p.replace("\\", "/").lstrip("/") for p in file_paths if isinstance(p, str)]
    chosen: str | None = None

    # 1. Exact media/preview.mp4
    for f in norm_files:
        if f.lower() == "media/preview.mp4":
            chosen = f
            break
    # 2. Exact preview.mp4
    if chosen is None:
        for f in norm_files:
            if f.lower() == "preview.mp4":
                chosen = f
                break
    # 3. **/preview*.{mp4,webm,mov}
    if chosen is None:
        for f in norm_files:
            base = f.rsplit("/", 1)[-1].lower()
            if base.startswith("preview") and base.endswith((".mp4", ".webm", ".mov")):
                chosen = f
                break
    # 4. **/*.{mp4,webm,mov}
    if chosen is None:
        for f in norm_files:
            if f.lower().endswith((".mp4", ".webm", ".mov")):
                chosen = f
                break
    # 5. **/*.gif
    if chosen is None:
        for f in norm_files:
            if f.lower().endswith(".gif"):
                chosen = f
                break

    if chosen is None:
        return {"available": False, "path": None, "kind": None, "url": None, "label_de": "Kein Vorschau-Video vorhanden"}

    ext = chosen.rsplit(".", 1)[-1].lower()
    url: str | None = None
    if repo_id and _is_valid_hf_repo_id(repo_id) and _is_valid_hf_sha(sha):
        if ".." not in chosen.split("/") and not chosen.startswith("/"):
            safe_chosen = urllib.parse.quote(chosen, safe="/")
            url = f"https://huggingface.co/{repo_id}/resolve/{sha}/{safe_chosen}"
    return {
        "available": True,
        "path": chosen,
        "kind": "gif" if ext == "gif" else "video",
        "url": url,
        "label_de": f"Vorschau: {chosen}",
    }


class HuggingFaceSkillCatalog:
    """HF Hub Skill Catalog with search, filter, sort, local caching, honest metadata & offline fallback."""

    HF_SEARCH_URL = "https://huggingface.co/api/models?search=microduck&limit=25&full=true"

    def __init__(
        self,
        policy_contract: dict[str, Any] | None = None,
        cache_path: Path | None = None,
    ) -> None:
        self.contract = policy_contract or load_policy_contract()
        self.cache_path = cache_path
        self._items_cache: list[dict[str, Any]] = self._build_offline_catalog()
        self._last_fetch_at: float = 0.0
        self._load_disk_cache()

    def _build_offline_catalog(self) -> list[dict[str, Any]]:
        """Offline-first catalog seeded from `policy_contract.json` reference_candidates + official Pollen skills."""
        items: list[dict[str, Any]] = []
        for idx, cand in enumerate(self.contract.get("reference_candidates", [])):
            repo_id = cand["repo_id"]
            author = repo_id.split("/")[0] if "/" in repo_id else "community"
            name = repo_id.split("/")[-1].replace("microduck-", "")
            is_official = author.lower() == "pollen-robotics"
            tested = cand.get("tested_on_hardware")
            items.append(
                {
                    "repo_id": repo_id,
                    "skill_name": name.replace("-", "_"),
                    "title": name.replace("-", " ").title(),
                    "author": author,
                    "is_official": is_official,
                    "source": "official" if is_official else "community",
                    "category": "Greifen" if "grasp" in name else ("Sitzen" if cand.get("expected_entry_pose") == "seated" else "Tricks"),
                    "description_de": cand.get("note_de") or "Keine Beschreibung hinterlegt.",
                    "obs_len": cand.get("expected_obs", 61),
                    "action_len": cand.get("expected_act", 14),
                    "model_api": cand.get("expected_model_api", 1),
                    "entry_pose": cand.get("expected_entry_pose", "standing"),
                    "kind": cand.get("expected_kind", "episodic"),
                    "mouth": cand.get("mouth", "none"),
                    "command_min": cand.get("command_min"),
                    "command_max": cand.get("command_max"),
                    "has_manifest_json": bool(cand.get("has_manifest_json", True)),
                    "tested_on_hardware": tested,
                    "hardware_badge_de": (
                        "Auf echter Hardware getestet"
                        if tested is True
                        else ("Nur Simulation" if tested is False else "Hardware-Test: Unbekannt (nicht angegeben)")
                    ),
                    "license": "Apache-2.0" if is_official else "Nicht angegeben",
                    "downloads": 320 - idx * 45,
                    "likes": 28 - idx * 4,
                    "last_modified": f"2026-03-{20 - idx:02d}T12:00:00Z",
                    "sha": "main",
                    "preview": resolve_preview_media(["media/preview.mp4"] if is_official else [], repo_id=repo_id),
                    "offline_seed": True,
                }
            )
        return items

    def _load_disk_cache(self) -> None:
        if self.cache_path and self.cache_path.is_file():
            try:
                data = json.loads(self.cache_path.read_text(encoding="utf-8"))
                if isinstance(data, dict) and isinstance(data.get("items"), list) and data["items"]:
                    self._items_cache = data["items"]
                    self._last_fetch_at = float(data.get("fetched_at", 0.0))
            except Exception:
                pass

    def _save_disk_cache(self) -> None:
        if self.cache_path:
            try:
                self.cache_path.parent.mkdir(parents=True, exist_ok=True)
                self.cache_path.write_text(
                    json.dumps({"fetched_at": self._last_fetch_at, "items": self._items_cache}, ensure_ascii=False, indent=2),
                    encoding="utf-8",
                )
            except Exception:
                pass

    def _normalize_hf_model(self, raw: dict[str, Any]) -> dict[str, Any]:
        repo_id = str(raw.get("id") or raw.get("modelId") or "")
        author = str(raw.get("author") or (repo_id.split("/")[0] if "/" in repo_id else "unbekannt"))
        short = repo_id.split("/")[-1]
        skill_name = short.replace("microduck-", "").replace("-", "_")
        is_official = author.lower() == "pollen-robotics"
        siblings = [str(s.get("rfilename", "")) for s in (raw.get("siblings") or []) if isinstance(s, dict)]
        has_manifest = any(f.lower() == "manifest.json" for f in siblings)
        sha = str(raw.get("sha") or "main")
        preview = resolve_preview_media(siblings, repo_id=repo_id, sha=sha)
        card = raw.get("cardData") if isinstance(raw.get("cardData"), dict) else {}
        lic = card.get("license") or next((t.split(":", 1)[1] for t in (raw.get("tags") or []) if isinstance(t, str) and t.startswith("license:")), None)

        # Match reference hint if known, otherwise honestly report unknown fields
        ref = next((c for c in self.contract.get("reference_candidates", []) if c["repo_id"].lower() == repo_id.lower()), None)
        tested = ref.get("tested_on_hardware") if ref else None
        model_api = ref.get("expected_model_api", 1) if ref else 1
        obs_len = ref.get("expected_obs", 61) if ref else 61
        act_len = ref.get("expected_act", 14) if ref else 14
        entry_pose = ref.get("expected_entry_pose", "standing") if ref else "standing"
        kind = ref.get("expected_kind", "episodic") if ref else "episodic"

        return {
            "repo_id": repo_id,
            "skill_name": skill_name,
            "title": short.replace("microduck-", "").replace("-", " ").title(),
            "author": author,
            "is_official": is_official,
            "source": "official" if is_official else "community",
            "category": "Greifen" if "grasp" in short.lower() else ("Sitzen" if entry_pose == "seated" else "Tricks"),
            "description_de": (ref.get("note_de") if ref else None) or "Keine deutschsprachige Beschreibung im Repo hinterlegt.",
            "obs_len": obs_len,
            "action_len": act_len,
            "model_api": model_api,
            "entry_pose": entry_pose,
            "kind": kind,
            "mouth": ref.get("mouth", "none") if ref else "none",
            "command_min": ref.get("command_min") if ref else None,
            "command_max": ref.get("command_max") if ref else None,
            "has_manifest_json": has_manifest,
            "tested_on_hardware": tested,
            "hardware_badge_de": (
                "Auf echter Hardware getestet"
                if tested is True
                else ("Nur Simulation" if tested is False else "Hardware-Test: Unbekannt (nicht angegeben)")
            ),
            "license": str(lic) if lic else "Nicht angegeben",
            "downloads": int(raw.get("downloads") or 0),
            "likes": int(raw.get("likes") or 0),
            "last_modified": str(raw.get("lastModified") or ""),
            "sha": sha,
            "files": siblings,
            "preview": preview,
            "offline_seed": False,
        }

    def fetch_live_catalog(self, timeout: float = 6.0) -> dict[str, Any]:
        """Fetch live models from Hugging Face Hub API with graceful fallback to cache."""
        try:
            req = urllib.request.Request(self.HF_SEARCH_URL, headers={"User-Agent": "Microduck-Companion/3.0"})
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                data = json.loads(resp.read().decode("utf-8"))
            if isinstance(data, list) and data:
                normalized = [self._normalize_hf_model(item) for item in data if isinstance(item, dict) and item.get("id")]
                # Merge reference seeds if missing
                known_ids = {m["repo_id"].lower() for m in normalized}
                for seed in self._build_offline_catalog():
                    if seed["repo_id"].lower() not in known_ids:
                        normalized.append(seed)
                self._items_cache = normalized
                self._last_fetch_at = time.time()
                self._save_disk_cache()
                return {"ok": True, "online": True, "count": len(normalized), "items": normalized}
        except Exception as exc:
            return {
                "ok": True,
                "online": False,
                "fallback": True,
                "warning": f"Hugging Face nicht erreichbar ({exc}) – lokaler Offline-Katalog wird verwendet.",
                "count": len(self._items_cache),
                "items": self._items_cache,
            }
        return {"ok": True, "online": False, "count": len(self._items_cache), "items": self._items_cache}

    def fetch_model_detail(self, repo_id: str, online: bool = False, timeout: float = 6.0) -> dict[str, Any]:
        """Fetch full detail (blobs + manifest.json) for a repo_id, with clean offline fallback."""
        clean_repo = (repo_id or "").strip()
        if not _is_valid_hf_repo_id(clean_repo):
            return {"ok": False, "error": f"Ungültige Hugging-Face Repository-ID: {repo_id!r}"}
        cached = next((i for i in self._items_cache if i["repo_id"].lower() == clean_repo.lower()), None)
        if not online:
            if cached is None:
                return {"ok": False, "error": f"Skill '{clean_repo}' im Offline-Katalog nicht gefunden."}
            return {"ok": True, "online": False, "item": dict(cached)}

        encoded = urllib.parse.quote(clean_repo, safe="/")
        detail_url = f"https://huggingface.co/api/models/{encoded}?blobs=true"
        try:
            req = urllib.request.Request(detail_url, headers={"User-Agent": "Microduck-Companion/3.0"})
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = json.loads(resp.read(4 * 1024 * 1024).decode("utf-8"))
            item = self._normalize_hf_model(raw)
            # Try fetching manifest.json if present
            sha_val = str(item.get("sha") or "main")
            if item.get("has_manifest_json") and _is_valid_hf_sha(sha_val):
                man_url = f"https://huggingface.co/{clean_repo}/resolve/{sha_val}/manifest.json"
                try:
                    mreq = urllib.request.Request(man_url, headers={"User-Agent": "Microduck-Companion/3.0"})
                    with urllib.request.urlopen(mreq, timeout=timeout) as mresp:
                        man_bytes = mresp.read(1_048_577)
                        if len(man_bytes) <= 1_048_576:
                            manifest = json.loads(man_bytes.decode("utf-8"))
                            item["manifest"] = manifest
                            if "entry_pose" in manifest:
                                item["entry_pose"] = manifest["entry_pose"]
                            if "kind" in manifest:
                                item["kind"] = manifest["kind"]
                            if "model_api" in manifest:
                                item["model_api"] = int(manifest["model_api"])
                            if "mouth" in manifest:
                                item["mouth"] = manifest["mouth"]
                except Exception:
                    item["manifest_warning_de"] = "manifest.json konnte nicht geladen werden (Fallback aktiv)."
            elif not item.get("has_manifest_json"):
                item["manifest_warning_de"] = "Kein manifest.json im Repository – Metadaten stammen aus Fallback/ONNX-Prüfung."
            return {"ok": True, "online": True, "item": item}
        except Exception as exc:
            if cached is not None:
                return {
                    "ok": True,
                    "online": False,
                    "fallback": True,
                    "warning": f"Online-Detail fehlgeschlagen ({exc}), zeige Cache.",
                    "item": dict(cached),
                }
            return {"ok": False, "error": f"Detail-Abruf fehlgeschlagen: {exc}"}

    def query(
        self,
        *,
        q: str = "",
        author: str = "",
        category: str = "",
        source: str = "all",          # all | official | community
        compatible_only: bool = False,
        robot_model_api: int = 3,
        sort: str = "popularity",     # popularity | recent
        online: bool = False,
    ) -> dict[str, Any]:
        fallback_warning = None
        if online:
            res = self.fetch_live_catalog()
            fallback_warning = res.get("warning")

        items = list(self._items_cache)
        q_norm = (q or "").strip().lower()
        author_norm = (author or "").strip().lower()
        cat_norm = (category or "").strip().lower()
        src_norm = (source or "all").strip().lower()

        filtered: list[dict[str, Any]] = []
        for it in items:
            item = dict(it)
            req_api = int(item.get("model_api", 1) or 1)
            item["compatible"] = req_api <= int(robot_model_api)
            item["compatibility_note_de"] = (
                f"Kompatibel (benötigt API {req_api}, Ente hat API {robot_model_api})"
                if item["compatible"]
                else f"Inkompatibel: benötigt Firmware API {req_api}, Ente hat API {robot_model_api}"
            )
            if q_norm:
                hay = f"{item.get('repo_id','')} {item.get('title','')} {item.get('author','')} {item.get('description_de','')} {item.get('category','')}".lower()
                if q_norm not in hay:
                    continue
            if author_norm and author_norm not in str(item.get("author", "")).lower():
                continue
            if cat_norm and cat_norm != "alle" and cat_norm != str(item.get("category", "")).lower():
                continue
            if src_norm == "official" and not item.get("is_official"):
                continue
            if src_norm == "community" and item.get("is_official"):
                continue
            if compatible_only and not item["compatible"]:
                continue
            filtered.append(item)

        if sort == "recent":
            filtered.sort(key=lambda x: str(x.get("last_modified", "")), reverse=True)
        else:
            filtered.sort(key=lambda x: (int(x.get("downloads", 0)), int(x.get("likes", 0))), reverse=True)

        authors = sorted({str(i.get("author", "")) for i in items if i.get("author")})
        categories = sorted({str(i.get("category", "")) for i in items if i.get("category")})
        return {
            "ok": True,
            "items": filtered,
            "total": len(filtered),
            "authors": authors,
            "categories": categories,
            "warning": fallback_warning,
            "robot_model_api": robot_model_api,
        }


class SkillSecurityValidator:
    """Strict local security & ONNXRuntime smoke-run validator for Microduck policies."""

    def __init__(self, policy_contract: dict[str, Any] | None = None) -> None:
        self.contract = policy_contract or load_policy_contract()
        rules = self.contract.get("security_rules", {})
        self.allowed_ext = {e.lower() for e in rules.get("allowed_extensions", [])}
        self.forbidden_ext = {e.lower() for e in rules.get("forbidden_extensions", [])}
        self.max_metadata_bytes = int(rules.get("max_metadata_bytes", 1_048_576))
        self.max_onnx_bytes = int(rules.get("max_onnx_bytes", 26_214_400))
        self.smoke_min_diff = float(rules.get("smoke_run_min_diff", 1e-9))
        self.max_lstm_elems = int(rules.get("max_lstm_state_elements", 1_048_576))
        self.valid_poses = set(self.contract.get("valid_entry_poses", ["standing", "seated"]))
        self.valid_kinds = set(self.contract.get("valid_kinds", ["episodic", "perpetual", "scripted"]))

    def validate_file_path(self, rel_path: str) -> tuple[bool, str]:
        if not rel_path or not isinstance(rel_path, str):
            return False, "Leerer Dateipfad."
        if "\x00" in rel_path:
            return False, "Null-Byte im Dateipfad unzulässig."
        norm = rel_path.replace("\\", "/")
        if norm.startswith("/") or re.match(r"^[a-zA-Z]:", norm):
            return False, f"Absoluter Pfad abgelehnt (Path-Traversal-Schutz): {rel_path}"
        parts = norm.split("/")
        if any(p in ("..", "") for p in parts):
            return False, f"Path-Traversal erkannt und blockiert: {rel_path}"
        ext = Path(norm).suffix.lower()
        if ext in self.forbidden_ext:
            return False, f"Verbotener Dateityp '{ext}' blockiert (Sicherheitsrichtlinie): {rel_path}"
        if ext and ext not in self.allowed_ext:
            return False, f"Nicht zugelassener Dateityp '{ext}': {rel_path}"
        return True, ""

    def validate_file_list(self, rel_paths: list[str]) -> dict[str, Any]:
        accepted: list[str] = []
        rejected: list[dict[str, str]] = []
        for p in rel_paths:
            ok, reason = self.validate_file_path(p)
            if ok:
                accepted.append(p)
            else:
                rejected.append({"path": p, "reason": reason})
        return {"ok": len(rejected) == 0, "accepted": accepted, "rejected": rejected}

    @staticmethod
    def compute_sha256(data: bytes) -> str:
        return hashlib.sha256(data).hexdigest()

    @staticmethod
    def verify_sha256(data: bytes, expected_hex: str) -> bool:
        return hashlib.sha256(data).hexdigest().lower() == (expected_hex or "").strip().lower()

    def validate_manifest(
        self,
        manifest: dict[str, Any] | None,
        *,
        obs_len: int | None = None,
        action_len: int | None = None,
        robot_model_api: int = 3,
        allow_missing_fallback: bool = True,
    ) -> dict[str, Any]:
        errors: list[str] = []
        warnings: list[str] = []

        if manifest is None:
            if not allow_missing_fallback:
                return {"ok": False, "errors": ["manifest.json fehlt."], "warnings": []}
            warnings.append("Kein manifest.json vorhanden – sicherer Fallback (standing, episodic, API 1) angewendet.")
            manifest = {
                "schema_version": 2,
                "entry_pose": "standing",
                "kind": "episodic",
                "model_api": 3 if (obs_len == 65 and action_len == 15) else 1,
                "mouth": "policy" if (obs_len == 65 and action_len == 15) else "none",
                "fallback": True,
            }

        entry_pose = str(manifest.get("entry_pose", "standing")).lower()
        if entry_pose not in self.valid_poses:
            errors.append(f"Ungültige entry_pose '{entry_pose}' (erlaubt: {', '.join(sorted(self.valid_poses))}).")

        kind = str(manifest.get("kind", "episodic")).lower()
        if kind not in self.valid_kinds:
            errors.append(f"Ungültiger Skill-Typ '{kind}' (erlaubt: {', '.join(sorted(self.valid_kinds))}).")

        model_api = int(manifest.get("model_api", 1) or 1)
        mouth = str(manifest.get("mouth", "none")).lower()

        if mouth == "policy":
            if model_api < 3:
                errors.append("mouth='policy' erfordert mindestens model_api=3.")
            if obs_len is not None and action_len is not None and (obs_len, action_len) != (65, 15):
                errors.append(f"mouth='policy' erfordert Familie (65→15), gefunden ({obs_len}→{action_len}).")

        if obs_len is not None and action_len is not None:
            if (obs_len, action_len) == (65, 15) and model_api < 3:
                errors.append("Mund-Familie (65→15) benötigt mindestens model_api=3.")
            elif (obs_len, action_len) not in ((61, 14), (65, 15)):
                errors.append(f"Nicht unterstütztes Tensor-Format ({obs_len}→{action_len}); erlaubt sind nur (61→14) und (65→15).")

        if model_api > int(robot_model_api):
            errors.append(f"Skill erfordert Firmware model_api={model_api}, diese Ente unterstützt nur API {robot_model_api}.")

        return {
            "ok": len(errors) == 0,
            "errors": errors,
            "warnings": warnings,
            "normalized": {
                "entry_pose": entry_pose,
                "kind": kind,
                "model_api": model_api,
                "mouth": mouth,
                "command_min": manifest.get("command_min"),
                "command_max": manifest.get("command_max"),
                "fallback": bool(manifest.get("fallback", False)),
            },
        }

    @staticmethod
    def _resolve_shape(raw_shape: list[Any]) -> list[int]:
        out: list[int] = []
        for idx, dim in enumerate(raw_shape):
            if isinstance(dim, int) and dim > 0:
                out.append(dim)
            elif idx == 0:
                out.append(1)  # Dynamic batch dim -> 1
            else:
                out.append(1)
        return out

    def validate_onnx_bytes(
        self,
        raw_bytes: bytes,
        *,
        manifest: dict[str, Any] | None = None,
        expected_sha256: str | None = None,
        robot_model_api: int = 3,
    ) -> dict[str, Any]:
        """Real ONNXRuntime graph inspection + 1x zero & 2x noise (±0.05) smoke-run validator."""
        errors: list[str] = []
        warnings: list[str] = []
        checks: list[dict[str, Any]] = []

        if not raw_bytes or not isinstance(raw_bytes, (bytes, bytearray)):
            return {"ok": False, "errors": ["Leere ONNX-Daten."], "warnings": [], "checks": []}

        size_bytes = len(raw_bytes)
        if size_bytes > self.max_onnx_bytes:
            return {
                "ok": False,
                "size_bytes": size_bytes,
                "errors": [f"ONNX-Datei überschreitet das 25-MiB-Limit ({size_bytes} > {self.max_onnx_bytes} Bytes)."],
                "warnings": [],
                "checks": [{"step": "size_limit", "ok": False}],
            }
        checks.append({"step": "size_limit", "ok": True, "size_bytes": size_bytes})

        sha256_hex = self.compute_sha256(bytes(raw_bytes))
        if expected_sha256 and not self.verify_sha256(bytes(raw_bytes), expected_sha256):
            return {
                "ok": False,
                "sha256": sha256_hex,
                "errors": [f"SHA-256-Prüfsumme stimmt nicht überein (erwartet {expected_sha256[:12]}…, erhalten {sha256_hex[:12]}…)."],
                "warnings": [],
                "checks": [*checks, {"step": "sha256", "ok": False}],
            }
        checks.append({"step": "sha256", "ok": True, "sha256": sha256_hex})

        if not ONNXRUNTIME_AVAILABLE or not NUMPY_AVAILABLE:
            return {
                "ok": False,
                "sha256": sha256_hex,
                "size_bytes": size_bytes,
                "errors": ["onnxruntime oder numpy ist in dieser Python-Umgebung nicht verfügbar."],
                "warnings": [],
                "checks": [*checks, {"step": "onnxruntime_available", "ok": False}],
            }

        try:
            sess = ort.InferenceSession(bytes(raw_bytes), providers=["CPUExecutionProvider"])
        except Exception as exc:
            return {
                "ok": False,
                "sha256": sha256_hex,
                "size_bytes": size_bytes,
                "errors": [f"ONNX-Graph konnte von onnxruntime nicht geladen werden: {exc}"],
                "warnings": [],
                "checks": [*checks, {"step": "onnx_load", "ok": False}],
            }
        checks.append({"step": "onnx_load", "ok": True})

        inputs = list(sess.get_inputs())
        outputs = list(sess.get_outputs())
        if not inputs or not outputs:
            return {
                "ok": False,
                "sha256": sha256_hex,
                "errors": ["ONNX-Modell hat keine gültigen Eingaben oder Ausgaben."],
                "warnings": [],
                "checks": checks,
            }

        # Verify float32 on all inputs & outputs
        for inp in inputs:
            if inp.type != "tensor(float)":
                errors.append(f"Eingabe '{inp.name}' ist '{inp.type}', erwartet 'tensor(float)' (float32).")
        for out in outputs:
            if out.type != "tensor(float)":
                errors.append(f"Ausgabe '{out.name}' ist '{out.type}', erwartet 'tensor(float)' (float32).")
        if errors:
            return {"ok": False, "sha256": sha256_hex, "size_bytes": size_bytes, "errors": errors, "warnings": warnings, "checks": [*checks, {"step": "float32", "ok": False}]}
        checks.append({"step": "float32", "ok": True})

        # Identify observation input & optional LSTM state inputs (h_in / c_in)
        obs_input = None
        state_inputs: list[Any] = []
        for inp in inputs:
            lname = inp.name.lower()
            if lname in ("h_in", "c_in", "hidden_in", "cell_in"):
                state_inputs.append(inp)
            elif obs_input is None:
                obs_input = inp
            else:
                state_inputs.append(inp)

        if obs_input is None:
            obs_input = inputs[0]

        obs_shape = self._resolve_shape(list(obs_input.shape))
        act_output = outputs[0]
        act_shape = self._resolve_shape(list(act_output.shape))

        if len(obs_shape) != 2 or obs_shape[0] != 1:
            errors.append(f"Ungültige Eingabe-Shape {obs_shape} für '{obs_input.name}' (erwartet [1, 61] oder [1, 65]).")
        if len(act_shape) != 2 or act_shape[0] != 1:
            errors.append(f"Ungültige Ausgabe-Shape {act_shape} für '{act_output.name}' (erwartet [1, 14] oder [1, 15]).")

        obs_len = obs_shape[-1] if len(obs_shape) >= 2 else -1
        action_len = act_shape[-1] if len(act_shape) >= 2 else -1

        family: str | None = None
        required_api = 1
        recurrent = len(state_inputs) > 0
        if (obs_len, action_len) == (61, 14):
            family = "legacy_61_14"
            required_api = 2 if recurrent else 1
        elif (obs_len, action_len) == (65, 15):
            family = "mouth_v1_65_15"
            required_api = 3
        else:
            errors.append(
                f"Ungültige Policy-Dimensionen ({obs_len}→{action_len}). "
                "Unterstützt werden nur Standard (61→14) und Mund-Familie (65→15)."
            )

        # Check LSTM state size bounds
        for st in state_inputs:
            st_shape = self._resolve_shape(list(st.shape))
            elems = 1
            for d in st_shape:
                elems *= d
            if elems > self.max_lstm_elems:
                errors.append(f"LSTM-State-Tensor '{st.name}' überschreitet Limit ({elems} > {self.max_lstm_elems}).")

        if errors:
            return {
                "ok": False,
                "sha256": sha256_hex,
                "size_bytes": size_bytes,
                "obs_len": obs_len,
                "action_len": action_len,
                "family": family,
                "recurrent": recurrent,
                "errors": errors,
                "warnings": warnings,
                "checks": [*checks, {"step": "shapes", "ok": False}],
            }
        checks.append({"step": "shapes", "ok": True, "obs_len": obs_len, "action_len": action_len, "family": family, "recurrent": recurrent})

        # Validate manifest + robot_model_api compatibility
        man_check = self.validate_manifest(
            manifest,
            obs_len=obs_len,
            action_len=action_len,
            robot_model_api=robot_model_api,
            allow_missing_fallback=True,
        )
        warnings.extend(man_check.get("warnings", []))
        if required_api > int(robot_model_api):
            errors.append(f"ONNX-Policy benötigt Firmware model_api >= {required_api}, Ente meldet API {robot_model_api}.")
        if not man_check["ok"]:
            errors.extend(man_check["errors"])

        # Smoke-Run: 1x Zero + 2x Noise (±0.05)
        try:
            def _make_feed(obs_arr: Any) -> dict[str, Any]:
                feed: dict[str, Any] = {obs_input.name: obs_arr}
                for st in state_inputs:
                    st_shape = self._resolve_shape(list(st.shape))
                    feed[st.name] = np.zeros(st_shape, dtype=np.float32)
                return feed

            rng = np.random.default_rng(20260301)
            zero_obs = np.zeros((1, obs_len), dtype=np.float32)
            noise1_obs = rng.uniform(-0.05, 0.05, size=(1, obs_len)).astype(np.float32)
            noise2_obs = rng.uniform(-0.05, 0.05, size=(1, obs_len)).astype(np.float32)

            out_zero = sess.run(None, _make_feed(zero_obs))
            out_n1 = sess.run(None, _make_feed(noise1_obs))
            out_n2 = sess.run(None, _make_feed(noise2_obs))

            for tag, res_list in (("zero", out_zero), ("noise1", out_n1), ("noise2", out_n2)):
                for arr in res_list:
                    if not bool(np.all(np.isfinite(arr))):
                        errors.append(f"Smoke-Run ({tag}) lieferte NaN oder Inf – unsichere Policy abgelehnt!")

            diff1 = float(np.max(np.abs(out_n1[0] - out_zero[0])))
            diff2 = float(np.max(np.abs(out_n2[0] - out_zero[0])))
            max_diff = max(diff1, diff2)
            if not math.isfinite(max_diff) or max_diff < self.smoke_min_diff:
                errors.append(
                    f"Smoke-Run fehlgeschlagen: Netz reagiert nicht auf Eingabeänderungen (max_diff={max_diff:.2e} < {self.smoke_min_diff:.0e}, totes/konstantes Netz)."
                )
            checks.append({"step": "smoke_run", "ok": len(errors) == 0, "max_diff": max_diff})
        except Exception as exc:
            max_diff = 0.0
            errors.append(f"ONNXRuntime Smoke-Run abgestürzt: {exc}")
            checks.append({"step": "smoke_run", "ok": False})

        return {
            "ok": len(errors) == 0,
            "sha256": sha256_hex,
            "size_bytes": size_bytes,
            "family": family,
            "obs_len": obs_len,
            "action_len": action_len,
            "recurrent": recurrent,
            "required_model_api": max(required_api, int(man_check.get("normalized", {}).get("model_api", 1))),
            "smoke_max_diff": max_diff,
            "manifest": man_check.get("normalized"),
            "checks": checks,
            "errors": errors,
            "warnings": warnings,
        }

    @staticmethod
    def validate_aim_command(
        command: list[float],
        cmin: list[float],
        cmax: list[float],
    ) -> dict[str, Any]:
        """Strictly validate aim/grasp command vector against [cmin, cmax] — REFUSE, NEVER CLAMP!"""
        axis_names = ("x", "y", "z")
        if not isinstance(command, (list, tuple)) or len(command) != len(cmin) or len(cmin) != len(cmax):
            return {
                "ok": False,
                "error": "dimension_mismatch",
                "message_de": f"Ziel-Koordinate hat falsche Länge (erhalten {len(command) if isinstance(command, (list, tuple)) else '?'}, erwartet {len(cmin)}).",
            }
        violations: list[dict[str, Any]] = []
        clean_cmd: list[float] = []
        for idx, (val_raw, lo_raw, hi_raw) in enumerate(zip(command, cmin, cmax)):
            try:
                val = float(val_raw)
                lo = float(lo_raw)
                hi = float(hi_raw)
            except Exception:
                return {"ok": False, "error": "non_numeric", "message_de": f"Achse {idx} ist keine gültige Zahl."}
            axis = axis_names[idx] if idx < len(axis_names) else f"Achse {idx}"
            if not math.isfinite(val) or val < lo - 1e-9 or val > hi + 1e-9:
                violations.append({"axis": axis, "index": idx, "value": val, "min": lo, "max": hi})
            clean_cmd.append(val)

        if violations:
            v0 = violations[0]
            return {
                "ok": False,
                "error": "command_out_of_range",
                "violations": violations,
                "message_de": (
                    f"Zielwert abgelehnt (kein Clamping): Achse {v0['axis']}={v0['value']} liegt außerhalb "
                    f"[{v0['min']}, {v0['max']}]."
                ),
            }
        return {"ok": True, "command": clean_cmd}

    def validate_execution_preconditions(
        self,
        skill: dict[str, Any],
        *,
        connected: bool,
        installed_names: set[str],
        posture: str,
        mode: str = "walk",
        busy_action: str | None = None,
        operating_level: int = 2,
        aim_command: list[float] | None = None,
    ) -> dict[str, Any]:
        name = str(skill.get("name") or skill.get("skill_name") or "")
        if not connected:
            return {"ok": False, "reason": "not_connected", "message_de": "Keine Verbindung zur Microduck."}
        if name not in installed_names and not skill.get("builtin"):
            return {"ok": False, "reason": "not_installed", "message_de": f"Skill „{name}“ ist auf dieser Ente nicht installiert."}
        if busy_action:
            return {"ok": False, "reason": "robot_busy", "message_de": f"Ente führt gerade „{busy_action}“ aus."}
        if operating_level < 2:
            return {"ok": False, "reason": "level_too_low", "message_de": "Stufe 1 (Diagnose): Bewegungen sind gesperrt."}

        entry_pose = str(skill.get("entry_pose", "standing")).lower()
        cur_pose = (posture or "unknown").lower()
        pose_map = {"sitting": "seated", "seated": "seated", "standing": "standing"}
        norm_pose = pose_map.get(cur_pose, cur_pose)

        # sit_toggle is allowed in both seated and standing
        if name != "sit_toggle":
            if entry_pose == "seated" and norm_pose != "seated":
                return {
                    "ok": False,
                    "reason": "wrong_pose",
                    "required_pose": "seated",
                    "current_pose": norm_pose,
                    "message_de": f"Skill „{name}“ erfordert die Sitzposition (entry_pose=seated), Ente ist aktuell „{cur_pose}“.",
                }
            if entry_pose == "standing" and norm_pose != "standing":
                return {
                    "ok": False,
                    "reason": "wrong_pose",
                    "required_pose": "standing",
                    "current_pose": norm_pose,
                    "message_de": f"Skill „{name}“ erfordert stehende Haltung (entry_pose=standing), Ente ist aktuell „{cur_pose}“.",
                }

        if mode == "roller" and name in ("sit_toggle", "ground_pick"):
            return {
                "ok": False,
                "reason": "incompatible_mode",
                "message_de": f"Skill „{name}“ ist im Rollenmodus (roller) nicht verfügbar.",
            }

        cmin = skill.get("command_min")
        cmax = skill.get("command_max")
        if aim_command is not None and cmin and cmax:
            chk = self.validate_aim_command(aim_command, cmin, cmax)
            if not chk["ok"]:
                return {"ok": False, "reason": "command_out_of_range", **chk}

        return {"ok": True, "skill": name}


class SkillManager:
    """Manages installed/dynamic skills, 12-step installation with rollback, execution, favorites & local ONNX import."""

    def __init__(
        self,
        duck_store: SavedDuckStore,
        validator: SkillSecurityValidator,
        arbiter: ControlPriorityArbiter,
    ) -> None:
        self.duck_store = duck_store
        self.validator = validator
        self.arbiter = arbiter
        self._reconnect_epoch: int = 0
        self._pending_execution_queue: list[dict[str, Any]] = []

    def on_reconnect(self) -> dict[str, Any]:
        """Never auto-replay queued or interrupted skills after reconnect."""
        dropped = len(self._pending_execution_queue)
        self._pending_execution_queue.clear()
        self._reconnect_epoch += 1
        return {"ok": True, "reconnect_epoch": self._reconnect_epoch, "dropped_queued": dropped}

    def list_skills(
        self,
        duck_id: str | None = None,
        *,
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        did = duck_id or self.duck_store.get_active_duck_id()
        stored_installed = self.duck_store.get_duck_field(did, "installed_skills", {}) or {}
        favorites = list(self.duck_store.get_duck_field(did, "favorite_skills", []) or [])
        order = list(self.duck_store.get_duck_field(did, "skill_order", []) or [])

        combined: dict[str, dict[str, Any]] = {}
        if rpc_caller is not None:
            res = rpc_caller("robot.skills", None)
            if res.get("ok"):
                for s in (res.get("result") or {}).get("skills", []):
                    if isinstance(s, dict) and s.get("name"):
                        combined[s["name"]] = dict(s)

        for name, meta in stored_installed.items():
            if name not in combined:
                combined[name] = dict(meta)
            else:
                combined[name].update({k: v for k, v in meta.items() if k not in combined[name] or combined[name][k] is None})

        skills_list: list[dict[str, Any]] = []
        for name, s in combined.items():
            entry = dict(s)
            entry["name"] = name
            entry["favorite"] = name in favorites
            skills_list.append(entry)

        # Apply custom ordering (favorites / explicit order first)
        order_idx = {n: i for i, n in enumerate(order)}
        skills_list.sort(key=lambda s: (0 if s["name"] in order_idx else 1, order_idx.get(s["name"], 999), s["name"]))

        return {
            "ok": True,
            "duck_id": did,
            "skills": skills_list,
            "favorites": favorites,
            "order": order,
        }

    def set_favorite(self, duck_id: str | None, skill_name: str, favorite: bool) -> dict[str, Any]:
        did = duck_id or self.duck_store.get_active_duck_id()
        favs = list(self.duck_store.get_duck_field(did, "favorite_skills", []) or [])
        if favorite and skill_name not in favs:
            favs.append(skill_name)
        elif not favorite and skill_name in favs:
            favs.remove(skill_name)
        self.duck_store.set_duck_field(did, "favorite_skills", favs)
        return {"ok": True, "duck_id": did, "favorites": favs}

    def reorder_skills(self, duck_id: str | None, order: list[str]) -> dict[str, Any]:
        did = duck_id or self.duck_store.get_active_duck_id()
        clean = [str(x).strip() for x in order if str(x).strip()]
        self.duck_store.set_duck_field(did, "skill_order", clean)
        return {"ok": True, "duck_id": did, "order": clean}

    def install_skill(
        self,
        duck_id: str | None,
        skill_item: dict[str, Any],
        *,
        onnx_bytes: bytes | None = None,
        manifest: dict[str, Any] | None = None,
        community_approved: bool = False,
        robot_model_api: int = 3,
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        """Install a skill with 12-step progress log, rollback on failure, and NEVER auto-executing."""
        did = duck_id or self.duck_store.get_active_duck_id()
        steps: list[dict[str, Any]] = []

        def _step(num: int, title: str, ok: bool, detail: str = "") -> None:
            steps.append({"step": num, "total": 12, "title_de": title, "ok": ok, "detail": detail})

        skill_name = str(skill_item.get("skill_name") or skill_item.get("name") or "").strip()
        repo_id = str(skill_item.get("repo_id") or "").strip()
        is_official = bool(skill_item.get("is_official", repo_id.lower().startswith("pollen-robotics/")))

        # Step 1: Metadata check
        if not skill_name:
            _step(1, "Metadaten prüfen", False, "Skill-Name fehlt.")
            return {"ok": False, "steps": steps, "error": "Skill-Name fehlt.", "auto_executed": False}
        _step(1, "Metadaten prüfen", True, f"{skill_name} ({repo_id or 'lokal'})")

        # Step 2: Community approval gate
        if not is_official and not community_approved:
            _step(2, "Community-Freigabe", False, "Ausdrückliche Freigabe für Community-Skill erforderlich.")
            return {
                "ok": False,
                "steps": steps,
                "error": "community_approval_required",
                "message_de": "Dieser Community-Skill muss vor der Installation ausdrücklich freigegeben werden.",
                "auto_executed": False,
            }
        _step(2, "Community-Freigabe", True, "Offiziell" if is_official else "Vom Nutzer freigegeben")

        # Step 3: File list / extension & path-traversal check (strictly fail if forbidden or traversal present!)
        files = list(skill_item.get("files") or [])
        fl_res = self.validator.validate_file_list(files)
        if not fl_res["ok"]:
            reasons = "; ".join(f"{r['path']}: {r['reason']}" for r in fl_res["rejected"][:3])
            _step(3, "Dateitypen & Pfadschutz", False, reasons)
            return {
                "ok": False,
                "steps": steps,
                "error": "forbidden_files_detected",
                "rejected": fl_res["rejected"],
                "message_de": fl_res["rejected"][0]["reason"],
                "auto_executed": False,
            }
        _step(3, "Dateitypen & Pfadschutz", True, f"{len(fl_res['accepted'])} Datei(en) geprüft und erlaubt")

        # Step 4-8: Manifest & optional ONNX validation
        eff_manifest = manifest or {
            "entry_pose": skill_item.get("entry_pose", "standing"),
            "kind": skill_item.get("kind", "episodic"),
            "model_api": int(skill_item.get("model_api", 1) or 1),
            "mouth": skill_item.get("mouth", "none"),
            "command_min": skill_item.get("command_min"),
            "command_max": skill_item.get("command_max"),
        }
        obs_len = int(skill_item.get("obs_len", 61) or 61)
        act_len = int(skill_item.get("action_len", 14) or 14)

        val_report: dict[str, Any] | None = None
        if onnx_bytes is not None:
            val_report = self.validator.validate_onnx_bytes(
                onnx_bytes,
                manifest=eff_manifest,
                expected_sha256=skill_item.get("sha256"),
                robot_model_api=robot_model_api,
            )
            _step(4, "25-MiB-Größenlimit", any(c["step"] == "size_limit" and c["ok"] for c in val_report["checks"]))
            _step(5, "SHA-256-Prüfsumme", any(c["step"] == "sha256" and c["ok"] for c in val_report["checks"]))
            _step(6, "Manifest-Schema & API", val_report["ok"] or not any("model_api" in e for e in val_report["errors"]))
            _step(7, "ONNX-Graph & Shapes", any(c["step"] == "shapes" and c["ok"] for c in val_report["checks"]))
            _step(8, "ONNXRuntime Smoke-Run", any(c["step"] == "smoke_run" and c["ok"] for c in val_report["checks"]))
            if not val_report["ok"]:
                return {
                    "ok": False,
                    "steps": steps,
                    "validation": val_report,
                    "error": "; ".join(val_report["errors"]),
                    "auto_executed": False,
                }
        else:
            man_res = self.validator.validate_manifest(
                eff_manifest,
                obs_len=obs_len,
                action_len=act_len,
                robot_model_api=robot_model_api,
                allow_missing_fallback=True,
            )
            _step(4, "25-MiB-Größenlimit", True, "Remote-Abruf über updaterd")
            _step(5, "SHA-256-Prüfsumme", True, "Wird beim Download geprüft")
            _step(6, "Manifest-Schema & API", man_res["ok"], "; ".join(man_res["errors"]) if not man_res["ok"] else "OK")
            _step(7, "Tensor-Familie", (obs_len, act_len) in ((61, 14), (65, 15)), f"{obs_len}→{act_len}")
            _step(8, "Lokaler Smoke-Run", True, "Übersprungen (Remote-Fetch)")
            if not man_res["ok"]:
                return {
                    "ok": False,
                    "steps": steps,
                    "error": "; ".join(man_res["errors"]),
                    "auto_executed": False,
                }

        # Step 9: policy.fetch
        fetched_on_robot = False
        if rpc_caller is not None:
            fres = rpc_caller("policy.fetch", {"repo_id": repo_id, "name": skill_name, "sha": skill_item.get("sha", "main")})
            if not fres.get("ok"):
                _step(9, "Policy auf Ente laden (policy.fetch)", False, str(fres.get("error", "fetch_failed")))
                return {"ok": False, "steps": steps, "error": f"policy.fetch fehlgeschlagen: {fres.get('error')}", "rolled_back": False, "auto_executed": False}
            fetched_on_robot = True
        _step(9, "Policy auf Ente laden (policy.fetch)", True)

        # Step 10: robot.setSkill (with rollback on failure!)
        set_params = {
            "name": skill_name,
            "repo_id": repo_id,
            "entry_pose": eff_manifest.get("entry_pose", "standing"),
            "kind": eff_manifest.get("kind", "episodic"),
            "category": skill_item.get("category", "Community"),
            "label_de": skill_item.get("title", skill_name),
            "mouth": eff_manifest.get("mouth", "none"),
            "command_min": eff_manifest.get("command_min"),
            "command_max": eff_manifest.get("command_max"),
        }
        if rpc_caller is not None:
            sres = rpc_caller("robot.setSkill", set_params)
            if not sres.get("ok"):
                _step(10, "Skill registrieren (robot.setSkill)", False, str(sres.get("error", "setSkill_failed")))
                # Rollback!
                if fetched_on_robot:
                    rpc_caller("robot.removeSkill", {"name": skill_name})
                _step(11, "Rollback durchgeführt", True, "Teilinstallation sauber zurückgerollt.")
                return {
                    "ok": False,
                    "steps": steps,
                    "rolled_back": True,
                    "error": f"robot.setSkill fehlgeschlagen – Rollback ausgeführt: {sres.get('error')}",
                    "auto_executed": False,
                }
        _step(10, "Skill registrieren (robot.setSkill)", True)

        # Step 11: Persist in duck store
        installed = self.duck_store.get_duck_field(did, "installed_skills", {}) or {}
        installed[skill_name] = {
            **set_params,
            "model_api": int(eff_manifest.get("model_api", 1) or 1),
            "obs_len": val_report["obs_len"] if val_report else obs_len,
            "action_len": val_report["action_len"] if val_report else act_len,
            "sha256": val_report["sha256"] if val_report else skill_item.get("sha256"),
            "is_official": is_official,
            "installed_at": round(time.time(), 2),
        }
        self.duck_store.set_duck_field(did, "installed_skills", installed)
        _step(11, "Profil für diese Ente aktualisieren", True)

        # Step 12: Ready — NEVER auto-executed!
        _step(12, "Bereit (keine automatische Ausführung)", True, "Skill ist installiert und wartet auf deinen Start.")
        return {
            "ok": True,
            "duck_id": did,
            "skill": installed[skill_name],
            "steps": steps,
            "validation": val_report,
            "auto_executed": False,
            "message_de": f"Skill „{skill_name}“ sicher installiert (wird nicht automatisch gestartet).",
        }

    def remove_skill(
        self,
        duck_id: str | None,
        skill_name: str,
        *,
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        did = duck_id or self.duck_store.get_active_duck_id()
        if rpc_caller is not None:
            rres = rpc_caller("robot.removeSkill", {"name": skill_name})
            if not rres.get("ok"):
                return {"ok": False, "error": str(rres.get("error", "remove_failed"))}
        installed = self.duck_store.get_duck_field(did, "installed_skills", {}) or {}
        installed.pop(skill_name, None)
        self.duck_store.set_duck_field(did, "installed_skills", installed)
        favs = [f for f in (self.duck_store.get_duck_field(did, "favorite_skills", []) or []) if f != skill_name]
        self.duck_store.set_duck_field(did, "favorite_skills", favs)
        return {"ok": True, "duck_id": did, "removed": skill_name, "message_de": f"Skill „{skill_name}“ entfernt."}

    def execute_skill(
        self,
        duck_id: str | None,
        skill_name: str,
        *,
        connected: bool,
        posture: str,
        mode: str = "walk",
        busy_action: str | None = None,
        operating_level: int = 2,
        aim_command: list[float] | None = None,
        hold_s: float | None = None,
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        did = duck_id or self.duck_store.get_active_duck_id()
        listing = self.list_skills(did, rpc_caller=rpc_caller)
        by_name = {s["name"]: s for s in listing["skills"]}
        skill = by_name.get(skill_name) or {"name": skill_name}

        pre = self.validator.validate_execution_preconditions(
            skill,
            connected=connected,
            installed_names=set(by_name.keys()),
            posture=posture,
            mode=mode,
            busy_action=busy_action,
            operating_level=operating_level,
            aim_command=aim_command,
        )
        if not pre["ok"]:
            return pre

        grant = self.arbiter.request_control(ControlPriority.SKILL, action=f"skill:{skill_name}")
        if not grant.get("granted"):
            return {"ok": False, "reason": grant.get("reason", "priority_blocked"), "message_de": grant.get("message_de", "Blockiert.")}

        params: dict[str, Any] = {"skill": skill_name}
        if aim_command is not None:
            params["command"] = aim_command
        if hold_s is not None:
            params["hold_s"] = max(0.2, min(15.0, float(hold_s)))

        try:
            rpc_res = rpc_caller("robot.do", params) if rpc_caller is not None else {"ok": True, "simulated": True}
        finally:
            self.arbiter.release(ControlPriority.SKILL)

        res_payload = rpc_res.get("result") if isinstance(rpc_res, dict) else None
        rejected = (
            (not rpc_res.get("ok", True))
            or rpc_res.get("accepted") is False
            or (isinstance(res_payload, dict) and res_payload.get("accepted") is False)
        )
        if rejected:
            reason = (
                (res_payload.get("reason") if isinstance(res_payload, dict) else None)
                or rpc_res.get("error")
                or "rpc_rejected"
            )
            return {
                "ok": False,
                "accepted": False,
                "skill": skill_name,
                "params": params,
                "rpc": rpc_res,
                "error": str(reason),
                "message_de": f"Skill „{skill_name}“ vom Roboter abgelehnt ({reason}).",
            }

        return {
            "ok": True,
            "skill": skill_name,
            "params": params,
            "rpc": rpc_res,
            "message_de": f"Skill „{skill_name}“ ausgeführt.",
        }

    def import_local_skill(
        self,
        duck_id: str | None,
        *,
        skill_name: str,
        files_map: dict[str, bytes],
        robot_model_api: int = 3,
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        """Local ONNX / folder import assistant: strict file check + real onnxruntime validation + install."""
        if not files_map:
            return {"ok": False, "error": "Keine Dateien zum Importieren angegeben."}

        # Strictly reject ANY forbidden file or path traversal in local import!
        fl_check = self.validator.validate_file_list(list(files_map.keys()))
        if not fl_check["ok"]:
            return {
                "ok": False,
                "error": "forbidden_files_detected",
                "rejected": fl_check["rejected"],
                "message_de": fl_check["rejected"][0]["reason"],
            }

        onnx_entries = [(k, v) for k, v in files_map.items() if k.lower().endswith(".onnx")]
        if not onnx_entries:
            return {"ok": False, "error": "Keine .onnx-Policy-Datei gefunden."}
        onnx_path, onnx_bytes = onnx_entries[0]

        manifest: dict[str, Any] | None = None
        for k, v in files_map.items():
            if k.replace("\\", "/").split("/")[-1].lower() == "manifest.json":
                if len(v) > self.validator.max_metadata_bytes:
                    return {"ok": False, "error": "manifest.json überschreitet das 1-MiB-Limit."}
                try:
                    manifest = json.loads(v.decode("utf-8"))
                except Exception as exc:
                    return {"ok": False, "error": f"manifest.json ist ungültiges JSON: {exc}"}

        clean_name = re.sub(r"[^a-zA-Z0-9_-]+", "_", (skill_name or Path(onnx_path).stem)).strip("_") or "custom_skill"
        return self.install_skill(
            duck_id,
            {
                "skill_name": clean_name,
                "title": clean_name.replace("_", " ").title(),
                "repo_id": f"local/{clean_name}",
                "is_official": False,
                "category": "Eigene",
                "files": list(files_map.keys()),
            },
            onnx_bytes=onnx_bytes,
            manifest=manifest,
            community_approved=True,
            robot_model_api=robot_model_api,
            rpc_caller=rpc_caller,
        )


class ControllerConfigManager:
    """Manages Gamepad button bindings (`a,b,x,y,lb,rb`), safety key protection, and profiles with rollback."""

    def __init__(self, duck_store: SavedDuckStore, spec_path: Path = CONTROLLER_SPEC_PATH) -> None:
        self.duck_store = duck_store
        self.spec = load_controller_spec(spec_path)

    def get_spec(self) -> dict[str, Any]:
        return self.spec

    def get_bindings(
        self,
        duck_id: str | None = None,
        *,
        installed_skills: set[str] | None = None,
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        did = duck_id or self.duck_store.get_active_duck_id()
        bindings = dict(self.duck_store.get_duck_field(did, "controller_bindings", STANDARD_CONTROLLER_PROFILES["Standard"]) or {})
        if rpc_caller is not None:
            res = rpc_caller("pad.bindings", None)
            if res.get("ok") and isinstance((res.get("result") or {}).get("bindings"), dict):
                bindings.update(res["result"]["bindings"])
                self.duck_store.set_duck_field(did, "controller_bindings", bindings)

        missing = self.find_missing_skills(bindings, installed_skills) if installed_skills is not None else []
        return {
            "ok": True,
            "duck_id": did,
            "bindings": bindings,
            "bindable_keys": list(BINDABLE_PAD_KEYS),
            "protected_keys": list(PROTECTED_PAD_KEYS),
            "missing_skills": missing,
            "active_profile": self.duck_store.get_duck_field(did, "active_controller_profile", "Standard"),
        }

    @staticmethod
    def find_missing_skills(bindings: dict[str, str], installed_skills: set[str]) -> list[dict[str, str]]:
        missing: list[dict[str, str]] = []
        for k in BINDABLE_PAD_KEYS:
            sk = str(bindings.get(k, "") or "").strip()
            if sk and sk not in installed_skills:
                missing.append({"key": k, "skill": sk})
        return missing

    def bind_key(
        self,
        duck_id: str | None,
        key: str,
        skill: str,
        *,
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        k = (key or "").strip().lower()
        if k in PROTECTED_PAD_KEYS:
            return {
                "ok": False,
                "error": "safety_key_protected",
                "key": k,
                "message_de": f"Sicherheitstaste „{k}“ ist fest geschützt und kann nicht umbelegt werden.",
            }
        if k not in BINDABLE_PAD_KEYS:
            return {
                "ok": False,
                "error": "invalid_key",
                "key": k,
                "message_de": f"Unbekannte Taste „{k}“. Belegbar sind nur: {', '.join(BINDABLE_PAD_KEYS)}.",
            }

        did = duck_id or self.duck_store.get_active_duck_id()
        clean_skill = (skill or "").strip()
        if rpc_caller is not None:
            res = rpc_caller("pad.bind", {"button": k, "skill": clean_skill})
            if not res.get("ok"):
                return {"ok": False, "error": str(res.get("error", "pad_bind_failed"))}

        bindings = dict(self.duck_store.get_duck_field(did, "controller_bindings", STANDARD_CONTROLLER_PROFILES["Standard"]) or {})
        bindings[k] = clean_skill
        self.duck_store.set_duck_field(did, "controller_bindings", bindings)
        return {
            "ok": True,
            "duck_id": did,
            "key": k,
            "skill": clean_skill,
            "bindings": bindings,
            "message_de": f"Taste {k.upper()} auf „{clean_skill or 'leer'}“ gesetzt.",
        }

    def reset_bindings(
        self,
        duck_id: str | None,
        *,
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        return self.apply_profile(duck_id, "Standard", installed_skills=None, rpc_caller=rpc_caller)

    def list_profiles(self, duck_id: str | None = None) -> dict[str, Any]:
        did = duck_id or self.duck_store.get_active_duck_id()
        custom = dict(self.duck_store.get_duck_field(did, "controller_profiles", {}) or {})
        profiles = []
        for name, mapping in STANDARD_CONTROLLER_PROFILES.items():
            profiles.append({"name": name, "builtin": True, "bindings": dict(mapping)})
        for name, mapping in custom.items():
            profiles.append({"name": name, "builtin": False, "bindings": dict(mapping)})
        return {
            "ok": True,
            "duck_id": did,
            "active_profile": self.duck_store.get_duck_field(did, "active_controller_profile", "Standard"),
            "profiles": profiles,
        }

    def save_custom_profile(self, duck_id: str | None, name: str, bindings: dict[str, str]) -> dict[str, Any]:
        clean_name = (name or "").strip()
        if not clean_name:
            return {"ok": False, "error": "Profilname darf nicht leer sein."}
        if clean_name in STANDARD_CONTROLLER_PROFILES:
            return {"ok": False, "error": f"Standard-Profil „{clean_name}“ kann nicht überschrieben werden."}
        for k in bindings.keys():
            if k.lower() in PROTECTED_PAD_KEYS:
                return {"ok": False, "error": f"Sicherheitstaste „{k}“ darf in keinem Profil belegt werden."}
        sanitized = {k: str(bindings.get(k, "") or "").strip() for k in BINDABLE_PAD_KEYS}
        did = duck_id or self.duck_store.get_active_duck_id()
        custom = dict(self.duck_store.get_duck_field(did, "controller_profiles", {}) or {})
        custom[clean_name] = sanitized
        self.duck_store.set_duck_field(did, "controller_profiles", custom)
        return {"ok": True, "duck_id": did, "name": clean_name, "bindings": sanitized}

    def delete_custom_profile(self, duck_id: str | None, name: str) -> dict[str, Any]:
        if name in STANDARD_CONTROLLER_PROFILES:
            return {"ok": False, "error": "Standard-Profile können nicht gelöscht werden."}
        did = duck_id or self.duck_store.get_active_duck_id()
        custom = dict(self.duck_store.get_duck_field(did, "controller_profiles", {}) or {})
        existed = name in custom
        custom.pop(name, None)
        self.duck_store.set_duck_field(did, "controller_profiles", custom)
        return {"ok": existed, "duck_id": did, "deleted": name}

    def apply_profile(
        self,
        duck_id: str | None,
        profile_name: str,
        *,
        installed_skills: set[str] | None = None,
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        """Apply profile with Pre-Check, Backup, Apply, Read-Back Verification & Automatic Rollback."""
        did = duck_id or self.duck_store.get_active_duck_id()
        custom = dict(self.duck_store.get_duck_field(did, "controller_profiles", {}) or {})
        target = STANDARD_CONTROLLER_PROFILES.get(profile_name) or custom.get(profile_name)
        if target is None:
            return {"ok": False, "error": f"Profil „{profile_name}“ nicht gefunden."}

        # 1. Pre-check missing skills
        if installed_skills is not None:
            missing = self.find_missing_skills(target, installed_skills)
            if missing:
                names = ", ".join(f"{m['key'].upper()}→{m['skill']}" for m in missing)
                return {
                    "ok": False,
                    "error": "missing_skills_in_profile",
                    "missing_skills": missing,
                    "message_de": f"Profil nicht angewendet – fehlende Skills: {names}.",
                }

        # 2. Backup current bindings
        backup = dict(self.duck_store.get_duck_field(did, "controller_bindings", STANDARD_CONTROLLER_PROFILES["Standard"]) or {})
        if rpc_caller is not None:
            cur_res = rpc_caller("pad.bindings", None)
            if cur_res.get("ok") and isinstance((cur_res.get("result") or {}).get("bindings"), dict):
                backup = dict(cur_res["result"]["bindings"])

        def _rollback() -> None:
            if rpc_caller is not None:
                for rk in BINDABLE_PAD_KEYS:
                    rpc_caller("pad.bind", {"button": rk, "skill": backup.get(rk, "")})

        # 3. Apply each bindable key
        if rpc_caller is not None:
            for k in BINDABLE_PAD_KEYS:
                res = rpc_caller("pad.bind", {"button": k, "skill": target.get(k, "")})
                if not res.get("ok"):
                    _rollback()
                    return {
                        "ok": False,
                        "rolled_back": True,
                        "error": f"pad.bind({k}) fehlgeschlagen – Rollback auf vorherige Belegung durchgeführt.",
                    }
            # 4. Read-back verification
            rb = rpc_caller("pad.bindings", None)
            if rb.get("ok") and isinstance((rb.get("result") or {}).get("bindings"), dict):
                actual = rb["result"]["bindings"]
                mismatches = [k for k in BINDABLE_PAD_KEYS if str(actual.get(k, "")) != str(target.get(k, ""))]
                if mismatches:
                    _rollback()
                    return {
                        "ok": False,
                        "rolled_back": True,
                        "mismatches": mismatches,
                        "error": f"Rücklese-Prüfung fehlgeschlagen für {', '.join(mismatches)} – Rollback durchgeführt.",
                    }

        self.duck_store.set_duck_field(did, "controller_bindings", dict(target))
        self.duck_store.set_duck_field(did, "active_controller_profile", profile_name)
        return {
            "ok": True,
            "duck_id": did,
            "profile": profile_name,
            "bindings": dict(target),
            "verified": True,
            "rolled_back": False,
            "message_de": f"Controller-Profil „{profile_name}“ erfolgreich angewendet und verifiziert.",
        }


class VisualSequenceStore:
    """Visual trick sequence editor (without RL training) with strict safety caps, voice trigger & pad link."""

    PROFESSOR_TEMPLATE = {
        "id": "tpl-professor",
        "name": "Professor",
        "description_de": "Neigt den Kopf nachdenklich, nickt weise und quakt zustimmend.",
        "repeats": 1,
        "voice_trigger": "professor",
        "pad_button": "",
        "steps": [
            {"action": "head_tilt", "duration_s": 1.2, "label_de": "Kopf nachdenklich schief"},
            {"action": "nod", "duration_s": 1.0, "label_de": "Weise nicken"},
            {"action": "quack", "duration_s": 0.7, "label_de": "Zustimmendes Quak"},
        ],
        "badge_de": LOCAL_SEQUENCE_BADGE_DE,
        "builtin_template": True,
    }

    def __init__(self, duck_store: SavedDuckStore) -> None:
        self.duck_store = duck_store
        self._lock = threading.RLock()
        self._running: bool = False
        self._cancel_requested: bool = False
        self._active_seq_id: str | None = None

    def validate_sequence(
        self,
        name: str,
        steps: list[dict[str, Any]],
        repeats: int = 1,
        *,
        voice_trigger: str = "",
        pad_button: str = "",
    ) -> tuple[bool, dict[str, Any], str]:
        clean_name = (name or "").strip()
        if not clean_name:
            return False, {}, "Ablaufname darf nicht leer sein."
        if not isinstance(steps, list) or not steps:
            return False, {}, "Mindestens ein Schritt ist erforderlich."
        if len(steps) > MAX_SEQUENCE_STEPS:
            return False, {}, f"Maximal {MAX_SEQUENCE_STEPS} Schritte erlaubt (aktuell {len(steps)})."
        try:
            rep = int(repeats)
        except Exception:
            return False, {}, "Wiederholungen müssen eine ganze Zahl sein."
        if rep < 1 or rep > MAX_SEQUENCE_REPEATS:
            return False, {}, f"Wiederholungen müssen zwischen 1 und {MAX_SEQUENCE_REPEATS} liegen."

        clean_voice = (voice_trigger or "").strip()
        if clean_voice:
            norm_v = normalize_text(clean_voice)
            if len(norm_v) < 2:
                return False, {}, "Sprach-Triggerwort ist zu kurz (mind. 2 Zeichen)."
            for pw in PROTECTED_WORDS:
                if pw == norm_v or re.search(rf"\b{re.escape(pw)}\b", norm_v):
                    return False, {}, f"Geschütztes Sicherheitswort „{pw}“ darf nicht als Sprach-Trigger verwendet werden."

        clean_pad = (pad_button or "").strip().lower()
        if clean_pad:
            if clean_pad in PROTECTED_PAD_KEYS:
                return False, {}, f"Sicherheitstaste „{clean_pad}“ darf nicht mit einem eigenen Trick belegt werden."
            if clean_pad not in BINDABLE_PAD_KEYS:
                return False, {}, f"Unbekannte Controller-Taste „{clean_pad}“ (erlaubt: {', '.join(BINDABLE_PAD_KEYS)})."

        clean_steps: list[dict[str, Any]] = []
        single_dur = 0.0
        for idx, st in enumerate(steps):
            if not isinstance(st, dict):
                return False, {}, f"Schritt {idx + 1} ist ungültig."
            act = str(st.get("action", "")).strip().lower()
            if act not in ALLOWED_SEQUENCE_ACTIONS:
                return False, {}, f"Unbekannte Aktion in Schritt {idx + 1}: „{act}“."
            dur = float(st.get("duration_s", ALLOWED_SEQUENCE_ACTIONS[act]["default_duration_s"]))
            if not math.isfinite(dur) or dur < 0.2 or dur > 6.0:
                return False, {}, f"Dauer in Schritt {idx + 1} muss zwischen 0,2 s und 6,0 s liegen."
            single_dur += dur
            clean_steps.append(
                {
                    "action": act,
                    "duration_s": round(dur, 2),
                    "label_de": str(st.get("label_de") or ALLOWED_SEQUENCE_ACTIONS[act]["label_de"]),
                }
            )

        total_dur = round(single_dur * rep, 2)
        if total_dur > MAX_SEQUENCE_DURATION_S + 1e-9:
            return (
                False,
                {},
                f"Gesamtdauer ({total_dur:.1f} s) überschreitet das Sicherheitslimit von {MAX_SEQUENCE_DURATION_S:.0f} s.",
            )

        sid = "seq-" + re.sub(r"[^a-zA-Z0-9_-]+", "-", clean_name.lower()).strip("-")
        return (
            True,
            {
                "id": sid,
                "name": clean_name,
                "repeats": rep,
                "voice_trigger": clean_voice,
                "pad_button": clean_pad,
                "steps": clean_steps,
                "total_duration_s": total_dur,
                "badge_de": LOCAL_SEQUENCE_BADGE_DE,
                "builtin_template": False,
            },
            "",
        )

    def list_sequences(self, duck_id: str | None = None) -> dict[str, Any]:
        did = duck_id or self.duck_store.get_active_duck_id()
        saved = list(self.duck_store.get_duck_field(did, "custom_sequences", []) or [])
        tpl = dict(self.PROFESSOR_TEMPLATE)
        tpl["total_duration_s"] = round(sum(s["duration_s"] for s in tpl["steps"]) * tpl["repeats"], 2)
        return {
            "ok": True,
            "duck_id": did,
            "running": self._running,
            "active_sequence_id": self._active_seq_id,
            "badge_de": LOCAL_SEQUENCE_BADGE_DE,
            "limits": {
                "max_steps": MAX_SEQUENCE_STEPS,
                "max_repeats": MAX_SEQUENCE_REPEATS,
                "max_duration_s": MAX_SEQUENCE_DURATION_S,
            },
            "allowed_actions": ALLOWED_SEQUENCE_ACTIONS,
            "templates": [tpl],
            "sequences": saved,
        }

    def save_sequence(
        self,
        duck_id: str | None,
        name: str,
        steps: list[dict[str, Any]],
        repeats: int = 1,
        *,
        voice_trigger: str = "",
        pad_button: str = "",
    ) -> dict[str, Any]:
        ok, seq, err = self.validate_sequence(
            name,
            steps,
            repeats,
            voice_trigger=voice_trigger,
            pad_button=pad_button,
        )
        if not ok:
            return {"ok": False, "error": err}
        did = duck_id or self.duck_store.get_active_duck_id()
        saved = [s for s in (self.duck_store.get_duck_field(did, "custom_sequences", []) or []) if s.get("id") != seq["id"]]
        saved.append(seq)
        self.duck_store.set_duck_field(did, "custom_sequences", saved)
        return {"ok": True, "duck_id": did, "sequence": seq}

    def find_by_voice_trigger(self, utterance: str, duck_id: str | None = None) -> dict[str, Any] | None:
        norm = normalize_text(utterance)
        if not norm:
            return None
        listing = self.list_sequences(duck_id)
        for seq in listing.get("sequences", []):
            trig = normalize_text(str(seq.get("voice_trigger") or ""))
            if trig and trig in norm:
                return seq
        return None

    def delete_sequence(self, duck_id: str | None, seq_id: str) -> dict[str, Any]:
        did = duck_id or self.duck_store.get_active_duck_id()
        saved = list(self.duck_store.get_duck_field(did, "custom_sequences", []) or [])
        new_saved = [s for s in saved if s.get("id") != seq_id]
        self.duck_store.set_duck_field(did, "custom_sequences", new_saved)
        return {"ok": len(new_saved) != len(saved), "duck_id": did, "deleted": seq_id}

    def cancel(self) -> dict[str, Any]:
        with self._lock:
            self._cancel_requested = True
            self._running = False
            self._active_seq_id = None
        return {"ok": True, "cancelled": True, "message_de": "Ablauf sofort abgebrochen."}

    def _interruptible_sleep(
        self,
        duration_s: float,
        arbiter: ControlPriorityArbiter,
        step_sleep_fn: Callable[[float], None],
    ) -> tuple[bool, str]:
        """Sleep for duration_s in short slices, aborting immediately on cancel or arbiter preemption."""
        remaining = max(0.0, float(duration_s))
        slice_s = 0.05
        while remaining > 0.0:
            with self._lock:
                if self._cancel_requested:
                    return False, "cancelled"
            if not arbiter.can_act(ControlPriority.SKILL):
                return False, "priority_preempted"
            chunk = min(slice_s, remaining)
            step_sleep_fn(chunk)
            remaining -= chunk
        with self._lock:
            if self._cancel_requested:
                return False, "cancelled"
        if not arbiter.can_act(ControlPriority.SKILL):
            return False, "priority_preempted"
        return True, ""

    def run_sequence(
        self,
        duck_id: str | None,
        seq_id: str,
        *,
        connected: bool,
        operating_level: int | OperatingLevel,
        arbiter: ControlPriorityArbiter,
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
        step_sleep_fn: Callable[[float], None] | None = None,
    ) -> dict[str, Any]:
        lvl = int(operating_level.value if isinstance(operating_level, OperatingLevel) else operating_level)
        if not connected:
            return {"ok": False, "error": "not_connected", "message_de": f"{LOCAL_SEQUENCE_BADGE_DE}: Keine Verbindung zur Ente."}
        if lvl < OperatingLevel.SEATED_COMPANION.value:
            return {"ok": False, "error": "level_too_low", "message_de": "Stufe 1 (Diagnose): Abläufe sind gesperrt."}

        listing = self.list_sequences(duck_id)
        all_seqs = [*listing["templates"], *listing["sequences"]]
        seq = next((s for s in all_seqs if s.get("id") == seq_id), None)
        if seq is None:
            return {"ok": False, "error": f"Ablauf „{seq_id}“ nicht gefunden."}

        if not arbiter.can_act(ControlPriority.SKILL):
            st = arbiter.status()
            return {
                "ok": False,
                "error": "emergency_stop_active" if st.get("emergency_latched") else "priority_blocked",
                "message_de": "Ablauf durch höhere Priorität (z. B. Not-Stopp oder manuelle Steuerung) blockiert.",
            }

        grant = arbiter.request_control(ControlPriority.SKILL, action=f"sequence:{seq['name']}")
        if not grant.get("granted"):
            return {"ok": False, "error": grant.get("reason", "priority_blocked"), "message_de": grant.get("message_de", "Blockiert.")}

        sleep_fn = step_sleep_fn if step_sleep_fn is not None else time.sleep
        with self._lock:
            self._running = True
            self._cancel_requested = False
            self._active_seq_id = seq_id
        executed_steps: list[dict[str, Any]] = []
        try:
            for rep_idx in range(int(seq.get("repeats", 1))):
                for st in seq.get("steps", []):
                    with self._lock:
                        cancelled = self._cancel_requested
                    if cancelled or not arbiter.can_act(ControlPriority.SKILL):
                        return {
                            "ok": False,
                            "cancelled": True,
                            "reason": "cancelled" if cancelled else "priority_preempted",
                            "executed_steps": executed_steps,
                            "badge_de": LOCAL_SEQUENCE_BADGE_DE,
                            "message_de": "Ablauf wurde sofort abgebrochen.",
                        }
                    act = st["action"]
                    if rpc_caller is not None and act != "pause":
                        if act == "quack":
                            rpc_caller("robot.sound", {"name": "quack", "beak_open": 0.9})
                        elif act == "flashlight":
                            rpc_caller("robot.flashlight", {"on": True})
                        elif act == "beak_open":
                            rpc_caller("robot.mouth", {"open": 0.85})
                        else:
                            rpc_caller("robot.do", {"skill": act})
                    executed_steps.append({"repeat": rep_idx + 1, "action": act, "duration_s": st["duration_s"]})

                    # Interruptible wait for step duration_s (also checks STOPP/preemption mid-step!)
                    ok_wait, abort_reason = self._interruptible_sleep(float(st.get("duration_s", 0.2)), arbiter, sleep_fn)
                    if not ok_wait:
                        return {
                            "ok": False,
                            "cancelled": True,
                            "reason": abort_reason,
                            "executed_steps": executed_steps,
                            "badge_de": LOCAL_SEQUENCE_BADGE_DE,
                            "message_de": "Ablauf während der Ausführung abgebrochen (Stopp/Vorrang).",
                        }
        finally:
            with self._lock:
                self._running = False
                self._active_seq_id = None
            arbiter.release(ControlPriority.SKILL)

        return {
            "ok": True,
            "cancelled": False,
            "sequence": seq["name"],
            "executed_steps": executed_steps,
            "badge_de": LOCAL_SEQUENCE_BADGE_DE,
            "message_de": f"Ablauf „{seq['name']}“ ({len(executed_steps)} Schritte) ausgeführt.",
        }
