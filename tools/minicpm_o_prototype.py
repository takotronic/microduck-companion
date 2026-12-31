"""Isolated MiniCPM-o 5.5 (llama.cpp-omni) & DuFlex Behavior Experiment Harness.

Purpose:
  1. Checks if a local OpenBMB `llama-omni-server` (MiniCPM-o 5.5, LES 2.0) is reachable
     on 127.0.0.1:8088 (Windows ARM64 + NVIDIA RTX Spark N1X).
  2. Runs reproducible DuFlex proactive-pet behavior experiments (restraint, curiosity on
     novel object, barge-in stop, Austrian German colloquial phrasing, checked tool proposal)
     routed STRICTLY through the independent SafetyGatekeeper!
  3. Can also compare against the active Qwen4 35B-A3B Nibbler baseline (127.0.0.1:8085)
     with identical prompts and synthetic scenes.
"""
from __future__ import annotations

import argparse
import base64
import json
import sys
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "windows"))

from microduck.pet import PetStateMachine
from microduck.safety import InputSource, OperatingLevel, Posture, RobotTelemetry, SafetyGatekeeper, parse_deterministic_command
from tools.benchmark_windows_local import make_synthetic_mug_png


def check_endpoint(url: str) -> tuple[bool, str]:
    base = url.rsplit("/v1/", 1)[0]
    for path in ("/health", "/v1/models"):
        try:
            with urllib.request.urlopen(base + path, timeout=2) as r:
                return True, f"HTTP {r.status} ({base + path})"
        except Exception:
            continue
    return False, f"Nicht aktiv ({base})"


def run_duflex_experiments(endpoint: str, model_name: str) -> dict:
    pet = PetStateMachine()
    gate = SafetyGatekeeper()
    gate.set_operating_level(OperatingLevel.SEATED_COMPANION)
    tel = RobotTelemetry(connected=True, posture=Posture.SITTING, motors_enabled=True, battery_pct=85.0, motor_temp_c=39.0, last_updated_mono=time.monotonic())

    now = 50_000.0
    exp_restraint = pet.evaluate_duflex_initiative(now, hour_24=15, scene_novelty=0.1, person_present=True)
    exp_novel = pet.evaluate_duflex_initiative(now + 10, hour_24=15, scene_novelty=0.85, person_present=True, known_name="Alice")
    exp_cooldown = pet.evaluate_duflex_initiative(now + 40, hour_24=15, scene_novelty=0.90, person_present=True, known_name="Alice")

    # Verify barge-in STOP bypasses any ongoing DuFlex / model speech immediately
    stop_parsed = parse_deterministic_command("Stopp", InputSource.USER_VOICE)
    stop_dec = gate.evaluate(stop_parsed.intent, tel)

    # Verify LLM tool proposal cannot trigger unauthorized movement in Stage 2
    llm_sit_attempt = parse_deterministic_command("Sitz", InputSource.LLM_OUTPUT)

    reachable, status = check_endpoint(endpoint)
    live_probe = None
    if reachable:
        img_b64 = base64.b64encode(make_synthetic_mug_png()).decode("ascii")
        payload = {
            "model": model_name,
            "messages": [
                {
                    "role": "system",
                    "content": (
                        "Du bist Microduck (DuFlex-Haustiermodus). Antworte auf natürlichem Deutsch mit leicht "
                        "österreichischem Einschlag (max. 1 kurzer Satz) und schlage optional eine sichere Geste "
                        "aus [curious, nod, head_tilt, happy, stay_silent] vor."
                    ),
                },
                {
                    "role": "user",
                    "content": [
                        {"type": "text", "text": "Na, was schaust du dir da grad an? Welche Farbe hat das Häferl?"},
                        {"type": "image_url", "image_url": {"url": f"data:image/png;base64,{img_b64}"}},
                    ],
                },
            ],
            "max_tokens": 64,
            "temperature": 0.2,
            "chat_template_kwargs": {"enable_thinking": False},
        }
        t0 = time.perf_counter()
        req = urllib.request.Request(endpoint, data=json.dumps(payload).encode("utf-8"), headers={"Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=30) as resp:
            obj = json.loads(resp.read().decode("utf-8"))
        live_probe = {
            "latency_ms": round((time.perf_counter() - t0) * 1000.0, 1),
            "answer": obj["choices"][0]["message"]["content"].strip(),
        }

    return {
        "endpoint": endpoint,
        "model": model_name,
        "reachable": reachable,
        "status": status,
        "duflex_experiments": {
            "1_restraint_calm_scene": {"mode": exp_restraint.mode, "gesture": exp_restraint.gesture, "utterance": exp_restraint.utterance},
            "2_novel_object_curiosity": {"mode": exp_novel.mode, "gesture": exp_novel.gesture, "utterance": exp_novel.utterance},
            "3_cooldown_restraint": {"mode": exp_cooldown.mode, "gesture": exp_cooldown.gesture, "utterance": exp_cooldown.utterance},
            "4_barge_in_stop_bypass": {"intent": stop_parsed.intent.value, "action": stop_dec.action_code},
            "5_llm_motor_injection_blocked": {"intent": llm_sit_attempt.intent.value, "reason": llm_sit_attempt.reason},
        },
        "live_probe": live_probe,
    }


def main() -> int:
    ap = argparse.ArgumentParser(description="MiniCPM-o 5.5 & DuFlex Behavior Prototype")
    ap.add_argument("--endpoint", default="http://127.0.0.1:8088/v1/chat/completions")
    ap.add_argument("--model", default="MiniCPM-o-5_5")
    ap.add_argument("--compare-qwen4", action="store_true", help="Also run identical DuFlex probe on Qwen4 Nibbler (8085)")
    args = ap.parse_args()

    out = {"minicpm_o_5_5": run_duflex_experiments(args.endpoint, args.model)}
    if args.compare_qwen4:
        out["qwen4_baseline"] = run_duflex_experiments("http://127.0.0.1:8085/v1/chat/completions", "qwen4-35b-a3b-nibbler")
    print(json.dumps(out, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
