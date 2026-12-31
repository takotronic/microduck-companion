"""Robot transport abstraction, Host Handover, and Simulator adapter for Windows."""
from __future__ import annotations

from dataclasses import dataclass, field
import subprocess
import time
from pathlib import Path
from typing import Any

from .safety import Posture, RobotTelemetry

ROOT = Path(__file__).resolve().parent.parent.parent
DUCKCTL = ROOT / "tools" / "bin" / "duckctl.exe"


@dataclass
class HostLease:
    host_id: str = "windows-laptop"
    owns_control: bool = True
    epoch: int = 1
    handover_status: str = "Aktiv (Windows)"


class BaseRobotTransport:
    is_simulated: bool = True

    def get_telemetry(self) -> RobotTelemetry:
        raise NotImplementedError

    def send_rpc(self, method: str, params: dict[str, Any]) -> dict[str, Any]:
        raise NotImplementedError

    def disconnect(self) -> None:
        pass


class SimulatorRobotTransport(BaseRobotTransport):
    """Deterministic local test adapter. Always explicitly marked is_simulated=True."""

    is_simulated = True

    def __init__(self) -> None:
        self._posture = Posture.SITTING
        self._motors = True
        self._battery = 88.0
        self._temp = 38.5
        self._connected = True
        self._mouth = 0.0
        self._head = [0.0, 0.0, 0.0, 0.0]
        self.history: list[tuple[str, dict]] = []

    def get_telemetry(self) -> RobotTelemetry:
        return RobotTelemetry(
            connected=self._connected,
            posture=self._posture,
            motors_enabled=self._motors,
            battery_pct=self._battery,
            motor_temp_c=self._temp,
            picked_up=False,
            fallen=(self._posture == Posture.FALLEN),
            busy_action=None,
            last_updated_mono=time.monotonic(),
            is_simulated=True,
        )

    def send_rpc(self, method: str, params: dict[str, Any]) -> dict[str, Any]:
        if not self._connected:
            return {"ok": False, "simulated": True, "error": "disconnected"}
        self.history.append((method, dict(params)))
        if method == "robot.stop":
            return {"ok": True, "simulated": True, "stopped": True}
        if method == "robot.do" and params.get("skill") == "sit_toggle":
            if self._posture == Posture.SITTING:
                self._posture = Posture.STANDING
            elif self._posture == Posture.STANDING:
                self._posture = Posture.SITTING
            return {"ok": True, "simulated": True, "posture": self._posture.value}
        if method == "robot.mouth":
            self._mouth = max(0.0, min(1.0, float(params.get("open", 0.0))))
            return {"ok": True, "simulated": True, "mouth": self._mouth}
        if method in ("robot.head", "robot.look", "robot.sound"):
            return {"ok": True, "simulated": True, "method": method, "params": params}
        return {"ok": True, "simulated": True}


class DuckctlRobotTransport(BaseRobotTransport):
    """Real hardware BLE transport via project-local duckctl (0.25.1)."""

    is_simulated = False

    def __init__(self, robot_name: str):
        self.robot_name = robot_name
        self._last_telemetry = RobotTelemetry(connected=False, is_simulated=False)

    def _run(self, *args: str, timeout: int = 12) -> subprocess.CompletedProcess:
        return subprocess.run(
            [str(DUCKCTL), "--name", self.robot_name, *args],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
        )

    def refresh_telemetry(self) -> RobotTelemetry:
        now = time.monotonic()
        try:
            pol = self._run("policy", "list", timeout=12)
            if pol.returncode != 0:
                self._last_telemetry = RobotTelemetry(connected=False, is_simulated=False)
                return self._last_telemetry
            txt = (pol.stdout + "\n" + pol.stderr).lower()
            posture = Posture.UNKNOWN
            if "sit" in txt and "active" in txt:
                posture = Posture.SITTING
            elif "stand" in txt or "walk" in txt:
                posture = Posture.STANDING
            self._last_telemetry = RobotTelemetry(
                connected=True,
                posture=posture,
                motors_enabled=True,
                last_updated_mono=now,
                is_simulated=False,
            )
            return self._last_telemetry
        except Exception:
            self._last_telemetry = RobotTelemetry(connected=False, is_simulated=False)
            return self._last_telemetry

    def get_telemetry(self) -> RobotTelemetry:
        return self._last_telemetry

    def send_rpc(self, method: str, params: dict[str, Any]) -> dict[str, Any]:
        # Strictly typed allowlist — never arbitrary shell!
        if method == "robot.stop":
            p = self._run("stop", timeout=8)
            return {"ok": p.returncode == 0, "simulated": False, "output": p.stdout.strip()}
        if method == "robot.do" and params.get("skill") == "sit_toggle":
            p = self._run("do", "sit_toggle", timeout=15)
            return {"ok": p.returncode == 0, "simulated": False, "output": p.stdout.strip()}
        if method == "robot.sound":
            tag = str(params.get("tag", "chirp"))
            if tag not in {"chirp", "greet", "coo", "alarm"}:
                return {"ok": False, "simulated": False, "error": "unsupported_sound_tag"}
            p = self._run("sound", tag, timeout=10)
            return {"ok": p.returncode == 0, "simulated": False, "output": p.stdout.strip()}
        return {"ok": False, "simulated": False, "error": f"method_requires_webrtc_control_channel:{method}"}


def compute_mouth_envelope(pcm_s16le: bytes, rate: int = 48000, step_hz: int = 12, max_open: float = 0.75) -> list[tuple[float, float]]:
    """Derive bounded, smoothed beak opening values (timestamp_s, 0..max_open) from actual playback PCM."""
    import array
    import math

    samples = array.array("h")
    samples.frombytes(pcm_s16le[: len(pcm_s16le) - (len(pcm_s16le) % 2)])
    if not samples:
        return [(0.0, 0.0)]
    hop = max(1, rate // step_hz)
    ema = 0.0
    out: list[tuple[float, float]] = []
    for idx in range(0, len(samples), hop):
        chunk = samples[idx : idx + hop]
        rms = math.sqrt(sum(s * s for s in chunk) / len(chunk)) / 32768.0
        target = min(max_open, rms * 3.2)
        ema = 0.45 * target + 0.55 * ema
        out.append((round(idx / rate, 3), round(ema, 3)))
    out.append((round(len(samples) / rate, 3), 0.0))  # Always close cleanly at end
    return out
