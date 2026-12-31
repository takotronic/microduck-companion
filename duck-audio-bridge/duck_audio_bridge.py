"""Minimal, auditable, audio-only TLS 1.3 LAN bridge for Pollen Robotics Microduck.

Security & scope guarantees:
  - Transports ONLY framed 48 kHz mono S16_LE PCM audio (mic capture + speaker playback).
  - Provides NO shell, NO file access, NO motor/RPC control.
  - Uses standard TLS 1.3 mutual authentication (mTLS) with per-host revocable client
    certificate SHA-256 fingerprints in an allowlist file. No custom cryptography.
  - Bounded queues, timestamped blocks, immediate flush & ALSA device release on abort
    or client disconnect so stale speech is never played after a reconnect.
  - Runs as an unprivileged user (e.g. `microduck` in group `audio`), zero heavy runtime
    dependencies (Python 3 standard library + ALSA `arecord`/`aplay`).
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import signal
import socket
import ssl
import struct
import subprocess
import sys
import threading
import time
from pathlib import Path

# Binary framing: 1 byte type + 4 byte payload length (big-endian) + 8 byte timestamp_ms (uint64)
HEADER_STRUCT = struct.Struct("!BIQ")
MAX_FRAME_BYTES = 65536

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

DEFAULT_RATE = 48000
FRAME_MS = 20
PCM_CHUNK_BYTES = int(DEFAULT_RATE * 2 * FRAME_MS / 1000)  # 1920 bytes = 20 ms @ 48 kHz S16_LE mono


def now_ms() -> int:
    return int(time.monotonic() * 1000)


def recv_exact(sock: socket.socket, n: int) -> bytes:
    chunks = bytearray()
    while len(chunks) < n:
        part = sock.recv(n - len(chunks))
        if not part:
            raise EOFError("connection closed")
        chunks.extend(part)
    return bytes(chunks)


def read_frame(sock: socket.socket) -> tuple[int, int, bytes]:
    hdr = recv_exact(sock, HEADER_STRUCT.size)
    msg_type, length, ts_ms = HEADER_STRUCT.unpack(hdr)
    if length > MAX_FRAME_BYTES:
        raise ValueError(f"frame too large: {length}")
    payload = recv_exact(sock, length) if length else b""
    return msg_type, ts_ms, payload


def write_frame(sock: socket.socket, msg_type: int, payload: bytes = b"", ts_ms: int | None = None) -> None:
    if len(payload) > MAX_FRAME_BYTES:
        raise ValueError("payload exceeds MAX_FRAME_BYTES")
    ts = now_ms() if ts_ms is None else ts_ms
    sock.sendall(HEADER_STRUCT.pack(msg_type, len(payload), ts) + payload)


def load_allowlist(path: Path) -> set[str]:
    if not path.is_file():
        return set()
    data = json.loads(path.read_text(encoding="utf-8"))
    allowed = set()
    for entry in data.get("clients", []):
        if not entry.get("revoked", False):
            fp = str(entry.get("sha256", "")).replace(":", "").lower().strip()
            if len(fp) == 64:
                allowed.add(fp)
    return allowed


def peer_cert_fingerprint(ssl_sock: ssl.SSLSocket) -> str | None:
    der = ssl_sock.getpeercert(binary_form=True)
    if not der:
        return None
    return hashlib.sha256(der).hexdigest().lower()


class AudioBackend:
    """Abstraction so unit tests can run cleanly in-memory without ALSA hardware."""

    def start_capture(self) -> subprocess.Popen | None:
        raise NotImplementedError

    def start_playback(self) -> subprocess.Popen | None:
        raise NotImplementedError


class AlsaAudioBackend(AudioBackend):
    def __init__(self, capture_dev: str = "default", playback_dev: str = "default", rate: int = DEFAULT_RATE):
        self.capture_dev = capture_dev
        self.playback_dev = playback_dev
        self.rate = rate

    def start_capture(self) -> subprocess.Popen:
        return subprocess.Popen(
            ["arecord", "-q", "-D", self.capture_dev, "-f", "S16_LE", "-r", str(self.rate), "-c", "1", "-t", "raw"],
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            bufsize=0,
        )

    def start_playback(self) -> subprocess.Popen:
        return subprocess.Popen(
            ["aplay", "-q", "-D", self.playback_dev, "-f", "S16_LE", "-r", str(self.rate), "-c", "1", "-t", "raw"],
            stdin=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            bufsize=0,
        )


class BridgeServer:
    """Single-active-session audio bridge (enforces exclusive host ownership)."""

    def __init__(
        self,
        bind_host: str,
        port: int,
        cert_file: Path,
        key_file: Path,
        ca_file: Path,
        allowlist_file: Path,
        backend: AudioBackend,
        loopback_test_mode: bool = False,
    ):
        self.bind_host = bind_host
        self.port = port
        self.cert_file = cert_file
        self.key_file = key_file
        self.ca_file = ca_file
        self.allowlist_file = allowlist_file
        self.backend = backend
        self.loopback_test_mode = loopback_test_mode
        self._stop_event = threading.Event()
        self._session_lock = threading.Lock()
        self._server_sock: socket.socket | None = None
        self.bound_port: int = port

    def _build_ssl_context(self) -> ssl.SSLContext:
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        ctx.load_cert_chain(certfile=str(self.cert_file), keyfile=str(self.key_file))
        ctx.load_verify_locations(cafile=str(self.ca_file))
        ctx.verify_mode = ssl.CERT_REQUIRED
        return ctx

    def start(self) -> None:
        ctx = self._build_ssl_context()
        raw = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        raw.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        raw.bind((self.bind_host, self.port))
        self.bound_port = raw.getsockname()[1]
        raw.listen(4)
        raw.settimeout(1.0)
        self._server_sock = raw
        print(f"[duck-audio-bridge] listening on {self.bind_host}:{self.bound_port} (TLS 1.3 mTLS)", flush=True)

        while not self._stop_event.is_set():
            try:
                conn, addr = raw.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            threading.Thread(target=self._handle_client, args=(ctx, conn, addr), daemon=True).start()

    def stop(self) -> None:
        self._stop_event.set()
        if self._server_sock is not None:
            try:
                self._server_sock.close()
            except OSError:
                pass

    def _handle_client(self, ctx: ssl.SSLContext, raw_conn: socket.socket, addr: tuple[str, int]) -> None:
        try:
            raw_conn.settimeout(10.0)
            tls_conn = ctx.wrap_socket(raw_conn, server_side=True)
        except Exception as exc:
            print(f"[duck-audio-bridge] TLS handshake rejected from {addr[0]}: {exc}", flush=True)
            raw_conn.close()
            return

        fp = peer_cert_fingerprint(tls_conn)
        allowed = load_allowlist(self.allowlist_file)
        if not fp or fp not in allowed:
            print(f"[duck-audio-bridge] unauthorized/revoked client cert from {addr[0]}", flush=True)
            tls_conn.close()
            return

        if not self._session_lock.acquire(blocking=False):
            try:
                write_frame(tls_conn, MSG_STATUS, json.dumps({"ok": False, "error": "busy"}).encode("utf-8"))
            except OSError:
                pass
            tls_conn.close()
            return

        send_lock = threading.Lock()
        cap_proc: subprocess.Popen | None = None
        play_proc: subprocess.Popen | None = None
        cap_stop = threading.Event()
        cap_thread: threading.Thread | None = None

        def safe_send(msg_type: int, payload: bytes = b"", ts_ms: int | None = None) -> None:
            with send_lock:
                write_frame(tls_conn, msg_type, payload, ts_ms)

        def stop_capture() -> None:
            nonlocal cap_proc, cap_thread
            cap_stop.set()
            if cap_proc is not None:
                try:
                    cap_proc.terminate()
                    cap_proc.wait(timeout=1.5)
                except Exception:
                    try:
                        cap_proc.kill()
                    except Exception:
                        pass
                cap_proc = None
            if cap_thread is not None and cap_thread.is_alive():
                cap_thread.join(timeout=1.5)
            cap_thread = None

        def stop_playback() -> None:
            nonlocal play_proc
            if play_proc is not None:
                try:
                    if play_proc.stdin:
                        play_proc.stdin.close()
                except Exception:
                    pass
                try:
                    play_proc.terminate()
                    play_proc.wait(timeout=1.5)
                except Exception:
                    try:
                        play_proc.kill()
                    except Exception:
                        pass
                play_proc = None

        def capture_loop(proc: subprocess.Popen) -> None:
            assert proc.stdout is not None
            try:
                while not cap_stop.is_set():
                    chunk = proc.stdout.read(PCM_CHUNK_BYTES)
                    if not chunk:
                        break
                    safe_send(MSG_CAPTURE_PCM, chunk)
            except Exception:
                pass

        try:
            tls_conn.settimeout(30.0)
            safe_send(
                MSG_STATUS,
                json.dumps({
                    "ok": True,
                    "rate": DEFAULT_RATE,
                    "channels": 1,
                    "format": "S16_LE",
                    "loopback_test": self.loopback_test_mode,
                }).encode("utf-8"),
            )
            while not self._stop_event.is_set():
                msg_type, ts_ms, payload = read_frame(tls_conn)
                if msg_type == MSG_PING:
                    safe_send(MSG_PONG, payload, ts_ms)
                elif msg_type == MSG_CAPTURE_START:
                    stop_capture()
                    cap_stop.clear()
                    if not self.loopback_test_mode:
                        cap_proc = self.backend.start_capture()
                        if cap_proc is not None:
                            cap_thread = threading.Thread(target=capture_loop, args=(cap_proc,), daemon=True)
                            cap_thread.start()
                    safe_send(MSG_STATUS, json.dumps({"capturing": True}).encode("utf-8"))
                elif msg_type == MSG_CAPTURE_STOP:
                    stop_capture()
                    safe_send(MSG_STATUS, json.dumps({"capturing": False}).encode("utf-8"))
                elif msg_type == MSG_PLAY_START:
                    stop_playback()
                    if not self.loopback_test_mode:
                        play_proc = self.backend.start_playback()
                    safe_send(MSG_STATUS, json.dumps({"playing": True}).encode("utf-8"))
                elif msg_type == MSG_PLAY_PCM:
                    if self.loopback_test_mode:
                        safe_send(MSG_CAPTURE_PCM, payload, ts_ms)
                    else:
                        if play_proc is None:
                            play_proc = self.backend.start_playback()
                        if play_proc is not None and play_proc.stdin is not None:
                            play_proc.stdin.write(payload)
                            play_proc.stdin.flush()
                elif msg_type in (MSG_PLAY_FLUSH, MSG_PLAY_STOP):
                    stop_playback()
                    safe_send(MSG_STATUS, json.dumps({"playing": False}).encode("utf-8"))
        except (EOFError, OSError, ValueError):
            pass
        finally:
            stop_capture()
            stop_playback()
            try:
                tls_conn.close()
            except OSError:
                pass
            self._session_lock.release()


def main() -> int:
    ap = argparse.ArgumentParser(description="Microduck TLS 1.3 audio-only bridge")
    ap.add_argument("--bind", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=9446)
    ap.add_argument("--cert", type=Path, required=True)
    ap.add_argument("--key", type=Path, required=True)
    ap.add_argument("--ca", type=Path, required=True)
    ap.add_argument("--allowlist", type=Path, required=True)
    ap.add_argument("--capture-dev", default="default")
    ap.add_argument("--playback-dev", default="default")
    ap.add_argument("--loopback-test", action="store_true")
    args = ap.parse_args()

    backend = AlsaAudioBackend(args.capture_dev, args.playback_dev)
    server = BridgeServer(
        args.bind,
        args.port,
        args.cert,
        args.key,
        args.ca,
        args.allowlist,
        backend,
        loopback_test_mode=args.loopback_test,
    )

    def _sig(_signum, _frame):
        server.stop()

    signal.signal(signal.SIGINT, _sig)
    if hasattr(signal, "SIGTERM"):
        signal.signal(signal.SIGTERM, _sig)
    server.start()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
