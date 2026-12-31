"""Reproducible local Windows AI pipeline benchmark (synthetic inputs only).

Tests existing local models on a local Windows workstation (configurable via env vars):
  1. Supertonic-3 ONNX TTS (RAM WAV rendering, no host speaker output)
  2. Parakeet TDT 0.6B v3 Q8 (NeMo-Speech.cpp ARM64 CUDA/CPU, external WAV input)
  3. Qwen4 35B-A3B Deutsch via Nibbler (127.0.0.1:8085) on German text + synthetic image

Appends measured rows to docs/Modellmessungen.csv when --record is passed.
"""
from __future__ import annotations

import argparse
import base64
import csv
import io
import json
import os
import statistics
import struct
import subprocess
import sys
import time
import urllib.request
import wave
import zlib
from pathlib import Path

FREESPEECH_DIR = Path(os.environ.get("MICRODUCK_FREESPEECH_DIR", ""))
TTS_SITE_PACKAGES = Path(os.environ.get("MICRODUCK_TTS_SITE_PACKAGES", ""))
PARAKEET_MODEL = os.environ.get("FREESPEECH_PARAKEET", "")
NIBBLER_URL = os.environ.get("MICRODUCK_LOCAL_LLM_URL", "http://127.0.0.1:8085/v1/chat/completions")
ROOT = Path(__file__).resolve().parent.parent
CSV_PATH = ROOT / "docs" / "Modellmessungen.csv"


def make_synthetic_mug_png(w: int = 192, h: int = 192, bg=(240, 240, 240), mug=(30, 95, 215)) -> bytes:
    """Create a simple synthetic PNG with a blue mug silhouette (no personal images)."""
    rows = []
    for y in range(h):
        row = bytearray([0])
        for x in range(w):
            in_body = 56 <= x <= 132 and 52 <= y <= 148
            in_handle = (132 < x <= 156 and 72 <= y <= 126) and not (132 < x <= 146 and 84 <= y <= 114)
            color = mug if (in_body or in_handle) else bg
            row.extend(color)
        rows.append(bytes(row))
    raw = b"".join(rows)

    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(raw))
        + chunk(b"IEND", b"")
    )


def wav_duration_ms(wav_bytes: bytes) -> float:
    with wave.open(io.BytesIO(wav_bytes), "rb") as w:
        return (w.getnframes() / w.getframerate()) * 1000.0


def run_benchmark(warm_runs: int = 10, record_csv: bool = False) -> dict:
    sys.path.insert(0, str(FREESPEECH_DIR))
    sys.path.insert(0, str(TTS_SITE_PACKAGES))
    import neural_voice  # type: ignore

    report: dict = {"host": "Windows-ARM64-RTX-Spark-N1X", "warm_runs": warm_runs}

    # 1. Supertonic-3 TTS (RAM only)
    t0 = time.perf_counter()
    synth = neural_voice.Synth("F1")
    tts_load_ms = (time.perf_counter() - t0) * 1000.0

    test_phrases = [
        ("Zahl_47", "Siebenundvierzig."),
        ("Haeferl_Farbe", "Das Häferl ist blau."),
        ("Schluessel_Frage", "Ich sehe leider keinen Schlüssel am Tisch."),
        ("Kamera_Verdeckt", "Ich sehe gerade nichts, die Kamera ist verdeckt."),
    ]
    tts_cold_t0 = time.perf_counter()
    wav_cold = synth.render(test_phrases[0][1])
    tts_cold_ms = (time.perf_counter() - tts_cold_t0) * 1000.0
    tts_cold_audio_ms = wav_duration_ms(wav_cold)

    tts_warm_times = []
    sample_wavs = {}
    for i in range(warm_runs):
        name, text = test_phrases[i % len(test_phrases)]
        ts = time.perf_counter()
        wbytes = synth.render(text)
        dt = (time.perf_counter() - ts) * 1000.0
        tts_warm_times.append((name, text, dt, wav_duration_ms(wbytes)))
        sample_wavs[name] = (text, wbytes)

    report["supertonic3_cpu"] = {
        "load_ms": round(tts_load_ms, 1),
        "cold_ms": round(tts_cold_ms, 1),
        "cold_audio_ms": round(tts_cold_audio_ms, 1),
        "warm_median_ms": round(statistics.median(x[2] for x in tts_warm_times), 1),
        "warm_max_ms": round(max(x[2] for x in tts_warm_times), 1),
        "rtf_median": round(statistics.median(x[2] / x[3] for x in tts_warm_times), 3),
        "sample_rate": synth.rate,
    }

    # 2. Parakeet TDT 0.6B v3 Q8 via NeMo-Speech.cpp (CUDA)
    env = dict(os.environ)
    env["CUDA_VISIBLE_DEVICES"] = "0"
    if PARAKEET_MODEL:
        env["FREESPEECH_PARAKEET"] = PARAKEET_MODEL
    t_asr0 = time.perf_counter()
    proc = subprocess.Popen(
        [sys.executable, "-I", "-S", "-B", str(FREESPEECH_DIR / "audio_local.py"), "--asr-cuda"],
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        env=env,
        cwd=str(FREESPEECH_DIR),
    )
    assert proc.stdin and proc.stdout
    proc.stdin.write(b"\n")
    proc.stdin.flush()
    ready_line = proc.stdout.readline().decode("utf-8", "replace").strip()
    asr_load_ms = (time.perf_counter() - t_asr0) * 1000.0

    asr_runs = []
    try:
        for i in range(warm_runs + 1):
            name, _ = test_phrases[i % len(test_phrases)]
            ref_text, wbytes = sample_wavs[name]
            ts = time.perf_counter()
            proc.stdin.write(base64.b64encode(wbytes) + b"\n")
            proc.stdin.flush()
            out_line = proc.stdout.readline().decode("utf-8", "replace").strip()
            dt = (time.perf_counter() - ts) * 1000.0
            decoded = json.loads(out_line) if out_line.startswith('"') else out_line
            asr_runs.append({
                "case": name,
                "kind": "Kalt" if i == 0 else "Warm",
                "ms": round(dt, 1),
                "ref": ref_text,
                "hyp": decoded,
            })
    finally:
        proc.kill()
        proc.wait(timeout=5)

    warm_asr_ms = [r["ms"] for r in asr_runs[1:]]
    report["parakeet_q8_cuda"] = {
        "ready": ready_line,
        "load_ms": round(asr_load_ms, 1),
        "cold_ms": asr_runs[0]["ms"],
        "warm_median_ms": round(statistics.median(warm_asr_ms), 1),
        "warm_max_ms": round(max(warm_asr_ms), 1),
        "samples": asr_runs[:4],
    }

    # 3. Qwen4 35B-A3B Deutsch (Nibbler 127.0.0.1:8085) — synthetic blue mug + Austrian/German questions
    mug_b64 = base64.b64encode(make_synthetic_mug_png()).decode("ascii")
    dark_b64 = base64.b64encode(make_synthetic_mug_png(bg=(5, 5, 5), mug=(5, 5, 5))).decode("ascii")
    vlm_cases = [
        ("Was_halte_ich_da", "Was halte ich da?", mug_b64),
        ("Farbe_Haeferl", "Welche Farbe hat das Häferl?", mug_b64),
        ("Schluessel_Suche", "Siehst du noch den Schlüssel?", mug_b64),
        ("Kamera_Verdeckt", "Was siehst du gerade?", dark_b64),
    ]
    vlm_runs = []
    for i in range(warm_runs + 1):
        cname, question, img_b64 = vlm_cases[i % len(vlm_cases)]
        payload = {
            "model": "qwen4-35b-a3b-nibbler",
            "messages": [
                {
                    "role": "system",
                    "content": (
                        "Du bist eine neugierige kleine Roboter-Ente. Antworte kurz, natürlich auf Deutsch "
                        "mit leicht österreichischem Einschlag (1 kurzer Satz). Wenn das Bild nur schwarz oder "
                        "verdeckt ist, sag offen, dass du gerade nichts sicher sehen kannst."
                    ),
                },
                {
                    "role": "user",
                    "content": [
                        {"type": "text", "text": question},
                        {"type": "image_url", "image_url": {"url": f"data:image/png;base64,{img_b64}"}},
                    ],
                },
            ],
            "max_tokens": 48,
            "temperature": 0.1,
            "chat_template_kwargs": {"enable_thinking": False},
        }
        ts = time.perf_counter()
        req = urllib.request.Request(
            NIBBLER_URL,
            data=json.dumps(payload).encode("utf-8"),
            headers={"Content-Type": "application/json"},
        )
        with urllib.request.urlopen(req, timeout=30) as resp:
            obj = json.loads(resp.read().decode("utf-8"))
        dt = (time.perf_counter() - ts) * 1000.0
        ans = obj["choices"][0]["message"]["content"].strip()
        vlm_runs.append({
            "case": cname,
            "kind": "Kalt" if i == 0 else "Warm",
            "ms": round(dt, 1),
            "answer": ans,
        })

    warm_vlm_ms = [r["ms"] for r in vlm_runs[1:]]
    report["qwen4_nibbler_vlm"] = {
        "cold_ms": vlm_runs[0]["ms"],
        "warm_median_ms": round(statistics.median(warm_vlm_ms), 1),
        "warm_max_ms": round(max(warm_vlm_ms), 1),
        "samples": vlm_runs[:4],
    }

    if record_csv and CSV_PATH.is_file():
        rows = []
        for idx, r in enumerate(vlm_runs):
            tts_ms = tts_warm_times[idx % len(tts_warm_times)][2]
            aud_ms = tts_warm_times[idx % len(tts_warm_times)][3]
            rows.append([
                "Windows-ARM64",
                "qwen4-35b-a3b-nibbler+parakeet-q8+supertonic-3",
                "Nibbler+NeMo-0.3.0+ORT-CPU",
                "CUDA+CPU",
                r["case"],
                str(idx + 1),
                r["kind"],
                "12",
                str(round(r["ms"] + tts_ms, 1)),
                str(round(tts_ms, 1)),
                str(round(aud_ms, 1)),
                "0",
                "ja",
                "klar-de",
                "n/a",
                "normal",
                "synthetisch-ram",
                "synthetisch-ram",
                r["answer"].replace(";", ",")[:120],
            ])
        with CSV_PATH.open("a", encoding="utf-8", newline="") as f:
            writer = csv.writer(f, delimiter=";")
            writer.writerows(rows)

    return report


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--warm-runs", type=int, default=10)
    ap.add_argument("--record", action="store_true", help="Append results to docs/Modellmessungen.csv")
    args = ap.parse_args()
    res = run_benchmark(warm_runs=args.warm_runs, record_csv=args.record)
    print(json.dumps(res, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
