"""Zero-Typing 1-Click SSH Audio-Bridge installer & uninstaller (Persistent-First + RAM `/run/` fallback).

Security & UX properties:
  - Automatic Trust-On-First-Use (Auto-TOFU) SSH host key SHA-256 pinning in DPAPI secret store
    (first connect auto-pins, subsequent connects verify, changes require explicit user confirmation)
  - Automatic Ed25519 client keypair generation & DPAPI storage + idempotent `~/.ssh/authorized_keys` enrollment
  - Automatic Auth Cascade over TOFU-verified transport:
      1. Enrolled Ed25519 client key
      2. Explicit user-provided password (if any)
      3. Factory default `microduck` / `microduck`
      4. Fallback `pollen` / `pollen`
  - Auto-resolution of bundled `duck-audio-bridge-aarch64` binary
  - Uploads binary via SFTP to `/tmp/duck-audio-bridge.new`, verifies remote SHA-256 == local SHA-256
  - Runs `/tmp/duck-audio-bridge.new --self-test` before activating
  - Uses `sudo -n` or `sudo -S -p ""` (password strictly over stdin, never CLI args)
  - Persistent-First: installs to `/var/lib/microduck-audio-bridge/` + `/etc/systemd/system/` when writable,
    automatically falling back to volatile RAM `/run/` on read-only Yocto rootfs
  - Verifies TCP Port 9446 actually opens within 6 s and fetches `systemctl`/`journalctl` diagnostics on failure
  - Wipes all password buffers in `finally` blocks
  - Fallback `ssh-keyscan` + `ssh-keygen -lf` fingerprint fetch when `paramiko` is unavailable
"""
from __future__ import annotations

import base64
import hashlib
import io
from pathlib import Path
import re
import shlex
import shutil
import socket
import subprocess
import time
from typing import Any

try:
    import paramiko  # type: ignore

    PARAMIKO_AVAILABLE = True
except Exception:  # pragma: no cover - optional runtime package
    paramiko = None  # type: ignore
    PARAMIKO_AVAILABLE = False

try:
    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
    from cryptography.hazmat.primitives.serialization import (
        Encoding,
        NoEncryption,
        PrivateFormat,
    )

    CRYPTO_ED25519_AVAILABLE = True
except Exception:  # pragma: no cover
    Ed25519PrivateKey = None  # type: ignore
    Encoding = None  # type: ignore
    NoEncryption = None  # type: ignore
    PrivateFormat = None  # type: ignore
    CRYPTO_ED25519_AVAILABLE = False

RUNTIME_BIN_DIR = "/run/microduck-audio-bridge"
RUNTIME_BIN_PATH = "/run/microduck-audio-bridge/duck-audio-bridge"
RUNTIME_UNIT_PATH = "/run/systemd/system/microduck-audio-bridge.service"

PERSISTENT_BIN_DIR = "/var/lib/microduck-audio-bridge"
PERSISTENT_BIN_PATH = "/var/lib/microduck-audio-bridge/duck-audio-bridge"
PERSISTENT_UNIT_PATH = "/etc/systemd/system/microduck-audio-bridge.service"

STAGING_TMP_PATH = "/tmp/duck-audio-bridge.new"
SERVICE_NAME = "microduck-audio-bridge.service"

DEFAULT_SSH_USERNAME = "microduck"
DEFAULT_SSH_PASSWORD = "microduck"
FALLBACK_SSH_USERNAME = "pollen"
FALLBACK_SSH_PASSWORD = "pollen"

SSH_ED25519_PRIV_KEY = "ssh_ed25519_priv_pem"
SSH_ED25519_PUB_KEY = "ssh_ed25519_pub"
MAX_SSH_OUTPUT_BYTES = 2 * 1024 * 1024


def format_ssh_sha256_fingerprint(key_blob: bytes) -> str:
    """Format an SSH public key blob into standard OpenSSH `SHA256:<base64_no_pad>` format."""
    digest = hashlib.sha256(key_blob).digest()
    b64 = base64.b64encode(digest).decode("ascii").rstrip("=")
    return f"SHA256:{b64}"


def build_systemd_unit(
    bin_path: str = RUNTIME_BIN_PATH,
    bin_dir: str = RUNTIME_BIN_DIR,
    port: int = 9446,
) -> str:
    """Build the systemd unit for `duck-audio-bridge` with Pollen `ble-psk` credential & ALSA audio group."""
    return (
        "[Unit]\n"
        "Description=Microduck Audio-Only Noise NNpsk0 LAN Bridge\n"
        "After=network-online.target sound.target\n"
        "Wants=network-online.target\n"
        "\n"
        "[Service]\n"
        "Type=simple\n"
        "User=microduck\n"
        "Group=audio\n"
        "ImportCredential=ble-psk\n"
        f"Environment=DUCK_AUDIO_BIND=0.0.0.0:{int(port)}\n"
        f"ExecStart={bin_path}\n"
        "Restart=on-failure\n"
        "RestartSec=3\n"
        "NoNewPrivileges=true\n"
        "ProtectSystem=strict\n"
        "ProtectHome=true\n"
        "PrivateTmp=true\n"
        f"ReadOnlyPaths={bin_dir}\n"
        "\n"
        "[Install]\n"
        "WantedBy=multi-user.target\n"
    )


def build_runtime_systemd_unit(port: int = 9446) -> str:
    """Build a strictly runtime-only systemd unit (stored in `/run/systemd/system/`, zero rootfs writes)."""
    return build_systemd_unit(bin_path=RUNTIME_BIN_PATH, bin_dir=RUNTIME_BIN_DIR, port=port)


def resolve_default_audio_bridge_binary(project_root: Path | None = None) -> Path | None:
    """Locate the bundled/built `duck-audio-bridge` aarch64 binary in priority order."""
    root = Path(project_root) if project_root is not None else Path(__file__).resolve().parent.parent.parent
    candidates = (
        root / "duck-audio-bridge-rs" / "target" / "aarch64-unknown-linux-musl" / "release" / "duck-audio-bridge",
        root / "duck-audio-bridge-rs" / "duck-audio-bridge-aarch64",
        root / "windows" / "microduck" / "assets" / "duck-audio-bridge-aarch64",
        root / "android" / "app" / "src" / "main" / "assets" / "duck-audio-bridge-aarch64",
    )
    for path in candidates:
        try:
            if path.is_file() and path.stat().st_size > 0:
                return path.resolve()
        except OSError:
            continue
    return None


def _host_fp_secret_key(host_key_id: str) -> str:
    sanitized = re.sub(r"[^A-Za-z0-9._-]", "_", (host_key_id or "").strip())
    return f"ssh_host_fp_{sanitized}"


def get_pinned_fingerprint(secrets_store: Any | None, host_key_id: str) -> str | None:
    """Retrieve a previously TOFU-pinned SSH SHA-256 fingerprint for `host_key_id`."""
    if secrets_store is None or not (host_key_id or "").strip():
        return None
    try:
        val = secrets_store.get_secret(_host_fp_secret_key(host_key_id))
        if val and str(val).strip().startswith("SHA256:"):
            return str(val).strip()
    except Exception:
        return None
    return None


def save_pinned_fingerprint(secrets_store: Any | None, host_key_id: str, fp: str) -> None:
    """Persist a TOFU-pinned SSH SHA-256 fingerprint in the DPAPI secret store."""
    if secrets_store is None or not (host_key_id or "").strip():
        return
    clean_fp = (fp or "").strip()
    if not clean_fp.startswith("SHA256:"):
        return
    try:
        secrets_store.set_secret(_host_fp_secret_key(host_key_id), clean_fp)
    except Exception:
        pass


def ensure_ed25519_keypair(secrets_store: Any | None = None) -> tuple[Any, str] | None:
    """Load or automatically generate a persistent Ed25519 SSH client keypair stored in DPAPI."""
    if not PARAMIKO_AVAILABLE:
        return None

    # 1. Try loading existing keypair from DPAPI secrets_store
    if secrets_store is not None:
        try:
            existing_pem = secrets_store.get_secret(SSH_ED25519_PRIV_KEY)
            if existing_pem:
                pkey = paramiko.Ed25519Key.from_private_key(io.StringIO(existing_pem))
                pub_line = secrets_store.get_secret(SSH_ED25519_PUB_KEY)
                if not pub_line:
                    pub_line = f"{pkey.get_name()} {pkey.get_base64()} microduck-windows"
                    secrets_store.set_secret(SSH_ED25519_PUB_KEY, pub_line)
                return pkey, pub_line
        except Exception:
            pass

    # 2. Generate a fresh Ed25519 keypair via cryptography -> OpenSSH PEM -> paramiko.Ed25519Key
    if not CRYPTO_ED25519_AVAILABLE:
        return None
    try:
        priv = Ed25519PrivateKey.generate()
        pem_bytes = priv.private_bytes(
            encoding=Encoding.PEM,
            format=PrivateFormat.OpenSSH,
            encryption_algorithm=NoEncryption(),
        )
        pem_text = pem_bytes.decode("ascii")
        pkey = paramiko.Ed25519Key.from_private_key(io.StringIO(pem_text))
        pub_line = f"{pkey.get_name()} {pkey.get_base64()} microduck-windows"
        if secrets_store is not None:
            try:
                secrets_store.set_secret(SSH_ED25519_PRIV_KEY, pem_text)
                secrets_store.set_secret(SSH_ED25519_PUB_KEY, pub_line)
            except Exception:
                pass
        return pkey, pub_line
    except Exception:
        return None


def _wipe_bytearray(buf: bytearray) -> None:
    for i in range(len(buf)):
        buf[i] = 0


def poll_port_22(ip: str, timeout: float = 1.5) -> dict[str, Any]:
    """Check whether TCP port 22 (SSH) is reachable on the target duck."""
    clean_ip = (ip or "").strip()
    if not clean_ip:
        return {
            "ok": False,
            "port_22_open": False,
            "message_de": "Keine IP-Adresse angegeben.",
        }
    t0 = time.perf_counter()
    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.settimeout(timeout)
    try:
        err = sock.connect_ex((clean_ip, 22))
        ms = round((time.perf_counter() - t0) * 1000.0, 1)
        is_open = err == 0
        return {
            "ok": True,
            "port_22_open": is_open,
            "latency_ms": ms,
            "message_de": (
                f"SSH-Port 22 auf {clean_ip} ist offen ({ms} ms)."
                if is_open
                else f"SSH-Port 22 auf {clean_ip} ist geschlossen. Halte die RESET-Öffnung an der Ente 5 Sek. gedrückt (bis sie hupt & blau blinkt)."
            ),
        }
    except Exception as exc:
        return {
            "ok": False,
            "port_22_open": False,
            "message_de": f"Port-22-Prüfung fehlgeschlagen: {exc}",
        }
    finally:
        try:
            sock.close()
        except Exception:
            pass


def _get_host_fingerprint_via_cli(clean_ip: str, port: int = 22, timeout: float = 5.0) -> dict[str, Any] | None:
    """Fallback host key fingerprint lookup using Windows built-in OpenSSH `ssh-keyscan` + `ssh-keygen -lf`."""
    keyscan_bin = shutil.which("ssh-keyscan")
    keygen_bin = shutil.which("ssh-keygen")
    if not keyscan_bin or not keygen_bin:
        return None
    try:
        scan = subprocess.run(
            [keyscan_bin, "-T", str(max(1, int(round(timeout)))), "-p", str(int(port)), clean_ip],
            capture_output=True,
            text=True,
            timeout=max(3.0, timeout + 2.0),
            check=False,
        )
        key_lines = [ln.strip() for ln in (scan.stdout or "").splitlines() if ln.strip() and not ln.lstrip().startswith("#")]
        if not key_lines:
            return None
        # Prefer ed25519 key if present
        chosen = next((ln for ln in key_lines if "ssh-ed25519" in ln), key_lines[0])
        kg = subprocess.run(
            [keygen_bin, "-lf", "-"],
            input=chosen + "\n",
            capture_output=True,
            text=True,
            timeout=5.0,
            check=False,
        )
        m_fp = re.search(r"(SHA256:[A-Za-z0-9+/]+)", kg.stdout or "")
        if not m_fp:
            return None
        fp = m_fp.group(1)
        m_type = re.search(r"\(([^)]+)\)\s*$", (kg.stdout or "").strip())
        key_type = m_type.group(1).lower() if m_type else "ssh"
        return {
            "ok": True,
            "paramiko_available": False,
            "fallback_tool": "ssh-keyscan",
            "ip": clean_ip,
            "key_type": key_type,
            "fingerprint": fp,
            "message_de": f"SSH-Fingerabdruck erhalten ({key_type}, OpenSSH): {fp}",
        }
    except Exception:
        return None


def get_host_fingerprint(ip: str, port: int = 22, timeout: float = 5.0) -> dict[str, Any]:
    """Fetch SSH server host key SHA-256 fingerprint (TOFU) without authenticating."""
    clean_ip = (ip or "").strip()
    if not clean_ip:
        return {"ok": False, "reason": "missing_ip", "message_de": "Bitte zuerst die IP-Adresse der Ente angeben."}

    if not PARAMIKO_AVAILABLE:
        cli_res = _get_host_fingerprint_via_cli(clean_ip, port=port, timeout=timeout)
        if cli_res is not None:
            return cli_res
        return {
            "ok": False,
            "paramiko_available": False,
            "reason": "paramiko_missing",
            "message_de": (
                "Für den 1-Klick SSH-Assistenten wird das Paket 'paramiko' benötigt "
                "(pip install -r requirements.txt)."
            ),
        }

    transport = None
    sock = None
    try:
        sock = socket.create_connection((clean_ip, int(port)), timeout=timeout)
        transport = paramiko.Transport(sock)
        transport.start_client(timeout=timeout)
        host_key = transport.get_remote_server_key()
        fp = format_ssh_sha256_fingerprint(host_key.asbytes())
        return {
            "ok": True,
            "paramiko_available": True,
            "ip": clean_ip,
            "key_type": host_key.get_name(),
            "fingerprint": fp,
            "message_de": f"SSH-Fingerabdruck erhalten ({host_key.get_name()}): {fp}",
        }
    except Exception as exc:
        return {
            "ok": False,
            "paramiko_available": True,
            "reason": "ssh_connect_failed",
            "message_de": f"SSH-Fingerabdruck konnte nicht abgerufen werden: {exc}",
        }
    finally:
        if transport is not None:
            try:
                transport.close()
            except Exception:
                pass
        if sock is not None:
            try:
                sock.close()
            except Exception:
                pass


def _exec_checked(
    transport: Any,
    cmd: str,
    timeout: float = 20.0,
    stdin_bytes: bytes | None = None,
) -> tuple[int, str, str]:
    chan = transport.open_session(timeout=timeout)
    try:
        chan.settimeout(0.25)
        chan.exec_command(cmd)
        if stdin_bytes is not None:
            chan.sendall(stdin_bytes)
            if hasattr(chan, "shutdown_write"):
                chan.shutdown_write()
        deadline = time.monotonic() + max(0.5, float(timeout))
        out_buf = bytearray()
        err_buf = bytearray()

        while True:
            did_read = False
            if hasattr(chan, "recv_ready"):
                while chan.recv_ready():
                    chunk = chan.recv(65536)
                    if not chunk:
                        break
                    if len(out_buf) < MAX_SSH_OUTPUT_BYTES:
                        out_buf.extend(chunk[: MAX_SSH_OUTPUT_BYTES - len(out_buf)])
                    did_read = True
                while chan.recv_stderr_ready():
                    chunk = chan.recv_stderr(65536)
                    if not chunk:
                        break
                    if len(err_buf) < MAX_SSH_OUTPUT_BYTES:
                        err_buf.extend(chunk[: MAX_SSH_OUTPUT_BYTES - len(err_buf)])
                    did_read = True
            else:
                # Minimal mock channel fallback without recv_ready/recv_stderr_ready
                try:
                    chunk = chan.recv(65536)
                    if chunk:
                        if len(out_buf) < MAX_SSH_OUTPUT_BYTES:
                            out_buf.extend(chunk[: MAX_SSH_OUTPUT_BYTES - len(out_buf)])
                        did_read = True
                except socket.timeout:
                    pass
                try:
                    echunk = chan.recv_stderr(65536)
                    if echunk:
                        if len(err_buf) < MAX_SSH_OUTPUT_BYTES:
                            err_buf.extend(echunk[: MAX_SSH_OUTPUT_BYTES - len(err_buf)])
                        did_read = True
                except socket.timeout:
                    pass

            if hasattr(chan, "exit_status_ready") and chan.exit_status_ready():
                # Drain any final bytes after command exit
                if hasattr(chan, "recv_ready"):
                    while chan.recv_ready():
                        chunk = chan.recv(65536)
                        if not chunk:
                            break
                        if len(out_buf) < MAX_SSH_OUTPUT_BYTES:
                            out_buf.extend(chunk[: MAX_SSH_OUTPUT_BYTES - len(out_buf)])
                    while chan.recv_stderr_ready():
                        chunk = chan.recv_stderr(65536)
                        if not chunk:
                            break
                        if len(err_buf) < MAX_SSH_OUTPUT_BYTES:
                            err_buf.extend(chunk[: MAX_SSH_OUTPUT_BYTES - len(err_buf)])
                break

            if not hasattr(chan, "exit_status_ready") and not did_read:
                break

            if time.monotonic() >= deadline:
                raise TimeoutError(f"SSH-Befehl überschritt Zeitlimit ({timeout} s).")
            if not did_read:
                time.sleep(0.02)

        rc = chan.recv_exit_status()
        return rc, out_buf.decode("utf-8", "replace").strip(), err_buf.decode("utf-8", "replace").strip()
    finally:
        try:
            chan.close()
        except Exception:
            pass


def _open_tofu_transport(
    ip: str,
    port: int,
    timeout: float,
    expected_fp: str = "",
) -> tuple[Any, socket.socket, str]:
    sock = socket.create_connection((ip.strip(), int(port)), timeout=timeout)
    transport = paramiko.Transport(sock)
    try:
        transport.start_client(timeout=timeout)
        host_key = transport.get_remote_server_key()
        actual_fp = format_ssh_sha256_fingerprint(host_key.asbytes())
        if expected_fp and actual_fp != expected_fp.strip():
            raise ValueError(
                f"SSH-Fingerabdruck stimmt NICHT überein! Erwartet: {expected_fp.strip()}, "
                f"Erhalten: {actual_fp}. Abbruch zum Schutz vor Manipulation."
            )
        return transport, sock, actual_fp
    except Exception:
        try:
            transport.close()
        except Exception:
            pass
        try:
            sock.close()
        except Exception:
            pass
        raise


def _connect_auto_verified(
    ip: str,
    username: str,
    explicit_pw_buf: bytearray,
    expected_fingerprint: str,
    *,
    secrets_store: Any | None = None,
    allow_fingerprint_update: bool = False,
    port: int = 22,
    timeout: float = 8.0,
) -> dict[str, Any]:
    """Establish a TOFU-verified SSH transport using automatic Ed25519 -> Password -> Factory Default cascade."""
    clean_ip = ip.strip()
    explicit_fp = (expected_fingerprint or "").strip()
    if explicit_fp and not explicit_fp.startswith("SHA256:"):
        return {
            "ok": False,
            "reason": "missing_fingerprint",
            "message_de": "Ungültiges SSH-Fingerabdruck-Format (erwartet SHA256:...).",
        }

    pinned_fp = get_pinned_fingerprint(secrets_store, clean_ip)

    # First open transport to read and verify host key fingerprint (TOFU)
    transport = None
    sock = None
    try:
        transport, sock, actual_fp = _open_tofu_transport(clean_ip, port, timeout, expected_fp=explicit_fp)
    except ValueError as exc:
        return {
            "ok": False,
            "reason": "fingerprint_mismatch",
            "message_de": str(exc),
        }
    except Exception as exc:
        return {
            "ok": False,
            "reason": "ssh_connect_failed",
            "message_de": f"SSH-Verbindung zu {clean_ip}:{port} fehlgeschlagen: {exc}",
        }

    # Auto-TOFU host key check when no explicit fingerprint was passed
    if not explicit_fp:
        if pinned_fp and pinned_fp != actual_fp and not allow_fingerprint_update:
            try:
                transport.close()
            except Exception:
                pass
            try:
                sock.close()
            except Exception:
                pass
            return {
                "ok": False,
                "reason": "fingerprint_changed",
                "actual_fingerprint": actual_fp,
                "pinned_fingerprint": pinned_fp,
                "message_de": (
                    f"Der SSH-Schlüssel der Ente ({clean_ip}) hat sich geändert "
                    f"(gespeichert: {pinned_fp}, aktuell: {actual_fp}). "
                    "Nach einem Firmware-Update kannst du den neuen Schlüssel mit einem Klick übernehmen."
                ),
            }
        save_pinned_fingerprint(secrets_store, clean_ip, actual_fp)
    else:
        save_pinned_fingerprint(secrets_store, clean_ip, actual_fp)

    # Build deduplicated auth cascade:
    # 1. Enrolled Ed25519 client key as primary_user (default "microduck")
    # 2. Explicit password (if supplied)
    # 3. Factory default ("microduck" / "microduck")
    # 4. Legacy fallback ("pollen" / "pollen")
    primary_user = (username or "").strip() or DEFAULT_SSH_USERNAME
    kp = ensure_ed25519_keypair(secrets_store)
    pkey = kp[0] if kp is not None else None
    pub_line = kp[1] if kp is not None else ""

    attempts: list[tuple[str, str, Any]] = []
    if pkey is not None:
        attempts.append((primary_user, "key", pkey))
        if primary_user != DEFAULT_SSH_USERNAME:
            attempts.append((DEFAULT_SSH_USERNAME, "key", pkey))
    if explicit_pw_buf:
        attempts.append((primary_user, "password", bytes(explicit_pw_buf)))
    if not (primary_user == DEFAULT_SSH_USERNAME and bytes(explicit_pw_buf) == DEFAULT_SSH_PASSWORD.encode("utf-8")):
        attempts.append((DEFAULT_SSH_USERNAME, "password", DEFAULT_SSH_PASSWORD.encode("utf-8")))
    if not (primary_user == FALLBACK_SSH_USERNAME and bytes(explicit_pw_buf) == FALLBACK_SSH_PASSWORD.encode("utf-8")):
        attempts.append((FALLBACK_SSH_USERNAME, "password", FALLBACK_SSH_PASSWORD.encode("utf-8")))

    current_user_on_transport: str | None = None
    last_auth_err: str = ""

    for user, method, secret in attempts:
        # OpenSSH disallows switching username on the same Transport once auth started
        if transport is None or (current_user_on_transport is not None and current_user_on_transport != user):
            if transport is not None:
                try:
                    transport.close()
                except Exception:
                    pass
            if sock is not None:
                try:
                    sock.close()
                except Exception:
                    pass
            try:
                transport, sock, _ = _open_tofu_transport(clean_ip, port, timeout, expected_fp=actual_fp)
                current_user_on_transport = None
            except Exception as exc:
                last_auth_err = str(exc)
                transport = None
                sock = None
                continue

        current_user_on_transport = user
        try:
            if method == "key":
                transport.auth_publickey(user, secret)
                return {
                    "ok": True,
                    "transport": transport,
                    "sock": sock,
                    "fingerprint": actual_fp,
                    "auth_user": user,
                    "auth_method": "ed25519",
                    "sudo_pw": bytearray(),
                    "pub_line": pub_line,
                }
            else:
                pw_text = secret.decode("utf-8")
                transport.auth_password(user, pw_text)
                return {
                    "ok": True,
                    "transport": transport,
                    "sock": sock,
                    "fingerprint": actual_fp,
                    "auth_user": user,
                    "auth_method": "password",
                    "sudo_pw": bytearray(secret),
                    "pub_line": pub_line,
                }
        except Exception as exc:
            last_auth_err = str(exc)
            # If the server disconnected or transport died, reset it for next attempt
            if transport is not None and not transport.is_active():
                try:
                    transport.close()
                except Exception:
                    pass
                try:
                    sock.close()
                except Exception:
                    pass
                transport = None
                sock = None
                current_user_on_transport = None

    if transport is not None:
        try:
            transport.close()
        except Exception:
            pass
    if sock is not None:
        try:
            sock.close()
        except Exception:
            pass

    return {
        "ok": False,
        "reason": "auth_failed",
        "needs_custom_password": True,
        "fingerprint": actual_fp,
        "message_de": (
            "Automatische SSH-Anmeldung fehlgeschlagen (getestet: Ed25519-Schlüssel, 'microduck' und 'pollen'). "
            "Falls du das SSH-Passwort geändert hast, gib es unter „Erweitert“ ein."
            + (f" ({last_auth_err})" if last_auth_err else "")
        ),
    }


def _enroll_ed25519_pubkey(transport: Any, pub_line: str) -> bool:
    """Idempotently enroll our Ed25519 public key into `~/.ssh/authorized_keys` (non-fatal on read-only home)."""
    clean_pub = (pub_line or "").strip()
    if not clean_pub:
        return False
    quoted = shlex.quote(clean_pub)
    cmd = (
        "mkdir -p ~/.ssh && chmod 700 ~/.ssh && touch ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys && "
        f"(grep -qxF {quoted} ~/.ssh/authorized_keys || printf '%s\\n' {quoted} >> ~/.ssh/authorized_keys)"
    )
    try:
        rc, _, _ = _exec_checked(transport, cmd, timeout=10.0)
        return rc == 0
    except Exception:
        return False


def _detect_sudo_mode(transport: Any, sudo_pw: bytearray) -> str:
    """Determine whether commands run as root directly, `sudo -n`, or `sudo -S`."""
    try:
        rc, out, _ = _exec_checked(transport, "id -u", timeout=8.0)
        if rc == 0 and out.strip() == "0":
            return "root"
    except Exception:
        pass
    try:
        rc, _, _ = _exec_checked(transport, "sudo -n true", timeout=8.0)
        if rc == 0:
            return "sudo_nopasswd"
    except Exception:
        pass
    if sudo_pw:
        return "sudo_stdin"
    return "no_sudo"


def _exec_privileged(
    transport: Any,
    cmd: str,
    sudo_mode: str,
    sudo_pw: bytearray,
    timeout: float = 25.0,
) -> tuple[int, str, str]:
    quoted = shlex.quote(cmd)
    if sudo_mode == "root":
        return _exec_checked(transport, f"sh -c {quoted}", timeout=timeout)
    if sudo_mode == "sudo_nopasswd":
        return _exec_checked(transport, f"sudo -n sh -c {quoted}", timeout=timeout)
    if sudo_mode == "sudo_stdin" and sudo_pw:
        # Password delivered strictly over stdin, NEVER in CLI arguments
        return _exec_checked(
            transport,
            f'sudo -S -p "" sh -c {quoted}',
            timeout=timeout,
            stdin_bytes=bytes(sudo_pw) + b"\n",
        )
    return _exec_checked(transport, f"sh -c {quoted}", timeout=timeout)


def _wait_for_port_9446(ip: str, port: int = 9446, timeout_s: float = 6.0) -> tuple[bool, float]:
    """Poll TCP port 9446 until the Audio Bridge is accepting connections (up to `timeout_s`)."""
    t0 = time.perf_counter()
    deadline = time.monotonic() + max(0.5, float(timeout_s))
    while time.monotonic() < deadline:
        sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        sock.settimeout(0.5)
        try:
            if sock.connect_ex((ip.strip(), int(port))) == 0:
                return True, round((time.perf_counter() - t0) * 1000.0, 1)
        except Exception:
            pass
        finally:
            try:
                sock.close()
            except Exception:
                pass
        time.sleep(0.25)
    return False, round((time.perf_counter() - t0) * 1000.0, 1)


def install_audio_bridge(
    ip: str,
    username: str = DEFAULT_SSH_USERNAME,
    password: str = "",
    expected_fingerprint: str = "",
    binary_path: str | Path = "",
    *,
    secrets_store: Any | None = None,
    allow_fingerprint_update: bool = False,
    persistent_first: bool = True,
    port: int = 9446,
    ssh_port: int = 22,
) -> dict[str, Any]:
    """Install `duck-audio-bridge` over Auto-TOFU verified SSH (Persistent-First with `/run/` RAM fallback)."""
    pw_buf = bytearray((password or "").encode("utf-8"))
    password = ""
    sudo_pw = bytearray()
    transport = None
    sock = None
    sftp = None
    try:
        if not PARAMIKO_AVAILABLE:
            return {
                "ok": False,
                "paramiko_available": False,
                "reason": "paramiko_missing",
                "message_de": (
                    "Das Paket 'paramiko' ist nicht installiert "
                    "(pip install -r requirements.txt)."
                ),
            }
        clean_ip = (ip or "").strip()
        if not clean_ip:
            return {
                "ok": False,
                "reason": "missing_ip",
                "message_de": "Bitte zuerst die IP-Adresse der Ente angeben.",
            }

        # Auto-resolve bundled binary if empty
        raw_bin = str(binary_path or "").strip()
        if not raw_bin:
            resolved = resolve_default_audio_bridge_binary()
            if resolved is None:
                return {
                    "ok": False,
                    "reason": "binary_not_found",
                    "message_de": "Standard Audio-Bridge-Binary (duck-audio-bridge-aarch64) nicht gefunden.",
                }
            local_bin = resolved
        else:
            local_bin = Path(raw_bin)
            if not local_bin.is_file():
                return {
                    "ok": False,
                    "reason": "binary_not_found",
                    "message_de": f"Lokale Audio-Bridge-Datei nicht gefunden: {local_bin.name}",
                }

        local_sha256 = hashlib.sha256(local_bin.read_bytes()).hexdigest()

        conn = _connect_auto_verified(
            clean_ip,
            username or DEFAULT_SSH_USERNAME,
            pw_buf,
            expected_fingerprint,
            secrets_store=secrets_store,
            allow_fingerprint_update=allow_fingerprint_update,
            port=ssh_port,
        )
        if not conn.get("ok"):
            return conn

        transport = conn["transport"]
        sock = conn["sock"]
        actual_fp = conn["fingerprint"]
        auth_user = conn["auth_user"]
        auth_method = conn["auth_method"]
        sudo_pw = conn["sudo_pw"]
        pub_line = conn.get("pub_line", "")

        # On password auth success, automatically enroll Ed25519 key for future passwordless runs
        ed25519_enrolled = False
        if auth_method == "password" and pub_line:
            ed25519_enrolled = _enroll_ed25519_pubkey(transport, pub_line)
        elif auth_method == "ed25519":
            ed25519_enrolled = True
            # If we need sudo later, keep fallback default pw in case sudo isn't NOPASSWD
            if not sudo_pw and pw_buf:
                sudo_pw = bytearray(pw_buf)
            elif not sudo_pw and auth_user == DEFAULT_SSH_USERNAME:
                sudo_pw = bytearray(DEFAULT_SSH_PASSWORD.encode("utf-8"))

        # Upload binary to /tmp/duck-audio-bridge.new
        sftp = paramiko.SFTPClient.from_transport(transport)
        sftp.put(str(local_bin), STAGING_TMP_PATH)
        sftp.chmod(STAGING_TMP_PATH, 0o755)

        # Verify remote SHA-256 matches local SHA-256
        rc, out, err = _exec_checked(transport, f"sha256sum {STAGING_TMP_PATH}")
        if rc != 0 or not out.split() or out.split()[0].lower() != local_sha256.lower():
            _exec_checked(transport, f"rm -f {STAGING_TMP_PATH}")
            return {
                "ok": False,
                "reason": "sha256_mismatch",
                "message_de": f"SHA-256-Prüfsumme stimmt nicht überein (Abbruch): {err or out}",
            }

        # Run binary --self-test before activating
        rc, out, err = _exec_checked(transport, f"{STAGING_TMP_PATH} --self-test")
        if rc != 0:
            _exec_checked(transport, f"rm -f {STAGING_TMP_PATH}")
            return {
                "ok": False,
                "reason": "self_test_failed",
                "message_de": f"Audio-Bridge --self-test fehlgeschlagen (Code {rc}): {err or out}",
            }

        # Detect sudo mode & choose persistent (/etc/systemd/system) vs volatile RAM (/run/)
        sudo_mode = _detect_sudo_mode(transport, sudo_pw)
        use_persistent = False
        if persistent_first:
            rc_w, _, _ = _exec_privileged(
                transport,
                "[ -w /etc/systemd/system ] && mkdir -p /var/lib/microduck-audio-bridge",
                sudo_mode,
                sudo_pw,
                timeout=12.0,
            )
            use_persistent = rc_w == 0

        if use_persistent:
            target_dir = PERSISTENT_BIN_DIR
            target_bin = PERSISTENT_BIN_PATH
            target_unit = PERSISTENT_UNIT_PATH
            persistence_mode = "persistent"
            unit_b64 = base64.b64encode(
                build_systemd_unit(bin_path=target_bin, bin_dir=target_dir, port=port).encode("utf-8")
            ).decode("ascii")
            install_cmd = (
                f"mkdir -p {target_dir} && "
                f"rm -f {RUNTIME_UNIT_PATH} && "
                f"mv -f {STAGING_TMP_PATH} {target_bin} && "
                f"chmod 0755 {target_bin} && "
                f"printf '%s' '{unit_b64}' | base64 -d > {target_unit} && "
                "systemctl daemon-reload && "
                f"systemctl enable --now {SERVICE_NAME} && "
                f"systemctl restart {SERVICE_NAME}"
            )
        else:
            target_dir = RUNTIME_BIN_DIR
            target_bin = RUNTIME_BIN_PATH
            target_unit = RUNTIME_UNIT_PATH
            persistence_mode = "volatile_ram"
            unit_b64 = base64.b64encode(
                build_systemd_unit(bin_path=target_bin, bin_dir=target_dir, port=port).encode("utf-8")
            ).decode("ascii")
            install_cmd = (
                f"mkdir -p {target_dir} /run/systemd/system && "
                f"mv -f {STAGING_TMP_PATH} {target_bin} && "
                f"chmod 0755 {target_bin} && "
                f"printf '%s' '{unit_b64}' | base64 -d > {target_unit} && "
                "systemctl daemon-reload && "
                f"systemctl restart {SERVICE_NAME}"
            )

        rc, out, err = _exec_privileged(transport, install_cmd, sudo_mode, sudo_pw, timeout=25.0)
        if rc != 0:
            return {
                "ok": False,
                "reason": "install_failed",
                "persistence_mode": persistence_mode,
                "fingerprint": actual_fp,
                "message_de": f"Aktivierung der Audio-Bridge ({persistence_mode}) fehlgeschlagen: {err or out}",
            }

        # Verify TCP Port 9446 actually opens within 6 seconds!
        port_open, wait_ms = _wait_for_port_9446(clean_ip, port=port, timeout_s=6.0)
        if not port_open:
            _, st_out, _ = _exec_privileged(
                transport, f"systemctl is-active {SERVICE_NAME} || true", sudo_mode, sudo_pw, timeout=8.0
            )
            _, j_out, _ = _exec_privileged(
                transport, f"journalctl -u {SERVICE_NAME} -n 5 --no-pager || true", sudo_mode, sudo_pw, timeout=10.0
            )
            return {
                "ok": False,
                "reason": "port_9446_not_open",
                "persistence_mode": persistence_mode,
                "runtime_path": target_bin,
                "unit_path": target_unit,
                "fingerprint": actual_fp,
                "port_9446_open": False,
                "service_status": st_out,
                "journal_tail": j_out,
                "message_de": (
                    f"Dienst wurde installiert, aber Port {port} antwortet nach 6 s nicht "
                    f"(systemctl: {st_out or 'unbekannt'}). "
                    + (f"Log: {j_out[-260:]}" if j_out else "")
                ),
            }

        return {
            "ok": True,
            "sha256": local_sha256,
            "persistence_mode": persistence_mode,
            "runtime_path": target_bin,
            "unit_path": target_unit,
            "fingerprint": actual_fp,
            "auth_user": auth_user,
            "auth_method": auth_method,
            "ed25519_enrolled": ed25519_enrolled,
            "port_9446_open": True,
            "port_9446_wait_ms": wait_ms,
            "message_de": (
                f"Audio-Bridge dauerhaft installiert & aktiv (Port {port}, {wait_ms} ms) — überlebt Neustarts!"
                if persistence_mode == "persistent"
                else f"Audio-Bridge reversibel im RAM (/run/) gestartet & aktiv (Port {port}, {wait_ms} ms)."
            ),
        }
    except Exception as exc:
        return {
            "ok": False,
            "reason": "ssh_error",
            "message_de": f"SSH-Installation fehlgeschlagen: {exc}",
        }
    finally:
        _wipe_bytearray(pw_buf)
        _wipe_bytearray(sudo_pw)
        if sftp is not None:
            try:
                sftp.close()
            except Exception:
                pass
        if transport is not None:
            try:
                transport.close()
            except Exception:
                pass
        if sock is not None:
            try:
                sock.close()
            except Exception:
                pass


def uninstall_audio_bridge(
    ip: str,
    username: str = DEFAULT_SSH_USERNAME,
    password: str = "",
    expected_fingerprint: str = "",
    *,
    secrets_store: Any | None = None,
    allow_fingerprint_update: bool = False,
    ssh_port: int = 22,
) -> dict[str, Any]:
    """Stop and cleanly remove both persistent and `/run/` Audio-Bridge services over Auto-TOFU verified SSH."""
    pw_buf = bytearray((password or "").encode("utf-8"))
    password = ""
    sudo_pw = bytearray()
    transport = None
    sock = None
    try:
        if not PARAMIKO_AVAILABLE:
            return {
                "ok": False,
                "paramiko_available": False,
                "reason": "paramiko_missing",
                "message_de": "Das Paket 'paramiko' ist nicht installiert.",
            }
        clean_ip = (ip or "").strip()
        if not clean_ip:
            return {
                "ok": False,
                "reason": "missing_ip",
                "message_de": "IP-Adresse der Ente erforderlich.",
            }

        conn = _connect_auto_verified(
            clean_ip,
            username or DEFAULT_SSH_USERNAME,
            pw_buf,
            expected_fingerprint,
            secrets_store=secrets_store,
            allow_fingerprint_update=allow_fingerprint_update,
            port=ssh_port,
        )
        if not conn.get("ok"):
            return conn

        transport = conn["transport"]
        sock = conn["sock"]
        sudo_pw = conn["sudo_pw"]
        if not sudo_pw and pw_buf:
            sudo_pw = bytearray(pw_buf)
        elif not sudo_pw and conn.get("auth_user") == DEFAULT_SSH_USERNAME:
            sudo_pw = bytearray(DEFAULT_SSH_PASSWORD.encode("utf-8"))

        sudo_mode = _detect_sudo_mode(transport, sudo_pw)
        cmd = (
            f"systemctl disable --now {SERVICE_NAME} 2>/dev/null || true; "
            f"systemctl stop {SERVICE_NAME} 2>/dev/null || true; "
            f"rm -rf {PERSISTENT_BIN_DIR} {PERSISTENT_UNIT_PATH} {RUNTIME_BIN_DIR} {RUNTIME_UNIT_PATH} {STAGING_TMP_PATH}; "
            "systemctl daemon-reload"
        )
        rc, out, err = _exec_privileged(transport, cmd, sudo_mode, sudo_pw, timeout=20.0)
        if rc != 0:
            return {
                "ok": False,
                "reason": "uninstall_failed",
                "message_de": f"Entfernen fehlgeschlagen: {err or out}",
            }
        return {
            "ok": True,
            "fingerprint": conn["fingerprint"],
            "message_de": "Audio-Bridge wurde sauber gestoppt und vollständig (persistent & /run/) entfernt.",
        }
    except Exception as exc:
        return {
            "ok": False,
            "reason": "ssh_error",
            "message_de": f"SSH-Entfernen fehlgeschlagen: {exc}",
        }
    finally:
        _wipe_bytearray(pw_buf)
        _wipe_bytearray(sudo_pw)
        if transport is not None:
            try:
                transport.close()
            except Exception:
                pass
        if sock is not None:
            try:
                sock.close()
            except Exception:
                pass
