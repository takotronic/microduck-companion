"""Pure-Python Pollen Microduck Noise_NNpsk0_25519_ChaChaPoly_SHA256 transport & verifier.

Implements the exact `duck-auth` wire protocol used by Pollen Robotics Microduck:
  - Setup code grammar: `^(?:\\d{18}:)?(md1:([A-Za-z0-9._-]{1,128}):([0-9a-fA-F]{64}))$`
  - Noise pattern: `Noise_NNpsk0_25519_ChaChaPoly_SHA256`
  - Prologue: `microduck-ble-auth-v1:<robot_id>`
  - Confirmation records: `microduck client confirmed v1` / `microduck robot confirmed v1`
  - Framing: 2-byte big-endian record length (max 16 KiB)
  - Verifiers for Wi-Fi RPC Lane (TCP 9444) and Audio Bridge (TCP 9446)
"""
from __future__ import annotations

from dataclasses import dataclass
import hashlib
import hmac
import io
import json
import math
import re
import socket
import struct
import threading
import time
from typing import Any
import wave

try:
    from cryptography.hazmat.primitives.asymmetric.x25519 import (
        X25519PrivateKey,
        X25519PublicKey,
    )
    from cryptography.hazmat.primitives.ciphers.aead import ChaCha20Poly1305
    from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

    CRYPTOGRAPHY_AVAILABLE = True
except Exception:  # pragma: no cover - graceful fallback when optional pkg missing
    X25519PrivateKey = None  # type: ignore
    X25519PublicKey = None  # type: ignore
    ChaCha20Poly1305 = None  # type: ignore
    Encoding = None  # type: ignore
    PublicFormat = None  # type: ignore
    CRYPTOGRAPHY_AVAILABLE = False

PROTOCOL_NAME = b"Noise_NNpsk0_25519_ChaChaPoly_SHA256"
PROLOGUE_PREFIX = "microduck-ble-auth-v1:"
CLIENT_CONFIRM = b"microduck client confirmed v1"
ROBOT_CONFIRM = b"microduck robot confirmed v1"
MAX_RECORD = 16 * 1024

WIFI_RPC_LANE_PORT = 9444
MEDIA_GATEWAY_PORT = 9443
AUDIO_BRIDGE_PORT = 9446
AUDIO_SAMPLE_RATE = 48000
AUDIO_PCM_CHUNK_BYTES = 1920  # 20 ms @ 48 kHz mono S16_LE

# Audio bridge frame message types (TCP 9446)
MSG_CAPTURE_START = 0x01
MSG_CAPTURE_PCM = 0x02
MSG_CAPTURE_STOP = 0x03
MSG_PLAY_START = 0x11
MSG_PLAY_PCM = 0x12
MSG_PLAY_FLUSH = 0x13
MSG_PLAY_STOP = 0x14
MSG_STATUS = 0x20
MSG_PING = 0x30
MSG_PONG = 0x31


@dataclass(frozen=True)
class ParsedSetupCode:
    robot_id: str
    psk: bytes
    canonical_code: str

    def __repr__(self) -> str:
        return f"ParsedSetupCode(robot_id={self.robot_id!r}, psk=<redacted>, canonical_code=<redacted>)"


class PollenSetupCodeParser:
    SETUP_CODE_RE = re.compile(
        r"^(?:\d{18}:)?(md1:([A-Za-z0-9._-]{1,128}):([0-9a-fA-F]{64}))$"
    )

    @classmethod
    def parse(cls, raw: str | None) -> ParsedSetupCode | None:
        if not raw or not isinstance(raw, str):
            return None
        m = cls.SETUP_CODE_RE.match(raw.strip())
        if not m:
            return None
        canonical = m.group(1)
        robot_id = m.group(2)
        psk = bytes.fromhex(m.group(3))
        if len(psk) != 32:
            return None
        return ParsedSetupCode(robot_id=robot_id, psk=psk, canonical_code=canonical)


def _require_crypto() -> None:
    if not CRYPTOGRAPHY_AVAILABLE:
        raise RuntimeError(
            "Das Paket 'cryptography' ist nicht installiert. "
            "Bitte 'pip install -r requirements.txt' ausführen."
        )


def _sha256(data: bytes) -> bytes:
    return hashlib.sha256(data).digest()


def _hmac_sha256(key: bytes, *parts: bytes) -> bytes:
    mac = hmac.new(key, digestmod=hashlib.sha256)
    for p in parts:
        mac.update(p)
    return mac.digest()


def _hkdf2(ck: bytes, ikm: bytes) -> tuple[bytes, bytes]:
    temp_key = _hmac_sha256(ck, ikm)
    out1 = _hmac_sha256(temp_key, b"\x01")
    out2 = _hmac_sha256(temp_key, out1, b"\x02")
    return out1, out2


def _hkdf3(ck: bytes, ikm: bytes) -> tuple[bytes, bytes, bytes]:
    temp_key = _hmac_sha256(ck, ikm)
    out1 = _hmac_sha256(temp_key, b"\x01")
    out2 = _hmac_sha256(temp_key, out1, b"\x02")
    out3 = _hmac_sha256(temp_key, out2, b"\x03")
    return out1, out2, out3


def _is_all_zero(data: bytes) -> bool:
    acc = 0
    for b in data:
        acc |= b
    return acc == 0


class NoiseCipherState:
    def __init__(self, key: bytes) -> None:
        _require_crypto()
        if len(key) != 32:
            raise ValueError("ChaCha20-Poly1305 key must be 32 bytes")
        self._aead = ChaCha20Poly1305(key)
        self._nonce = 0

    def _next_nonce12(self) -> bytes:
        n = self._nonce
        if n >= (1 << 64) - 1:
            raise OverflowError("Noise nonce exhausted")
        self._nonce = n + 1
        return struct.pack("<IQ", 0, n)

    def encrypt_with_ad(self, ad: bytes, plaintext: bytes) -> bytes:
        return self._aead.encrypt(self._next_nonce12(), plaintext, ad or None)

    def decrypt_with_ad(self, ad: bytes, ciphertext: bytes) -> bytes:
        if len(ciphertext) < 16:
            raise ValueError("Ciphertext too short")
        return self._aead.decrypt(self._next_nonce12(), ciphertext, ad or None)


class _SymmetricState:
    def __init__(self, robot_id: str) -> None:
        if not robot_id or len(robot_id) > 128 or any(ord(c) >= 128 for c in robot_id):
            raise ValueError("Ungültige robot_id für Noise-Prolog")
        if len(PROTOCOL_NAME) <= 32:
            self.h = PROTOCOL_NAME.ljust(32, b"\x00")
        else:
            self.h = _sha256(PROTOCOL_NAME)
        self.ck = self.h
        self.cipher: NoiseCipherState | None = None
        self.mix_hash(f"{PROLOGUE_PREFIX}{robot_id}".encode("utf-8"))

    def mix_hash(self, data: bytes) -> None:
        self.h = _sha256(self.h + data)

    def mix_key(self, ikm: bytes) -> None:
        new_ck, temp_k = _hkdf2(self.ck, ikm)
        self.ck = new_ck
        self.cipher = NoiseCipherState(temp_k)

    def mix_key_and_hash(self, ikm: bytes) -> None:
        new_ck, temp_h, temp_k = _hkdf3(self.ck, ikm)
        self.ck = new_ck
        self.mix_hash(temp_h)
        self.cipher = NoiseCipherState(temp_k)

    def encrypt_and_hash(self, plaintext: bytes) -> bytes:
        out = self.cipher.encrypt_with_ad(self.h, plaintext) if self.cipher is not None else bytes(plaintext)
        self.mix_hash(out)
        return out

    def decrypt_and_hash(self, ciphertext: bytes) -> bytes:
        out = self.cipher.decrypt_with_ad(self.h, ciphertext) if self.cipher is not None else bytes(ciphertext)
        self.mix_hash(ciphertext)
        return out

    def split(self, initiator: bool) -> "NoiseNNpsk0Session":
        k1, k2 = _hkdf2(self.ck, b"")
        c1 = NoiseCipherState(k1)
        c2 = NoiseCipherState(k2)
        return NoiseNNpsk0Session(c1, c2) if initiator else NoiseNNpsk0Session(c2, c1)


def _gen_x25519() -> tuple[Any, bytes]:
    _require_crypto()
    priv = X25519PrivateKey.generate()
    pub = priv.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)
    return priv, pub


def _dh_x25519(priv: Any, peer_pub_bytes: bytes) -> bytes:
    _require_crypto()
    peer = X25519PublicKey.from_public_bytes(peer_pub_bytes)
    shared = priv.exchange(peer)
    if _is_all_zero(shared):
        raise ValueError("Ungültiger X25519-Schlüssel (Nullpunkt)")
    return shared


class NoiseNNpsk0Initiator:
    def __init__(self, ss: _SymmetricState, e_priv: Any) -> None:
        self._ss = ss
        self._e_priv = e_priv

    @classmethod
    def begin(cls, psk: bytes, robot_id: str) -> tuple["NoiseNNpsk0Initiator", bytes]:
        _require_crypto()
        if len(psk) != 32:
            raise ValueError("PSK muss exakt 32 Bytes lang sein")
        ss = _SymmetricState(robot_id)
        ss.mix_key_and_hash(psk)
        e_priv, e_pub = _gen_x25519()
        ss.mix_hash(e_pub)
        ss.mix_key(e_pub)  # Noise §9.2 PSK modifier rule
        tag = ss.encrypt_and_hash(b"")
        return cls(ss, e_priv), e_pub + tag

    def finish(self, robot_response: bytes) -> tuple["NoiseNNpsk0Session", bytes]:
        if len(robot_response) != 48:
            raise ValueError(f"Ungültige Handshake-Antwortlänge: {len(robot_response)}")
        re_pub = robot_response[:32]
        tag = robot_response[32:48]
        self._ss.mix_hash(re_pub)
        self._ss.mix_key(re_pub)
        dh = _dh_x25519(self._e_priv, re_pub)
        self._ss.mix_key(dh)
        payload = self._ss.decrypt_and_hash(tag)
        if payload:
            raise ValueError("Unerwartete Handshake-Nutzlast")
        session = self._ss.split(initiator=True)
        proof = session.seal(CLIENT_CONFIRM)
        return session, proof


class NoiseNNpsk0Responder:
    def __init__(self, session: "NoiseNNpsk0Session") -> None:
        self._session = session

    @classmethod
    def respond(cls, psk: bytes, robot_id: str, client_first: bytes) -> tuple["NoiseNNpsk0Responder", bytes]:
        _require_crypto()
        if len(psk) != 32:
            raise ValueError("PSK muss exakt 32 Bytes lang sein")
        if len(client_first) != 48:
            raise ValueError(f"Ungültige Client-Handshake-Länge: {len(client_first)}")
        ss = _SymmetricState(robot_id)
        ss.mix_key_and_hash(psk)
        re_pub = client_first[:32]
        client_tag = client_first[32:48]
        ss.mix_hash(re_pub)
        ss.mix_key(re_pub)
        payload = ss.decrypt_and_hash(client_tag)
        if payload:
            raise ValueError("Unerwartete Client-Handshake-Nutzlast")
        e_priv, e_pub = _gen_x25519()
        ss.mix_hash(e_pub)
        ss.mix_key(e_pub)
        dh = _dh_x25519(e_priv, re_pub)
        ss.mix_key(dh)
        tag = ss.encrypt_and_hash(b"")
        session = ss.split(initiator=False)
        return cls(session), e_pub + tag

    def verify_client_confirm(self, proof: bytes) -> tuple["NoiseNNpsk0Session", bytes]:
        plain = self._session.open(proof)
        if not hmac.compare_digest(plain, CLIENT_CONFIRM):
            raise ValueError("Ungültige Client-Bestätigung")
        reply = self._session.seal(ROBOT_CONFIRM)
        return self._session, reply


class NoiseNNpsk0Session:
    """Established Noise_NNpsk0_25519_ChaChaPoly_SHA256 transport session."""

    def __init__(self, send_cipher: NoiseCipherState, recv_cipher: NoiseCipherState) -> None:
        self._send = send_cipher
        self._recv = recv_cipher
        self._send_lock = threading.Lock()
        self._recv_lock = threading.Lock()
        self._closed = False

    def _seal_unlocked(self, plaintext: bytes) -> bytes:
        if self._closed:
            raise OSError("Noise-Sitzung ist geschlossen")
        if len(plaintext) > MAX_RECORD - 16:
            raise ValueError("Klartext überschreitet maximales Noise-Record-Limit")
        try:
            return self._send.encrypt_with_ad(b"", plaintext)
        except Exception as exc:
            self._closed = True
            raise OSError(f"Noise-Verschlüsselung fehlgeschlagen: {exc}") from exc

    def seal(self, plaintext: bytes) -> bytes:
        with self._send_lock:
            return self._seal_unlocked(plaintext)

    def send_encrypted(self, sock: socket.socket, plaintext: bytes) -> None:
        """Atomically seal and write a Noise record under a single send lock to preserve nonce ordering."""
        with self._send_lock:
            ct = self._seal_unlocked(plaintext)
            self.write_record(sock, ct)

    def open(self, ciphertext: bytes) -> bytes:
        with self._recv_lock:
            if self._closed:
                raise OSError("Noise-Sitzung ist geschlossen")
            if len(ciphertext) > MAX_RECORD:
                raise ValueError("Chiffretext überschreitet maximales Noise-Record-Limit")
            try:
                return self._recv.decrypt_with_ad(b"", ciphertext)
            except Exception as exc:
                self._closed = True
                raise OSError("Noise-Entschlüsselung fehlgeschlagen (Authentifizierungs-Tag ungültig)") from exc

    def close(self) -> None:
        self._closed = True

    @staticmethod
    def write_record(sock: socket.socket, data: bytes) -> None:
        if not data or len(data) > MAX_RECORD:
            raise ValueError(f"Ungültige Noise-Record-Größe: {len(data)}")
        sock.sendall(struct.pack("!H", len(data)) + data)

    @staticmethod
    def _recv_exact(sock: socket.socket, n: int) -> bytes:
        chunks = bytearray()
        while len(chunks) < n:
            part = sock.recv(n - len(chunks))
            if not part:
                raise EOFError("Verbindung vorzeitig getrennt")
            chunks.extend(part)
        return bytes(chunks)

    @classmethod
    def read_record(cls, sock: socket.socket) -> bytes:
        hdr = cls._recv_exact(sock, 2)
        (size,) = struct.unpack("!H", hdr)
        if size == 0 or size > MAX_RECORD:
            raise ValueError(f"Ungültige Noise-Record-Größe: {size}")
        return cls._recv_exact(sock, size)

    @classmethod
    def app_handshake(cls, sock: socket.socket, psk: bytes, robot_id: str) -> "NoiseNNpsk0Session":
        initiator, first = NoiseNNpsk0Initiator.begin(psk, robot_id)
        cls.write_record(sock, first)
        challenge = cls.read_record(sock)
        session, proof = initiator.finish(challenge)
        cls.write_record(sock, proof)
        ready = cls.read_record(sock)
        confirm = session.open(ready)
        if not hmac.compare_digest(confirm, ROBOT_CONFIRM):
            raise OSError("Roboter-Schlüsselbestätigung ungültig")
        return session

    @classmethod
    def robot_handshake(cls, sock: socket.socket, psk: bytes, robot_id: str) -> "NoiseNNpsk0Session":
        first = cls.read_record(sock)
        responder, challenge = NoiseNNpsk0Responder.respond(psk, robot_id, first)
        cls.write_record(sock, challenge)
        proof = cls.read_record(sock)
        session, ready = responder.verify_client_confirm(proof)
        cls.write_record(sock, ready)
        return session


def encode_audio_frame(msg_type: int, payload: bytes = b"", ts_ms: int | None = None) -> bytes:
    ts = int(time.time() * 1000) if ts_ms is None else int(ts_ms)
    return struct.pack("!BIQ", msg_type & 0xFF, len(payload), ts) + payload


def decode_audio_frame(frame: bytes) -> tuple[int, int, bytes]:
    if len(frame) < 13:
        raise ValueError(f"Audio-Frame zu kurz: {len(frame)}")
    msg_type, length, ts_ms = struct.unpack("!BIQ", frame[:13])
    if 13 + length > len(frame):
        raise ValueError(f"Audio-Frame abgeschnitten: len={length}, total={len(frame)}")
    return msg_type, ts_ms, frame[13 : 13 + length]


def verify_lane_9444(
    ip: str,
    parsed: ParsedSetupCode,
    port: int = WIFI_RPC_LANE_PORT,
    timeout: float = 4.0,
) -> dict[str, Any]:
    """Verify encrypted Noise NNpsk0 connection to Microduck Wi-Fi RPC Lane (TCP 9444)."""
    if not CRYPTOGRAPHY_AVAILABLE:
        return {
            "ok": False,
            "port": port,
            "reason": "cryptography_missing",
            "message_de": "Paket 'cryptography' fehlt für den verschlüsselten Noise-Handshake.",
        }
    t0 = time.perf_counter()
    sock: socket.socket | None = None
    try:
        sock = socket.create_connection((ip.strip(), port), timeout=timeout)
        sock.settimeout(timeout)
        session = NoiseNNpsk0Session.app_handshake(sock, parsed.psk, parsed.robot_id)
        # Send lightweight JSON-RPC status probe; handshake alone already proves mutual PSK auth
        probe = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "robot.status"}).encode("utf-8") + b"\n"
        session.send_encrypted(sock, probe)
        rpc_reply: Any = None
        try:
            sock.settimeout(min(1.5, timeout))
            raw_ct = NoiseNNpsk0Session.read_record(sock)
            raw_pt = session.open(raw_ct).decode("utf-8", "replace").strip()
            if raw_pt:
                rpc_reply = json.loads(raw_pt.splitlines()[0])
        except Exception:
            rpc_reply = None
        ms = round((time.perf_counter() - t0) * 1000.0, 1)
        return {
            "ok": True,
            "port": port,
            "robot_id": parsed.robot_id,
            "latency_ms": ms,
            "rpc_reply": rpc_reply,
            "message_de": f"Steuerungs-Lane (Port {port}) verschlüsselt bestätigt ({ms} ms).",
        }
    except ConnectionRefusedError:
        return {
            "ok": False,
            "port": port,
            "reason": "connection_refused",
            "message_de": f"Port {port} auf {ip} lehnt die Verbindung ab (duck-gateway läuft nicht?).",
        }
    except TimeoutError:
        return {
            "ok": False,
            "port": port,
            "reason": "timeout",
            "message_de": f"Zeitüberschreitung beim Verbinden zu {ip}:{port}.",
        }
    except Exception as exc:
        return {
            "ok": False,
            "port": port,
            "reason": "auth_or_io_error",
            "message_de": f"Noise-Handshake auf Port {port} fehlgeschlagen (Setup-Code/Roboter-ID prüfen): {exc}",
        }
    finally:
        if sock is not None:
            try:
                sock.close()
            except Exception:
                pass


def verify_audio_9446(
    ip: str,
    parsed: ParsedSetupCode,
    port: int = AUDIO_BRIDGE_PORT,
    timeout: float = 4.0,
) -> dict[str, Any]:
    """Verify encrypted Noise NNpsk0 connection to duck-audio-bridge (TCP 9446)."""
    if not CRYPTOGRAPHY_AVAILABLE:
        return {
            "ok": False,
            "port": port,
            "reason": "cryptography_missing",
            "message_de": "Paket 'cryptography' fehlt für den verschlüsselten Noise-Handshake.",
        }
    t0 = time.perf_counter()
    sock: socket.socket | None = None
    try:
        sock = socket.create_connection((ip.strip(), port), timeout=timeout)
        sock.settimeout(timeout)
        session = NoiseNNpsk0Session.app_handshake(sock, parsed.psk, parsed.robot_id)
        session.send_encrypted(sock, encode_audio_frame(MSG_PING))
        pong_ok = False
        try:
            sock.settimeout(min(1.5, timeout))
            raw_ct = NoiseNNpsk0Session.read_record(sock)
            msg_type, _, _ = decode_audio_frame(session.open(raw_ct))
            pong_ok = msg_type in (MSG_PONG, MSG_STATUS)
        except Exception:
            pong_ok = False
        ms = round((time.perf_counter() - t0) * 1000.0, 1)
        return {
            "ok": True,
            "port": port,
            "robot_id": parsed.robot_id,
            "pong": pong_ok,
            "latency_ms": ms,
            "message_de": f"Audio-Bridge (Port {port}) verschlüsselt bestätigt ({ms} ms).",
        }
    except ConnectionRefusedError:
        return {
            "ok": False,
            "port": port,
            "reason": "connection_refused",
            "message_de": f"Audio-Bridge (Port {port}) ist noch nicht aktiv. Nutze den 1-Klick-Assistenten.",
        }
    except TimeoutError:
        return {
            "ok": False,
            "port": port,
            "reason": "timeout",
            "message_de": f"Zeitüberschreitung beim Verbinden zur Audio-Bridge ({ip}:{port}).",
        }
    except Exception as exc:
        return {
            "ok": False,
            "port": port,
            "reason": "auth_or_io_error",
            "message_de": f"Audio-Bridge Handshake auf Port {port} fehlgeschlagen: {exc}",
        }
    finally:
        if sock is not None:
            try:
                sock.close()
            except Exception:
                pass


def make_confirmation_chime_48k(duration_s: float = 0.55, amp: float = 0.20) -> bytes:
    """Generate a clean 48 kHz mono S16_LE PCM two-tone chime (C5 523.25 Hz -> E5 659.25 Hz)
    with smooth 20 ms fade-in/fade-out envelopes.
    """
    dur = max(0.08, float(duration_s))
    gain = max(0.0, min(0.95, float(amp)))
    total_samples = max(2, int(round(AUDIO_SAMPLE_RATE * dur)))
    split_idx = total_samples // 2
    fade_samples = max(1, min(int(round(AUDIO_SAMPLE_RATE * 0.020)), split_idx // 2))

    freq1 = 523.25  # C5
    freq2 = 659.25  # E5
    two_pi = 2.0 * math.pi
    samples: list[int] = [0] * total_samples

    # First tone: C5
    n1 = split_idx
    for i in range(n1):
        env = 1.0
        if i < fade_samples:
            env = 0.5 * (1.0 - math.cos(math.pi * i / fade_samples))
        elif i >= n1 - fade_samples:
            rem = n1 - 1 - i
            env = 0.5 * (1.0 - math.cos(math.pi * rem / fade_samples))
        val = math.sin(two_pi * freq1 * (i / AUDIO_SAMPLE_RATE)) * gain * env
        samples[i] = max(-32768, min(32767, int(round(val * 32767.0))))

    # Second tone: E5
    n2 = total_samples - split_idx
    fade2 = max(1, min(fade_samples, n2 // 2))
    for j in range(n2):
        env = 1.0
        if j < fade2:
            env = 0.5 * (1.0 - math.cos(math.pi * j / fade2))
        elif j >= n2 - fade2:
            rem = n2 - 1 - j
            env = 0.5 * (1.0 - math.cos(math.pi * rem / fade2))
        val = math.sin(two_pi * freq2 * (j / AUDIO_SAMPLE_RATE)) * gain * env
        samples[split_idx + j] = max(-32768, min(32767, int(round(val * 32767.0))))

    return struct.pack(f"<{total_samples}h", *samples)


def wav_bytes_to_pcm_48k(wav_bytes: bytes) -> bytes:
    """Parse WAV bytes via stdlib `wave`, downmix to mono, and linearly resample to 48 kHz S16_LE PCM."""
    if not wav_bytes:
        raise ValueError("Leere WAV-Daten.")
    with wave.open(io.BytesIO(wav_bytes), "rb") as wf:
        nchannels = wf.getnchannels()
        sampwidth = wf.getsampwidth()
        framerate = wf.getframerate()
        nframes = wf.getnframes()
        raw = wf.readframes(nframes)

    if nchannels <= 0 or framerate <= 0 or not raw:
        raise ValueError("Ungültige oder leere WAV-Datei.")

    if sampwidth == 2:
        total_vals = len(raw) // 2
        ints = struct.unpack(f"<{total_vals}h", raw[: total_vals * 2])
    elif sampwidth == 1:
        ints = tuple((b - 128) << 8 for b in raw)
    elif sampwidth == 3:
        total_vals = len(raw) // 3
        unpacked: list[int] = []
        for idx in range(0, total_vals * 3, 3):
            b0, b1, b2 = raw[idx], raw[idx + 1], raw[idx + 2]
            v = b0 | (b1 << 8) | (b2 << 16)
            if v & 0x800000:
                v -= 0x1000000
            unpacked.append(v >> 8)
        ints = tuple(unpacked)
    elif sampwidth == 4:
        total_vals = len(raw) // 4
        raw32 = struct.unpack(f"<{total_vals}i", raw[: total_vals * 4])
        ints = tuple(v >> 16 for v in raw32)
    else:
        raise ValueError(f"Nicht unterstützte WAV-Sample-Breite: {sampwidth} Bytes")

    if nchannels == 1:
        mono = list(ints)
    else:
        frame_cnt = len(ints) // nchannels
        mono = [
            int(round(sum(ints[i * nchannels : (i + 1) * nchannels]) / nchannels))
            for i in range(frame_cnt)
        ]

    if not mono:
        return b""

    if framerate == AUDIO_SAMPLE_RATE:
        clamped = [max(-32768, min(32767, s)) for s in mono]
        return struct.pack(f"<{len(clamped)}h", *clamped)

    out_len = max(1, int(round(len(mono) * float(AUDIO_SAMPLE_RATE) / float(framerate))))
    step = float(framerate) / float(AUDIO_SAMPLE_RATE)
    max_idx = len(mono) - 1
    out_samples: list[int] = [0] * out_len
    for i in range(out_len):
        pos = i * step
        i0 = int(pos)
        if i0 >= max_idx:
            val = mono[max_idx]
        else:
            frac = pos - i0
            val = int(round(mono[i0] + (mono[i0 + 1] - mono[i0]) * frac))
        out_samples[i] = max(-32768, min(32767, val))

    return struct.pack(f"<{out_len}h", *out_samples)


def _scale_pcm16_le(pcm_bytes: bytes, volume_scale: float) -> bytes:
    scale = max(0.0, min(1.5, float(volume_scale)))
    even_len = len(pcm_bytes) - (len(pcm_bytes) % 2)
    if even_len <= 0:
        return b""
    aligned = pcm_bytes[:even_len]
    if abs(scale - 1.0) < 1e-4:
        return aligned
    n = even_len // 2
    samples = struct.unpack(f"<{n}h", aligned)
    scaled = [max(-32768, min(32767, int(round(s * scale)))) for s in samples]
    return struct.pack(f"<{n}h", *scaled)


class DuckNoiseAudioClient:
    """Encrypted Noise NNpsk0 TCP Port 9446 playback client for Pollen Microduck."""

    def __init__(self) -> None:
        self._sock: socket.socket | None = None
        self._session: NoiseNNpsk0Session | None = None
        self._lock = threading.RLock()
        self._abort = threading.Event()
        self.ip: str = ""
        self.port: int = AUDIO_BRIDGE_PORT
        self.robot_id: str = ""

    def __enter__(self) -> "DuckNoiseAudioClient":
        return self

    def __exit__(self, *args: Any) -> None:
        self.close()

    @property
    def is_connected(self) -> bool:
        with self._lock:
            return (
                self._sock is not None
                and self._session is not None
                and not self._session._closed
            )

    def connect(
        self,
        ip: str,
        parsed: ParsedSetupCode,
        port: int = AUDIO_BRIDGE_PORT,
        timeout: float = 4.0,
    ) -> None:
        _require_crypto()
        self.close()
        clean_ip = (ip or "").strip()
        if not clean_ip:
            raise ValueError("Keine IP-Adresse angegeben.")
        sock = socket.create_connection((clean_ip, int(port)), timeout=timeout)
        try:
            sock.settimeout(timeout)
            try:
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            except Exception:
                pass
            session = NoiseNNpsk0Session.app_handshake(sock, parsed.psk, parsed.robot_id)
            with self._lock:
                self._sock = sock
                self._session = session
                self.ip = clean_ip
                self.port = int(port)
                self.robot_id = parsed.robot_id
                self._abort.clear()
        except Exception:
            try:
                sock.close()
            except Exception:
                pass
            raise

    def _send_frame(self, msg_type: int, payload: bytes = b"") -> None:
        with self._lock:
            if self._sock is None or self._session is None or self._session._closed:
                raise OSError("Audio-Bridge nicht verbunden.")
            self._session.send_encrypted(self._sock, encode_audio_frame(msg_type, payload))

    def play_pcm_48k(
        self,
        pcm_48k: bytes,
        volume_scale: float = 0.80,
        pace_s: float = 0.018,
    ) -> dict[str, Any]:
        if not self.is_connected:
            raise OSError("Audio-Bridge nicht verbunden.")
        scaled = _scale_pcm16_le(pcm_48k, volume_scale)
        if not scaled:
            return {"ok": True, "bytes_sent": 0, "chunks_sent": 0, "duration_ms": 0.0}

        self._abort.clear()
        self._send_frame(MSG_PLAY_START)

        bytes_sent = 0
        chunks_sent = 0
        total_len = len(scaled)
        t_start = time.monotonic()

        for offset in range(0, total_len, AUDIO_PCM_CHUNK_BYTES):
            if self._abort.is_set():
                try:
                    self._send_frame(MSG_PLAY_FLUSH)
                except Exception:
                    pass
                return {
                    "ok": False,
                    "aborted": True,
                    "bytes_sent": bytes_sent,
                    "chunks_sent": chunks_sent,
                    "duration_ms": round(bytes_sent / 96.0, 1),
                }
            chunk = scaled[offset : offset + AUDIO_PCM_CHUNK_BYTES]
            self._send_frame(MSG_PLAY_PCM, chunk)
            bytes_sent += len(chunk)
            chunks_sent += 1
            if pace_s > 0.0 and offset + AUDIO_PCM_CHUNK_BYTES < total_len:
                target_t = t_start + chunks_sent * pace_s
                wait = target_t - time.monotonic()
                if wait > 0.0:
                    if self._abort.wait(wait):
                        try:
                            self._send_frame(MSG_PLAY_FLUSH)
                        except Exception:
                            pass
                        return {
                            "ok": False,
                            "aborted": True,
                            "bytes_sent": bytes_sent,
                            "chunks_sent": chunks_sent,
                            "duration_ms": round(bytes_sent / 96.0, 1),
                        }

        self._send_frame(MSG_PLAY_STOP)
        if pace_s > 0.0:
            time.sleep(min(0.08, pace_s * 3.0))
        return {
            "ok": True,
            "bytes_sent": bytes_sent,
            "chunks_sent": chunks_sent,
            "duration_ms": round(bytes_sent / 96.0, 1),
        }

    def play_wav_bytes(self, wav_bytes: bytes, volume_scale: float = 0.80) -> dict[str, Any]:
        pcm_48k = wav_bytes_to_pcm_48k(wav_bytes)
        return self.play_pcm_48k(pcm_48k, volume_scale=volume_scale)

    def play_test_chime(self, volume_scale: float = 0.80) -> dict[str, Any]:
        chime_pcm = make_confirmation_chime_48k()
        return self.play_pcm_48k(chime_pcm, volume_scale=volume_scale)

    def flush(self) -> None:
        self._abort.set()
        try:
            if self.is_connected:
                self._send_frame(MSG_PLAY_FLUSH)
        except Exception:
            pass

    def close(self) -> None:
        self._abort.set()
        with self._lock:
            if self._session is not None:
                try:
                    self._session.close()
                except Exception:
                    pass
                self._session = None
            if self._sock is not None:
                try:
                    self._sock.close()
                except Exception:
                    pass
                self._sock = None


def play_chime_on_duck_9446(
    ip: str,
    parsed: ParsedSetupCode,
    port: int = AUDIO_BRIDGE_PORT,
    volume_scale: float = 0.80,
    timeout: float = 4.0,
) -> dict[str, Any]:
    """Connect over Noise NNpsk0 TCP Port 9446 and play the 2-tone confirmation chime on the duck."""
    if not CRYPTOGRAPHY_AVAILABLE:
        return {
            "ok": False,
            "played_on_duck": False,
            "port": port,
            "reason": "cryptography_missing",
            "message_de": "Paket 'cryptography' fehlt für die verschlüsselte Enten-Audio-Wiedergabe.",
        }
    t0 = time.perf_counter()
    client = DuckNoiseAudioClient()
    try:
        client.connect(ip, parsed, port=port, timeout=timeout)
        res = client.play_test_chime(volume_scale=volume_scale)
        ms = round((time.perf_counter() - t0) * 1000.0, 1)
        return {
            "ok": bool(res.get("ok")),
            "played_on_duck": bool(res.get("ok")),
            "port": port,
            "robot_id": parsed.robot_id,
            "latency_ms": ms,
            "bytes_sent": res.get("bytes_sent", 0),
            "chunks_sent": res.get("chunks_sent", 0),
            "message_de": f"Bestätigungston erfolgreich auf der Ente abgespielt ({ms} ms, Port {port}).",
        }
    except ConnectionRefusedError:
        return {
            "ok": False,
            "played_on_duck": False,
            "port": port,
            "reason": "connection_refused",
            "latency_ms": round((time.perf_counter() - t0) * 1000.0, 1),
            "message_de": f"Audio-Bridge (Port {port}) nicht erreichbar. Bitte zuerst 1-Klick einrichten.",
        }
    except TimeoutError:
        return {
            "ok": False,
            "played_on_duck": False,
            "port": port,
            "reason": "timeout",
            "latency_ms": round((time.perf_counter() - t0) * 1000.0, 1),
            "message_de": f"Zeitüberschreitung bei der Enten-Audio-Bridge ({ip}:{port}).",
        }
    except Exception as exc:
        return {
            "ok": False,
            "played_on_duck": False,
            "port": port,
            "reason": "audio_play_error",
            "latency_ms": round((time.perf_counter() - t0) * 1000.0, 1),
            "message_de": f"Ton-Wiedergabe auf der Ente fehlgeschlagen: {exc}",
        }
    finally:
        client.close()


def play_wav_on_duck_9446(
    ip: str,
    parsed: ParsedSetupCode,
    wav_bytes: bytes,
    port: int = AUDIO_BRIDGE_PORT,
    volume_scale: float = 0.80,
    timeout: float = 4.0,
) -> dict[str, Any]:
    """Convert WAV bytes to 48 kHz mono S16_LE PCM and stream over Noise NNpsk0 TCP Port 9446."""
    if not CRYPTOGRAPHY_AVAILABLE:
        return {
            "ok": False,
            "played_on_duck": False,
            "port": port,
            "reason": "cryptography_missing",
            "message_de": "Paket 'cryptography' fehlt für die verschlüsselte Enten-Audio-Wiedergabe.",
        }
    t0 = time.perf_counter()
    client = DuckNoiseAudioClient()
    try:
        pcm_48k = wav_bytes_to_pcm_48k(wav_bytes)
        client.connect(ip, parsed, port=port, timeout=timeout)
        res = client.play_pcm_48k(pcm_48k, volume_scale=volume_scale)
        ms = round((time.perf_counter() - t0) * 1000.0, 1)
        return {
            "ok": bool(res.get("ok")),
            "played_on_duck": bool(res.get("ok")),
            "port": port,
            "robot_id": parsed.robot_id,
            "latency_ms": ms,
            "bytes_sent": res.get("bytes_sent", 0),
            "chunks_sent": res.get("chunks_sent", 0),
            "message_de": f"Audio erfolgreich auf der Ente abgespielt ({ms} ms, Port {port}).",
        }
    except ConnectionRefusedError:
        return {
            "ok": False,
            "played_on_duck": False,
            "port": port,
            "reason": "connection_refused",
            "latency_ms": round((time.perf_counter() - t0) * 1000.0, 1),
            "message_de": f"Audio-Bridge (Port {port}) nicht erreichbar. Bitte zuerst 1-Klick einrichten.",
        }
    except TimeoutError:
        return {
            "ok": False,
            "played_on_duck": False,
            "port": port,
            "reason": "timeout",
            "latency_ms": round((time.perf_counter() - t0) * 1000.0, 1),
            "message_de": f"Zeitüberschreitung bei der Enten-Audio-Bridge ({ip}:{port}).",
        }
    except Exception as exc:
        return {
            "ok": False,
            "played_on_duck": False,
            "port": port,
            "reason": "audio_play_error",
            "latency_ms": round((time.perf_counter() - t0) * 1000.0, 1),
            "message_de": f"Audio-Wiedergabe auf der Ente fehlgeschlagen: {exc}",
        }
    finally:
        client.close()
