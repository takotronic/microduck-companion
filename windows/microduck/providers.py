"""Unified Multi-Provider Registry, Discovery, Validation & Split Modality Routing for Windows Microduck v2.0.

Supports all 8 Microduck providers:
  1. `on_device`   — Android-only LiteRT on-device info entry (not callable on Windows)
  2. `local_lan`   — Local / LAN OpenAI-compatible & Ollama servers (Ollama, LM Studio, llama.cpp, vLLM)
  3. `gemini`      — Google Gemini API (v1beta REST + Live)
  4. `openai`      — OpenAI API (v1 REST + Realtime)
  5. `anthropic`   — Anthropic Claude API (POST /v1/messages, anthropic-version: 2023-06-01, Base64 Vision)
  6. `openrouter`  — OpenRouter API (OpenAI-compat + architecture.input_modalities discovery)
  7. `groq`        — Groq API (OpenAI-compat + Whisper STT discovery)
  8. `mistral`     — Mistral AI API (OpenAI-compat + capabilities.vision discovery)

Preserves backwards-compatible `ModelProfile`, `DEFAULT_MODEL_PROFILES`, and `call_model_profile`.
"""
from __future__ import annotations

from dataclasses import dataclass, field
import ipaddress
import json
import os
import socket
import time
from typing import Any
import urllib.error
import urllib.parse
import urllib.request

from .secrets_dpapi import WindowsSecretStore

ANTHROPIC_VERSION = "2023-06-01"
MAX_RESPONSE_BYTES = 4 * 1024 * 1024  # 4 MiB response cap
_ORIG_URLOPEN = urllib.request.urlopen


def default_local_llm_base_url() -> str:
    raw = os.environ.get("MICRODUCK_LOCAL_LLM_URL", "http://127.0.0.1:11434/v1").strip()
    return raw.rstrip("/") if raw else "http://127.0.0.1:11434/v1"


class _SameOriginRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Reject cross-origin redirects or HTTPS->HTTP downgrades to protect API keys and prevent SSRF."""

    @staticmethod
    def _origin(url: str) -> tuple[str, str, int]:
        p = urllib.parse.urlparse(url)
        scheme = (p.scheme or "").lower()
        host = (p.hostname or "").lower()
        port = p.port or (443 if scheme in ("https", "wss") else 80)
        return scheme, host, port

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        orig_scheme, orig_host, orig_port = self._origin(req.full_url)
        resolved = urllib.parse.urljoin(req.full_url, newurl)
        new_scheme, new_host, new_port = self._origin(resolved)
        if (orig_scheme, orig_host, orig_port) != (new_scheme, new_host, new_port):
            raise urllib.error.HTTPError(
                resolved,
                403,
                "Cross-origin redirect blocked by Microduck security policy",
                headers,
                fp,
            )
        return super().redirect_request(req, fp, code, msg, headers, resolved)


def _urlopen_safe(req: urllib.request.Request, timeout: float):
    # Preserve unittest.mock.patch("urllib.request.urlopen", ...) compatibility in tests
    if urllib.request.urlopen is not _ORIG_URLOPEN:
        return urllib.request.urlopen(req, timeout=timeout)
    opener = urllib.request.build_opener(_SameOriginRedirectHandler())
    return opener.open(req, timeout=timeout)


def _read_limited(resp: Any, max_bytes: int = MAX_RESPONSE_BYTES) -> bytes:
    try:
        data = resp.read(max_bytes + 1)
    except TypeError:
        data = resp.read()
    if len(data) > max_bytes:
        raise ValueError(f"Antwort überschreitet das maximale Größenlimit ({max_bytes} Bytes).")
    return data

PROVIDER_REGISTRY: dict[str, dict[str, Any]] = {
    "on_device": {
        "id": "on_device",
        "label": "On-Device (Android LiteRT)",
        "is_cloud": False,
        "requires_key": False,
        "android_only": True,
        "default_base_url": "",
        "protocol": "litert_local",
        "notes": "Läuft ausschließlich direkt auf Android (LiteRT / Gemma 4). Unter Windows stattdessen 'Lokaler / LAN-Server' nutzen.",
    },
    "local_lan": {
        "id": "local_lan",
        "label": "Lokal / LAN-Server (Ollama, LM Studio, llama.cpp, vLLM)",
        "is_cloud": False,
        "requires_key": False,
        "android_only": False,
        "default_base_url": default_local_llm_base_url(),
        "protocol": "openai_compat",
        "notes": "100 % lokal im eigenen Netz (Loopback, RFC-1918 oder .local). Optionaler API-Key für geschützte LAN-Gateways.",
    },
    "gemini": {
        "id": "gemini",
        "label": "Cloud · Google Gemini",
        "is_cloud": True,
        "requires_key": True,
        "android_only": False,
        "default_base_url": "https://generativelanguage.googleapis.com/v1beta",
        "protocol": "gemini",
        "notes": "Gemini Flash/Pro & Gemini Live (Echtzeit-Audio + Vision).",
    },
    "openai": {
        "id": "openai",
        "label": "Cloud · OpenAI",
        "is_cloud": True,
        "requires_key": True,
        "android_only": False,
        "default_base_url": "https://api.openai.com/v1",
        "protocol": "openai_compat",
        "notes": "GPT-Chat, Vision, Whisper STT & OpenAI Realtime Audio.",
    },
    "anthropic": {
        "id": "anthropic",
        "label": "Cloud · Anthropic Claude",
        "is_cloud": True,
        "requires_key": True,
        "android_only": False,
        "default_base_url": "https://api.anthropic.com/v1",
        "protocol": "anthropic",
        "notes": "Claude Sonnet/Opus/Haiku über /v1/messages mit nativer Base64-Vision.",
    },
    "openrouter": {
        "id": "openrouter",
        "label": "Cloud · OpenRouter",
        "is_cloud": True,
        "requires_key": True,
        "android_only": False,
        "default_base_url": "https://openrouter.ai/api/v1",
        "protocol": "openai_compat",
        "notes": "Zugang zu hunderten Chat- & Vision-Modellen über einen gemeinsamen Schlüssel.",
    },
    "groq": {
        "id": "groq",
        "label": "Cloud · Groq",
        "is_cloud": True,
        "requires_key": True,
        "android_only": False,
        "default_base_url": "https://api.groq.com/openai/v1",
        "protocol": "openai_compat",
        "notes": "Ultra-schnelle Inferenz (Llama, Vision & Whisper-Spracherkennung).",
    },
    "mistral": {
        "id": "mistral",
        "label": "Cloud · Mistral AI",
        "is_cloud": True,
        "requires_key": True,
        "android_only": False,
        "default_base_url": "https://api.mistral.ai/v1",
        "protocol": "openai_compat",
        "notes": "Europäische Sprach- & Vision-Modelle (Mistral, Pixtral, Ministral).",
    },
}

ALL_PROVIDERS: tuple[str, ...] = tuple(PROVIDER_REGISTRY.keys())
NETWORK_PROVIDERS: tuple[str, ...] = tuple(
    p for p, info in PROVIDER_REGISTRY.items() if not info.get("android_only")
)
CLOUD_PROVIDERS: tuple[str, ...] = tuple(
    p for p, info in PROVIDER_REGISTRY.items() if info.get("is_cloud")
)


def is_cloud_provider(provider: str) -> bool:
    return bool(PROVIDER_REGISTRY.get(provider, {}).get("is_cloud", True))


# ── v2.0 Data Models ─────────────────────────────────────────────────────────


@dataclass
class ProviderConfig:
    provider: str
    base_url: str
    enabled: bool = True
    label: str = ""
    extra_headers: dict[str, str] = field(default_factory=dict)
    timeout_s: float = 25.0

    def to_dict(self) -> dict[str, Any]:
        return {
            "provider": self.provider,
            "base_url": self.base_url,
            "enabled": self.enabled,
            "label": self.label or PROVIDER_REGISTRY.get(self.provider, {}).get("label", self.provider),
            "extra_headers": dict(self.extra_headers),
            "timeout_s": self.timeout_s,
        }

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> "ProviderConfig":
        prov = str(data.get("provider", "local_lan"))
        default_url = PROVIDER_REGISTRY.get(prov, {}).get("default_base_url", "")
        return cls(
            provider=prov,
            base_url=str(data.get("base_url") or default_url),
            enabled=bool(data.get("enabled", True)),
            label=str(data.get("label") or PROVIDER_REGISTRY.get(prov, {}).get("label", prov)),
            extra_headers=dict(data.get("extra_headers") or {}),
            timeout_s=float(data.get("timeout_s", 25.0)),
        )


@dataclass
class DiscoveredModel:
    provider: str
    model_id: str
    display_name: str
    category: str  # "realtime_audio" | "vision" | "chat_only" | "stt_whisper"
    supports_vision: bool = False
    supports_realtime_audio: bool = False
    supports_stt: bool = False
    context_length: int | None = None
    notes: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {
            "provider": self.provider,
            "model_id": self.model_id,
            "display_name": self.display_name,
            "category": self.category,
            "supports_vision": self.supports_vision,
            "supports_realtime_audio": self.supports_realtime_audio,
            "supports_stt": self.supports_stt,
            "context_length": self.context_length,
            "notes": self.notes,
        }

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> "DiscoveredModel":
        return cls(
            provider=str(data.get("provider", "local_lan")),
            model_id=str(data.get("model_id", "")),
            display_name=str(data.get("display_name") or data.get("model_id", "")),
            category=str(data.get("category", "chat_only")),
            supports_vision=bool(data.get("supports_vision", False)),
            supports_realtime_audio=bool(data.get("supports_realtime_audio", False)),
            supports_stt=bool(data.get("supports_stt", False)),
            context_length=data.get("context_length"),
            notes=str(data.get("notes", "")),
        )


@dataclass
class ConnectionTestResult:
    ok: bool
    provider: str
    latency_ms: float
    message_de: str
    http_status: int | None = None
    reason: str = ""
    models: list[DiscoveredModel] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        counts = {"realtime_audio": 0, "vision": 0, "chat_only": 0, "stt_whisper": 0}
        for m in self.models:
            if m.category in counts:
                counts[m.category] += 1
        return {
            "ok": self.ok,
            "provider": self.provider,
            "latency_ms": self.latency_ms,
            "message_de": self.message_de,
            "http_status": self.http_status,
            "reason": self.reason,
            "models_count": len(self.models),
            "category_counts": counts,
            "models": [m.to_dict() for m in self.models],
        }


@dataclass
class ModelSelectionRef:
    provider: str
    model_id: str
    label: str = ""
    supports_vision: bool = False
    supports_realtime_audio: bool = False

    def to_dict(self) -> dict[str, Any]:
        return {
            "provider": self.provider,
            "model_id": self.model_id,
            "label": self.label or f"{self.provider} · {self.model_id}",
            "supports_vision": self.supports_vision,
            "supports_realtime_audio": self.supports_realtime_audio,
        }

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> "ModelSelectionRef":
        return cls(
            provider=str(data.get("provider", "local_lan")),
            model_id=str(data.get("model_id", "llama3.2")),
            label=str(data.get("label", "")),
            supports_vision=bool(data.get("supports_vision", False)),
            supports_realtime_audio=bool(data.get("supports_realtime_audio", False)),
        )


@dataclass
class SttTtsProfile:
    stt_provider: str = "local"  # "local" | "groq_whisper" | "openai_whisper"
    stt_model: str = "parakeet-tdt-0.6b-v3"
    tts_provider: str = "local"
    tts_voice: str = "F1"

    def to_dict(self) -> dict[str, Any]:
        return {
            "stt_provider": self.stt_provider,
            "stt_model": self.stt_model,
            "tts_provider": self.tts_provider,
            "tts_voice": self.tts_voice,
        }

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> "SttTtsProfile":
        return cls(
            stt_provider=str(data.get("stt_provider", "local")),
            stt_model=str(data.get("stt_model", "parakeet-tdt-0.6b-v3")),
            tts_provider=str(data.get("tts_provider", "local")),
            tts_voice=str(data.get("tts_voice", "F1")),
        )


@dataclass
class ModalityRoutingConfig:
    voice_chat_model: ModelSelectionRef
    vision_model: ModelSelectionRef
    stt_tts_profile: SttTtsProfile = field(default_factory=SttTtsProfile)
    live_vision_bridge_mode: str = "auto"  # "auto" | "vision_model_snapshot" | "native_live" | "disabled"

    def to_dict(self) -> dict[str, Any]:
        return {
            "voice_chat_model": self.voice_chat_model.to_dict(),
            "vision_model": self.vision_model.to_dict(),
            "stt_tts_profile": self.stt_tts_profile.to_dict(),
            "live_vision_bridge_mode": self.live_vision_bridge_mode,
        }

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> "ModalityRoutingConfig":
        default = default_routing_config()
        vc = data.get("voice_chat_model")
        vis = data.get("vision_model")
        stt = data.get("stt_tts_profile")
        mode = str(data.get("live_vision_bridge_mode", "auto"))
        if mode not in ("auto", "vision_model_snapshot", "native_live", "disabled"):
            mode = "auto"
        return cls(
            voice_chat_model=ModelSelectionRef.from_dict(vc) if isinstance(vc, dict) else default.voice_chat_model,
            vision_model=ModelSelectionRef.from_dict(vis) if isinstance(vis, dict) else default.vision_model,
            stt_tts_profile=SttTtsProfile.from_dict(stt) if isinstance(stt, dict) else default.stt_tts_profile,
            live_vision_bridge_mode=mode,
        )


def default_provider_configs() -> dict[str, ProviderConfig]:
    out: dict[str, ProviderConfig] = {}
    for prov, meta in PROVIDER_REGISTRY.items():
        if meta.get("android_only"):
            continue
        base_url = default_local_llm_base_url() if prov == "local_lan" else str(meta["default_base_url"])
        out[prov] = ProviderConfig(
            provider=prov,
            base_url=base_url,
            enabled=(prov == "local_lan"),
            label=str(meta["label"]),
        )
    return out


def default_routing_config() -> ModalityRoutingConfig:
    local_default = ModelSelectionRef(
        provider="local_lan",
        model_id="llama3.2",
        label="Lokal · Ollama / OpenAI-kompatibel",
        supports_vision=True,
        supports_realtime_audio=False,
    )
    return ModalityRoutingConfig(
        voice_chat_model=local_default,
        vision_model=local_default,
        stt_tts_profile=SttTtsProfile(),
        live_vision_bridge_mode="auto",
    )


# ── URL Validation (Strict TLS for Cloud, Loopback/RFC-1918/.local for local_lan) ──


def _parse_ip_unwrapped(host: str) -> ipaddress.IPv4Address | ipaddress.IPv6Address | None:
    h = host.strip().lower().rstrip(".")
    if "%" in h:
        h = h.split("%", 1)[0]
    try:
        addr = ipaddress.ip_address(h)
        if isinstance(addr, ipaddress.IPv6Address) and addr.ipv4_mapped is not None:
            return addr.ipv4_mapped
        return addr
    except ValueError:
        return None


def _is_link_local_or_metadata_host(host: str) -> bool:
    addr = _parse_ip_unwrapped(host)
    if addr is None:
        return False
    if addr.is_link_local or addr.is_unspecified or addr.is_multicast:
        return True
    if isinstance(addr, ipaddress.IPv4Address) and addr in ipaddress.IPv4Network("169.254.0.0/16"):
        return True
    if isinstance(addr, ipaddress.IPv6Address) and addr in ipaddress.IPv6Network("fe80::/10"):
        return True
    return False


def _is_lan_or_loopback_host(host: str) -> bool:
    h = host.strip().lower().rstrip(".")
    if not h:
        return False
    if _is_link_local_or_metadata_host(h):
        return False
    if h == "localhost" or h.endswith(".local"):
        return True
    addr = _parse_ip_unwrapped(h)
    if addr is None:
        return False
    if addr.is_loopback:
        return True
    if isinstance(addr, ipaddress.IPv4Address):
        # Strictly RFC-1918 private networks: 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16
        rfc1918 = (
            ipaddress.IPv4Network("10.0.0.0/8"),
            ipaddress.IPv4Network("172.16.0.0/12"),
            ipaddress.IPv4Network("192.168.0.0/16"),
        )
        return any(addr in net for net in rfc1918)
    # IPv6 ULA (fc00::/7)
    return addr in ipaddress.IPv6Network("fc00::/7")


def validate_provider_url(provider: str, url: str) -> tuple[bool, str]:
    """Validate endpoint URL per provider security policy.

    - `on_device`: Android-only info entry (not a network endpoint).
    - Link-local / cloud metadata IPs (`169.254.0.0/16`, `fe80::/10`, `0.0.0.0`, `::`) are ALWAYS rejected!
    - Cloud providers (`gemini`, `openai`, `anthropic`, `openrouter`, `groq`, `mistral`):
      HTTPS or WSS is mandatory; plain HTTP/WS is always rejected.
    - `local_lan`: Strictly restricted to Loopback, RFC-1918 private IPs, IPv6 ULA, or `.local` hosts
      for BOTH HTTP/WS and HTTPS/WSS! Public hosts are always rejected.
    """
    if provider == "on_device":
        return False, "On-Device-Modelle laufen nur auf Android (LiteRT) und nutzen keine Netzwerk-URL."
    if provider not in PROVIDER_REGISTRY:
        return False, f"Unbekannter Provider: {provider}"

    raw = (url or "").strip()
    if not raw:
        return False, "Endpunkt-URL darf nicht leer sein."
    if any(ch.isspace() or ord(ch) < 32 for ch in raw):
        return False, "URL enthält ungültige Leer- oder Steuerzeichen."

    parsed = urllib.parse.urlparse(raw)
    scheme = (parsed.scheme or "").lower()
    host = parsed.hostname or ""
    if not host:
        return False, "Ungültige URL: Hostname fehlt."
    if parsed.username or parsed.password:
        return False, "Sicherheitsstopp: Zugangsdaten dürfen nicht direkt in der URL stehen."

    if _is_link_local_or_metadata_host(host):
        return (
            False,
            "Sicherheitsstopp: Link-Local- und Metadaten-Adressen (169.254.0.0/16, fe80::/10) sind gesperrt.",
        )

    if is_cloud_provider(provider):
        if scheme not in ("https", "wss"):
            return (
                False,
                f"Sicherheitsstopp: Cloud-Provider ({provider}) erfordern zwingend HTTPS oder WSS.",
            )
        return True, ""

    # local_lan: private RFC-1918 / loopback / ULA / .local ONLY, even over https:// or wss://!
    if scheme in ("http", "https", "ws", "wss"):
        if _is_lan_or_loopback_host(host):
            return True, ""
        return (
            False,
            "Sicherheitsstopp: 'Lokal / LAN-Server' erlaubt ausschließlich Loopback (127.0.0.1/localhost), "
            "RFC-1918 LAN-IPs oder .local-Hosts — öffentliche Ziele werden auch über HTTPS blockiert.",
        )
    return False, f"Nicht unterstütztes URL-Protokoll: {scheme or '(leer)'}."


# ── Model Discovery Parsers (All 7 Network Providers + Ollama /api/tags) ─────


def _classify_openai_model(model_id: str) -> tuple[str, bool, bool, bool] | None:
    low = model_id.lower()
    # Ignore pure embedding / moderation / image-gen / tts / legacy base models
    if any(skip in low for skip in ("embedding", "moderation", "dall-e", "tts-", "babbage", "davinci", "curie", "ada", "omni-moderation")):
        return None
    if "whisper" in low or "transcribe" in low:
        return ("stt_whisper", False, False, True)
    if "realtime" in low or "audio" in low:
        return ("realtime_audio", ("omni" in low), True, False)
    if any(tok in low for tok in ("gpt-4o", "gpt-4.1", "gpt-5", "gpt-6", "o1", "o3", "o4", "vision", "chatgpt-4o", "gpt-4-turbo")):
        return ("vision", True, False, False)
    if "gpt-" in low or low.startswith("o1") or low.startswith("o3"):
        return ("chat_only", False, False, False)
    return ("chat_only", False, False, False)


def _classify_local_lan_model(
    model_id: str,
    families: list[str] | None = None,
    capabilities: list[str] | None = None,
) -> tuple[str, bool, bool, bool]:
    low = model_id.lower()
    fam_set = {str(f).lower() for f in (families or [])}
    cap_set = {str(c).lower() for c in (capabilities or [])}
    if "whisper" in low or "parakeet" in low or "stt" in low:
        return ("stt_whisper", False, False, True)
    if any(tok in low for tok in ("minicpm-o", "lfm3-omni", "omni")):
        return ("realtime_audio", True, True, False)
    vision_hints = (
        "vl", "vision", "llava", "pixtral", "minicpm-v", "moondream",
        "internvl", "gemma3", "gemma-3", "gemma4", "gemma-4", "qwen4", "qwen2.5-vl", "qwen3-vl", "bakllava",
    )
    vision_fams = {"clip", "mllama", "qwen2vl", "qwen25vl", "qwen3vl", "gemma3", "gemma4", "llava"}
    if "vision" in cap_set or bool(fam_set & vision_fams) or any(tok in low for tok in vision_hints):
        return ("vision", True, False, False)
    return ("chat_only", False, False, False)


def parse_discovered_models(
    provider: str,
    raw_json: dict[str, Any] | list[Any] | None,
    ollama_tags_json: dict[str, Any] | None = None,
) -> list[DiscoveredModel]:
    """Parse provider `/models` (and optional Ollama `/api/tags`) payloads into categorized DiscoveredModels."""
    out: dict[str, DiscoveredModel] = {}

    if provider == "gemini":
        items = raw_json.get("models", []) if isinstance(raw_json, dict) else (raw_json or [])
        for m in items:
            if not isinstance(m, dict):
                continue
            name = str(m.get("name", ""))
            model_id = name[7:] if name.startswith("models/") else name
            if not model_id:
                continue
            low = model_id.lower()
            methods = [str(x) for x in (m.get("supportedGenerationMethods") or [])]
            if any(skip in low for skip in ("embedding", "aqa", "imagen", "veo", "lyria")):
                continue
            display = str(m.get("displayName") or model_id)
            ctx = m.get("inputTokenLimit")
            if "bidiGenerateContent" in methods or "live" in low:
                out[model_id] = DiscoveredModel(
                    provider="gemini",
                    model_id=model_id,
                    display_name=display,
                    category="realtime_audio",
                    supports_vision=True,
                    supports_realtime_audio=True,
                    context_length=ctx,
                    notes="bidiGenerateContent (Echtzeit-Audio + Vision)",
                )
            elif "generateContent" in methods or not methods:
                # Gemini & Gemma 3/4 support vision; plain text-bison / gemma-2 are chat_only
                has_vis = any(tok in low for tok in ("gemini", "gemma-3", "gemma-4", "vision"))
                out[model_id] = DiscoveredModel(
                    provider="gemini",
                    model_id=model_id,
                    display_name=display,
                    category="vision" if has_vis else "chat_only",
                    supports_vision=has_vis,
                    context_length=ctx,
                    notes="generateContent",
                )
        return sorted(out.values(), key=lambda x: (x.category, x.model_id))

    if provider == "openai":
        items = raw_json.get("data", []) if isinstance(raw_json, dict) else (raw_json or [])
        for m in items:
            if not isinstance(m, dict):
                continue
            mid = str(m.get("id", "")).strip()
            if not mid:
                continue
            cls = _classify_openai_model(mid)
            if cls is None:
                continue
            cat, vis, rt, stt = cls
            out[mid] = DiscoveredModel(
                provider="openai",
                model_id=mid,
                display_name=mid,
                category=cat,
                supports_vision=vis,
                supports_realtime_audio=rt,
                supports_stt=stt,
            )
        return sorted(out.values(), key=lambda x: (x.category, x.model_id))

    if provider == "anthropic":
        items = raw_json.get("data", []) if isinstance(raw_json, dict) else (raw_json or [])
        for m in items:
            if not isinstance(m, dict):
                continue
            mid = str(m.get("id", "")).strip()
            if not mid:
                continue
            low = mid.lower()
            display = str(m.get("display_name") or mid)
            caps = m.get("capabilities") if isinstance(m.get("capabilities"), dict) else {}
            if "vision" in caps:
                has_vis = bool(caps.get("vision"))
            else:
                has_vis = any(tok in low for tok in ("claude-3", "claude-4", "claude-sonnet", "claude-opus", "claude-haiku"))
            out[mid] = DiscoveredModel(
                provider="anthropic",
                model_id=mid,
                display_name=display,
                category="vision" if has_vis else "chat_only",
                supports_vision=has_vis,
                notes="Anthropic Messages API",
            )
        return sorted(out.values(), key=lambda x: (x.category, x.model_id))

    if provider == "openrouter":
        items = raw_json.get("data", []) if isinstance(raw_json, dict) else (raw_json or [])
        for m in items:
            if not isinstance(m, dict):
                continue
            mid = str(m.get("id", "")).strip()
            if not mid:
                continue
            arch = m.get("architecture") if isinstance(m.get("architecture"), dict) else {}
            in_mods_raw = arch.get("input_modalities") or m.get("input_modalities") or []
            in_mods = {str(x).lower() for x in in_mods_raw}
            modality_str = str(arch.get("modality", "")).lower()
            has_vis = ("image" in in_mods) or ("image" in modality_str)
            has_audio = ("audio" in in_mods) and ("realtime" in mid.lower())
            cat = "realtime_audio" if has_audio else ("vision" if has_vis else "chat_only")
            out[mid] = DiscoveredModel(
                provider="openrouter",
                model_id=mid,
                display_name=str(m.get("name") or mid),
                category=cat,
                supports_vision=has_vis,
                supports_realtime_audio=has_audio,
                context_length=m.get("context_length"),
            )
        return sorted(out.values(), key=lambda x: (x.category, x.model_id))

    if provider == "groq":
        items = raw_json.get("data", []) if isinstance(raw_json, dict) else (raw_json or [])
        for m in items:
            if not isinstance(m, dict):
                continue
            mid = str(m.get("id", "")).strip()
            if not mid:
                continue
            low = mid.lower()
            if "whisper" in low:
                cat, vis, stt = "stt_whisper", False, True
            elif any(tok in low for tok in ("vision", "llama-4", "maverick", "scout", "llava")):
                cat, vis, stt = "vision", True, False
            else:
                cat, vis, stt = "chat_only", False, False
            out[mid] = DiscoveredModel(
                provider="groq",
                model_id=mid,
                display_name=mid,
                category=cat,
                supports_vision=vis,
                supports_stt=stt,
                context_length=m.get("context_window"),
            )
        return sorted(out.values(), key=lambda x: (x.category, x.model_id))

    if provider == "mistral":
        items = raw_json.get("data", []) if isinstance(raw_json, dict) else (raw_json or [])
        for m in items:
            if not isinstance(m, dict):
                continue
            mid = str(m.get("id", "")).strip()
            if not mid:
                continue
            low = mid.lower()
            if "embed" in low or "moderation" in low or "ocr" in low:
                continue
            caps = m.get("capabilities") if isinstance(m.get("capabilities"), dict) else {}
            has_vis = bool(caps.get("vision")) or ("pixtral" in low)
            has_rt = "voxtral" in low
            cat = "realtime_audio" if has_rt else ("vision" if has_vis else "chat_only")
            out[mid] = DiscoveredModel(
                provider="mistral",
                model_id=mid,
                display_name=str(m.get("name") or mid),
                category=cat,
                supports_vision=has_vis,
                supports_realtime_audio=has_rt,
                context_length=m.get("max_context_length"),
            )
        return sorted(out.values(), key=lambda x: (x.category, x.model_id))

    if provider == "local_lan":
        # 1. OpenAI-compatible /v1/models
        if isinstance(raw_json, dict):
            items = raw_json.get("data", [])
        elif isinstance(raw_json, list):
            items = raw_json
        else:
            items = []
        for m in items:
            if not isinstance(m, dict):
                continue
            mid = str(m.get("id") or m.get("name") or "").strip()
            if not mid:
                continue
            cat, vis, rt, stt = _classify_local_lan_model(mid)
            out[mid] = DiscoveredModel(
                provider="local_lan",
                model_id=mid,
                display_name=mid,
                category=cat,
                supports_vision=vis,
                supports_realtime_audio=rt,
                supports_stt=stt,
                notes="OpenAI-kompatibel (/v1/models)",
            )
        # 2. Ollama /api/tags (optional enrichment or primary source)
        if isinstance(ollama_tags_json, dict):
            for om in ollama_tags_json.get("models", []):
                if not isinstance(om, dict):
                    continue
                mid = str(om.get("name") or om.get("model") or "").strip()
                if not mid:
                    continue
                details = om.get("details") if isinstance(om.get("details"), dict) else {}
                fams = list(details.get("families") or [])
                if details.get("family"):
                    fams.append(str(details["family"]))
                caps = list(om.get("capabilities") or [])
                cat, vis, rt, stt = _classify_local_lan_model(mid, families=fams, capabilities=caps)
                param_size = details.get("parameter_size", "")
                note = f"Ollama (/api/tags{', ' + param_size if param_size else ''})"
                out[mid] = DiscoveredModel(
                    provider="local_lan",
                    model_id=mid,
                    display_name=mid,
                    category=cat,
                    supports_vision=vis,
                    supports_realtime_audio=rt,
                    supports_stt=stt,
                    notes=note,
                )
        return sorted(out.values(), key=lambda x: (x.category, x.model_id))

    return []


# ── HTTP Error Classification (Clear German Troubleshooting Messages) ────────


def classify_http_error_de(provider: str, status: int, detail: str = "") -> tuple[str, str]:
    label = PROVIDER_REGISTRY.get(provider, {}).get("label", provider)
    short = f" ({detail[:140]})" if detail else ""
    if status == 401:
        return "http_401", f"{label}: Ungültiger oder fehlender API-Key (HTTP 401). Bitte Schlüssel prüfen."
    if status == 403:
        return "http_403", f"{label}: Zugriff verweigert (HTTP 403) — Berechtigung, Guthaben oder Region prüfen."
    if status == 404:
        return "http_404", f"{label}: Endpunkt oder Modell nicht gefunden (HTTP 404) — Basis-URL prüfen.{short}"
    if status == 429:
        return "http_429", f"{label}: Ratenlimit oder Kontingent erschöpft (HTTP 429) — kurz warten oder Tarif prüfen."
    if 500 <= status <= 599:
        return "http_5xx", f"{label}: Serverfehler beim Anbieter (HTTP {status}) — später erneut versuchen."
    return f"http_{status}", f"{label}: HTTP {status}{short}"


def _classify_network_exception_de(provider: str, exc: BaseException) -> tuple[str, str]:
    label = PROVIDER_REGISTRY.get(provider, {}).get("label", provider)
    if isinstance(exc, (TimeoutError, socket.timeout)):
        return "timeout", f"{label}: Zeitüberschreitung — Server antwortet nicht rechtzeitig."
    if isinstance(exc, urllib.error.URLError):
        reason = exc.reason
        if isinstance(reason, (TimeoutError, socket.timeout)):
            return "timeout", f"{label}: Zeitüberschreitung bei der Verbindung."
        if isinstance(reason, ConnectionRefusedError) or "refused" in str(reason).lower() or "10061" in str(reason):
            return "connection_refused", f"{label}: Verbindung abgelehnt — läuft der lokale/LAN-Server auf diesem Port?"
        return "network_error", f"{label}: Netzwerkfehler ({reason})."
    if isinstance(exc, ConnectionRefusedError):
        return "connection_refused", f"{label}: Verbindung abgelehnt — läuft der Dienst auf diesem Port?"
    return "error", f"{label}: Fehler bei der Anfrage ({exc})."


def _provider_headers(provider: str, api_key: str | None, extra: dict[str, str] | None = None) -> dict[str, str]:
    headers: dict[str, str] = {"Accept": "application/json"}
    if extra:
        for k, v in extra.items():
            if k and v:
                headers[str(k)] = str(v)
    if provider == "gemini":
        if api_key:
            headers["x-goog-api-key"] = api_key
    elif provider == "anthropic":
        headers["anthropic-version"] = ANTHROPIC_VERSION
        if api_key:
            headers["x-api-key"] = api_key
    else:
        if api_key:
            headers["Authorization"] = f"Bearer {api_key}"
        if provider == "openrouter":
            headers.setdefault("HTTP-Referer", "https://microduck.local")
            headers.setdefault("X-Title", "Microduck Companion")
    return headers


def _ollama_tags_url(base_url: str) -> str:
    p = urllib.parse.urlparse(base_url.strip())
    return f"{p.scheme}://{p.netloc}/api/tags"


def fetch_available_models(
    config: ProviderConfig,
    secrets: WindowsSecretStore,
    allow_cloud: bool = False,
) -> ConnectionTestResult:
    """Test connection to a provider and fetch + categorize all available models."""
    prov = config.provider
    t0 = time.perf_counter()

    if prov == "on_device":
        return ConnectionTestResult(
            ok=False,
            provider=prov,
            latency_ms=0.0,
            reason="android_only",
            message_de="On-Device (LiteRT) ist nur auf Android verfügbar — wähle unter Windows z. B. 'Lokal / LAN-Server'.",
        )

    if is_cloud_provider(prov) and not allow_cloud:
        return ConnectionTestResult(
            ok=False,
            provider=prov,
            latency_ms=0.0,
            reason="offline_guard",
            message_de="Offline-Schutz aktiv: Cloud-Zugriff ist gesperrt. Bitte Cloud-Modus bewusst einschalten.",
        )

    url_ok, url_err = validate_provider_url(prov, config.base_url)
    if not url_ok:
        return ConnectionTestResult(
            ok=False,
            provider=prov,
            latency_ms=0.0,
            reason="invalid_url",
            message_de=url_err,
        )

    api_key = secrets.get_secret(f"{prov}_api_key")
    if PROVIDER_REGISTRY.get(prov, {}).get("requires_key") and not api_key:
        label = PROVIDER_REGISTRY[prov]["label"]
        return ConnectionTestResult(
            ok=False,
            provider=prov,
            latency_ms=0.0,
            reason="missing_api_key",
            message_de=f"Kein API-Key für {label} hinterlegt. Bitte zuerst im DPAPI-Tresor speichern.",
        )

    base = config.base_url.strip().rstrip("/")
    models_url = f"{base}/models"
    headers = _provider_headers(prov, api_key, config.extra_headers)
    timeout = min(max(float(config.timeout_s), 2.0), 30.0)

    raw_json: dict[str, Any] | list[Any] | None = None
    ollama_json: dict[str, Any] | None = None
    primary_exc: BaseException | None = None

    try:
        req = urllib.request.Request(models_url, headers=headers, method="GET")
        with _urlopen_safe(req, timeout=timeout) as resp:
            raw_json = json.loads(_read_limited(resp).decode("utf-8"))
    except urllib.error.HTTPError as err:
        body = err.read(4096).decode("utf-8", "replace")[:200]
        if prov != "local_lan":
            ms = round((time.perf_counter() - t0) * 1000.0, 1)
            reason, msg = classify_http_error_de(prov, err.code, body)
            return ConnectionTestResult(
                ok=False, provider=prov, latency_ms=ms, http_status=err.code, reason=reason, message_de=msg
            )
        primary_exc = err
    except Exception as exc:
        if prov != "local_lan":
            ms = round((time.perf_counter() - t0) * 1000.0, 1)
            reason, msg = _classify_network_exception_de(prov, exc)
            return ConnectionTestResult(ok=False, provider=prov, latency_ms=ms, reason=reason, message_de=msg)
        primary_exc = exc

    # For local_lan, also probe Ollama /api/tags (enriching capabilities or acting as fallback if /v1/models 404s)
    if prov == "local_lan":
        try:
            tags_url = _ollama_tags_url(base)
            treq = urllib.request.Request(tags_url, headers=headers, method="GET")
            with _urlopen_safe(treq, timeout=min(timeout, 4.0)) as tresp:
                ollama_json = json.loads(_read_limited(tresp).decode("utf-8"))
        except Exception:
            ollama_json = None

        if raw_json is None and ollama_json is None and primary_exc is not None:
            ms = round((time.perf_counter() - t0) * 1000.0, 1)
            if isinstance(primary_exc, urllib.error.HTTPError):
                reason, msg = classify_http_error_de(prov, primary_exc.code)
                return ConnectionTestResult(
                    ok=False, provider=prov, latency_ms=ms, http_status=primary_exc.code, reason=reason, message_de=msg
                )
            reason, msg = _classify_network_exception_de(prov, primary_exc)
            return ConnectionTestResult(ok=False, provider=prov, latency_ms=ms, reason=reason, message_de=msg)

    models = parse_discovered_models(prov, raw_json, ollama_tags_json=ollama_json)
    ms = round((time.perf_counter() - t0) * 1000.0, 1)
    label = PROVIDER_REGISTRY.get(prov, {}).get("label", prov)
    return ConnectionTestResult(
        ok=True,
        provider=prov,
        latency_ms=ms,
        http_status=200,
        reason="ok",
        message_de=f"{label}: Verbunden ({ms} ms) · {len(models)} Modell(e) gefunden.",
        models=models,
    )


def test_connection(
    config: ProviderConfig,
    secrets: WindowsSecretStore,
    allow_cloud: bool = False,
) -> ConnectionTestResult:
    """Test connectivity + authentication + model discovery for a provider."""
    return fetch_available_models(config=config, secrets=secrets, allow_cloud=allow_cloud)


# ── Unified Payload Builders (OpenAI-compat, Gemini, Anthropic Claude) ───────


def build_openai_compat_payload(
    provider: str,
    model_id: str,
    system_prompt: str,
    history: list[dict[str, str]],
    user_text: str,
    image_b64: str | None = None,
) -> dict[str, Any]:
    user_content: Any = user_text[:1200]
    if image_b64:
        user_content = [
            {"type": "text", "text": user_text[:1200]},
            {"type": "image_url", "image_url": {"url": f"data:image/jpeg;base64,{image_b64}"}},
        ]
    messages = [{"role": "system", "content": system_prompt}, *history[-6:], {"role": "user", "content": user_content}]
    if provider == "openai":
        return {
            "model": model_id,
            "messages": messages,
            "max_completion_tokens": 180,
        }
    payload: dict[str, Any] = {
        "model": model_id,
        "messages": messages,
        "max_tokens": 180,
        "temperature": 0.35,
        "stream": False,
    }
    if provider == "local_lan":
        payload["chat_template_kwargs"] = {"enable_thinking": False}
    return payload


def build_gemini_payload(
    system_prompt: str,
    history: list[dict[str, str]],
    user_text: str,
    image_b64: str | None = None,
) -> dict[str, Any]:
    contents: list[dict[str, Any]] = []
    for turn in history[-6:]:
        role = "model" if turn.get("role") == "assistant" else "user"
        contents.append({"role": role, "parts": [{"text": str(turn.get("content", ""))}]})
    user_parts: list[dict[str, Any]] = [{"text": user_text[:1200]}]
    if image_b64:
        user_parts.append({"inline_data": {"mime_type": "image/jpeg", "data": image_b64}})
    contents.append({"role": "user", "parts": user_parts})
    return {
        "system_instruction": {"parts": [{"text": system_prompt}]},
        "contents": contents,
        "generationConfig": {"maxOutputTokens": 180, "temperature": 0.4},
    }


def build_anthropic_payload(
    model_id: str,
    system_prompt: str,
    history: list[dict[str, str]],
    user_text: str,
    image_b64: str | None = None,
) -> dict[str, Any]:
    messages: list[dict[str, Any]] = []
    for turn in history[-6:]:
        role = "assistant" if turn.get("role") == "assistant" else "user"
        messages.append({"role": role, "content": str(turn.get("content", ""))})
    if image_b64:
        user_content: Any = [
            {
                "type": "image",
                "source": {
                    "type": "base64",
                    "media_type": "image/jpeg",
                    "data": image_b64,
                },
            },
            {"type": "text", "text": user_text[:1200]},
        ]
    else:
        user_content = user_text[:1200]
    messages.append({"role": "user", "content": user_content})
    return {
        "model": model_id,
        "max_tokens": 220,
        "system": system_prompt,
        "messages": messages,
    }


def call_unified_model(
    config: ProviderConfig,
    target: ModelSelectionRef,
    secrets: WindowsSecretStore,
    system_prompt: str,
    history: list[dict[str, str]],
    user_text: str,
    image_b64: str | None = None,
    allow_cloud: bool = False,
) -> tuple[str, dict[str, Any]]:
    """Call any configured provider (OpenAI-compat, Gemini, Anthropic Claude, or Local/LAN)."""
    t0 = time.perf_counter()
    prov = target.provider or config.provider

    if prov == "on_device":
        return (
            "On-Device-Modelle (LiteRT) laufen nur auf Android. Wähle unter Windows einen lokalen/LAN-Server oder Cloud-Anbieter.",
            {"ok": False, "reason": "android_only", "provider": prov, "model": target.model_id},
        )

    if is_cloud_provider(prov) and not allow_cloud:
        return (
            "Cloud-Zugriff ist aktuell gesperrt (Offline-Schutz aktiv). Bitte Cloud-Modus bewusst einschalten oder lokales Modell wählen.",
            {"ok": False, "reason": "cloud_disabled", "provider": prov, "model": target.model_id},
        )

    url_ok, url_err = validate_provider_url(prov, config.base_url)
    if not url_ok:
        return url_err, {"ok": False, "reason": "invalid_url", "provider": prov, "model": target.model_id}

    if config.base_url.strip().lower().startswith("wss://"):
        return (
            f"Hinweis: {target.model_id} ist ein WebSocket-Realtime-Modell ({prov}). "
            "Für Text-/Bild-Einzelfragen wähle ein Chat- oder Vision-Modell.",
            {"ok": False, "reason": "realtime_ws_model", "provider": prov, "model": target.model_id},
        )

    api_key = secrets.get_secret(f"{prov}_api_key")
    if PROVIDER_REGISTRY.get(prov, {}).get("requires_key") and not api_key:
        label = PROVIDER_REGISTRY[prov]["label"]
        return (
            f"Kein API-Key für {label} hinterlegt. Bitte unter Werkstatt → Multi-Provider-Hub sicher speichern.",
            {"ok": False, "reason": f"missing_{prov}_key", "provider": prov, "model": target.model_id},
        )

    base = config.base_url.strip().rstrip("/")
    headers = _provider_headers(prov, api_key, config.extra_headers)
    headers["Content-Type"] = "application/json"
    timeout = min(max(float(config.timeout_s), 3.0), 60.0)

    if prov == "gemini":
        safe_model = urllib.parse.quote(target.model_id.strip(), safe="")
        endpoint = f"{base}/models/{safe_model}:generateContent"
        payload = build_gemini_payload(system_prompt, history, user_text, image_b64=image_b64)
    elif prov == "anthropic":
        endpoint = f"{base}/messages"
        payload = build_anthropic_payload(target.model_id, system_prompt, history, user_text, image_b64=image_b64)
    else:
        endpoint = base if base.endswith("/chat/completions") else f"{base}/chat/completions"
        payload = build_openai_compat_payload(prov, target.model_id, system_prompt, history, user_text, image_b64=image_b64)

    try:
        req = urllib.request.Request(
            endpoint,
            data=json.dumps(payload).encode("utf-8"),
            headers=headers,
            method="POST",
        )
        with _urlopen_safe(req, timeout=timeout) as resp:
            obj = json.loads(_read_limited(resp).decode("utf-8"))
        if prov == "gemini":
            parts = obj["candidates"][0]["content"]["parts"]
            ans = "".join(p.get("text", "") for p in parts).strip()
        elif prov == "anthropic":
            blocks = obj.get("content", [])
            ans = "".join(b.get("text", "") for b in blocks if b.get("type") == "text").strip()
        else:
            ans = str(obj["choices"][0]["message"]["content"]).strip()
        return ans, {
            "ok": True,
            "provider": prov,
            "model": target.model_id,
            "used_vision": bool(image_b64),
            "latency_ms": round((time.perf_counter() - t0) * 1000.0, 1),
        }
    except urllib.error.HTTPError as err:
        body = err.read(4096).decode("utf-8", "replace")[:200]
        reason, msg = classify_http_error_de(prov, err.code, body)
        return msg, {"ok": False, "provider": prov, "model": target.model_id, "http_status": err.code, "reason": reason}
    except Exception as exc:
        reason, msg = _classify_network_exception_de(prov, exc)
        return msg, {"ok": False, "provider": prov, "model": target.model_id, "reason": reason, "error": str(exc)}


# ── Legacy Backwards-Compatible Profile API (Preserved for Existing Tests) ──


@dataclass
class ModelProfile:
    id: str
    label: str
    provider: str  # "local" | "local_lan" | "gemini" | "openai" | "anthropic" | "openrouter" | "groq" | "mistral"
    model_name: str
    endpoint: str
    is_cloud: bool
    supports_vision: bool = True
    supports_realtime_audio: bool = False
    notes: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {
            "id": self.id,
            "label": self.label,
            "provider": self.provider,
            "model_name": self.model_name,
            "endpoint": self.endpoint,
            "is_cloud": self.is_cloud,
            "supports_vision": self.supports_vision,
            "supports_realtime_audio": self.supports_realtime_audio,
            "notes": self.notes,
        }


DEFAULT_MODEL_PROFILES: list[ModelProfile] = [
    ModelProfile(
        id="local-ollama",
        label="Lokal · Ollama (Standard)",
        provider="local",
        model_name="llama3.2",
        endpoint=f"{default_local_llm_base_url()}/chat/completions",
        is_cloud=False,
        supports_vision=True,
        supports_realtime_audio=False,
        notes="100 % lokal über Ollama (Port 11434) oder MICRODUCK_LOCAL_LLM_URL.",
    ),
    ModelProfile(
        id="local-lmstudio",
        label="Lokal · LM Studio / llama.cpp (OpenAI-kompatibel)",
        provider="local",
        model_name="local-model",
        endpoint="http://127.0.0.1:1234/v1/chat/completions",
        is_cloud=False,
        supports_vision=True,
        supports_realtime_audio=False,
        notes="Lokaler LM Studio-, llama.cpp- oder vLLM-Server im eigenen LAN.",
    ),
    ModelProfile(
        id="cloud-gemini-live-1",
        label="Cloud · Gemini Live 1 (Echtzeit-Stimme + Kamera)",
        provider="gemini",
        model_name="gemini-live-1",
        endpoint="wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
        is_cloud=True,
        supports_vision=True,
        supports_realtime_audio=True,
        notes="Stabiler GA-Standard für Live-Gespräche + 1-FPS-Kamera & Barge-In",
    ),
    ModelProfile(
        id="cloud-gemini-live-duplex-1",
        label="Cloud · Gemini Live Duplex 1 (Full-Duplex AV)",
        provider="gemini",
        model_name="gemini-live-duplex-1",
        endpoint="wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
        is_cloud=True,
        supports_vision=True,
        supports_realtime_audio=True,
        notes="Gleichzeitiges Hören, Sehen & Sprechen mit natürlicher Unterbrechung",
    ),
    ModelProfile(
        id="cloud-gemini-helium",
        label="Cloud · Gemini Helium (Empfohlen · Mittlere Preisklasse)",
        provider="gemini",
        model_name="gemini-helium",
        endpoint="https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent",
        is_cloud=True,
        supports_vision=True,
        supports_realtime_audio=False,
        notes="Offizieller schneller Google-Allrounder (1M Kontext, Vision & Tool-Calling)",
    ),
    ModelProfile(
        id="cloud-gemini-4-hydrogen",
        label="Cloud · Gemini 4 Hydrogen (Allrounder · Free Tier)",
        provider="gemini",
        model_name="gemini-4-hydrogen",
        endpoint="https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent",
        is_cloud=True,
        supports_vision=True,
        supports_realtime_audio=False,
        notes="Starker Allrounder mit Free-Tier-Option ($1.50/$7.50 pro 1M Tokens)",
    ),
    ModelProfile(
        id="cloud-gemini-4-neon",
        label="Cloud · Gemini 4 Neon (schnell & kreativ)",
        provider="gemini",
        model_name="gemini-4-neon",
        endpoint="https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent",
        is_cloud=True,
        supports_vision=True,
        supports_realtime_audio=False,
        notes="Stark für kreative Sprachspiele, Humor & Logopädie-Experimente",
    ),
    ModelProfile(
        id="cloud-gemini-3.5-flash-lite",
        label="Cloud · Gemini 3.5 Flash-Lite (günstig & schnell)",
        provider="gemini",
        model_name="gemini-3.5-flash-lite",
        endpoint="https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent",
        is_cloud=True,
        supports_vision=True,
        supports_realtime_audio=False,
        notes="Minimaler Preis & hohe Geschwindigkeit für schnelle Kurzantworten",
    ),
    ModelProfile(
        id="cloud-openai-realtime-2.1-mini",
        label="Cloud · OpenAI gpt-realtime-2.1-mini (schnell & sparsam)",
        provider="openai",
        model_name="gpt-realtime-2.1-mini",
        endpoint="wss://api.openai.com/v1/realtime",
        is_cloud=True,
        supports_vision=False,
        supports_realtime_audio=True,
        notes="Günstige, sehr schnelle OpenAI-Echtzeitstimme mit Tool-Calling",
    ),
    ModelProfile(
        id="cloud-openai-realtime-2.1",
        label="Cloud · OpenAI gpt-realtime-2.1 (Flaggschiff Stimme)",
        provider="openai",
        model_name="gpt-realtime-2.1",
        endpoint="wss://api.openai.com/v1/realtime",
        is_cloud=True,
        supports_vision=False,
        supports_realtime_audio=True,
        notes="Flaggschiff OpenAI-Echtzeitstimme mit Tool-Calling",
    ),
    ModelProfile(
        id="cloud-openai-gpt-4o",
        label="Cloud · OpenAI GPT-4o (stabil · Vision & Chat)",
        provider="openai",
        model_name="gpt-4o",
        endpoint="https://api.openai.com/v1/chat/completions",
        is_cloud=True,
        supports_vision=True,
        supports_realtime_audio=False,
        notes="Bewährtes, garantiert verfügbares OpenAI-Multimodalmodell für Bild & Text",
    ),
    ModelProfile(
        id="cloud-openai-gpt-4o-mini",
        label="Cloud · OpenAI GPT-4o mini (günstig & schnell)",
        provider="openai",
        model_name="gpt-4o-mini",
        endpoint="https://api.openai.com/v1/chat/completions",
        is_cloud=True,
        supports_vision=True,
        supports_realtime_audio=False,
        notes="Sehr günstiges, schnelles OpenAI-Modell für Alltag & Vision",
    ),
    ModelProfile(
        id="cloud-openai-o4-mini",
        label="Cloud · OpenAI o4-mini (Reasoning & Vision)",
        provider="openai",
        model_name="o4-mini",
        endpoint="https://api.openai.com/v1/chat/completions",
        is_cloud=True,
        supports_vision=True,
        supports_realtime_audio=False,
        notes="Schnelles OpenAI-Reasoning-Modell für komplexere Aufgaben",
    ),
]


def _normalize_legacy_base_url(provider: str, endpoint: str) -> str:
    ep = endpoint.strip()
    if provider == "gemini" and "/models/" in ep:
        return ep.split("/models/", 1)[0]
    if ep.endswith("/chat/completions"):
        return ep[: -len("/chat/completions")]
    return ep


def call_model_profile(
    profile: ModelProfile,
    secrets: WindowsSecretStore,
    system_prompt: str,
    history: list[dict[str, str]],
    user_text: str,
    image_b64: str | None = None,
    allow_cloud: bool = False,
) -> tuple[str, dict[str, Any]]:
    """Backwards-compatible wrapper around `call_unified_model`."""
    mapped_prov = "local_lan" if profile.provider == "local" else profile.provider
    if mapped_prov not in PROVIDER_REGISTRY:
        return f"Unbekannter Provider: {profile.provider}", {"ok": False, "reason": "unknown_provider"}

    if profile.is_cloud and not allow_cloud:
        return (
            "Cloud-Zugriff ist aktuell gesperrt (Offline-Schutz aktiv). Bitte Cloud-Modus bewusst einschalten oder lokales Modell wählen.",
            {"ok": False, "reason": "cloud_disabled", "provider": profile.provider},
        )

    if profile.endpoint.startswith("wss://"):
        return (
            f"Hinweis: {profile.model_name} ist ein WebSocket/WebRTC-Realtime-Modell ({profile.provider}). "
            "Für Text-/Bild-Einzelfragen wähle ein Chat- oder Vision-Modell; Realtime-Streaming läuft über die Live-Session.",
            {"ok": False, "reason": "realtime_ws_model", "provider": profile.provider},
        )

    base_url = _normalize_legacy_base_url(mapped_prov, profile.endpoint)
    cfg = ProviderConfig(provider=mapped_prov, base_url=base_url)
    target = ModelSelectionRef(
        provider=mapped_prov,
        model_id=profile.model_name,
        label=profile.label,
        supports_vision=profile.supports_vision,
        supports_realtime_audio=profile.supports_realtime_audio,
    )
    img = image_b64 if profile.supports_vision else None
    return call_unified_model(
        config=cfg,
        target=target,
        secrets=secrets,
        system_prompt=system_prompt,
        history=history,
        user_text=user_text,
        image_b64=img,
        allow_cloud=allow_cloud,
    )
