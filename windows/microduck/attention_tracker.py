"""Microduck v3.0 Attention Modes, Smooth Face-Gaze Controller & Native Follow Parser.

Safety & Privacy guarantees:
  - 6 Attention Modes: `off`, `look_at_me`, `watch_people`, `watch_ducks`, `watch_all`, `follow_me`
  - `walk=true` is STRICTLY prohibited in head-only / look modes and requires explicit `walk_confirmed=True`
    only in `follow_me` mode!
  - SmoothFaceGazeController: deadzone, max angular speed, slew-rate acceleration/deceleration,
    EMA smoothing, micro gaze-pauses, multi-person lock with hysteresis, smooth return to neutral on sight loss,
    and immediate interruption via `ControlPriorityArbiter` on manual control or STOP.
  - STRICTLY ZERO BIOMETRIC PROFILES (T45): only ephemeral bounding-box coordinates are processed in RAM;
    no face embeddings, names, or identity data are ever read, stored, or emitted!
"""
from __future__ import annotations

from dataclasses import dataclass
from enum import Enum
import math
import threading
import time
from typing import Any

from .robot_capabilities import ControlPriority, ControlPriorityArbiter
from .safety import OperatingLevel


class AttentionMode(str, Enum):
    OFF = "off"
    LOOK_AT_ME = "look_at_me"
    WATCH_PEOPLE = "watch_people"
    WATCH_DUCKS = "watch_ducks"
    WATCH_ALL = "watch_all"
    FOLLOW_ME = "follow_me"


ATTENTION_MODE_META: dict[str, dict[str, Any]] = {
    AttentionMode.OFF.value: {
        "id": "off",
        "label_de": "Aus",
        "description_de": "Keine automatische Blick- oder Personenverfolgung.",
        "allows_walk": False,
        "target_kinds": [],
    },
    AttentionMode.LOOK_AT_ME.value: {
        "id": "look_at_me",
        "label_de": "Schau mich an",
        "description_de": "Dreht und neigt nur den Kopf sanft zu deinem Gesicht. Körper läuft niemals mit.",
        "allows_walk": False,
        "target_kinds": ["face", "person"],
    },
    AttentionMode.WATCH_PEOPLE.value: {
        "id": "watch_people",
        "label_de": "Personen beobachten",
        "description_de": "Beobachtet Personen im Raum mit ruhigen Kopfbewegungen (ohne zu gehen).",
        "allows_walk": False,
        "target_kinds": ["person", "face"],
    },
    AttentionMode.WATCH_DUCKS.value: {
        "id": "watch_ducks",
        "label_de": "Enten beobachten",
        "description_de": "Achtet auf andere Microducks im Kamerabild (nur Kopf).",
        "allows_walk": False,
        "target_kinds": ["duck"],
    },
    AttentionMode.WATCH_ALL.value: {
        "id": "watch_all",
        "label_de": "Alles beobachten",
        "description_de": "Schaut neugierig sowohl Personen als auch andere Enten an (nur Kopf).",
        "allows_walk": False,
        "target_kinds": ["person", "face", "duck"],
    },
    AttentionMode.FOLLOW_ME.value: {
        "id": "follow_me",
        "label_de": "Folge mir",
        "description_de": "Kopfverfolgung plus optionales Hinterherlaufen – Laufen erfordert ausdrückliche Sicherheitsfreigabe!",
        "allows_walk": True,
        "target_kinds": ["person", "face"],
    },
}


@dataclass
class GazeParams:
    deadzone_pct: float = 6.0          # % of half-frame around center (2..18)
    max_angular_speed: float = 0.65    # rad/s (0.20..1.40)
    max_slew_accel: float = 1.80       # rad/s^2 acceleration/deceleration cap
    ema_alpha: float = 0.35            # EMA smoothing factor (0.10..0.85)
    pause_interval_s: float = 4.5      # Natural gaze pause cadence (0 disables)
    pause_duration_s: float = 0.45     # Hold stillness briefly for organic look
    lock_hysteresis_margin: float = 0.25  # Challenger area must exceed locked target by +25%
    lock_switch_dwell_s: float = 0.60  # Challenger must beat locked target consistently for 0.6 s
    lost_return_delay_s: float = 1.50  # Wait before drifting smoothly back to neutral
    return_speed: float = 0.35         # rad/s return-to-neutral speed
    yaw_limit: float = 0.75            # rad mechanical safety limit
    pitch_limit: float = 0.45          # rad mechanical safety limit
    person_stop_m: float = 0.35        # Stop distance when walking in follow_me

    def to_dict(self) -> dict[str, Any]:
        return {
            "deadzone_pct": self.deadzone_pct,
            "max_angular_speed": self.max_angular_speed,
            "max_slew_accel": self.max_slew_accel,
            "ema_alpha": self.ema_alpha,
            "pause_interval_s": self.pause_interval_s,
            "pause_duration_s": self.pause_duration_s,
            "lock_hysteresis_margin": self.lock_hysteresis_margin,
            "lock_switch_dwell_s": self.lock_switch_dwell_s,
            "lost_return_delay_s": self.lost_return_delay_s,
            "return_speed": self.return_speed,
            "yaw_limit": self.yaw_limit,
            "pitch_limit": self.pitch_limit,
            "person_stop_m": self.person_stop_m,
        }

    def update(self, patch: dict[str, Any]) -> None:
        bounds = {
            "deadzone_pct": (1.0, 25.0),
            "max_angular_speed": (0.15, 1.50),
            "max_slew_accel": (0.30, 5.0),
            "ema_alpha": (0.05, 0.90),
            "pause_interval_s": (0.0, 20.0),
            "pause_duration_s": (0.0, 2.0),
            "lock_hysteresis_margin": (0.05, 1.0),
            "lock_switch_dwell_s": (0.1, 3.0),
            "lost_return_delay_s": (0.2, 6.0),
            "return_speed": (0.1, 1.0),
            "person_stop_m": (0.20, 1.20),
        }
        for k, (lo, hi) in bounds.items():
            if k in patch and patch[k] is not None:
                if isinstance(patch[k], bool):
                    raise ValueError(f"Ungültiger Wert für {k}: Zahl erwartet.")
                v = float(patch[k])
                if not math.isfinite(v):
                    raise ValueError(f"Nicht-endlicher Wert (NaN/Inf) für {k} unzulässig.")
                setattr(self, k, max(lo, min(hi, v)))


def _clamp(v: float, lo: float, hi: float) -> float:
    return max(lo, min(hi, v))


class SmoothFaceGazeController:
    """Organic, non-biometric face/person gaze controller integrated with ControlPriorityArbiter.

    Privacy invariant (T45):
      - Stores ZERO biometric embeddings, names, photos, or persistent identity profiles.
      - Processes only ephemeral normalized bounding boxes `{track_id, kind, cx, cy, w, h, distance_m}`.
    """

    biometric_storage_enabled: bool = False  # Hard invariant, never True

    def __init__(
        self,
        arbiter: ControlPriorityArbiter,
        params: GazeParams | None = None,
    ) -> None:
        self._lock = threading.RLock()
        self.arbiter = arbiter
        self.params = params or GazeParams()
        self.mode: AttentionMode = AttentionMode.OFF
        self.walk_enabled: bool = False  # STRICTLY False unless follow_me + explicit confirmation!

        # Kinematic state
        self.yaw: float = 0.0
        self.pitch: float = 0.0
        self.vel_yaw: float = 0.0
        self.vel_pitch: float = 0.0
        self._ema_err_x: float = 0.0
        self._ema_err_y: float = 0.0

        # Ephemeral multi-person lock (only frame track_id + box geometry, NEVER biometrics!)
        self._locked_track_id: str | None = None
        self._locked_cx: float = 0.5
        self._locked_cy: float = 0.5
        self._challenger_id: str | None = None
        self._challenger_since: float = 0.0
        self._last_seen_mono: float = 0.0
        self._last_step_mono: float | None = None
        self._pause_until: float = 0.0
        self._next_pause_at: float = 0.0
        self._last_state: dict[str, Any] = {}

    def set_mode(
        self,
        mode: AttentionMode | str,
        *,
        walk_enabled: bool = False,
        walk_confirmed: bool = False,
        operating_level: int | OperatingLevel | None = None,
    ) -> dict[str, Any]:
        with self._lock:
            target_mode = AttentionMode(mode) if isinstance(mode, str) else mode
            if target_mode != AttentionMode.OFF and self.arbiter.status().get("emergency_latched"):
                return {
                    "ok": False,
                    "error": "emergency_stop_active",
                    "mode": self.mode.value,
                    "walk_enabled": self.walk_enabled,
                    "message_de": "Not-Stopp aktiv – bitte zuerst bewusst über Not-Stopp-Freigabe zurücksetzen.",
                }
            if walk_enabled and target_mode != AttentionMode.FOLLOW_ME:
                return {
                    "ok": False,
                    "error": "walk_forbidden_in_head_mode",
                    "mode": self.mode.value,
                    "walk_enabled": self.walk_enabled,
                    "message_de": "Automatisches Laufen ist bei reiner Kopf- oder Blickverfolgung strikt gesperrt.",
                }
            if target_mode == AttentionMode.FOLLOW_ME and walk_enabled and not walk_confirmed:
                return {
                    "ok": False,
                    "error": "walk_confirmation_required",
                    "mode": self.mode.value,
                    "walk_enabled": False,
                    "message_de": "Für „Folge mir“ mit Laufen (walk=true) muss die Sicherheitsfreigabe ausdrücklich bestätigt werden.",
                }
            if operating_level is not None and target_mode == AttentionMode.FOLLOW_ME:
                lvl = int(operating_level.value if isinstance(operating_level, OperatingLevel) else operating_level)
                if walk_enabled and lvl < OperatingLevel.SUPERVISED_PLAY.value:
                    return {
                        "ok": False,
                        "error": "level_too_low",
                        "mode": self.mode.value,
                        "walk_enabled": False,
                        "message_de": "Für „Folge mir“ mit Laufen ist mindestens Betriebsstufe 3 (Beaufsichtigtes Spielen) erforderlich.",
                    }
                if lvl < OperatingLevel.SEATED_COMPANION.value:
                    return {
                        "ok": False,
                        "error": "level_too_low",
                        "mode": self.mode.value,
                        "walk_enabled": False,
                        "message_de": "Für „Folge mir“ ist mindestens Betriebsstufe 2 erforderlich.",
                    }

            self.mode = target_mode
            self.walk_enabled = bool(target_mode == AttentionMode.FOLLOW_ME and walk_enabled and walk_confirmed)
            if self.mode == AttentionMode.OFF:
                self.arbiter.release(ControlPriority.TRACKING)
                self._locked_track_id = None
                self._challenger_id = None
                self.vel_yaw = 0.0
                self.vel_pitch = 0.0
            return {
                "ok": True,
                "mode": self.mode.value,
                "label_de": ATTENTION_MODE_META[self.mode.value]["label_de"],
                "walk_enabled": self.walk_enabled,
                "biometric_profiles": 0,
            }

    def reset_to_neutral(self) -> None:
        with self._lock:
            self.yaw = 0.0
            self.pitch = 0.0
            self.vel_yaw = 0.0
            self.vel_pitch = 0.0
            self._ema_err_x = 0.0
            self._ema_err_y = 0.0
            self._locked_track_id = None
            self._challenger_id = None

    def _sanitize_detections(self, detections: list[dict[str, Any]]) -> list[dict[str, Any]]:
        """Drop every non-geometric field (strip any accidental name/embedding/biometric keys) and non-finite coords."""
        allowed_kinds = set(ATTENTION_MODE_META[self.mode.value]["target_kinds"])
        out: list[dict[str, Any]] = []
        for idx, d in enumerate(detections or []):
            if not isinstance(d, dict):
                continue
            kind = str(d.get("kind", "person")).lower()
            if kind not in allowed_kinds:
                continue
            try:
                cx = float(d.get("cx", d.get("x", 0.5)))
                cy = float(d.get("cy", d.get("y", 0.5)))
                w_raw = float(d.get("w", 0.15))
                h_raw = float(d.get("h", 0.25))
                dist = d.get("distance_m")
                dist_val = float(dist) if dist is not None else None
            except Exception:
                continue
            if not (math.isfinite(cx) and math.isfinite(cy) and math.isfinite(w_raw) and math.isfinite(h_raw)):
                continue
            if dist_val is not None and not math.isfinite(dist_val):
                dist_val = None
            w = max(0.01, min(1.0, w_raw))
            h = max(0.01, min(1.0, h_raw))
            tid = str(d.get("track_id", f"det-{idx}"))
            out.append(
                {
                    "track_id": tid,
                    "kind": kind,
                    "cx": _clamp(cx, 0.0, 1.0),
                    "cy": _clamp(cy, 0.0, 1.0),
                    "w": w,
                    "h": h,
                    "area": w * h,
                    "distance_m": dist_val,
                }
            )
        return out

    def _select_target_with_hysteresis(
        self,
        dets: list[dict[str, Any]],
        now: float,
    ) -> dict[str, Any] | None:
        if not dets:
            return None

        # Rank by apparent prominence (area)
        ranked = sorted(dets, key=lambda d: d["area"], reverse=True)
        best = ranked[0]

        if self._locked_track_id is None:
            self._locked_track_id = best["track_id"]
            self._locked_cx = best["cx"]
            self._locked_cy = best["cy"]
            self._challenger_id = None
            return best

        current = next((d for d in dets if d["track_id"] == self._locked_track_id), None)
        if current is None:
            # Nearest spatial continuity fallback if track ID disappeared briefly
            self._locked_track_id = best["track_id"]
            self._locked_cx = best["cx"]
            self._locked_cy = best["cy"]
            self._challenger_id = None
            return best

        # Hysteresis check: only switch to challenger if noticeably larger AND sustained for dwell_s
        if best["track_id"] != current["track_id"]:
            threshold_area = current["area"] * (1.0 + self.params.lock_hysteresis_margin)
            if best["area"] >= threshold_area:
                if self._challenger_id != best["track_id"]:
                    self._challenger_id = best["track_id"]
                    self._challenger_since = now
                elif (now - self._challenger_since) >= self.params.lock_switch_dwell_s:
                    self._locked_track_id = best["track_id"]
                    self._challenger_id = None
                    current = best
            else:
                self._challenger_id = None
        else:
            self._challenger_id = None

        self._locked_cx = current["cx"]
        self._locked_cy = current["cy"]
        return current

    def _slew_step(self, current: float, vel: float, target: float, dt: float, max_speed: float) -> tuple[float, float]:
        err = target - current
        # Desired velocity proportional to error, clamped to max angular speed
        desired_vel = _clamp(err * 2.4, -max_speed, max_speed)
        # Slew-rate limit on velocity change (smooth acceleration & deceleration)
        max_dv = self.params.max_slew_accel * dt
        dv = _clamp(desired_vel - vel, -max_dv, max_dv)
        new_vel = _clamp(vel + dv, -max_speed, max_speed)
        new_pos = current + new_vel * dt
        # Prevent overshoot when close to target
        if (err > 0 and new_pos > target) or (err < 0 and new_pos < target):
            new_pos = target
            new_vel = 0.0
        return new_pos, new_vel

    def step(
        self,
        detections: list[dict[str, Any]],
        *,
        dt: float | None = None,
        now: float | None = None,
    ) -> dict[str, Any]:
        with self._lock:
            t = time.monotonic() if now is None else float(now)
            if not math.isfinite(t):
                raise ValueError("Nicht-endlicher Zeitstempel (now) unzulässig.")
            if dt is None:
                dt_val = 0.1 if self._last_step_mono is None else _clamp(t - self._last_step_mono, 0.01, 0.5)
            else:
                dt_raw = float(dt)
                if not math.isfinite(dt_raw):
                    raise ValueError("Nicht-endlicher Zeitschritt (dt) unzulässig.")
                dt_val = _clamp(dt_raw, 0.01, 0.5)
            self._last_step_mono = t

            if self.mode == AttentionMode.OFF:
                self._last_state = {
                    "active": False,
                    "mode": self.mode.value,
                    "interrupted": False,
                    "head": {"neck_pitch": 0.0, "head_pitch": round(self.pitch, 4), "head_yaw": round(self.yaw, 4), "head_roll": 0.0},
                    "walk": {"enabled": False, "vx": 0.0, "vy": 0.0, "vyaw": 0.0},
                    "locked_track_id": None,
                    "biometric_profiles": 0,
                }
                return self._last_state

            # Check ControlPriorityArbiter — manual control / STOP / hardware safety MUST interrupt immediately!
            grant = self.arbiter.request_control(ControlPriority.TRACKING, action=f"attention:{self.mode.value}", now=t)
            if not grant.get("granted"):
                self.vel_yaw = 0.0
                self.vel_pitch = 0.0
                self._last_state = {
                    "active": False,
                    "mode": self.mode.value,
                    "interrupted": True,
                    "interrupt_reason": grant.get("reason", "priority_blocked"),
                    "message_de": grant.get("message_de", "Tracking pausiert."),
                    "head": {"neck_pitch": 0.0, "head_pitch": round(self.pitch, 4), "head_yaw": round(self.yaw, 4), "head_roll": 0.0},
                    "walk": {"enabled": False, "vx": 0.0, "vy": 0.0, "vyaw": 0.0},
                    "locked_track_id": self._locked_track_id,
                    "biometric_profiles": 0,
                }
                return self._last_state

            clean_dets = self._sanitize_detections(detections)
            target = self._select_target_with_hysteresis(clean_dets, t)

            walk_vx = 0.0
            walk_vyaw = 0.0
            state_phase = "tracking"

            if target is not None:
                self._last_seen_mono = t
                # Natural gaze micro-pause handling
                in_pause = False
                if self.params.pause_interval_s > 0.0 and self.params.pause_duration_s > 0.0:
                    if self._next_pause_at == 0.0:
                        self._next_pause_at = t + self.params.pause_interval_s
                    if t < self._pause_until:
                        in_pause = True
                    elif t >= self._next_pause_at:
                        self._pause_until = t + self.params.pause_duration_s
                        self._next_pause_at = self._pause_until + self.params.pause_interval_s
                        in_pause = True

                # Normalized error relative to frame center [-1..+1]
                raw_ex = (target["cx"] - 0.5) * 2.0
                raw_ey = (0.5 - target["cy"]) * 2.0
                dz = self.params.deadzone_pct / 100.0

                if in_pause or (abs(raw_ex) <= dz and abs(raw_ey) <= dz):
                    state_phase = "paused" if in_pause else "deadzone_hold"
                    # Gently damp velocities to zero
                    self.vel_yaw *= 0.4
                    self.vel_pitch *= 0.4
                else:
                    alpha = self.params.ema_alpha
                    self._ema_err_x = alpha * raw_ex + (1.0 - alpha) * self._ema_err_x
                    self._ema_err_y = alpha * raw_ey + (1.0 - alpha) * self._ema_err_y
                    # Positive cx (right of frame) -> duck turns head right (negative yaw in right-handed frame)
                    desired_yaw = _clamp(-self._ema_err_x * self.params.yaw_limit, -self.params.yaw_limit, self.params.yaw_limit)
                    desired_pitch = _clamp(self._ema_err_y * self.params.pitch_limit, -self.params.pitch_limit, self.params.pitch_limit)
                    self.yaw, self.vel_yaw = self._slew_step(self.yaw, self.vel_yaw, desired_yaw, dt_val, self.params.max_angular_speed)
                    self.pitch, self.vel_pitch = self._slew_step(self.pitch, self.vel_pitch, desired_pitch, dt_val, self.params.max_angular_speed)

                # Optional walk ONLY in follow_me AND explicitly confirmed
                if self.mode == AttentionMode.FOLLOW_ME and self.walk_enabled:
                    dist = target.get("distance_m")
                    if dist is not None and dist > self.params.person_stop_m + 0.05:
                        walk_vx = round(_clamp((dist - self.params.person_stop_m) * 0.25, 0.0, 0.22), 3)
                    if abs(self.yaw) > 0.12:
                        walk_vyaw = round(_clamp(self.yaw * 0.7, -0.55, 0.55), 3)
            else:
                # Sight lost -> hold briefly, then return smoothly to neutral (0, 0)
                lost_for = t - self._last_seen_mono if self._last_seen_mono > 0 else self.params.lost_return_delay_s + 1.0
                if lost_for >= self.params.lost_return_delay_s:
                    state_phase = "returning_neutral"
                    self._locked_track_id = None
                    self._challenger_id = None
                    self._ema_err_x *= 0.8
                    self._ema_err_y *= 0.8
                    self.yaw, self.vel_yaw = self._slew_step(self.yaw, self.vel_yaw, 0.0, dt_val, self.params.return_speed)
                    self.pitch, self.vel_pitch = self._slew_step(self.pitch, self.vel_pitch, 0.0, dt_val, self.params.return_speed)
                else:
                    state_phase = "lost_hold"
                    self.vel_yaw *= 0.5
                    self.vel_pitch *= 0.5

            self._last_state = {
                "active": True,
                "mode": self.mode.value,
                "phase": state_phase,
                "interrupted": False,
                "head": {
                    "neck_pitch": round(self.pitch * 0.35, 4),
                    "head_pitch": round(self.pitch, 4),
                    "head_yaw": round(self.yaw, 4),
                    "head_roll": 0.0,
                },
                "walk": {
                    "enabled": bool(self.mode == AttentionMode.FOLLOW_ME and self.walk_enabled),
                    "vx": walk_vx,
                    "vy": 0.0,
                    "vyaw": walk_vyaw,
                },
                "locked_track_id": self._locked_track_id,
                "target_box": (
                    {
                        "cx": target["cx"],
                        "cy": target["cy"],
                        "w": target["w"],
                        "h": target["h"],
                        "kind": target["kind"],
                        "distance_m": target.get("distance_m"),
                    }
                    if target is not None
                    else None
                ),
                "biometric_profiles": 0,
            }
            return self._last_state

    def status(self) -> dict[str, Any]:
        with self._lock:
            return {
                "mode": self.mode.value,
                "label_de": ATTENTION_MODE_META[self.mode.value]["label_de"],
                "walk_enabled": self.walk_enabled,
                "params": self.params.to_dict(),
                "head": {
                    "neck_pitch": round(self.pitch * 0.35, 4),
                    "head_pitch": round(self.pitch, 4),
                    "head_yaw": round(self.yaw, 4),
                    "head_roll": 0.0,
                },
                "locked_track_id": self._locked_track_id,
                "biometric_storage_enabled": False,
                "modes": list(ATTENTION_MODE_META.values()),
                "last_step": self._last_state,
            }


def parse_native_follow_state(robot_state_dict: dict[str, Any] | None) -> dict[str, Any]:
    """Parse the native `follow` block from Microduck robot state JSON for camera overlay display.

    Extracts: `camera`, `target`, `target_m`, `stop_m`, `clipped`, `age_ms`, `seen`.
    """
    if not isinstance(robot_state_dict, dict):
        return {
            "present": False,
            "seen": False,
            "stale": True,
            "camera": None,
            "target": None,
            "target_m": None,
            "stop_m": None,
            "clipped": False,
            "age_ms": None,
            "overlay_label_de": "Keine nativen Follow-Daten",
        }

    follow = robot_state_dict.get("follow")
    if follow is None and any(k in robot_state_dict for k in ("seen", "target_m", "stop_m", "age_ms", "camera")):
        follow = robot_state_dict
    if not isinstance(follow, dict):
        return {
            "present": False,
            "seen": False,
            "stale": True,
            "camera": None,
            "target": None,
            "target_m": None,
            "stop_m": None,
            "clipped": False,
            "age_ms": None,
            "overlay_label_de": "Native Verfolgung inaktiv",
        }

    def _finite_float(val: Any, default: float | None = None) -> float | None:
        if val is None or isinstance(val, bool):
            return default
        try:
            f = float(val)
        except Exception:
            return default
        return f if math.isfinite(f) else default

    seen = bool(follow.get("seen", False))
    clipped = bool(follow.get("clipped", False))
    age_ms = follow.get("age_ms")
    try:
        age_ms_int = int(age_ms) if age_ms is not None and not isinstance(age_ms, bool) else None
    except Exception:
        age_ms_int = None
    tm = _finite_float(follow.get("target_m"))
    target_m_f = round(tm, 3) if tm is not None else None
    sm = _finite_float(follow.get("stop_m"))
    stop_m_f = round(sm, 3) if sm is not None else None
    stale = bool(age_ms_int is not None and age_ms_int > 1500)

    raw_target = follow.get("target")
    norm_target: dict[str, Any] | None = None
    if isinstance(raw_target, dict):
        norm_target = {
            "label": str(raw_target.get("label", raw_target.get("kind", "person"))),
            "cx": _clamp(_finite_float(raw_target.get("cx", raw_target.get("x")), 0.5) or 0.5, 0.0, 1.0),
            "cy": _clamp(_finite_float(raw_target.get("cy", raw_target.get("y")), 0.5) or 0.5, 0.0, 1.0),
            "w": _clamp(_finite_float(raw_target.get("w"), 0.25) or 0.25, 0.01, 1.0),
            "h": _clamp(_finite_float(raw_target.get("h"), 0.45) or 0.45, 0.01, 1.0),
        }
    elif isinstance(raw_target, str):
        norm_target = {"label": raw_target, "cx": 0.5, "cy": 0.5, "w": 0.25, "h": 0.45}

    within_stop = bool(target_m_f is not None and stop_m_f is not None and target_m_f <= stop_m_f)
    if not seen:
        label_de = "Ziel nicht im Bild"
    elif stale:
        label_de = f"Ziel veraltet ({age_ms_int} ms)"
    elif clipped:
        label_de = f"Ziel am Bildrand ({target_m_f:.2f} m)" if target_m_f is not None else "Ziel am Bildrand"
    elif within_stop:
        label_de = f"Stopp-Abstand erreicht ({target_m_f:.2f} m ≤ {stop_m_f:.2f} m)"
    elif target_m_f is not None:
        label_de = f"Ziel erfasst · {target_m_f:.2f} m (Stopp {stop_m_f:.2f} m)" if stop_m_f is not None else f"Ziel erfasst · {target_m_f:.2f} m"
    else:
        label_de = "Ziel erfasst"

    return {
        "present": True,
        "camera": follow.get("camera"),
        "target": norm_target,
        "target_m": target_m_f,
        "stop_m": stop_m_f,
        "clipped": clipped,
        "age_ms": age_ms_int,
        "seen": seen,
        "stale": stale,
        "within_stop_distance": within_stop,
        "overlay_label_de": label_de,
    }
