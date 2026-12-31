"""Deterministic safety & command gatekeeper for Microduck.

Enforces AUFTRAG.md §7:
  - LLMs NEVER emit raw shell, RPC, joint angles, or motor commands.
  - Only authorized user speech/UI inputs can trigger actions; OCR, duck echo,
    background speech, and LLM text are strictly rejected.
  - Priority STOP/QUIET/SLEEP bypasses LLM and pending job queues.
  - Handles sit_toggle safely using confirmed posture state, duplicate suppression,
    negations, questions, quotes, operating levels (1..4), and safety telemetry.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum
import re
import time


class OperatingLevel(int, Enum):
    DIAGNOSTIC = 1          # Default: no movement at all
    SEATED_COMPANION = 2    # Speech, gaze, beak, small safe head gestures; no posture/walk
    SUPERVISED_PLAY = 3     # Floor play with explicit session approval & gamepad ready
    MOBILITY = 4            # Separate extension, bounded steps only after verified stop


class InputSource(str, Enum):
    USER_VOICE = "user_voice"
    USER_UI = "user_ui"
    DUCK_ECHO = "duck_echo"
    CAMERA_OCR = "camera_ocr"
    BACKGROUND_SPEECH = "background_speech"
    LLM_OUTPUT = "llm_output"


class Intent(str, Enum):
    NONE = "NONE"
    STOP = "STOP"
    QUIET = "QUIET"
    SLEEP = "SLEEP"
    SIT = "SIT"
    STAND = "STAND"
    LOOK_AT_USER = "LOOK_AT_USER"
    LOOK_LEFT = "LOOK_LEFT"
    LOOK_RIGHT = "LOOK_RIGHT"
    NOD = "NOD"
    SHAKE_NO = "SHAKE_NO"
    HAPPY = "HAPPY"
    CURIOUS = "CURIOUS"
    QUACK = "QUACK"


class Posture(str, Enum):
    STANDING = "standing"
    SITTING = "sitting"
    LYING = "lying"
    FALLEN = "fallen"
    DISABLED = "disabled"
    UNKNOWN = "unknown"


PROTECTED_WORDS = frozenset({
    "stopp", "stop", "aus", "bleib", "ruhe", "sei still", "notaus", "not-aus", "schlaf gut"
})

ALLOWED_ROUTINE_ACTIONS = frozenset({
    "head_tilt", "nod", "shake_no", "look_left", "look_right", "look_center", "quack", "happy", "curious"
})

_NEGATION_RE = re.compile(r"\b(nicht|net|ned|kein|keine|bloß\s+nicht|ja\s+nicht|niemals)\b", re.I)
_QUOTE_OR_QUESTION_RE = re.compile(
    r"(\?|was\s+bedeutet|was\s+heißt|was\s+heisst|sag\s+einmal|sag\s+mal|er\s+hat\s+gesagt|sie\s+hat\s+gesagt|bedeutet\s+das\s+wort)",
    re.I,
)


@dataclass
class RobotTelemetry:
    connected: bool = False
    posture: Posture = Posture.UNKNOWN
    motors_enabled: bool = False
    battery_pct: float | None = None
    motor_temp_c: float | None = None
    picked_up: bool = False
    fallen: bool = False
    busy_action: str | None = None
    last_updated_mono: float = 0.0
    is_simulated: bool = True

    def is_fresh(self, now_mono: float, max_age_s: float = 5.0) -> bool:
        return self.connected and (now_mono - self.last_updated_mono) <= max_age_s

    def safety_block_reason(self, now_mono: float) -> str | None:
        if not self.connected:
            return "reject_disconnected"
        if not self.is_fresh(now_mono):
            return "reject_stale_state"
        if self.fallen or self.posture in (Posture.FALLEN, Posture.LYING):
            return "reject_unsafe_posture"
        if self.picked_up:
            return "reject_picked_up"
        if self.battery_pct is not None and self.battery_pct < 12.0:
            return "reject_critical_battery"
        if self.motor_temp_c is not None and self.motor_temp_c >= 65.0:
            return "reject_over_temperature"
        return None


@dataclass
class ParsedCommand:
    intent: Intent
    must_bypass_llm: bool
    reason: str = ""


@dataclass
class GateDecision:
    allowed: bool
    action_code: str
    rpc_method: str | None = None
    rpc_params: dict = field(default_factory=dict)
    user_message_de: str = ""


def normalize_text(text: str) -> str:
    cleaned = re.sub(r"[.,!;:„“\"'()\[\]]+", " ", text.lower())
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    return cleaned


def is_negated_or_question(text: str) -> bool:
    """Return True if an utterance is negated, quoted, or a question (must not trigger motion/skills)."""
    raw = (text or "").strip()
    if not raw:
        return False
    return bool(_NEGATION_RE.search(raw) or _QUOTE_OR_QUESTION_RE.search(raw))


def parse_deterministic_command(text: str, source: InputSource = InputSource.USER_VOICE) -> ParsedCommand:
    if source not in (InputSource.USER_VOICE, InputSource.USER_UI):
        return ParsedCommand(Intent.NONE, False, f"untrusted_source:{source.value}")

    raw = text.strip()
    if not raw:
        return ParsedCommand(Intent.NONE, False, "empty")

    norm = normalize_text(raw)

    # 1. Priority safety & quiet commands ALWAYS checked first (even if punctuation differs)
    if re.search(r"\b(stopp|stop|notaus|not aus)\b", norm) or norm in ("aus", "bleib") or re.search(r"\bbleib\b.*\bstehen\b", norm) or re.match(r"^(ente\s+)?(aus|bleib)\b", norm):
        return ParsedCommand(Intent.STOP, True, "priority_stop")

    if re.search(r"\b(sei still|ruhe|heute nicht)\b", norm):
        return ParsedCommand(Intent.QUIET, True, "priority_quiet")

    if re.search(r"\bschlaf gut\b", norm):
        return ParsedCommand(Intent.SLEEP, True, "priority_sleep")

    # 2. Reject negations, questions, and quotes for movement/gesture intents
    if _NEGATION_RE.search(raw) or _QUOTE_OR_QUESTION_RE.search(raw):
        return ParsedCommand(Intent.NONE, False, "negation_or_quote_or_question")

    # 3. Deterministic posture & gesture commands
    if re.search(r"\b(sitz|setz dich|setz di hin|hinsetzen)\b", norm):
        return ParsedCommand(Intent.SIT, True, "matched_sit")
    if re.search(r"\b(steh auf|aufstehen)\b", norm):
        return ParsedCommand(Intent.STAND, True, "matched_stand")
    if re.search(r"\b(schau mich an|guck mich an|sieh mich an)\b", norm):
        return ParsedCommand(Intent.LOOK_AT_USER, True, "matched_look_user")
    if re.search(r"\b(schau nach links|blick nach links|links schauen)\b", norm):
        return ParsedCommand(Intent.LOOK_LEFT, True, "matched_look_left")
    if re.search(r"\b(schau nach rechts|blick nach rechts|rechts schauen)\b", norm):
        return ParsedCommand(Intent.LOOK_RIGHT, True, "matched_look_right")
    if re.search(r"\b(nick einmal|nicken|nicke)\b", norm):
        return ParsedCommand(Intent.NOD, True, "matched_nod")
    if re.search(r"\b(sag nein|kopf schütteln|kopfschütteln)\b", norm):
        return ParsedCommand(Intent.SHAKE_NO, True, "matched_shake_no")
    if re.search(r"\b(freu dich|jubel)\b", norm):
        return ParsedCommand(Intent.HAPPY, True, "matched_happy")
    if re.search(r"\b(sei neugierig|neugierig)\b", norm):
        return ParsedCommand(Intent.CURIOUS, True, "matched_curious")
    if re.search(r"\b(quak|quaken)\b", norm):
        return ParsedCommand(Intent.QUACK, True, "matched_quack")

    return ParsedCommand(Intent.NONE, False, "no_deterministic_match")


class SafetyGatekeeper:
    """Evaluates intents against operating level, host ownership, posture, and dedup window."""

    def __init__(self, dedup_window_s: float = 2.5):
        self.level: OperatingLevel = OperatingLevel.DIAGNOSTIC
        self.supervised_session_approved: bool = False
        self.active_host_owner: bool = True
        self.dedup_window_s = dedup_window_s
        self._last_cmd: tuple[Intent, float] | None = None
        self._in_flight_posture_change: bool = False

    def set_operating_level(self, level: OperatingLevel, supervised_floor_confirmed: bool = False, gamepad_ready: bool = False) -> tuple[bool, str]:
        if level in (OperatingLevel.SUPERVISED_PLAY, OperatingLevel.MOBILITY):
            if not (supervised_floor_confirmed and gamepad_ready):
                return False, "Freigabe verweigert: freie Bodenfläche, Aufsicht und griffbereites Gamepad müssen bestätigt sein."
            self.supervised_session_approved = True
        else:
            self.supervised_session_approved = False
        self.level = level
        return True, f"Betriebsstufe {level.value} aktiv."

    def notify_posture_confirmed(self) -> None:
        self._in_flight_posture_change = False

    def notify_connection_lost(self) -> None:
        # Never resume queued/stale motion after reconnect
        self._in_flight_posture_change = False
        self._last_cmd = None

    def evaluate(
        self,
        intent: Intent,
        telemetry: RobotTelemetry,
        now_mono: float | None = None,
    ) -> GateDecision:
        now = time.monotonic() if now_mono is None else now_mono

        if intent == Intent.NONE:
            return GateDecision(False, "noop", user_message_de="")

        # STOP always goes through immediately!
        if intent == Intent.STOP:
            self._in_flight_posture_change = False
            self._last_cmd = None
            return GateDecision(
                True,
                "send_stop",
                rpc_method="robot.stop",
                rpc_params={},
                user_message_de="Stopp gesendet. Alle ausstehenden Aktionen verworfen. Bei Bedarf Gamepad nutzen.",
            )

        if intent == Intent.QUIET:
            return GateDecision(True, "silence_speech", user_message_de="Alles klar, ich bin still.")

        if not self.active_host_owner:
            return GateDecision(False, "reject_not_active_host", user_message_de="Dieser Host hat aktuell keine aktive Steuerung.")

        # Duplicate suppression for repeated identical voice triggers
        if self._last_cmd is not None:
            prev_intent, prev_t = self._last_cmd
            if prev_intent == intent and (now - prev_t) < self.dedup_window_s:
                return GateDecision(False, "reject_duplicate", user_message_de="Doppelten Befehl ignoriert.")

        if intent == Intent.QUACK:
            if not telemetry.connected:
                return GateDecision(False, "reject_disconnected", user_message_de="Keine Verbindung zur Ente.")
            self._last_cmd = (intent, now)
            return GateDecision(True, "send_sound_quack", rpc_method="robot.sound", rpc_params={"tag": "chirp"}, user_message_de="Quak!")

        # All physical motions require healthy, fresh telemetry
        block = telemetry.safety_block_reason(now)
        if block:
            return GateDecision(False, block, user_message_de=f"Bewegung blockiert ({block}).")

        # Posture changes (SIT / STAND / SLEEP)
        if intent in (Intent.SIT, Intent.STAND, Intent.SLEEP):
            if self.level.value < OperatingLevel.SUPERVISED_PLAY.value:
                return GateDecision(
                    False,
                    "reject_operating_level",
                    user_message_de=f"Sitzwechsel in Betriebsstufe {self.level.value} gesperrt.",
                )
            if not telemetry.motors_enabled:
                return GateDecision(False, "reject_motors_unavailable", user_message_de="Motoren sind nicht bereit.")
            if self._in_flight_posture_change or telemetry.busy_action:
                return GateDecision(False, "reject_action_in_flight", user_message_de="Es läuft noch eine Bewegung – kein zweiter Wechsel.")
            if telemetry.posture == Posture.UNKNOWN:
                return GateDecision(False, "reject_unknown_state", user_message_de="Sitzstatus unbekannt – kein blinder Wechsel.")
            if telemetry.posture in (Posture.FALLEN, Posture.LYING, Posture.DISABLED):
                return GateDecision(False, "reject_unsafe_posture", user_message_de="Unsichere Haltung – zuerst manuell prüfen.")

            target_sit = intent in (Intent.SIT, Intent.SLEEP)
            if target_sit and telemetry.posture == Posture.SITTING:
                return GateDecision(False, "noop_already_at_target", user_message_de="Ich sitze schon.")
            if (not target_sit) and telemetry.posture == Posture.STANDING:
                return GateDecision(False, "noop_already_at_target", user_message_de="Ich stehe schon.")

            self._in_flight_posture_change = True
            self._last_cmd = (intent, now)
            return GateDecision(
                True,
                "send_sit_toggle",
                rpc_method="robot.do",
                rpc_params={"skill": "sit_toggle"},
                user_message_de="Setze mich hin." if target_sit else "Stehe auf.",
            )

        # Head/gaze/small gestures (allowed from Level 2 upward)
        if self.level.value < OperatingLevel.SEATED_COMPANION.value:
            return GateDecision(
                False,
                "reject_operating_level",
                user_message_de="Diagnosemodus (Stufe 1): Kopfbewegungen sind gesperrt.",
            )

        self._last_cmd = (intent, now)
        if intent == Intent.LOOK_AT_USER:
            return GateDecision(True, "send_look_user", rpc_method="robot.look", rpc_params={"x": 1.0, "y": 0.0, "z": 0.25}, user_message_de="Ich schau dich an.")
        if intent == Intent.LOOK_LEFT:
            return GateDecision(True, "send_look_left", rpc_method="robot.head", rpc_params={"neck_pitch": 0.0, "head_pitch": 0.0, "head_yaw": 0.45, "head_roll": 0.0}, user_message_de="Ich schau nach links.")
        if intent == Intent.LOOK_RIGHT:
            return GateDecision(True, "send_look_right", rpc_method="robot.head", rpc_params={"neck_pitch": 0.0, "head_pitch": 0.0, "head_yaw": -0.45, "head_roll": 0.0}, user_message_de="Ich schau nach rechts.")
        if intent == Intent.NOD:
            return GateDecision(True, "send_nod", rpc_method="robot.head", rpc_params={"neck_pitch": 0.0, "head_pitch": -0.25, "head_yaw": 0.0, "head_roll": 0.0}, user_message_de="Genickt.")
        if intent == Intent.SHAKE_NO:
            return GateDecision(True, "send_shake_no", rpc_method="robot.head", rpc_params={"neck_pitch": 0.0, "head_pitch": 0.0, "head_yaw": 0.3, "head_roll": 0.0}, user_message_de="Kopf geschüttelt.")
        if intent == Intent.CURIOUS:
            return GateDecision(True, "send_curious", rpc_method="robot.head", rpc_params={"neck_pitch": 0.0, "head_pitch": 0.1, "head_yaw": 0.0, "head_roll": 0.28}, user_message_de="Hm, spannend!")
        if intent == Intent.HAPPY:
            return GateDecision(True, "send_happy", rpc_method="robot.sound", rpc_params={"tag": "greet"}, user_message_de="Freu mich!")

        return GateDecision(False, "unhandled_intent", user_message_de="")


def validate_custom_routine(trigger_phrase: str, actions: list[str]) -> tuple[bool, str]:
    """Validate learned routine rules per AUFTRAG.md §8."""
    norm = normalize_text(trigger_phrase)
    if not norm or len(norm) < 2:
        return False, "Auslösewort ist zu kurz."
    for pw in PROTECTED_WORDS:
        if pw == norm or re.search(rf"\b{re.escape(pw)}\b", norm):
            return False, f"Geschütztes Wort „{pw}“ darf nicht überschrieben werden."
    if not actions or len(actions) > 3:
        return False, "Routinen sind auf 1 bis 3 kompatible Aktionen begrenzt."
    for act in actions:
        if act not in ALLOWED_ROUTINE_ACTIONS:
            return False, f"Aktion „{act}“ ist für freie Lernroutinen nicht erlaubt."
    return True, "OK"
