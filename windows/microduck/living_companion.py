"""Microduck v4.0 Living Companion Engines (100% Local-First & Deterministic Safety).

Provides five cohesive, thread-safe companion engines:
  1. ReconnectSupervisor: Exponential backoff (1s -> 2s -> 4s -> 8s -> 16s -> max 30s),
     explicit phases (idle, connecting, connected, reconnecting, offline), invokes
     `on_cancel_motion` on disconnect and NEVER replays old motion commands.
  2. WakeWordMatcher: Multilingual wake-word matcher (de/en/fr/es/zh) extracting
     trailing commands cleanly.
  3. ProactivePetEngine: Restrained DuFlex background companion engine respecting
     ControlPriorityArbiter (AUTONOMOUS priority), quiet hours (22:00-07:00),
     cooldowns (45 s speech, 18 s silent gesture), active conversation suppression,
     and NEVER emitting walking/locomotion commands.
  4. VisualObjectMatcher: 100% offline 96-D spatial HSV + edge-orientation descriptor
     from RGB/PIL/JPEG images (numpy-accelerated with pure-Python fallback), cosine
     similarity matching, plus deterministic HSV detector for the 4 Bambu Lab A1
     3D-printed play tokens (red_cube, blue_cup, yellow_star, green_ring).
  5. SpeechPlayEngine: Decoupled 4-activity playful speech & 3D-toy engine
     (vocab_explorer, verbal_instructions, story_starter, memory_3d) with 5-language
     prompts and an explicit non-therapeutic disclaimer.
"""
from __future__ import annotations

import base64
import colorsys
from dataclasses import dataclass, field
from datetime import datetime
from enum import Enum
import io
import math
import re
import threading
import time
from typing import Any, Callable

from .robot_capabilities import ControlPriority, ControlPriorityArbiter
from .safety import OperatingLevel

try:
    import numpy as np  # type: ignore

    NUMPY_AVAILABLE = True
except Exception:  # pragma: no cover
    np = None  # type: ignore
    NUMPY_AVAILABLE = False

try:
    from PIL import Image  # type: ignore

    PIL_AVAILABLE = True
except Exception:  # pragma: no cover
    Image = None  # type: ignore
    PIL_AVAILABLE = False


# ──────────────────────────────────────────────────────────────────────────────
# 1. ReconnectSupervisor
# ──────────────────────────────────────────────────────────────────────────────


class ReconnectPhase(str, Enum):
    IDLE = "idle"
    CONNECTING = "connecting"
    CONNECTED = "connected"
    RECONNECTING = "reconnecting"
    OFFLINE = "offline"


class ReconnectSupervisor:
    """Exponential-backoff reconnect supervisor that cancels motion & NEVER replays old commands."""

    BACKOFF_BASE_S: float = 1.0
    BACKOFF_MAX_S: float = 30.0

    def __init__(
        self,
        *,
        auto_reconnect: bool = True,
        on_cancel_motion: Callable[[str], None] | None = None,
        base_delay_s: float = 1.0,
        max_delay_s: float = 30.0,
    ) -> None:
        self._lock = threading.RLock()
        self._phase: ReconnectPhase = ReconnectPhase.IDLE
        self._auto_reconnect: bool = bool(auto_reconnect)
        self._on_cancel_motion = on_cancel_motion
        self._base_delay_s = max(0.5, float(base_delay_s))
        self._max_delay_s = max(self._base_delay_s, float(max_delay_s))
        self._attempt: int = 0
        self._next_delay_s: float = 0.0
        self._cancel_count: int = 0
        self._dropped_motion_count: int = 0
        self._pending_motion_queue: list[dict[str, Any]] = []
        self._last_error: str = ""
        self._last_change_ts: float = time.time()

    @property
    def phase(self) -> ReconnectPhase:
        with self._lock:
            return self._phase

    @property
    def auto_reconnect(self) -> bool:
        with self._lock:
            return self._auto_reconnect

    def compute_backoff_s(self, attempt_index: int) -> float:
        """Compute deterministic exponential backoff: 1s -> 2s -> 4s -> 8s -> 16s -> max 30s."""
        idx = max(0, int(attempt_index))
        delay = self._base_delay_s * (2 ** min(idx, 10))
        return min(self._max_delay_s, delay)

    def set_auto_reconnect(self, enabled: bool) -> dict[str, Any]:
        with self._lock:
            self._auto_reconnect = bool(enabled)
            if not self._auto_reconnect and self._phase == ReconnectPhase.RECONNECTING:
                self._phase = ReconnectPhase.OFFLINE
                self._next_delay_s = 0.0
            self._last_change_ts = time.time()
            return self.snapshot()

    def track_in_flight_motion(self, command: dict[str, Any]) -> None:
        """Register an active motion command so it can be explicitly discarded on disconnect."""
        with self._lock:
            self._pending_motion_queue.append(dict(command))

    def _discard_motion_and_notify(self, reason: str) -> None:
        dropped = len(self._pending_motion_queue)
        self._pending_motion_queue.clear()
        self._dropped_motion_count += dropped
        self._cancel_count += 1
        cb = self._on_cancel_motion
        if cb is not None:
            try:
                cb(reason)
            except Exception:
                pass

    def begin_connect(self) -> dict[str, Any]:
        with self._lock:
            self._phase = ReconnectPhase.CONNECTING
            self._last_error = ""
            self._last_change_ts = time.time()
            return self.snapshot()

    def on_connected(self) -> dict[str, Any]:
        """Mark connection healthy. Never replays previously discarded motion commands."""
        with self._lock:
            self._phase = ReconnectPhase.CONNECTED
            self._attempt = 0
            self._next_delay_s = 0.0
            self._last_error = ""
            # Explicitly ensure queue is empty on fresh connect — NEVER replay stale commands
            if self._pending_motion_queue:
                self._dropped_motion_count += len(self._pending_motion_queue)
                self._pending_motion_queue.clear()
            self._last_change_ts = time.time()
            return self.snapshot()

    def on_disconnect(self, reason: str = "connection_lost") -> dict[str, Any]:
        """Cancel motion immediately, discard queued commands, and schedule exponential backoff."""
        with self._lock:
            self._last_error = str(reason or "connection_lost")
            self._discard_motion_and_notify(self._last_error)
            if self._auto_reconnect:
                self._next_delay_s = self.compute_backoff_s(self._attempt)
                self._attempt += 1
                self._phase = ReconnectPhase.RECONNECTING
            else:
                self._next_delay_s = 0.0
                self._phase = ReconnectPhase.OFFLINE
            self._last_change_ts = time.time()
            return self.snapshot()

    def on_reconnect_failed(self, reason: str = "reconnect_failed") -> dict[str, Any]:
        """Advance backoff on failed reconnect attempt (1s -> 2s -> 4s -> 8s -> 16s -> 30s)."""
        with self._lock:
            self._last_error = str(reason or "reconnect_failed")
            if self._pending_motion_queue:
                self._dropped_motion_count += len(self._pending_motion_queue)
                self._pending_motion_queue.clear()
            if self._auto_reconnect:
                self._next_delay_s = self.compute_backoff_s(self._attempt)
                self._attempt += 1
                self._phase = ReconnectPhase.RECONNECTING
            else:
                self._next_delay_s = 0.0
                self._phase = ReconnectPhase.OFFLINE
            self._last_change_ts = time.time()
            return self.snapshot()

    def mark_offline(self, reason: str = "manual_offline") -> dict[str, Any]:
        with self._lock:
            self._last_error = str(reason or "manual_offline")
            self._discard_motion_and_notify(self._last_error)
            self._phase = ReconnectPhase.OFFLINE
            self._attempt = 0
            self._next_delay_s = 0.0
            self._last_change_ts = time.time()
            return self.snapshot()

    def reset_idle(self) -> dict[str, Any]:
        with self._lock:
            self._phase = ReconnectPhase.IDLE
            self._attempt = 0
            self._next_delay_s = 0.0
            self._last_error = ""
            self._pending_motion_queue.clear()
            self._last_change_ts = time.time()
            return self.snapshot()

    def snapshot(self) -> dict[str, Any]:
        with self._lock:
            return {
                "phase": self._phase.value,
                "auto_reconnect": self._auto_reconnect,
                "attempt": self._attempt,
                "next_delay_s": self._next_delay_s,
                "cancel_count": self._cancel_count,
                "dropped_motion_count": self._dropped_motion_count,
                "replayed_commands": 0,  # Hard safety invariant: NEVER replays old motion
                "pending_motion_count": len(self._pending_motion_queue),
                "last_error": self._last_error,
                "last_change_ts": round(self._last_change_ts, 2),
            }


# ──────────────────────────────────────────────────────────────────────────────
# 2. WakeWordMatcher (de / en / fr / es / zh)
# ──────────────────────────────────────────────────────────────────────────────


WAKE_WORDS_BY_LANG: dict[str, tuple[str, ...]] = {
    "de": ("hey microduck", "hallo microduck", "hey ente", "hallo ente", "kleine ente", "microduck", "mikroente", "ente"),
    "en": ("hey microduck", "hi microduck", "hey duck", "hi duck", "hello duck", "little duck", "microduck", "duck"),
    "fr": ("salut microduck", "coucou microduck", "salut canard", "coucou canard", "hey canard", "petit canard", "microduck", "canard"),
    "es": ("hola microduck", "oye microduck", "hola pato", "oye pato", "hey pato", "patito", "microduck", "pato"),
    "zh": ("你好小鸭子", "嘿小鸭子", "你好小鸭", "嘿小鸭", "小鸭子", "小鸭", "鸭子", "microduck"),
}


@dataclass
class WakeWordMatch:
    matched: bool
    wake_word: str | None = None
    language: str | None = None
    command: str = ""
    raw_text: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {
            "matched": self.matched,
            "wake_word": self.wake_word,
            "language": self.language,
            "command": self.command,
            "raw_text": self.raw_text,
        }


class WakeWordMatcher:
    """Multilingual wake-word detector (de/en/fr/es/zh) with trailing command extraction."""

    _LEADING_TRIM_RE = re.compile(r"^[\s,.:;!?，。：；！？\-–—\"'„“]+")
    _TRAILING_TRIM_RE = re.compile(r"[\s]+$")

    def __init__(self, custom_wake_word: str | None = None) -> None:
        self.custom_wake_word = (custom_wake_word or "").strip()

    @staticmethod
    def _is_cjk(text: str) -> bool:
        return any("\u4e00" <= ch <= "\u9fff" for ch in text)

    def _try_phrase(self, raw: str, phrase: str) -> str | None:
        if not phrase:
            return None
        stripped = self._LEADING_TRIM_RE.sub("", raw)
        if not stripped:
            return None
        if self._is_cjk(phrase):
            if stripped.startswith(phrase):
                rest = stripped[len(phrase):]
                return self._LEADING_TRIM_RE.sub("", rest).strip()
            return None
        # Word-boundary prefix match (case-insensitive)
        pat = re.compile(
            r"^" + re.escape(phrase) + r"(?=$|[\s,.:;!?，。：；！？\-–—])",
            re.IGNORECASE,
        )
        m = pat.match(stripped)
        if not m:
            return None
        rest = stripped[m.end():]
        return self._LEADING_TRIM_RE.sub("", rest).strip()

    def match(self, text: str, preferred_lang: str | None = None) -> WakeWordMatch:
        raw = (text or "").strip()
        if not raw:
            return WakeWordMatch(matched=False, raw_text=raw)

        # 1. Check custom wake word first if configured
        if self.custom_wake_word:
            rest = self._try_phrase(raw, self.custom_wake_word)
            if rest is not None:
                return WakeWordMatch(
                    matched=True,
                    wake_word=self.custom_wake_word,
                    language=preferred_lang or "custom",
                    command=rest,
                    raw_text=raw,
                )

        # 2. Order languages with preferred_lang first
        order: list[str] = []
        if preferred_lang and preferred_lang.lower() in WAKE_WORDS_BY_LANG:
            order.append(preferred_lang.lower())
        for lang in ("de", "en", "fr", "es", "zh"):
            if lang not in order:
                order.append(lang)

        for lang in order:
            # Longest phrases first so "hey ente" matches before "ente"
            for phrase in WAKE_WORDS_BY_LANG[lang]:
                rest = self._try_phrase(raw, phrase)
                if rest is not None:
                    return WakeWordMatch(
                        matched=True,
                        wake_word=phrase,
                        language=lang,
                        command=rest,
                        raw_text=raw,
                    )

        return WakeWordMatch(matched=False, command=raw, raw_text=raw)


# ──────────────────────────────────────────────────────────────────────────────
# 3. ProactivePetEngine (Restrained DuFlex Companion)
# ──────────────────────────────────────────────────────────────────────────────


SAFE_PROACTIVE_GESTURES: frozenset[str] = frozenset({
    "head_tilt",
    "curious",
    "nod",
    "look_center",
    "happy",
    "quack",
})

FORBIDDEN_WALK_COMMANDS: frozenset[str] = frozenset({
    "walk",
    "move",
    "robot.move",
    "follow_walk",
    "sit_toggle",
    "stand",
    "soccer",
    "autonomous",
})


class ProactivePetEngine:
    """Restrained DuFlex background companion engine respecting ControlPriorityArbiter.

    Safety guarantees:
      - Runs strictly at ControlPriority.AUTONOMOUS (priority 6).
      - Yields immediately to STOPP (emergency_latched), hardware safety, manual lock,
        active skills, active attention tracking, or active conversation.
      - Enforces quiet hours (default 22:00 - 07:00).
      - Enforces cooldowns: 45 s between spoken initiatives, 18 s between silent gestures.
      - NEVER emits walking/locomotion commands.
    """

    def __init__(
        self,
        arbiter: ControlPriorityArbiter,
        *,
        enabled: bool = True,
        quiet_start_hour: int = 22,
        quiet_end_hour: int = 7,
        speech_cooldown_s: float = 45.0,
        gesture_cooldown_s: float = 18.0,
    ) -> None:
        self._lock = threading.RLock()
        self.arbiter = arbiter
        self.enabled: bool = bool(enabled)
        self.quiet_start_hour: int = int(quiet_start_hour)
        self.quiet_end_hour: int = int(quiet_end_hour)
        self.speech_cooldown_s: float = float(speech_cooldown_s)
        self.gesture_cooldown_s: float = float(gesture_cooldown_s)

        self._last_speech_ts: float = -1e9
        self._last_gesture_ts: float = -1e9
        self._last_tick_ts: float = 0.0
        self._last_decision: dict[str, Any] = {
            "mode": "stay_silent",
            "gesture": None,
            "utterance": None,
            "reason": "initialized",
            "walk_command": False,
        }
        self._actions_emitted: int = 0

    def is_quiet_hours(self, hour_24: int) -> bool:
        h = int(hour_24) % 24
        if self.quiet_start_hour > self.quiet_end_hour:
            return h >= self.quiet_start_hour or h < self.quiet_end_hour
        return self.quiet_start_hour <= h < self.quiet_end_hour

    def set_enabled(self, enabled: bool) -> dict[str, Any]:
        with self._lock:
            self.enabled = bool(enabled)
            if not self.enabled:
                self.arbiter.release(ControlPriority.AUTONOMOUS)
            return self.snapshot()

    def _silent(self, reason: str, factors: list[str] | None = None) -> dict[str, Any]:
        dec = {
            "mode": "stay_silent",
            "gesture": None,
            "utterance": None,
            "reason": reason,
            "walk_command": False,
            "factors": factors or [reason],
        }
        self._last_decision = dec
        return dec

    def tick(
        self,
        now: float | None = None,
        *,
        hour_24: int | None = None,
        scene_novelty: float = 0.0,
        person_present: bool = False,
        known_name: str | None = None,
        conversation_active: bool = False,
        mic_muted: bool = False,
        connected: bool = True,
        operating_level: int = 2,
    ) -> dict[str, Any]:
        t = time.monotonic() if now is None else float(now)
        hr = datetime.now().hour if hour_24 is None else int(hour_24) % 24

        with self._lock:
            self._last_tick_ts = t
            if not self.enabled:
                return self._silent("disabled")
            if not connected:
                return self._silent("disconnected")
            if conversation_active:
                return self._silent("conversation_active")
            if self.is_quiet_hours(hr):
                return self._silent("quiet_hours", [f"hour={hr}", f"quiet={self.quiet_start_hour}:00-{self.quiet_end_hour}:00"])
            if int(operating_level) < int(OperatingLevel.SEATED_COMPANION.value):
                return self._silent("diagnostic_mode", [f"level={operating_level}"])

            # Respect ControlPriorityArbiter strictly at AUTONOMOUS level
            arb_status = self.arbiter.status(now=t)
            if arb_status.get("hardware_safety_reason"):
                return self._silent("hardware_safety_active")
            if arb_status.get("emergency_latched"):
                return self._silent("emergency_stop_active")
            if not self.arbiter.can_act(ControlPriority.AUTONOMOUS, now=t):
                return self._silent(
                    "arbiter_preempted",
                    [f"blocked_by={arb_status.get('active_label_de', 'higher_priority')}"],
                )

            speech_ready = (t - self._last_speech_ts) >= self.speech_cooldown_s and (not mic_muted)
            gesture_ready = (t - self._last_gesture_ts) >= self.gesture_cooldown_s

            novelty = max(0.0, min(1.0, float(scene_novelty)))
            chosen_mode = "stay_silent"
            chosen_gesture: str | None = None
            chosen_utterance: str | None = None
            reason = "restraint"

            if novelty >= 0.65:
                if speech_ready:
                    chosen_mode = "speak_and_gesture"
                    chosen_gesture = "curious"
                    chosen_utterance = "Oh, was ist denn da Neues? Zeig mal her!"
                    reason = "novelty_speech"
                elif gesture_ready:
                    chosen_mode = "body_language_only"
                    chosen_gesture = "curious"
                    reason = "novelty_silent_gesture"
                else:
                    return self._silent("cooldown_active")
            elif person_present:
                if novelty >= 0.35 and speech_ready:
                    chosen_mode = "speak_and_gesture"
                    chosen_gesture = "happy"
                    who = f" {known_name.strip()}" if (known_name and known_name.strip()) else ""
                    chosen_utterance = f"Hallo{who}! Alles gut bei dir?"
                    reason = "social_greeting"
                elif gesture_ready:
                    chosen_mode = "body_language_only"
                    chosen_gesture = "head_tilt"
                    reason = "subtle_presence_gesture"
                else:
                    return self._silent("cooldown_active")
            else:
                return self._silent("restraint")

            # Hard invariant: gesture MUST be in SAFE_PROACTIVE_GESTURES and NEVER a walk command
            if chosen_gesture is not None:
                if chosen_gesture not in SAFE_PROACTIVE_GESTURES or chosen_gesture in FORBIDDEN_WALK_COMMANDS:
                    return self._silent("unsafe_gesture_blocked")

            # Claim AUTONOMOUS briefly and release immediately after scheduling safe micro-gesture
            grant = self.arbiter.request_control(ControlPriority.AUTONOMOUS, action=f"proactive:{reason}", now=t)
            if not grant.get("granted"):
                return self._silent(str(grant.get("reason", "arbiter_denied")))
            try:
                self._last_gesture_ts = t
                if chosen_mode == "speak_and_gesture" and chosen_utterance:
                    self._last_speech_ts = t
                self._actions_emitted += 1
                dec = {
                    "mode": chosen_mode,
                    "gesture": chosen_gesture,
                    "utterance": chosen_utterance,
                    "reason": reason,
                    "walk_command": False,
                    "priority": int(ControlPriority.AUTONOMOUS),
                    "factors": [f"novelty={novelty:.2f}", f"person={person_present}", f"hour={hr}"],
                }
                self._last_decision = dec
                return dec
            finally:
                self.arbiter.release(ControlPriority.AUTONOMOUS, now=t)

    def snapshot(self) -> dict[str, Any]:
        with self._lock:
            return {
                "enabled": self.enabled,
                "quiet_hours": f"{self.quiet_start_hour:02d}:00-{self.quiet_end_hour:02d}:00",
                "speech_cooldown_s": self.speech_cooldown_s,
                "gesture_cooldown_s": self.gesture_cooldown_s,
                "actions_emitted": self._actions_emitted,
                "last_decision": dict(self._last_decision),
            }


# ──────────────────────────────────────────────────────────────────────────────
# 4. VisualObjectMatcher (96-D Offline Spatial HSV + Edge-Orientation + Bambu A1)
# ──────────────────────────────────────────────────────────────────────────────


BAMBU_A1_PLAY_TOKENS: dict[str, dict[str, Any]] = {
    "red_cube": {
        "token_id": "red_cube",
        "color_hex": "#e11d48",
        "rgb_ref": (220, 32, 48),
        "labels": {
            "de": "Roter Würfel",
            "en": "Red Cube",
            "fr": "Cube Rouge",
            "es": "Cubo Rojo",
            "zh": "红色方块",
        },
        "shape": "cube",
        "stl_hint": "bambu_a1_red_cube_40mm.stl",
    },
    "blue_cup": {
        "token_id": "blue_cup",
        "color_hex": "#2563eb",
        "rgb_ref": (36, 98, 232),
        "labels": {
            "de": "Blauer Becher",
            "en": "Blue Cup",
            "fr": "Tasse Bleue",
            "es": "Taza Azul",
            "zh": "蓝色杯子",
        },
        "shape": "cup",
        "stl_hint": "bambu_a1_blue_cup_45mm.stl",
    },
    "yellow_star": {
        "token_id": "yellow_star",
        "color_hex": "#eab308",
        "rgb_ref": (240, 205, 25),
        "labels": {
            "de": "Gelber Stern",
            "en": "Yellow Star",
            "fr": "Étoile Jaune",
            "es": "Estrella Amarilla",
            "zh": "黄色星星",
        },
        "shape": "star",
        "stl_hint": "bambu_a1_yellow_star_45mm.stl",
    },
    "green_ring": {
        "token_id": "green_ring",
        "color_hex": "#16a34a",
        "rgb_ref": (34, 185, 78),
        "labels": {
            "de": "Grüner Ring",
            "en": "Green Ring",
            "fr": "Anneau Vert",
            "es": "Anillo Verde",
            "zh": "绿色圆环",
        },
        "shape": "ring",
        "stl_hint": "bambu_a1_green_ring_45mm.stl",
    },
}


class VisualObjectMatcher:
    """100% offline 96-D spatial HSV + edge-orientation descriptor & Bambu Lab A1 token detector.

    Descriptor layout (96 floats, L2-normalized):
      - Image resized/sampled to 32x32 RGB, split into 2x2 spatial quadrants (4 cells).
      - Per quadrant (24 dims):
          * 12 Hue bins (30° each, weighted by S*V)
          * 2 Saturation bins (low vs high saturation)
          * 2 Value/brightness bins (dark vs bright)
          * 8 Edge-orientation bins (gradient magnitude binned into 8 angles 0..180°)
      - Total = 4 * (12 + 2 + 2 + 8) = 96 dimensions.
    """

    DESCRIPTOR_DIM = 96
    GRID_SIZE = 32

    @staticmethod
    def _to_rgb32_rows(image_input: Any) -> list[list[tuple[int, int, int]]]:
        """Convert PIL Image, JPEG/PNG bytes, base64 str, RGB tuple/dict, or ndarray into 32x32 RGB rows."""
        sz = VisualObjectMatcher.GRID_SIZE

        # Solid color preset string (e.g. "red_cube")
        if isinstance(image_input, str) and image_input in BAMBU_A1_PLAY_TOKENS:
            r, g, b = BAMBU_A1_PLAY_TOKENS[image_input]["rgb_ref"]
            return [[(r, g, b) for _ in range(sz)] for _ in range(sz)]

        # RGB dict {"r": ..., "g": ..., "b": ...}
        if isinstance(image_input, dict) and all(k in image_input for k in ("r", "g", "b")):
            r = max(0, min(255, int(image_input["r"])))
            g = max(0, min(255, int(image_input["g"])))
            b = max(0, min(255, int(image_input["b"])))
            return [[(r, g, b) for _ in range(sz)] for _ in range(sz)]

        # RGB 3-tuple / 3-list (r, g, b)
        if (
            isinstance(image_input, (tuple, list))
            and len(image_input) == 3
            and all(isinstance(v, (int, float)) for v in image_input)
        ):
            r = max(0, min(255, int(image_input[0])))
            g = max(0, min(255, int(image_input[1])))
            b = max(0, min(255, int(image_input[2])))
            return [[(r, g, b) for _ in range(sz)] for _ in range(sz)]

        # Base64 string -> decode bytes
        if isinstance(image_input, str):
            b64 = image_input.strip()
            if "," in b64 and b64.lower().startswith("data:"):
                b64 = b64.split(",", 1)[1]
            image_input = base64.b64decode(b64)

        # Bytes -> PIL image or raw 32x32x3 RGB bytes
        if isinstance(image_input, (bytes, bytearray)):
            raw = bytes(image_input)
            if len(raw) == sz * sz * 3 and not raw.startswith((b"\xff\xd8", b"\x89PNG")):
                rows: list[list[tuple[int, int, int]]] = []
                idx = 0
                for _ in range(sz):
                    row: list[tuple[int, int, int]] = []
                    for _ in range(sz):
                        row.append((raw[idx], raw[idx + 1], raw[idx + 2]))
                        idx += 3
                    rows.append(row)
                return rows
            if PIL_AVAILABLE:
                with Image.open(io.BytesIO(raw)) as im:
                    im_rgb = im.convert("RGB").resize((sz, sz))
                    raw_rgb = im_rgb.tobytes()
                    return [
                        [
                            (raw_rgb[(y * sz + x) * 3], raw_rgb[(y * sz + x) * 3 + 1], raw_rgb[(y * sz + x) * 3 + 2])
                            for x in range(sz)
                        ]
                        for y in range(sz)
                    ]
            raise ValueError("PIL is required to decode compressed image bytes.")

        # PIL Image directly
        if PIL_AVAILABLE and isinstance(image_input, Image.Image):
            im_rgb = image_input.convert("RGB").resize((sz, sz))
            raw_rgb = im_rgb.tobytes()
            return [
                [
                    (raw_rgb[(y * sz + x) * 3], raw_rgb[(y * sz + x) * 3 + 1], raw_rgb[(y * sz + x) * 3 + 2])
                    for x in range(sz)
                ]
                for y in range(sz)
            ]

        # Numpy HxWx3 array
        if NUMPY_AVAILABLE and isinstance(image_input, np.ndarray) and image_input.ndim == 3 and image_input.shape[2] >= 3:
            h, w = image_input.shape[:2]
            ys = np.linspace(0, h - 1, sz).astype(int)
            xs = np.linspace(0, w - 1, sz).astype(int)
            sampled = image_input[np.ix_(ys, xs)][:, :, :3]
            return [
                [(int(sampled[y, x, 0]), int(sampled[y, x, 1]), int(sampled[y, x, 2])) for x in range(sz)]
                for y in range(sz)
            ]

        raise ValueError("Unsupported image input for VisualObjectMatcher.")

    def extract_descriptor(self, image_input: Any) -> list[float]:
        """Compute L2-normalized 96-D spatial HSV + edge-orientation descriptor."""
        rows = self._to_rgb32_rows(image_input)
        sz = self.GRID_SIZE
        half = sz // 2

        # Compute grayscale luminance grid for edge-orientation histograms
        lum = [
            [0.299 * r + 0.587 * g + 0.114 * b for (r, g, b) in row]
            for row in rows
        ]

        feats: list[float] = []
        for qy in range(2):
            y0, y1 = qy * half, (qy + 1) * half
            for qx in range(2):
                x0, x1 = qx * half, (qx + 1) * half
                h_bins = [0.0] * 12
                s_bins = [0.0] * 2
                v_bins = [0.0] * 2
                e_bins = [0.0] * 8
                cell_count = float((y1 - y0) * (x1 - x0))

                for y in range(y0, y1):
                    for x in range(x0, x1):
                        r, g, b = rows[y][x]
                        h, s, v = colorsys.rgb_to_hsv(r / 255.0, g / 255.0, b / 255.0)
                        h_idx = min(11, int(h * 12.0))
                        # Weight hue strongly by saturation & value so chromatic colors separate cleanly
                        h_bins[h_idx] += (0.1 + 1.4 * s) * (0.2 + 0.8 * v)
                        s_bins[0 if s < 0.35 else 1] += 1.0
                        v_bins[0 if v < 0.45 else 1] += 1.0

                        # Edge orientation via central differences
                        xl = max(0, x - 1)
                        xr = min(sz - 1, x + 1)
                        yt = max(0, y - 1)
                        yb = min(sz - 1, y + 1)
                        gx = lum[y][xr] - lum[y][xl]
                        gy = lum[yb][x] - lum[yt][x]
                        mag = math.hypot(gx, gy)
                        if mag > 4.0:
                            ang = math.atan2(gy, gx) % math.pi  # unsigned 0..pi
                            e_idx = min(7, int((ang / math.pi) * 8.0))
                            e_bins[e_idx] += mag / 255.0

                # Normalize sub-blocks relative to cell size
                feats.extend(v / cell_count for v in h_bins)
                feats.extend((v / cell_count) * 0.35 for v in s_bins)
                feats.extend((v / cell_count) * 0.35 for v in v_bins)
                feats.extend((v / cell_count) * 0.65 for v in e_bins)

        # L2-normalize to unit sphere
        norm = math.sqrt(sum(v * v for v in feats))
        if norm > 1e-12:
            feats = [round(v / norm, 6) for v in feats]
        return feats

    @staticmethod
    def cosine_similarity(a: list[float], b: list[float]) -> float:
        if not a or len(a) != len(b):
            return 0.0
        dot = sum(x * y for x, y in zip(a, b))
        na = math.sqrt(sum(x * x for x in a))
        nb = math.sqrt(sum(y * y for y in b))
        if na <= 1e-12 or nb <= 1e-12:
            return 0.0
        return dot / (na * nb)

    def match_object(
        self,
        query_vec: list[float],
        stored_profiles: list[dict[str, Any]],
        *,
        threshold: float = 0.78,
        margin: float = 0.05,
    ) -> dict[str, Any]:
        """Match a 96-D query descriptor against stored visual object profiles."""
        scored: list[tuple[float, dict[str, Any]]] = []
        for prof in stored_profiles:
            vecs: list[list[float]] = []
            if isinstance(prof.get("vector"), list) and prof["vector"]:
                vecs.append(prof["vector"])
            elif isinstance(prof.get("vectors"), list):
                vecs.extend(v for v in prof["vectors"] if isinstance(v, list) and v)
            if not vecs:
                continue
            best = max(self.cosine_similarity(query_vec, v) for v in vecs)
            scored.append((best, prof))
        scored.sort(key=lambda item: item[0], reverse=True)
        if not scored or scored[0][0] < threshold:
            return {
                "matched": False,
                "uncertain": False,
                "object_id": None,
                "label": None,
                "score": round(scored[0][0], 4) if scored else 0.0,
                "candidates": [],
            }
        if len(scored) > 1 and (scored[0][0] - scored[1][0]) < margin:
            return {
                "matched": False,
                "uncertain": True,
                "object_id": None,
                "label": None,
                "score": round(scored[0][0], 4),
                "candidates": [
                    {
                        "object_id": c[1].get("object_id") or c[1].get("id"),
                        "label": c[1].get("label"),
                        "score": round(c[0], 4),
                    }
                    for c in scored[:2]
                ],
            }
        top_score, top_prof = scored[0]
        return {
            "matched": True,
            "uncertain": False,
            "object_id": top_prof.get("object_id") or top_prof.get("id"),
            "label": top_prof.get("label"),
            "score": round(top_score, 4),
            "candidates": [
                {
                    "object_id": c[1].get("object_id") or c[1].get("id"),
                    "label": c[1].get("label"),
                    "score": round(c[0], 4),
                }
                for c in scored[:3]
            ],
        }

    def detect_bambu_toy(self, image_input: Any, min_ratio: float = 0.22) -> dict[str, Any]:
        """Deterministic HSV color detector for the 4 Bambu Lab A1 3D-printed play tokens."""
        rows = self._to_rgb32_rows(image_input)
        counts = {"red_cube": 0, "blue_cup": 0, "yellow_star": 0, "green_ring": 0}
        total = self.GRID_SIZE * self.GRID_SIZE
        h_sum = s_sum = v_sum = 0.0

        for row in rows:
            for r, g, b in row:
                h, s, v = colorsys.rgb_to_hsv(r / 255.0, g / 255.0, b / 255.0)
                deg = h * 360.0
                h_sum += deg
                s_sum += s
                v_sum += v
                if s >= 0.40 and v >= 0.22:
                    if deg < 22.0 or deg >= 338.0:
                        counts["red_cube"] += 1
                    elif 40.0 <= deg <= 76.0 and v >= 0.40:
                        counts["yellow_star"] += 1
                    elif 85.0 <= deg <= 165.0:
                        counts["green_ring"] += 1
                    elif 195.0 <= deg <= 260.0:
                        counts["blue_cup"] += 1

        ratios = {k: round(v / total, 4) for k, v in counts.items()}
        best_id, best_ratio = max(ratios.items(), key=lambda kv: kv[1])
        dominant_hsv = {
            "h_deg": round(h_sum / total, 1),
            "s": round(s_sum / total, 3),
            "v": round(v_sum / total, 3),
        }
        if best_ratio >= min_ratio:
            meta = BAMBU_A1_PLAY_TOKENS[best_id]
            return {
                "detected": True,
                "token_id": best_id,
                "label_de": meta["labels"]["de"],
                "labels": dict(meta["labels"]),
                "color_hex": meta["color_hex"],
                "confidence": best_ratio,
                "scores": ratios,
                "dominant_hsv": dominant_hsv,
            }
        return {
            "detected": False,
            "token_id": None,
            "label_de": None,
            "labels": {},
            "color_hex": None,
            "confidence": best_ratio,
            "scores": ratios,
            "dominant_hsv": dominant_hsv,
        }


# ──────────────────────────────────────────────────────────────────────────────
# 5. SpeechPlayEngine (4 Playful Speech & 3D-Toy Activities · 5 Languages)
# ──────────────────────────────────────────────────────────────────────────────


NON_THERAPEUTIC_DISCLAIMER: dict[str, str] = {
    "de": "Hinweis: Spielerische Sprach- & Mitmach-Aktivitäten zur Unterhaltung — kein Medizinprodukt und kein Ersatz für professionelle Logopädie oder Therapie.",
    "en": "Note: Playful speech & interactive companion games for fun — not a medical device and not a substitute for professional speech therapy.",
    "fr": "Remarque : Jeux ludiques de langage et d'interaction — ne constitue pas un dispositif médical ni un substitut à l'orthophonie professionnelle.",
    "es": "Aviso: Juegos lúdicos de lenguaje e interacción — no es un producto sanitario ni sustituye a la logopedia o terapia profesional.",
    "zh": "提示：仅供娱乐互动的语言与积木小游戏——非医疗产品，不能替代专业言语治疗或康复训练。",
}

SPEECH_PLAY_ACTIVITIES: dict[str, dict[str, Any]] = {
    "vocab_explorer": {
        "id": "vocab_explorer",
        "titles": {
            "de": "Wortschatz-Entdecker",
            "en": "Vocabulary Explorer",
            "fr": "Explorateur de Mots",
            "es": "Explorador de Palabras",
            "zh": "词汇小探险",
        },
        "prompts": {
            "de": [
                "Zeig mir den roten Würfel und nenne zwei Dinge, die auch rot sind!",
                "Was reimt sich auf Ente? Überleg dir zwei lustige Wörter!",
                "Beschreib den blauen Becher, ohne das Wort ‚blau‘ zu benutzen!",
            ],
            "en": [
                "Show me the red cube and name two other things that are red!",
                "What rhymes with duck? Think of two fun words!",
                "Describe the blue cup without using the word 'blue'!",
            ],
            "fr": [
                "Montre-moi le cube rouge et nomme deux autres objets rouges !",
                "Qu'est-ce qui rime avec canard ? Trouve deux mots amusants !",
                "Décris la tasse bleue sans utiliser le mot « bleu » !",
            ],
            "es": [
                "¡Muéstrame el cubo rojo y nombra otras dos cosas que sean rojas!",
                "¿Qué rima con pato? ¡Piensa en dos palabras divertidas!",
                "¡Describe la taza azul sin usar la palabra «azul»!",
            ],
            "zh": [
                "给我看看红色方块，再说出两样也是红色的东西吧！",
                "你能用“小鸭”造一个有趣的句子吗？",
                "不许说“蓝色”两个字，试着形容一下蓝色杯子！",
            ],
        },
    },
    "verbal_instructions": {
        "id": "verbal_instructions",
        "titles": {
            "de": "Hör- & Mitmach-Aufgaben",
            "en": "Listen & Act",
            "fr": "Écoute et Agis",
            "es": "Escucha y Actúa",
            "zh": "听指令做动作",
        },
        "prompts": {
            "de": [
                "Leg zuerst den gelben Stern nach links und tippe dann zweimal auf den Tisch!",
                "Stell den blauen Becher neben den grünen Ring und sag der Ente ‚Quak‘!",
                "Hebe den roten Würfel kurz hoch, stell ihn wieder ab und nicke mir zu!",
            ],
            "en": [
                "First place the yellow star to the left, then tap the table twice!",
                "Put the blue cup next to the green ring and say 'Quack' to the duck!",
                "Lift the red cube briefly, set it back down, and give me a nod!",
            ],
            "fr": [
                "Place d'abord l'étoile jaune à gauche, puis tape deux fois sur la table !",
                "Pose la tasse bleue à côté de l'anneau vert et dis « Coin » au canard !",
                "Soulève le cube rouge, repose-le et fais-moi un signe de tête !",
            ],
            "es": [
                "¡Primero pon la estrella amarilla a la izquierda y luego da dos golpecitos en la mesa!",
                "¡Coloca la taza azul junto al anillo verde y dile «Cuac» al pato!",
                "¡Levanta el cubo rojo un momento, vuelve a dejarlo y asiente con la cabeza!",
            ],
            "zh": [
                "先把黄色星星放到左边，再轻轻敲两下桌子！",
                "把蓝色杯子放到绿色圆环旁边，然后对小鸭说“嘎嘎”！",
                "先拿起红色方块再放下，然后朝我点点头！",
            ],
        },
    },
    "story_starter": {
        "id": "story_starter",
        "titles": {
            "de": "Geschichten-Starter",
            "en": "Story Starter",
            "fr": "Début d'Histoire",
            "es": "Inicio de Historia",
            "zh": "故事接龙",
        },
        "prompts": {
            "de": [
                "Es war einmal eine kleine Ente, die einen funkelnden gelben Stern fand… Wie geht es weiter?",
                "Der grüne Ring war plötzlich ein Zauberportal im Wohnzimmer… Was passiert als Nächstes?",
                "Unter dem blauen Becher versteckte sich eine geheime Schatzkarte… Erzähl weiter!",
            ],
            "en": [
                "Once upon a time, a little duck found a glowing yellow star… What happens next?",
                "Suddenly, the green ring turned into a magic portal on the desk… Continue the story!",
                "Hidden under the blue cup was a tiny treasure map… Tell me what comes next!",
            ],
            "fr": [
                "Il était une fois un petit canard qui trouva une étoile jaune brillante… Que se passe-t-il ensuite ?",
                "Soudain, l'anneau vert devint un portail magique sur la table… Continue l'histoire !",
                "Sous la tasse bleue se cachait une carte au trésor… Raconte la suite !",
            ],
            "es": [
                "Érase una vez un pequeño pato que encontró una estrella amarilla brillante… ¿Qué pasa después?",
                "De repente, el anillo verde se convirtió en un portal mágico… ¡Continúa la historia!",
                "Debajo de la taza azul había un mapa del tesoro… ¡Cuéntame cómo sigue!",
            ],
            "zh": [
                "从前有只小鸭子捡到了一颗会发光的黄色星星……接下来发生了什么？",
                "突然，绿色圆环变成了一扇神奇的传送门……请继续讲下去！",
                "蓝色杯子下面藏着一张小小的藏宝图……后面会怎样呢？",
            ],
        },
    },
    "memory_3d": {
        "id": "memory_3d",
        "titles": {
            "de": "3D-Spielzeug-Memory",
            "en": "3D Toy Memory",
            "fr": "Mémoire Jouets 3D",
            "es": "Memoria de Juguetes 3D",
            "zh": "3D积木记忆力",
        },
        "prompts": {
            "de": [
                "Reihenfolge merken: Roter Würfel → Blauer Becher! Kannst du sie so hinstellen und laut aufsagen?",
                "Stufe 2: Gelber Stern → Grüner Ring → Roter Würfel! Welche Farbe war in der Mitte?",
                "Versteck einen der vier 3D-Spielsteine hinter deinem Rücken — ich rate, welcher fehlt!",
            ],
            "en": [
                "Remember the order: Red Cube → Blue Cup! Can you line them up and say them out loud?",
                "Level 2: Yellow Star → Green Ring → Red Cube! Which color was in the middle?",
                "Hide one of the four 3D play tokens behind your back — let's see which one is missing!",
            ],
            "fr": [
                "Retiens l'ordre : Cube Rouge → Tasse Bleue ! Peux-tu les aligner et les nommer à voix haute ?",
                "Niveau 2 : Étoile Jaune → Anneau Vert → Cube Rouge ! Quelle couleur était au milieu ?",
                "Cache un des quatre jetons 3D derrière ton dos — voyons lequel manque !",
            ],
            "es": [
                "Recuerda el orden: Cubo Rojo → Taza Azul. ¿Puedes alinearlos y decirlos en voz alta?",
                "Nivel 2: Estrella Amarilla → Anillo Verde → Cubo Rojo. ¿Qué color estaba en el medio?",
                "Esconde una de las cuatro piezas 3D detrás de ti — ¡adivinemos cuál falta!",
            ],
            "zh": [
                "记住顺序：红色方块 → 蓝色杯子！把它们排好并大声念出来吧！",
                "第2关：黄色星星 → 绿色圆环 → 红色方块！中间是哪种颜色？",
                "把四个3D小玩具中的一个藏到身后——让我们猜猜少了哪一个！",
            ],
        },
    },
}


class SpeechPlayEngine:
    """Decoupled 4-activity playful speech & 3D-toy companion engine (5 languages)."""

    SUPPORTED_LANGS = ("de", "en", "fr", "es", "zh")

    def __init__(self) -> None:
        self._lock = threading.RLock()
        self._active_activity: str | None = None
        self._lang: str = "de"
        self._prompt_index: int = 0
        self._rounds_completed: int = 0

    def _norm_lang(self, lang: str | None) -> str:
        code = (lang or self._lang or "de").strip().lower()
        return code if code in self.SUPPORTED_LANGS else "de"

    def list_activities(self, lang: str = "de") -> list[dict[str, Any]]:
        code = self._norm_lang(lang)
        return [
            {
                "id": act["id"],
                "title": act["titles"][code],
                "prompt_count": len(act["prompts"][code]),
            }
            for act in SPEECH_PLAY_ACTIVITIES.values()
        ]

    def start(self, activity_id: str, lang: str = "de") -> dict[str, Any]:
        aid = (activity_id or "").strip().lower()
        if aid not in SPEECH_PLAY_ACTIVITIES:
            return {
                "ok": False,
                "error": f"unknown_activity:{aid}",
                "valid_activities": list(SPEECH_PLAY_ACTIVITIES.keys()),
            }
        code = self._norm_lang(lang)
        with self._lock:
            self._active_activity = aid
            self._lang = code
            self._prompt_index = 0
            act = SPEECH_PLAY_ACTIVITIES[aid]
            prompt = act["prompts"][code][0]
            return {
                "ok": True,
                "activity": aid,
                "title": act["titles"][code],
                "lang": code,
                "prompt_index": 0,
                "prompt_total": len(act["prompts"][code]),
                "prompt": prompt,
                "disclaimer": NON_THERAPEUTIC_DISCLAIMER[code],
                "bambu_tokens": list(BAMBU_A1_PLAY_TOKENS.values()),
            }

    def next_prompt(self, lang: str | None = None) -> dict[str, Any]:
        with self._lock:
            if not self._active_activity:
                return {"ok": False, "error": "no_active_activity"}
            code = self._norm_lang(lang or self._lang)
            self._lang = code
            act = SPEECH_PLAY_ACTIVITIES[self._active_activity]
            prompts = act["prompts"][code]
            self._prompt_index = (self._prompt_index + 1) % len(prompts)
            self._rounds_completed += 1
            return {
                "ok": True,
                "activity": self._active_activity,
                "title": act["titles"][code],
                "lang": code,
                "prompt_index": self._prompt_index,
                "prompt_total": len(prompts),
                "prompt": prompts[self._prompt_index],
                "rounds_completed": self._rounds_completed,
                "disclaimer": NON_THERAPEUTIC_DISCLAIMER[code],
            }

    def stop(self) -> dict[str, Any]:
        with self._lock:
            self._active_activity = None
            self._prompt_index = 0
            return {"ok": True, "active": False}

    def snapshot(self, lang: str | None = None) -> dict[str, Any]:
        with self._lock:
            code = self._norm_lang(lang or self._lang)
            cur_prompt = None
            cur_title = None
            if self._active_activity and self._active_activity in SPEECH_PLAY_ACTIVITIES:
                act = SPEECH_PLAY_ACTIVITIES[self._active_activity]
                prompts = act["prompts"][code]
                cur_prompt = prompts[self._prompt_index % len(prompts)]
                cur_title = act["titles"][code]
            return {
                "active": self._active_activity is not None,
                "activity": self._active_activity,
                "title": cur_title,
                "lang": code,
                "prompt_index": self._prompt_index,
                "current_prompt": cur_prompt,
                "rounds_completed": self._rounds_completed,
                "disclaimer": NON_THERAPEUTIC_DISCLAIMER[code],
                "activities": self.list_activities(code),
                "bambu_tokens": list(BAMBU_A1_PLAY_TOKENS.values()),
            }
