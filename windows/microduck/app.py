"""Microduck Windows Local + Optional Cloud Companion Server & Orchestrator (v2.0).

Brings together:
  - Deterministic safety gatekeeper (Operating Levels 1-4, default 1)
  - Unified 8-Provider Registry (Local/LAN Ollama/LM Studio/llama.cpp/vLLM + Gemini, OpenAI,
    Anthropic Claude, OpenRouter, Groq, Mistral + Android-only On-Device info)
  - Split Modality Routing: independent `voice_chat_model` vs `vision_model` + `stt_tts_profile`
  - Guided LAN Connection Center: mDNS/LAN discovery, in-RAM QR decoding, Noise NNpsk0 verification,
    3-Port diagnostics (9444/9443/9446), and reversible 1-Click SSH Audio-Bridge Wizard
  - 9-state interacting Pet Personality + DuFlex proactive policy + 7-form SQLite memory
  - Warm living companion UI with First-Run 5-Step Tutorial, Everyday Mode & Werkstatt Drawer
"""
from __future__ import annotations

import argparse
import base64
import binascii
import hmac
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import math
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import webbrowser
from typing import Any

from .attention_tracker import (
    SmoothFaceGazeController,
    parse_native_follow_state,
)
from .discovery import diagnose_ports, discover_ducks
from .live_realtime import LiveRealtimeSessionManager
from .living_companion import (
    BAMBU_A1_PLAY_TOKENS,
    ProactivePetEngine,
    ReconnectSupervisor,
    SpeechPlayEngine,
    VisualObjectMatcher,
    WakeWordMatcher,
)
from .local_models import LocalModelManager
from .memory import MemoryStore
from .pet import DuckGames, PetConfig, PetStateMachine
from .pollen_noise import (
    AUDIO_BRIDGE_PORT,
    PollenSetupCodeParser,
    play_chime_on_duck_9446,
    play_wav_on_duck_9446,
    verify_audio_9446,
    verify_lane_9444,
)
from .providers import (
    DEFAULT_MODEL_PROFILES,
    NETWORK_PROVIDERS,
    PROVIDER_REGISTRY,
    ModalityRoutingConfig,
    ModelProfile,
    ModelSelectionRef,
    ProviderConfig,
    call_unified_model,
    default_local_llm_base_url,
    default_provider_configs,
    default_routing_config,
    fetch_available_models,
    is_cloud_provider,
    test_connection,
    validate_provider_url,
)
from .qr_decode import decode_qr_image_b64
from .robot_capabilities import (
    ControlPriority,
    ControlPriorityArbiter,
    OfflineCapabilityAdapter,
    RobotCapabilityDiscovery,
    RobotSettingsManager,
    SavedDuckStore,
    generate_robotctl_list_command,
    generate_robotctl_set_command,
    send_noise_rpc,
)
from .robot_transport import (
    BaseRobotTransport,
    DuckctlRobotTransport,
    HostLease,
    SimulatorRobotTransport,
)
from .safety import (
    InputSource,
    Intent,
    OperatingLevel,
    SafetyGatekeeper,
    is_negated_or_question,
    normalize_text,
    parse_deterministic_command,
    validate_custom_routine,
)
from .secrets_dpapi import KEYED_PROVIDERS, ROBOT_SETUP_CODE_KEY, WindowsSecretStore
from .skill_hub import (
    ControllerConfigManager,
    HuggingFaceSkillCatalog,
    SkillManager,
    SkillSecurityValidator,
    VisualSequenceStore,
)
from .ssh_bridge_wizard import (
    DEFAULT_SSH_USERNAME,
    get_host_fingerprint,
    get_pinned_fingerprint,
    install_audio_bridge,
    poll_port_22,
    resolve_default_audio_bridge_binary,
    uninstall_audio_bridge,
)
from .vision_face import extract_from_b64_rgb32, match_face_128d

try:
    from .neural_face import (
        DEFAULT_MODELS_DIR as DEFAULT_FACE_MODELS_DIR,
        SFACE_FILENAME,
        YUNET_FILENAME,
        NeuralFaceEngine,
        match_sface_128d,
        prune_enrollment_vectors,
    )
except Exception:
    DEFAULT_FACE_MODELS_DIR = None  # type: ignore
    SFACE_FILENAME = "face_recognition_sface_2021dec.onnx"
    YUNET_FILENAME = "face_detection_yunet_2023mar.onnx"
    NeuralFaceEngine = None  # type: ignore
    match_sface_128d = None  # type: ignore
    prune_enrollment_vectors = None  # type: ignore

APP_ROOT = Path(__file__).resolve().parent
PROJECT_ROOT = APP_ROOT.parent.parent
DATA_DIR = PROJECT_ROOT / "private" / "windows_data"
DEFAULT_DB = DATA_DIR / "microduck.sqlite3"
DEFAULT_SECRETS = DATA_DIR / "secrets.dpapi"
UI_HTML = APP_ROOT / "ui.html"
STATIC_DIR = APP_ROOT / "static"
APP_JS = STATIC_DIR / "app.js"
I18N_DIR = PROJECT_ROOT / "shared" / "i18n"

STRICT_CSP = (
    "default-src 'self'; "
    "script-src 'self'; "
    "style-src 'self' 'unsafe-inline'; "
    "img-src 'self' data: https://huggingface.co https://cdn-lfs.huggingface.co https://cdn-lfs-us-1.huggingface.co; "
    "media-src 'self' https://huggingface.co https://cdn-lfs.huggingface.co https://cdn-lfs-us-1.huggingface.co; "
    "connect-src 'self'; "
    "object-src 'none'; "
    "frame-ancestors 'none'"
)

ALLOWED_LANGUAGES: tuple[str, ...] = ("de", "en", "fr", "es", "zh")
MAX_SSH_BRIDGE_BINARY_BYTES = 10 * 1024 * 1024  # 10 MiB


def validate_ssh_bridge_binary_path(
    binary_path: str,
    project_root: Path = PROJECT_ROOT,
) -> tuple[bool, Path | None, str]:
    """Validate that `binary_path` resolves inside the allowlisted audio-bridge directories and <= 10 MiB.

    When `binary_path` is empty, automatically resolves the bundled `duck-audio-bridge-aarch64` binary.
    """
    if "\x00" in (binary_path or ""):
        return False, None, "Audio-Bridge-Dateipfad enthält ungültige Zeichen."
    raw = (binary_path or "").strip()
    if not raw:
        auto_bin = resolve_default_audio_bridge_binary(project_root)
        if auto_bin is None:
            return False, None, "Standard Audio-Bridge-Binary (duck-audio-bridge-aarch64) nicht gefunden."
        raw = str(auto_bin)

    allowed_dirs = (
        (project_root / "duck-audio-bridge-rs").resolve(strict=False),
        (project_root / "windows" / "microduck" / "assets").resolve(strict=False),
        (project_root / "android" / "app" / "src" / "main" / "assets").resolve(strict=False),
    )
    try:
        candidate = Path(raw)
        if not candidate.is_absolute():
            candidate = project_root / candidate
        resolved = candidate.resolve(strict=False)
    except Exception:
        return False, None, "Audio-Bridge-Dateipfad konnte nicht aufgelöst werden."

    in_allowlist = False
    for base in allowed_dirs:
        try:
            if resolved.is_relative_to(base) and resolved != base:
                in_allowlist = True
                break
        except Exception:
            continue
    if not in_allowlist:
        return (
            False,
            None,
            "Sicherheitsstopp: Audio-Bridge-Binary muss in 'duck-audio-bridge-rs/', 'windows/microduck/assets/' oder 'android/app/src/main/assets/' liegen.",
        )
    if not resolved.is_file():
        return False, None, f"Audio-Bridge-Binary nicht gefunden: {resolved.name}"
    try:
        size = resolved.stat().st_size
    except OSError:
        return False, None, "Audio-Bridge-Binary konnte nicht gelesen werden."
    if size <= 0 or size > MAX_SSH_BRIDGE_BINARY_BYTES:
        return (
            False,
            None,
            f"Audio-Bridge-Binary überschreitet das Größenlimit von 10 MiB ({size} Bytes).",
        )
    return True, resolved, ""


def synthesize_german_wav_windows(text: str, timeout_s: float = 8.0) -> bytes | None:
    """Synthesize German speech into WAV bytes using Windows System.Speech.Synthesis (non-blocking helper)."""
    clean = (text or "").strip()
    if not clean or sys.platform != "win32":
        return None
    ps_script = (
        "Add-Type -AssemblyName System.Speech; "
        "$s = New-Object System.Speech.Synthesis.SpeechSynthesizer; "
        "$de = $s.GetInstalledVoices() | Where-Object { $_.Enabled -and $_.VoiceInfo.Culture.Name -like 'de*' } | Select-Object -First 1; "
        "if ($de) { $s.SelectVoice($de.VoiceInfo.Name) }; "
        "$s.Rate = 0; "
        "$s.SetOutputToWaveFile($env:MICRODUCK_TTS_WAV); "
        "$s.Speak($env:MICRODUCK_TTS_TEXT); "
        "$s.Dispose();"
    )
    try:
        with tempfile.TemporaryDirectory(prefix="microduck_tts_") as td:
            wav_path = Path(td) / "speech.wav"
            env = dict(os.environ)
            env["MICRODUCK_TTS_TEXT"] = clean[:500]
            env["MICRODUCK_TTS_WAV"] = str(wav_path)
            proc = subprocess.run(
                ["powershell", "-NoProfile", "-NonInteractive", "-Command", ps_script],
                env=env,
                capture_output=True,
                timeout=max(2.0, float(timeout_s)),
                check=False,
            )
            if proc.returncode == 0 and wav_path.is_file() and wav_path.stat().st_size > 44:
                return wav_path.read_bytes()
    except Exception:
        return None
    return None


def load_i18n_bundle(lang: str, i18n_dir: Path = I18N_DIR) -> dict[str, Any]:
    clean = (lang or "").strip().lower()
    if clean not in ALLOWED_LANGUAGES:
        return {
            "ok": False,
            "error": "unsupported_language",
            "supported": list(ALLOWED_LANGUAGES),
        }
    lang_file = i18n_dir / f"{clean}.json"
    help_file = i18n_dir / "help_and_troubleshooting.json"
    strings: dict[str, Any] = {}
    help_data: dict[str, Any] = {}
    if lang_file.is_file():
        try:
            loaded = json.loads(lang_file.read_text(encoding="utf-8"))
            if isinstance(loaded, dict):
                strings = loaded
        except Exception:
            strings = {}
    if help_file.is_file():
        try:
            loaded_help = json.loads(help_file.read_text(encoding="utf-8"))
            if isinstance(loaded_help, dict):
                help_data = loaded_help
        except Exception:
            help_data = {}
    return {
        "ok": True,
        "lang": clean,
        "supported": list(ALLOWED_LANGUAGES),
        "strings": strings,
        "help": help_data,
    }


class MicroduckController:
    def __init__(self, db_path: Path | str = DEFAULT_DB, secrets_path: Path = DEFAULT_SECRETS):
        if isinstance(db_path, Path) or (isinstance(db_path, str) and db_path != ":memory:"):
            self.data_dir = Path(db_path).resolve().parent
        elif secrets_path:
            self.data_dir = Path(secrets_path).resolve().parent
        else:
            self.data_dir = DATA_DIR
        self.local_models = LocalModelManager(data_dir=self.data_dir)
        self.neural_face = None
        self.face_store = None
        self._init_neural_face()
        emb_ver = "sface-128d-v1" if self.neural_face is not None else "face-128d-v1"
        self.memory = MemoryStore(db_path, embedding_model_version=emb_ver)
        self.secrets = WindowsSecretStore(secrets_path)
        self.safety = SafetyGatekeeper()
        self.pet = PetStateMachine(PetConfig())
        self.games = DuckGames()
        self.lease = HostLease()
        self.transport: BaseRobotTransport = SimulatorRobotTransport()
        self.live = LiveRealtimeSessionManager(on_safety_transcript=self._on_live_user_transcript)
        self.robot_name: str = ""
        self.robot_ip: str = ""
        self.app_language: str = "de"
        self.onboarding_completed: bool = False
        self.mic_enabled: bool = False
        self.camera_enabled: bool = True
        self.speech_enabled: bool = True
        self.use_duck_speaker: bool = True             # Persisted in SQLite prefs; plays replies via Noise 9446
        self.person_recognition_enabled: bool = False  # Default OFF per privacy rule
        self.guest_mode: bool = False
        self.allow_cloud: bool = False                 # Default OFF: strictly local until opted in!
        self.dev_mode: bool = False
        self.wake_word: str = "Ente"
        self.selected_model_id: str = "local-ollama"
        self.voice_style: str = "F1"
        self._flashlight_on: bool = False
        self.provider_configs: dict[str, ProviderConfig] = default_provider_configs()
        self.routing_config: ModalityRoutingConfig = default_routing_config()
        self.discovered_models_cache: dict[str, list[dict[str, Any]]] = {}
        self.last_decision: str = "Diagnosemodus aktiv. Motoren bleiben in Ruhe."
        self.last_model_meta: dict[str, Any] = {}
        self.last_frame_age_ms: int | None = None
        self.camera_covered: bool = False
        self.pending_routine: dict | None = None
        self.conversation_tail: list[dict[str, str]] = []
        self.event_log: list[dict[str, Any]] = []
        # ── v3.0 Multi-Duck, Priority Arbiter, Capabilities, Settings, Attention & Skill Hub ──
        self.duck_store = SavedDuckStore(self.memory)
        self.arbiter = ControlPriorityArbiter()
        self.offline_rpc = OfflineCapabilityAdapter(model_api=3)
        self.capability_discovery = RobotCapabilityDiscovery(offline_adapter=self.offline_rpc)
        self.settings_mgr = RobotSettingsManager(self.duck_store)
        self.gaze_controller = SmoothFaceGazeController(self.arbiter)
        self.native_follow_state: dict[str, Any] = parse_native_follow_state(None)
        self.skill_catalog = HuggingFaceSkillCatalog()
        self.skill_validator = SkillSecurityValidator()
        self.skill_manager = SkillManager(self.duck_store, self.skill_validator, self.arbiter)
        self.controller_config = ControllerConfigManager(self.duck_store)
        self.sequences = VisualSequenceStore(self.duck_store)
        # ── v4.0 Living Companion Engines (Reconnect, WakeWord, Proactive DuFlex, Offline Vision, Speech Play) ──
        self.reconnect = ReconnectSupervisor(
            auto_reconnect=True,
            on_cancel_motion=self._on_reconnect_cancel_motion,
        )
        self.wake_matcher = WakeWordMatcher(custom_wake_word=self.wake_word)
        self.proactive = ProactivePetEngine(self.arbiter, enabled=True)
        self.visual_matcher = VisualObjectMatcher()
        self.speech_play = SpeechPlayEngine()
        self._load_saved_prefs()
        if self.transport.get_telemetry().connected:
            self.reconnect.on_connected()
        self.capabilities: dict[str, Any] = self.capability_discovery.discover()

    def _init_neural_face(self, sface_path: Path | str | None = None) -> bool:
        """Load or reload the local SFace 128-D neural face engine from downloaded or bundled models."""
        if NeuralFaceEngine is None:
            self.neural_face = None
            self.face_store = None
            return False
        candidate_sface: Path | None = None
        if sface_path:
            p = Path(sface_path)
            if p.is_file():
                candidate_sface = p
        if candidate_sface is None:
            dl_sface = self.local_models.models_dir / SFACE_FILENAME
            if dl_sface.is_file():
                candidate_sface = dl_sface
            elif DEFAULT_FACE_MODELS_DIR is not None and (DEFAULT_FACE_MODELS_DIR / SFACE_FILENAME).is_file():
                candidate_sface = DEFAULT_FACE_MODELS_DIR / SFACE_FILENAME
        if candidate_sface is None:
            self.neural_face = None
            self.face_store = None
            return False

        nf = NeuralFaceEngine(models_dir=candidate_sface.parent)
        nf.sface_path = candidate_sface
        if not nf.yunet_path.is_file() and DEFAULT_FACE_MODELS_DIR is not None:
            fallback_yunet = DEFAULT_FACE_MODELS_DIR / YUNET_FILENAME
            if fallback_yunet.is_file():
                nf.yunet_path = fallback_yunet
        if nf.is_available():
            self.neural_face = nf
            self.face_store = nf
            return True
        self.neural_face = None
        self.face_store = None
        return False

    def reload_neural_face(self, sface_path: Path | str | None = None) -> bool:
        loaded = self._init_neural_face(sface_path=sface_path)
        if loaded and hasattr(self, "memory"):
            self.memory.embedding_model_version = "sface-128d-v1"
        return loaded

    def _on_local_model_complete(self, info: dict[str, Any]) -> None:
        """Auto-integrate newly downloaded SFace ONNX or pulled Ollama models."""
        mid = str(info.get("model_id") or "")
        kind = str(info.get("kind") or "")
        if mid == "sface_onnx" or kind == "file_onnx":
            sface_path = info.get("path")
            active = self.reload_neural_face(sface_path=sface_path)
            msg = (
                "SFace 128-D Gesichtserkennung (ONNX) heruntergeladen & automatisch aktiviert."
                if active
                else f"SFace 128-D ONNX gespeichert unter {sface_path}."
            )
            self.last_decision = msg
            self._log("local_models", msg)
            return

        if kind == "ollama":
            tag = str(info.get("ollama_tag") or "").strip()
            if not tag:
                return
            base_v1 = str(info.get("openai_base_url") or "http://127.0.0.1:11434/v1").rstrip("/")
            supports_vision = bool(info.get("supports_vision", False))
            label = f"Lokal · {info.get('name') or tag}"

            cfg = self.provider_configs.get("local_lan") or ProviderConfig(provider="local_lan", base_url=base_v1)
            cfg.base_url = base_v1
            cfg.enabled = True
            self.provider_configs["local_lan"] = cfg
            self._persist_provider_configs()

            cached = list(self.discovered_models_cache.get("local_lan") or [])
            if not any(isinstance(m, dict) and m.get("model_id") == tag for m in cached):
                cached.insert(
                    0,
                    {
                        "provider": "local_lan",
                        "model_id": tag,
                        "display_name": label,
                        "category": "vision" if supports_vision else "chat_only",
                        "supports_vision": supports_vision,
                        "supports_realtime_audio": False,
                        "supports_stt": False,
                    },
                )
                self.discovered_models_cache["local_lan"] = cached
                self._persist_discovered_cache()

            ref = ModelSelectionRef(
                provider="local_lan",
                model_id=tag,
                label=label,
                supports_vision=supports_vision,
                supports_realtime_audio=False,
            )
            self.routing_config.voice_chat_model = ref
            if supports_vision:
                self.routing_config.vision_model = ref
            self._persist_routing_config()

            roles = "Gespräch & Sehen" if supports_vision else "Gespräch"
            msg = f"Lokales Ollama-Modell „{tag}“ geladen & automatisch für {roles} auf local_lan ({base_v1}) eingebunden."
            self.last_decision = msg
            self._log("local_models", msg)

    def _on_reconnect_cancel_motion(self, reason: str) -> None:
        """Safety hook invoked by ReconnectSupervisor on disconnect: cancel motion, never replay."""
        self.sequences.cancel()
        self.gaze_controller.set_mode("off")
        self.safety.notify_connection_lost()
        self.skill_manager.on_reconnect()
        self._log("reconnect", f"Verbindung unterbrochen ({reason}) — laufende Bewegungen abgebrochen (kein Replay).")

    def v4_companion_snapshot(self) -> dict[str, Any]:
        return {
            "ok": True,
            "reconnect": self.reconnect.snapshot(),
            "proactive": self.proactive.snapshot(),
            "episodes": self.memory.list_episodes(limit=25),
            "visual_objects": [
                {
                    "object_id": o["object_id"],
                    "label": o["label"],
                    "dim": o["dim"],
                    "updated_at": o["updated_at"],
                }
                for o in self.memory.list_object_visual_vectors()
            ],
            "bambu_tokens": list(BAMBU_A1_PLAY_TOKENS.values()),
            "speech_play": self.speech_play.snapshot(lang=self.app_language),
        }

    def _load_saved_prefs(self) -> None:
        prefs = self.memory.get_prefs()
        if "selected_model_id" in prefs:
            self.selected_model_id = str(prefs["selected_model_id"]["value"])
        if "allow_cloud" in prefs:
            self.allow_cloud = bool(prefs["allow_cloud"]["value"])
        if "onboarding_completed" in prefs:
            self.onboarding_completed = bool(prefs["onboarding_completed"]["value"])
        if "robot_name" in prefs:
            self.robot_name = str(prefs["robot_name"]["value"] or "")
        if "robot_ip" in prefs:
            self.robot_ip = str(prefs["robot_ip"]["value"] or "")
        if "app_language" in prefs:
            saved_lang = str(prefs["app_language"]["value"] or "de").strip().lower()
            if saved_lang in ALLOWED_LANGUAGES:
                self.app_language = saved_lang
        if "provider_configs_v2" in prefs and isinstance(prefs["provider_configs_v2"]["value"], dict):
            saved_cfgs = prefs["provider_configs_v2"]["value"]
            for prov, item in saved_cfgs.items():
                if prov in self.provider_configs and isinstance(item, dict):
                    self.provider_configs[prov] = ProviderConfig.from_dict({"provider": prov, **item})
        if "routing_config_v2" in prefs and isinstance(prefs["routing_config_v2"]["value"], dict):
            self.routing_config = ModalityRoutingConfig.from_dict(prefs["routing_config_v2"]["value"])
        if "discovered_models_cache" in prefs and isinstance(prefs["discovered_models_cache"]["value"], dict):
            self.discovered_models_cache = {
                str(k): list(v) for k, v in prefs["discovered_models_cache"]["value"].items() if isinstance(v, list)
            }
        if "proactive_pet_enabled" in prefs:
            self.proactive.set_enabled(bool(prefs["proactive_pet_enabled"]["value"]))
        if "auto_reconnect_enabled" in prefs:
            self.reconnect.set_auto_reconnect(bool(prefs["auto_reconnect_enabled"]["value"]))
        if "use_duck_speaker" in prefs:
            self.use_duck_speaker = bool(prefs["use_duck_speaker"]["value"])

    def _persist_provider_configs(self) -> None:
        self.memory.set_pref(
            "provider_configs_v2",
            {k: v.to_dict() for k, v in self.provider_configs.items()},
        )

    def _persist_routing_config(self) -> None:
        self.memory.set_pref("routing_config_v2", self.routing_config.to_dict())

    def _persist_discovered_cache(self) -> None:
        self.memory.set_pref("discovered_models_cache", self.discovered_models_cache)

    def _custom_profiles(self) -> list[ModelProfile]:
        prefs = self.memory.get_prefs()
        raw = prefs.get("custom_models", {}).get("value", [])
        out = []
        for item in raw:
            try:
                out.append(ModelProfile(**item))
            except Exception:
                continue
        return out

    def list_model_profiles(self) -> list[ModelProfile]:
        return [*DEFAULT_MODEL_PROFILES, *self._custom_profiles()]

    def current_profile(self) -> ModelProfile:
        for p in self.list_model_profiles():
            if p.id == self.selected_model_id:
                return p
        return DEFAULT_MODEL_PROFILES[0]

    def _sync_voice_chat_from_profile(self, prof: ModelProfile) -> None:
        mapped_prov = "local_lan" if prof.provider == "local" else prof.provider
        if mapped_prov not in PROVIDER_REGISTRY:
            return
        self.routing_config.voice_chat_model = ModelSelectionRef(
            provider=mapped_prov,
            model_id=prof.model_name,
            label=prof.label,
            supports_vision=prof.supports_vision,
            supports_realtime_audio=prof.supports_realtime_audio,
        )
        self._persist_routing_config()

    def add_custom_model(self, label: str, provider: str, model_name: str, endpoint: str = "") -> dict[str, Any]:
        mapped = "local_lan" if provider == "local" else provider
        if mapped not in NETWORK_PROVIDERS:
            return {"ok": False, "error": f"Unbekannter Provider: {provider}"}
        clean_name = model_name.strip()
        if not clean_name:
            return {"ok": False, "error": "Modell-ID fehlt."}
        is_cloud = is_cloud_provider(mapped)
        if mapped == "gemini":
            ep = endpoint.strip() or "https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"
        elif mapped == "openai":
            ep = endpoint.strip() or "https://api.openai.com/v1/chat/completions"
        elif mapped == "local_lan":
            ep = endpoint.strip() or f"{default_local_llm_base_url()}/chat/completions"
            ok, err = validate_provider_url("local_lan", ep)
            if not ok:
                return {"ok": False, "error": err}
        else:
            ep = endpoint.strip() or str(PROVIDER_REGISTRY[mapped]["default_base_url"])
            ok, err = validate_provider_url(mapped, ep)
            if not ok:
                return {"ok": False, "error": err}
        pid = f"custom-{provider}-{normalize_text(clean_name).replace(' ', '-')}"
        prof = ModelProfile(
            id=pid,
            label=label.strip() or f"{'Cloud' if is_cloud else 'Lokal'} · {clean_name}",
            provider=provider,
            model_name=clean_name,
            endpoint=ep,
            is_cloud=is_cloud,
            supports_vision=True,
            notes="Benutzerdefiniertes Modell",
        )
        customs = [c.to_dict() for c in self._custom_profiles() if c.id != pid]
        customs.append(prof.to_dict())
        self.memory.set_pref("custom_models", customs)
        self.selected_model_id = pid
        self.memory.set_pref("selected_model_id", pid)
        self._sync_voice_chat_from_profile(prof)
        self._log("model", f"Modell hinzugefügt & gewählt: {prof.label}")
        return {"ok": True, "profile": prof.to_dict()}

    def delete_custom_model(self, model_id: str) -> bool:
        customs = [c.to_dict() for c in self._custom_profiles() if c.id != model_id]
        self.memory.set_pref("custom_models", customs)
        if self.selected_model_id == model_id:
            self.selected_model_id = DEFAULT_MODEL_PROFILES[0].id
            self.memory.set_pref("selected_model_id", self.selected_model_id)
            self._sync_voice_chat_from_profile(DEFAULT_MODEL_PROFILES[0])
        return True

    def save_provider_config(self, provider: str, base_url: str, enabled: bool = True) -> dict[str, Any]:
        if provider not in NETWORK_PROVIDERS:
            return {"ok": False, "error": f"Provider '{provider}' ist kein konfigurierbarer Netzwerk-Provider."}
        ok, err = validate_provider_url(provider, base_url)
        if not ok:
            return {"ok": False, "error": err}
        cfg = self.provider_configs.get(provider) or ProviderConfig(provider=provider, base_url=base_url.strip())
        cfg.base_url = base_url.strip()
        cfg.enabled = bool(enabled)
        self.provider_configs[provider] = cfg
        self._persist_provider_configs()
        self._log("provider", f"Provider-Konfiguration gespeichert: {provider} ({cfg.base_url})")
        return {"ok": True, "config": cfg.to_dict()}

    def set_routing(self, payload: dict[str, Any]) -> dict[str, Any]:
        cur = self.routing_config.to_dict()
        for key in ("voice_chat_model", "vision_model", "stt_tts_profile", "live_vision_bridge_mode"):
            if key in payload and payload[key] is not None:
                cur[key] = payload[key]
        new_cfg = ModalityRoutingConfig.from_dict(cur)
        # Validate provider identifiers
        for role_name, ref in (("voice_chat_model", new_cfg.voice_chat_model), ("vision_model", new_cfg.vision_model)):
            if ref.provider not in PROVIDER_REGISTRY:
                return {"ok": False, "error": f"Unbekannter Provider für {role_name}: {ref.provider}"}
        self.routing_config = new_cfg
        self._persist_routing_config()
        self.last_decision = (
            f"Routing aktualisiert · Gespräch: {new_cfg.voice_chat_model.provider}/{new_cfg.voice_chat_model.model_id} · "
            f"Sehen: {new_cfg.vision_model.provider}/{new_cfg.vision_model.model_id}"
        )
        self._log("routing", self.last_decision)
        return {"ok": True, "routing_config_v2": self.routing_config.to_dict()}

    def save_pairing(self, setup_code: str, robot_ip: str = "", robot_name: str = "", verify: bool = False) -> dict[str, Any]:
        parsed = PollenSetupCodeParser.parse(setup_code)
        if parsed is None:
            return {
                "ok": False,
                "error": "Ungültiger Setup-Code. Erwartetes Format: md1:<robot_id>:<64-Hex-Zeichen> (optional 18-stellige Seriennummer davor).",
            }
        # Store strictly in Windows DPAPI vault — NEVER in SQLite!
        self.secrets.set_secret(ROBOT_SETUP_CODE_KEY, parsed.canonical_code)
        self.robot_name = robot_name.strip() or parsed.robot_id
        if robot_ip.strip():
            self.robot_ip = robot_ip.strip()
        self.memory.set_pref("robot_name", self.robot_name)
        self.memory.set_pref("robot_ip", self.robot_ip)
        self._log("pairing", f"Setup-Code für {parsed.robot_id} sicher im Windows DPAPI-Tresor gespeichert.")

        res: dict[str, Any] = {
            "ok": True,
            "robot_id": parsed.robot_id,
            "robot_name": self.robot_name,
            "robot_ip": self.robot_ip,
            "secrets": self.secrets.status(),
            "message_de": f"Microduck „{self.robot_name}“ sicher gekoppelt (Setup-Code im DPAPI-Tresor).",
        }
        if verify and self.robot_ip:
            res["lane_9444"] = verify_lane_9444(self.robot_ip, parsed)
        return res

    def probe_robot_ports(self, ip: str = "", verify_noise: bool = False) -> dict[str, Any]:
        target_ip = (ip or self.robot_ip).strip()
        raw_code = self.secrets.get_secret(ROBOT_SETUP_CODE_KEY)
        parsed = PollenSetupCodeParser.parse(raw_code) if raw_code else None
        diag = diagnose_ports(target_ip, has_setup_code=(parsed is not None))
        if verify_noise and parsed is not None and diag.get("ok"):
            if diag["ports"].get("9444", {}).get("open"):
                diag["noise_9444"] = verify_lane_9444(target_ip, parsed)
            if diag["ports"].get("9446", {}).get("open"):
                diag["noise_9446"] = verify_audio_9446(target_ip, parsed)
        return diag

    def _log(self, kind: str, msg: str) -> None:
        self.event_log.append({"t": round(time.time(), 2), "kind": kind, "msg": msg})
        if len(self.event_log) > 120:
            self.event_log = self.event_log[-120:]

    def _any_active_cloud_route(self) -> bool:
        if not self.allow_cloud:
            return False
        vc_cloud = is_cloud_provider(self.routing_config.voice_chat_model.provider)
        vis_cloud = is_cloud_provider(self.routing_config.vision_model.provider)
        return vc_cloud or vis_cloud or self.live.active

    def _active_rpc_caller(self):
        """Return an RPC caller targeting real Noise 9444 if paired & non-simulated, else offline adapter."""
        raw_code = self.secrets.get_secret(ROBOT_SETUP_CODE_KEY)
        parsed = PollenSetupCodeParser.parse(raw_code) if raw_code else None
        active = self.duck_store.get_duck()
        target_ip = (active.get("ip") or self.robot_ip or "").strip()
        if not active.get("is_simulated", True) and target_ip and parsed is not None:
            def _live_call(method: str, params: dict[str, Any] | None = None) -> dict[str, Any]:
                res = send_noise_rpc(target_ip, parsed, method, params, timeout=2.5)
                if not res.get("ok"):
                    return res
                return res
            return _live_call
        return self.offline_rpc.call

    def refresh_capabilities(self) -> dict[str, Any]:
        raw_code = self.secrets.get_secret(ROBOT_SETUP_CODE_KEY) or ""
        active = self.duck_store.get_duck()
        ip = (active.get("ip") or self.robot_ip or "").strip()
        if active.get("is_simulated", True):
            cap = self.capability_discovery.discover(rpc_caller=self.offline_rpc.call)
        else:
            cap = self.capability_discovery.discover(ip=ip, setup_code=raw_code)
        self.capabilities = cap
        return cap

    def switch_active_duck(self, duck_id: str) -> dict[str, Any]:
        try:
            duck = self.duck_store.select_duck(duck_id)
        except KeyError as ex:
            return {"ok": False, "error": str(ex)}
        self.robot_name = str(duck.get("name") or "")
        self.robot_ip = str(duck.get("ip") or "")
        self.memory.set_pref("robot_name", self.robot_name)
        self.memory.set_pref("robot_ip", self.robot_ip)
        self.skill_manager.on_reconnect()
        self.gaze_controller.set_mode("off")
        self.sequences.cancel()
        if duck.get("is_simulated", True):
            self.transport = SimulatorRobotTransport()
        self.refresh_capabilities()
        self._log("duck", f"Aktive Ente gewechselt auf: {duck['name']} ({duck['duck_id']})")
        return {"ok": True, "active_duck": duck, "capabilities": self.capabilities}

    def _target_robot_ip(self, explicit_ip: str = "") -> str:
        active = self.duck_store.get_duck()
        return (explicit_ip or self.robot_ip or str(active.get("ip") or "")).strip()

    def test_duck_speaker(self, ip: str = "", speak_confirmation: bool = True) -> dict[str, Any]:
        """Play a 2-tone confirmation chime (and optional German voice confirmation) on the duck's speaker via Noise 9446."""
        target_ip = self._target_robot_ip(ip)
        raw_code = self.secrets.get_secret(ROBOT_SETUP_CODE_KEY)
        parsed = PollenSetupCodeParser.parse(raw_code) if raw_code else None
        if not target_ip or parsed is None:
            return {
                "ok": False,
                "played_on_duck": False,
                "latency_ms": 0.0,
                "reason": "not_paired",
                "message_de": (
                    "Ente noch nicht vollständig gekoppelt (IP-Adresse & Setup-Code erforderlich). "
                    "Bitte zuerst unter 5 · Einstellungen → Verbindung koppeln."
                ),
            }
        chime_res = play_chime_on_duck_9446(target_ip, parsed, timeout=4.0)
        if not chime_res.get("ok"):
            self._log("audio", f"Enten-Lautsprecher-Test fehlgeschlagen: {chime_res.get('message_de', '')}")
            return {
                "ok": False,
                "played_on_duck": False,
                "latency_ms": chime_res.get("latency_ms", 0.0),
                "reason": chime_res.get("reason", "audio_play_error"),
                "message_de": chime_res.get("message_de", "Enten-Lautsprecher nicht erreichbar."),
            }
        voice_played = False
        if speak_confirmation:
            wav_bytes = synthesize_german_wav_windows("Hallo! Enten-Lautsprecher funktioniert!", timeout_s=6.0)
            if wav_bytes:
                wav_res = play_wav_on_duck_9446(target_ip, parsed, wav_bytes, timeout=5.0)
                voice_played = bool(wav_res.get("ok"))
        msg = chime_res.get("message_de", "Test-Ton auf der Ente abgespielt.")
        if voice_played:
            msg += " Sprachbestätigung ebenfalls auf der Ente abgespielt."
        self.last_decision = msg
        self._log("audio", msg)
        return {
            "ok": True,
            "played_on_duck": True,
            "voice_played": voice_played,
            "latency_ms": chime_res.get("latency_ms", 0.0),
            "bytes_sent": chime_res.get("bytes_sent", 0),
            "message_de": msg,
        }

    def speak_on_duck_async(self, text: str) -> bool:
        """Synthesize German WAV and stream to the duck's speaker on Port 9446 in a background daemon thread."""
        clean = (text or "").strip()
        if not clean or not self.use_duck_speaker or not self.speech_enabled:
            return False
        tel = self.transport.get_telemetry()
        if tel.is_simulated or not tel.connected:
            return False
        target_ip = self._target_robot_ip()
        raw_code = self.secrets.get_secret(ROBOT_SETUP_CODE_KEY)
        parsed = PollenSetupCodeParser.parse(raw_code) if raw_code else None
        if not target_ip or parsed is None:
            return False

        def _worker() -> None:
            sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            sock.settimeout(0.8)
            try:
                if sock.connect_ex((target_ip, AUDIO_BRIDGE_PORT)) != 0:
                    return
            except Exception:
                return
            finally:
                try:
                    sock.close()
                except Exception:
                    pass
            wav_bytes = synthesize_german_wav_windows(clean, timeout_s=8.0)
            if not wav_bytes:
                return
            try:
                play_wav_on_duck_9446(target_ip, parsed, wav_bytes, timeout=5.0)
            except Exception:
                pass

        threading.Thread(target=_worker, name="microduck-speak-9446", daemon=True).start()
        return True

    def auto_setup_audio_bridge(
        self,
        ip: str = "",
        username: str = "",
        password: str = "",
        expected_fingerprint: str = "",
        binary_path: str = "",
        allow_fingerprint_update: bool = False,
    ) -> dict[str, Any]:
        """Zero-typing 1-Click SSH Audio-Bridge installer with Auto-TOFU, Persistent-First & instant chime test."""
        ok_bin, resolved_bin, bin_err = validate_ssh_bridge_binary_path(binary_path)
        if not ok_bin or resolved_bin is None:
            return {
                "ok": False,
                "reason": "binary_path_not_allowed",
                "error": bin_err,
                "message_de": bin_err,
            }
        target_ip = self._target_robot_ip(ip)
        res = install_audio_bridge(
            ip=target_ip,
            username=(username or "").strip() or DEFAULT_SSH_USERNAME,
            password=password or "",
            expected_fingerprint=expected_fingerprint or "",
            binary_path=resolved_bin,
            secrets_store=self.secrets,
            allow_fingerprint_update=allow_fingerprint_update,
            persistent_first=True,
        )
        if res.get("ok"):
            self._log("ssh", res.get("message_de", "Audio-Bridge eingerichtet."))
            speaker_res = self.test_duck_speaker(ip=target_ip, speak_confirmation=False)
            res["speaker_test"] = speaker_res
            if speaker_res.get("played_on_duck"):
                res["message_de"] = f"{res.get('message_de', '')} 🔊 Bestätigungston auf der Ente abgespielt!"
        else:
            self._log("ssh", f"Audio-Bridge Einrichtung gestoppt: {res.get('message_de', res.get('reason', ''))}")
        return res

    def status_snapshot(self) -> dict[str, Any]:
        tel = self.transport.get_telemetry()
        prof = self.current_profile()
        vc = self.routing_config.voice_chat_model
        vis = self.routing_config.vision_model
        active_duck = self.duck_store.get_duck()
        target_ip = self._target_robot_ip()
        default_bin_found = resolve_default_audio_bridge_binary(PROJECT_ROOT) is not None
        pinned_fp_present = bool(get_pinned_fingerprint(self.secrets, target_ip)) if target_ip else False
        return {
            "simulated": tel.is_simulated,
            "connected": tel.connected,
            "robot_name": self.robot_name or ("Testadapter (Simuliert)" if tel.is_simulated else ""),
            "robot_ip": self.robot_ip,
            "default_ssh_binary_found": default_bin_found,
            "pinned_ssh_fingerprint_present": pinned_fp_present,
            "app_language": self.app_language,
            "supported_languages": list(ALLOWED_LANGUAGES),
            "onboarding_completed": self.onboarding_completed,
            "active_duck": {
                "duck_id": active_duck["duck_id"],
                "name": active_duck["name"],
                "ip": active_duck.get("ip", ""),
                "serial": active_duck.get("serial", ""),
                "is_simulated": bool(active_duck.get("is_simulated", True)),
            },
            "ducks": self.duck_store.list_ducks(),
            "priority": self.arbiter.status(),
            "attention": self.gaze_controller.status(),
            "native_follow": self.native_follow_state,
            "capabilities": self.capabilities,
            "posture": tel.posture.value,
            "motors_enabled": tel.motors_enabled,
            "battery_pct": tel.battery_pct,
            "motor_temp_c": tel.motor_temp_c,
            "operating_level": self.safety.level.value,
            "dev_mode": self.dev_mode,
            "host_lease": {
                "host_id": self.lease.host_id,
                "owns_control": self.lease.owns_control,
                "epoch": self.lease.epoch,
                "status": self.lease.handover_status,
            },
            "sensors": {
                "mic_enabled": self.mic_enabled,
                "camera_enabled": self.camera_enabled,
                "speech_enabled": self.speech_enabled,
                "use_duck_speaker": self.use_duck_speaker,
                "camera_covered": self.camera_covered,
                "last_frame_age_ms": self.last_frame_age_ms,
                "audio_source": "duck_only" if not tel.is_simulated else "simuliert_kein_host_audio",
            },
            "pet": self.pet.snapshot(),
            "model": {
                "selected_id": prof.id,
                "selected_label": vc.label or prof.label,
                "provider": vc.provider,
                "model_name": vc.model_id,
                "vision_provider": vis.provider,
                "vision_model": vis.model_id,
                "is_cloud": is_cloud_provider(vc.provider),
                "allow_cloud": self.allow_cloud,
                "voice_style": self.voice_style,
                "wake_word": self.wake_word,
                "profiles": [p.to_dict() for p in self.list_model_profiles()],
                "last_meta": self.last_model_meta,
            },
            "provider_registry": PROVIDER_REGISTRY,
            "provider_configs_v2": {k: v.to_dict() for k, v in self.provider_configs.items()},
            "routing_config_v2": self.routing_config.to_dict(),
            "discovered_models_cache": self.discovered_models_cache,
            "secrets": self.secrets.status(),
            "privacy": {
                "person_recognition_enabled": self.person_recognition_enabled,
                "guest_mode": self.guest_mode,
                "cloud_active": self._any_active_cloud_route(),
            },
            "live": {
                "active": self.live.active,
                "provider": self.live.provider,
                "model": self.live.model,
                "status": self.live.status_text,
            },
            "last_decision": self.last_decision,
            "routines": self.memory.list_routines(),
            "objects": [{"id": o["id"], "label": o["label"], "category": o["category"], "views_count": len(o["views"])} for o in self.memory.list_objects()],
            "persons": self.memory.list_persons(),
            "memories": self.memory.list_memories()[:30],
            "pending_routine": self.pending_routine,
            "events": self.event_log[-30:],
            "v4": self.v4_companion_snapshot(),
        }

    def set_host_handover(self, action: str) -> dict[str, Any]:
        if action == "release":
            self.lease.owns_control = False
            self.lease.epoch += 1
            self.lease.handover_status = "Steuerung abgegeben (bereit für Mobilgerät)"
            self.safety.active_host_owner = False
            self.safety.notify_connection_lost()
            self.last_decision = "Steuerung an Mobilgerät abgegeben. Alte Befehle verworfen."
            self._log("handover", self.last_decision)
        elif action == "take":
            self.lease.owns_control = True
            self.lease.epoch += 1
            self.lease.handover_status = "Aktiv (Windows)"
            self.safety.active_host_owner = True
            self.safety.notify_connection_lost()
            tel = self.transport.get_telemetry()
            self.last_decision = f"Steuerung übernommen (Haltung geprüft: {tel.posture.value})."
            self._log("handover", self.last_decision)
        else:
            return {"ok": False, "error": "Unbekannte Übergabeaktion."}
        return {"ok": True, "lease": self.lease.handover_status}

    def handle_utterance(self, text: str, source_str: str = "user_voice", image_b64: str | None = None) -> dict[str, Any]:
        source = InputSource(source_str)
        now = time.time()

        # 1. Deterministic safety command parser ALWAYS runs first (never bypassed by Cloud or Local LLM!)
        parsed = parse_deterministic_command(text, source)
        if parsed.intent == Intent.STOP:
            if self.live.active:
                self.live.stop()
            self.sequences.cancel()
            self.gaze_controller.set_mode("off")
            self.arbiter.trigger_emergency_stop("Not-Stopp ausgelöst")
            dec = self.safety.evaluate(Intent.STOP, self.transport.get_telemetry())
            rpc_res = self.transport.send_rpc(dec.rpc_method, dec.rpc_params) if dec.rpc_method else {}
            self.last_decision = dec.user_message_de
            self._log("stop", self.last_decision)
            return {"ok": True, "intent": "STOP", "reply": dec.user_message_de, "rpc": rpc_res, "bypassed_llm": True}

        if parsed.intent == Intent.QUIET:
            msg = self.pet.on_rejection(now)
            self.last_decision = "Ruhemodus sofort aktiviert (mind. 30 Min Pause)."
            self._log("pet", self.last_decision)
            return {"ok": True, "intent": "QUIET", "reply": msg, "bypassed_llm": True}

        if parsed.intent != Intent.NONE:
            tel = self.transport.get_telemetry()
            dec = self.safety.evaluate(parsed.intent, tel)
            rpc_res = None
            if dec.allowed and dec.rpc_method:
                rpc_res = self.transport.send_rpc(dec.rpc_method, dec.rpc_params)
                if dec.action_code == "send_sit_toggle" and rpc_res.get("ok"):
                    self.safety.notify_posture_confirmed()
            self.last_decision = f"Deterministisch ({dec.action_code}): {dec.user_message_de}"
            self._log("command", self.last_decision)
            return {"ok": True, "intent": parsed.intent.value, "decision": dec.action_code, "reply": dec.user_message_de, "rpc": rpc_res, "bypassed_llm": True}

        # 2. Built-in Pollen Microduck skills triggered verbally (always gated by OperatingLevel & negation/question guard!)
        if source in (InputSource.USER_VOICE, InputSource.USER_UI):
            norm = normalize_text(text)
            negated_or_q = is_negated_or_question(text)

            # Negative feedback is intentionally matched even though it contains "nicht"
            if "mach das bitte nicht mehr" in norm or "nicht mehr machen" in norm:
                msg, gesture = self.pet.on_negative_feedback(now)
                self.memory.add_memory(f"emo-neg-{int(now)}", "emotional", f"Unerwünschtes Verhalten: {text[:120]}", 0.85)
                self.last_decision = "Negatives Feedback gespeichert, Spieltrieb gedämpft."
                self._log("feedback", self.last_decision)
                return {"ok": True, "reply": msg, "gesture": gesture}

            if not negated_or_q:
                if any(k in norm for k in ("licht an", "licht aus", "taschenlampe")):
                    return self.trigger_builtin_skill("flashlight")
                if "theremin" in norm:
                    return self.trigger_builtin_skill("theremin")
                if "laser" in norm:
                    return self.trigger_builtin_skill("laser")
                if "fussball" in norm or "fußball" in norm:
                    return self.trigger_builtin_skill("soccer_auto" if ("selbst" in norm or "auto" in norm) else "soccer")
                if "erkunde" in norm or "autonom" in norm:
                    return self.trigger_builtin_skill("autonomous")
                if "freu dich" in norm:
                    return self.trigger_builtin_skill("happy")
                if norm in ("genau so", "genau") and self.pending_routine:
                    pr = self.pending_routine
                    saved = self.memory.upsert_routine(pr["id"], pr["trigger_phrase"], pr["actions"])
                    self.pending_routine = None
                    self.memory.add_memory(f"ep-{int(now)}", "episodic", f"Neuen Trick „{saved['trigger_phrase']}“ gelernt.", 0.8)
                    self.last_decision = f"Routine „{saved['trigger_phrase']}“ nach Bestätigung gespeichert."
                    self._log("learn", self.last_decision)
                    return {"ok": True, "reply": f"Gemerkt! Wenn du „{saved['trigger_phrase']}“ sagst, mach ich das.", "saved_routine": saved}

                if any(p in norm for p in ("brav gemacht", "gute ente", "das gefällt mir", "besonders lustig")):
                    msg, gesture = self.pet.on_praise_or_pet(now)
                    self.memory.add_memory(f"emo-{int(now)}", "emotional", f"Positives Feedback: {text[:120]}", 0.75)
                    self.last_decision = "Positives Feedback im emotionalen Gedächtnis vermerkt."
                    self._log("feedback", self.last_decision)
                    return {"ok": True, "reply": msg, "gesture": gesture}

                for r in self.memory.list_routines():
                    if normalize_text(r["trigger_phrase"]) in norm:
                        if self.safety.level.value < OperatingLevel.SEATED_COMPANION.value:
                            self.last_decision = f"Routine „{r['trigger_phrase']}“ erkannt, aber in Stufe 1 gesperrt."
                            return {"ok": True, "reply": "Ich kenn den Trick, darf mich im Diagnosemodus aber nicht bewegen.", "routine": r["trigger_phrase"]}
                        self.last_decision = f"Gelernte Routine „{r['trigger_phrase']}“ ausgeführt: {', '.join(r['actions'])}."
                        self._log("routine", self.last_decision)
                        return {"ok": True, "reply": f"Mach ich gern: {', '.join(r['actions'])}!", "routine": r}

                matched_seq = self.sequences.find_by_voice_trigger(text)
                if matched_seq is not None:
                    if self.safety.level.value < OperatingLevel.SEATED_COMPANION.value:
                        self.last_decision = f"Ablauf-Trick „{matched_seq['name']}“ erkannt, aber in Stufe 1 gesperrt."
                        return {"ok": True, "reply": "Ich kenn den Ablauf, darf mich im Diagnosemodus aber nicht bewegen.", "sequence": matched_seq["name"]}
                    self.last_decision = f"Ablauf-Trick „{matched_seq['name']}“ per Sprach-Trigger ausgelöst."
                    self._log("sequence", self.last_decision)
                    return {"ok": True, "reply": f"Starte meinen Trick „{matched_seq['name']}“!", "sequence": matched_seq}

        # 3. Vision freshness check
        if image_b64 and (not self.camera_enabled or self.camera_covered):
            reply = "Meine Kamera ist gerade aus oder verdeckt – ich kann leider nichts sicher sehen."
            self.last_decision = reply
            return {"ok": True, "reply": reply, "camera_unavailable": True}

        # 4. Split Modality Routing: Vision queries -> vision_model; Dialog queries -> voice_chat_model
        use_vision = bool(image_b64 and self.camera_enabled and not self.camera_covered)
        target = self.routing_config.vision_model if use_vision else self.routing_config.voice_chat_model
        prov_cfg = self.provider_configs.get(target.provider) or ProviderConfig(
            provider=target.provider,
            base_url=str(PROVIDER_REGISTRY.get(target.provider, {}).get("default_base_url", "")),
        )
        sys_prompt = self.build_duck_system_prompt()
        reply, meta = call_unified_model(
            config=prov_cfg,
            target=target,
            secrets=self.secrets,
            system_prompt=sys_prompt,
            history=self.conversation_tail,
            user_text=text,
            image_b64=image_b64 if use_vision else None,
            allow_cloud=self.allow_cloud,
        )
        meta["routing_role"] = "vision" if use_vision else "voice_chat"
        self.last_model_meta = meta
        if meta.get("ok"):
            self.conversation_tail.append({"role": "user", "content": text[:400]})
            self.conversation_tail.append({"role": "assistant", "content": reply[:400]})
            if len(self.conversation_tail) > 40:
                self.conversation_tail = self.conversation_tail[-40:]
        role_label = "Sehen" if use_vision else "Gespräch"
        self.last_decision = f"Antwort ({role_label}) über {target.provider}/{target.model_id} ({meta.get('latency_ms', '?')} ms, ohne Motorbefehl)."
        self._log("dialog", self.last_decision)
        if meta.get("ok") and self.speech_enabled and not self.transport.get_telemetry().is_simulated:
            self.speak_on_duck_async(reply)
        return {"ok": True, "reply": reply, "meta": meta, "bypassed_llm": False}

    def _on_live_user_transcript(self, text: str) -> None:
        parsed = parse_deterministic_command(text, InputSource.USER_VOICE)
        if parsed.intent == Intent.STOP:
            self.live.stop()
            self.handle_utterance("Stopp", "user_voice")
        elif parsed.intent == Intent.QUIET:
            self.live.stop()
            self.handle_utterance("Ruhe", "user_voice")

    def build_duck_system_prompt(self) -> str:
        mem_hint = ", ".join(m["content"] for m in self.memory.list_memories()[:4])
        obj_hint = ", ".join(o["label"] for o in self.memory.list_objects()[:5])
        people_hint = ", ".join(p["display_name"] for p in self.memory.list_persons()[:5])
        episodic_ctx = self.memory.build_verified_episodic_context(limit=5)
        pet_snap = self.pet.snapshot()
        return (
            "Du bist Microduck, ein kleines, neugieriges, liebenswertes, gelegentlich leicht freches Roboter-Haustier "
            "mit subtilem österreichischem Einschlag. Antworte natürlich und kurz auf Deutsch (1 bis 2 Sätze). "
            "Erfinde niemals gemeinsame Erlebnisse. Gib niemals Motor- oder Shellbefehle aus. "
            f"Aktueller innerer Zustand: Stimmung={pet_snap['mood']}, Neugier={pet_snap['curiosity']}, "
            f"Spieltrieb={pet_snap['playfulness']}, Energie={pet_snap['energy']}, Müdigkeit={pet_snap['fatigue']}. "
            + (f"Vertraute Personen: {people_hint}. " if people_hint else "")
            + (f"Bekannte Dinge: {obj_hint}. " if obj_hint else "")
            + (f"Echte Erinnerungen: {mem_hint}. " if mem_hint else "")
            + episodic_ctx
        )

    def start_live_audio(self, provider: str, model: str = "") -> dict[str, Any]:
        if not self.allow_cloud:
            return {"ok": False, "error": "Cloud-Schutz aktiv (Offline-Standard). Bitte zuerst Cloud-Modelle erlauben."}
        key = self.secrets.get_secret(f"{provider}_api_key") or ""
        res = self.live.start(provider, model, key, self.build_duck_system_prompt())
        if res.get("ok"):
            self.last_decision = f"Cloud-Live gestartet: {provider} ({res.get('model')})"
            self._log("live", self.last_decision)
        return res

    def train_person_photos(
        self,
        name: str,
        consent: bool,
        rgb32_b64_list: list[str] | None = None,
        images_b64_list: list[str] | None = None,
    ) -> dict[str, Any]:
        clean = name.strip()
        if not consent or not clean:
            return {"ok": False, "error": "Name und ausdrückliche Einwilligung sind erforderlich."}
        vectors: list[list[float]] = []
        skipped_multi = 0
        if images_b64_list and self.neural_face is not None:
            for img_b64 in images_b64_list[:16]:
                raw = base64.b64decode(img_b64)
                res = self.neural_face.extract_all_face_embeddings(raw)
                if not res["ok"]:
                    continue
                if res["faces_found"] == 1:
                    vectors.append(res["faces"][0]["vector"])
                else:
                    skipped_multi += 1
            if not vectors and skipped_multi > 0:
                for img_b64 in images_b64_list[:16]:
                    res = self.neural_face.extract_primary_face_embedding(base64.b64decode(img_b64))
                    if res["ok"]:
                        vectors.append(res["vector"])
            if prune_enrollment_vectors is not None and len(vectors) >= 3:
                vectors = prune_enrollment_vectors(vectors)
            mode_label = "SFace-128D"
        elif rgb32_b64_list:
            for patch_b64 in rgb32_b64_list[:12]:
                vectors.append(extract_from_b64_rgb32(patch_b64))
            mode_label = "Patch-128D"
        else:
            return {"ok": False, "error": "Mindestens ein Foto erforderlich."}
        if not vectors:
            return {"ok": False, "error": "Kein klares Gesicht auf den gewählten Fotos gefunden."}
        pid = f"person-{normalize_text(clean).replace(' ', '-')}"
        saved = self.memory.append_person_vectors(pid, clean, True, vectors)
        self.person_recognition_enabled = True
        extra = f" ({skipped_multi} Gruppenfoto(s) übersprungen)" if skipped_multi else ""
        self.last_decision = f"{clean} mit {len(vectors)} Foto(s) per {mode_label} lokal eingelernt{extra} (Rohfotos verworfen)."
        self._log("person", self.last_decision)
        return {"ok": True, "person": saved, "detail": self.last_decision}

    def recognize_person_photo(self, rgb32_b64: str = "", image_b64: str = "") -> dict[str, Any]:
        profiles = self.memory.load_consented_person_vectors()
        if image_b64 and self.neural_face is not None and match_sface_128d is not None:
            raw = base64.b64decode(image_b64)
            det = self.neural_face.extract_all_face_embeddings(raw)
            if not det["ok"]:
                return {"ok": True, "status": "no_face", "name": None, "names": [], "detail": "Kein Gesicht auf dem Prüffoto erkannt."}
            matches = [match_sface_128d(f["vector"], profiles, self.person_recognition_enabled, self.guest_mode) for f in det["faces"]]
            recognized = [m for m in matches if m["status"] == "recognized"]
            unknown_cnt = sum(1 for m in matches if m["status"] != "recognized")
            if recognized:
                names = list(dict.fromkeys(m["name"] for m in recognized))
                parts = [f"{m['name']} ({int(m['score']*100)} %)" for m in recognized]
                if unknown_cnt:
                    parts.append(f"{unknown_cnt} unbekannte Person(en)")
                detail = "Erkannt: " + ", ".join(parts) + " · SFace-128D lokal"
                res = {"ok": True, "status": "recognized", "name": names[0], "names": names, "score": recognized[0]["score"], "detail": detail}
            else:
                res = {"ok": True, **matches[0], "names": []}
            self.last_decision = f"Lokale Gesichtsprüfung: {res['detail']}"
            self._log("person", self.last_decision)
            return res
        query = extract_from_b64_rgb32(rgb32_b64)
        res = match_face_128d(query, profiles, self.person_recognition_enabled, self.guest_mode)
        self.last_decision = f"Lokale Gesichtsprüfung: {res['detail']}"
        self._log("person", self.last_decision)
        return {"ok": True, **res}

    def trigger_builtin_skill(self, skill: str) -> dict[str, Any]:
        lvl = self.safety.level.value
        if skill in ("laser", "soccer", "soccer_auto", "autonomous") and lvl < OperatingLevel.SUPERVISED_PLAY.value:
            msg = f"„{skill}“ braucht Stufe 3 (Beaufsichtigtes Spielen mit freier Bodenfläche & Gamepad)."
            self.last_decision = msg
            return {"ok": False, "reply": msg, "bypassed_llm": True}
        if skill in ("happy", "curious", "head_tilt", "nod", "quack", "theremin", "flashlight") and lvl < OperatingLevel.SEATED_COMPANION.value:
            msg = f"„{skill}“ braucht mindestens Stufe 2 (Begleitmodus im Sitzen)."
            self.last_decision = msg
            return {"ok": False, "reply": msg, "bypassed_llm": True}
        if skill == "flashlight":
            self._flashlight_on = not self._flashlight_on
            flashlight_params = {"on": self._flashlight_on}
        else:
            flashlight_params = {"on": True}
        mapping = {
            "flashlight": ("robot.flashlight", flashlight_params, "Gesichtslicht umgeschaltet!"),
            "theremin": ("robot.theremin", {"active": True}, "Theremin-Modus gestartet!"),
            "laser": ("robot.laser_track", {"active": True}, "Laser-Verfolgung gestartet!"),
            "soccer": ("robot.soccer", {"active": True, "autonomous": False}, "Fußball (Handsteuerung) gestartet!"),
            "soccer_auto": ("robot.soccer", {"active": True, "autonomous": True}, "Autonomer Fußball gestartet!"),
            "autonomous": ("robot.autonomous", {"active": True}, "Erkundungsmodus (autod) gestartet!"),
            "quack": ("robot.sound", {"name": "quack", "beak_open": 0.9}, "Quak!"),
            "happy": ("robot.do", {"skill": "happy"}, "Juhu! *freut sich*"),
            "curious": ("robot.do", {"skill": "curious"}, "*legt den Kopf neugierig schief*"),
            "head_tilt": ("robot.do", {"skill": "head_tilt"}, "*legt den Kopf schief*"),
            "nod": ("robot.do", {"skill": "nod"}, "*nickt zustimmend*"),
        }
        method, params, reply = mapping.get(skill, ("robot.do", {"skill": skill}, f"Fähigkeit „{skill}“ ausgelöst."))
        rpc_res = self.transport.send_rpc(method, params)
        self.last_decision = f"Eingebaute Fähigkeit ({method}): {reply}"
        self._log("skill", self.last_decision)
        return {"ok": True, "reply": reply, "rpc": rpc_res, "bypassed_llm": True}

    def send_teleop(self, kind: str, data: dict[str, Any]) -> dict[str, Any]:
        lvl = self.safety.level.value
        # Manual input claims Priority 3 (MANUAL) with 2.5s override lock — NEVER auto-clears Emergency Stop!
        grant = self.arbiter.notify_manual_input(f"teleop:{kind}")
        if not grant.get("granted"):
            return {
                "ok": False,
                "reason": grant.get("reason", "priority_blocked"),
                "reply": grant.get("message_de", "Steuerung blockiert (Not-Stopp oder Sicherheitssperre aktiv)."),
            }
        if kind == "head":
            if lvl < OperatingLevel.SEATED_COMPANION.value:
                return {"ok": False, "reply": "Kopfsteuerung braucht mindestens Stufe 2."}
            pitch = float(data.get("pitch", 0.0))
            yaw = float(data.get("yaw", 0.0))
            if not (math.isfinite(pitch) and math.isfinite(yaw)):
                return {"ok": False, "error": "invalid_float", "reply": "Ungültige Kopf-Koordinaten (NaN/Inf)."}
            params = {
                "neck_pitch": 0.0,
                "head_pitch": pitch,
                "head_yaw": yaw,
                "head_roll": 0.0,
            }
            rpc = self.transport.send_rpc("robot.head", params)
            self.last_decision = f"Kopfsteuerung: pitch={params['head_pitch']}, yaw={params['head_yaw']}"
            return {"ok": True, "reply": self.last_decision, "rpc": rpc}
        if kind == "move":
            vx = float(data.get("vx", 0.0))
            vyaw = float(data.get("vyaw", 0.0))
            if not (math.isfinite(vx) and math.isfinite(vyaw)):
                return {"ok": False, "error": "invalid_float", "reply": "Ungültige Fahrwerte (NaN/Inf)."}
            if (vx != 0.0 or vyaw != 0.0) and lvl < OperatingLevel.SUPERVISED_PLAY.value:
                return {"ok": False, "reply": "Fahren/Drehen braucht Stufe 3 (Beaufsichtigtes Spielen)."}
            params = {"vx": vx, "vy": 0.0, "vyaw": vyaw}
            rpc = self.transport.send_rpc("robot.move", params)
            self.last_decision = f"Fahrtsteuerung: vx={vx}, vyaw={vyaw}"
            return {"ok": True, "reply": self.last_decision, "rpc": rpc}
        return {"ok": False, "error": "unknown_teleop"}

    def set_language(self, lang: str) -> dict[str, Any]:
        clean = (lang or "").strip().lower()
        if clean not in ALLOWED_LANGUAGES:
            return {
                "ok": False,
                "error": "unsupported_language",
                "supported": list(ALLOWED_LANGUAGES),
            }
        self.app_language = clean
        self.memory.set_pref("app_language", clean)
        self._log("i18n", f"App-Sprache gesetzt: {clean}")
        return {
            "ok": True,
            "app_language": clean,
            "supported_languages": list(ALLOWED_LANGUAGES),
        }

    def propose_routine(self, trigger_phrase: str, actions: list[str]) -> dict[str, Any]:
        ok, msg = validate_custom_routine(trigger_phrase, actions)
        if not ok:
            return {"ok": False, "error": msg}
        rid = f"routine-{normalize_text(trigger_phrase).replace(' ', '-')}"
        self.pending_routine = {"id": rid, "trigger_phrase": trigger_phrase.strip(), "actions": actions}
        self.last_decision = f"Lernvorschau bereit für „{trigger_phrase}“ → {', '.join(actions)}. Warte auf 'Genau so'."
        return {"ok": True, "pending": self.pending_routine, "message": self.last_decision}


def make_handler(ctrl: MicroduckController, csrf_token: str):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def _send(self, body: bytes, mime: str = "application/json", status: int = 200) -> None:
            self.send_response(status)
            self.send_header("Content-Type", f"{mime}; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Frame-Options", "DENY")
            self.send_header("Content-Security-Policy", STRICT_CSP)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def _check_host_and_origin(self) -> bool:
            port = getattr(self.server, "server_port", None)
            allowed_hosts = {"127.0.0.1", "localhost"}
            allowed_origins = {"http://127.0.0.1", "http://localhost"}
            if port is not None:
                allowed_hosts.update({f"127.0.0.1:{port}", f"localhost:{port}"})
                allowed_origins.update({f"http://127.0.0.1:{port}", f"http://localhost:{port}"})
            host = (self.headers.get("Host") or "").strip().lower()
            if host not in allowed_hosts:
                self._send(json.dumps({"ok": False, "error": "forbidden_host"}).encode("utf-8"), status=403)
                return False
            origin = (self.headers.get("Origin") or "").strip().lower()
            if origin and origin not in allowed_origins:
                self._send(json.dumps({"ok": False, "error": "forbidden_origin"}).encode("utf-8"), status=403)
                return False
            return True

        def _send_json(self, obj: dict[str, Any], status: int = 200) -> None:
            self._send(json.dumps(obj, ensure_ascii=False).encode("utf-8"), "application/json", status=status)

        def do_GET(self) -> None:
            try:
                if not self._check_host_and_origin():
                    return
                self._do_get_inner()
            except (ValueError, TypeError, KeyError) as exc:
                self._send_json({"ok": False, "error": f"bad_request: {exc}"}, status=400)
            except Exception as exc:
                self._send_json({"ok": False, "error": f"internal_error: {exc}"}, status=500)

        def _do_get_inner(self) -> None:
            parsed_url = urllib.parse.urlsplit(self.path)
            path = parsed_url.path
            qs = {k: v[0] for k, v in urllib.parse.parse_qs(parsed_url.query).items() if v}

            if path == "/":
                html = UI_HTML.read_text(encoding="utf-8").replace("__CSRF_TOKEN__", csrf_token)
                self._send(html.encode("utf-8"), "text/html")
                return
            if path == "/app.js":
                js_bytes = APP_JS.read_text(encoding="utf-8").encode("utf-8")
                self._send(js_bytes, "application/javascript")
                return
            if path in ("/api/status", "/api/state"):
                self._send_json(ctrl.status_snapshot())
                return
            if path == "/api/v4/companion":
                self._send_json(ctrl.v4_companion_snapshot())
                return
            if path == "/api/v4/local-models":
                self._send_json(ctrl.local_models.catalog_status())
                return
            if path.startswith("/api/i18n/"):
                lang = path[len("/api/i18n/") :].strip("/")
                bundle = load_i18n_bundle(lang)
                self._send_json(bundle, status=200 if bundle.get("ok") else 400)
                return
            # ── v3.0 Read Endpoints ──────────────────────────────────────────
            if path == "/api/v3/ducks":
                self._send_json({"ok": True, "active_duck_id": ctrl.duck_store.get_active_duck_id(), "ducks": ctrl.duck_store.list_ducks()})
                return
            if path == "/api/v3/capabilities":
                self._send_json(ctrl.capabilities)
                return
            if path == "/api/v3/priority":
                self._send_json({"ok": True, **ctrl.arbiter.status()})
                return
            if path == "/api/v3/settings":
                did = qs.get("duck_id") or None
                bundle = ctrl.settings_mgr.get_settings_bundle(did, capabilities=ctrl.capabilities)
                self._send_json(bundle)
                return
            if path == "/api/v3/attention":
                self._send_json({"ok": True, **ctrl.gaze_controller.status(), "native_follow": ctrl.native_follow_state})
                return
            if path == "/api/v3/controller/spec":
                self._send_json({"ok": True, "spec": ctrl.controller_config.get_spec()})
                return
            if path == "/api/v3/controller/bindings":
                did = qs.get("duck_id") or None
                skills = ctrl.skill_manager.list_skills(did, rpc_caller=ctrl._active_rpc_caller())
                inst = {s["name"] for s in skills["skills"]}
                out = ctrl.controller_config.get_bindings(did, installed_skills=inst, rpc_caller=ctrl._active_rpc_caller())
                self._send_json(out)
                return
            if path == "/api/v3/controller/profiles":
                did = qs.get("duck_id") or None
                self._send_json(ctrl.controller_config.list_profiles(did))
                return
            if path == "/api/v3/skills/catalog":
                robot_api = int(qs.get("model_api") or ctrl.capabilities.get("model_api", 3))
                out = ctrl.skill_catalog.query(
                    q=qs.get("q", ""),
                    author=qs.get("author", ""),
                    category=qs.get("category", ""),
                    source=qs.get("source", "all"),
                    compatible_only=qs.get("compatible", "").lower() in ("1", "true", "yes"),
                    robot_model_api=robot_api,
                    sort=qs.get("sort", "popularity"),
                    online=qs.get("online", "").lower() in ("1", "true", "yes"),
                )
                self._send_json(out)
                return
            if path == "/api/v3/skills/installed":
                did = qs.get("duck_id") or None
                out = ctrl.skill_manager.list_skills(did, rpc_caller=ctrl._active_rpc_caller())
                self._send_json(out)
                return
            if path == "/api/v3/sequences":
                did = qs.get("duck_id") or None
                self._send_json(ctrl.sequences.list_sequences(did))
                return
            self._send_json({"ok": False, "error": "not_found"}, status=404)

        def _handle_v3_post(self, path: str, data: dict[str, Any]) -> dict[str, Any]:
            did = data.get("duck_id") or None
            caller = ctrl._active_rpc_caller()
            tel = ctrl.transport.get_telemetry()

            # ── Ducks CRUD / Switch ──────────────────────────────────────────
            if path == "/api/v3/ducks":
                try:
                    duck = ctrl.duck_store.upsert_duck(
                        duck_id=data.get("duck_id") or None,
                        name=str(data.get("name", "")),
                        ip=str(data.get("ip", "")),
                        serial=str(data.get("serial", "")),
                        robot_id=str(data.get("robot_id", "")),
                        is_simulated=bool(data.get("is_simulated", False)),
                        mark_connected=bool(data.get("mark_connected", False)),
                        select=bool(data.get("select", False)),
                    )
                    if data.get("select"):
                        ctrl.switch_active_duck(duck["duck_id"])
                    return {"ok": True, "duck": duck, "ducks": ctrl.duck_store.list_ducks()}
                except Exception as ex:
                    return {"ok": False, "error": str(ex)}
            if path == "/api/v3/ducks/switch":
                return ctrl.switch_active_duck(str(data.get("duck_id", "")))
            if path == "/api/v3/ducks/delete":
                ok = ctrl.duck_store.delete_duck(str(data.get("duck_id", "")))
                return {"ok": ok, "ducks": ctrl.duck_store.list_ducks(), "active_duck_id": ctrl.duck_store.get_active_duck_id()}

            # ── Capabilities & Priority ──────────────────────────────────────
            if path == "/api/v3/capabilities/refresh":
                return ctrl.refresh_capabilities()
            if path == "/api/v3/priority/clear-emergency":
                return {"ok": True, **ctrl.arbiter.clear_emergency()}

            # ── Settings Read/Write/Reset & SSH Commands ─────────────────────
            if path == "/api/v3/settings/set":
                return ctrl.settings_mgr.set_setting(
                    did,
                    str(data.get("key", "")),
                    data.get("value"),
                    safety_confirmed=bool(data.get("safety_confirmed", False)),
                    rpc_caller=caller,
                )
            if path == "/api/v3/settings/reset":
                return ctrl.settings_mgr.reset_setting(did, str(data.get("key", "")), rpc_caller=caller)
            if path == "/api/v3/settings/ssh-command":
                key = str(data.get("key", "")).strip()
                if not key:
                    return {"ok": True, "command": generate_robotctl_list_command()}
                try:
                    cmd = generate_robotctl_set_command(key, data.get("value"))
                    return {"ok": True, "command": cmd, "list_command": generate_robotctl_list_command()}
                except Exception as ex:
                    return {"ok": False, "error": str(ex)}

            # ── Attention & Gaze Tracking ────────────────────────────────────
            if path == "/api/v3/attention/mode":
                return ctrl.gaze_controller.set_mode(
                    str(data.get("mode", "off")),
                    walk_enabled=bool(data.get("walk_enabled", False)),
                    walk_confirmed=bool(data.get("walk_confirmed", False)),
                    operating_level=ctrl.safety.level.value,
                )
            if path == "/api/v3/attention/params":
                ctrl.gaze_controller.params.update(data)
                return {"ok": True, "params": ctrl.gaze_controller.params.to_dict()}
            if path == "/api/v3/attention/step":
                return ctrl.gaze_controller.step(
                    list(data.get("detections") or []),
                    dt=data.get("dt"),
                    now=data.get("now"),
                )
            if path == "/api/v3/attention/native-follow":
                ctrl.native_follow_state = parse_native_follow_state(data.get("robot_state") or data)
                return {"ok": True, "native_follow": ctrl.native_follow_state}

            # ── Controller Bindings & Profiles ───────────────────────────────
            if path == "/api/v3/controller/bind":
                return ctrl.controller_config.bind_key(did, str(data.get("key", "")), str(data.get("skill", "")), rpc_caller=caller)
            if path == "/api/v3/controller/reset":
                return ctrl.controller_config.reset_bindings(did, rpc_caller=caller)
            if path == "/api/v3/controller/profiles/save":
                return ctrl.controller_config.save_custom_profile(did, str(data.get("name", "")), dict(data.get("bindings") or {}))
            if path == "/api/v3/controller/profiles/delete":
                return ctrl.controller_config.delete_custom_profile(did, str(data.get("name", "")))
            if path == "/api/v3/controller/profiles/apply":
                skills = ctrl.skill_manager.list_skills(did, rpc_caller=caller)
                inst = {s["name"] for s in skills["skills"]}
                skip_check = bool(data.get("skip_skill_check", False))
                return ctrl.controller_config.apply_profile(
                    did,
                    str(data.get("name", "")),
                    installed_skills=None if skip_check else inst,
                    rpc_caller=caller,
                )

            # ── Skills Store, Validation, Install/Remove/Execute & Local Import
            if path == "/api/v3/skills/detail":
                return ctrl.skill_catalog.fetch_model_detail(str(data.get("repo_id", "")), online=bool(data.get("online", False)))
            if path == "/api/v3/skills/validate":
                raw_b64 = data.get("onnx_b64")
                robot_api = int(data.get("robot_model_api") or ctrl.capabilities.get("model_api", 3))
                if raw_b64:
                    try:
                        raw_bytes = base64.b64decode(str(raw_b64))
                    except Exception:
                        return {"ok": False, "error": "Ungültige Base64-ONNX-Daten."}
                    return ctrl.skill_validator.validate_onnx_bytes(
                        raw_bytes,
                        manifest=data.get("manifest"),
                        expected_sha256=data.get("expected_sha256"),
                        robot_model_api=robot_api,
                    )
                if "command" in data and "command_min" in data and "command_max" in data:
                    return ctrl.skill_validator.validate_aim_command(data["command"], data["command_min"], data["command_max"])
                return ctrl.skill_validator.validate_manifest(
                    data.get("manifest"),
                    obs_len=data.get("obs_len"),
                    action_len=data.get("action_len"),
                    robot_model_api=robot_api,
                )
            if path == "/api/v3/skills/install":
                onnx_bytes = base64.b64decode(str(data["onnx_b64"])) if data.get("onnx_b64") else None
                robot_api = int(data.get("robot_model_api") or ctrl.capabilities.get("model_api", 3))
                return ctrl.skill_manager.install_skill(
                    did,
                    dict(data.get("skill") or data),
                    onnx_bytes=onnx_bytes,
                    manifest=data.get("manifest"),
                    community_approved=bool(data.get("community_approved", False)),
                    robot_model_api=robot_api,
                    rpc_caller=caller,
                )
            if path == "/api/v3/skills/remove":
                return ctrl.skill_manager.remove_skill(did, str(data.get("name", "")), rpc_caller=caller)
            if path == "/api/v3/skills/execute":
                # Server-authoritative safety: NEVER clear emergency stop and NEVER trust client safety overrides!
                mode_val = str(ctrl.settings_mgr.get_values(did).get("robot.mode", "walk"))
                return ctrl.skill_manager.execute_skill(
                    did,
                    str(data.get("name", "")),
                    connected=tel.connected,
                    posture=tel.posture.value,
                    mode=mode_val,
                    busy_action=tel.busy_action,
                    operating_level=ctrl.safety.level.value,
                    aim_command=data.get("command"),
                    hold_s=data.get("hold_s"),
                    rpc_caller=caller,
                )
            if path == "/api/v3/skills/favorite":
                return ctrl.skill_manager.set_favorite(did, str(data.get("name", "")), bool(data.get("favorite", True)))
            if path == "/api/v3/skills/reorder":
                return ctrl.skill_manager.reorder_skills(did, list(data.get("order") or []))
            if path == "/api/v3/skills/import-local":
                raw_files = data.get("files") or {}
                files_map: dict[str, bytes] = {}
                for fname, b64val in raw_files.items():
                    try:
                        files_map[str(fname)] = base64.b64decode(str(b64val))
                    except Exception:
                        return {"ok": False, "error": f"Base64-Fehler bei Datei: {fname}"}
                robot_api = int(data.get("robot_model_api") or ctrl.capabilities.get("model_api", 3))
                return ctrl.skill_manager.import_local_skill(
                    did,
                    skill_name=str(data.get("skill_name", "")),
                    files_map=files_map,
                    robot_model_api=robot_api,
                    rpc_caller=caller,
                )

            # ── Visual Sequence Editor ───────────────────────────────────────
            if path == "/api/v3/sequences/save":
                return ctrl.sequences.save_sequence(
                    did,
                    str(data.get("name", "")),
                    list(data.get("steps") or []),
                    int(data.get("repeats", 1)),
                    voice_trigger=str(data.get("voice_trigger", "")),
                    pad_button=str(data.get("pad_button", "")),
                )
            if path == "/api/v3/sequences/delete":
                return ctrl.sequences.delete_sequence(did, str(data.get("id", "")))
            if path == "/api/v3/sequences/run":
                # Server-authoritative safety: NEVER clear emergency stop and NEVER trust client safety overrides!
                return ctrl.sequences.run_sequence(
                    did,
                    str(data.get("id", "")),
                    connected=tel.connected,
                    operating_level=ctrl.safety.level.value,
                    arbiter=ctrl.arbiter,
                    rpc_caller=caller,
                )
            if path == "/api/v3/sequences/cancel":
                return ctrl.sequences.cancel()

            return {"ok": False, "error": f"unknown_v3_endpoint:{path}"}

        def _handle_v4_post(self, path: str, data: dict[str, Any]) -> dict[str, Any]:
            tel = ctrl.transport.get_telemetry()

            if path == "/api/v4/proactive/toggle":
                enabled = bool(data.get("enabled", True))
                snap = ctrl.proactive.set_enabled(enabled)
                ctrl.memory.set_pref("proactive_pet_enabled", enabled)
                ctrl._log("proactive", f"Proaktive DuFlex-Begleitung: {'AN' if enabled else 'AUS'}")
                return {"ok": True, "proactive": snap}

            if path == "/api/v4/proactive/tick":
                dec = ctrl.proactive.tick(
                    now=float(data["now"]) if "now" in data and data["now"] is not None else None,
                    hour_24=int(data["hour_24"]) if "hour_24" in data and data["hour_24"] is not None else None,
                    scene_novelty=float(data.get("scene_novelty", 0.0)),
                    person_present=bool(data.get("person_present", False)),
                    known_name=data.get("known_name") or None,
                    conversation_active=bool(data.get("conversation_active", ctrl.live.active)),
                    mic_muted=not ctrl.mic_enabled,
                    connected=tel.connected,
                    operating_level=ctrl.safety.level.value,
                )
                return {"ok": True, "decision": dec, "proactive": ctrl.proactive.snapshot()}

            if path == "/api/v4/episodes/add":
                summary = str(data.get("summary", "")).strip()
                if not summary:
                    return {"ok": False, "error": "summary_required", "message_de": "Bitte gib eine kurze Zusammenfassung ein."}
                ep = ctrl.memory.add_episode(
                    summary,
                    person_name=str(data.get("person_name", "")),
                    object_label=str(data.get("object_label", "")),
                    mood=str(data.get("mood", ctrl.pet.mood.value)),
                    importance=float(data.get("importance", 0.7)),
                )
                ctrl._log("episode", f"Episode gespeichert: {summary[:80]}")
                return {"ok": True, "episode": ep, "episodes": ctrl.memory.list_episodes(limit=25)}

            if path == "/api/v4/episodes/delete":
                ep_id = str(data.get("id", "")).strip()
                ok = ctrl.memory.delete_episode(ep_id)
                return {"ok": ok, "deleted": ep_id, "episodes": ctrl.memory.list_episodes(limit=25)}

            if path == "/api/v4/objects/recognize-color":
                img_input: Any = None
                if data.get("image_b64"):
                    img_input = str(data["image_b64"])
                elif data.get("color_preset") and str(data["color_preset"]) in BAMBU_A1_PLAY_TOKENS:
                    img_input = str(data["color_preset"])
                elif isinstance(data.get("rgb"), (list, tuple)) and len(data["rgb"]) == 3:
                    img_input = tuple(int(x) for x in data["rgb"])
                elif all(k in data for k in ("r", "g", "b")):
                    img_input = (int(data["r"]), int(data["g"]), int(data["b"]))
                else:
                    return {"ok": False, "error": "image_or_rgb_required", "message_de": "Bitte Foto, RGB-Farbe oder 3D-Spielstein-Vorlage übergeben."}

                vec = ctrl.visual_matcher.extract_descriptor(img_input)
                saved_profile = None
                save_label = str(data.get("save_label", "")).strip()
                if save_label:
                    oid = "vis-" + normalize_text(save_label).replace(" ", "-")
                    saved_profile = ctrl.memory.upsert_object_visual_vector(oid, save_label, vec)
                    ctrl._log("vision", f"Visuelles Objektprofil (96-D offline) gespeichert: {save_label}")

                stored = ctrl.memory.list_object_visual_vectors()
                obj_match = ctrl.visual_matcher.match_object(vec, stored)
                toy_match = ctrl.visual_matcher.detect_bambu_toy(img_input)
                return {
                    "ok": True,
                    "descriptor_dim": len(vec),
                    "saved_profile": saved_profile,
                    "object_match": obj_match,
                    "bambu_toy": toy_match,
                    "visual_objects": [
                        {"object_id": o["object_id"], "label": o["label"], "dim": o["dim"], "updated_at": o["updated_at"]}
                        for o in stored
                    ],
                }

            if path == "/api/v4/reconnect/config":
                if "auto_reconnect" in data:
                    enabled = bool(data["auto_reconnect"])
                    ctrl.reconnect.set_auto_reconnect(enabled)
                    ctrl.memory.set_pref("auto_reconnect_enabled", enabled)
                act = str(data.get("action", "")).strip().lower()
                if act == "disconnect":
                    ctrl.reconnect.on_disconnect(str(data.get("reason", "user_test_disconnect")))
                elif act == "connected":
                    ctrl.reconnect.on_connected()
                elif act == "offline":
                    ctrl.reconnect.mark_offline(str(data.get("reason", "manual_offline")))
                return {"ok": True, "reconnect": ctrl.reconnect.snapshot()}

            if path == "/api/v4/speech-play/start":
                activity = str(data.get("activity", "vocab_explorer"))
                lang = str(data.get("lang") or ctrl.app_language)
                res = ctrl.speech_play.start(activity, lang=lang)
                if res.get("ok"):
                    ctrl._log("speech_play", f"Sprachspiel gestartet: {activity} ({lang})")
                return {**res, "speech_play": ctrl.speech_play.snapshot(lang=lang)}

            if path == "/api/v4/speech-play/next":
                lang = str(data.get("lang") or ctrl.app_language)
                res = ctrl.speech_play.next_prompt(lang=lang)
                return {**res, "speech_play": ctrl.speech_play.snapshot(lang=lang)}

            if path == "/api/v4/audio/test-duck-speaker":
                return ctrl.test_duck_speaker(
                    ip=str(data.get("robot_ip", "")),
                    speak_confirmation=bool(data.get("speak_confirmation", True)),
                )

            if path == "/api/v4/local-models/download":
                model_id = str(data.get("model_id", "")).strip()
                consent = data.get("consent_confirmed") is True
                return ctrl.local_models.start_download(
                    model_id=model_id,
                    consent_confirmed=consent,
                    on_complete=ctrl._on_local_model_complete,
                )

            if path == "/api/v4/local-models/cancel":
                return ctrl.local_models.cancel_download(str(data.get("model_id", "")).strip())

            if path == "/api/v4/local-models/delete":
                model_id = str(data.get("model_id", "")).strip()
                res = ctrl.local_models.delete_local_model(model_id)
                if model_id == "sface_onnx" and res.get("ok"):
                    ctrl.reload_neural_face()
                return res

            return {"ok": False, "error": f"unknown_v4_endpoint:{path}"}

        def do_POST(self) -> None:
            try:
                if not self._check_host_and_origin():
                    return
                got_token = self.headers.get("X-Microduck-Token") or ""
                if not hmac.compare_digest(got_token, csrf_token):
                    # Drain small unread POST bodies (<= 64 KiB) so Windows TCP does not RST before the client reads 403
                    try:
                        cl = int(self.headers.get("Content-Length", "0"))
                        if 0 < cl <= 65_536:
                            self.rfile.read(cl)
                    except Exception:
                        pass
                    self._send_json({"ok": False, "error": "forbidden"}, status=403)
                    return
                raw_len = self.headers.get("Content-Length", "0")
                try:
                    length = int(raw_len)
                except (ValueError, TypeError):
                    self._send_json({"ok": False, "error": "invalid_content_length"}, status=400)
                    return
                if not 0 <= length <= 36_000_000:
                    self._send_json({"ok": False, "error": "invalid_length"}, status=413)
                    return
                try:
                    raw_body = self.rfile.read(length).decode("utf-8") if length > 0 else "{}"
                    data = json.loads(raw_body) if raw_body.strip() else {}
                except Exception:
                    self._send_json({"ok": False, "error": "invalid_json"}, status=400)
                    return
                if not isinstance(data, dict):
                    self._send_json({"ok": False, "error": "json_object_required"}, status=400)
                    return

                self._do_post_inner(data)
            except (ValueError, TypeError, KeyError, binascii.Error) as exc:
                self._send_json({"ok": False, "error": f"bad_request: {exc}"}, status=400)
            except Exception as exc:
                self._send_json({"ok": False, "error": f"internal_error: {exc}"}, status=500)

        def _do_post_inner(self, data: dict[str, Any]) -> None:
            path = urllib.parse.urlsplit(self.path).path
            if path == "/api/language":
                res = ctrl.set_language(str(data.get("lang") or data.get("language") or ""))
                self._send_json(res, status=200 if res.get("ok") else 400)
                return
            if path.startswith("/api/v3/"):
                res = self._handle_v3_post(path, data)
                self._send_json(res)
                return
            if path.startswith("/api/v4/"):
                res = self._handle_v4_post(path, data)
                self._send_json(res)
                return

            op = data.get("op")
            res: dict[str, Any]
            if op == "utterance":
                res = ctrl.handle_utterance(data.get("text", ""), data.get("source", "user_ui"), data.get("image_b64"))
            elif op == "stop":
                res = ctrl.handle_utterance("Stopp", "user_ui")
            elif op == "set_level":
                ok, msg = ctrl.safety.set_operating_level(
                    OperatingLevel(int(data.get("level", 1))),
                    bool(data.get("floor_confirmed", False)),
                    bool(data.get("gamepad_ready", False)),
                )
                ctrl.last_decision = msg
                res = {"ok": ok, "message": msg}
            elif op == "toggle":
                field = data.get("field")
                val = bool(data.get("value"))
                if field in ("mic_enabled", "camera_enabled", "speech_enabled", "use_duck_speaker", "camera_covered", "person_recognition_enabled", "guest_mode", "allow_cloud", "dev_mode"):
                    setattr(ctrl, field, val)
                    if field in ("allow_cloud", "use_duck_speaker"):
                        ctrl.memory.set_pref(field, val)
                    res = {"ok": True, field: val}
                else:
                    res = {"ok": False, "error": "unknown_field"}
            # ── v2.0 Onboarding ──────────────────────────────────────────────
            elif op == "onboarding_complete":
                ctrl.onboarding_completed = True
                ctrl.memory.set_pref("onboarding_completed", True)
                res = {"ok": True, "onboarding_completed": True}
            elif op == "onboarding_reset":
                ctrl.onboarding_completed = False
                ctrl.memory.set_pref("onboarding_completed", False)
                res = {"ok": True, "onboarding_completed": False}
            # ── v2.0 Guided Connection Center ────────────────────────────────
            elif op == "discover_ducks":
                res = discover_ducks(
                    timeout_s=float(data.get("timeout_s", 2.0)),
                    probe_subnet=bool(data.get("probe_subnet", True)),
                )
            elif op == "decode_qr_frame":
                res = decode_qr_image_b64(str(data.get("image_b64", "")))
            elif op == "save_pairing":
                res = ctrl.save_pairing(
                    setup_code=str(data.get("setup_code", "")),
                    robot_ip=str(data.get("robot_ip", "")),
                    robot_name=str(data.get("robot_name", "")),
                    verify=bool(data.get("verify", False)),
                )
            elif op == "probe_ports":
                res = ctrl.probe_robot_ports(
                    ip=str(data.get("robot_ip", "")),
                    verify_noise=bool(data.get("verify_noise", False)),
                )
            elif op == "ssh_poll_port22":
                res = poll_port_22(str(data.get("robot_ip", "") or ctrl.robot_ip))
            elif op == "ssh_fingerprint":
                res = get_host_fingerprint(str(data.get("robot_ip", "") or ctrl.robot_ip))
            elif op == "ssh_auto_setup_audio":
                res = ctrl.auto_setup_audio_bridge(
                    ip=str(data.get("robot_ip", "") or ctrl.robot_ip),
                    username=str(data.get("username", "")),
                    password=str(data.get("password", "")),
                    expected_fingerprint=str(data.get("expected_fingerprint", "")),
                    binary_path=str(data.get("binary_path", "")),
                    allow_fingerprint_update=bool(data.get("allow_fingerprint_update", False)),
                )
            elif op == "ssh_accept_changed_fingerprint":
                res = ctrl.auto_setup_audio_bridge(
                    ip=str(data.get("robot_ip", "") or ctrl.robot_ip),
                    username=str(data.get("username", "")),
                    password=str(data.get("password", "")),
                    expected_fingerprint="",
                    binary_path=str(data.get("binary_path", "")),
                    allow_fingerprint_update=True,
                )
            elif op == "test_duck_speaker":
                res = ctrl.test_duck_speaker(
                    ip=str(data.get("robot_ip", "")),
                    speak_confirmation=bool(data.get("speak_confirmation", True)),
                )
            elif op == "ssh_install_bridge":
                res = ctrl.auto_setup_audio_bridge(
                    ip=str(data.get("robot_ip", "") or ctrl.robot_ip),
                    username=str(data.get("username", "")),
                    password=str(data.get("password", "")),
                    expected_fingerprint=str(data.get("expected_fingerprint", "")),
                    binary_path=str(data.get("binary_path", "")),
                    allow_fingerprint_update=bool(data.get("allow_fingerprint_update", False)),
                )
            elif op == "ssh_uninstall_bridge":
                res = uninstall_audio_bridge(
                    ip=str(data.get("robot_ip", "") or ctrl.robot_ip),
                    username=str(data.get("username", "")) or DEFAULT_SSH_USERNAME,
                    password=str(data.get("password", "")),
                    expected_fingerprint=str(data.get("expected_fingerprint", "")),
                    secrets_store=ctrl.secrets,
                    allow_fingerprint_update=bool(data.get("allow_fingerprint_update", False)),
                )
            # ── v2.0 Multi-Provider Hub & Split Routing ──────────────────────
            elif op == "save_provider_config":
                res = ctrl.save_provider_config(
                    provider=str(data.get("provider", "")),
                    base_url=str(data.get("base_url", "")),
                    enabled=bool(data.get("enabled", True)),
                )
            elif op == "test_provider":
                prov = str(data.get("provider", ""))
                cfg = ctrl.provider_configs.get(prov)
                if cfg is None:
                    res = {"ok": False, "error": f"Unbekannter Provider: {prov}"}
                else:
                    if data.get("base_url"):
                        cfg = ProviderConfig(provider=prov, base_url=str(data["base_url"]), enabled=cfg.enabled)
                    r = test_connection(cfg, ctrl.secrets, allow_cloud=ctrl.allow_cloud)
                    if r.ok:
                        ctrl.discovered_models_cache[prov] = [m.to_dict() for m in r.models]
                        ctrl._persist_discovered_cache()
                    res = r.to_dict()
            elif op == "fetch_models":
                prov = str(data.get("provider", ""))
                cfg = ctrl.provider_configs.get(prov)
                if cfg is None:
                    res = {"ok": False, "error": f"Unbekannter Provider: {prov}"}
                else:
                    if data.get("base_url"):
                        cfg = ProviderConfig(provider=prov, base_url=str(data["base_url"]), enabled=cfg.enabled)
                    r = fetch_available_models(cfg, ctrl.secrets, allow_cloud=ctrl.allow_cloud)
                    if r.ok:
                        ctrl.discovered_models_cache[prov] = [m.to_dict() for m in r.models]
                        ctrl._persist_discovered_cache()
                    res = r.to_dict()
            elif op == "set_routing":
                res = ctrl.set_routing(data)
            elif op == "save_api_key":
                prov = str(data.get("provider", "")).strip()
                val = str(data.get("api_key", ""))
                if prov in KEYED_PROVIDERS:
                    ctrl.secrets.set_secret(f"{prov}_api_key", val)
                    ctrl._log("secrets", f"{prov.upper()} API-Key per Windows DPAPI aktualisiert.")
                    res = {"ok": True, "provider": prov, "secrets": ctrl.secrets.status()}
                else:
                    res = {"ok": False, "error": f"unknown_provider:{prov}"}
            # ── Legacy Model Selection + Pet / Memory / Sync / Live ──────────
            elif op == "select_model":
                mid = str(data.get("model_id", ""))
                ctrl.selected_model_id = mid
                ctrl.memory.set_pref("selected_model_id", mid)
                prof = ctrl.current_profile()
                ctrl._sync_voice_chat_from_profile(prof)
                ctrl.last_decision = f"Modell gewechselt auf {prof.label}."
                ctrl._log("model", ctrl.last_decision)
                res = {"ok": True, "profile": prof.to_dict()}
            elif op == "add_model":
                res = ctrl.add_custom_model(
                    data.get("label", ""),
                    data.get("provider", "gemini"),
                    data.get("model_name", ""),
                    data.get("endpoint", ""),
                )
            elif op == "delete_model":
                res = {"ok": ctrl.delete_custom_model(data.get("model_id", ""))}
            elif op == "duflex_probe":
                dec = ctrl.pet.evaluate_duflex_initiative(
                    time.time(),
                    int(data.get("hour", 15)),
                    float(data.get("novelty", 0.8)),
                    bool(data.get("person_present", True)),
                    data.get("known_name") or None,
                    not ctrl.mic_enabled,
                )
                ctrl.last_decision = f"DuFlex ({dec.mode}): {', '.join(dec.factors)}"
                res = {"ok": True, "mode": dec.mode, "gesture": dec.gesture, "utterance": dec.utterance, "factors": dec.factors}
            elif op == "builtin_skill":
                res = ctrl.trigger_builtin_skill(str(data.get("skill", "")))
            elif op == "teleop":
                res = ctrl.send_teleop(str(data.get("kind", "")), data)
            elif op == "add_memory":
                try:
                    m = ctrl.memory.add_memory(
                        f"{data.get('kind','episodic')}-{int(time.time()*1000)}",
                        data.get("kind", "episodic"),
                        data.get("content", ""),
                        float(data.get("importance", 0.7)),
                    )
                    res = {"ok": True, "memory": m}
                except ValueError as ex:
                    res = {"ok": False, "error": str(ex)}
            elif op == "delete_memory":
                res = {"ok": ctrl.memory.delete_memory(data.get("id", ""))}
            elif op == "handover":
                res = ctrl.set_host_handover(data.get("action", ""))
            elif op == "propose_routine":
                res = ctrl.propose_routine(data.get("trigger_phrase", ""), data.get("actions", []))
            elif op == "delete_routine":
                res = {"ok": ctrl.memory.delete_routine(data.get("id", ""))}
            elif op == "set_language":
                res = ctrl.set_language(str(data.get("lang") or data.get("language") or ""))
            elif op == "learn_object":
                saved = ctrl.memory.upsert_object(
                    f"obj-{normalize_text(data.get('label', 'ding')).replace(' ', '-')}",
                    data.get("label", "Lieblingstasse"),
                    data.get("category", "tasse"),
                    data.get("views", [[0.15, 0.35, 0.85, 0.35]]),
                )
                res = {"ok": True, "object": saved}
            elif op == "delete_object":
                res = {"ok": ctrl.memory.delete_object(data.get("id", ""))}
            elif op == "register_person":
                try:
                    saved = ctrl.memory.register_person(
                        f"person-{normalize_text(data.get('name', 'person')).replace(' ', '-')}",
                        data.get("name", ""),
                        bool(data.get("consent", False)),
                        data.get("vectors", [[0.5, 0.5, 0.5, 0.5]]),
                    )
                    res = {"ok": True, "person": saved}
                except ValueError as ex:
                    res = {"ok": False, "error": str(ex)}
            elif op == "train_person_photos":
                try:
                    res = ctrl.train_person_photos(
                        str(data.get("name", "")),
                        bool(data.get("consent", False)),
                        list(data.get("patches_b64", [])),
                        list(data.get("images_b64", [])),
                    )
                except Exception as ex:
                    res = {"ok": False, "error": str(ex)}
            elif op == "recognize_person_photo":
                try:
                    res = ctrl.recognize_person_photo(
                        str(data.get("patch_b64", "")),
                        str(data.get("image_b64", "")),
                    )
                except Exception as ex:
                    res = {"ok": False, "error": str(ex)}
            elif op == "live_start":
                res = ctrl.start_live_audio(str(data.get("provider", "gemini")), str(data.get("model", "")))
            elif op == "live_stop":
                ctrl.live.stop()
                res = {"ok": True}
            elif op == "live_audio":
                res = {"ok": ctrl.live.send_audio_b64(str(data.get("pcm_b64", "")))}
            elif op == "live_text":
                res = {"ok": ctrl.live.send_text(str(data.get("text", "")))}
            elif op == "live_poll":
                res = {"ok": True, "active": ctrl.live.active, "events": ctrl.live.poll_events(0.2)}
            elif op == "delete_person":
                res = {"ok": ctrl.memory.delete_person(data.get("id", ""))}
            elif op == "game":
                g = data.get("game")
                step = data.get("step")
                if g == "whats_missing" and step == "start":
                    res = ctrl.games.start_whats_missing(data.get("objects", []))
                elif g == "whats_missing" and step == "eval":
                    res = ctrl.games.evaluate_whats_missing(data.get("objects", []), float(data.get("confidence", 0.9)))
                elif g == "find_mug" and step == "start":
                    res = ctrl.games.start_find_mug(data.get("target", "Lieblingstasse"), data.get("candidates", []))
                elif g == "find_mug" and step == "feedback":
                    res = ctrl.games.feedback_find_mug(bool(data.get("confirmed", False)))
                elif g == "copy_me" and step == "start":
                    res = ctrl.games.start_copy_me()
                elif g == "copy_me" and step == "submit":
                    res = ctrl.games.submit_copy_me(bool(data.get("matched", False)), data.get("via", "app_confirm"))
                else:
                    res = {"ok": False, "error": "unknown_game_step"}
            elif op == "export_sync":
                try:
                    blob = ctrl.memory.export_encrypted(data.get("passphrase", ""))
                    res = {"ok": True, "bundle_b64": base64.b64encode(blob).decode("ascii")}
                except Exception as ex:
                    res = {"ok": False, "error": str(ex)}
            elif op == "import_sync":
                try:
                    blob = base64.b64decode(data.get("bundle_b64", ""))
                    if data.get("preview_only"):
                        res = {"ok": True, "preview": ctrl.memory.preview_import(blob, data.get("passphrase", ""))}
                    else:
                        res = {"ok": True, "applied": ctrl.memory.apply_import(blob, data.get("passphrase", ""))}
                except Exception as ex:
                    res = {"ok": False, "error": str(ex)}
            elif op == "connect_duck":
                name = str(data.get("robot_name", "")).strip()
                ip = str(data.get("robot_ip", "")).strip()
                ctrl.robot_name = name
                ctrl.robot_ip = ip
                ctrl.memory.set_pref("robot_name", name)
                ctrl.memory.set_pref("robot_ip", ip)
                if name:
                    t = DuckctlRobotTransport(name)
                    t.refresh_telemetry()
                    ctrl.transport = t
                    res = {"ok": True, "connected": t.get_telemetry().connected}
                else:
                    ctrl.transport = SimulatorRobotTransport()
                    res = {"ok": True, "simulated": True}
            else:
                res = {"ok": False, "error": "unknown_op"}
            self._send(json.dumps(res, ensure_ascii=False).encode("utf-8"))

    return Handler


def main() -> int:
    ap = argparse.ArgumentParser(description="Microduck Windows Companion")
    ap.add_argument("--port", type=int, default=8792)
    ap.add_argument("--no-browser", action="store_true")
    args = ap.parse_args()

    ctrl = MicroduckController()
    token = secrets.token_urlsafe(24)
    server = ThreadingHTTPServer(("127.0.0.1", args.port), make_handler(ctrl, token))
    url = f"http://127.0.0.1:{server.server_port}/"
    print(f"Microduck Windows Companion läuft auf {url} (Ende mit Strg+C)", flush=True)
    no_browser_env = os.environ.get("MICRODUCK_NO_BROWSER", "").strip().lower() in ("1", "true", "yes")
    if not args.no_browser and not no_browser_env:
        webbrowser.open(url)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        ctrl.memory.close()
        server.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
