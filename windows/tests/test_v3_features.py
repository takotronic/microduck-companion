"""Comprehensive v3.0 test suite for Microduck Windows Full-Stack features (T01–T45 Windows scope).

Includes pure-Python ONNX protobuf generation verified through real `onnxruntime.InferenceSession`:
  - Valid (1, 61) -> (1, 14) float32 policy
  - Valid (1, 65) -> (1, 15) mouth-v1 float32 policy (model_api=3)
  - Valid recurrent (1, 61) + h_in/c_in -> (1, 14) policy (model_api=2)
  - Invalid (1, 61) -> (1, 15) mismatched shape policy
  - Dead / constant-output network (fails smoke-run max_diff >= 1e-9)
  - Non-float32 (float64) network (rejected)
"""
from __future__ import annotations

import base64
import hashlib
from http.server import ThreadingHTTPServer
import json
from pathlib import Path
import socket
import struct
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch
import urllib.request

ROOT = Path(__file__).resolve().parent.parent.parent
sys.path.insert(0, str(ROOT / "windows"))

import numpy as np
import onnxruntime as ort

from microduck.app import MicroduckController, make_handler
from microduck.attention_tracker import (
    AttentionMode,
    GazeParams,
    SmoothFaceGazeController,
    parse_native_follow_state,
)
from microduck.memory import MemoryStore
from microduck.pollen_noise import NoiseNNpsk0Session, PollenSetupCodeParser
from microduck.robot_capabilities import (
    ControlPriority,
    ControlPriorityArbiter,
    OfflineCapabilityAdapter,
    RobotCapabilityDiscovery,
    RobotSettingsManager,
    SavedDuckStore,
    generate_robotctl_list_command,
    generate_robotctl_set_command,
)
from microduck.safety import OperatingLevel, Posture
from microduck.skill_hub import (
    LOCAL_SEQUENCE_BADGE_DE,
    ControllerConfigManager,
    HuggingFaceSkillCatalog,
    SkillManager,
    SkillSecurityValidator,
    VisualSequenceStore,
    load_controller_spec,
    load_policy_contract,
    resolve_preview_media,
)


# ──────────────────────────────────────────────────────────────────────────────
# Pure-Python minimal ONNX Protobuf builder (no external `onnx` package needed!)
# Validated directly by real `onnxruntime.InferenceSession`.
# ──────────────────────────────────────────────────────────────────────────────
def _pb_varint(n: int) -> bytes:
    if n < 0:
        n &= (1 << 64) - 1
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out.append(b | 0x80)
        else:
            out.append(b)
            break
    return bytes(out)


def _pb_field_varint(field_no: int, val: int) -> bytes:
    return _pb_varint((field_no << 3) | 0) + _pb_varint(val)


def _pb_field_bytes(field_no: int, data: bytes) -> bytes:
    return _pb_varint((field_no << 3) | 2) + _pb_varint(len(data)) + data


def _pb_field_str(field_no: int, s: str) -> bytes:
    return _pb_field_bytes(field_no, s.encode("utf-8"))


def _onnx_value_info(name: str, dims: list[int], elem_type: int = 1) -> bytes:
    """elem_type: 1 = FLOAT (float32), 11 = DOUBLE (float64)."""
    shape_proto = b"".join(_pb_field_bytes(1, _pb_field_varint(1, d)) for d in dims)
    tensor_type = _pb_field_varint(1, elem_type) + _pb_field_bytes(2, shape_proto)
    type_proto = _pb_field_bytes(1, tensor_type)
    return _pb_field_str(1, name) + _pb_field_bytes(2, type_proto)


def _onnx_tensor(name: str, arr: np.ndarray, elem_type: int = 1) -> bytes:
    # TensorProto: dims(1), data_type(2), name(8), raw_data(9)
    parts = [
        *(_pb_field_varint(1, int(d)) for d in arr.shape),
        _pb_field_varint(2, elem_type),
        _pb_field_str(8, name),
        _pb_field_bytes(9, arr.tobytes()),
    ]
    return b"".join(parts)


def _onnx_node(op_type: str, inputs: list[str], outputs: list[str], name: str = "") -> bytes:
    parts = [
        *(_pb_field_str(1, i) for i in inputs),
        *(_pb_field_str(2, o) for o in outputs),
        _pb_field_str(4, op_type),
    ]
    if name:
        parts.append(_pb_field_str(3, name))
    return b"".join(parts)


def build_synthetic_onnx_policy(
    obs_len: int,
    action_len: int,
    *,
    constant_dead: bool = False,
    double_dtype: bool = False,
    recurrent: bool = False,
) -> bytes:
    """Construct a real, valid ONNX IR v7 / opset 13 MatMul(+Add) policy model in pure Python."""
    elem_type = 11 if double_dtype else 1
    np_dtype = np.float64 if double_dtype else np.float32
    rng = np.random.default_rng(42)
    if constant_dead:
        weights = np.zeros((obs_len, action_len), dtype=np_dtype)
    else:
        weights = rng.uniform(-0.5, 0.5, size=(obs_len, action_len)).astype(np_dtype)
    bias = np.full((1, action_len), 0.1, dtype=np_dtype)

    nodes = [
        _onnx_node("MatMul", ["obs", "W"], ["mm_out"], "mm"),
        _onnx_node("Add", ["mm_out", "B"], ["action"], "add_b"),
    ]
    initializers = [_onnx_tensor("W", weights, elem_type), _onnx_tensor("B", bias, elem_type)]
    inputs = [_onnx_value_info("obs", [1, obs_len], elem_type)]
    outputs = [_onnx_value_info("action", [1, action_len], elem_type)]

    if recurrent:
        inputs.append(_onnx_value_info("h_in", [1, 8], elem_type))
        inputs.append(_onnx_value_info("c_in", [1, 8], elem_type))
        outputs.append(_onnx_value_info("h_out", [1, 8], elem_type))
        outputs.append(_onnx_value_info("c_out", [1, 8], elem_type))
        nodes.append(_onnx_node("Identity", ["h_in"], ["h_out"], "id_h"))
        nodes.append(_onnx_node("Identity", ["c_in"], ["c_out"], "id_c"))

    graph = b"".join(
        [
            *(_pb_field_bytes(1, n) for n in nodes),
            _pb_field_str(2, f"microduck_policy_{obs_len}_{action_len}"),
            *(_pb_field_bytes(5, init) for init in initializers),
            *(_pb_field_bytes(11, inp) for inp in inputs),
            *(_pb_field_bytes(12, out) for out in outputs),
        ]
    )
    opset = _pb_field_str(1, "") + _pb_field_varint(2, 13)
    model = (
        _pb_field_varint(1, 7)       # ir_version = 7
        + _pb_field_bytes(7, graph)  # graph
        + _pb_field_bytes(8, opset)  # opset_import
    )
    return model


class V3CapabilitiesSettingsAndPriorityTests(unittest.TestCase):
    def test_t02_t41_saved_duck_store_strict_per_duck_isolation(self) -> None:
        mem = MemoryStore(":memory:")
        store = SavedDuckStore(mem)

        duck_a = store.upsert_duck(duck_id="duck-alpha", name="Ente Wohnzimmer", ip="192.168.1.21", serial="111111111111111111", select=True)
        duck_b = store.upsert_duck(duck_id="duck-beta", name="Ente Büro", ip="192.168.1.22", serial="222222222222222222", select=False)
        self.assertEqual(store.get_active_duck_id(), "duck-alpha")

        # Mutate settings, favorites, profiles on Duck A
        settings_mgr = RobotSettingsManager(store)
        settings_mgr.set_setting("duck-alpha", "robot.volume", 35)
        settings_mgr.set_setting("duck-beta", "robot.volume", 95)

        store.set_duck_field("duck-alpha", "favorite_skills", ["excited"])
        store.set_duck_field("duck-beta", "favorite_skills", ["ground_pick", "yes"])

        pad_mgr = ControllerConfigManager(store)
        pad_mgr.save_custom_profile("duck-alpha", "MeinAlphaProfil", {"a": "sit_toggle", "b": "excited", "x": "yes", "y": "no", "lb": "", "rb": ""})

        # Verify strict isolation between Duck A and Duck B
        self.assertEqual(settings_mgr.get_values("duck-alpha")["robot.volume"], 35)
        self.assertEqual(settings_mgr.get_values("duck-beta")["robot.volume"], 95)
        self.assertEqual(store.get_duck("duck-alpha")["favorite_skills"], ["excited"])
        self.assertEqual(store.get_duck("duck-beta")["favorite_skills"], ["ground_pick", "yes"])
        alpha_profiles = {p["name"] for p in pad_mgr.list_profiles("duck-alpha")["profiles"]}
        beta_profiles = {p["name"] for p in pad_mgr.list_profiles("duck-beta")["profiles"]}
        self.assertIn("MeinAlphaProfil", alpha_profiles)
        self.assertNotIn("MeinAlphaProfil", beta_profiles)

        # Switching active duck updates active_duck_id cleanly
        store.select_duck("duck-beta")
        self.assertEqual(store.get_active_duck_id(), "duck-beta")
        self.assertTrue(store.delete_duck("duck-alpha"))
        self.assertEqual(len([d for d in store.list_ducks() if d["duck_id"] == "duck-alpha"]), 0)
        mem.close()

    def test_control_priority_arbiter_7_levels_and_2_5s_manual_lock(self) -> None:
        arb = ControlPriorityArbiter(manual_lock_s=2.5)
        t0 = 100.0

        # Tracking gets control when free
        self.assertTrue(arb.request_control(ControlPriority.TRACKING, "gaze", now=t0)["granted"])
        # AI (7) cannot preempt Tracking (5)
        res_ai = arb.request_control(ControlPriority.AI_AGENT, "chat_move", now=t0 + 0.1)
        self.assertFalse(res_ai["granted"])
        self.assertEqual(res_ai["blocked_by"], int(ControlPriority.TRACKING))

        # Manual (3) immediately preempts Tracking (5) and engages 2.5s lock
        res_man = arb.notify_manual_input("joystick", now=t0 + 0.2)
        self.assertTrue(res_man["granted"])
        self.assertTrue(res_man["preempted"])

        # During 2.5 s lock, Skill (4), Tracking (5), Autonomous (6), AI (7) are all blocked!
        for prio in (ControlPriority.SKILL, ControlPriority.TRACKING, ControlPriority.AUTONOMOUS, ControlPriority.AI_AGENT):
            blk = arb.request_control(prio, "blocked", now=t0 + 1.5)
            self.assertFalse(blk["granted"])
            self.assertEqual(blk["reason"], "manual_override_lock")

        # After 2.5 s lock expires (t0 + 0.2 + 2.5 = 102.7), Tracking can resume cleanly
        self.assertTrue(arb.request_control(ControlPriority.TRACKING, "gaze_resume", now=t0 + 2.8)["granted"])

        # Emergency STOP (2) preempts everything and latches until cleared
        self.assertTrue(arb.trigger_emergency_stop("STOPP", now=t0 + 3.0)["granted"])
        self.assertFalse(arb.notify_manual_input("joystick", now=t0 + 3.1)["granted"])
        arb.clear_emergency(now=t0 + 3.2)
        self.assertTrue(arb.notify_manual_input("joystick", now=t0 + 3.3)["granted"])

        # Hardware safety (1) overrides even Emergency Stop and Manual
        self.assertTrue(arb.trigger_hardware_safety("Overheat", now=t0 + 3.4)["granted"])
        self.assertFalse(arb.notify_manual_input("joystick", now=t0 + 3.5)["granted"])
        arb.clear_hardware_safety(now=t0 + 3.6)
        self.assertTrue(arb.notify_manual_input("joystick", now=t0 + 3.7)["granted"])

    def test_capability_discovery_real_noise_rpc_and_offline_adapter(self) -> None:
        # 1. Offline adapter works out of the box
        disc = RobotCapabilityDiscovery(OfflineCapabilityAdapter(model_api=3))
        cap_off = disc.discover()
        self.assertTrue(cap_off["ok"])
        self.assertTrue(cap_off["is_simulated"])
        self.assertEqual(cap_off["model_api"], 3)
        self.assertTrue(cap_off["supports_mouth_v1"])
        self.assertTrue(cap_off["supports_native_follow"])
        self.assertGreaterEqual(len(cap_off["skills"]), 5)

        # 2. Real Noise_NNpsk0 loopback server answering all 7 discovery RPCs
        hex64 = "0123456789abcdef" * 4
        code_str = f"md1:duck-live:{hex64}"
        parsed = PollenSetupCodeParser.parse(code_str)
        assert parsed is not None
        adapter = OfflineCapabilityAdapter(model_api=2)

        def _serve_n(srv: socket.socket, count: int) -> None:
            for _ in range(count):
                conn, _ = srv.accept()
                with conn:
                    sess = NoiseNNpsk0Session.robot_handshake(conn, parsed.psk, parsed.robot_id)
                    raw = sess.open(NoiseNNpsk0Session.read_record(conn)).decode("utf-8")
                    req = json.loads(raw.strip())
                    ans = adapter.call(req["method"], req.get("params"))
                    res_payload = ans.get("result", {})
                    if req["method"] == "system.info":
                        res_payload = {"hostname": "duck-live", "firmware": "0.27.0", "is_simulated": False}
                    reply = (json.dumps({"jsonrpc": "2.0", "id": req["id"], "result": res_payload}) + "\n").encode("utf-8")
                    NoiseNNpsk0Session.write_record(conn, sess.seal(reply))

        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as srv:
            srv.bind(("127.0.0.1", 0))
            srv.listen(8)
            port = srv.getsockname()[1]
            t = threading.Thread(target=_serve_n, args=(srv, len(RobotCapabilityDiscovery.RPC_METHODS)), daemon=True)
            t.start()
            cap_live = disc.discover(ip="127.0.0.1", setup_code=code_str, port=port, timeout=3.0)
            t.join(timeout=3.0)

        self.assertTrue(cap_live["ok"])
        self.assertFalse(cap_live["is_simulated"])
        self.assertEqual(cap_live["model_api"], 2)
        self.assertFalse(cap_live["supports_mouth_v1"])
        self.assertTrue(cap_live["supports_recurrent"])
        self.assertEqual(cap_live["firmware_version"], "0.27.0")

    def test_settings_manager_rpc_readback_conflicts_reset_and_safe_ssh_cmds(self) -> None:
        mem = MemoryStore(":memory:")
        store = SavedDuckStore(mem)
        mgr = RobotSettingsManager(store)
        adapter = OfflineCapabilityAdapter(model_api=3)

        # RPC write + read-back verification for volume and mode
        r_vol = mgr.set_setting(None, "robot.volume", 65, rpc_caller=adapter.call)
        self.assertTrue(r_vol["ok"])
        self.assertTrue(r_vol["rpc_written"])
        self.assertTrue(r_vol["verified"])
        self.assertEqual(r_vol["readback_value"], 65)
        self.assertFalse(r_vol["readback_conflict"])

        # Out-of-bounds value rejected
        self.assertFalse(mgr.set_setting(None, "robot.volume", 150, rpc_caller=adapter.call)["ok"])

        # Read-back mismatch conflict detection
        def _mismatch_rpc(method: str, params=None):
            if method == "robot.setVolume":
                return {"ok": True, "result": {"volume": 40}}
            if method == "robot.volume":
                return {"ok": True, "result": {"volume": 80}}  # Hardware stuck at 80!
            return adapter.call(method, params)

        r_mm = mgr.set_setting(None, "robot.volume", 40, rpc_caller=_mismatch_rpc)
        self.assertTrue(r_mm["ok"])
        self.assertTrue(r_mm["readback_conflict"])
        self.assertFalse(r_mm["verified"])

        # safety_confirm gate blocks follow.walk=True without confirmation
        r_blk = mgr.set_setting(None, "follow.walk", True, safety_confirmed=False)
        self.assertFalse(r_blk["ok"])
        self.assertEqual(r_blk["error"], "safety_confirmation_required")

        # Confirmed follow.walk=True while follow.enabled=False triggers conflict detection & safe SSH command
        r_ok = mgr.set_setting(None, "follow.walk", True, safety_confirmed=True)
        self.assertTrue(r_ok["ok"])
        self.assertEqual(r_ok["ssh_command"], "sudo robotctl configure follow.walk true")
        conflict_ids = [c["id"] for c in r_ok["conflicts"]]
        self.assertIn("follow_walk_without_enabled", conflict_ids)

        # Single-key reset restores default (False) and clears conflict
        r_rst = mgr.reset_setting(None, "follow.walk")
        self.assertTrue(r_rst["ok"])
        self.assertFalse(r_rst["value"])
        self.assertEqual(r_rst["conflicts"], [])

        # Safe robotctl commands & shell injection protection
        self.assertEqual(generate_robotctl_list_command(), "robotctl configure --list --json")
        self.assertEqual(generate_robotctl_set_command("media.quality", "720p30"), "sudo robotctl configure media.quality 720p30")
        with self.assertRaises(ValueError):
            generate_robotctl_set_command("follow.enabled; rm -rf /", True)
        with self.assertRaises(ValueError):
            generate_robotctl_set_command("media.quality", "720p30; whoami")
        mem.close()


class V3AttentionTrackerTests(unittest.TestCase):
    def test_attention_modes_walk_safety_hysteresis_return_and_t45_no_biometrics(self) -> None:
        arb = ControlPriorityArbiter(manual_lock_s=2.5)
        gaze = SmoothFaceGazeController(arb, GazeParams(deadzone_pct=6.0, max_angular_speed=0.65, pause_interval_s=0.0, lost_return_delay_s=1.0))

        # 1. walk=True strictly forbidden in look_at_me & watch_* modes!
        for head_mode in (AttentionMode.LOOK_AT_ME, AttentionMode.WATCH_PEOPLE, AttentionMode.WATCH_DUCKS, AttentionMode.WATCH_ALL):
            blk = gaze.set_mode(head_mode, walk_enabled=True, walk_confirmed=True)
            self.assertFalse(blk["ok"])
            self.assertEqual(blk["error"], "walk_forbidden_in_head_mode")

        # 2. follow_me requires explicit walk_confirmed=True for walk=True
        blk_f = gaze.set_mode(AttentionMode.FOLLOW_ME, walk_enabled=True, walk_confirmed=False)
        self.assertFalse(blk_f["ok"])
        self.assertEqual(blk_f["error"], "walk_confirmation_required")
        ok_f = gaze.set_mode(AttentionMode.FOLLOW_ME, walk_enabled=True, walk_confirmed=True)
        self.assertTrue(ok_f["ok"])
        self.assertTrue(ok_f["walk_enabled"])

        # 3. Switch to look_at_me -> walk is strictly False, deadzone holds center, off-center tracks smoothly
        self.assertTrue(gaze.set_mode(AttentionMode.LOOK_AT_ME)["ok"])
        self.assertFalse(gaze.walk_enabled)

        # Deadzone hold: target near center (cx=0.51, cy=0.50) produces zero movement
        s_dz = gaze.step([{"track_id": "p1", "kind": "face", "cx": 0.51, "cy": 0.50, "w": 0.2, "h": 0.2, "name": "SECRET_NAME", "embedding": [0.1, 0.2]}], dt=0.1, now=10.0)
        self.assertEqual(s_dz["phase"], "deadzone_hold")
        self.assertEqual(s_dz["head"]["head_yaw"], 0.0)
        # T45: No biometric data stored or emitted!
        self.assertEqual(s_dz["biometric_profiles"], 0)
        self.assertNotIn("SECRET_NAME", json.dumps(s_dz))
        self.assertNotIn("embedding", json.dumps(s_dz))

        # Off-center tracking moves yaw smoothly within speed limit
        prev_yaw = 0.0
        for i in range(1, 8):
            st = gaze.step([{"track_id": "p1", "kind": "face", "cx": 0.85, "cy": 0.35, "w": 0.2, "h": 0.2}], dt=0.1, now=10.0 + i * 0.1)
            step_delta = abs(st["head"]["head_yaw"] - prev_yaw)
            self.assertLessEqual(step_delta, 0.65 * 0.1 + 1e-4)
            prev_yaw = st["head"]["head_yaw"]
        self.assertLess(prev_yaw, -0.05)  # Turned head right toward cx=0.85

        # Multi-person hysteresis: slight challenger does NOT steal lock immediately
        st_hyst = gaze.step(
            [
                {"track_id": "p1", "kind": "face", "cx": 0.80, "cy": 0.50, "w": 0.20, "h": 0.20},
                {"track_id": "p2", "kind": "face", "cx": 0.20, "cy": 0.50, "w": 0.21, "h": 0.21},  # only +10% area < 25% margin
            ],
            dt=0.1,
            now=11.0,
        )
        self.assertEqual(st_hyst["locked_track_id"], "p1")

        # Much larger challenger switches ONLY after dwell_s (0.6 s)
        st_c1 = gaze.step(
            [
                {"track_id": "p1", "kind": "face", "cx": 0.80, "cy": 0.50, "w": 0.15, "h": 0.15},
                {"track_id": "p2", "kind": "face", "cx": 0.20, "cy": 0.50, "w": 0.35, "h": 0.35},
            ],
            dt=0.1,
            now=11.1,
        )
        self.assertEqual(st_c1["locked_track_id"], "p1")  # Not yet!
        st_c2 = gaze.step(
            [
                {"track_id": "p1", "kind": "face", "cx": 0.80, "cy": 0.50, "w": 0.15, "h": 0.15},
                {"track_id": "p2", "kind": "face", "cx": 0.20, "cy": 0.50, "w": 0.35, "h": 0.35},
            ],
            dt=0.1,
            now=11.8,  # > 0.6s dwell elapsed
        )
        self.assertEqual(st_c2["locked_track_id"], "p2")

        # Sight loss -> returns smoothly toward neutral after lost_return_delay_s
        yaw_before_loss = abs(gaze.yaw)
        for i in range(1, 20):
            st_lost = gaze.step([], dt=0.1, now=12.0 + i * 0.15)
        self.assertEqual(st_lost["phase"], "returning_neutral")
        self.assertLess(abs(gaze.yaw), yaw_before_loss)

        # Manual input interrupts tracking IMMEDIATELY via ControlPriorityArbiter!
        arb.notify_manual_input("gamepad_stick", now=20.0)
        st_int = gaze.step([{"track_id": "p1", "kind": "face", "cx": 0.9, "cy": 0.5, "w": 0.2, "h": 0.2}], dt=0.1, now=20.5)
        self.assertTrue(st_int["interrupted"])
        self.assertEqual(st_int["interrupt_reason"], "manual_override_lock")

    def test_parse_native_follow_state(self) -> None:
        raw = {
            "follow": {
                "camera": "720p30",
                "target": {"label": "person", "cx": 0.58, "cy": 0.45, "w": 0.25, "h": 0.48},
                "target_m": 0.28,
                "stop_m": 0.30,
                "clipped": False,
                "age_ms": 120,
                "seen": True,
            }
        }
        parsed = parse_native_follow_state(raw)
        self.assertTrue(parsed["present"])
        self.assertTrue(parsed["seen"])
        self.assertFalse(parsed["stale"])
        self.assertTrue(parsed["within_stop_distance"])
        self.assertEqual(parsed["camera"], "720p30")
        self.assertEqual(parsed["target_m"], 0.28)
        self.assertEqual(parsed["stop_m"], 0.30)
        self.assertEqual(parsed["age_ms"], 120)

        stale_p = parse_native_follow_state({"follow": {"seen": True, "age_ms": 2400, "clipped": True}})
        self.assertTrue(stale_p["stale"])
        self.assertTrue(stale_p["clipped"])


class V3SkillHubOnnxAndControllerTests(unittest.TestCase):
    def test_real_onnxruntime_validation_valid_invalid_dead_and_security(self) -> None:
        val = SkillSecurityValidator()

        # 1. Valid (1, 61) -> (1, 14) float32 policy
        b_61_14 = build_synthetic_onnx_policy(61, 14)
        sha_ok = hashlib.sha256(b_61_14).hexdigest()
        res1 = val.validate_onnx_bytes(b_61_14, expected_sha256=sha_ok, robot_model_api=1)
        self.assertTrue(res1["ok"], res1)
        self.assertEqual(res1["family"], "legacy_61_14")
        self.assertEqual((res1["obs_len"], res1["action_len"]), (61, 14))
        self.assertGreaterEqual(res1["smoke_max_diff"], 1e-9)

        # SHA-256 mismatch strictly rejected
        self.assertFalse(val.validate_onnx_bytes(b_61_14, expected_sha256="0" * 64)["ok"])

        # 2. Valid (1, 65) -> (1, 15) mouth-v1 policy (requires model_api=3!)
        b_65_15 = build_synthetic_onnx_policy(65, 15)
        man_v3 = {"schema_version": 2, "entry_pose": "standing", "kind": "episodic", "model_api": 3, "mouth": "policy"}
        res2 = val.validate_onnx_bytes(b_65_15, manifest=man_v3, robot_model_api=3)
        self.assertTrue(res2["ok"], res2)
        self.assertEqual(res2["family"], "mouth_v1_65_15")
        self.assertEqual(res2["required_model_api"], 3)
        # Rejected when robot firmware only supports model_api=2!
        res2_old = val.validate_onnx_bytes(b_65_15, manifest=man_v3, robot_model_api=2)
        self.assertFalse(res2_old["ok"])

        # 3. Valid recurrent LSTM policy (h_in/c_in -> requires model_api=2)
        b_rec = build_synthetic_onnx_policy(61, 14, recurrent=True)
        res_rec = val.validate_onnx_bytes(b_rec, robot_model_api=2)
        self.assertTrue(res_rec["ok"], res_rec)
        self.assertTrue(res_rec["recurrent"])
        self.assertEqual(res_rec["required_model_api"], 2)
        self.assertFalse(val.validate_onnx_bytes(b_rec, robot_model_api=1)["ok"])

        # 4. Invalid mismatched shape (1, 61) -> (1, 15) strictly rejected!
        b_bad_shape = build_synthetic_onnx_policy(61, 15)
        res_bad = val.validate_onnx_bytes(b_bad_shape, robot_model_api=3)
        self.assertFalse(res_bad["ok"])
        self.assertTrue(any("61→15" in e for e in res_bad["errors"]))

        # 5. Constant / dead network (W=0 -> max_diff=0 < 1e-9) strictly rejected by smoke-run!
        b_dead = build_synthetic_onnx_policy(61, 14, constant_dead=True)
        res_dead = val.validate_onnx_bytes(b_dead, robot_model_api=3)
        self.assertFalse(res_dead["ok"])
        self.assertTrue(any("Smoke-Run" in e or "konstant" in e for e in res_dead["errors"]))

        # 6. Non-float32 (float64) network strictly rejected!
        b_f64 = build_synthetic_onnx_policy(61, 14, double_dtype=True)
        res_f64 = val.validate_onnx_bytes(b_f64, robot_model_api=3)
        self.assertFalse(res_f64["ok"])
        self.assertTrue(any("float32" in e for e in res_f64["errors"]))

        # 7. Forbidden extensions (.pt, .pth, .pkl, .ckpt, .py, .sh, .exe, .dll) & path traversal
        for bad_path in (
            "checkpoints/model.pt",
            "weights.pth",
            "evil.pkl",
            "run.ckpt",
            "control.py",
            "install.sh",
            "virus.exe",
            "lib.dll",
            "../outside.onnx",
            "/etc/passwd",
            "C:\\Windows\\system32\\cmd.exe",
        ):
            ok, _ = val.validate_file_path(bad_path)
            self.assertFalse(ok, f"Should reject {bad_path}")

        # 8. Strict aim command validation (REFUSE, NEVER CLAMP!)
        ok_aim = val.validate_aim_command([0.10, 0.02, 0.0], [0.05, -0.05, 0.0], [0.15, 0.05, 0.0])
        self.assertTrue(ok_aim["ok"])
        bad_aim = val.validate_aim_command([0.22, 0.00, 0.0], [0.05, -0.05, 0.0], [0.15, 0.05, 0.0])
        self.assertFalse(bad_aim["ok"])
        self.assertEqual(bad_aim["error"], "command_out_of_range")
        self.assertEqual(bad_aim["violations"][0]["axis"], "x")
        self.assertEqual(bad_aim["violations"][0]["value"], 0.22)

    def test_catalog_preview_resolution_install_rollback_and_local_import(self) -> None:
        # Preview resolution order
        self.assertEqual(
            resolve_preview_media(["foo.gif", "preview.mp4", "media/preview.mp4"], "pollen-robotics/test")["path"],
            "media/preview.mp4",
        )
        self.assertEqual(
            resolve_preview_media(["demo.gif", "videos/preview_walk.webm"], "dev/test")["path"],
            "videos/preview_walk.webm",
        )
        self.assertEqual(
            resolve_preview_media(["clip.gif"], "dev/test")["kind"],
            "gif",
        )

        # Offline catalog search/filter/sort
        cat = HuggingFaceSkillCatalog()
        all_res = cat.query(robot_model_api=1)
        self.assertGreaterEqual(all_res["total"], 4)
        # Compatible filter on API 1 excludes object-grasp-v2 (API 3)
        compat_api1 = cat.query(compatible_only=True, robot_model_api=1)
        self.assertFalse(any("object-grasp-v2" in i["repo_id"] for i in compat_api1["items"]))
        # Official filter returns pollen-robotics only
        off_res = cat.query(source="official", robot_model_api=3)
        self.assertTrue(all(i["is_official"] for i in off_res["items"]))

        # Install flow: community approval gate, rollback on robot.setSkill failure, NO auto-execute
        mem = MemoryStore(":memory:")
        store = SavedDuckStore(mem)
        arb = ControlPriorityArbiter()
        val = SkillSecurityValidator()
        sm = SkillManager(store, val, arb)
        adapter = OfflineCapabilityAdapter(model_api=3)

        comm_skill = next(i for i in all_res["items"] if not i["is_official"])
        blk = sm.install_skill(None, comm_skill, community_approved=False, rpc_caller=adapter.call)
        self.assertFalse(blk["ok"])
        self.assertEqual(blk["error"], "community_approval_required")
        self.assertFalse(blk["auto_executed"])

        # Simulate robot.setSkill failure -> automatic rollback via robot.removeSkill!
        removed_calls: list[str] = []

        def _failing_set_skill(method: str, params=None):
            if method == "robot.setSkill":
                return {"ok": False, "error": "disk_full"}
            if method == "robot.removeSkill":
                removed_calls.append((params or {}).get("name", ""))
                return {"ok": True}
            return adapter.call(method, params)

        rb = sm.install_skill(None, comm_skill, community_approved=True, rpc_caller=_failing_set_skill)
        self.assertFalse(rb["ok"])
        self.assertTrue(rb["rolled_back"])
        self.assertIn(comm_skill["skill_name"], removed_calls)

        # Successful install with real ONNX bytes -> 12 steps, NEVER auto-executed!
        b_valid = build_synthetic_onnx_policy(61, 14)
        ok_inst = sm.install_skill(None, comm_skill, onnx_bytes=b_valid, community_approved=True, rpc_caller=adapter.call)
        self.assertTrue(ok_inst["ok"], ok_inst)
        self.assertEqual(len(ok_inst["steps"]), 12)
        self.assertFalse(ok_inst["auto_executed"])

        # Seated-only precondition check (`backwards-scoot` has entry_pose=seated)
        scoot = next(i for i in all_res["items"] if "backwards-scoot" in i["repo_id"])
        sm.install_skill(None, scoot, community_approved=True, rpc_caller=adapter.call)
        bad_pose = sm.execute_skill(None, scoot["skill_name"], connected=True, posture="standing", operating_level=2, rpc_caller=adapter.call)
        self.assertFalse(bad_pose["ok"])
        self.assertEqual(bad_pose["reason"], "wrong_pose")
        good_pose = sm.execute_skill(None, scoot["skill_name"], connected=True, posture="sitting", operating_level=2, rpc_caller=adapter.call)
        self.assertTrue(good_pose["ok"])

        # Local ONNX import assistant: accepts valid .onnx, rejects .pt/.py
        imp_ok = sm.import_local_skill(None, skill_name="local_bow", files_map={"policy.onnx": b_valid}, robot_model_api=3, rpc_caller=adapter.call)
        self.assertTrue(imp_ok["ok"], imp_ok)
        imp_bad = sm.import_local_skill(None, skill_name="bad_pkg", files_map={"policy.onnx": b_valid, "control.py": b"print(1)"}, robot_model_api=3)
        self.assertFalse(imp_bad["ok"])
        self.assertEqual(imp_bad["error"], "forbidden_files_detected")
        mem.close()

    def test_controller_config_safety_keys_profiles_rollback_and_visual_sequences(self) -> None:
        mem = MemoryStore(":memory:")
        store = SavedDuckStore(mem)
        arb = ControlPriorityArbiter()
        adapter = OfflineCapabilityAdapter(model_api=3)
        cm = ControllerConfigManager(store)

        # Offline spec has 4 modes & 14 guides
        spec = load_controller_spec()
        self.assertEqual(len(spec["modes"]), 4)
        self.assertEqual(len(spec["guides"]), 14)

        # Safety keys strictly blocked!
        for prot in ("start", "select", "lt", "rt", "dpad_left", "home", "sync"):
            r = cm.bind_key(None, prot, "excited", rpc_caller=adapter.call)
            self.assertFalse(r["ok"])
            self.assertEqual(r["error"], "safety_key_protected")

        # Bindable key works
        self.assertTrue(cm.bind_key(None, "x", "happy", rpc_caller=adapter.call)["ok"])
        self.assertEqual(adapter.bindings["x"], "happy")

        # Missing skill detection
        missing = cm.find_missing_skills({"a": "sit_toggle", "x": "nonexistent_trick"}, {"sit_toggle", "excited"})
        self.assertEqual(missing, [{"key": "x", "skill": "nonexistent_trick"}])

        # 4 Standard profiles exist & apply with verification
        profs = cm.list_profiles()
        self.assertGreaterEqual(len(profs["profiles"]), 4)
        inst_set = {s["name"] for s in adapter.skills}
        ap = cm.apply_profile(None, "Haustier", installed_skills=inst_set, rpc_caller=adapter.call)
        self.assertTrue(ap["ok"])
        self.assertTrue(ap["verified"])
        self.assertEqual(adapter.bindings["b"], "curious")

        # Read-back mismatch triggers automatic rollback!
        before_b = adapter.bindings["b"]

        def _corrupt_readback(method: str, params=None):
            if method == "pad.bindings":
                # First call returns backup, second call returns corrupted value
                _corrupt_readback.calls += 1
                if _corrupt_readback.calls >= 2:
                    return {"ok": True, "result": {"bindings": {**adapter.bindings, "y": "CORRUPTED"}}}
            return adapter.call(method, params)

        _corrupt_readback.calls = 0
        rb = cm.apply_profile(None, "Spielen", installed_skills=inst_set, rpc_caller=_corrupt_readback)
        self.assertFalse(rb["ok"])
        self.assertTrue(rb["rolled_back"])
        self.assertEqual(adapter.bindings["b"], before_b)

        # Visual Sequence Store: Professor template + limits (12 steps, 3 repeats, 20 s) + badge + cancel
        vs = VisualSequenceStore(store)
        listing = vs.list_sequences()
        self.assertEqual(listing["badge_de"], LOCAL_SEQUENCE_BADGE_DE)
        self.assertEqual(listing["templates"][0]["name"], "Professor")

        # Reject >12 steps, >3 repeats, >20 s total
        self.assertFalse(vs.save_sequence(None, "ZuLang", [{"action": "nod", "duration_s": 0.5}] * 13, 1)["ok"])
        self.assertFalse(vs.save_sequence(None, "ZuOft", [{"action": "nod", "duration_s": 0.5}], 4)["ok"])
        self.assertFalse(vs.save_sequence(None, "ZuDauer", [{"action": "nod", "duration_s": 4.0}] * 3, 2)["ok"])  # 24 s > 20 s

        saved = vs.save_sequence(None, "MeinGruss", [{"action": "head_tilt", "duration_s": 1.0}, {"action": "quack", "duration_s": 0.8}], repeats=2)
        self.assertTrue(saved["ok"])
        self.assertEqual(saved["sequence"]["badge_de"], LOCAL_SEQUENCE_BADGE_DE)
        ran = vs.run_sequence(None, saved["sequence"]["id"], connected=True, operating_level=2, arbiter=arb, rpc_caller=adapter.call)
        self.assertTrue(ran["ok"])
        self.assertEqual(len(ran["executed_steps"]), 4)
        self.assertTrue(vs.cancel()["cancelled"])
        mem.close()


class V3HttpEndpointsAndUiTests(unittest.TestCase):
    def test_v3_http_api_endpoints_and_ui_serving(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            ctrl = MicroduckController(Path(td) / "v3.sqlite3", Path(td) / "v3.dpapi")
            token = "test-csrf-token-v30"
            srv = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(ctrl, token))
            port = srv.server_port
            t = threading.Thread(target=srv.serve_forever, daemon=True)
            t.start()
            try:
                base = f"http://127.0.0.1:{port}"

                def _get(path: str) -> dict:
                    return json.loads(urllib.request.urlopen(f"{base}{path}", timeout=5).read().decode("utf-8"))

                def _post(path: str, payload: dict) -> dict:
                    req = urllib.request.Request(
                        f"{base}{path}",
                        data=json.dumps(payload).encode("utf-8"),
                        headers={"Content-Type": "application/json", "X-Microduck-Token": token},
                        method="POST",
                    )
                    with urllib.request.urlopen(req, timeout=5) as resp:
                        return json.loads(resp.read().decode("utf-8"))

                # UI serves v2 + v3 + v4 unified settings & strict external /app.js cleanly
                html = urllib.request.urlopen(f"{base}/", timeout=5).read().decode("utf-8")
                for marker in (
                    token,
                    "duckSwitcher",
                    "trackingOverlaySvg",
                    "skillDetailDialog",
                    "padSvgFront",
                    "padSvgTop",
                    "settingsRail",
                    "Lokal orchestriert",
                    "color-scheme",
                    "onboardingDialog",
                    "settingsPane-v3_connect",
                    '/app.js',
                ):
                    self.assertIn(marker, html)

                # Multi-Duck CRUD & Switch
                d_add = _post("/api/v3/ducks", {"name": "Küchen-Ente", "ip": "192.168.1.77", "is_simulated": True, "select": True})
                self.assertTrue(d_add["ok"])
                d_list = _get("/api/v3/ducks")
                self.assertGreaterEqual(len(d_list["ducks"]), 2)

                # Capabilities & Priority
                self.assertTrue(_get("/api/v3/capabilities")["ok"])
                self.assertTrue(_get("/api/v3/priority")["ok"])

                # Settings Read/Write/Reset/SSH
                st_get = _get("/api/v3/settings")
                self.assertTrue(st_get["ok"])
                self.assertGreaterEqual(len(st_get["sections"]), 8)
                st_set = _post("/api/v3/settings/set", {"key": "robot.volume", "value": 55})
                self.assertTrue(st_set["ok"])
                self.assertTrue(st_set["verified"])
                st_rst = _post("/api/v3/settings/reset", {"key": "robot.volume"})
                self.assertEqual(st_rst["value"], 80)
                ssh_cmd = _post("/api/v3/settings/ssh-command", {"key": "follow.enabled", "value": True})
                self.assertEqual(ssh_cmd["command"], "sudo robotctl configure follow.enabled true")

                # Attention Mode + Step + Native Follow
                self.assertTrue(_post("/api/v3/attention/mode", {"mode": "look_at_me"})["ok"])
                self.assertFalse(_post("/api/v3/attention/mode", {"mode": "look_at_me", "walk_enabled": True, "walk_confirmed": True})["ok"])
                step_r = _post("/api/v3/attention/step", {"detections": [{"track_id": "t1", "kind": "face", "cx": 0.75, "cy": 0.45, "w": 0.2, "h": 0.2}], "dt": 0.1})
                self.assertTrue(step_r["active"])
                nf = _post("/api/v3/attention/native-follow", {"follow": {"seen": True, "target_m": 0.85, "stop_m": 0.35, "age_ms": 50}})
                self.assertTrue(nf["native_follow"]["seen"])

                # Controller Spec, Bindings, Profiles
                self.assertEqual(len(_get("/api/v3/controller/spec")["spec"]["guides"]), 14)
                self.assertFalse(_post("/api/v3/controller/bind", {"key": "start", "skill": "happy"})["ok"])
                self.assertTrue(_post("/api/v3/controller/bind", {"key": "x", "skill": "happy"})["ok"])
                self.assertTrue(_post("/api/v3/controller/profiles/apply", {"name": "Haustier"})["ok"])

                # Skills Catalog, Real ONNX Validation over HTTP, Local Import & Sequences
                cat_r = _get("/api/v3/skills/catalog?compatible=1")
                self.assertTrue(cat_r["ok"])
                b_valid = build_synthetic_onnx_policy(61, 14)
                b_dead = build_synthetic_onnx_policy(61, 14, constant_dead=True)
                v_ok = _post("/api/v3/skills/validate", {"onnx_b64": base64.b64encode(b_valid).decode("ascii")})
                self.assertTrue(v_ok["ok"])
                v_dead = _post("/api/v3/skills/validate", {"onnx_b64": base64.b64encode(b_dead).decode("ascii")})
                self.assertFalse(v_dead["ok"])

                imp = _post("/api/v3/skills/import-local", {"skill_name": "http_trick", "files": {"model.onnx": base64.b64encode(b_valid).decode("ascii")}})
                self.assertTrue(imp["ok"])

                # Sequences CRUD + Run
                seq_s = _post("/api/v3/sequences/save", {"name": "TestProf", "steps": [{"action": "nod", "duration_s": 0.8}], "repeats": 1})
                self.assertTrue(seq_s["ok"])
                ctrl.safety.set_operating_level(OperatingLevel.SEATED_COMPANION)
                seq_r = _post("/api/v3/sequences/run", {"id": seq_s["sequence"]["id"]})
                self.assertTrue(seq_r["ok"])
            finally:
                srv.shutdown()
                srv.server_close()
                t.join(timeout=2)
                ctrl.memory.close()


if __name__ == "__main__":
    unittest.main(verbosity=2)
