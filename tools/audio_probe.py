"""Microduck Direct Audio Probe & First Number Dialog (Windows ARM64).

Strictly enforces hardware audio isolation:
  - NEVER uses laptop microphone or laptop speaker for duck audio verification.
  - Supports:
      1. --discover         : BLE scan & duck info via project-local duckctl (no movement!)
      2. --probe-alsa       : Read-only ALSA discovery + quiet 0.5s chime + 3s mic level test via SSH
      3. --number-dialog    : Real direct number dialog: Duck Mic -> Parakeet Q8 -> Supertonic-3 -> Duck Speaker
      4. --self-test        : Pure in-RAM synthetic loopback verification (clearly marked SIMULATED)

No personal audio recordings are persisted to disk.
"""
from __future__ import annotations

import argparse
import array
import base64
import io
import json
import math
import os
import re
import subprocess
import sys
import time
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DUCKCTL = ROOT / "tools" / "bin" / "duckctl.exe"
FREESPEECH_DIR = Path(os.environ.get("MICRODUCK_FREESPEECH_DIR", ""))
TTS_SITE_PACKAGES = Path(os.environ.get("MICRODUCK_TTS_SITE_PACKAGES", ""))
PARAKEET_MODEL = os.environ.get("FREESPEECH_PARAKEET", "")


def pcm_stats(pcm_s16le: bytes) -> dict:
    samples = array.array("h")
    samples.frombytes(pcm_s16le[: len(pcm_s16le) - (len(pcm_s16le) % 2)])
    if not samples:
        return {"samples": 0, "rms_dbfs": -120.0, "peak_dbfs": -120.0, "clipped": False}
    peak = max(abs(s) for s in samples)
    mean_sq = sum(s * s for s in samples) / len(samples)
    rms = math.sqrt(mean_sq)
    rms_db = 20.0 * math.log10(max(rms, 1e-6) / 32768.0)
    peak_db = 20.0 * math.log10(max(peak, 1e-6) / 32768.0)
    return {
        "samples": len(samples),
        "rms_dbfs": round(rms_db, 1),
        "peak_dbfs": round(peak_db, 1),
        "clipped": peak >= 32760,
    }


def make_gentle_chime_pcm(rate: int = 48000, duration_s: float = 0.55, amp: float = 0.12) -> bytes:
    """Quiet two-tone confirmation chime (-18 dBFS) for safe speaker bring-up."""
    total = int(rate * duration_s)
    half = total // 2
    out = array.array("h")
    for i in range(total):
        t = i / rate
        freq = 523.25 if i < half else 659.25
        env = min(1.0, i / (rate * 0.02), (total - i) / (rate * 0.04))
        val = int(math.sin(2.0 * math.pi * freq * t) * env * amp * 32767)
        out.append(max(-32767, min(32767, val)))
    return out.tobytes()


def resample_s16le_mono(pcm: bytes, src_rate: int, dst_rate: int) -> bytes:
    """Simple linear resampling for mono 16-bit PCM without external dependencies."""
    if src_rate == dst_rate:
        return pcm
    src = array.array("h")
    src.frombytes(pcm[: len(pcm) - (len(pcm) % 2)])
    if len(src) < 2:
        return pcm
    ratio = src_rate / dst_rate
    dst_len = int(len(src) / ratio)
    dst = array.array("h")
    max_idx = len(src) - 1
    for i in range(dst_len):
        pos = i * ratio
        idx = int(pos)
        frac = pos - idx
        s0 = src[idx]
        s1 = src[min(idx + 1, max_idx)]
        dst.append(int(s0 + (s1 - s0) * frac))
    return dst.tobytes()


def pcm_to_wav(pcm: bytes, rate: int) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setparams((1, 2, rate, 0, "NONE", "NONE"))
        w.writeframes(pcm)
    return buf.getvalue()


def wav_to_pcm(wav_bytes: bytes) -> tuple[int, bytes]:
    with wave.open(io.BytesIO(wav_bytes), "rb") as w:
        return w.getframerate(), w.readframes(w.getnframes())


class LocalSpeechEngine:
    """Uses local Parakeet Q8 ASR + Supertonic-3 ONNX TTS strictly in RAM (configured via env vars)."""

    def __init__(self, voice_style: str = "F1", use_cuda: bool = True):
        if str(FREESPEECH_DIR):
            sys.path.insert(0, str(FREESPEECH_DIR))
        if str(TTS_SITE_PACKAGES):
            sys.path.insert(0, str(TTS_SITE_PACKAGES))
        import neural_voice  # type: ignore

        self.synth = neural_voice.Synth(voice_style)
        self.use_cuda = use_cuda
        self._asr_proc: subprocess.Popen | None = None

    def start_asr(self) -> float:
        t0 = time.perf_counter()
        env = dict(os.environ)
        env["CUDA_VISIBLE_DEVICES"] = "0" if self.use_cuda else "-1"
        if PARAKEET_MODEL:
            env["FREESPEECH_PARAKEET"] = PARAKEET_MODEL
        self._asr_proc = subprocess.Popen(
            [
                sys.executable,
                "-I",
                "-S",
                "-B",
                str(FREESPEECH_DIR / "audio_local.py"),
                "--asr-cuda" if self.use_cuda else "--asr",
            ],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            env=env,
            cwd=str(FREESPEECH_DIR),
        )
        assert self._asr_proc.stdin and self._asr_proc.stdout
        self._asr_proc.stdin.write(b"\n")
        self._asr_proc.stdin.flush()
        ready = self._asr_proc.stdout.readline().decode("utf-8", "replace").strip()
        if ready != "READY":
            raise RuntimeError(f"Parakeet ASR worker failed to start: {ready!r}")
        return (time.perf_counter() - t0) * 1000.0

    def transcribe_wav(self, wav_bytes: bytes) -> tuple[str, float]:
        if self._asr_proc is None:
            self.start_asr()
        assert self._asr_proc and self._asr_proc.stdin and self._asr_proc.stdout
        t0 = time.perf_counter()
        self._asr_proc.stdin.write(base64.b64encode(wav_bytes) + b"\n")
        self._asr_proc.stdin.flush()
        line = self._asr_proc.stdout.readline().decode("utf-8", "replace").strip()
        dt = (time.perf_counter() - t0) * 1000.0
        text = json.loads(line) if line.startswith('"') else line
        return text, dt

    def synthesize_48k_pcm(self, text: str) -> tuple[bytes, float]:
        t0 = time.perf_counter()
        wav_bytes = self.synth.render(text)
        dt = (time.perf_counter() - t0) * 1000.0
        rate, pcm = wav_to_pcm(wav_bytes)
        pcm_48k = resample_s16le_mono(pcm, rate, 48000)
        return pcm_48k, dt

    def close(self) -> None:
        if self._asr_proc is not None:
            self._asr_proc.kill()
            self._asr_proc.wait(timeout=3)
            self._asr_proc = None


def run_duckctl(*args: str, timeout: int = 20) -> subprocess.CompletedProcess:
    if not DUCKCTL.is_file():
        raise FileNotFoundError(f"duckctl not found at {DUCKCTL}")
    return subprocess.run(
        [str(DUCKCTL), *args],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=timeout,
    )


def discover_duck(name: str | None) -> int:
    print("=== 1. BLE-Scan über projektlokales duckctl (keine Motorbefehle) ===")
    scan = run_duckctl("scan", timeout=20)
    print(scan.stdout.strip() or scan.stderr.strip())
    if not name:
        return scan.returncode
    print(f"\n=== 2. Roboter-Info ({name}) ===")
    info = run_duckctl("--name", name, "info", timeout=20)
    print(info.stdout.strip() or info.stderr.strip())
    print(f"\n=== 3. Aktive Policies ({name}) ===")
    pol = run_duckctl("--name", name, "policy", "list", timeout=20)
    print(pol.stdout.strip() or pol.stderr.strip())
    print(f"\n=== 4. LAN-IP ({name}) ===")
    ip = run_duckctl("--name", name, "ip", timeout=15)
    print(ip.stdout.strip() or ip.stderr.strip())
    return 0


def ssh_cmd(host: str, user: str, remote_cmd: str, stdin_bytes: bytes | None = None, timeout: int = 20) -> subprocess.CompletedProcess:
    cmd = [
        "ssh",
        "-o", "ConnectTimeout=6",
        "-o", "StrictHostKeyChecking=accept-new",
        f"{user}@{host}",
        remote_cmd,
    ]
    return subprocess.run(cmd, input=stdin_bytes, capture_output=True, timeout=timeout)


def probe_alsa(host: str, user: str, capture_dev: str, playback_dev: str, seconds: int) -> int:
    print(f"=== ALSA-Inventar auf {user}@{host} (nur lesend) ===")
    inv = ssh_cmd(
        host,
        user,
        "echo '--- ARECORD ---'; arecord -l 2>&1; echo '--- APLAY ---'; aplay -l 2>&1; "
        "echo '--- AMIXER ---'; amixer scontrols 2>&1; echo '--- SERVICES ---'; "
        "systemctl is-active robotd mediad btd duck-gateway 2>&1",
        timeout=15,
    )
    print(inv.stdout.decode("utf-8", "replace"))
    if inv.returncode != 0:
        print("SSH-Hinweis:", inv.stderr.decode("utf-8", "replace"))
        return inv.returncode

    print(f"=== Leiser Wiedergabetest (0,55 s, -18 dBFS) -> {playback_dev} ===")
    chime = make_gentle_chime_pcm(48000, 0.55, 0.12)
    t0 = time.perf_counter()
    play = ssh_cmd(
        host,
        user,
        f"aplay -q -D {playback_dev} -f S16_LE -r 48000 -c 1 -t raw",
        stdin_bytes=chime,
        timeout=15,
    )
    dt_play = (time.perf_counter() - t0) * 1000.0
    print(f"Wiedergabe Exit={play.returncode} ({dt_play:.0f} ms) stderr={play.stderr.decode('utf-8','replace').strip()}")

    print(f"=== Mikrofon-Pegeltest ({seconds} s, 48 kHz mono S16_LE) <- {capture_dev} ===")
    rec = ssh_cmd(
        host,
        user,
        f"arecord -q -D {capture_dev} -f S16_LE -r 48000 -c 1 -d {seconds} -t raw",
        timeout=seconds + 12,
    )
    stats = pcm_stats(rec.stdout)
    print(f"Aufnahme Exit={rec.returncode} stats={json.dumps(stats)}")
    if rec.stderr:
        print("arecord stderr:", rec.stderr.decode("utf-8", "replace").strip())
    return 0 if (play.returncode == 0 and rec.returncode == 0) else 1


def extract_number_reply(transcript: str) -> str:
    clean = transcript.strip()
    if not clean:
        return "Ich habe leider nichts verstanden. Bitte sag die Zahl noch einmal."
    digits = re.findall(r"\d+", clean)
    if digits:
        return f"Ich habe die Zahl {digits[0]} gehört."
    return f"Ich habe verstanden: {clean}"


def run_number_dialog(host: str, user: str, capture_dev: str, playback_dev: str, seconds: int, turns: int) -> int:
    engine = LocalSpeechEngine(voice_style="F1", use_cuda=True)
    try:
        load_ms = engine.start_asr()
        print(f"Lokale Sprachpipeline bereit (Parakeet Q8 CUDA + Supertonic-3 CPU, Init {load_ms:.0f} ms).")
        print("AUDIO-QUELLE: NUR Enten-Mikrofon | AUDIO-ZIEL: NUR Enten-Lautsprecher (Host-Audio ausgeschlossen).")
        for turn in range(1, turns + 1):
            print(f"\n--- Durchgang {turn}/{turns}: Bitte jetzt Zahl oder Satz nahe am Entenkopf sprechen ({seconds} s) ---")
            t_rec = time.perf_counter()
            rec = ssh_cmd(
                host,
                user,
                f"arecord -q -D {capture_dev} -f S16_LE -r 48000 -c 1 -d {seconds} -t raw",
                timeout=seconds + 12,
            )
            if rec.returncode != 0 or not rec.stdout:
                print(f"FEHLER Aufnahme: exit={rec.returncode} {rec.stderr.decode('utf-8','replace').strip()}")
                return 2
            stats = pcm_stats(rec.stdout)
            wav_in = pcm_to_wav(rec.stdout, 48000)
            transcript, asr_ms = engine.transcribe_wav(wav_in)
            reply_text = extract_number_reply(transcript)
            pcm_out, tts_ms = engine.synthesize_48k_pcm(reply_text)
            t_play = time.perf_counter()
            play = ssh_cmd(
                host,
                user,
                f"aplay -q -D {playback_dev} -f S16_LE -r 48000 -c 1 -t raw",
                stdin_bytes=pcm_out,
                timeout=20,
            )
            play_ms = (time.perf_counter() - t_play) * 1000.0
            print(json.dumps({
                "turn": turn,
                "audio_source": f"duck:{host}:{capture_dev}",
                "audio_target": f"duck:{host}:{playback_dev}",
                "host_audio_used": False,
                "mic_stats": stats,
                "transcript": transcript,
                "reply": reply_text,
                "asr_ms": round(asr_ms, 1),
                "tts_ms": round(tts_ms, 1),
                "duck_playback_ms": round(play_ms, 1),
                "playback_ok": play.returncode == 0,
            }, ensure_ascii=False, indent=2))
            if play.returncode != 0:
                print("aplay stderr:", play.stderr.decode("utf-8", "replace").strip())
                return 3
        return 0
    finally:
        engine.close()


def run_self_test() -> int:
    print("=== SIMULIERTER RAM-LOOPBACK-SELBSTTEST (KEIN HARDWARE-NACHWEIS) ===")
    engine = LocalSpeechEngine(voice_style="F1", use_cuda=True)
    try:
        load_ms = engine.start_asr()
        pcm_in, synth_in_ms = engine.synthesize_48k_pcm("Dreiundsiebzig.")
        stats_in = pcm_stats(pcm_in)
        transcript, asr_ms = engine.transcribe_wav(pcm_to_wav(pcm_in, 48000))
        reply = extract_number_reply(transcript)
        pcm_out, tts_ms = engine.synthesize_48k_pcm(reply)
        stats_out = pcm_stats(pcm_out)
        print(json.dumps({
            "mode": "SIMULATED_RAM_LOOPBACK",
            "host_audio_used": False,
            "asr_load_ms": round(load_ms, 1),
            "synth_probe_ms": round(synth_in_ms, 1),
            "input_stats_48k": stats_in,
            "transcript": transcript,
            "reply": reply,
            "asr_ms": round(asr_ms, 1),
            "tts_ms": round(tts_ms, 1),
            "output_stats_48k": stats_out,
        }, ensure_ascii=False, indent=2))
        return 0
    finally:
        engine.close()


def main() -> int:
    ap = argparse.ArgumentParser(description="Microduck Direct Audio Probe & Number Dialog")
    ap.add_argument("--discover", action="store_true", help="Scan & read duck info via duckctl (no movement)")
    ap.add_argument("--name", help="Duck robot name (e.g. duck-ab12)")
    ap.add_argument("--probe-alsa", action="store_true", help="Inspect ALSA & run quiet speaker + mic level test")
    ap.add_argument("--number-dialog", action="store_true", help="Run direct number dialog over duck mic & speaker")
    ap.add_argument("--self-test", action="store_true", help="In-RAM loopback test of ASR+TTS+48k resampling")
    ap.add_argument("--host", help="Duck LAN IPv4 address")
    ap.add_argument("--user", default="microduck", help="SSH username on duck (default: microduck)")
    ap.add_argument("--capture-dev", default="default", help="ALSA capture device on duck")
    ap.add_argument("--playback-dev", default="default", help="ALSA playback device on duck")
    ap.add_argument("--seconds", type=int, default=4, help="Recording window per turn in seconds")
    ap.add_argument("--turns", type=int, default=2, help="Number of turns for --number-dialog")
    args = ap.parse_args()

    if args.self_test:
        return run_self_test()
    if args.discover:
        return discover_duck(args.name)
    if args.probe_alsa:
        if not args.host:
            ap.error("--host is required for --probe-alsa")
        return probe_alsa(args.host, args.user, args.capture_dev, args.playback_dev, args.seconds)
    if args.number_dialog:
        if not args.host:
            ap.error("--host is required for --number-dialog")
        return run_number_dialog(args.host, args.user, args.capture_dev, args.playback_dev, args.seconds, args.turns)
    ap.print_help()
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
