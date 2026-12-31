"""Microduck v3.0 Multi-Duck Store, 7-Level Control Priority Arbiter, Capability Discovery & Settings Manager.

Provides:
  - SavedDuckStore: Multi-duck persistence with strict per-duck isolation (settings, profiles, favorites, skills, sequences)
  - ControlPriorityArbiter: 7-level control priority (Hardware-Safety > Emergency-Stop > Manual > Skill > Tracking > Autonomous > AI)
    with a 2.5 s manual override lock
  - RobotCapabilityDiscovery: Queries real Microduck JSON-RPCs over Noise NNpsk0 (TCP 9444) plus an explicit offline/test adapter
  - RobotSettingsManager: Loads `shared/contract/robot_settings_schema.json`, manages per-duck settings, RPC read/write with
    read-back verification, conflict detection, single-key reset, and safe `robotctl` command generation for `robotd_toml_ssh` keys.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from enum import IntEnum
import json
import math
from pathlib import Path
import re
import shlex
import socket
import threading
import time
from typing import Any, Callable

from .memory import MemoryStore
from .pollen_noise import (
    CRYPTOGRAPHY_AVAILABLE,
    WIFI_RPC_LANE_PORT,
    NoiseNNpsk0Session,
    ParsedSetupCode,
    PollenSetupCodeParser,
)

APP_ROOT = Path(__file__).resolve().parent
PROJECT_ROOT = APP_ROOT.parent.parent
CONTRACT_DIR = PROJECT_ROOT / "shared" / "contract"
SETTINGS_SCHEMA_PATH = CONTRACT_DIR / "robot_settings_schema.json"

DEFAULT_DUCK_ID = "duck-sim-default"
MANUAL_OVERRIDE_LOCK_S = 2.5

SAFE_KEY_RE = re.compile(r"^[a-zA-Z0-9_.-]{1,64}$")


class ControlPriority(IntEnum):
    """7-level deterministic control priority (lower numeric value = higher priority)."""

    HARDWARE_SAFETY = 1
    EMERGENCY_STOP = 2
    MANUAL = 3
    SKILL = 4
    TRACKING = 5
    AUTONOMOUS = 6
    AI_AGENT = 7


PRIORITY_LABELS_DE: dict[ControlPriority, str] = {
    ControlPriority.HARDWARE_SAFETY: "1 · Hardware-Sicherheit",
    ControlPriority.EMERGENCY_STOP: "2 · Not-Stopp",
    ControlPriority.MANUAL: "3 · Manuelle Steuerung",
    ControlPriority.SKILL: "4 · Aktiver Skill",
    ControlPriority.TRACKING: "5 · Aufmerksamkeit & Tracking",
    ControlPriority.AUTONOMOUS: "6 · Autonomer Modus",
    ControlPriority.AI_AGENT: "7 · KI-Agent",
}


def _slugify_duck_id(raw: str) -> str:
    cleaned = re.sub(r"[^a-zA-Z0-9._-]+", "-", (raw or "").strip().lower()).strip("-")
    return cleaned[:64] or f"duck-{int(time.time() * 1000)}"


class SavedDuckStore:
    """Manages multiple saved Microduck profiles with strict per-duck isolation."""

    PREF_DUCKS = "v3_saved_ducks"
    PREF_ACTIVE = "v3_active_duck_id"

    def __init__(self, memory: MemoryStore) -> None:
        self._memory = memory
        self._lock = threading.RLock()
        self._ducks: dict[str, dict[str, Any]] = {}
        self._active_duck_id: str = DEFAULT_DUCK_ID
        self._load()

    def _default_duck_record(
        self,
        duck_id: str,
        name: str = "Test-Ente (Simulation)",
        ip: str = "",
        serial: str = "",
        robot_id: str = "",
        is_simulated: bool = True,
    ) -> dict[str, Any]:
        return {
            "duck_id": duck_id,
            "name": name,
            "robot_id": robot_id or duck_id,
            "ip": ip,
            "serial": serial,
            "is_simulated": bool(is_simulated),
            "last_connected_at": None,
            "created_at": time.time(),
            # Strictly isolated per-duck state
            "settings": {},
            "controller_bindings": {
                "a": "sit_toggle",
                "b": "ground_pick",
                "x": "",
                "y": "excited",
                "lb": "yes",
                "rb": "no",
            },
            "controller_profiles": {},
            "active_controller_profile": "Standard",
            "favorite_skills": ["sit_toggle", "ground_pick", "excited"],
            "skill_order": [],
            "installed_skills": {},
            "custom_sequences": [],
        }

    def _load(self) -> None:
        with self._lock:
            prefs = self._memory.get_prefs()
            raw_ducks = prefs.get(self.PREF_DUCKS, {}).get("value")
            if isinstance(raw_ducks, dict) and raw_ducks:
                for did, rec in raw_ducks.items():
                    if isinstance(rec, dict):
                        base = self._default_duck_record(str(did))
                        base.update(rec)
                        base["duck_id"] = str(did)
                        self._ducks[str(did)] = base
            if not self._ducks:
                self._ducks[DEFAULT_DUCK_ID] = self._default_duck_record(
                    DEFAULT_DUCK_ID,
                    name="Test-Ente (Simulation)",
                    ip="",
                    serial="",
                    robot_id="sim-duck",
                    is_simulated=True,
                )
            active = prefs.get(self.PREF_ACTIVE, {}).get("value")
            if isinstance(active, str) and active in self._ducks:
                self._active_duck_id = active
            else:
                self._active_duck_id = next(iter(self._ducks.keys()))
            self._persist()

    def _persist(self) -> None:
        self._memory.set_pref(self.PREF_DUCKS, self._ducks)
        self._memory.set_pref(self.PREF_ACTIVE, self._active_duck_id)

    def list_ducks(self) -> list[dict[str, Any]]:
        with self._lock:
            out: list[dict[str, Any]] = []
            for did, rec in self._ducks.items():
                out.append(
                    {
                        "duck_id": did,
                        "name": rec.get("name", did),
                        "robot_id": rec.get("robot_id", did),
                        "ip": rec.get("ip", ""),
                        "serial": rec.get("serial", ""),
                        "is_simulated": bool(rec.get("is_simulated", False)),
                        "last_connected_at": rec.get("last_connected_at"),
                        "active": did == self._active_duck_id,
                        "favorites_count": len(rec.get("favorite_skills", [])),
                        "installed_skills_count": len(rec.get("installed_skills", {})),
                        "custom_profiles_count": len(rec.get("controller_profiles", {})),
                    }
                )
            return out

    def get_active_duck_id(self) -> str:
        with self._lock:
            return self._active_duck_id

    def get_duck(self, duck_id: str | None = None) -> dict[str, Any]:
        with self._lock:
            did = duck_id or self._active_duck_id
            if did not in self._ducks:
                did = self._active_duck_id
            # Deep copy via json roundtrip to prevent accidental cross-duck aliasing
            return json.loads(json.dumps(self._ducks[did]))

    def upsert_duck(
        self,
        *,
        duck_id: str | None = None,
        name: str,
        ip: str = "",
        serial: str = "",
        robot_id: str = "",
        is_simulated: bool = False,
        mark_connected: bool = False,
        select: bool = False,
    ) -> dict[str, Any]:
        with self._lock:
            clean_name = (name or "").strip()
            if not clean_name:
                raise ValueError("Name der Ente darf nicht leer sein.")
            did = _slugify_duck_id(duck_id or robot_id or clean_name)
            if did in self._ducks:
                rec = self._ducks[did]
                rec["name"] = clean_name
                if ip is not None:
                    rec["ip"] = ip.strip()
                if serial:
                    rec["serial"] = serial.strip()
                if robot_id:
                    rec["robot_id"] = robot_id.strip()
                rec["is_simulated"] = bool(is_simulated)
            else:
                rec = self._default_duck_record(
                    did,
                    name=clean_name,
                    ip=(ip or "").strip(),
                    serial=(serial or "").strip(),
                    robot_id=(robot_id or did).strip(),
                    is_simulated=is_simulated,
                )
                self._ducks[did] = rec
            if mark_connected:
                rec["last_connected_at"] = round(time.time(), 2)
            if select:
                self._active_duck_id = did
            self._persist()
            return self.get_duck(did)

    def select_duck(self, duck_id: str) -> dict[str, Any]:
        with self._lock:
            if duck_id not in self._ducks:
                raise KeyError(f"Unbekannte Ente: {duck_id}")
            self._active_duck_id = duck_id
            self._ducks[duck_id]["last_connected_at"] = round(time.time(), 2)
            self._persist()
            return self.get_duck(duck_id)

    def delete_duck(self, duck_id: str) -> bool:
        with self._lock:
            if duck_id not in self._ducks or len(self._ducks) <= 1:
                return False
            del self._ducks[duck_id]
            if self._active_duck_id == duck_id:
                self._active_duck_id = next(iter(self._ducks.keys()))
            self._persist()
            return True

    def get_duck_field(self, duck_id: str | None, field_name: str, default: Any = None) -> Any:
        rec = self.get_duck(duck_id)
        return rec.get(field_name, default)

    def set_duck_field(self, duck_id: str | None, field_name: str, value: Any) -> dict[str, Any]:
        with self._lock:
            did = duck_id or self._active_duck_id
            if did not in self._ducks:
                raise KeyError(f"Unbekannte Ente: {did}")
            self._ducks[did][field_name] = json.loads(json.dumps(value))
            self._persist()
            return self.get_duck(did)


class ControlPriorityArbiter:
    """7-level deterministic control priority arbiter with 2.5 s manual override lock."""

    def __init__(self, manual_lock_s: float = MANUAL_OVERRIDE_LOCK_S) -> None:
        self._lock = threading.RLock()
        self.manual_lock_s = float(manual_lock_s)
        self._active_owner: ControlPriority | None = None
        self._active_action: str = ""
        self._manual_lock_until: float = 0.0
        self._emergency_latched: bool = False
        self._hardware_safety_reason: str | None = None
        self._last_change_mono: float = time.monotonic()

    @staticmethod
    def _coerce_priority(source: ControlPriority | int | str) -> ControlPriority:
        if isinstance(source, ControlPriority):
            return source
        if isinstance(source, int):
            return ControlPriority(source)
        key = str(source).strip().upper()
        aliases = {
            "HARDWARE_SAFETY": ControlPriority.HARDWARE_SAFETY,
            "HARDWARE": ControlPriority.HARDWARE_SAFETY,
            "EMERGENCY_STOP": ControlPriority.EMERGENCY_STOP,
            "STOP": ControlPriority.EMERGENCY_STOP,
            "MANUAL": ControlPriority.MANUAL,
            "SKILL": ControlPriority.SKILL,
            "TRACKING": ControlPriority.TRACKING,
            "AUTONOMOUS": ControlPriority.AUTONOMOUS,
            "AI": ControlPriority.AI_AGENT,
            "AI_AGENT": ControlPriority.AI_AGENT,
        }
        if key not in aliases:
            raise ValueError(f"Unbekannte Prioritätsquelle: {source}")
        return aliases[key]

    def trigger_hardware_safety(self, reason: str = "Hardware-Schutz aktiv", now: float | None = None) -> dict[str, Any]:
        t = time.monotonic() if now is None else float(now)
        with self._lock:
            self._hardware_safety_reason = reason
            self._active_owner = ControlPriority.HARDWARE_SAFETY
            self._active_action = reason
            self._last_change_mono = t
            return {
                "granted": True,
                "priority": int(ControlPriority.HARDWARE_SAFETY),
                "label_de": PRIORITY_LABELS_DE[ControlPriority.HARDWARE_SAFETY],
                "reason": reason,
            }

    def clear_hardware_safety(self, now: float | None = None) -> dict[str, Any]:
        t = time.monotonic() if now is None else float(now)
        with self._lock:
            self._hardware_safety_reason = None
            if self._active_owner == ControlPriority.HARDWARE_SAFETY:
                self._active_owner = None
                self._active_action = ""
            self._last_change_mono = t
            return self.status(now=t)

    def trigger_emergency_stop(self, reason: str = "Not-Stopp ausgelöst", now: float | None = None) -> dict[str, Any]:
        t = time.monotonic() if now is None else float(now)
        with self._lock:
            self._emergency_latched = True
            self._manual_lock_until = 0.0
            if self._hardware_safety_reason is None:
                self._active_owner = ControlPriority.EMERGENCY_STOP
                self._active_action = reason
            self._last_change_mono = t
            return {
                "granted": True,
                "priority": int(ControlPriority.EMERGENCY_STOP),
                "label_de": PRIORITY_LABELS_DE[ControlPriority.EMERGENCY_STOP],
                "reason": reason,
                "preempted_lower": True,
            }

    def clear_emergency(self, now: float | None = None) -> dict[str, Any]:
        t = time.monotonic() if now is None else float(now)
        with self._lock:
            self._emergency_latched = False
            if self._active_owner == ControlPriority.EMERGENCY_STOP:
                self._active_owner = None
                self._active_action = ""
            self._last_change_mono = t
            return self.status(now=t)

    def notify_manual_input(self, action: str = "manual_input", now: float | None = None) -> dict[str, Any]:
        return self.request_control(ControlPriority.MANUAL, action=action, now=now)

    def request_control(
        self,
        source: ControlPriority | int | str,
        action: str = "",
        now: float | None = None,
    ) -> dict[str, Any]:
        prio = self._coerce_priority(source)
        t = time.monotonic() if now is None else float(now)
        with self._lock:
            if prio == ControlPriority.HARDWARE_SAFETY:
                return self.trigger_hardware_safety(action or "Hardware-Sicherheit", now=t)
            if prio == ControlPriority.EMERGENCY_STOP:
                return self.trigger_emergency_stop(action or "Not-Stopp", now=t)

            # Hardware safety blocks everything below level 1
            if self._hardware_safety_reason is not None:
                return {
                    "granted": False,
                    "reason": "hardware_safety_active",
                    "blocked_by": int(ControlPriority.HARDWARE_SAFETY),
                    "message_de": f"Durch Hardware-Sicherheit blockiert: {self._hardware_safety_reason}",
                }

            # Emergency stop blocks all lower priorities until cleared
            if self._emergency_latched:
                return {
                    "granted": False,
                    "reason": "emergency_stop_active",
                    "blocked_by": int(ControlPriority.EMERGENCY_STOP),
                    "message_de": "Not-Stopp aktiv – bitte zuerst wieder freigeben oder manuell neu starten.",
                }

            # Manual override 2.5 s lock blocks priorities 4..7
            if prio > ControlPriority.MANUAL and t < self._manual_lock_until:
                rem = round(self._manual_lock_until - t, 3)
                return {
                    "granted": False,
                    "reason": "manual_override_lock",
                    "blocked_by": int(ControlPriority.MANUAL),
                    "lock_remaining_s": rem,
                    "message_de": f"Manuelle Vorrang-Sperre aktiv (noch {rem:.1f} s).",
                }

            # Preempt if strictly higher priority or equal, else reject if active owner has higher priority
            if self._active_owner is not None and prio > self._active_owner:
                # Manual lock expired -> clear stale MANUAL owner so lower priorities can resume cleanly
                if self._active_owner == ControlPriority.MANUAL and t >= self._manual_lock_until:
                    self._active_owner = None
                    self._active_action = ""
                else:
                    return {
                        "granted": False,
                        "reason": "higher_priority_active",
                        "blocked_by": int(self._active_owner),
                        "message_de": f"Blockiert durch {PRIORITY_LABELS_DE[self._active_owner]}.",
                    }

            preempted = self._active_owner is not None and prio < self._active_owner
            self._active_owner = prio
            self._active_action = action
            self._last_change_mono = t
            if prio == ControlPriority.MANUAL:
                self._manual_lock_until = t + self.manual_lock_s
            return {
                "granted": True,
                "priority": int(prio),
                "label_de": PRIORITY_LABELS_DE[prio],
                "preempted": preempted,
                "manual_lock_remaining_s": round(max(0.0, self._manual_lock_until - t), 3),
            }

    def can_act(
        self,
        source: ControlPriority | int | str,
        now: float | None = None,
    ) -> bool:
        """Return True if `source` is currently permitted to act (not blocked by hardware safety, STOP, manual lock, or higher owner)."""
        prio = self._coerce_priority(source)
        t = time.monotonic() if now is None else float(now)
        with self._lock:
            if prio == ControlPriority.HARDWARE_SAFETY:
                return True
            if self._hardware_safety_reason is not None:
                return False
            if prio == ControlPriority.EMERGENCY_STOP:
                return True
            if self._emergency_latched:
                return False
            if prio > ControlPriority.MANUAL and t < self._manual_lock_until:
                return False
            if self._active_owner is not None and prio > self._active_owner:
                if self._active_owner == ControlPriority.MANUAL and t >= self._manual_lock_until:
                    return True
                return False
            return True

    def release(self, source: ControlPriority | int | str, now: float | None = None) -> dict[str, Any]:
        prio = self._coerce_priority(source)
        t = time.monotonic() if now is None else float(now)
        with self._lock:
            if self._active_owner == prio:
                self._active_owner = None
                self._active_action = ""
                self._last_change_mono = t
            return self.status(now=t)

    def status(self, now: float | None = None) -> dict[str, Any]:
        t = time.monotonic() if now is None else float(now)
        with self._lock:
            lock_rem = max(0.0, self._manual_lock_until - t)
            if self._active_owner == ControlPriority.MANUAL and lock_rem <= 0.0:
                self._active_owner = None
                self._active_action = ""
            return {
                "active_priority": int(self._active_owner) if self._active_owner is not None else None,
                "active_label_de": PRIORITY_LABELS_DE[self._active_owner] if self._active_owner is not None else "Frei",
                "active_action": self._active_action,
                "manual_lock_active": lock_rem > 0.0,
                "manual_lock_remaining_s": round(lock_rem, 3),
                "emergency_latched": self._emergency_latched,
                "hardware_safety_reason": self._hardware_safety_reason,
                "levels": [
                    {"level": int(p), "name": p.name, "label_de": PRIORITY_LABELS_DE[p]}
                    for p in ControlPriority
                ],
            }


def send_noise_rpc(
    ip: str,
    parsed: ParsedSetupCode,
    method: str,
    params: dict[str, Any] | None = None,
    port: int = WIFI_RPC_LANE_PORT,
    timeout: float = 3.0,
) -> dict[str, Any]:
    """Send a single JSON-RPC 2.0 request over Noise_NNpsk0 (TCP 9444)."""
    if not CRYPTOGRAPHY_AVAILABLE:
        return {"ok": False, "error": "cryptography_missing", "message_de": "Paket 'cryptography' fehlt."}
    sock: socket.socket | None = None
    try:
        sock = socket.create_connection((ip.strip(), port), timeout=timeout)
        sock.settimeout(timeout)
        session = NoiseNNpsk0Session.app_handshake(sock, parsed.psk, parsed.robot_id)
        req: dict[str, Any] = {"jsonrpc": "2.0", "id": 1, "method": method}
        if params:
            req["params"] = params
        payload = (json.dumps(req, ensure_ascii=False) + "\n").encode("utf-8")
        session.send_encrypted(sock, payload)
        raw_ct = NoiseNNpsk0Session.read_record(sock)
        raw_pt = session.open(raw_ct).decode("utf-8", "replace").strip()
        if not raw_pt:
            return {"ok": False, "error": "empty_reply"}
        obj = json.loads(raw_pt.splitlines()[0])
        if "error" in obj:
            return {"ok": False, "error": obj["error"], "rpc": obj}
        result = obj.get("result")
        if isinstance(result, dict) and result.get("accepted") is False:
            return {
                "ok": False,
                "accepted": False,
                "error": str(result.get("reason") or result.get("error") or "rpc_rejected"),
                "result": result,
                "rpc": obj,
            }
        return {"ok": True, "result": result, "rpc": obj}
    except Exception as exc:
        return {"ok": False, "error": str(exc)}
    finally:
        if sock is not None:
            try:
                sock.close()
            except Exception:
                pass


class OfflineCapabilityAdapter:
    """Realistic offline/simulator RPC responder for v3.0 capability discovery, settings & bindings."""

    def __init__(self, model_api: int = 3) -> None:
        self.model_api = int(model_api)
        self.mode = "walk"
        self.volume = 80
        self.flashlight = False
        self.autonomous = False
        self.laser_track = False
        self.theremin = False
        self.bindings: dict[str, str] = {
            "a": "sit_toggle",
            "b": "ground_pick",
            "x": "",
            "y": "excited",
            "lb": "yes",
            "rb": "no",
        }
        self.skills: list[dict[str, Any]] = [
            {"name": "sit_toggle", "kind": "episodic", "entry_pose": "standing", "category": "Haltung", "builtin": True, "label_de": "Hinsetzen / Aufstehen"},
            {"name": "ground_pick", "kind": "episodic", "entry_pose": "standing", "category": "Greifen", "builtin": True, "label_de": "Vom Boden aufheben"},
            {"name": "excited", "kind": "episodic", "entry_pose": "standing", "category": "Emotion", "builtin": True, "label_de": "Freuen"},
            {"name": "yes", "kind": "episodic", "entry_pose": "standing", "category": "Emotion", "builtin": True, "label_de": "Zustimmen (Ja)"},
            {"name": "no", "kind": "episodic", "entry_pose": "standing", "category": "Emotion", "builtin": True, "label_de": "Verneinen (Nein)"},
            {"name": "curious", "kind": "episodic", "entry_pose": "standing", "category": "Emotion", "builtin": True, "label_de": "Neugierig"},
            {"name": "happy", "kind": "episodic", "entry_pose": "standing", "category": "Emotion", "builtin": True, "label_de": "Fröhlich"},
            {"name": "nod", "kind": "episodic", "entry_pose": "standing", "category": "Kopf", "builtin": True, "label_de": "Nicken"},
            {"name": "head_tilt", "kind": "episodic", "entry_pose": "standing", "category": "Kopf", "builtin": True, "label_de": "Kopf schief legen"},
            {"name": "kick_left", "kind": "episodic", "entry_pose": "standing", "category": "Spielen", "builtin": True, "label_de": "Linker Kick"},
            {"name": "kick_right", "kind": "episodic", "entry_pose": "standing", "category": "Spielen", "builtin": True, "label_de": "Rechter Kick"},
        ]

    def call(self, method: str, params: dict[str, Any] | None = None) -> dict[str, Any]:
        p = params or {}
        if method == "system.info":
            return {
                "ok": True,
                "result": {
                    "hostname": "microduck-sim",
                    "firmware": "0.26.0-sim",
                    "platform": "raspberrypi-zero2w-sim",
                    "is_simulated": True,
                },
            }
        if method == "robot.modelApi":
            return {"ok": True, "result": {"model_api": self.model_api, "mouth_v1": self.model_api >= 3}}
        if method == "robot.skills":
            return {"ok": True, "result": {"skills": list(self.skills)}}
        if method == "robot.mode":
            return {"ok": True, "result": {"mode": self.mode}}
        if method == "robot.setMode":
            val = str(p.get("mode", "walk"))
            if val not in ("walk", "roller"):
                return {"ok": False, "error": f"Ungültiger Modus: {val}"}
            self.mode = val
            return {"ok": True, "result": {"mode": self.mode}}
        if method == "robot.volume":
            return {"ok": True, "result": {"volume": self.volume}}
        if method == "robot.setVolume":
            v = int(p.get("volume", self.volume))
            self.volume = max(0, min(100, v))
            return {"ok": True, "result": {"volume": self.volume}}
        if method == "robot.flashlight":
            if "on" in p:
                self.flashlight = bool(p["on"])
            elif "enabled" in p:
                self.flashlight = bool(p["enabled"])
            elif p.get("toggle"):
                self.flashlight = not self.flashlight
            return {"ok": True, "result": {"on": self.flashlight, "enabled": self.flashlight}}
        if method == "robot.autonomous":
            self.autonomous = bool(p.get("enabled", p.get("active", False)))
            return {"ok": True, "result": {"enabled": self.autonomous}}
        if method == "robot.laserTrack":
            self.laser_track = bool(p.get("enabled", p.get("active", False)))
            return {"ok": True, "result": {"enabled": self.laser_track}}
        if method == "robot.theremin":
            self.theremin = bool(p.get("enabled", p.get("active", False)))
            return {"ok": True, "result": {"enabled": self.theremin}}
        if method == "pad.status":
            return {
                "ok": True,
                "result": {
                    "connected": True,
                    "controller_type": "nintendo_pro",
                    "battery_pct": 84,
                    "mode": "move",
                },
            }
        if method == "pad.bindings":
            return {"ok": True, "result": {"bindings": dict(self.bindings)}}
        if method == "pad.bind":
            key = str(p.get("button") if "button" in p else p.get("key", "")).lower()
            skill = str(p.get("skill", ""))
            if key not in ("a", "b", "x", "y", "lb", "rb"):
                return {"ok": False, "error": f"Taste '{key}' ist geschützt oder unbekannt."}
            self.bindings[key] = skill
            return {"ok": True, "result": {"button": key, "key": key, "skill": skill, "bindings": dict(self.bindings)}}
        if method == "detector.check":
            return {
                "ok": True,
                "result": {
                    "available": True,
                    "detectors": ["person", "duck"],
                    "native_follow": True,
                },
            }
        if method == "policy.fetch":
            return {"ok": True, "result": {"fetched": True, "repo_id": p.get("repo_id", ""), "name": p.get("name", "")}}
        if method == "robot.setSkill":
            name = str(p.get("name", "")).strip()
            if not name:
                return {"ok": False, "error": "Skill-Name fehlt"}
            self.skills = [s for s in self.skills if s["name"] != name]
            self.skills.append(
                {
                    "name": name,
                    "kind": str(p.get("kind", "episodic")),
                    "entry_pose": str(p.get("entry_pose", "standing")),
                    "category": str(p.get("category", "Community")),
                    "builtin": False,
                    "label_de": str(p.get("label_de", name)),
                    "mouth": p.get("mouth", "none"),
                    "command_min": p.get("command_min"),
                    "command_max": p.get("command_max"),
                }
            )
            return {"ok": True, "result": {"installed": name}}
        if method == "robot.removeSkill":
            name = str(p.get("name", "")).strip()
            before = len(self.skills)
            self.skills = [s for s in self.skills if s["name"] != name or s.get("builtin")]
            return {"ok": True, "result": {"removed": name, "changed": len(self.skills) != before}}
        if method == "robot.do":
            return {"ok": True, "result": {"executed": p.get("skill", ""), "params": p, "simulated": True}}
        return {"ok": True, "result": {"method": method, "params": p, "simulated": True}}


class RobotCapabilityDiscovery:
    """Discovers Microduck capabilities via Noise NNpsk0 RPCs or realistic offline adapter."""

    RPC_METHODS = (
        "system.info",
        "robot.modelApi",
        "robot.skills",
        "robot.mode",
        "robot.volume",
        "pad.status",
        "detector.check",
    )

    def __init__(self, offline_adapter: OfflineCapabilityAdapter | None = None) -> None:
        self.offline_adapter = offline_adapter or OfflineCapabilityAdapter()
        self.last_capabilities: dict[str, Any] = {}

    def discover(
        self,
        *,
        ip: str = "",
        setup_code: str = "",
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
        port: int = WIFI_RPC_LANE_PORT,
        timeout: float = 2.5,
    ) -> dict[str, Any]:
        parsed = PollenSetupCodeParser.parse(setup_code) if setup_code else None
        is_simulated = False

        if rpc_caller is not None:
            caller = rpc_caller
        elif ip.strip() and parsed is not None:
            def caller(m: str, p: dict[str, Any] | None = None) -> dict[str, Any]:
                return send_noise_rpc(ip.strip(), parsed, m, p, port=port, timeout=timeout)
        else:
            is_simulated = True
            caller = self.offline_adapter.call

        results: dict[str, Any] = {}
        errors: dict[str, str] = {}
        any_ok = False
        for method in self.RPC_METHODS:
            res = caller(method, None)
            if res.get("ok"):
                any_ok = True
                results[method] = res.get("result") or {}
            else:
                errors[method] = str(res.get("error", "rpc_failed"))

        # Graceful offline fallback if live host unreachable
        if not any_ok and not is_simulated and rpc_caller is None:
            is_simulated = True
            for method in self.RPC_METHODS:
                res = self.offline_adapter.call(method, None)
                results[method] = res.get("result") or {}

        model_api_obj = results.get("robot.modelApi") or {}
        model_api = int(model_api_obj.get("model_api", 1) or 1)
        sys_info = results.get("system.info") or {}
        skills_raw = (results.get("robot.skills") or {}).get("skills", [])
        mode_val = str((results.get("robot.mode") or {}).get("mode", "walk"))
        vol_val = int((results.get("robot.volume") or {}).get("volume", 80))
        pad_info = results.get("pad.status") or {}
        det_info = results.get("detector.check") or {}

        cap = {
            "ok": True,
            "connected": any_ok or is_simulated,
            "is_simulated": bool(is_simulated or sys_info.get("is_simulated", False)),
            "firmware_version": str(sys_info.get("firmware", "unbekannt")),
            "hostname": str(sys_info.get("hostname", "")),
            "model_api": model_api,
            "supports_mouth_v1": model_api >= 3,
            "supports_recurrent": model_api >= 2,
            "skills": skills_raw if isinstance(skills_raw, list) else [],
            "mode": mode_val,
            "volume": vol_val,
            "pad": pad_info,
            "detectors": det_info.get("detectors", []) if isinstance(det_info, dict) else [],
            "supports_native_follow": bool(det_info.get("native_follow", False) or "person" in (det_info.get("detectors") or [])),
            "checked_at": round(time.time(), 2),
            "errors": errors,
        }
        self.last_capabilities = cap
        return cap


def generate_robotctl_list_command() -> str:
    """Safe read-only command to list robotd.toml configuration via robotctl."""
    return "robotctl configure --list --json"


def generate_robotctl_set_command(key: str, value: Any) -> str:
    """Generate a strictly validated, shell-escaped `sudo robotctl configure` command."""
    if not SAFE_KEY_RE.match(key or ""):
        raise ValueError(f"Ungültiger Konfigurationsschlüssel: {key!r}")
    if isinstance(value, bool):
        val_str = "true" if value else "false"
    elif isinstance(value, (int, float)):
        if isinstance(value, float) and not math.isfinite(value):
            raise ValueError("Nicht-endlicher Zahlenwert (NaN/Inf) unzulässig.")
        val_str = str(value)
    else:
        raw = str(value)
        if any(ch in raw for ch in ("\n", "\r", "\x00", ";", "`", "$")):
            raise ValueError("Ungültige Zeichen im Konfigurationswert.")
        val_str = raw
    return f"sudo robotctl configure {shlex.quote(key)} {shlex.quote(val_str)}"


class RobotSettingsManager:
    """Loads `shared/contract/robot_settings_schema.json` and manages per-duck settings with RPC read-back & SSH commands."""

    def __init__(
        self,
        duck_store: SavedDuckStore,
        schema_path: Path = SETTINGS_SCHEMA_PATH,
    ) -> None:
        self.duck_store = duck_store
        self.schema_path = Path(schema_path)
        self.schema: dict[str, Any] = json.loads(self.schema_path.read_text(encoding="utf-8"))
        self._index: dict[str, dict[str, Any]] = {}
        for sec in self.schema.get("sections", []):
            for item in sec.get("settings", []):
                self._index[item["key"]] = {**item, "section_id": sec["id"], "section_title_de": sec["title_de"]}

    def list_schema_keys(self) -> list[str]:
        return list(self._index.keys())

    def get_definition(self, key: str) -> dict[str, Any] | None:
        return self._index.get(key)

    def _coerce_and_validate(self, defn: dict[str, Any], value: Any) -> tuple[bool, Any, str]:
        stype = defn.get("type")
        if stype == "boolean":
            if isinstance(value, bool):
                return True, value, ""
            if isinstance(value, str) and value.lower() in ("true", "false", "1", "0"):
                return True, value.lower() in ("true", "1"), ""
            return False, None, f"{defn['label_de']} erwartet einen Wahrheitswert (An/Aus)."
        if stype == "int":
            if isinstance(value, bool):
                return False, None, f"{defn['label_de']} erwartet eine ganze Zahl."
            try:
                iv = int(value)
            except Exception:
                return False, None, f"{defn['label_de']} erwartet eine ganze Zahl."
            lo, hi = defn.get("min"), defn.get("max")
            if lo is not None and iv < lo:
                return False, None, f"{defn['label_de']} ({iv}) liegt unter dem Minimum ({lo})."
            if hi is not None and iv > hi:
                return False, None, f"{defn['label_de']} ({iv}) liegt über dem Maximum ({hi})."
            return True, iv, ""
        if stype == "float":
            if isinstance(value, bool):
                return False, None, f"{defn['label_de']} erwartet eine Zahl."
            try:
                fv = float(value)
            except Exception:
                return False, None, f"{defn['label_de']} erwartet eine Zahl."
            if not math.isfinite(fv):
                return False, None, f"{defn['label_de']} erfordert eine endliche Zahl (kein NaN/Inf)."
            lo, hi = defn.get("min"), defn.get("max")
            if lo is not None and fv < float(lo) - 1e-9:
                return False, None, f"{defn['label_de']} ({fv}) liegt unter dem Minimum ({lo})."
            if hi is not None and fv > float(hi) + 1e-9:
                return False, None, f"{defn['label_de']} ({fv}) liegt über dem Maximum ({hi})."
            return True, round(fv, 4), ""
        if stype == "enum":
            valid = [o["value"] for o in defn.get("options", [])]
            sv = str(value)
            if sv not in valid:
                return False, None, f"Ungültiger Wert '{sv}' für {defn['label_de']} (erlaubt: {', '.join(valid)})."
            return True, sv, ""
        return True, value, ""

    def get_values(self, duck_id: str | None = None) -> dict[str, Any]:
        stored = self.duck_store.get_duck_field(duck_id, "settings", {}) or {}
        merged: dict[str, Any] = {}
        for key, defn in self._index.items():
            merged[key] = stored.get(key, defn.get("default"))
        return merged

    def detect_conflicts(self, duck_id: str | None = None) -> list[dict[str, Any]]:
        vals = self.get_values(duck_id)
        conflicts: list[dict[str, Any]] = []
        if vals.get("follow.walk") and not vals.get("follow.enabled"):
            conflicts.append(
                {
                    "id": "follow_walk_without_enabled",
                    "keys": ["follow.walk", "follow.enabled"],
                    "severity": "warning",
                    "message_de": "„Automatisches Hinterherlaufen“ ist aktiv, aber „Native Verfolgung“ ist ausgeschaltet.",
                }
            )
        if vals.get("robot.autonomous") and vals.get("follow.walk"):
            conflicts.append(
                {
                    "id": "autonomous_and_follow_walk",
                    "keys": ["robot.autonomous", "follow.walk"],
                    "severity": "warning",
                    "message_de": "Autonomes Erkunden und Hinterherlaufen sind gleichzeitig aktiv – das kann sich gegenseitig überschreiben.",
                }
            )
        if vals.get("robot.autonomous") and vals.get("robot.laserTrack"):
            conflicts.append(
                {
                    "id": "autonomous_and_laser",
                    "keys": ["robot.autonomous", "robot.laserTrack"],
                    "severity": "warning",
                    "message_de": "Autonomes Erkunden und Laser-Verfolgung konkurrieren um die Fortbewegung.",
                }
            )
        if vals.get("robot.mode") == "roller" and vals.get("robot.autonomous"):
            conflicts.append(
                {
                    "id": "roller_and_autonomous",
                    "keys": ["robot.mode", "robot.autonomous"],
                    "severity": "warning",
                    "message_de": "Im Rollenmodus (roller) sollte Autonomes Erkunden nur auf sehr glattem, freiem Boden laufen.",
                }
            )
        return conflicts

    def get_settings_bundle(
        self,
        duck_id: str | None = None,
        capabilities: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        did = duck_id or self.duck_store.get_active_duck_id()
        vals = self.get_values(did)
        sections_out = []
        for sec in self.schema.get("sections", []):
            items = []
            for item in sec.get("settings", []):
                k = item["key"]
                entry = dict(item)
                entry["value"] = vals[k]
                entry["is_default"] = vals[k] == item.get("default")
                if item.get("transport") == "robotd_toml_ssh":
                    entry["ssh_command"] = generate_robotctl_set_command(k, vals[k])
                if item.get("requires_detector") and capabilities:
                    dets = capabilities.get("detectors") or []
                    entry["detector_available"] = item["requires_detector"] in dets
                items.append(entry)
            sections_out.append({**sec, "settings": items})
        return {
            "ok": True,
            "duck_id": did,
            "sections": sections_out,
            "values": vals,
            "conflicts": self.detect_conflicts(did),
            "ssh_list_command": generate_robotctl_list_command(),
        }

    def _rpc_params_for_key(self, key: str, value: Any) -> dict[str, Any]:
        if key == "robot.volume":
            return {"volume": int(value)}
        if key == "robot.mode":
            return {"mode": str(value)}
        if key == "robot.flashlight":
            return {"on": bool(value)}
        if key in ("robot.autonomous", "robot.laserTrack", "robot.theremin"):
            return {"enabled": bool(value), "active": bool(value)}
        return {"value": value}

    def _extract_readback_value(self, key: str, rpc_res: dict[str, Any]) -> Any:
        res = rpc_res.get("result")
        if not isinstance(res, dict):
            return res
        if key == "robot.volume" and "volume" in res:
            return int(res["volume"])
        if key == "robot.mode" and "mode" in res:
            return str(res["mode"])
        if key == "robot.flashlight":
            if "on" in res:
                return bool(res["on"])
            if "enabled" in res:
                return bool(res["enabled"])
        if "enabled" in res:
            return bool(res["enabled"])
        return res

    def set_setting(
        self,
        duck_id: str | None,
        key: str,
        value: Any,
        *,
        safety_confirmed: bool = False,
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        defn = self._index.get(key)
        if defn is None:
            return {"ok": False, "error": f"Unbekannte Einstellung: {key}"}

        ok, clean_val, err = self._coerce_and_validate(defn, value)
        if not ok:
            return {"ok": False, "error": err, "key": key}

        if defn.get("safety_confirm") and bool(clean_val) is True and not safety_confirmed:
            return {
                "ok": False,
                "error": "safety_confirmation_required",
                "key": key,
                "message_de": f"Für „{defn['label_de']}“ ist eine ausdrückliche Sicherheitsbestätigung erforderlich.",
            }

        did = duck_id or self.duck_store.get_active_duck_id()
        transport = defn.get("transport", "app_local")
        rpc_written = False
        verified = False
        readback_value = clean_val
        readback_conflict = False
        ssh_command: str | None = None

        if transport == "rpc" and rpc_caller is not None:
            rpc_set = defn.get("rpc_set")
            if rpc_set:
                wres = rpc_caller(rpc_set, self._rpc_params_for_key(key, clean_val))
                wres_payload = wres.get("result")
                rejected = (
                    (not wres.get("ok"))
                    or wres.get("accepted") is False
                    or (isinstance(wres_payload, dict) and wres_payload.get("accepted") is False)
                )
                if rejected:
                    reason = (
                        (wres_payload.get("reason") if isinstance(wres_payload, dict) else None)
                        or wres.get("error")
                        or "rpc_rejected"
                    )
                    return {
                        "ok": False,
                        "key": key,
                        "accepted": False,
                        "error": str(reason),
                        "message_de": f"RPC-Schreiben für {defn['label_de']} vom Roboter abgelehnt ({reason}).",
                    }
                rpc_written = True
                # Read-back verification when rpc_get exists, else verify from write reply
                rpc_get = defn.get("rpc_get")
                if rpc_get:
                    rres = rpc_caller(rpc_get, None)
                    if rres.get("ok"):
                        readback_value = self._extract_readback_value(key, rres)
                        verified = readback_value == clean_val
                        readback_conflict = not verified
                else:
                    readback_value = self._extract_readback_value(key, wres)
                    verified = readback_value == clean_val
                    readback_conflict = not verified
        elif transport == "robotd_toml_ssh":
            ssh_command = generate_robotctl_set_command(key, clean_val)
            verified = True  # Stored locally & safe command generated
        else:
            verified = True

        stored = self.duck_store.get_duck_field(did, "settings", {}) or {}
        stored[key] = readback_value if (rpc_written and verified) else clean_val
        self.duck_store.set_duck_field(did, "settings", stored)

        return {
            "ok": True,
            "duck_id": did,
            "key": key,
            "value": stored[key],
            "requested_value": clean_val,
            "transport": transport,
            "rpc_written": rpc_written,
            "verified": verified,
            "readback_value": readback_value,
            "readback_conflict": readback_conflict,
            "ssh_command": ssh_command,
            "requires_restart": defn.get("requires_restart"),
            "conflicts": self.detect_conflicts(did),
            "message_de": (
                f"Warnung: Rücklesewert ({readback_value}) weicht vom Zielwert ({clean_val}) ab."
                if readback_conflict
                else f"„{defn['label_de']}“ gespeichert."
            ),
        }

    def reset_setting(
        self,
        duck_id: str | None,
        key: str,
        *,
        rpc_caller: Callable[[str, dict[str, Any] | None], dict[str, Any]] | None = None,
    ) -> dict[str, Any]:
        defn = self._index.get(key)
        if defn is None:
            return {"ok": False, "error": f"Unbekannte Einstellung: {key}"}
        default_val = defn.get("default")
        return self.set_setting(
            duck_id,
            key,
            default_val,
            safety_confirmed=True,
            rpc_caller=rpc_caller,
        )
