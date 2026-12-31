"""9-state living pet personality engine, DuFlex-style proactive policy, and games.

Implements the full 9-state companion model:
  - 9 interacting internal states:
      Neugier, Aufmerksamkeit, Energie, Spieltrieb, Vertrautheit,
      Langeweile, Unsicherheit, Stimmung, Müdigkeit (separate from battery!).
  - Restraint as a core virtue: often a head tilt, gaze shift, or soft quack
    replaces speaking. Strict cooldowns & quiet hours.
  - DuFlex-compatible proactive decision output (always validated by SafetyGatekeeper!).
  - 3 core playable games + extensible hook for Logopädie & 3D-printed play objects.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum
import random


class PetMood(str, Enum):
    RUHE = "Ruhe"
    AUFMERKSAM = "Aufmerksam"
    NEUGIERIG = "Neugierig"
    VERSPIELT = "Verspielt"
    BESCHAEFTIGT = "Beschäftigt"
    MUEDE = "Müde"


@dataclass
class PetConfig:
    spontaneous_interval_s: float = 600.0   # Max 1 spoken initiative / 10 min
    rejection_cooldown_s: float = 1800.0    # >= 30 min pause after rejection
    reunion_absence_s: float = 1800.0       # >= 30 min away triggers reunion greeting
    quiet_hour_start: int = 22
    quiet_hour_end: int = 7
    talkativeness: float = 0.45             # Restraint default: subtle, not chatty
    humor_level: float = 0.65               # Subtle Austrian wit


@dataclass
class DuFlexDecision:
    mode: str                 # "stay_silent" | "body_language_only" | "speak_and_gesture" | "ask_clarification"
    gesture: str | None
    utterance: str | None
    factors: list[str]


class PetStateMachine:
    """Dynamic 9-state interacting pet model."""

    def __init__(self, config: PetConfig | None = None):
        self.config = config or PetConfig()
        self.mood: PetMood = PetMood.RUHE
        # 9 interacting internal states (0.0 .. 1.0)
        self.curiosity: float = 0.58       # Neugier
        self.attention: float = 0.50       # Aufmerksamkeit
        self.energy: float = 0.80          # Energie (separate from real battery!)
        self.playfulness: float = 0.52     # Spieltrieb
        self.familiarity: float = 0.45     # Vertrautheit
        self.boredom: float = 0.20         # Langeweile
        self.uncertainty: float = 0.15     # Unsicherheit
        self.valence: float = 0.72         # Stimmung (0=grumpy/shy .. 1=delighted)
        self.fatigue: float = 0.18         # Müdigkeit

        self.quiet_mode: bool = False
        self.last_spoken_initiative_ts: float = 0.0
        self.rejected_until_ts: float = 0.0
        self.last_person_seen_ts: float = 0.0
        self.last_interaction_ts: float = 0.0
        self.praise_bonus: float = 0.0

    def _clamp(self, v: float) -> float:
        return max(0.0, min(1.0, v))

    def _recompute_mood(self) -> None:
        if self.quiet_mode or self.fatigue >= 0.78:
            self.mood = PetMood.MUEDE if self.fatigue >= 0.78 else PetMood.RUHE
        elif self.playfulness >= 0.72 and self.energy >= 0.45:
            self.mood = PetMood.VERSPIELT
        elif self.curiosity >= 0.68 or self.uncertainty >= 0.55:
            self.mood = PetMood.NEUGIERIG
        elif self.attention >= 0.60:
            self.mood = PetMood.AUFMERKSAM
        else:
            self.mood = PetMood.RUHE

    def tick(self, elapsed_s: float, hour_24: int, battery_pct: float | None = None) -> None:
        """Advance natural time-dependent state drift."""
        mins = max(0.0, elapsed_s / 60.0)
        self.boredom = self._clamp(self.boredom + 0.015 * mins)
        self.fatigue = self._clamp(self.fatigue + 0.008 * mins)
        self.energy = self._clamp(self.energy - 0.006 * mins)
        if self.is_quiet_hours(hour_24):
            self.fatigue = self._clamp(self.fatigue + 0.03 * mins)
        if battery_pct is not None and battery_pct < 25.0:
            self.energy = min(self.energy, 0.30)
        self._recompute_mood()

    def is_quiet_hours(self, hour_24: int) -> bool:
        s, e = self.config.quiet_hour_start, self.config.quiet_hour_end
        if s > e:
            return hour_24 >= s or hour_24 < e
        return s <= hour_24 < e

    def can_initiate_speech(self, now_ts: float, hour_24: int, mic_muted: bool = False) -> bool:
        if self.quiet_mode or mic_muted or self.is_quiet_hours(hour_24):
            return False
        if now_ts < self.rejected_until_ts:
            return False
        if self.last_spoken_initiative_ts > 0 and (now_ts - self.last_spoken_initiative_ts) < self.config.spontaneous_interval_s:
            return False
        return True

    def on_rejection(self, now_ts: float) -> str:
        self.quiet_mode = True
        self.playfulness = self._clamp(self.playfulness - 0.20)
        self.rejected_until_ts = now_ts + self.config.rejection_cooldown_s
        self._recompute_mood()
        return "Passt schon, ich geb Ruh."

    def on_wake(self, now_ts: float) -> str:
        self.quiet_mode = False
        self.attention = self._clamp(self.attention + 0.25)
        self.fatigue = self._clamp(self.fatigue - 0.15)
        self.last_interaction_ts = now_ts
        self._recompute_mood()
        return "Servus, bin wieder da!"

    def on_praise_or_pet(self, now_ts: float) -> tuple[str, str]:
        self.last_interaction_ts = now_ts
        self.praise_bonus = min(0.25, self.praise_bonus + 0.05)
        self.valence = self._clamp(self.valence + 0.14)
        self.playfulness = self._clamp(self.playfulness + 0.12)
        self.familiarity = self._clamp(self.familiarity + 0.06)
        self.boredom = self._clamp(self.boredom - 0.25)
        self.uncertainty = self._clamp(self.uncertainty - 0.15)
        self._recompute_mood()
        return "Danke dir, das tut gut!", "happy"

    def on_negative_feedback(self, now_ts: float) -> tuple[str, str]:
        self.last_interaction_ts = now_ts
        self.uncertainty = self._clamp(self.uncertainty + 0.20)
        self.playfulness = self._clamp(self.playfulness - 0.15)
        self.valence = self._clamp(self.valence - 0.08)
        self._recompute_mood()
        return "Alles klar, das mach ich nicht mehr.", "head_tilt"

    def on_person_seen(self, now_ts: float, hour_24: int, known_name: str | None = None) -> str | None:
        absent_s = (now_ts - self.last_person_seen_ts) if self.last_person_seen_ts > 0 else self.config.reunion_absence_s + 1
        self.last_person_seen_ts = now_ts
        self.attention = self._clamp(self.attention + 0.25)
        self.boredom = self._clamp(self.boredom - 0.20)
        if known_name:
            self.familiarity = self._clamp(self.familiarity + 0.08)
            self.uncertainty = self._clamp(self.uncertainty - 0.10)
        else:
            self.uncertainty = self._clamp(self.uncertainty + 0.12)
        self._recompute_mood()

        if absent_s >= self.config.reunion_absence_s and self.can_initiate_speech(now_ts, hour_24):
            self.last_spoken_initiative_ts = now_ts
            if known_name:
                return f"Servas {known_name}, schön dass du wieder da bist!"
            return "Hallo! Schön, dich wieder zu sehen."
        return None

    def on_novel_object(self, now_ts: float, hour_24: int) -> tuple[str | None, str]:
        self.curiosity = self._clamp(self.curiosity + 0.22)
        self.boredom = self._clamp(self.boredom - 0.30)
        self.attention = self._clamp(self.attention + 0.18)
        self._recompute_mood()
        if self.can_initiate_speech(now_ts, hour_24):
            self.last_spoken_initiative_ts = now_ts
            return "Hm, darf ich wissen, was das ist?", "curious"
        return None, "curious"

    def evaluate_duflex_initiative(
        self,
        now_ts: float,
        hour_24: int,
        scene_novelty: float,
        person_present: bool,
        known_name: str | None = None,
        mic_muted: bool = False,
    ) -> DuFlexDecision:
        """DuFlex-inspired proactive policy: decides silence vs body language vs speech."""
        factors = [
            f"Neugier={self.curiosity:.2f}",
            f"Langeweile={self.boredom:.2f}",
            f"Müdigkeit={self.fatigue:.2f}",
            f"Neuheit={scene_novelty:.2f}",
        ]
        if self.quiet_mode or self.is_quiet_hours(hour_24):
            return DuFlexDecision("stay_silent", None, None, factors + ["Ruhezeit/Ruhemodus"])
        if self.fatigue > 0.78:
            return DuFlexDecision("body_language_only", "head_tilt", None, factors + ["Müde → zurückhaltend"])
        if scene_novelty >= 0.70:
            self.curiosity = self._clamp(self.curiosity + 0.15)
            self._recompute_mood()
            if self.can_initiate_speech(now_ts, hour_24, mic_muted) and self.config.talkativeness >= 0.35:
                self.last_spoken_initiative_ts = now_ts
                return DuFlexDecision(
                    "speak_and_gesture",
                    "curious",
                    "Na schau, was liegt denn da Neues? Darf ich wissen, was das ist?",
                    factors + ["Neuer Gegenstand stabil sichtbar"],
                )
            return DuFlexDecision("body_language_only", "curious", None, factors + ["Stille Neugier (Cooldown aktiv)"])
        if person_present and self.boredom >= 0.70 and self.can_initiate_speech(now_ts, hour_24, mic_muted):
            self.last_spoken_initiative_ts = now_ts
            who = f" {known_name}" if known_name else ""
            return DuFlexDecision(
                "speak_and_gesture",
                "happy",
                f"Hey{who}, wollen wir eine kurze Runde 'Was fehlt?' spielen?",
                factors + ["Hohe Langeweile → Spielangebot"],
            )
        if person_present:
            return DuFlexDecision("body_language_only", "look_center", None, factors + ["Zurückhaltender Blickkontakt"])
        return DuFlexDecision("stay_silent", None, None, factors + ["Keine Veränderung"])

    def snapshot(self) -> dict:
        return {
            "mood": self.mood.value,
            "curiosity": round(self.curiosity, 2),
            "attention": round(self.attention, 2),
            "energy": round(self.energy, 2),
            "playfulness": round(self.playfulness, 2),
            "familiarity": round(self.familiarity, 2),
            "boredom": round(self.boredom, 2),
            "uncertainty": round(self.uncertainty, 2),
            "valence": round(self.valence, 2),
            "fatigue": round(self.fatigue, 2),
            "quiet_mode": self.quiet_mode,
        }


@dataclass
class GameSession:
    game_name: str
    active: bool = False
    round_num: int = 0
    score: int = 0
    state: dict = field(default_factory=dict)


class DuckGames:
    """Implements the 3 core games + modular hook for Logopädie & 3D-printed play objects."""

    def __init__(self) -> None:
        self.session: GameSession | None = None

    def start_whats_missing(self, initial_objects: list[str]) -> dict:
        objs = [o.strip() for o in initial_objects if o.strip()]
        if not 2 <= len(objs) <= 4:
            return {"ok": False, "message": "Zeig mir bitte zwei bis vier Gegenstände für 'Was fehlt?'."}
        self.session = GameSession("Was fehlt?", True, 1, 0, {"initial": objs})
        return {"ok": True, "game": "Was fehlt?", "message": f"Gemerkte Szene: {', '.join(objs)}. Nimm einen Gegenstand weg und sag Bescheid!"}

    def evaluate_whats_missing(self, current_objects: list[str], confidence: float = 0.9) -> dict:
        if not self.session or self.session.game_name != "Was fehlt?":
            return {"ok": False, "message": "Das Spiel 'Was fehlt?' läuft gerade nicht."}
        initial = self.session.state["initial"]
        cur_set = {c.strip().lower() for c in current_objects}
        missing = [o for o in initial if o.lower() not in cur_set]
        if confidence < 0.65:
            return {"ok": True, "uncertain": True, "message": "Ich bin mir nicht ganz sicher – kannst du die Gegenstände ein bisserl besser ins Bild halten?"}
        if len(missing) == 1:
            self.session.score += 1
            return {"ok": True, "guess": missing[0], "message": f"Ich glaub, das fehlt: {missing[0]}! Stimmt das?"}
        if len(missing) == 0:
            return {"ok": True, "guess": None, "message": "Hm, schaut so aus, als wär noch alles da."}
        return {"ok": True, "uncertain": True, "candidates": missing, "message": f"Mir fehlen gleich mehrere Dinge ({', '.join(missing)}). Welches hast du weggenommen?"}

    def start_find_mug(self, target_label: str, candidates: list[dict]) -> dict:
        if not candidates:
            return {"ok": False, "message": "Ich sehe gerade keine Kandidaten im Bild."}
        label = (target_label or "").strip() or "Lieblingsobjekt"
        ranked = sorted(candidates, key=lambda c: c.get("score", 0.0), reverse=True)
        best = ranked[0]
        self.session = GameSession("Finde das Objekt", True, 1, 0, {"target": label, "best": best, "candidates": ranked})
        pos = best.get("position", "mitte")
        look_action = {"links": "look_left", "rechts": "look_right"}.get(pos, "look_center")
        return {
            "ok": True,
            "game": "Finde das Objekt",
            "look_action": look_action,
            "chosen": best,
            "message": f"Ich schau nach {pos} – das ist dein {label}, oder?",
        }

    def feedback_find_mug(self, confirmed: bool) -> dict:
        if not self.session or self.session.game_name != "Finde das Objekt":
            return {"ok": False, "message": "Das Spiel 'Finde das Objekt' läuft gerade nicht."}
        target = self.session.state.get("target") or "Objekt"
        if confirmed:
            self.session.score += 1
            return {"ok": True, "gesture": "happy", "message": f"Jawohl! Hab mir dein {target} gemerkt."}
        return {"ok": True, "gesture": "curious", "needs_correction": True, "message": f"Ah, daneben! Zeig mir bitte noch einmal dein echtes {target}, dann korrigier ich das."}

    def start_copy_me(self, seed: int | None = None) -> dict:
        rng = random.Random(seed)
        pool = ["nod", "shake_no", "look_left", "look_right", "curious"]
        seq = [rng.choice(pool), rng.choice(pool)]
        self.session = GameSession("Mach's mir nach", True, 1, 0, {"sequence": seq, "pool": pool})
        return {"ok": True, "game": "Mach's mir nach", "sequence": seq, "message": f"Runde 1: Mach mir diese Folge nach: {', '.join(seq)}."}

    def submit_copy_me(self, matched: bool, via: str = "app_confirm") -> dict:
        if not self.session or self.session.game_name != "Mach's mir nach":
            return {"ok": False, "message": "Das Spiel 'Mach's mir nach' läuft gerade nicht."}
        if matched:
            self.session.score += 1
            self.session.round_num += 1
            next_move = random.choice(self.session.state["pool"])
            if len(self.session.state["sequence"]) < 5:
                self.session.state["sequence"].append(next_move)
            return {
                "ok": True,
                "confirmed_via": via,
                "score": self.session.score,
                "next_sequence": list(self.session.state["sequence"]),
                "message": f"Super gemacht! Runde {self.session.round_num}: {', '.join(self.session.state['sequence'])}.",
            }
        self.session.active = False
        return {"ok": True, "confirmed_via": via, "score": self.session.score, "message": f"Knapp daneben! Du hast {self.session.score} Runden geschafft."}
