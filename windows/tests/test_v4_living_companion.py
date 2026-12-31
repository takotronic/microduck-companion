"""Comprehensive v4.0 Living Companion, Strict CSP, Unified Settings & Offline Vision tests."""
from __future__ import annotations

import base64
import http.client
from http.server import ThreadingHTTPServer
import io
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import unittest

ROOT = Path(__file__).resolve().parent.parent.parent
sys.path.insert(0, str(ROOT / "windows"))

from PIL import Image

from microduck.app import APP_JS, STRICT_CSP, UI_HTML, MicroduckController, make_handler
from microduck.living_companion import (
    BAMBU_A1_PLAY_TOKENS,
    FORBIDDEN_WALK_COMMANDS,
    NON_THERAPEUTIC_DISCLAIMER,
    SAFE_PROACTIVE_GESTURES,
    ProactivePetEngine,
    ReconnectPhase,
    ReconnectSupervisor,
    SpeechPlayEngine,
    VisualObjectMatcher,
    WakeWordMatcher,
)
from microduck.memory import MemoryStore, UnifiedTrick
from microduck.robot_capabilities import ControlPriority, ControlPriorityArbiter, SavedDuckStore
from microduck.safety import OperatingLevel
from microduck.skill_hub import VisualSequenceStore


class V4StrictCspAndUnifiedUiTests(unittest.TestCase):
    def setUp(self) -> None:
        self._td = tempfile.TemporaryDirectory()
        self.td = Path(self._td.name)
        self.ctrl = MicroduckController(self.td / "v4.sqlite3", self.td / "v4.dpapi")
        self.token = "v4-strict-csp-csrf-token-987654"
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
    ) -> tuple[int, dict[str, str], bytes]:
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            hdrs = dict(headers or {})
            if "Host" not in hdrs:
                hdrs["Host"] = f"127.0.0.1:{self.port}"
            conn.request(method, path, body=body, headers=hdrs)
            resp = conn.getresponse()
            raw = resp.read()
            resp_headers = {k.lower(): v for k, v in resp.getheaders()}
            return resp.status, resp_headers, raw
        finally:
            conn.close()

    def _post_json(self, path: str, payload: dict) -> tuple[int, dict]:
        st, _, raw = self._raw_request(
            "POST",
            path,
            headers={"Content-Type": "application/json", "X-Microduck-Token": self.token},
            body=json.dumps(payload).encode("utf-8"),
        )
        return st, json.loads(raw.decode("utf-8"))

    def test_strict_csp_header_zero_inline_js_and_external_app_js(self) -> None:
        st, hdrs, raw_html = self._raw_request("GET", "/")
        self.assertEqual(st, 200)
        html = raw_html.decode("utf-8")

        # 1. Verify strict CSP header: script-src 'self' with ZERO 'unsafe-inline' in script-src!
        csp = hdrs.get("content-security-policy", "")
        self.assertEqual(csp, STRICT_CSP)
        self.assertIn("script-src 'self'", csp)
        self.assertIn("object-src 'none'", csp)
        self.assertIn("frame-ancestors 'none'", csp)
        script_src_match = re.search(r"script-src\s+([^;]+)", csp)
        self.assertIsNotNone(script_src_match)
        assert script_src_match is not None
        self.assertNotIn("unsafe-inline", script_src_match.group(1))
        self.assertNotIn("unsafe-eval", script_src_match.group(1))

        # 2. CSRF token passed cleanly via <meta name="microduck-csrf" content="...">
        self.assertIn(f'<meta name="microduck-csrf" content="{self.token}">', html)

        # 3. Zero inline <script> tags and zero inline on*= event attributes in ui.html!
        ui_src = UI_HTML.read_text(encoding="utf-8")
        script_tags = re.findall(r"<script\b([^>]*)>(.*?)</script>", ui_src, flags=re.I | re.S)
        self.assertEqual(len(script_tags), 1, "Expected exactly one external <script src='/app.js'> tag")
        attrs, inner = script_tags[0]
        self.assertIn('src="/app.js"', attrs)
        self.assertEqual(inner.strip(), "", "Inline script content MUST be empty!")

        # Zero inline on*= HTML event handler attributes (onclick=, onchange=, oninput=, etc.)
        inline_handlers = re.findall(r"\bon[a-z]+\s*=", ui_src, flags=re.I)
        self.assertEqual(inline_handlers, [], f"Found forbidden inline event handlers in ui.html: {inline_handlers}")

        # 4. Unified settings merged (no duplicate werkstattDialog modal), v4.0 cards present
        self.assertNotIn('id="werkstattDialog"', ui_src)
        for marker in (
            'id="livingCompanionCard"',
            'id="chkProactivePet"',
            'id="pillReconnect"',
            'id="seqVoiceTrigger"',
            'id="seqPadButton"',
            'id="speechPlayCard"',
            'id="speechPlayDisclaimer"',
            'id="episodicMemoryCard"',
            'id="visualObjectCard"',
            'id="settingsPane-v3_connect"',
            'id="settingsPane-v3_providers"',
            'id="settingsPane-v3_safety"',
            'id="settingsPane-v3_diag"',
        ):
            self.assertIn(marker, ui_src, f"Missing v4.0 unified UI marker: {marker}")

        # 5. GET /app.js serves valid JS with strict Content-Type & Cache-Control: no-store
        st_js, hdrs_js, raw_js = self._raw_request("GET", "/app.js")
        self.assertEqual(st_js, 200)
        self.assertEqual(hdrs_js.get("content-type"), "application/javascript; charset=utf-8")
        self.assertEqual(hdrs_js.get("cache-control"), "no-store")
        js_text = raw_js.decode("utf-8")
        self.assertIn('meta[name="microduck-csrf"]', js_text)
        self.assertIn("/api/v4/companion", js_text)

        # 6. Node.js syntax check (`node --check`) on static/app.js!
        node_bin = shutil.which("node")
        self.assertIsNotNone(node_bin, "Node.js expected in test environment for JS syntax check")
        proc = subprocess.run([str(node_bin), "--check", str(APP_JS)], capture_output=True, text=True, timeout=10)
        self.assertEqual(proc.returncode, 0, f"node --check failed on static/app.js:\n{proc.stderr}")

    def test_v4_http_api_endpoints_and_csrf_guard(self) -> None:
        # GET /api/v4/companion
        st_c, _, raw_c = self._raw_request("GET", "/api/v4/companion")
        self.assertEqual(st_c, 200)
        comp = json.loads(raw_c.decode("utf-8"))
        self.assertTrue(comp["ok"])
        self.assertIn("reconnect", comp)
        self.assertIn("proactive", comp)
        self.assertIn("episodes", comp)
        self.assertIn("visual_objects", comp)
        self.assertIn("speech_play", comp)
        self.assertEqual(len(comp["bambu_tokens"]), 4)

        # POST without CSRF token rejected with 403
        st_no_csrf, _, _ = self._raw_request(
            "POST",
            "/api/v4/proactive/toggle",
            headers={"Content-Type": "application/json"},
            body=b'{"enabled": false}',
        )
        self.assertEqual(st_no_csrf, 403)

        # POST /api/v4/proactive/toggle & /tick
        st_t, r_t = self._post_json("/api/v4/proactive/toggle", {"enabled": False})
        self.assertEqual(st_t, 200)
        self.assertFalse(r_t["proactive"]["enabled"])

        st_tk0, r_tk0 = self._post_json("/api/v4/proactive/tick", {"hour_24": 14, "scene_novelty": 0.9, "person_present": True})
        self.assertEqual(st_tk0, 200)
        self.assertEqual(r_tk0["decision"]["mode"], "stay_silent")
        self.assertEqual(r_tk0["decision"]["reason"], "disabled")

        self._post_json("/api/v4/proactive/toggle", {"enabled": True})
        self.ctrl.safety.set_operating_level(OperatingLevel.SEATED_COMPANION)
        self.ctrl.mic_enabled = True
        st_tk1, r_tk1 = self._post_json("/api/v4/proactive/tick", {"now": 500.0, "hour_24": 14, "scene_novelty": 0.85, "person_present": True})
        self.assertEqual(st_tk1, 200)
        self.assertEqual(r_tk1["decision"]["mode"], "speak_and_gesture")
        self.assertFalse(r_tk1["decision"]["walk_command"])

        # POST /api/v4/episodes/add & /delete
        st_ep, r_ep = self._post_json(
            "/api/v4/episodes/add",
            {"summary": "Wir haben mit dem roten Würfel gespielt", "person_name": "Max", "object_label": "Roter Würfel", "mood": "Verspielt"},
        )
        self.assertEqual(st_ep, 200)
        self.assertTrue(r_ep["ok"])
        ep_id = r_ep["episode"]["id"]
        self.assertEqual(len(r_ep["episodes"]), 1)

        st_del, r_del = self._post_json("/api/v4/episodes/delete", {"id": ep_id})
        self.assertEqual(st_del, 200)
        self.assertTrue(r_del["ok"])
        self.assertEqual(len(r_del["episodes"]), 0)

        # POST /api/v4/objects/recognize-color (enroll + match + Bambu Lab A1 token)
        st_obj1, r_obj1 = self._post_json(
            "/api/v4/objects/recognize-color",
            {"color_preset": "red_cube", "save_label": "Mein roter Spielwürfel"},
        )
        self.assertEqual(st_obj1, 200)
        self.assertTrue(r_obj1["ok"])
        self.assertEqual(r_obj1["descriptor_dim"], 96)
        self.assertTrue(r_obj1["bambu_toy"]["detected"])
        self.assertEqual(r_obj1["bambu_toy"]["token_id"], "red_cube")
        self.assertTrue(r_obj1["object_match"]["matched"])
        self.assertEqual(r_obj1["object_match"]["label"], "Mein roter Spielwürfel")

        # POST /api/v4/reconnect/config
        st_rc, r_rc = self._post_json("/api/v4/reconnect/config", {"auto_reconnect": False})
        self.assertEqual(st_rc, 200)
        self.assertFalse(r_rc["reconnect"]["auto_reconnect"])

        # POST /api/v4/speech-play/start & /next
        st_sp1, r_sp1 = self._post_json("/api/v4/speech-play/start", {"activity": "memory_3d", "lang": "de"})
        self.assertEqual(st_sp1, 200)
        self.assertTrue(r_sp1["ok"])
        self.assertEqual(r_sp1["activity"], "memory_3d")
        self.assertIn("kein Medizinprodukt", r_sp1["disclaimer"])

        st_sp2, r_sp2 = self._post_json("/api/v4/speech-play/next", {"lang": "en"})
        self.assertEqual(st_sp2, 200)
        self.assertTrue(r_sp2["ok"])
        self.assertEqual(r_sp2["prompt_index"], 1)
        self.assertNotEqual(r_sp1["prompt"], r_sp2["prompt"])

        # Unified Trick Builder: /api/v3/sequences/save with voice_trigger & pad_button
        st_seq, r_seq = self._post_json(
            "/api/v3/sequences/save",
            {
                "name": "WinkeTrick",
                "steps": [{"action": "head_tilt", "duration_s": 0.8}, {"action": "quack", "duration_s": 0.6}],
                "repeats": 1,
                "voice_trigger": "hallo welt trick",
                "pad_button": "x",
            },
        )
        self.assertEqual(st_seq, 200)
        self.assertTrue(r_seq["ok"])
        self.assertEqual(r_seq["sequence"]["voice_trigger"], "hallo welt trick")
        self.assertEqual(r_seq["sequence"]["pad_button"], "x")


class V4ReconnectAndWakeWordTests(unittest.TestCase):
    def test_reconnect_supervisor_exponential_backoff_phases_and_zero_motion_replay(self) -> None:
        canceled: list[str] = []
        sup = ReconnectSupervisor(auto_reconnect=True, on_cancel_motion=canceled.append)

        self.assertEqual(sup.phase, ReconnectPhase.IDLE)
        sup.begin_connect()
        self.assertEqual(sup.phase, ReconnectPhase.CONNECTING)
        sup.on_connected()
        self.assertEqual(sup.phase, ReconnectPhase.CONNECTED)

        # Track in-flight motion commands before disconnect
        sup.track_in_flight_motion({"method": "robot.head", "yaw": 0.3})
        sup.track_in_flight_motion({"method": "robot.do", "skill": "nod"})

        # Disconnect triggers on_cancel_motion, drops queued motion, and starts 1s backoff
        s1 = sup.on_disconnect("socket_reset")
        self.assertEqual(canceled, ["socket_reset"])
        self.assertEqual(s1["phase"], "reconnecting")
        self.assertEqual(s1["next_delay_s"], 1.0)
        self.assertEqual(s1["dropped_motion_count"], 2)
        self.assertEqual(s1["pending_motion_count"], 0)
        self.assertEqual(s1["replayed_commands"], 0)

        # Verify exponential backoff: 1 -> 2 -> 4 -> 8 -> 16 -> 30 -> 30
        delays = [s1["next_delay_s"]]
        for _ in range(6):
            delays.append(sup.on_reconnect_failed("timeout")["next_delay_s"])
        self.assertEqual(delays, [1.0, 2.0, 4.0, 8.0, 16.0, 30.0, 30.0])

        # Reconnect succeeds -> attempt resets, NEVER replays dropped commands
        s_ok = sup.on_connected()
        self.assertEqual(s_ok["phase"], "connected")
        self.assertEqual(s_ok["attempt"], 0)
        self.assertEqual(s_ok["next_delay_s"], 0.0)
        self.assertEqual(s_ok["replayed_commands"], 0)

        # Auto-reconnect disabled -> goes directly to OFFLINE
        sup.set_auto_reconnect(False)
        s_off = sup.on_disconnect("wifi_lost")
        self.assertEqual(s_off["phase"], "offline")
        self.assertEqual(s_off["next_delay_s"], 0.0)
        self.assertEqual(len(canceled), 2)

    def test_wake_word_matcher_5_languages_and_trailing_command_extraction(self) -> None:
        matcher = WakeWordMatcher()
        cases = [
            ("Hey Ente, schau mich an!", "de", "schau mich an!"),
            ("Hey duck, tell me a joke", "en", "tell me a joke"),
            ("Salut canard, regarde ici", "fr", "regarde ici"),
            ("Hola pato, saluda por favor", "es", "saluda por favor"),
            ("嘿小鸭，看看这个方块", "zh", "看看这个方块"),
        ]
        for utterance, expected_lang, expected_cmd in cases:
            with self.subTest(lang=expected_lang, utterance=utterance):
                m = matcher.match(utterance, preferred_lang=expected_lang)
                self.assertTrue(m.matched)
                self.assertEqual(m.language, expected_lang)
                self.assertEqual(m.command, expected_cmd)

        # Non-wake-word utterance must NOT match
        no_match = matcher.match("Das Wetter ist heute schön", preferred_lang="de")
        self.assertFalse(no_match.matched)
        self.assertIsNone(no_match.wake_word)


class V4ProactivePetEngineTests(unittest.TestCase):
    def test_proactive_restraint_cooldowns_quiet_hours_stopp_and_no_walking(self) -> None:
        arb = ControlPriorityArbiter(manual_lock_s=2.5)
        eng = ProactivePetEngine(arb, enabled=True, quiet_start_hour=22, quiet_end_hour=7, speech_cooldown_s=45.0, gesture_cooldown_s=18.0)

        # 1. Quiet hours (22:00 - 07:00) strictly silent
        for hr in (22, 23, 0, 3, 6):
            d = eng.tick(now=100.0, hour_24=hr, scene_novelty=0.9, person_present=True)
            self.assertEqual(d["mode"], "stay_silent")
            self.assertEqual(d["reason"], "quiet_hours")
            self.assertFalse(d["walk_command"])

        # 2. Active conversation suppresses proactive behavior immediately
        d_conv = eng.tick(now=100.0, hour_24=14, scene_novelty=0.9, person_present=True, conversation_active=True)
        self.assertEqual(d_conv["mode"], "stay_silent")
        self.assertEqual(d_conv["reason"], "conversation_active")

        # 3. High novelty outside quiet hours emits speech + safe gesture (NEVER walking)
        d1 = eng.tick(now=200.0, hour_24=14, scene_novelty=0.8, person_present=True)
        self.assertEqual(d1["mode"], "speak_and_gesture")
        self.assertIn(d1["gesture"], SAFE_PROACTIVE_GESTURES)
        self.assertNotIn(d1["gesture"], FORBIDDEN_WALK_COMMANDS)
        self.assertFalse(d1["walk_command"])

        # 4. Within 18s gesture cooldown -> strictly silent!
        d2 = eng.tick(now=210.0, hour_24=14, scene_novelty=0.85, person_present=True)
        self.assertEqual(d2["mode"], "stay_silent")
        self.assertEqual(d2["reason"], "cooldown_active")

        # 5. Between 18s and 45s -> silent gesture ONLY (speech still cooling down!)
        d3 = eng.tick(now=225.0, hour_24=14, scene_novelty=0.85, person_present=True)
        self.assertEqual(d3["mode"], "body_language_only")
        self.assertIsNone(d3["utterance"])
        self.assertIn(d3["gesture"], SAFE_PROACTIVE_GESTURES)
        self.assertFalse(d3["walk_command"])

        # 6. After 45s speech cooldown -> speech allowed again
        d4 = eng.tick(now=250.0, hour_24=14, scene_novelty=0.85, person_present=True)
        self.assertEqual(d4["mode"], "speak_and_gesture")
        self.assertIsNotNone(d4["utterance"])

        # 7. Yields IMMEDIATELY to STOPP, Manual lock, Active Skill, and Tracking!
        arb.trigger_emergency_stop("STOPP", now=300.0)
        d_stop = eng.tick(now=301.0, hour_24=14, scene_novelty=0.95, person_present=True)
        self.assertEqual(d_stop["mode"], "stay_silent")
        self.assertEqual(d_stop["reason"], "emergency_stop_active")
        arb.clear_emergency(now=302.0)

        arb.notify_manual_input("joystick", now=310.0)
        d_man = eng.tick(now=311.0, hour_24=14, scene_novelty=0.95, person_present=True)
        self.assertEqual(d_man["mode"], "stay_silent")
        self.assertEqual(d_man["reason"], "arbiter_preempted")

        arb.request_control(ControlPriority.TRACKING, "look_at_me", now=320.0)
        d_trk = eng.tick(now=321.0, hour_24=14, scene_novelty=0.95, person_present=True)
        self.assertEqual(d_trk["mode"], "stay_silent")
        self.assertEqual(d_trk["reason"], "arbiter_preempted")
        arb.release(ControlPriority.TRACKING, now=322.0)


class V4EpisodicMemoryAndUnifiedTrickTests(unittest.TestCase):
    def test_episodic_memory_persistence_anti_hallucination_and_thread_safety(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            db = Path(td) / "ep.sqlite3"
            m1 = MemoryStore(db)
            # Empty episodic context still contains explicit anti-hallucination rule
            ctx_empty = m1.build_verified_episodic_context()
            self.assertIn("Erfinde NIEMALS gemeinsame Erlebnisse", ctx_empty)

            ep = m1.add_episode(
                "Zusammen den blauen Becher gesucht",
                person_name="Lena",
                object_label="Blauer Becher",
                mood="Neugierig",
                importance=0.85,
            )
            recalled = m1.record_episode_recall(ep["id"])
            assert recalled is not None
            self.assertEqual(recalled["recall_count"], 1)

            # Upsert 96-D visual object vector
            vec = [round(i / 96.0, 4) for i in range(96)]
            m1.upsert_object_visual_vector("vis-blue-cup", "Blauer Becher", vec)
            m1.close()

            # Re-open from disk -> 100% persisted!
            m2 = MemoryStore(db)
            eps = m2.list_episodes()
            self.assertEqual(len(eps), 1)
            self.assertEqual(eps[0]["summary"], "Zusammen den blauen Becher gesucht")
            self.assertEqual(eps[0]["recall_count"], 1)

            ctx = m2.build_verified_episodic_context()
            self.assertIn("Erfinde NIEMALS gemeinsame Erlebnisse", ctx)
            self.assertIn("Zusammen den blauen Becher gesucht", ctx)
            self.assertIn("Lena", ctx)

            vis_list = m2.list_object_visual_vectors()
            self.assertEqual(len(vis_list), 1)
            self.assertEqual(vis_list[0]["dim"], 96)

            # Multithreaded stress check under self._lock
            errs: list[Exception] = []

            def _worker(tid: int) -> None:
                try:
                    for j in range(10):
                        e = m2.add_episode(f"Thread {tid} Erlebnis {j}", person_name=f"P{tid}")
                        m2.record_episode_recall(e["id"])
                        _ = m2.list_episodes(limit=10)
                        _ = m2.build_verified_episodic_context(limit=3)
                except Exception as exc:
                    errs.append(exc)

            threads = [threading.Thread(target=_worker, args=(i,)) for i in range(5)]
            for t in threads:
                t.start()
            for t in threads:
                t.join(timeout=15.0)
            self.assertEqual(errs, [])
            self.assertTrue(m2.delete_episode(ep["id"]))
            m2.close()

    def test_visual_sequence_voice_trigger_and_pad_button_guards(self) -> None:
        mem = MemoryStore(":memory:")
        ducks = SavedDuckStore(mem)
        vs = VisualSequenceStore(ducks)

        # Reject protected safety word as voice_trigger
        bad_voice = vs.save_sequence(None, "BadVoice", [{"action": "nod", "duration_s": 0.6}], 1, voice_trigger="Stopp jetzt")
        self.assertFalse(bad_voice["ok"])

        # Reject protected safety pad key
        bad_pad = vs.save_sequence(None, "BadPad", [{"action": "nod", "duration_s": 0.6}], 1, pad_button="start")
        self.assertFalse(bad_pad["ok"])

        # Valid UnifiedTrick metadata persists & matches by voice_trigger
        good = vs.save_sequence(
            None,
            "EntenTanz",
            [{"action": "head_tilt", "duration_s": 0.7}, {"action": "happy", "duration_s": 1.0}],
            repeats=1,
            voice_trigger="tanz mal",
            pad_button="y",
        )
        self.assertTrue(good["ok"])
        self.assertEqual(good["sequence"]["voice_trigger"], "tanz mal")
        self.assertEqual(good["sequence"]["pad_button"], "y")

        found = vs.find_by_voice_trigger("Hey Ente, tanz mal für mich!")
        self.assertIsNotNone(found)
        assert found is not None
        self.assertEqual(found["name"], "EntenTanz")

        trick = UnifiedTrick(id=found["id"], name=found["name"], steps=found["steps"], voice_trigger="tanz mal", pad_button="y")
        self.assertEqual(trick.to_dict()["pad_button"], "y")
        mem.close()


class V4VisualObjectMatcherAndSpeechPlayTests(unittest.TestCase):
    @staticmethod
    def _make_pil_image(rgb: tuple[int, int, int], with_stripe: bool = False) -> Image.Image:
        img = Image.new("RGB", (64, 64), color=rgb)
        if with_stripe:
            px = img.load()
            for y in range(20, 44):
                for x in range(10, 54):
                    px[x, y] = (min(255, rgb[0] + 20), max(0, rgb[1] - 20), rgb[2])
        return img

    def test_visual_object_matcher_96d_separation_and_bambu_a1_tokens(self) -> None:
        matcher = VisualObjectMatcher()
        red_img = self._make_pil_image((225, 28, 42))
        blue_img = self._make_pil_image((32, 96, 235))
        yellow_img = self._make_pil_image((245, 210, 20))
        green_img = self._make_pil_image((30, 190, 72))

        v_red = matcher.extract_descriptor(red_img)
        v_blue = matcher.extract_descriptor(blue_img)
        v_yellow = matcher.extract_descriptor(yellow_img)
        v_green = matcher.extract_descriptor(green_img)

        for v in (v_red, v_blue, v_yellow, v_green):
            self.assertEqual(len(v), 96)

        # Same color slightly shifted brightness has high similarity; distinct colors have low similarity
        v_red_2 = matcher.extract_descriptor(self._make_pil_image((200, 35, 45)))
        self.assertGreater(matcher.cosine_similarity(v_red, v_red_2), 0.90)
        self.assertLess(matcher.cosine_similarity(v_red, v_blue), 0.55)
        self.assertLess(matcher.cosine_similarity(v_yellow, v_blue), 0.55)
        self.assertLess(matcher.cosine_similarity(v_green, v_red), 0.55)

        profiles = [
            {"object_id": "o-red", "label": "Roter Würfel", "vector": v_red},
            {"object_id": "o-blue", "label": "Blauer Becher", "vector": v_blue},
            {"object_id": "o-yellow", "label": "Gelber Stern", "vector": v_yellow},
            {"object_id": "o-green", "label": "Grüner Ring", "vector": v_green},
        ]
        hit = matcher.match_object(v_red_2, profiles)
        self.assertTrue(hit["matched"])
        self.assertEqual(hit["label"], "Roter Würfel")

        # Test JPEG bytes input path too
        buf = io.BytesIO()
        blue_img.save(buf, format="JPEG")
        hit_jpg = matcher.match_object(matcher.extract_descriptor(buf.getvalue()), profiles)
        self.assertTrue(hit_jpg["matched"])
        self.assertEqual(hit_jpg["label"], "Blauer Becher")

        # Deterministic Bambu Lab A1 3D-printed token detector for all 4 tokens
        expected_tokens = [
            ("red_cube", red_img),
            ("blue_cup", blue_img),
            ("yellow_star", yellow_img),
            ("green_ring", green_img),
        ]
        for token_id, pil_img in expected_tokens:
            with self.subTest(bambu_token=token_id):
                det = matcher.detect_bambu_toy(pil_img)
                self.assertTrue(det["detected"], det)
                self.assertEqual(det["token_id"], token_id)
                self.assertGreater(det["confidence"], 0.8)

        # Neutral gray should NOT falsely detect any Bambu play token
        gray_det = matcher.detect_bambu_toy(self._make_pil_image((128, 128, 128)))
        self.assertFalse(gray_det["detected"])

    def test_speech_play_engine_all_4_activities_5_languages_and_disclaimer(self) -> None:
        engine = SpeechPlayEngine()
        activities = ("vocab_explorer", "verbal_instructions", "story_starter", "memory_3d")
        langs = ("de", "en", "fr", "es", "zh")

        for lang in langs:
            self.assertIn(lang, NON_THERAPEUTIC_DISCLAIMER)
            listed = engine.list_activities(lang)
            self.assertEqual({a["id"] for a in listed}, set(activities))
            for act in activities:
                r1 = engine.start(act, lang=lang)
                self.assertTrue(r1["ok"])
                self.assertTrue(r1["prompt"])
                self.assertEqual(r1["disclaimer"], NON_THERAPEUTIC_DISCLAIMER[lang])
                r2 = engine.next_prompt(lang=lang)
                self.assertTrue(r2["ok"])
                self.assertNotEqual(r1["prompt"], r2["prompt"])

        self.assertFalse(engine.start("unknown_game")["ok"])


class V401ZeroTypingSshAndDuckSpeakerTests(unittest.TestCase):
    def test_systemd_unit_fields_and_no_bogus_port_flag(self) -> None:
        from microduck.ssh_bridge_wizard import (
            PERSISTENT_BIN_DIR,
            PERSISTENT_BIN_PATH,
            RUNTIME_BIN_DIR,
            RUNTIME_BIN_PATH,
            build_runtime_systemd_unit,
            build_systemd_unit,
        )

        for unit, expected_bin, expected_dir in (
            (build_runtime_systemd_unit(9446), RUNTIME_BIN_PATH, RUNTIME_BIN_DIR),
            (build_systemd_unit(PERSISTENT_BIN_PATH, PERSISTENT_BIN_DIR, 9446), PERSISTENT_BIN_PATH, PERSISTENT_BIN_DIR),
        ):
            self.assertIn("User=microduck", unit)
            self.assertIn("Group=audio", unit)
            self.assertIn("ImportCredential=ble-psk", unit)
            self.assertIn("Environment=DUCK_AUDIO_BIND=0.0.0.0:9446", unit)
            self.assertIn(f"ExecStart={expected_bin}", unit)
            self.assertIn(f"ReadOnlyPaths={expected_dir}", unit)
            self.assertIn("NoNewPrivileges=true", unit)
            self.assertNotIn("--port", unit)

    def test_resolve_default_audio_bridge_binary_finds_synced_binary(self) -> None:
        from microduck.app import validate_ssh_bridge_binary_path
        from microduck.ssh_bridge_wizard import resolve_default_audio_bridge_binary

        # Deterministic synthetic project root (works identically in source-only OSS/CI clones)
        with tempfile.TemporaryDirectory() as td:
            syn_root = Path(td)
            self.assertIsNone(resolve_default_audio_bridge_binary(syn_root))
            fallback_bin = syn_root / "android" / "app" / "src" / "main" / "assets" / "duck-audio-bridge-aarch64"
            fallback_bin.parent.mkdir(parents=True, exist_ok=True)
            fallback_bin.write_bytes(b"\x7fELF" + b"\x00" * 4096)
            self.assertEqual(resolve_default_audio_bridge_binary(syn_root), fallback_bin.resolve())

            # Higher-priority Rust synced binary wins over Android asset fallback
            rust_bin = syn_root / "duck-audio-bridge-rs" / "duck-audio-bridge-aarch64"
            rust_bin.parent.mkdir(parents=True, exist_ok=True)
            rust_bin.write_bytes(b"\x7fELF" + b"\x01" * 4096)
            resolved_syn = resolve_default_audio_bridge_binary(syn_root)
            self.assertEqual(resolved_syn, rust_bin.resolve())

            ok, resolved_val, err = validate_ssh_bridge_binary_path("", project_root=syn_root)
            self.assertTrue(ok, err)
            self.assertEqual(resolved_val, rust_bin.resolve())

        # If local repo has a prebuilt binary, verify it auto-resolves cleanly too
        found_local = resolve_default_audio_bridge_binary(ROOT)
        if found_local is not None:
            self.assertTrue(found_local.is_file())
            self.assertGreater(found_local.stat().st_size, 100_000)
            ok_loc, res_loc, err_loc = validate_ssh_bridge_binary_path("", project_root=ROOT)
            self.assertTrue(ok_loc, err_loc)
            self.assertEqual(res_loc, found_local)

    def test_auto_tofu_pinning_match_mismatch_and_ed25519_keypair(self) -> None:
        from unittest.mock import patch
        from microduck.secrets_dpapi import WindowsSecretStore
        from microduck.ssh_bridge_wizard import (
            PARAMIKO_AVAILABLE,
            _connect_auto_verified,
            ensure_ed25519_keypair,
            format_ssh_sha256_fingerprint,
            get_pinned_fingerprint,
            save_pinned_fingerprint,
        )

        with tempfile.TemporaryDirectory() as td:
            sec = WindowsSecretStore(Path(td) / "tofu.dpapi")
            ip = "192.168.178.42"
            fp1 = format_ssh_sha256_fingerprint(b"host-key-v1-microduck")
            fp2 = format_ssh_sha256_fingerprint(b"host-key-v2-after-firmware-update")

            self.assertIsNone(get_pinned_fingerprint(sec, ip))
            save_pinned_fingerprint(sec, ip, fp1)
            self.assertEqual(get_pinned_fingerprint(sec, ip), fp1)

            # Persistent Ed25519 keypair generated & reused from DPAPI store
            if PARAMIKO_AVAILABLE:
                kp1 = ensure_ed25519_keypair(sec)
                self.assertIsNotNone(kp1)
                assert kp1 is not None
                self.assertTrue(kp1[1].startswith("ssh-ed25519 "))
                kp2 = ensure_ed25519_keypair(sec)
                self.assertIsNotNone(kp2)
                assert kp2 is not None
                self.assertEqual(kp1[1], kp2[1])

            # Mock transport presenting fp2 (changed host key!) while fp1 is pinned
            class _FakeTransport:
                def __init__(self) -> None:
                    self.closed = False
                    self.authed_users: list[str] = []

                def is_active(self) -> bool:
                    return not self.closed

                def auth_publickey(self, user: str, key) -> None:
                    self.authed_users.append(f"key:{user}")

                def auth_password(self, user: str, pw: str) -> None:
                    self.authed_users.append(f"pw:{user}")

                def close(self) -> None:
                    self.closed = True

            class _FakeSock:
                def close(self) -> None:
                    pass

            # 1. Changed fingerprint rejected when allow_fingerprint_update=False
            with patch(
                "microduck.ssh_bridge_wizard._open_tofu_transport",
                return_value=(_FakeTransport(), _FakeSock(), fp2),
            ):
                res_changed = _connect_auto_verified(
                    ip,
                    "microduck",
                    bytearray(),
                    "",
                    secrets_store=sec,
                    allow_fingerprint_update=False,
                )
            self.assertFalse(res_changed["ok"])
            self.assertEqual(res_changed["reason"], "fingerprint_changed")
            self.assertEqual(res_changed["actual_fingerprint"], fp2)
            self.assertEqual(res_changed["pinned_fingerprint"], fp1)

            # 2. Matching pinned fingerprint succeeds!
            with patch(
                "microduck.ssh_bridge_wizard._open_tofu_transport",
                return_value=(_FakeTransport(), _FakeSock(), fp1),
            ):
                res_match = _connect_auto_verified(
                    ip,
                    "microduck",
                    bytearray(),
                    "",
                    secrets_store=sec,
                    allow_fingerprint_update=False,
                )
            self.assertTrue(res_match["ok"], res_match)
            self.assertEqual(res_match["fingerprint"], fp1)

            # 3. Changed fingerprint accepted and re-pinned when allow_fingerprint_update=True
            with patch(
                "microduck.ssh_bridge_wizard._open_tofu_transport",
                return_value=(_FakeTransport(), _FakeSock(), fp2),
            ):
                res_updated = _connect_auto_verified(
                    ip,
                    "microduck",
                    bytearray(),
                    "",
                    secrets_store=sec,
                    allow_fingerprint_update=True,
                )
            self.assertTrue(res_updated["ok"], res_updated)
            self.assertEqual(get_pinned_fingerprint(sec, ip), fp2)

    def test_duck_noise_audio_client_and_play_chime_loopback(self) -> None:
        import socket
        import struct
        import wave
        from microduck.pollen_noise import (
            MSG_PLAY_PCM,
            MSG_PLAY_START,
            MSG_PLAY_STOP,
            MSG_STATUS,
            DuckNoiseAudioClient,
            NoiseNNpsk0Session,
            PollenSetupCodeParser,
            decode_audio_frame,
            encode_audio_frame,
            make_confirmation_chime_48k,
            play_chime_on_duck_9446,
            play_wav_on_duck_9446,
            wav_bytes_to_pcm_48k,
        )

        # Verify confirmation chime PCM properties
        chime_pcm = make_confirmation_chime_48k(duration_s=0.20, amp=0.25)
        self.assertEqual(len(chime_pcm), int(round(48000 * 0.20)) * 2)

        # Verify stereo 16 kHz WAV -> 48 kHz mono S16_LE conversion
        wav_buf = io.BytesIO()
        with wave.open(wav_buf, "wb") as wf:
            wf.setnchannels(2)
            wf.setsampwidth(2)
            wf.setframerate(16000)
            frames = struct.pack("<200h", *([4000, -2000] * 100))
            wf.writeframes(frames)
        pcm_48k = wav_bytes_to_pcm_48k(wav_buf.getvalue())
        self.assertEqual(len(pcm_48k), 300 * 2)  # 100 frames @ 16kHz -> 300 frames @ 48kHz mono

        hex64 = "fedcba9876543210" * 4
        parsed = PollenSetupCodeParser.parse(f"md1:duck-audio:{hex64}")
        assert parsed is not None

        received_types: list[int] = []
        received_pcm_bytes = 0

        def _mock_audio_bridge(srv: socket.socket) -> None:
            nonlocal received_pcm_bytes
            conn, _ = srv.accept()
            with conn:
                sess = NoiseNNpsk0Session.robot_handshake(conn, parsed.psk, parsed.robot_id)
                sess.send_encrypted(conn, encode_audio_frame(MSG_STATUS, b'{"ok":true}'))
                while True:
                    try:
                        ct = NoiseNNpsk0Session.read_record(conn)
                    except EOFError:
                        break
                    mtype, _, payload = decode_audio_frame(sess.open(ct))
                    received_types.append(mtype)
                    if mtype == MSG_PLAY_PCM:
                        received_pcm_bytes += len(payload)
                    elif mtype == MSG_PLAY_STOP:
                        break

        # 1. End-to-end play_chime_on_duck_9446
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as srv:
            srv.bind(("127.0.0.1", 0))
            srv.listen(1)
            port = srv.getsockname()[1]
            t = threading.Thread(target=_mock_audio_bridge, args=(srv,), daemon=True)
            t.start()
            res = play_chime_on_duck_9446("127.0.0.1", parsed, port=port, volume_scale=0.80, timeout=3.0)
            t.join(timeout=4.0)

        self.assertTrue(res["ok"], res)
        self.assertTrue(res["played_on_duck"])
        self.assertEqual(received_types[0], MSG_PLAY_START)
        self.assertEqual(received_types[-1], MSG_PLAY_STOP)
        self.assertIn(MSG_PLAY_PCM, received_types)
        self.assertGreater(received_pcm_bytes, 0)

        # 2. End-to-end DuckNoiseAudioClient + play_wav_on_duck_9446
        received_types.clear()
        received_pcm_bytes = 0
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as srv2:
            srv2.bind(("127.0.0.1", 0))
            srv2.listen(1)
            port2 = srv2.getsockname()[1]
            t2 = threading.Thread(target=_mock_audio_bridge, args=(srv2,), daemon=True)
            t2.start()
            with DuckNoiseAudioClient() as client:
                client.connect("127.0.0.1", parsed, port=port2, timeout=3.0)
                self.assertTrue(client.is_connected)
                r2 = client.play_wav_bytes(wav_buf.getvalue(), volume_scale=0.80)
            t2.join(timeout=4.0)
        self.assertTrue(r2["ok"], r2)
        self.assertEqual(received_types[0], MSG_PLAY_START)
        self.assertEqual(received_types[-1], MSG_PLAY_STOP)
        self.assertGreater(received_pcm_bytes, 0)

    def test_v401_http_test_duck_speaker_state_and_ui_markers(self) -> None:
        from unittest.mock import patch

        with tempfile.TemporaryDirectory() as td_str:
            td = Path(td_str)
            ctrl = MicroduckController(td / "v401.sqlite3", td / "v401.dpapi")
            token = "v401-csrf-token-54321"
            srv = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(ctrl, token))
            port = srv.server_port
            t = threading.Thread(target=srv.serve_forever, daemon=True)
            t.start()
            try:
                def _req(method: str, path: str, payload: dict | None = None) -> tuple[int, dict]:
                    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
                    try:
                        hdrs = {"Host": f"127.0.0.1:{port}"}
                        body = b""
                        if payload is not None:
                            hdrs["Content-Type"] = "application/json"
                            hdrs["X-Microduck-Token"] = token
                            body = json.dumps(payload).encode("utf-8")
                        conn.request(method, path, body=body, headers=hdrs)
                        resp = conn.getresponse()
                        return resp.status, json.loads(resp.read().decode("utf-8"))
                    finally:
                        conn.close()

                # GET /api/state exposes default_ssh_binary_found & pinned_ssh_fingerprint_present
                st_s, state = _req("GET", "/api/state")
                self.assertEqual(st_s, 200)
                self.assertIsInstance(state["default_ssh_binary_found"], bool)
                self.assertFalse(state["pinned_ssh_fingerprint_present"])

                # Unpaired POST /api/v4/audio/test-duck-speaker returns clean not_paired error
                st_unp, r_unp = _req("POST", "/api/v4/audio/test-duck-speaker", {})
                self.assertEqual(st_unp, 200)
                self.assertFalse(r_unp["ok"])
                self.assertEqual(r_unp["reason"], "not_paired")

                # Paired POST /api/v4/audio/test-duck-speaker calls play_chime_on_duck_9446
                hex64 = "0123456789abcdef" * 4
                ctrl.save_pairing(f"md1:duck-test:{hex64}", robot_ip="192.168.1.77", robot_name="duck-test")
                with patch(
                    "microduck.app.play_chime_on_duck_9446",
                    return_value={"ok": True, "played_on_duck": True, "latency_ms": 18.5, "bytes_sent": 52800, "message_de": "Chime OK"},
                ):
                    st_ok, r_ok = _req("POST", "/api/v4/audio/test-duck-speaker", {"speak_confirmation": False})
                self.assertEqual(st_ok, 200)
                self.assertTrue(r_ok["ok"])
                self.assertTrue(r_ok["played_on_duck"])
                self.assertEqual(r_ok["latency_ms"], 18.5)

                # UI markers for Zero-Typing Auto-SSH & Duck Speaker Test + strict CSP compliance
                ui_src = UI_HTML.read_text(encoding="utf-8")
                self.assertIn('id="sshAdvancedDetails"', ui_src)
                self.assertIn('id="sshUser" value="microduck"', ui_src)
                self.assertIn('data-action="ssh-auto-install"', ui_src)
                self.assertIn('data-action="test-duck-speaker"', ui_src)
                self.assertIn('data-action="ssh-accept-fp"', ui_src)
                inline_handlers = re.findall(r"\bon[a-z]+\s*=", ui_src, flags=re.I)
                self.assertEqual(inline_handlers, [])
            finally:
                srv.shutdown()
                srv.server_close()
                t.join(timeout=2.0)
                ctrl.memory.close()


class V410LocalModelDownloaderTests(unittest.TestCase):
    def test_catalog_entries_https_allowlist_and_portable_launcher(self) -> None:
        from microduck.local_models import (
            CATALOG_BY_ID,
            LOCAL_MODEL_CATALOG,
            SFACE_EXPECTED_BYTES,
            SFACE_FILENAME,
            SFACE_URL,
            validate_download_url,
            validate_ollama_base_url,
        )

        ids = [m["id"] for m in LOCAL_MODEL_CATALOG]
        self.assertEqual(
            ids,
            ["sface_onnx", "ollama_gemma4_e2b", "ollama_gemma4_e4b", "ollama_qwen25_7b"],
        )
        sf = CATALOG_BY_ID["sface_onnx"]
        self.assertEqual(sf["filename"], SFACE_FILENAME)
        self.assertEqual(sf["expected_bytes"], SFACE_EXPECTED_BYTES)
        self.assertEqual(sf["url"], SFACE_URL)
        self.assertEqual(sf["license"], "Apache-2.0")
        self.assertEqual(sf["kind"], "file_onnx")

        self.assertEqual(CATALOG_BY_ID["ollama_gemma4_e2b"]["ollama_tag"], "gemma4:e2b")
        self.assertEqual(CATALOG_BY_ID["ollama_gemma4_e4b"]["ollama_tag"], "gemma4:e4b")
        self.assertEqual(CATALOG_BY_ID["ollama_qwen25_7b"]["ollama_tag"], "qwen2.5:7b")

        # Strict HTTPS allowlist accepts official model hosts
        for ok_url in (
            SFACE_URL,
            "https://raw.githubusercontent.com/opencv/opencv_zoo/main/test.onnx",
            "https://objects.githubusercontent.com/github-production-release-asset/foo.onnx",
            "https://huggingface.co/google/gemma-4/resolve/main/model.gguf",
            "https://cdn-lfs.huggingface.co/repos/abc/model.onnx",
            "https://cdn-lfs-us-1.huggingface.co/repos/abc/model.onnx",
        ):
            ok, err = validate_download_url(ok_url)
            self.assertTrue(ok, f"Should allow {ok_url}: {err}")

        # Strict HTTPS allowlist rejects HTTP, non-allowlisted hosts, spoofing & credentials
        for bad_url in (
            "http://github.com/opencv/opencv_zoo/raw/main/test.onnx",
            "https://evil.example.com/model.onnx",
            "https://github.com.evil.com/model.onnx",
            "https://cdn-lfs.huggingface.co.evil.com/model.onnx",
            "https://user:pass@github.com/opencv/opencv_zoo/raw/main/test.onnx",
            "file:///C:/Windows/System32/cmd.exe",
            "",
        ):
            ok, _ = validate_download_url(bad_url)
            self.assertFalse(ok, f"Should reject {bad_url}")

        # Ollama base URL follows RFC-1918 / loopback / .local rule
        self.assertTrue(validate_ollama_base_url("http://127.0.0.1:11434")[0])
        self.assertTrue(validate_ollama_base_url("http://192.168.1.20:11434")[0])
        self.assertFalse(validate_ollama_base_url("https://public.example.com:11434")[0])
        self.assertFalse(validate_ollama_base_url("http://169.254.169.254:11434")[0])

        # Start-Microduck.cmd must be 100% portable (zero hardcoded drive/user paths!)
        cmd_text = (ROOT / "Start-Microduck.cmd").read_text(encoding="utf-8")
        self.assertNotIn("C:\\Users", cmd_text)
        self.assertNotIn("F:\\", cmd_text)
        self.assertIn("MICRODUCK_PYTHON", cmd_text)
        self.assertIn(".venv\\Scripts\\python.exe", cmd_text)
        self.assertIn("requirements.txt", cmd_text)
        self.assertIn(".deps_installed", cmd_text)
        self.assertIn("https://www.python.org/downloads/", cmd_text)

    def test_strict_consent_gate_resumable_onnx_download_atomic_rename_and_delete(self) -> None:
        from http.server import BaseHTTPRequestHandler
        from unittest.mock import patch
        import urllib.request
        from microduck.local_models import CATALOG_BY_ID, LocalModelManager

        payload = b"ONNX-SFACE-TEST-PAYLOAD-" * 4096  # 98,304 bytes
        seen_ranges: list[str] = []

        class _RangeHandler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_GET(self):
                rng = self.headers.get("Range")
                if rng and rng.startswith("bytes="):
                    seen_ranges.append(rng)
                    start = int(rng.split("=", 1)[1].split("-", 1)[0])
                    chunk = payload[start:]
                    self.send_response(206)
                    self.send_header("Content-Range", f"bytes {start}-{len(payload) - 1}/{len(payload)}")
                    self.send_header("Content-Length", str(len(chunk)))
                    self.end_headers()
                    self.wfile.write(chunk)
                else:
                    self.send_response(200)
                    self.send_header("Content-Length", str(len(payload)))
                    self.end_headers()
                    self.wfile.write(payload)

        srv = ThreadingHTTPServer(("127.0.0.1", 0), _RangeHandler)
        port = srv.server_port
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        real_urlopen = urllib.request.urlopen

        def _bridge_urlopen(req, timeout=30.0):
            # Forward the validated HTTPS catalog request to our local Range test server
            hdrs = {k: v for k, v in req.header_items()}
            local_req = urllib.request.Request(f"http://127.0.0.1:{port}/sface.onnx", headers=hdrs, method="GET")
            return real_urlopen(local_req, timeout=timeout)

        try:
            with tempfile.TemporaryDirectory() as td_str:
                td = Path(td_str)
                mgr = LocalModelManager(data_dir=td)

                # Strict consent gate rejects False and non-boolean truthy values
                r_no = mgr.start_download("sface_onnx", consent_confirmed=False)
                self.assertFalse(r_no["ok"])
                self.assertEqual(r_no["reason"], "consent_required")
                r_str = mgr.start_download("sface_onnx", consent_confirmed="true")  # type: ignore[arg-type]
                self.assertFalse(r_str["ok"])
                self.assertEqual(r_str["reason"], "consent_required")

                # Pre-populate .part file with first half to test HTTP Range resume!
                target = mgr.onnx_target_path("sface_onnx")
                assert target is not None
                target.parent.mkdir(parents=True, exist_ok=True)
                part = target.with_suffix(target.suffix + ".part")
                half = len(payload) // 2
                part.write_bytes(payload[:half])

                completed_events: list[dict] = []
                patched_entry = dict(CATALOG_BY_ID["sface_onnx"], expected_bytes=len(payload))
                with patch.dict(CATALOG_BY_ID, {"sface_onnx": patched_entry}), patch(
                    "urllib.request.urlopen", side_effect=_bridge_urlopen
                ):
                    r_go = mgr.start_download(
                        "sface_onnx",
                        consent_confirmed=True,
                        on_complete=completed_events.append,
                    )
                    self.assertTrue(r_go["ok"], r_go)
                    self.assertTrue(mgr.wait_for_download("sface_onnx", timeout=8.0))

                # Verify Range resume, atomic rename, full content & callback
                self.assertEqual(seen_ranges, [f"bytes={half}-"])
                self.assertTrue(target.is_file())
                self.assertFalse(part.exists())
                self.assertEqual(target.read_bytes(), payload)
                self.assertEqual(len(completed_events), 1)
                self.assertTrue(completed_events[0]["ok"])

                st1 = mgr.catalog_status(probe_runtimes=False)
                sf_st = next(m for m in st1["models"] if m["id"] == "sface_onnx")
                self.assertTrue(sf_st["installed"])
                self.assertEqual(sf_st["progress_pct"], 100.0)

                # Delete local model safely
                r_del = mgr.delete_local_model("sface_onnx")
                self.assertTrue(r_del["ok"])
                self.assertTrue(r_del["deleted"])
                self.assertFalse(target.exists())

                st2 = mgr.catalog_status(probe_runtimes=False)
                sf_st2 = next(m for m in st2["models"] if m["id"] == "sface_onnx")
                self.assertFalse(sf_st2["installed"])
        finally:
            srv.shutdown()
            srv.server_close()
            t.join(timeout=2.0)

    def test_ollama_pull_streaming_and_controller_auto_bind(self) -> None:
        from http.server import BaseHTTPRequestHandler

        pulled_tags: list[str] = []

        class _FakeOllamaHandler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_GET(self):
                if self.path == "/api/tags":
                    models = [{"name": tag} for tag in pulled_tags]
                    body = json.dumps({"models": models}).encode("utf-8")
                    self.send_response(200)
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                    return
                self.send_response(404)
                self.end_headers()

            def do_POST(self):
                if self.path == "/api/pull":
                    length = int(self.headers.get("Content-Length", "0"))
                    req_obj = json.loads(self.rfile.read(length).decode("utf-8"))
                    tag = str(req_obj.get("name", ""))
                    pulled_tags.append(tag)
                    lines = [
                        {"status": "pulling manifest"},
                        {"status": "downloading", "completed": 500, "total": 1000},
                        {"status": "downloading", "completed": 1000, "total": 1000},
                        {"status": "success"},
                    ]
                    ndjson = ("\n".join(json.dumps(x) for x in lines) + "\n").encode("utf-8")
                    self.send_response(200)
                    self.send_header("Content-Type", "application/x-ndjson")
                    self.send_header("Content-Length", str(len(ndjson)))
                    self.end_headers()
                    self.wfile.write(ndjson)
                    return
                self.send_response(404)
                self.end_headers()

        srv = ThreadingHTTPServer(("127.0.0.1", 0), _FakeOllamaHandler)
        ol_port = srv.server_port
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        try:
            with tempfile.TemporaryDirectory() as td_str:
                td = Path(td_str)
                ctrl = MicroduckController(td / "ol.sqlite3", td / "ol.dpapi")
                try:
                    ok_set, _ = ctrl.local_models.set_ollama_base_url(f"http://127.0.0.1:{ol_port}")
                    self.assertTrue(ok_set)

                    r_start = ctrl.local_models.start_download(
                        "ollama_gemma4_e2b",
                        consent_confirmed=True,
                        on_complete=ctrl._on_local_model_complete,
                    )
                    self.assertTrue(r_start["ok"], r_start)
                    self.assertTrue(ctrl.local_models.wait_for_download("ollama_gemma4_e2b", timeout=8.0))

                    self.assertEqual(pulled_tags, ["gemma4:e2b"])
                    # Verify auto-bind into both voice_chat_model AND vision_model on local_lan!
                    self.assertEqual(ctrl.routing_config.voice_chat_model.provider, "local_lan")
                    self.assertEqual(ctrl.routing_config.voice_chat_model.model_id, "gemma4:e2b")
                    self.assertEqual(ctrl.routing_config.vision_model.provider, "local_lan")
                    self.assertEqual(ctrl.routing_config.vision_model.model_id, "gemma4:e2b")
                    self.assertEqual(ctrl.provider_configs["local_lan"].base_url, f"http://127.0.0.1:{ol_port}/v1")

                    cat = ctrl.local_models.catalog_status(probe_runtimes=True)
                    self.assertTrue(cat["runtimes"]["ollama"]["reachable"])
                    e2b = next(m for m in cat["models"] if m["id"] == "ollama_gemma4_e2b")
                    self.assertTrue(e2b["installed"])
                finally:
                    ctrl.memory.close()
        finally:
            srv.shutdown()
            srv.server_close()
            t.join(timeout=2.0)

    def test_http_local_models_endpoints_csrf_consent_and_ui_markers(self) -> None:
        from unittest.mock import patch

        with tempfile.TemporaryDirectory() as td_str:
            td = Path(td_str)
            ctrl = MicroduckController(td / "v410.sqlite3", td / "v410.dpapi")
            token = "v410-csrf-token-67890"
            srv = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(ctrl, token))
            port = srv.server_port
            t = threading.Thread(target=srv.serve_forever, daemon=True)
            t.start()
            try:
                def _req(method: str, path: str, payload: dict | None = None, with_csrf: bool = True) -> tuple[int, dict]:
                    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
                    try:
                        hdrs = {"Host": f"127.0.0.1:{port}"}
                        body = b""
                        if payload is not None:
                            hdrs["Content-Type"] = "application/json"
                            if with_csrf:
                                hdrs["X-Microduck-Token"] = token
                            body = json.dumps(payload).encode("utf-8")
                        conn.request(method, path, body=body, headers=hdrs)
                        resp = conn.getresponse()
                        return resp.status, json.loads(resp.read().decode("utf-8"))
                    finally:
                        conn.close()

                fake_rt = {
                    "ollama": {"reachable": False, "base_url": "http://127.0.0.1:11434", "openai_base_url": "http://127.0.0.1:11434/v1", "models": [], "install_url": "https://ollama.com"},
                    "lm_studio": {"reachable": False, "base_url": "http://127.0.0.1:1234/v1", "models": [], "install_url": "https://lmstudio.ai"},
                }
                with patch.object(ctrl.local_models, "detect_local_runtimes", return_value=fake_rt):
                    # GET /api/v4/local-models
                    st_g, body_g = _req("GET", "/api/v4/local-models")
                    self.assertEqual(st_g, 200)
                    self.assertTrue(body_g["ok"])
                    self.assertEqual(len(body_g["models"]), 4)

                    # POST /api/v4/local-models/download without CSRF -> 403
                    st_no_csrf, _ = _req(
                        "POST",
                        "/api/v4/local-models/download",
                        {"model_id": "sface_onnx", "consent_confirmed": True},
                        with_csrf=False,
                    )
                    self.assertEqual(st_no_csrf, 403)

                    # POST /api/v4/local-models/download with consent_confirmed=False -> consent_required
                    st_no_con, body_no_con = _req(
                        "POST",
                        "/api/v4/local-models/download",
                        {"model_id": "sface_onnx", "consent_confirmed": False},
                    )
                    self.assertEqual(st_no_con, 200)
                    self.assertFalse(body_no_con["ok"])
                    self.assertEqual(body_no_con["reason"], "consent_required")

                    # POST /api/v4/local-models/download for ollama when not running -> ollama_not_running
                    st_ol, body_ol = _req(
                        "POST",
                        "/api/v4/local-models/download",
                        {"model_id": "ollama_gemma4_e2b", "consent_confirmed": True},
                    )
                    self.assertEqual(st_ol, 200)
                    self.assertFalse(body_ol["ok"])
                    self.assertEqual(body_ol["reason"], "ollama_not_running")
                    self.assertEqual(body_ol["install_url"], "https://ollama.com")

                    # POST /api/v4/local-models/cancel & /delete
                    st_can, body_can = _req("POST", "/api/v4/local-models/cancel", {"model_id": "sface_onnx"})
                    self.assertEqual(st_can, 200)
                    self.assertTrue(body_can["ok"])

                    st_del, body_del = _req("POST", "/api/v4/local-models/delete", {"model_id": "sface_onnx"})
                    self.assertEqual(st_del, 200)
                    self.assertTrue(body_del["ok"])

                # Verify UI markers & strict CSP compliance (ZERO inline on*= handlers!)
                ui_src = UI_HTML.read_text(encoding="utf-8")
                self.assertIn('id="localModelDownloaderCard"', ui_src)
                self.assertIn('id="chkLocalModelConsent"', ui_src)
                self.assertIn('id="localModelsGrid"', ui_src)
                self.assertIn('data-action="refresh-local-models"', ui_src)
                inline_handlers = re.findall(r"\bon[a-z]+\s*=", ui_src, flags=re.I)
                self.assertEqual(inline_handlers, [])

                js_src = APP_JS.read_text(encoding="utf-8")
                self.assertIn("/api/v4/local-models", js_src)
                self.assertIn("download-local-model", js_src)
            finally:
                srv.shutdown()
                srv.server_close()
                t.join(timeout=2.0)
                ctrl.memory.close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
