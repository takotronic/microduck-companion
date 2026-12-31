"""Comprehensive test suite for Microduck shared contract, safety, pet, memory, sync, and Windows app."""
from __future__ import annotations

import json
from pathlib import Path
import sys
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parent.parent.parent
sys.path.insert(0, str(ROOT / "windows"))

from microduck.app import MicroduckController
from microduck.memory import MemoryStore
from microduck.pet import DuckGames, PetConfig, PetMood, PetStateMachine
from microduck.robot_transport import SimulatorRobotTransport, compute_mouth_envelope
from microduck.safety import (
    InputSource,
    Intent,
    OperatingLevel,
    Posture,
    RobotTelemetry,
    SafetyGatekeeper,
    parse_deterministic_command,
    validate_custom_routine,
)


class SharedContractTests(unittest.TestCase):
    def setUp(self) -> None:
        self.vectors = json.loads((ROOT / "shared" / "contract" / "test_vectors.json").read_text(encoding="utf-8"))

    def test_all_safety_command_vectors(self) -> None:
        for v in self.vectors["safety_command_vectors"]:
            with self.subTest(vector=v["id"]):
                parsed = parse_deterministic_command(v["text"], InputSource(v["source"]))
                self.assertEqual(parsed.intent.value, v["expected_intent"])
                self.assertEqual(parsed.must_bypass_llm, v["must_bypass_llm"])

    def test_all_sit_toggle_vectors(self) -> None:
        for v in self.vectors["sit_toggle_vectors"]:
            with self.subTest(vector=v["id"]):
                gate = SafetyGatekeeper()
                lvl = OperatingLevel(v["level"])
                if lvl.value >= 3:
                    ok, _ = gate.set_operating_level(lvl, supervised_floor_confirmed=True, gamepad_ready=True)
                    self.assertTrue(ok)
                else:
                    gate.set_operating_level(lvl)
                now = time.monotonic()
                tel = RobotTelemetry(
                    connected=True,
                    posture=Posture(v["posture"]),
                    motors_enabled=v["motors_ok"],
                    battery_pct=80.0,
                    motor_temp_c=40.0,
                    last_updated_mono=now,
                )
                dec = gate.evaluate(Intent(v["intent"]), tel, now_mono=now)
                self.assertEqual(dec.action_code, v["expected_action"])

    def test_a06_double_sit_double_stand_and_negation(self) -> None:
        ctrl = MicroduckController(":memory:")
        sim = SimulatorRobotTransport()
        sim._posture = Posture.STANDING
        ctrl.transport = sim
        ok, _ = ctrl.safety.set_operating_level(OperatingLevel.SUPERVISED_PLAY, True, True)
        self.assertTrue(ok)

        # Two "Sitz" -> only ONE sit_toggle sent
        r1 = ctrl.handle_utterance("Sitz", "user_voice")
        self.assertEqual(r1["decision"], "send_sit_toggle")
        r2 = ctrl.handle_utterance("Sitz", "user_voice")
        self.assertIn(r2["decision"], ("reject_duplicate", "noop_already_at_target"))
        self.assertEqual(sim._posture, Posture.SITTING)

        # Negation, quote, background speech -> NO movement
        for phrase, src in [
            ("Setz dich nicht", "user_voice"),
            ("Sag einmal Steh auf", "user_voice"),
            ("Steh auf", "background_speech"),
        ]:
            parsed = parse_deterministic_command(phrase, InputSource(src))
            self.assertEqual(parsed.intent, Intent.NONE)

        # Advance past dedup and send two "Steh auf" -> only ONE sit_toggle sent
        ctrl.safety._last_cmd = None
        r3 = ctrl.handle_utterance("Steh auf", "user_voice")
        self.assertEqual(r3["decision"], "send_sit_toggle")
        ctrl.safety._last_cmd = None
        r4 = ctrl.handle_utterance("Steh auf", "user_voice")
        self.assertEqual(r4["decision"], "noop_already_at_target")
        self.assertEqual(len([h for h in sim.history if h[0] == "robot.do"]), 2)
        ctrl.memory.close()

    def test_a07_unknown_state_disconnect_and_handover(self) -> None:
        ctrl = MicroduckController(":memory:")
        ctrl.safety.set_operating_level(OperatingLevel.SUPERVISED_PLAY, True, True)
        # Release control to Pixel -> Windows must reject motion
        ctrl.set_host_handover("release")
        r = ctrl.handle_utterance("Steh auf", "user_voice")
        self.assertEqual(r["decision"], "reject_not_active_host")
        # STOP still always works!
        s = ctrl.handle_utterance("Stopp", "user_voice")
        self.assertEqual(s["intent"], "STOP")
        self.assertTrue(s["bypassed_llm"])
        ctrl.memory.close()


class LearningMemoryAndSyncTests(unittest.TestCase):
    def test_a11_professor_routine_persistence_and_protected_words(self) -> None:
        ok, _ = validate_custom_routine("Stopp", ["nod"])
        self.assertFalse(ok)
        ok, _ = validate_custom_routine("Professor", ["head_tilt", "nod", "quack", "happy"])
        self.assertFalse(ok)  # max 3 actions
        ok, _ = validate_custom_routine("Professor", ["head_tilt", "nod"])
        self.assertTrue(ok)

        with tempfile.TemporaryDirectory() as td:
            db = Path(td) / "test.sqlite3"
            c1 = MicroduckController(db)
            res = c1.propose_routine("Professor", ["head_tilt", "nod"])
            self.assertTrue(res["ok"])
            self.assertEqual(len(c1.memory.list_routines()), 0)  # Not saved before confirmation!
            c1.handle_utterance("Genau so", "user_voice")
            self.assertEqual(len(c1.memory.list_routines()), 1)
            c1.memory.close()

            # Restart -> still present
            c2 = MicroduckController(db)
            routines = c2.memory.list_routines()
            self.assertEqual(len(routines), 1)
            self.assertEqual(routines[0]["trigger_phrase"], "Professor")
            self.assertTrue(c2.memory.delete_routine(routines[0]["id"]))
            self.assertEqual(len(c2.memory.list_routines()), 0)
            c2.memory.close()

    def test_a10_personal_object_matching_and_correction(self) -> None:
        store = MemoryStore(":memory:")
        store.upsert_object("obj-haeferl", "Mein Lieblingshäferl", "tasse", [[0.1, 0.2, 0.95], [0.12, 0.25, 0.93]])
        store.upsert_object("obj-tasse", "Weiße Bürotasse", "tasse", [[0.9, 0.9, 0.88]])

        hit = store.match_object([0.11, 0.22, 0.94])
        self.assertTrue(hit["matched"])
        self.assertEqual(hit["label"], "Mein Lieblingshäferl")

        miss = store.match_object([0.95, 0.05, 0.05])
        self.assertFalse(miss["matched"])

        store.delete_object("obj-haeferl")
        after = store.match_object([0.11, 0.22, 0.94])
        self.assertFalse(after["matched"])
        store.close()

    def test_a12_person_profiles_opt_in_and_excluded_from_sync(self) -> None:
        store = MemoryStore(":memory:")
        with self.assertRaises(ValueError):
            store.register_person("p1", "Alice", consent_given=False, vectors=[[1.0, 0.0, 0.0]])
        store.register_person("p1", "Alice", consent_given=True, vectors=[[1.0, 0.0, 0.0]])

        # Disabled by default -> unknown
        self.assertEqual(store.match_person([1.0, 0.0, 0.0], enabled=False, guest_mode=False)["status"], "unknown")
        # Guest mode -> unknown
        self.assertEqual(store.match_person([1.0, 0.0, 0.0], enabled=True, guest_mode=True)["status"], "unknown")
        # Enabled & matching -> Alice
        self.assertEqual(store.match_person([0.99, 0.05, 0.0], enabled=True, guest_mode=False)["name"], "Alice")
        # Unknown person -> never guessed!
        self.assertEqual(store.match_person([0.0, 1.0, 0.0], enabled=True, guest_mode=False)["status"], "unknown")
        # Biometric profiles NEVER included in export
        payload = store.export_payload()
        self.assertNotIn("person_profiles", payload)
        self.assertIn("person_profiles", payload["excluded_by_policy"])
        # Delete -> forgotten completely
        self.assertTrue(store.delete_person("p1"))
        self.assertEqual(store.match_person([1.0, 0.0, 0.0], enabled=True, guest_mode=False)["status"], "unknown")
        store.close()

    def test_a14_encrypted_roundtrip_and_tombstone_no_resurrection(self) -> None:
        win = MemoryStore(":memory:", embedding_model_version="v1")
        pix = MemoryStore(":memory:", embedding_model_version="v1")
        win.upsert_routine("r-prof", "Professor", ["head_tilt", "nod"])
        win.upsert_object("o-mug", "Mein Häferl", "tasse", [[0.1, 0.2, 0.9]])

        # Windows -> Pixel
        bundle1 = win.export_encrypted("geheim123")
        prev = pix.preview_import(bundle1, "geheim123")
        self.assertEqual(prev["routines"]["add"], 1)
        pix.apply_import(bundle1, "geheim123")
        self.assertEqual(len(pix.list_routines()), 1)

        # Delete on Pixel -> creates newer tombstone
        time.sleep(0.02)
        pix.delete_routine("r-prof")
        self.assertEqual(len(pix.list_routines()), 0)

        # Pixel -> Windows: tombstone deletes it on Windows too
        bundle2 = pix.export_encrypted("geheim123")
        win.apply_import(bundle2, "geheim123")
        self.assertEqual(len(win.list_routines()), 0)

        # Re-importing old bundle1 must NOT resurrect the deleted routine!
        win.apply_import(bundle1, "geheim123")
        self.assertEqual(len(win.list_routines()), 0)

        # Wrong passphrase rejected
        with self.assertRaises(ValueError):
            win.preview_import(bundle1, "falsches-passwort")

        # Model version mismatch -> flags object for re-learn instead of blind vector import
        pix_v2 = MemoryStore(":memory:", embedding_model_version="v2")
        applied = pix_v2.apply_import(bundle1, "geheim123")
        self.assertIn("Mein Häferl", applied["objects_needs_relearn"])

        win.close()
        pix.close()
        pix_v2.close()


class PetAndGamesTests(unittest.TestCase):
    def test_a13_pet_cooldowns_and_three_games(self) -> None:
        pet = PetStateMachine(PetConfig(spontaneous_interval_s=600, rejection_cooldown_s=1800, reunion_absence_s=1800))
        t0 = 10_000.0
        # Reunion greeting after absence
        greet = pet.on_person_seen(t0, hour_24=14, known_name="Alice")
        self.assertIsNotNone(greet)
        # Brief occlusion (30s later) -> NO repeated greeting
        self.assertIsNone(pet.on_person_seen(t0 + 30, hour_24=14, known_name="Alice"))
        # Quiet hours -> no spontaneous speech
        self.assertFalse(pet.can_initiate_speech(t0 + 900, hour_24=23))
        # Rejection -> >= 30 min pause
        pet.on_rejection(t0 + 900)
        self.assertFalse(pet.can_initiate_speech(t0 + 900 + 600, hour_24=15))
        pet.on_wake(t0 + 900 + 1900)
        self.assertTrue(pet.can_initiate_speech(t0 + 900 + 1900, hour_24=15))

        games = DuckGames()
        # Game 1: Was fehlt?
        self.assertTrue(games.start_whats_missing(["Häferl", "Schlüssel", "Stift"])["ok"])
        g1 = games.evaluate_whats_missing(["Häferl", "Stift"])
        self.assertEqual(g1["guess"], "Schlüssel")
        # Game 2: Finde das Häferl
        g2 = games.start_find_mug("Lieblingshäferl", [{"label": "Lieblingshäferl", "score": 0.92, "position": "links"}])
        self.assertEqual(g2["look_action"], "look_left")
        self.assertTrue(games.feedback_find_mug(True)["ok"])
        # Game 3: Mach's mir nach
        g3 = games.start_copy_me(seed=7)
        self.assertEqual(len(g3["sequence"]), 2)
        g3_next = games.submit_copy_me(True, via="app_confirm")
        self.assertEqual(len(g3_next["next_sequence"]), 3)

    def test_mouth_envelope_bounds_and_clean_close(self) -> None:
        pcm = (b"\x00\x40" * 4800)  # 0.1s loud signal
        env = compute_mouth_envelope(pcm, rate=48000, step_hz=12, max_open=0.75)
        self.assertTrue(all(0.0 <= v <= 0.75 for _, v in env))
        self.assertEqual(env[-1][1], 0.0)

    def test_dpapi_secrets_cloud_opt_in_and_duflex_policy(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            ctrl = MicroduckController(Path(td) / "m.sqlite3", Path(td) / "s.dpapi")
            # DPAPI encrypt/decrypt & masking
            ctrl.secrets.set_secret("gemini_api_key", "TEST-GEMINI-KEY-1234567890")
            ctrl.secrets.set_secret("openai_api_key", "sk-test-1234567890abcdef")
            st = ctrl.secrets.status()
            self.assertTrue(st["gemini_configured"] and st["openai_configured"])
            self.assertNotIn("GEMINI-KEY", st["gemini_masked"])
            self.assertEqual(ctrl.secrets.get_secret("gemini_api_key"), "TEST-GEMINI-KEY-1234567890")

            # Custom cloud model creation & offline protection (allow_cloud=False blocks cloud call!)
            added = ctrl.add_custom_model("Mein Gemini Test", "gemini", "gemini-helium")
            self.assertTrue(added["ok"])
            blocked = ctrl.handle_utterance("Hallo Ente", "user_ui")
            self.assertFalse(blocked["meta"]["ok"])
            self.assertEqual(blocked["meta"]["reason"], "cloud_disabled")

            # 9-state DuFlex proactive restraint vs curiosity
            d_calm = ctrl.pet.evaluate_duflex_initiative(20_000.0, 15, 0.1, True)
            self.assertEqual(d_calm.mode, "body_language_only")
            d_novel = ctrl.pet.evaluate_duflex_initiative(20_010.0, 15, 0.85, True, "Alice")
            self.assertEqual(d_novel.mode, "speak_and_gesture")
            d_cool = ctrl.pet.evaluate_duflex_initiative(20_040.0, 15, 0.90, True, "Alice")
            self.assertEqual(d_cool.mode, "body_language_only")
            ctrl.memory.close()

    def test_v040_photo_face_training_alice_bob_and_live_framing(self) -> None:
        import base64
        from microduck.live_realtime import (
            build_audio_frame,
            build_setup_frame,
            parse_server_message,
        )

        def make_patch(seed: int) -> str:
            buf = bytearray(32 * 32 * 3)
            for y in range(32):
                for x in range(32):
                    idx = (y * 32 + x) * 3
                    if seed == 1:  # Alice pattern
                        buf[idx] = min(255, 40 + x * 6)
                        buf[idx + 1] = min(255, 30 + y * 5)
                        buf[idx + 2] = 60 if y < 12 else 180
                    elif seed == 2:  # Bob pattern
                        buf[idx] = min(255, 220 - y * 4)
                        buf[idx + 1] = min(255, 180 - x * 3)
                        buf[idx + 2] = min(255, 90 + x * 4)
                    else:  # Stranger pattern (checkerboard high contrast)
                        v = 230 if ((x // 4 + y // 4) % 2 == 0) else 20
                        buf[idx] = v
                        buf[idx + 1] = 255 - v
                        buf[idx + 2] = v
            return base64.b64encode(bytes(buf)).decode("ascii")

        with tempfile.TemporaryDirectory() as td:
            ctrl = MicroduckController(Path(td) / "m.sqlite3", Path(td) / "s.dpapi")
            # Train Alice & Bob strictly locally from photo patches
            a = ctrl.train_person_photos("Alice", True, [make_patch(1), make_patch(1)])
            b = ctrl.train_person_photos("Bob", True, [make_patch(2), make_patch(2)])
            self.assertTrue(a["ok"] and b["ok"])
            # Recognize Alice & Bob, reject stranger!
            self.assertEqual(ctrl.recognize_person_photo(make_patch(1))["name"], "Alice")
            self.assertEqual(ctrl.recognize_person_photo(make_patch(2))["name"], "Bob")
            self.assertEqual(ctrl.recognize_person_photo(make_patch(3))["status"], "unknown")
            # Guest mode blocks recognition
            ctrl.guest_mode = True
            self.assertEqual(ctrl.recognize_person_photo(make_patch(1))["status"], "disabled")
            # Live Realtime offline protection (allow_cloud=False blocks live_start!)
            blocked_live = ctrl.start_live_audio("gemini")
            self.assertFalse(blocked_live["ok"])
            ctrl.memory.close()

        # Verify Gemini Live 1 (v1beta BidiGenerateContent) & OpenAI Realtime wire framing
        g_setup = json.loads(build_setup_frame("gemini", "gemini-live-1", "Du bist Microduck."))
        self.assertEqual(g_setup["setup"]["model"], "models/gemini-live-1")
        self.assertEqual(g_setup["setup"]["generationConfig"]["speechConfig"]["voiceConfig"]["prebuiltVoiceConfig"]["voiceName"], "Fola")
        g_aud = json.loads(build_audio_frame("gemini", "AAAA"))
        self.assertEqual(g_aud["realtimeInput"]["audio"]["mimeType"], "audio/pcm;rate=16000")
        # 4-byte zero marker chunk must be filtered, 8-byte PCM kept, barge-in detected!
        g_ev = parse_server_message(
            "gemini",
            json.dumps({
                "serverContent": {
                    "interrupted": True,
                    "outputTranscription": {"text": "Servus!"},
                    "modelTurn": {
                        "parts": [
                            {"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": base64.b64encode(b"\x00\x00\x00\x00").decode()}},
                            {"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": base64.b64encode(b"\x01\x02\x03\x04\x05\x06\x07\x08").decode()}},
                        ]
                    },
                }
            }),
        )
        self.assertTrue(g_ev["interrupted"])
        self.assertEqual(g_ev["model_transcript"], "Servus!")
        self.assertEqual(len(base64.b64decode(g_ev["audio_pcm24k_b64"])), 8)

        o_setup = json.loads(build_setup_frame("openai", "gpt-realtime-2.1-mini", "Du bist Microduck."))
        self.assertEqual(o_setup["type"], "session.update")
        self.assertEqual(o_setup["session"]["input_audio_format"], "pcm16")
        o_barge = parse_server_message("openai", json.dumps({"type": "input_audio_buffer.speech_started"}))
        self.assertTrue(o_barge["interrupted"])


class WindowsV20ParityTests(unittest.TestCase):
    def test_validate_provider_url_security_policy(self) -> None:
        from microduck.providers import CLOUD_PROVIDERS, validate_provider_url

        # Cloud providers strictly require HTTPS or WSS
        for prov in CLOUD_PROVIDERS:
            with self.subTest(cloud_provider=prov):
                ok_https, _ = validate_provider_url(prov, "https://api.example.com/v1")
                self.assertTrue(ok_https)
                ok_wss, _ = validate_provider_url(prov, "wss://api.example.com/v1/realtime")
                self.assertTrue(ok_wss)
                ok_http, msg_http = validate_provider_url(prov, "http://api.example.com/v1")
                self.assertFalse(ok_http)
                self.assertIn("HTTPS", msg_http)
                ok_ws, _ = validate_provider_url(prov, "ws://api.example.com/v1")
                self.assertFalse(ok_ws)

        # local_lan allows loopback, RFC-1918, .local (HTTP & HTTPS) and rejects public hosts even over HTTPS
        for good_url in (
            "http://127.0.0.1:11434/v1",
            "http://localhost:1234/v1",
            "http://10.0.0.42:8080/v1",
            "http://172.16.5.9:11434/v1",
            "http://172.31.255.1:8085/v1",
            "http://192.168.1.50:11434/v1",
            "http://ollama-box.local:11434/v1",
            "https://lan-gateway.local/v1",
            "https://192.168.1.50:11434/v1",
        ):
            with self.subTest(good_local_lan=good_url):
                ok, err = validate_provider_url("local_lan", good_url)
                self.assertTrue(ok, err)

        for bad_url in (
            "http://example.com/v1",
            "https://lan-gateway.example.net/v1",
            "http://8.8.8.8:11434/v1",
            "http://169.254.169.254/latest/meta-data",
            "https://[fe80::1]/v1",
            "http://172.32.0.1:11434/v1",
            "http://user:pass@127.0.0.1:11434/v1",
            "ftp://127.0.0.1/v1",
            "",
        ):
            with self.subTest(bad_local_lan=bad_url):
                ok, _ = validate_provider_url("local_lan", bad_url)
                self.assertFalse(ok)

        # on_device is Android-only
        ok_od, msg_od = validate_provider_url("on_device", "http://127.0.0.1:8085/v1")
        self.assertFalse(ok_od)
        self.assertIn("Android", msg_od)

    def test_parse_discovered_models_all_7_providers_and_ollama(self) -> None:
        from microduck.providers import parse_discovered_models

        # 1. Gemini (bidiGenerateContent + generateContent)
        gem = parse_discovered_models(
            "gemini",
            {
                "models": [
                    {"name": "models/gemini-live-1", "displayName": "Gemini Live 1", "supportedGenerationMethods": ["bidiGenerateContent"]},
                    {"name": "models/gemini-3.8-flash", "displayName": "Gemini 3.8 Flash", "supportedGenerationMethods": ["generateContent"]},
                    {"name": "models/text-embedding-004", "supportedGenerationMethods": ["embedContent"]},
                ]
            },
        )
        gem_map = {m.model_id: m for m in gem}
        self.assertEqual(gem_map["gemini-live-1"].category, "realtime_audio")
        self.assertTrue(gem_map["gemini-live-1"].supports_realtime_audio)
        self.assertEqual(gem_map["gemini-3.8-flash"].category, "vision")
        self.assertNotIn("text-embedding-004", gem_map)

        # 2. OpenAI (realtime, vision, whisper, chat)
        oai = parse_discovered_models(
            "openai",
            {
                "data": [
                    {"id": "gpt-realtime-2.1"},
                    {"id": "gpt-6.1-terra"},
                    {"id": "whisper-1"},
                    {"id": "gpt-3.5-turbo"},
                    {"id": "text-embedding-3-large"},
                ]
            },
        )
        oai_map = {m.model_id: m for m in oai}
        self.assertEqual(oai_map["gpt-realtime-2.1"].category, "realtime_audio")
        self.assertEqual(oai_map["gpt-6.1-terra"].category, "vision")
        self.assertEqual(oai_map["whisper-1"].category, "stt_whisper")
        self.assertEqual(oai_map["gpt-3.5-turbo"].category, "chat_only")
        self.assertNotIn("text-embedding-3-large", oai_map)

        # 3. Anthropic Claude
        ant = parse_discovered_models(
            "anthropic",
            {
                "data": [
                    {"id": "claude-sonnet-4-20250514", "display_name": "Claude Sonnet 4"},
                    {"id": "claude-2.1", "display_name": "Claude 2.1"},
                ]
            },
        )
        ant_map = {m.model_id: m for m in ant}
        self.assertEqual(ant_map["claude-sonnet-4-20250514"].category, "vision")
        self.assertTrue(ant_map["claude-sonnet-4-20250514"].supports_vision)
        self.assertEqual(ant_map["claude-2.1"].category, "chat_only")

        # 4. OpenRouter (architecture.input_modalities)
        or_models = parse_discovered_models(
            "openrouter",
            {
                "data": [
                    {"id": "anthropic/claude-sonnet-4", "name": "Claude Sonnet 4", "architecture": {"input_modalities": ["text", "image"]}},
                    {"id": "meta-llama/llama-3.3-70b", "name": "Llama 3.3 70B", "architecture": {"input_modalities": ["text"]}},
                ]
            },
        )
        or_map = {m.model_id: m for m in or_models}
        self.assertEqual(or_map["anthropic/claude-sonnet-4"].category, "vision")
        self.assertEqual(or_map["meta-llama/llama-3.3-70b"].category, "chat_only")

        # 5. Groq (whisper*, llama-4 vision, llama-3 chat)
        groq = parse_discovered_models(
            "groq",
            {
                "data": [
                    {"id": "whisper-large-v3-turbo"},
                    {"id": "meta-llama/llama-4-scout-17b-16e-instruct"},
                    {"id": "llama-3.3-70b-versatile"},
                ]
            },
        )
        groq_map = {m.model_id: m for m in groq}
        self.assertEqual(groq_map["whisper-large-v3-turbo"].category, "stt_whisper")
        self.assertTrue(groq_map["whisper-large-v3-turbo"].supports_stt)
        self.assertEqual(groq_map["meta-llama/llama-4-scout-17b-16e-instruct"].category, "vision")
        self.assertEqual(groq_map["llama-3.3-70b-versatile"].category, "chat_only")

        # 6. Mistral (capabilities.vision)
        mis = parse_discovered_models(
            "mistral",
            {
                "data": [
                    {"id": "pixtral-large-latest", "capabilities": {"vision": True, "completion_chat": True}},
                    {"id": "mistral-small-latest", "capabilities": {"vision": False, "completion_chat": True}},
                    {"id": "mistral-embed", "capabilities": {"vision": False}},
                ]
            },
        )
        mis_map = {m.model_id: m for m in mis}
        self.assertEqual(mis_map["pixtral-large-latest"].category, "vision")
        self.assertEqual(mis_map["mistral-small-latest"].category, "chat_only")
        self.assertNotIn("mistral-embed", mis_map)

        # 7. local_lan (/v1/models + Ollama /api/tags merge)
        lan = parse_discovered_models(
            "local_lan",
            {"data": [{"id": "llama3.2:3b"}, {"id": "MiniCPM-o-5_5"}]},
            ollama_tags_json={
                "models": [
                    {"name": "gemma3:12b", "details": {"families": ["gemma3"], "parameter_size": "12B"}},
                    {"name": "qwen2.5:7b", "details": {"families": ["qwen2"], "parameter_size": "7B"}},
                ]
            },
        )
        lan_map = {m.model_id: m for m in lan}
        self.assertEqual(lan_map["MiniCPM-o-5_5"].category, "realtime_audio")
        self.assertEqual(lan_map["gemma3:12b"].category, "vision")
        self.assertEqual(lan_map["qwen2.5:7b"].category, "chat_only")
        self.assertEqual(lan_map["llama3.2:3b"].category, "chat_only")

    def test_vision_payload_builders_and_anthropic_headers(self) -> None:
        from unittest.mock import patch
        from microduck.providers import (
            ANTHROPIC_VERSION,
            ModelSelectionRef,
            ProviderConfig,
            build_anthropic_payload,
            build_gemini_payload,
            build_openai_compat_payload,
            call_unified_model,
            classify_http_error_de,
        )
        from microduck.secrets_dpapi import WindowsSecretStore

        img = "AQIDBA=="
        # Anthropic Base64 image block
        ap = build_anthropic_payload("claude-sonnet-4-20250514", "Sys", [], "Was siehst du?", image_b64=img)
        self.assertEqual(ap["model"], "claude-sonnet-4-20250514")
        self.assertEqual(ap["system"], "Sys")
        self.assertEqual(ap["messages"][-1]["content"][0]["type"], "image")
        self.assertEqual(ap["messages"][-1]["content"][0]["source"]["type"], "base64")
        self.assertEqual(ap["messages"][-1]["content"][0]["source"]["data"], img)

        # OpenAI-compat data-URL image_url block
        op = build_openai_compat_payload("openai", "gpt-6.1-terra", "Sys", [], "Was siehst du?", image_b64=img)
        self.assertEqual(op["messages"][-1]["content"][1]["type"], "image_url")
        self.assertEqual(op["messages"][-1]["content"][1]["image_url"]["url"], f"data:image/jpeg;base64,{img}")

        # Gemini inline_data block
        gp = build_gemini_payload("Sys", [], "Was siehst du?", image_b64=img)
        self.assertEqual(gp["contents"][-1]["parts"][1]["inline_data"]["data"], img)

        # German HTTP error messages
        for code in (401, 403, 404, 429, 503):
            reason, msg = classify_http_error_de("anthropic", code)
            self.assertTrue(reason.startswith("http_"))
            self.assertIn(str(code), msg)

        # Verify live call_unified_model sends exact Anthropic endpoint & headers
        captured: dict = {}

        class _FakeResp:
            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

            def read(self):
                return json.dumps({"content": [{"type": "text", "text": "Das ist ein gelbes Häferl!"}]}).encode("utf-8")

        def _fake_urlopen(req, timeout=25):
            captured["url"] = req.full_url
            captured["headers"] = dict(req.header_items())
            captured["body"] = json.loads(req.data.decode("utf-8"))
            return _FakeResp()

        with tempfile.TemporaryDirectory() as td:
            sec = WindowsSecretStore(Path(td) / "s.dpapi")
            sec.set_secret("anthropic_api_key", "sk-ant-test-1234567890")
            cfg = ProviderConfig(provider="anthropic", base_url="https://api.anthropic.com/v1")
            target = ModelSelectionRef(provider="anthropic", model_id="claude-sonnet-4-20250514", supports_vision=True)
            with patch("urllib.request.urlopen", side_effect=_fake_urlopen):
                reply, meta = call_unified_model(cfg, target, sec, "Du bist Microduck.", [], "Was ist das?", image_b64=img, allow_cloud=True)
            self.assertTrue(meta["ok"])
            self.assertEqual(reply, "Das ist ein gelbes Häferl!")
            self.assertEqual(captured["url"], "https://api.anthropic.com/v1/messages")
            lower_hdrs = {k.lower(): v for k, v in captured["headers"].items()}
            self.assertEqual(lower_hdrs["anthropic-version"], ANTHROPIC_VERSION)
            self.assertEqual(lower_hdrs["x-api-key"], "sk-ant-test-1234567890")
            self.assertEqual(captured["body"]["messages"][-1]["content"][0]["source"]["data"], img)

    def test_split_audio_vs_vision_routing_and_offline_guard(self) -> None:
        from unittest.mock import patch

        calls: list[tuple[str, str, bool]] = []

        def _fake_call(config, target, secrets, system_prompt, history, user_text, image_b64=None, allow_cloud=False):
            if target.provider != "local_lan" and not allow_cloud:
                return "Offline-Schutz", {"ok": False, "reason": "cloud_disabled", "provider": target.provider, "model": target.model_id}
            calls.append((target.provider, target.model_id, bool(image_b64)))
            return f"ok:{target.provider}:{target.model_id}", {"ok": True, "provider": target.provider, "model": target.model_id, "latency_ms": 12.0}

        with tempfile.TemporaryDirectory() as td:
            ctrl = MicroduckController(Path(td) / "m.sqlite3", Path(td) / "s.dpapi")
            res = ctrl.set_routing(
                {
                    "voice_chat_model": {"provider": "groq", "model_id": "llama-3.3-70b-versatile"},
                    "vision_model": {"provider": "anthropic", "model_id": "claude-sonnet-4-20250514", "supports_vision": True},
                    "live_vision_bridge_mode": "vision_model_snapshot",
                }
            )
            self.assertTrue(res["ok"])

            # Offline guard (allow_cloud=False) blocks BOTH voice_chat and vision cloud models!
            r_blk_chat = ctrl.handle_utterance("Hallo Ente", "user_ui")
            self.assertFalse(r_blk_chat["meta"]["ok"])
            self.assertEqual(r_blk_chat["meta"]["reason"], "cloud_disabled")
            self.assertEqual(r_blk_chat["meta"]["routing_role"], "voice_chat")

            r_blk_vis = ctrl.handle_utterance("Was halte ich da?", "user_ui", image_b64="AQID")
            self.assertFalse(r_blk_vis["meta"]["ok"])
            self.assertEqual(r_blk_vis["meta"]["reason"], "cloud_disabled")
            self.assertEqual(r_blk_vis["meta"]["routing_role"], "vision")

            # Opt-in cloud -> dialog routes to Groq, vision routes to Anthropic!
            ctrl.allow_cloud = True
            with patch("microduck.app.call_unified_model", side_effect=_fake_call):
                r_chat = ctrl.handle_utterance("Wie geht es dir?", "user_ui")
                r_vis = ctrl.handle_utterance("Was siehst du hier?", "user_ui", image_b64="AQID")
            self.assertEqual(r_chat["meta"]["routing_role"], "voice_chat")
            self.assertEqual(r_vis["meta"]["routing_role"], "vision")
            self.assertEqual(calls, [("groq", "llama-3.3-70b-versatile", False), ("anthropic", "claude-sonnet-4-20250514", True)])
            ctrl.memory.close()

    def test_pollen_setup_code_parser_and_noise_nnpsk0_handshake(self) -> None:
        import socket
        import threading
        from microduck.pollen_noise import (
            CRYPTOGRAPHY_AVAILABLE,
            MSG_PING,
            MSG_PONG,
            NoiseNNpsk0Initiator,
            NoiseNNpsk0Responder,
            NoiseNNpsk0Session,
            PollenSetupCodeParser,
            decode_audio_frame,
            encode_audio_frame,
            verify_audio_9446,
            verify_lane_9444,
        )

        hex64 = "0123456789abcdef" * 4
        p1 = PollenSetupCodeParser.parse(f"md1:duck-ab12:{hex64}")
        self.assertIsNotNone(p1)
        assert p1 is not None
        self.assertEqual(p1.robot_id, "duck-ab12")
        self.assertEqual(len(p1.psk), 32)
        self.assertEqual(p1.canonical_code, f"md1:duck-ab12:{hex64}")

        # With 18-digit box serial prefix
        p2 = PollenSetupCodeParser.parse(f"123456789012345678:md1:duck-ab12:{hex64}")
        self.assertIsNotNone(p2)
        assert p2 is not None
        self.assertEqual(p2.canonical_code, p1.canonical_code)

        # Invalid codes rejected
        for bad in ("", "md1:duck:1234", "12345:md1:duck-ab12:" + hex64, f"md2:duck-ab12:{hex64}", f"md1:duck space:{hex64}"):
            self.assertIsNone(PollenSetupCodeParser.parse(bad))

        self.assertTrue(CRYPTOGRAPHY_AVAILABLE, "cryptography expected in test environment")

        # 1. Pure in-memory Noise NNpsk0 Initiator <-> Responder handshake + bidirectional seal/open
        init_state, msg1 = NoiseNNpsk0Initiator.begin(p1.psk, p1.robot_id)
        self.assertEqual(len(msg1), 48)
        resp_state, msg2 = NoiseNNpsk0Responder.respond(p1.psk, p1.robot_id, msg1)
        self.assertEqual(len(msg2), 48)
        client_sess, proof = init_state.finish(msg2)
        robot_sess, ready = resp_state.verify_client_confirm(proof)
        self.assertEqual(client_sess.open(ready), b"microduck robot confirmed v1")

        ct = client_sess.seal(b"quak-over-noise")
        self.assertEqual(robot_sess.open(ct), b"quak-over-noise")
        ct2 = robot_sess.seal(b"antwort-von-ente")
        self.assertEqual(client_sess.open(ct2), b"antwort-von-ente")

        # Wrong PSK or wrong robot_id must fail authentication!
        wrong_psk = bytes([b ^ 0xFF for b in p1.psk])
        with self.assertRaises(Exception):
            NoiseNNpsk0Responder.respond(wrong_psk, p1.robot_id, msg1)
        with self.assertRaises(Exception):
            NoiseNNpsk0Responder.respond(p1.psk, "duck-other", msg1)

        # 2. Loopback TCP self-test for verify_lane_9444 & verify_audio_9446
        def _run_mock_lane_server(srv: socket.socket) -> None:
            conn, _ = srv.accept()
            with conn:
                sess = NoiseNNpsk0Session.robot_handshake(conn, p1.psk, p1.robot_id)
                req_pt = sess.open(NoiseNNpsk0Session.read_record(conn)).decode("utf-8")
                req_obj = json.loads(req_pt.strip())
                resp_bytes = (json.dumps({"jsonrpc": "2.0", "id": req_obj["id"], "result": {"posture": "sitting"}}) + "\n").encode("utf-8")
                NoiseNNpsk0Session.write_record(conn, sess.seal(resp_bytes))

        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as srv_lane:
            srv_lane.bind(("127.0.0.1", 0))
            srv_lane.listen(1)
            port_lane = srv_lane.getsockname()[1]
            t = threading.Thread(target=_run_mock_lane_server, args=(srv_lane,), daemon=True)
            t.start()
            lane_res = verify_lane_9444("127.0.0.1", p1, port=port_lane, timeout=3.0)
            t.join(timeout=2.0)
        self.assertTrue(lane_res["ok"], lane_res)
        self.assertEqual(lane_res["rpc_reply"]["result"]["posture"], "sitting")

        def _run_mock_audio_server(srv: socket.socket) -> None:
            conn, _ = srv.accept()
            with conn:
                sess = NoiseNNpsk0Session.robot_handshake(conn, p1.psk, p1.robot_id)
                mtype, _, _ = decode_audio_frame(sess.open(NoiseNNpsk0Session.read_record(conn)))
                if mtype == MSG_PING:
                    NoiseNNpsk0Session.write_record(conn, sess.seal(encode_audio_frame(MSG_PONG)))

        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as srv_aud:
            srv_aud.bind(("127.0.0.1", 0))
            srv_aud.listen(1)
            port_aud = srv_aud.getsockname()[1]
            t2 = threading.Thread(target=_run_mock_audio_server, args=(srv_aud,), daemon=True)
            t2.start()
            aud_res = verify_audio_9446("127.0.0.1", p1, port=port_aud, timeout=3.0)
            t2.join(timeout=2.0)
        self.assertTrue(aud_res["ok"], aud_res)
        self.assertTrue(aud_res["pong"])

    def test_secret_exclusion_across_all_7_providers_in_mduck_export(self) -> None:
        from microduck.memory import decrypt_bundle
        from microduck.secrets_dpapi import KEYED_PROVIDERS, ROBOT_SETUP_CODE_KEY

        hex64 = "abcdef0123456789" * 4
        setup_code = f"md1:duck-test:{hex64}"
        with tempfile.TemporaryDirectory() as td:
            ctrl = MicroduckController(Path(td) / "m.sqlite3", Path(td) / "s.dpapi")
            sentinel_values: list[str] = [setup_code]
            for idx, prov in enumerate(KEYED_PROVIDERS):
                val = f"SUPER_SECRET_{prov.upper()}_{idx}_9876543210"
                sentinel_values.append(val)
                ctrl.secrets.set_secret(f"{prov}_api_key", val)
            ctrl.save_pairing(setup_code, robot_ip="192.168.1.99", robot_name="duck-test")

            # Also test defensive filtering even if a rogue secret-like pref key existed
            ctrl.memory.set_pref("rogue_api_key", "SHOULD_NEVER_EXPORT_XYZ")
            sentinel_values.append("SHOULD_NEVER_EXPORT_XYZ")

            st = ctrl.secrets.status()
            for prov in KEYED_PROVIDERS:
                self.assertTrue(st[f"{prov}_configured"])
                self.assertNotIn("9876543210", st[f"{prov}_masked"])
            self.assertTrue(st["robot_setup_code_configured"])
            self.assertNotIn(hex64, json.dumps(st))

            blob = ctrl.memory.export_encrypted("syncpass123")
            decrypted = decrypt_bundle(blob, "syncpass123")
            dumped = json.dumps(decrypted)
            for secret_val in sentinel_values:
                self.assertNotIn(secret_val, dumped)
            self.assertIn("api_keys", decrypted["excluded_by_policy"])
            self.assertIn("robot_pairing_keys", decrypted["excluded_by_policy"])
            self.assertIn("person_profiles", decrypted["excluded_by_policy"])
            ctrl.memory.close()

    def test_v20_discovery_qr_ssh_helpers_and_persistence(self) -> None:
        from microduck.discovery import diagnose_ports
        from microduck.qr_decode import decode_qr_image_b64
        from microduck.ssh_bridge_wizard import (
            RUNTIME_BIN_PATH,
            RUNTIME_UNIT_PATH,
            build_runtime_systemd_unit,
            format_ssh_sha256_fingerprint,
            poll_port_22,
        )

        # Port diagnostics with missing IP & loopback
        d_empty = diagnose_ports("", has_setup_code=False)
        self.assertFalse(d_empty["ok"])
        self.assertTrue(d_empty["hints_de"])

        # QR decoder handles empty / missing cv2 gracefully without crashing
        qr_res = decode_qr_image_b64("")
        self.assertFalse(qr_res["ok"])
        self.assertTrue(qr_res["message_de"])

        # SSH helpers produce valid SHA256 TOFU fingerprint & RAM-only /run/ unit
        fp = format_ssh_sha256_fingerprint(b"sample-host-key-blob")
        self.assertTrue(fp.startswith("SHA256:"))
        self.assertFalse(fp.endswith("="))
        unit = build_runtime_systemd_unit(9446)
        self.assertIn(RUNTIME_BIN_PATH, unit)
        self.assertIn("/run/microduck-audio-bridge/", RUNTIME_BIN_PATH)
        self.assertTrue(RUNTIME_UNIT_PATH.startswith("/run/systemd/system/"))
        p22 = poll_port_22("")
        self.assertFalse(p22["ok"])

        # Persistence of v2.0 preferences across controller restart
        with tempfile.TemporaryDirectory() as td:
            db = Path(td) / "v2.sqlite3"
            sec = Path(td) / "v2.dpapi"
            c1 = MicroduckController(db, sec)
            self.assertFalse(c1.onboarding_completed)
            c1.onboarding_completed = True
            c1.memory.set_pref("onboarding_completed", True)
            c1.save_provider_config("local_lan", "http://192.168.1.40:11434/v1", enabled=True)
            c1.set_routing({"voice_chat_model": {"provider": "mistral", "model_id": "mistral-small-latest"}})
            c1.memory.close()

            c2 = MicroduckController(db, sec)
            self.assertTrue(c2.onboarding_completed)
            self.assertEqual(c2.provider_configs["local_lan"].base_url, "http://192.168.1.40:11434/v1")
            self.assertEqual(c2.routing_config.voice_chat_model.provider, "mistral")
            self.assertEqual(c2.routing_config.voice_chat_model.model_id, "mistral-small-latest")
            c2.memory.close()

    def test_v20_http_api_endpoints_and_ui_serving(self) -> None:
        from http.server import ThreadingHTTPServer
        import threading
        import urllib.request
        from microduck.app import make_handler
        from microduck.secrets_dpapi import KEYED_PROVIDERS

        with tempfile.TemporaryDirectory() as td:
            ctrl = MicroduckController(Path(td) / "http.sqlite3", Path(td) / "http.dpapi")
            token = "test-csrf-token-v20"
            srv = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(ctrl, token))
            port = srv.server_port
            t = threading.Thread(target=srv.serve_forever, daemon=True)
            t.start()
            try:
                base = f"http://127.0.0.1:{port}"
                # GET / returns UI HTML with CSRF injected & unified settings / dialogs present
                html = urllib.request.urlopen(f"{base}/", timeout=5).read().decode("utf-8")
                self.assertIn(token, html)
                self.assertIn("onboardingDialog", html)
                self.assertIn("settingsPane-v3_connect", html)
                self.assertIn("routeVisionModel", html)

                def _post(payload: dict) -> dict:
                    req = urllib.request.Request(
                        f"{base}/api",
                        data=json.dumps(payload).encode("utf-8"),
                        headers={"Content-Type": "application/json", "X-Microduck-Token": token},
                        method="POST",
                    )
                    with urllib.request.urlopen(req, timeout=5) as resp:
                        return json.loads(resp.read().decode("utf-8"))

                # Onboarding complete & reset
                self.assertTrue(_post({"op": "onboarding_complete"})["onboarding_completed"])
                self.assertFalse(_post({"op": "onboarding_reset"})["onboarding_completed"])

                # Save API keys across all 7 keyed providers
                for prov in KEYED_PROVIDERS:
                    res = _post({"op": "save_api_key", "provider": prov, "api_key": f"key-{prov}-12345678"})
                    self.assertTrue(res["ok"])
                    self.assertTrue(res["secrets"][f"{prov}_configured"])

                # Save provider config & reject public plain HTTP
                self.assertTrue(_post({"op": "save_provider_config", "provider": "local_lan", "base_url": "http://127.0.0.1:11434/v1"})["ok"])
                self.assertFalse(_post({"op": "save_provider_config", "provider": "local_lan", "base_url": "http://8.8.8.8:11434/v1"})["ok"])

                # Offline guard on test_provider for cloud
                tr = _post({"op": "test_provider", "provider": "anthropic"})
                self.assertFalse(tr["ok"])
                self.assertEqual(tr["reason"], "offline_guard")

                # Set split routing
                sr = _post({
                    "op": "set_routing",
                    "voice_chat_model": {"provider": "openrouter", "model_id": "meta-llama/llama-3.3-70b"},
                    "vision_model": {"provider": "anthropic", "model_id": "claude-sonnet-4-20250514", "supports_vision": True},
                })
                self.assertTrue(sr["ok"])

                # Save pairing & check status does not leak setup code
                hex64 = "1122334455667788" * 4
                pr = _post({"op": "save_pairing", "setup_code": f"md1:duck-http:{hex64}", "robot_ip": "192.168.1.55"})
                self.assertTrue(pr["ok"])
                status = json.loads(urllib.request.urlopen(f"{base}/api/status", timeout=5).read().decode("utf-8"))
                self.assertTrue(status["secrets"]["robot_setup_code_configured"])
                self.assertNotIn(hex64, json.dumps(status))

                # Graceful QR / port / SSH endpoints
                self.assertFalse(_post({"op": "decode_qr_frame", "image_b64": ""})["ok"])
                pp = _post({"op": "probe_ports", "robot_ip": "127.0.0.1"})
                self.assertTrue(pp["ok"])
                self.assertIn("9444", pp["ports"])
                self.assertIn("9443", pp["ports"])
                self.assertIn("9446", pp["ports"])
                self.assertTrue(pp["hints_de"])
                p22 = _post({"op": "ssh_poll_port22", "robot_ip": "127.0.0.1"})
                self.assertTrue(p22["ok"])
                self.assertIn("port_22_open", p22)
            finally:
                srv.shutdown()
                srv.server_close()
                t.join(timeout=2)
                ctrl.memory.close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
