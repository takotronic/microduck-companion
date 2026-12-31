"""End-to-end TLS 1.3 mTLS test for duck-audio-bridge (valid cert, PCM loopback, revoked cert)."""
from __future__ import annotations

import hashlib
import json
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "duck-audio-bridge"))
import duck_audio_bridge as dab  # type: ignore


def find_openssl() -> str | None:
    for p in (
        r"C:\Program Files\Git\usr\bin\openssl.exe",
        r"C:\Program Files\Git\mingw64\bin\openssl.exe",
        "openssl",
    ):
        try:
            r = subprocess.run([p, "version"], capture_output=True, timeout=5)
            if r.returncode == 0:
                return p
        except OSError:
            continue
    return None


def cert_sha256_hex(openssl_bin: str, crt: Path) -> str:
    der = subprocess.check_output([openssl_bin, "x509", "-in", str(crt), "-outform", "DER"])
    return hashlib.sha256(der).hexdigest()


class AudioBridgeTlsTest(unittest.TestCase):
    def test_tls13_mtls_loopback_and_revocation(self) -> None:
        openssl = find_openssl()
        if not openssl:
            self.skipTest("openssl not found")

        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            # Generate CA, server cert, and two client certs (allowed + revoked)
            subprocess.check_call([openssl, "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                                   "-nodes", "-keyout", str(d / "ca.key"), "-out", str(d / "ca.crt"),
                                   "-subj", "/CN=MicroduckTestCA", "-days", "1"], stderr=subprocess.DEVNULL)
            for name in ("server", "client_ok", "client_revoked"):
                subprocess.check_call([openssl, "req", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                                       "-nodes", "-keyout", str(d / f"{name}.key"), "-out", str(d / f"{name}.csr"),
                                       "-subj", f"/CN={name}"], stderr=subprocess.DEVNULL)
                subprocess.check_call([openssl, "x509", "-req", "-in", str(d / f"{name}.csr"),
                                       "-CA", str(d / "ca.crt"), "-CAkey", str(d / "ca.key"), "-CAcreateserial",
                                       "-out", str(d / f"{name}.crt"), "-days", "1"], stderr=subprocess.DEVNULL)

            allowlist = d / "authorized_clients.json"
            allowlist.write_text(json.dumps({
                "clients": [
                    {"name": "pixel-ok", "sha256": cert_sha256_hex(openssl, d / "client_ok.crt"), "revoked": False},
                    {"name": "old-device", "sha256": cert_sha256_hex(openssl, d / "client_revoked.crt"), "revoked": True},
                ]
            }), encoding="utf-8")

            server = dab.BridgeServer(
                "127.0.0.1", 0, d / "server.crt", d / "server.key", d / "ca.crt", allowlist,
                dab.AlsaAudioBackend(), loopback_test_mode=True,
            )
            t = threading.Thread(target=server.start, daemon=True)
            t.start()
            for _ in range(50):
                if server.bound_port:
                    break
                time.sleep(0.05)
            self.assertGreater(server.bound_port, 0)

            try:
                # 1. Authorized client succeeds & receives PCM loopback
                ctx_ok = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
                ctx_ok.minimum_version = ssl.TLSVersion.TLSv1_3
                ctx_ok.check_hostname = False
                ctx_ok.load_verify_locations(cafile=str(d / "ca.crt"))
                ctx_ok.load_cert_chain(certfile=str(d / "client_ok.crt"), keyfile=str(d / "client_ok.key"))
                with socket.create_connection(("127.0.0.1", server.bound_port), timeout=5) as raw:
                    with ctx_ok.wrap_socket(raw) as tls:
                        mtype, _, payload = dab.read_frame(tls)
                        self.assertEqual(mtype, dab.MSG_STATUS)
                        self.assertTrue(json.loads(payload)["ok"])
                        pcm = b"\x01\x02" * 480
                        dab.write_frame(tls, dab.MSG_PLAY_PCM, pcm)
                        mtype2, _, echoed = dab.read_frame(tls)
                        self.assertEqual(mtype2, dab.MSG_CAPTURE_PCM)
                        self.assertEqual(echoed, pcm)

                # 2. Revoked client is immediately closed without status OK
                ctx_rev = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
                ctx_rev.minimum_version = ssl.TLSVersion.TLSv1_3
                ctx_rev.check_hostname = False
                ctx_rev.load_verify_locations(cafile=str(d / "ca.crt"))
                ctx_rev.load_cert_chain(certfile=str(d / "client_revoked.crt"), keyfile=str(d / "client_revoked.key"))
                with socket.create_connection(("127.0.0.1", server.bound_port), timeout=5) as raw:
                    with ctx_rev.wrap_socket(raw) as tls:
                        with self.assertRaises(EOFError):
                            dab.read_frame(tls)
            finally:
                server.stop()
                t.join(timeout=3)


if __name__ == "__main__":
    unittest.main(verbosity=2)
