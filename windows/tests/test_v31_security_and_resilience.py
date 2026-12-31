"""Comprehensive v3.1 security, resilience, fallback & protocol-parity test suite for Windows Microduck."""
from __future__ import annotations

import base64
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import math
from pathlib import Path
import socket
import struct
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parent.parent.parent
sys.path.insert(0, str(ROOT / "windows"))

from microduck.app import (
    MicroduckController,
    load_i18n_bundle,
    make_handler,
    validate_ssh_bridge_binary_path,
)
from microduck.attention_tracker import (
    AttentionMode,
    GazeParams,
    SmoothFaceGazeController,
    parse_native_follow_state,
)
from microduck.live_realtime import (
    MAX_WS_PAYLOAD_BYTES,
    SimpleTlsWebSocket,
    openai_realtime_ws_url,
    parse_server_message,
)
from microduck.memory import MemoryStore, encrypt_bundle
from microduck.pollen_noise import (
    NoiseNNpsk0Session,
    PollenSetupCodeParser,
)
from microduck.providers import (
    DEFAULT_MODEL_PROFILES,
    MAX_RESPONSE_BYTES,
    ModelSelectionRef,
    ProviderConfig,
    _SameOriginRedirectHandler,
    _read_limited,
    call_unified_model,
    validate_provider_url,
)
from microduck.robot_capabilities import (
    ControlPriority,
    ControlPriorityArbiter,
    OfflineCapabilityAdapter,
    RobotSettingsManager,
    SavedDuckStore,
    generate_robotctl_set_command,
    send_noise_rpc,
)
from microduck.safety import InputSource, OperatingLevel, Posture
from microduck.secrets_dpapi import WindowsSecretStore
from microduck.skill_hub import (
    ControllerConfigManager,
    HuggingFaceSkillCatalog,
    SkillManager,
    SkillSecurityValidator,
    VisualSequenceStore,
    resolve_preview_media,
)
from microduck.ssh_bridge_wizard import _exec_checked


class V31HttpSecurityAndSafetyTests(unittest.TestCase):
    def setUp(self) -> None:
        self._td = tempfile.TemporaryDirectory()
        self.td = Path(self._td.name)
        self.ctrl = MicroduckController(self.td / "v31.sqlite3", self.td / "v31.dpapi")
        self.token = "v31-super-secret-csrf-token"
        self.srv = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(self.ctrl, self.token))
        self.port = self.srv.server_port
        self.thread = threading.Thread(target=self.srv.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.srv.shutdown()
        self.srv.server_close()
        self.thread.join(timeout=2.0)
        self.ctrl.memory.close()
        self._td.cleanup()

    def _raw_request(
        self,
        method: str,
        path: str,
        *,
        headers: dict[str, str] | None = None,
        body: bytes = b"",
    ) -> tuple[int, dict]:
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            hdrs = dict(headers or {})
            if "Host" not in hdrs:
                hdrs["Host"] = f"127.0.0.1:{self.port}"
            conn.request(method, path, body=body, headers=hdrs)
            resp = conn.getresponse()
            raw = resp.read().decode("utf-8", "replace")
            try:
                parsed = json.loads(raw)
            except Exception:
                parsed = {"raw": raw}
            return resp.status, parsed
        finally:
            conn.close()

    def _post(self, path: str, payload: dict, *, headers: dict[str, str] | None = None) -> tuple[int, dict]:
        hdrs = {
            "Content-Type": "application/json",
            "X-Microduck-Token": self.token,
            **(headers or {}),
        }
        return self._raw_request("POST", path, headers=hdrs, body=json.dumps(payload).encode("utf-8"))

    def test_host_and_origin_dns_rebinding_guard(self) -> None:
        # Evil Host header rejected on GET and POST
        st_g, body_g = self._raw_request("GET", "/api/status", headers={"Host": "evil.example.com"})
        self.assertEqual(st_g, 403)
        self.assertEqual(body_g["error"], "forbidden_host")

        st_p, body_p = self._post("/api", {"op": "stop"}, headers={"Host": "127.0.0.1:9999"})
        self.assertEqual(st_p, 403)
        self.assertEqual(body_p["error"], "forbidden_host")

        # Evil Origin header rejected on GET and POST
        st_og, body_og = self._raw_request("GET", "/api/status", headers={"Origin": "http://attacker.com"})
        self.assertEqual(st_og, 403)
        self.assertEqual(body_og["error"], "forbidden_origin")

        st_op, body_op = self._post("/api", {"op": "stop"}, headers={"Origin": f"https://127.0.0.1:{self.port}"})
        self.assertEqual(st_op, 403)
        self.assertEqual(body_op["error"], "forbidden_origin")

        # Valid loopback Host + Origin allowed
        st_ok, body_ok = self._raw_request(
            "GET",
            "/api/status",
            headers={"Host": f"localhost:{self.port}", "Origin": f"http://localhost:{self.port}"},
        )
        self.assertEqual(st_ok, 200)
        self.assertIn("operating_level", body_ok)

    def test_constant_time_csrf_enforcement(self) -> None:
        st_missing, body_m = self._raw_request("POST", "/api", headers={"Content-Type": "application/json"}, body=b'{"op":"stop"}')
        self.assertEqual(st_missing, 403)
        self.assertFalse(body_m["ok"])

        st_wrong, body_w = self._post("/api", {"op": "stop"}, headers={"X-Microduck-Token": "wrong-token"})
        self.assertEqual(st_wrong, 403)
        self.assertFalse(body_w["ok"])

        st_ok, body_ok = self._post("/api", {"op": "stop"})
        self.assertEqual(st_ok, 200)
        self.assertTrue(body_ok["ok"])

    def test_server_authoritative_safety_and_no_implicit_emergency_clear(self) -> None:
        # 1. Server is at Level 1 (DIAGNOSTIC): client CANNOT spoof operating_level=4 on skills/execute or sequences/run!
        st1, res1 = self._post(
            "/api/v3/skills/execute",
            {"name": "happy", "operating_level": 4, "connected": True, "posture": "standing"},
        )
        self.assertEqual(st1, 200)
        self.assertFalse(res1["ok"])
        self.assertEqual(res1["reason"], "level_too_low")

        st2, res2 = self._post(
            "/api/v3/sequences/run",
            {"id": "tpl-professor", "operating_level": 3, "connected": True},
        )
        self.assertEqual(st2, 200)
        self.assertFalse(res2["ok"])
        self.assertEqual(res2["error"], "level_too_low")

        # 2. Elevate server legitimately to Level 2:
        #    Robot is currently sitting -> spoofing posture="standing" in HTTP body MUST be ignored (server-authoritative posture)!
        self.ctrl.safety.set_operating_level(OperatingLevel.SEATED_COMPANION)
        _, r_spoof_pose = self._post("/api/v3/skills/execute", {"name": "happy", "posture": "standing"})
        self.assertFalse(r_spoof_pose["ok"])
        self.assertEqual(r_spoof_pose["reason"], "wrong_pose")

        # Now set real robot posture to STANDING, then trigger STOPP
        self.ctrl.transport._posture = Posture.STANDING
        st_stop, res_stop = self._post("/api", {"op": "stop"})
        self.assertEqual(st_stop, 200)
        self.assertTrue(res_stop["ok"])
        self.assertTrue(self.ctrl.arbiter.status()["emergency_latched"])

        # Motion endpoints MUST NOT auto-clear emergency stop!
        _, r_teleop = self._post("/api", {"op": "teleop", "kind": "head", "pitch": 0.1, "yaw": 0.1})
        self.assertFalse(r_teleop["ok"])
        self.assertEqual(r_teleop["reason"], "emergency_stop_active")
        self.assertTrue(self.ctrl.arbiter.status()["emergency_latched"])

        _, r_att = self._post("/api/v3/attention/mode", {"mode": "look_at_me"})
        self.assertFalse(r_att["ok"])
        self.assertEqual(r_att["error"], "emergency_stop_active")
        self.assertTrue(self.ctrl.arbiter.status()["emergency_latched"])

        _, r_skill = self._post("/api/v3/skills/execute", {"name": "happy"})
        self.assertFalse(r_skill["ok"])
        self.assertEqual(r_skill["reason"], "emergency_stop_active")
        self.assertTrue(self.ctrl.arbiter.status()["emergency_latched"])

        _, r_seq = self._post("/api/v3/sequences/run", {"id": "tpl-professor"})
        self.assertFalse(r_seq["ok"])
        self.assertEqual(r_seq["error"], "emergency_stop_active")
        self.assertTrue(self.ctrl.arbiter.status()["emergency_latched"])

        # 3. Deliberate explicit user reset via /api/v3/priority/clear-emergency succeeds!
        st_clr, r_clr = self._post("/api/v3/priority/clear-emergency", {})
        self.assertEqual(st_clr, 200)
        self.assertTrue(r_clr["ok"])
        self.assertFalse(r_clr["emergency_latched"])

        # Now teleop works again
        _, r_teleop_ok = self._post("/api", {"op": "teleop", "kind": "head", "pitch": 0.1, "yaw": 0.0})
        self.assertTrue(r_teleop_ok["ok"])

    def test_top_level_exception_wrapper_handles_malformed_requests(self) -> None:
        # Malformed Content-Length -> HTTP 400 JSON
        s1, b1 = self._raw_request(
            "POST",
            "/api",
            headers={"X-Microduck-Token": self.token, "Content-Length": "not-a-number"},
            body=b"",
        )
        self.assertEqual(s1, 400)
        self.assertFalse(b1["ok"])

        # Bad JSON -> HTTP 400 JSON
        s2, b2 = self._raw_request(
            "POST",
            "/api",
            headers={"X-Microduck-Token": self.token, "Content-Type": "application/json"},
            body=b"{not-valid-json",
        )
        self.assertEqual(s2, 400)
        self.assertFalse(b2["ok"])

        # Non-object JSON -> HTTP 400 JSON
        s3, b3 = self._raw_request(
            "POST",
            "/api",
            headers={"X-Microduck-Token": self.token, "Content-Type": "application/json"},
            body=b"[1, 2, 3]",
        )
        self.assertEqual(s3, 400)
        self.assertFalse(b3["ok"])

        # Invalid InputSource -> HTTP 400 JSON
        s4, b4 = self._post("/api", {"op": "utterance", "text": "Hallo", "source": "bogus_source"})
        self.assertEqual(s4, 400)
        self.assertFalse(b4["ok"])

        # Invalid OperatingLevel -> HTTP 400 JSON
        s5, b5 = self._post("/api", {"op": "set_level", "level": 99})
        self.assertEqual(s5, 400)
        self.assertFalse(b5["ok"])

        # Invalid Base64 on /api/v3/skills/install -> HTTP 400 JSON
        s6, b6 = self._post("/api/v3/skills/install", {"name": "x", "onnx_b64": "%%%NOT_BASE64%%%"})
        self.assertEqual(s6, 400)
        self.assertFalse(b6["ok"])

        # Invalid model_api query param on GET -> HTTP 400 JSON
        s7, b7 = self._raw_request("GET", "/api/v3/skills/catalog?model_api=abc")
        self.assertEqual(s7, 400)
        self.assertFalse(b7["ok"])

        # Server still healthy after all malformed requests!
        s_ok, b_ok = self._raw_request("GET", "/api/status")
        self.assertEqual(s_ok, 200)
        self.assertIn("operating_level", b_ok)

    def test_negation_and_question_guard_blocks_secondary_voice_triggers(self) -> None:
        self.ctrl.safety.set_operating_level(OperatingLevel.SUPERVISED_PLAY, True, True)
        triggered: list[str] = []
        orig_trigger = self.ctrl.trigger_builtin_skill

        def _spy(skill: str):
            triggered.append(skill)
            return orig_trigger(skill)

        with patch.object(self.ctrl, "trigger_builtin_skill", side_effect=_spy), patch(
            "microduck.app.call_unified_model",
            return_value=("Alles klar, ich bleibe ruhig.", {"ok": True, "provider": "local_lan", "model": "llama3.2", "latency_ms": 5.0}),
        ):
            for phrase in (
                "Starte nicht den Laser",
                "Kein Fußball spielen",
                "Was ist ein Laser?",
                "Erkunde nicht das Zimmer",
                "Mach bloß kein Licht an",
                "Was bedeutet Theremin?",
            ):
                res = self.ctrl.handle_utterance(phrase, "user_voice")
                self.assertTrue(res["ok"])
            self.assertEqual(triggered, [])

            # Negative feedback ("nicht mehr machen") still works!
            fb = self.ctrl.handle_utterance("Mach das bitte nicht mehr", "user_voice")
            self.assertTrue(fb["ok"])
            self.assertEqual(fb["gesture"], "head_tilt")

            # Positive imperative command DOES trigger skill
            pos = self.ctrl.handle_utterance("Starte Laser", "user_voice")
            self.assertTrue(pos["ok"])
            self.assertEqual(triggered, ["laser"])

    def test_defaults_conversation_tail_cap_and_language_endpoints(self) -> None:
        # Generic default model profile (no personal nibbler default)
        self.assertEqual(self.ctrl.selected_model_id, "local-ollama")
        self.assertFalse(any("nibbler" in p.id.lower() for p in DEFAULT_MODEL_PROFILES))

        # Conversation tail capped at 40 entries
        with patch(
            "microduck.app.call_unified_model",
            return_value=("Quak!", {"ok": True, "provider": "local_lan", "model": "llama3.2", "latency_ms": 3.0}),
        ):
            for i in range(30):
                self.ctrl.handle_utterance(f"Nachricht {i}", "user_ui")
        self.assertEqual(len(self.ctrl.conversation_tail), 40)

        # GET /api/i18n/<lang> allowlist — >=216 keys with 100% parity across all 5 languages + >=8 help chapters + >=7 troubleshooting items
        seen_keysets: dict[str, set[str]] = {}
        for lang in ("de", "en", "fr", "es", "zh"):
            st, body = self._raw_request("GET", f"/api/i18n/{lang}")
            self.assertEqual(st, 200)
            self.assertTrue(body["ok"])
            self.assertEqual(body["lang"], lang)
            self.assertGreaterEqual(len(body["strings"]), 216, f"Expected >= 216 i18n keys for {lang}")
            seen_keysets[lang] = set(body["strings"].keys())
            self.assertGreaterEqual(len(body["help"]["chapters"]), 8, f"Expected >= 8 help chapters for {lang}")
            self.assertGreaterEqual(len(body["help"]["troubleshooting"]), 7, f"Expected >= 7 troubleshooting items for {lang}")
        for lang in ("en", "fr", "es", "zh"):
            self.assertEqual(seen_keysets[lang], seen_keysets["de"], f"i18n key parity mismatch for {lang}")
        st_bad, body_bad = self._raw_request("GET", "/api/i18n/xx")
        self.assertEqual(st_bad, 400)
        self.assertEqual(body_bad["error"], "unsupported_language")
        st_trav, _ = self._raw_request("GET", "/api/i18n/..%2F..%2Fetc%2Fpasswd")
        self.assertEqual(st_trav, 400)

        # POST /api/language persists to SQLite & reflects in /api/status
        for lang in ("en", "fr", "es", "zh", "de"):
            st_l, body_l = self._post("/api/language", {"lang": lang})
            self.assertEqual(st_l, 200)
            self.assertEqual(body_l["app_language"], lang)
            _, status = self._raw_request("GET", "/api/status")
            self.assertEqual(status["app_language"], lang)
            self.assertEqual(self.ctrl.memory.get_prefs()["app_language"]["value"], lang)

        st_lbad, _ = self._post("/api/language", {"lang": "klingon"})
        self.assertEqual(st_lbad, 400)

    def test_ui_html_xss_hardening_i18n_help_center_and_simulator_link(self) -> None:
        st, body = self._raw_request("GET", "/")
        self.assertEqual(st, 200)
        html = body["raw"]

        st_js, body_js = self._raw_request("GET", "/app.js")
        self.assertEqual(st_js, 200)
        app_js = body_js["raw"]

        # Required v3.1/v4.0 HTML markers: Help Center, Global Toast, Offline & Emergency banners, 5 languages, external /app.js
        for marker in (
            'id="helpCenterDialog"',
            'id="globalToast"',
            'id="serverOfflineBanner"',
            'id="emergencyLatchBanner"',
            'id="btnOpenHelp"',
            'id="helpSearchInput"',
            'data-lang="de"',
            'data-lang="en"',
            'data-lang="fr"',
            'data-lang="es"',
            'data-lang="zh"',
            '<script src="/app.js"',
        ):
            self.assertIn(marker, html, f"Missing UI HTML marker: {marker}")

        # Required JS markers now cleanly served in external strict-CSP /app.js
        for js_marker in (
            'pollen-robotics/microduck-simulator?policy=',
            '/api/v3/priority/clear-emergency',
            'CATALOG_BY_REPO',
        ):
            self.assertIn(js_marker, app_js, f"Missing UI JS marker in /app.js: {js_marker}")

        # Zero DOM XSS inline handler interpolations & zero personal strings in BOTH HTML and /app.js
        for forbidden in (
            "onclick='openSkillDetail(${JSON.stringify",
            "onclick=\"pickDuck('${escHtml",
            "onclick=\"executeV3Skill('${escHtml",
            "onclick=\"deleteDuck('${escHtml",
            "onclick=\"deleteSequence('${escHtml",
            "onclick=\"api({op:'delete_routine',id:'${escHtml",
            "onclick=\"api({op:'delete_object',id:'${escHtml",
            "onclick=\"api({op:'delete_person',id:'${escHtml",
            "qwen4-35b-a3b-nibbler",
            "Lieblingshäferl",
            "Steuerung an Pixel",
        ):
            self.assertNotIn(forbidden, html, f"Forbidden vulnerable/personal pattern found in ui.html: {forbidden}")
            self.assertNotIn(forbidden, app_js, f"Forbidden vulnerable/personal pattern found in static/app.js: {forbidden}")

    def test_ssh_bridge_binary_allowlist(self) -> None:
        # Reject arbitrary host paths, null bytes & path traversal
        for bad in (
            r"C:\Windows\System32\cmd.exe",
            "/etc/passwd",
            "duck-audio-bridge-rs/../windows/microduck/app.py",
            "\x00",
        ):
            ok, _, _ = validate_ssh_bridge_binary_path(bad)
            self.assertFalse(ok, f"Should reject {bad}")

        # HTTP endpoint rejects outside-allowlist binary without calling paramiko
        st, body = self._post(
            "/api",
            {
                "op": "ssh_install_bridge",
                "robot_ip": "192.168.1.50",
                "username": "pi",
                "password": "pw",
                "expected_fingerprint": "SHA256:abc",
                "binary_path": r"C:\Windows\System32\cmd.exe",
            },
        )
        self.assertEqual(st, 200)
        self.assertFalse(body["ok"])
        self.assertEqual(body["reason"], "binary_path_not_allowed")

        # Valid file inside allowlisted dir & <= 10 MiB succeeds; > 10 MiB fails
        with tempfile.TemporaryDirectory() as fake_root_str:
            fake_root = Path(fake_root_str)
            allowed_dir = fake_root / "duck-audio-bridge-rs" / "target"
            allowed_dir.mkdir(parents=True)
            good_bin = allowed_dir / "duck-audio-bridge"
            good_bin.write_bytes(b"\x7fELF" + b"\x00" * 1024)
            ok_g, res_p, err_g = validate_ssh_bridge_binary_path(str(good_bin), project_root=fake_root)
            self.assertTrue(ok_g, err_g)
            self.assertEqual(res_p, good_bin.resolve())

            big_bin = allowed_dir / "too-big.bin"
            big_bin.write_bytes(b"\x00" * (10 * 1024 * 1024 + 1))
            ok_big, _, _ = validate_ssh_bridge_binary_path(str(big_bin), project_root=fake_root)
            self.assertFalse(ok_big)

            outside = fake_root / "outside.bin"
            outside.write_bytes(b"evil")
            ok_out, _, _ = validate_ssh_bridge_binary_path(str(outside), project_root=fake_root)
            self.assertFalse(ok_out)


class V31ProvidersAndRealtimeSecurityTests(unittest.TestCase):
    def test_ssrf_link_local_and_local_lan_public_https_blocked(self) -> None:
        # Link-local / metadata IPs blocked for BOTH local_lan and cloud providers!
        for prov in ("local_lan", "openai", "gemini", "anthropic"):
            for url in (
                "http://169.254.169.254/latest/meta-data/",
                "https://169.254.169.254/v1",
                "https://[fe80::1]/v1",
                "https://[::ffff:169.254.169.254]/v1",
                "https://0.0.0.0/v1",
            ):
                ok, _ = validate_provider_url(prov, url)
                self.assertFalse(ok, f"Should block {prov} -> {url}")

        # local_lan blocks public hosts EVEN OVER https:// and wss://!
        for pub_url in (
            "https://public.example.com/v1",
            "wss://public.example.com/v1",
            "https://8.8.8.8/v1",
            "https://1.1.1.1:11434/v1",
        ):
            ok, _ = validate_provider_url("local_lan", pub_url)
            self.assertFalse(ok, f"local_lan should block public HTTPS: {pub_url}")

        # Private HTTPS / .local still allowed for local_lan
        self.assertTrue(validate_provider_url("local_lan", "https://192.168.1.50:11434/v1")[0])
        self.assertTrue(validate_provider_url("local_lan", "https://ollama.local/v1")[0])

    def test_gemini_model_id_url_encoded_and_response_size_cap_and_redirect_block(self) -> None:
        captured_urls: list[str] = []

        class _FakeResp:
            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

            def read(self, n=-1):
                return json.dumps({"candidates": [{"content": {"parts": [{"text": "Hi"}]}}]}).encode("utf-8")

        def _fake_urlopen(req, timeout=25):
            captured_urls.append(req.full_url)
            return _FakeResp()

        with tempfile.TemporaryDirectory() as td:
            sec = WindowsSecretStore(Path(td) / "s.dpapi")
            sec.set_secret("gemini_api_key", "TEST-GEMINI-KEY-V31-123456")
            cfg = ProviderConfig(provider="gemini", base_url="https://generativelanguage.googleapis.com/v1beta")
            target = ModelSelectionRef(provider="gemini", model_id="../../evil?key=leak")
            with patch("urllib.request.urlopen", side_effect=_fake_urlopen):
                _, meta = call_unified_model(cfg, target, sec, "Sys", [], "Hi", allow_cloud=True)
            self.assertTrue(meta["ok"])
            self.assertIn("%2F", captured_urls[0])
            self.assertIn("%3F", captured_urls[0])
            self.assertNotIn("?key=leak", captured_urls[0])

        # Response size cap (> 4 MiB rejected)
        class _HugeResp:
            def read(self, n=-1):
                return b"x" * (MAX_RESPONSE_BYTES + 1)

        with self.assertRaises(ValueError):
            _read_limited(_HugeResp())

        # Cross-origin redirect handler blocks origin switch
        handler = _SameOriginRedirectHandler()
        orig_req = urllib.request.Request("https://api.openai.com/v1/models", headers={"Authorization": "Bearer secret"})
        with self.assertRaises(urllib.error.HTTPError) as ctx:
            handler.redirect_request(orig_req, None, 302, "Found", {}, "https://evil.attacker.com/steal")
        self.assertEqual(ctx.exception.code, 403)

    def test_realtime_ws_crlf_smuggling_frame_cap_close_order_and_bad_json(self) -> None:
        # CRLF injection strictly rejected
        with self.assertRaises(ValueError):
            openai_realtime_ws_url("gpt-realtime-2.1-mini\r\nX-Evil: 1")
        with self.assertRaises(ValueError):
            openai_realtime_ws_url("gpt-realtime\nHost: evil")

        # Special query characters are percent-encoded
        encoded_url = openai_realtime_ws_url("gpt-realtime?a=1&b=2")
        self.assertIn("%3F", encoded_url)
        self.assertIn("%26", encoded_url)

        # parse_server_message survives invalid JSON cleanly
        bad = parse_server_message("gemini", "{corrupt json")
        self.assertIn("error", bad)

        # close() sends close frame (0x8) BEFORE setting self.closed = True
        ws = object.__new__(SimpleTlsWebSocket)
        ws.closed = False
        ws._send_lock = threading.Lock()
        sent_frames: list[tuple[int, bool]] = []

        class _FakeSock:
            def __init__(self):
                self.closed_called = False

            def sendall(self, data: bytes):
                sent_frames.append((data[0] & 0x0F, ws.closed))

            def close(self):
                self.closed_called = True

        ws.sock = _FakeSock()  # type: ignore
        ws.close()
        self.assertTrue(ws.closed)
        self.assertTrue(ws.sock.closed_called)
        self.assertEqual(sent_frames, [(0x8, False)])  # Close frame sent while closed was still False!

        # recv_text() rejects frames > 4 MiB
        ws2 = object.__new__(SimpleTlsWebSocket)
        ws2.closed = False
        ws2._send_lock = threading.Lock()
        ws2.sock = _FakeSock()  # type: ignore
        # Header: FIN=1, opcode=1, mask=0, len=127 + 8-byte payload length > MAX_WS_PAYLOAD_BYTES
        ws2._rx_leftover = bytes([0x81, 127]) + struct.pack("!Q", MAX_WS_PAYLOAD_BYTES + 10)
        with self.assertRaises(ValueError):
            ws2.recv_text()
        self.assertTrue(ws2.closed)


class V31MemoryAndDpapiResilienceTests(unittest.TestCase):
    def test_sqlite_concurrent_multithread_safety_and_corrupt_json_row_resilience(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            db = Path(td) / "concurrent.sqlite3"
            store = MemoryStore(db)
            errors: list[Exception] = []

            def _worker(idx: int) -> None:
                try:
                    for j in range(15):
                        store.set_pref(f"k-{idx}-{j}", {"idx": idx, "j": j})
                        store.upsert_routine(f"r-{idx}-{j}", f"Trick {idx}-{j}", ["nod"])
                        store.add_memory(f"m-{idx}-{j}", "episodic", f"Mem {idx}-{j}")
                        _ = store.get_prefs()
                        _ = store.list_routines()
                except Exception as exc:
                    errors.append(exc)

            threads = [threading.Thread(target=_worker, args=(i,)) for i in range(6)]
            for t in threads:
                t.start()
            for t in threads:
                t.join(timeout=15.0)
            self.assertEqual(errors, [])

            # Inject single corrupt JSON rows into routines, objects, person_profiles, preferences
            store.upsert_object("obj-good", "Tasse", "tasse", [[0.1, 0.2, 0.9]])
            store.register_person("p-good", "Alice", True, [[1.0, 0.0, 0.0]])
            with store._lock:
                store.conn.execute(
                    "INSERT INTO routines(id, trigger_phrase, actions_json, source, updated_at, deleted) VALUES ('r-bad', 'Bad', '{CORRUPT', 'user', 1.0, 0)"
                )
                store.conn.execute(
                    "INSERT INTO objects(id, label, category, model_version, views_json, source, updated_at, deleted) VALUES ('o-bad', 'BadObj', 'x', 'color-patch-v1', '{CORRUPT', 'user', 1.0, 0)"
                )
                store.conn.execute(
                    "INSERT INTO person_profiles(id, display_name, consent_given, model_version, vectors_json, created_at) VALUES ('p-bad', 'BadPerson', 1, 'color-patch-v1', '{CORRUPT', 1.0)"
                )
                store.conn.execute(
                    "INSERT INTO preferences(key, value_json, updated_at) VALUES ('bad_pref', '{CORRUPT', 1.0)"
                )
                store.conn.commit()

            # All list/get methods gracefully skip corrupt JSON rows instead of crashing!
            self.assertGreaterEqual(len(store.list_routines()), 1)
            self.assertEqual([o["id"] for o in store.list_objects()], ["obj-good"])
            self.assertEqual([p["id"] for p in store.list_persons()], ["p-good"])
            self.assertEqual(len(store.load_consented_person_vectors()), 1)
            prefs = store.get_prefs()
            self.assertNotIn("bad_pref", prefs)
            self.assertIn("k-0-0", prefs)
            store.close()

    def test_corrupt_sqlite_db_quarantined_and_recreated(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            db = Path(td) / "broken.sqlite3"
            db.write_bytes(b"NOT A VALID SQLITE DATABASE AT ALL 1234567890" * 50)
            store = MemoryStore(db)
            self.assertIsNotNone(store.quarantined_corrupt_path)
            assert store.quarantined_corrupt_path is not None
            self.assertTrue(store.quarantined_corrupt_path.is_file())
            self.assertIn(".corrupt.", store.quarantined_corrupt_path.name)
            store.set_pref("healthy", True)
            self.assertTrue(store.get_prefs()["healthy"]["value"])
            store.close()

    def test_apply_import_validates_provider_urls_and_strips_secrets(self) -> None:
        store = MemoryStore(":memory:")
        malicious_payload = {
            "schema_version": 1,
            "routines": [],
            "objects": [],
            "preferences": {
                "openai_api_key": {"value": "sk-stolen-123", "updated_at": 999.0},
                "robot_setup_code": {"value": "md1:duck:aaaa", "updated_at": 999.0},
                "provider_configs_v2": {
                    "value": {
                        "local_lan": {"provider": "local_lan", "base_url": "http://169.254.169.254/v1", "api_key": "leak"},
                        "openai": {"provider": "openai", "base_url": "http://insecure.example.com/v1"},
                        "gemini": {"provider": "gemini", "base_url": "https://generativelanguage.googleapis.com/v1beta"},
                    },
                    "updated_at": 999.0,
                },
                "app_language": {"value": "en", "updated_at": 999.0},
            },
        }
        blob = encrypt_bundle(malicious_payload, "pass12345")
        res = store.apply_import(blob, "pass12345")
        self.assertIn("openai_api_key", res["rejected_preferences"])
        self.assertIn("robot_setup_code", res["rejected_preferences"])
        prefs = store.get_prefs()
        self.assertNotIn("openai_api_key", prefs)
        self.assertNotIn("robot_setup_code", prefs)
        self.assertEqual(prefs["app_language"]["value"], "en")
        cfgs = prefs["provider_configs_v2"]["value"]
        self.assertNotIn("local_lan", cfgs)
        self.assertNotIn("openai", cfgs)
        self.assertIn("gemini", cfgs)
        store.close()

    def test_dpapi_atomic_write_and_corrupt_quarantine(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            sec_path = Path(td) / "secrets.dpapi"
            sec_path.write_bytes(b"!!!CORRUPTED-NON-DPAPI-DATA!!!")
            store = WindowsSecretStore(sec_path)
            # Reading corrupt vault returns None without crashing
            self.assertIsNone(store.get_secret("openai_api_key"))
            # Writing quarantines the corrupt file instead of silently destroying it!
            store.set_secret("openai_api_key", "sk-test-fresh-9876543210")
            self.assertIsNotNone(store.last_quarantined_path)
            assert store.last_quarantined_path is not None
            self.assertTrue(store.last_quarantined_path.is_file())
            self.assertEqual(store.last_quarantined_path.read_bytes(), b"!!!CORRUPTED-NON-DPAPI-DATA!!!")
            self.assertEqual(store.get_secret("openai_api_key"), "sk-test-fresh-9876543210")
            # No leftover .tmp files
            self.assertEqual(list(Path(td).glob("*.tmp")), [])


class V31ProtocolHardeningTests(unittest.TestCase):
    def test_noise_setup_code_repr_redacted_and_accepted_false_rpc_handling(self) -> None:
        hex64 = "deadbeef01234567" * 4
        parsed = PollenSetupCodeParser.parse(f"md1:duck-sec:{hex64}")
        assert parsed is not None
        r = repr(parsed)
        self.assertIn("duck-sec", r)
        self.assertNotIn(hex64, r)
        self.assertNotIn("deadbeef", r)
        self.assertIn("<redacted>", r)

        # Loopback Noise server returning {"accepted": False, "reason": "motors_disabled"}
        def _serve_reject(srv: socket.socket) -> None:
            conn, _ = srv.accept()
            with conn:
                sess = NoiseNNpsk0Session.robot_handshake(conn, parsed.psk, parsed.robot_id)
                raw = sess.open(NoiseNNpsk0Session.read_record(conn)).decode("utf-8")
                req = json.loads(raw.strip())
                reply = (
                    json.dumps(
                        {"jsonrpc": "2.0", "id": req["id"], "result": {"accepted": False, "reason": "motors_disabled"}}
                    )
                    + "\n"
                ).encode("utf-8")
                sess.send_encrypted(conn, reply)

        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as srv:
            srv.bind(("127.0.0.1", 0))
            srv.listen(1)
            port = srv.getsockname()[1]
            t = threading.Thread(target=_serve_reject, args=(srv,), daemon=True)
            t.start()
            res = send_noise_rpc("127.0.0.1", parsed, "robot.do", {"skill": "happy"}, port=port, timeout=3.0)
            t.join(timeout=2.0)

        self.assertFalse(res["ok"])
        self.assertIs(res.get("accepted"), False)
        self.assertEqual(res["error"], "motors_disabled")

    def test_nan_float_rejection_flashlight_param_and_accepted_false_in_settings_and_skills(self) -> None:
        mem = MemoryStore(":memory:")
        store = SavedDuckStore(mem)
        mgr = RobotSettingsManager(store)
        arb = ControlPriorityArbiter()
        val = SkillSecurityValidator()
        sm = SkillManager(store, val, arb)

        # NaN / Inf float rejected in RobotSettingsManager & robotctl command generator
        self.assertFalse(mgr.set_setting(None, "follow.person_stop_m", float("nan"))["ok"])
        self.assertFalse(mgr.set_setting(None, "follow.person_stop_m", float("inf"))["ok"])
        with self.assertRaises(ValueError):
            generate_robotctl_set_command("follow.person_stop_m", float("nan"))

        # robot.flashlight unified to {"on": bool}
        seen_params: list[tuple[str, dict]] = []

        def _capture_rpc(method: str, params=None):
            seen_params.append((method, dict(params or {})))
            if method == "robot.flashlight":
                return {"ok": True, "result": {"on": bool((params or {}).get("on"))}}
            return {"ok": True, "result": {}}

        fl = mgr.set_setting(None, "robot.flashlight", True, rpc_caller=_capture_rpc)
        self.assertTrue(fl["ok"])
        self.assertEqual(seen_params[0], ("robot.flashlight", {"on": True}))

        # accepted: False RPC refusal handled cleanly in set_setting and execute_skill
        def _reject_rpc(method: str, params=None):
            if method == "robot.skills":
                return OfflineCapabilityAdapter().call(method, params)
            return {"ok": True, "result": {"accepted": False, "reason": "busy_on_robot"}}

        s_rej = mgr.set_setting(None, "robot.volume", 50, rpc_caller=_reject_rpc)
        self.assertFalse(s_rej["ok"])
        self.assertIs(s_rej.get("accepted"), False)

        sk_rej = sm.execute_skill(
            None,
            "happy",
            connected=True,
            posture="standing",
            operating_level=2,
            rpc_caller=_reject_rpc,
        )
        self.assertFalse(sk_rej["ok"])
        self.assertIs(sk_rej.get("accepted"), False)
        self.assertEqual(sk_rej["error"], "busy_on_robot")

        # pad.bind unified to {"button": key, "skill": skill}
        pad_calls: list[dict] = []
        adapter = OfflineCapabilityAdapter()

        def _pad_spy(method: str, params=None):
            if method == "pad.bind":
                pad_calls.append(dict(params or {}))
            return adapter.call(method, params)

        cm = ControllerConfigManager(store)
        b_res = cm.bind_key(None, "x", "happy", rpc_caller=_pad_spy)
        self.assertTrue(b_res["ok"])
        self.assertEqual(pad_calls[-1], {"button": "x", "skill": "happy"})

        # Step 3 of install_skill strictly rejects forbidden / path-traversal files!
        bad_install = sm.install_skill(
            None,
            {
                "skill_name": "evil_skill",
                "repo_id": "attacker/evil",
                "is_official": False,
                "files": ["policy.onnx", "../escape.sh", "payload.py"],
            },
            community_approved=True,
            rpc_caller=adapter.call,
        )
        self.assertFalse(bad_install["ok"])
        self.assertEqual(bad_install["error"], "forbidden_files_detected")

        # HF repo_id / sha regex validation
        cat = HuggingFaceSkillCatalog()
        self.assertFalse(cat.fetch_model_detail("../evil/repo", online=True)["ok"])
        self.assertFalse(cat.fetch_model_detail("user/repo?inject=1", online=True)["ok"])
        bad_prev = resolve_preview_media(["media/preview.mp4"], repo_id="../evil/repo", sha="main")
        self.assertIsNone(bad_prev["url"])
        bad_sha = resolve_preview_media(["media/preview.mp4"], repo_id="pollen-robotics/test", sha="../../etc")
        self.assertIsNone(bad_sha["url"])
        mem.close()

    def test_sequence_per_step_abort_on_stop_and_attention_finite_and_level_checks(self) -> None:
        mem = MemoryStore(":memory:")
        store = SavedDuckStore(mem)
        arb = ControlPriorityArbiter()
        vs = VisualSequenceStore(store)
        adapter = OfflineCapabilityAdapter()

        # Sequence aborts immediately on STOPP after step 1 (never runs step 2 or 3!)
        saved = vs.save_sequence(
            None,
            "StopTest",
            [
                {"action": "head_tilt", "duration_s": 0.4},
                {"action": "nod", "duration_s": 0.4},
                {"action": "quack", "duration_s": 0.4},
            ],
            repeats=1,
        )
        self.assertTrue(saved["ok"])
        step_calls: list[str] = []

        def _rpc_then_stop(method: str, params=None):
            step_calls.append(method)
            if len(step_calls) == 1:
                arb.trigger_emergency_stop("STOPP during sequence")
            return adapter.call(method, params)

        ran = vs.run_sequence(
            None,
            saved["sequence"]["id"],
            connected=True,
            operating_level=2,
            arbiter=arb,
            rpc_caller=_rpc_then_stop,
            step_sleep_fn=lambda _s: None,
        )
        self.assertFalse(ran["ok"])
        self.assertTrue(ran["cancelled"])
        self.assertEqual(len(ran["executed_steps"]), 1)
        self.assertEqual(len(step_calls), 1)
        arb.clear_emergency()

        # Attention tracker: NaN rejected & OperatingLevel enforced for FOLLOW_ME
        gaze = SmoothFaceGazeController(arb)
        with self.assertRaises(ValueError):
            gaze.params.update({"max_angular_speed": float("nan")})
        with self.assertRaises(ValueError):
            gaze.step([], dt=float("nan"))

        # FOLLOW_ME blocked at level 1, walk blocked at level 2, allowed at level 3
        self.assertFalse(gaze.set_mode(AttentionMode.FOLLOW_ME, operating_level=OperatingLevel.DIAGNOSTIC)["ok"])
        self.assertFalse(
            gaze.set_mode(AttentionMode.FOLLOW_ME, walk_enabled=True, walk_confirmed=True, operating_level=OperatingLevel.SEATED_COMPANION)["ok"]
        )
        self.assertTrue(
            gaze.set_mode(AttentionMode.FOLLOW_ME, walk_enabled=True, walk_confirmed=True, operating_level=OperatingLevel.SUPERVISED_PLAY)["ok"]
        )

        # Non-finite detection coordinates ignored safely (head stays finite)
        st = gaze.step([{"track_id": "nan", "kind": "person", "cx": float("nan"), "cy": 0.5, "w": 0.2, "h": 0.2}], dt=0.1, now=1.0)
        self.assertTrue(math.isfinite(st["head"]["head_yaw"]))

        # parse_native_follow_state handles NaN cleanly
        nf = parse_native_follow_state({"follow": {"seen": True, "target_m": float("nan"), "stop_m": 0.35}})
        self.assertIsNone(nf["target_m"])
        mem.close()

    def test_ssh_exec_checked_reads_chunked_output_without_truncation_and_enforces_deadline(self) -> None:
        chunks = [b"A" * 50000, b"B" * 50000, b"END"]

        class _ChunkedChan:
            def __init__(self):
                self._chunks = list(chunks)
                self._stderr = [b"warn1\n", b"warn2\n"]
                self.closed = False

            def settimeout(self, t):
                pass

            def exec_command(self, cmd):
                pass

            def recv_ready(self):
                return bool(self._chunks)

            def recv(self, n):
                return self._chunks.pop(0) if self._chunks else b""

            def recv_stderr_ready(self):
                return bool(self._stderr)

            def recv_stderr(self, n):
                return self._stderr.pop(0) if self._stderr else b""

            def exit_status_ready(self):
                return not self._chunks and not self._stderr

            def recv_exit_status(self):
                return 0

            def close(self):
                self.closed = True

        class _FakeTransport:
            def __init__(self, chan):
                self._chan = chan

            def open_session(self, timeout=20.0):
                return self._chan

        chan = _ChunkedChan()
        rc, out, err = _exec_checked(_FakeTransport(chan), "echo big", timeout=5.0)
        self.assertEqual(rc, 0)
        self.assertEqual(len(out), 100003)
        self.assertTrue(out.endswith("END"))
        self.assertEqual(err, "warn1\nwarn2")
        self.assertTrue(chan.closed)

        # Hanging channel hits wall-clock deadline and raises TimeoutError
        class _HangingChan(_ChunkedChan):
            def recv_ready(self):
                return False

            def recv_stderr_ready(self):
                return False

            def exit_status_ready(self):
                return False

        hchan = _HangingChan()
        with self.assertRaises(TimeoutError):
            _exec_checked(_FakeTransport(hchan), "sleep 999", timeout=0.5)
        self.assertTrue(hchan.closed)


if __name__ == "__main__":
    unittest.main(verbosity=2)
