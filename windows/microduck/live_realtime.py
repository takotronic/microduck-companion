"""Zero-dependency Cloud Live Realtime Audio Client for Windows (Gemini Live 1 & OpenAI Realtime).

Keeps DPAPI-protected API keys strictly server-side in Python memory!
Supports:
  - Google Gemini Live 1 (BidiGenerateContent v1beta): 16 kHz PCM16 in, 24 kHz PCM16 out, Barge-In
  - OpenAI Realtime (gpt-realtime-2.1-mini / gpt-realtime-2.1): 24 kHz PCM16 in/out, Server VAD Barge-In

Audio source/sink is decoupled (browser WebAudio diagnostic host-audio today,
Microduck duck-audio-bridge tomorrow).
"""
from __future__ import annotations

import base64
import hashlib
import json
import os
import queue
import socket
import ssl
import struct
import threading
import time
from typing import Any, Callable
from urllib.parse import quote, urlparse

MAX_WS_PAYLOAD_BYTES = 4 * 1024 * 1024  # 4 MiB cap on incoming WebSocket frames

GEMINI_LIVE_WS_URL = (
    "wss://generativelanguage.googleapis.com/ws/"
    "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
)


def openai_realtime_ws_url(model: str) -> str:
    clean = (model or "gpt-realtime-2.1-mini").strip()
    if any(ch in clean for ch in ("\r", "\n", "\x00")) or any(ord(ch) < 32 or ord(ch) == 127 for ch in clean):
        raise ValueError("Ungültige Steuerzeichen in der Realtime-Modell-ID.")
    encoded = quote(clean, safe="")
    return f"wss://api.openai.com/v1/realtime?model={encoded}"


# ── Pure Wire Protocol Framing (unit-testable without network) ──────────────


def build_setup_frame(provider: str, model: str, system_prompt: str) -> str:
    if provider == "gemini":
        clean = model if model.startswith("models/") else f"models/{model}"
        return json.dumps({
            "setup": {
                "model": clean,
                "generationConfig": {
                    "responseModalities": ["AUDIO"],
                    "speechConfig": {
                        "voiceConfig": {"prebuiltVoiceConfig": {"voiceName": "Fola"}},
                    },
                },
                "systemInstruction": {"parts": [{"text": system_prompt}]},
                "inputAudioTranscription": {},
                "outputAudioTranscription": {},
            }
        }, ensure_ascii=False)
    if provider == "openai":
        return json.dumps({
            "type": "session.update",
            "session": {
                "modalities": ["text", "audio"],
                "instructions": system_prompt,
                "voice": "alloy",
                "input_audio_format": "pcm16",
                "output_audio_format": "pcm16",
                "input_audio_transcription": {"model": "whisper-1"},
                "turn_detection": {
                    "type": "server_vad",
                    "threshold": 0.5,
                    "prefix_padding_ms": 300,
                    "silence_duration_ms": 350,
                },
            },
        }, ensure_ascii=False)
    raise ValueError(f"Unbekannter Live-Provider: {provider}")


def build_audio_frame(provider: str, pcm_b64: str) -> str:
    if provider == "gemini":
        return json.dumps({
            "realtimeInput": {
                "audio": {"mimeType": "audio/pcm;rate=16000", "data": pcm_b64},
            }
        })
    if provider == "openai":
        return json.dumps({
            "type": "input_audio_buffer.append",
            "audio": pcm_b64,
        })
    raise ValueError(f"Unbekannter Live-Provider: {provider}")


def build_text_frames(provider: str, text: str) -> list[str]:
    if provider == "gemini":
        return [json.dumps({
            "clientContent": {
                "turns": [{"role": "user", "parts": [{"text": text}]}],
                "turnComplete": True,
            }
        }, ensure_ascii=False)]
    if provider == "openai":
        return [
            json.dumps({
                "type": "conversation.item.create",
                "item": {
                    "type": "message",
                    "role": "user",
                    "content": [{"type": "input_text", "text": text}],
                },
            }, ensure_ascii=False),
            json.dumps({"type": "response.create"}),
        ]
    raise ValueError(f"Unbekannter Live-Provider: {provider}")


def parse_server_message(provider: str, raw_json: str) -> dict[str, Any]:
    try:
        obj = json.loads(raw_json)
    except Exception:
        return {"error": "Ungültige JSON-Nachricht vom Live-Server."}
    if not isinstance(obj, dict):
        return {"error": "Unerwartetes Nachrichtenformat vom Live-Server."}
    out: dict[str, Any] = {}
    if provider == "gemini":
        if "setupComplete" in obj:
            out["ready"] = True
            return out
        if "error" in obj:
            out["error"] = obj["error"].get("message", "Gemini Live Fehler")
            return out
        sc = obj.get("serverContent") or {}
        if sc.get("interrupted"):
            out["interrupted"] = True
        in_t = (sc.get("inputTranscription") or {}).get("text")
        if in_t:
            out["user_transcript"] = in_t
        out_t = (sc.get("outputTranscription") or {}).get("text")
        if out_t:
            out["model_transcript"] = out_t
        parts = (sc.get("modelTurn") or {}).get("parts") or []
        chunks: list[bytes] = []
        for p in parts:
            inline = p.get("inlineData") or {}
            if str(inline.get("mimeType", "")).startswith("audio/pcm") and inline.get("data"):
                raw = base64.b64decode(inline["data"])
                if len(raw) > 4:  # Filter leading 4-byte zero marker packets
                    chunks.append(raw)
        if chunks:
            out["audio_pcm24k_b64"] = base64.b64encode(b"".join(chunks)).decode("ascii")
        return out

    if provider == "openai":
        t = obj.get("type", "")
        if t in ("session.created", "session.updated"):
            out["ready"] = True
        elif t == "input_audio_buffer.speech_started":
            out["interrupted"] = True
        elif t == "response.audio.delta" and obj.get("delta"):
            out["audio_pcm24k_b64"] = obj["delta"]
        elif t == "response.audio_transcript.delta" and obj.get("delta"):
            out["model_transcript"] = obj["delta"]
        elif t == "conversation.item.input_audio_transcription.completed" and obj.get("transcript"):
            out["user_transcript"] = obj["transcript"]
        elif t == "error":
            out["error"] = (obj.get("error") or {}).get("message", "OpenAI Realtime Fehler")
        return out

    return out


# ── Minimal RFC 6455 TLS WebSocket Client (Python stdlib only) ──────────────


class SimpleTlsWebSocket:
    def __init__(self, url: str, headers: dict[str, str], timeout: float = 15.0):
        if any(ch in url for ch in ("\r", "\n", "\x00")):
            raise ValueError("Ungültige Steuerzeichen in WebSocket-URL.")
        parsed = urlparse(url)
        host = parsed.hostname or ""
        port = parsed.port or (443 if parsed.scheme == "wss" else 80)
        path = parsed.path or "/"
        if parsed.query:
            path += "?" + parsed.query
        if any(ch in path for ch in ("\r", "\n", "\x00", " ")):
            raise ValueError("Ungültige Zeichen im WebSocket-Pfad.")
        for k, v in headers.items():
            if any(ch in str(k) for ch in ("\r", "\n", "\x00", ":")) or any(ch in str(v) for ch in ("\r", "\n", "\x00")):
                raise ValueError("Ungültige Steuerzeichen in WebSocket-Headern.")

        raw_sock = socket.create_connection((host, port), timeout=timeout)
        ctx = ssl.create_default_context()
        self.sock: ssl.SSLSocket = ctx.wrap_socket(raw_sock, server_hostname=host)
        self.sock.settimeout(timeout)
        self._send_lock = threading.Lock()
        self.closed = False

        ws_key = base64.b64encode(os.urandom(16)).decode("ascii")
        req_lines = [
            f"GET {path} HTTP/1.1",
            f"Host: {host}",
            "Upgrade: websocket",
            "Connection: Upgrade",
            f"Sec-WebSocket-Key: {ws_key}",
            "Sec-WebSocket-Version: 13",
        ]
        for k, v in headers.items():
            req_lines.append(f"{k}: {v}")
        req_lines.extend(["", ""])
        self.sock.sendall("\r\n".join(req_lines).encode("utf-8"))

        # Read HTTP 101 response header
        buf = b""
        while b"\r\n\r\n" not in buf:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise ConnectionError("WebSocket Handshake unerwartet beendet.")
            buf += chunk
            if len(buf) > 32768:
                raise ConnectionError("HTTP-Header zu groß.")
        header_raw, self._rx_leftover = buf.split(b"\r\n\r\n", 1)
        status_line = header_raw.split(b"\r\n", 1)[0].decode("latin-1", errors="replace")
        if " 101 " not in status_line:
            self.close()
            raise ConnectionError(f"WebSocket abgelehnt: {status_line}")
        self.sock.settimeout(1.0)

    def _read_exact(self, n: int) -> bytes:
        out = bytearray()
        if self._rx_leftover:
            take = min(n, len(self._rx_leftover))
            out.extend(self._rx_leftover[:take])
            self._rx_leftover = self._rx_leftover[take:]
        while len(out) < n:
            chunk = self.sock.recv(n - len(out))
            if not chunk:
                raise EOFError("WebSocket geschlossen.")
            out.extend(chunk)
        return bytes(out)

    def send_text(self, text: str) -> None:
        self._send_frame(0x1, text.encode("utf-8"))

    def _send_frame(self, opcode: int, payload: bytes) -> None:
        if self.closed:
            return
        mask = os.urandom(4)
        length = len(payload)
        header = bytearray([0x80 | (opcode & 0x0F)])
        if length < 126:
            header.append(0x80 | length)
        elif length < 65536:
            header.append(0x80 | 126)
            header.extend(struct.pack("!H", length))
        else:
            header.append(0x80 | 127)
            header.extend(struct.pack("!Q", length))
        header.extend(mask)
        masked = bytes(b ^ mask[i & 3] for i, b in enumerate(payload))
        with self._send_lock:
            self.sock.sendall(bytes(header) + masked)

    def recv_text(self) -> str | None:
        frag = bytearray()
        while not self.closed:
            try:
                b1, b2 = self._read_exact(2)
            except socket.timeout:
                return None
            fin = bool(b1 & 0x80)
            opcode = b1 & 0x0F
            masked = bool(b2 & 0x80)
            length = b2 & 0x7F
            if length == 126:
                length = struct.unpack("!H", self._read_exact(2))[0]
            elif length == 127:
                length = struct.unpack("!Q", self._read_exact(8))[0]
            if length > MAX_WS_PAYLOAD_BYTES or (len(frag) + length) > MAX_WS_PAYLOAD_BYTES:
                self.close()
                raise ValueError(f"WebSocket-Frame überschreitet das Limit ({MAX_WS_PAYLOAD_BYTES} Bytes).")
            mask = self._read_exact(4) if masked else b""
            data = self._read_exact(length) if length else b""
            if masked:
                data = bytes(b ^ mask[i & 3] for i, b in enumerate(data))

            if opcode == 0x8:  # Close
                self.close()
                raise EOFError("Server schloss WebSocket.")
            if opcode == 0x9:  # Ping -> Pong
                self._send_frame(0xA, data)
                continue
            if opcode == 0xA:  # Pong
                continue
            if opcode in (0x1, 0x2, 0x0):
                frag.extend(data)
                if fin:
                    return frag.decode("utf-8", errors="replace")
        return None

    def close(self) -> None:
        if self.closed:
            return
        try:
            self._send_frame(0x8, b"")
        except Exception:
            pass
        self.closed = True
        try:
            self.sock.close()
        except Exception:
            pass


# ── Live Realtime Session Manager (used by Windows MicroduckController) ─────


class LiveRealtimeSessionManager:
    def __init__(self, on_safety_transcript: Callable[[str], None] | None = None):
        self._lock = threading.Lock()
        self._ws: SimpleTlsWebSocket | None = None
        self._thread: threading.Thread | None = None
        self._events: queue.Queue[dict[str, Any]] = queue.Queue(maxsize=300)
        self._on_safety_transcript = on_safety_transcript
        self.active: bool = False
        self.provider: str = ""
        self.model: str = ""
        self.status_text: str = "Live-Audio inaktiv (Offline-Standard)."

    def _emit(self, ev: dict[str, Any]) -> None:
        try:
            self._events.put_nowait(ev)
        except queue.Full:
            try:
                self._events.get_nowait()
                self._events.put_nowait(ev)
            except Exception:
                pass

    def start(self, provider: str, model: str, api_key: str, system_prompt: str) -> dict[str, Any]:
        self.stop()
        if not api_key:
            return {"ok": False, "error": f"Kein {provider.upper()} API-Key per Windows DPAPI gespeichert."}
        if provider == "gemini":
            url = GEMINI_LIVE_WS_URL
            headers = {"x-goog-api-key": api_key}
            clean_model = model or "gemini-live-1"
            in_rate = 16000
        elif provider == "openai":
            clean_model = model or "gpt-realtime-2.1-mini"
            url = openai_realtime_ws_url(clean_model)
            headers = {"Authorization": f"Bearer {api_key}", "OpenAI-Beta": "realtime=v1"}
            in_rate = 24000
        else:
            return {"ok": False, "error": "Provider muss gemini oder openai sein."}

        try:
            ws = SimpleTlsWebSocket(url, headers)
            ws.send_text(build_setup_frame(provider, clean_model, system_prompt))
        except Exception as ex:
            self.status_text = f"Live-Verbindung fehlgeschlagen: {ex}"
            return {"ok": False, "error": str(ex)}

        with self._lock:
            self._ws = ws
            self.active = True
            self.provider = provider
            self.model = clean_model
            self.status_text = f"Live aktiv · {provider.upper()} ({clean_model})"
            self._emit({"type": "status", "active": True, "text": self.status_text, "input_rate": in_rate})
            self._thread = threading.Thread(target=self._rx_loop, args=(ws, provider), daemon=True)
            self._thread.start()
        return {"ok": True, "provider": provider, "model": clean_model, "input_rate": in_rate}

    def _rx_loop(self, ws: SimpleTlsWebSocket, provider: str) -> None:
        try:
            while self.active and not ws.closed:
                msg = ws.recv_text()
                if msg is None:
                    continue
                ev = parse_server_message(provider, msg)
                if not ev:
                    continue
                if ev.get("user_transcript") and self._on_safety_transcript:
                    self._on_safety_transcript(ev["user_transcript"])
                self._emit({"type": "live", **ev})
        except Exception as ex:
            if self.active:
                self._emit({"type": "error", "error": f"Live-Stream beendet: {ex}"})
        finally:
            self.active = False
            self.status_text = "Live-Audio getrennt."
            self._emit({"type": "status", "active": False, "text": self.status_text})

    def send_audio_b64(self, pcm_b64: str) -> bool:
        with self._lock:
            ws = self._ws
            prov = self.provider
            if not self.active or ws is None:
                return False
        try:
            ws.send_text(build_audio_frame(prov, pcm_b64))
            return True
        except Exception:
            return False

    def send_text(self, text: str) -> bool:
        with self._lock:
            ws = self._ws
            prov = self.provider
            if not self.active or ws is None:
                return False
        try:
            for frame in build_text_frames(prov, text):
                ws.send_text(frame)
            return True
        except Exception:
            return False

    def poll_events(self, timeout_s: float = 0.25) -> list[dict[str, Any]]:
        out: list[dict[str, Any]] = []
        try:
            out.append(self._events.get(timeout=timeout_s))
        except queue.Empty:
            return out
        while len(out) < 32:
            try:
                out.append(self._events.get_nowait())
            except queue.Empty:
                break
        return out

    def stop(self) -> None:
        with self._lock:
            self.active = False
            ws = self._ws
            self._ws = None
        if ws is not None:
            ws.close()
        self.status_text = "Live-Audio beendet."
        self._emit({"type": "status", "active": False, "text": self.status_text})
