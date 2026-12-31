package org.microduck.companion.core

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/**
 * All 8 supported AI providers in Microduck v2.0.
 * `LOCAL` keeps code `"local"` for backwards compatibility with v1.x callers and maps to on-device LiteRT-LM.
 */
enum class ProviderKind(
  val code: String,
  val labelDe: String,
  val isCloud: Boolean,
  val requiresApiKey: Boolean,
  val defaultBaseUrl: String,
  val supportsRealtimeWs: Boolean = false,
  val supportsWhisperStt: Boolean = false,
) {
  LOCAL(
    code = "local",
    labelDe = "Lokal · Auf diesem Gerät (LiteRT-LM)",
    isCloud = false,
    requiresApiKey = false,
    defaultBaseUrl = "local://litert-lm",
  ),
  LOCAL_LAN(
    code = "local_lan",
    labelDe = "Lokal · LAN-Server (Ollama / LM Studio / llama.cpp)",
    isCloud = false,
    requiresApiKey = false,
    defaultBaseUrl = "http://192.168.1.100:11434/v1",
  ),
  GEMINI(
    code = "gemini",
    labelDe = "Cloud · Google Gemini",
    isCloud = true,
    requiresApiKey = true,
    defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
    supportsRealtimeWs = true,
  ),
  OPENAI(
    code = "openai",
    labelDe = "Cloud · OpenAI",
    isCloud = true,
    requiresApiKey = true,
    defaultBaseUrl = "https://api.openai.com/v1",
    supportsRealtimeWs = true,
    supportsWhisperStt = true,
  ),
  ANTHROPIC(
    code = "anthropic",
    labelDe = "Cloud · Anthropic Claude",
    isCloud = true,
    requiresApiKey = true,
    defaultBaseUrl = "https://api.anthropic.com/v1",
  ),
  OPENROUTER(
    code = "openrouter",
    labelDe = "Cloud · OpenRouter",
    isCloud = true,
    requiresApiKey = true,
    defaultBaseUrl = "https://openrouter.ai/api/v1",
  ),
  GROQ(
    code = "groq",
    labelDe = "Cloud · Groq (Whisper & LLM)",
    isCloud = true,
    requiresApiKey = true,
    defaultBaseUrl = "https://api.groq.com/openai/v1",
    supportsWhisperStt = true,
  ),
  MISTRAL(
    code = "mistral",
    labelDe = "Cloud · Mistral AI (EU)",
    isCloud = true,
    requiresApiKey = true,
    defaultBaseUrl = "https://api.mistral.ai/v1",
  );

  companion object {
    fun fromCode(code: String?): ProviderKind? =
      entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) }
  }
}

enum class ModelCapability(val code: String, val labelDe: String) {
  REALTIME_AUDIO("realtime_audio", "Echtzeit-Audio"),
  VISION("vision", "Vision / Kamera"),
  CHAT("chat", "Chat / Text"),
  STT_WHISPER("stt_whisper", "Whisper STT");

  companion object {
    fun fromCode(code: String?): ModelCapability? =
      entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) }
  }
}

enum class LocalServerFlavor(val code: String, val labelDe: String, val defaultPort: Int) {
  AUTO("auto", "Automatisch erkennen", 11434),
  OLLAMA("ollama", "Ollama (:11434)", 11434),
  LM_STUDIO("lm_studio", "LM Studio (:1234)", 1234),
  LLAMA_CPP("llama_cpp", "llama.cpp Server (:8080)", 8080),
  VLLM("vllm", "vLLM / RTX Spark (:8000)", 8000);

  companion object {
    fun fromCode(code: String?): LocalServerFlavor =
      entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) } ?: AUTO
  }
}

data class ProviderConfig(
  val provider: ProviderKind,
  val baseUrl: String = provider.defaultBaseUrl,
  val enabled: Boolean = !provider.isCloud,
  val localFlavor: LocalServerFlavor = LocalServerFlavor.AUTO,
  val assumeVisionForLan: Boolean = true,
  val customHeaders: Map<String, String> = emptyMap(),
  val lastTestedAtMs: Long = 0L,
  val lastTestOk: Boolean? = null,
  val lastTestMessage: String = "",
) {
  fun normalizedBaseUrl(): String =
    baseUrl.trim().trimEnd('/').ifEmpty { provider.defaultBaseUrl }

  companion object {
    fun defaultsMap(): Map<ProviderKind, ProviderConfig> =
      ProviderKind.entries.associateWith { ProviderConfig(provider = it) }
  }
}

data class DiscoveredModel(
  val provider: ProviderKind,
  val modelId: String,
  val displayName: String = modelId,
  val capabilities: Set<ModelCapability> = setOf(ModelCapability.CHAT),
  val contextLength: Int? = null,
  val ownedBy: String = "",
  val parameterSize: String = "",
  val description: String = "",
  val isCachedLocal: Boolean = false,
) {
  val supportsRealtimeAudio: Boolean get() = ModelCapability.REALTIME_AUDIO in capabilities
  val supportsVision: Boolean get() = ModelCapability.VISION in capabilities
  val supportsChat: Boolean get() = ModelCapability.CHAT in capabilities
  val supportsSttWhisper: Boolean get() = ModelCapability.STT_WHISPER in capabilities

  fun toSelectionRef(): ModelSelectionRef = ModelSelectionRef(
    provider = provider,
    modelId = modelId,
    displayName = displayName,
  )
}

data class ConnectionTestResult(
  val ok: Boolean,
  val provider: ProviderKind,
  val messageDe: String,
  val latencyMs: Long = 0L,
  val httpStatus: Int? = null,
  val models: List<DiscoveredModel> = emptyList(),
  val detectedFlavor: LocalServerFlavor? = null,
  val accountInfo: String? = null,
)

data class ModelSelectionRef(
  val provider: ProviderKind,
  val modelId: String,
  val displayName: String = modelId,
) {
  val isCloud: Boolean get() = provider.isCloud
  val isConfigured: Boolean get() = modelId.isNotBlank()
}

enum class SttEngineKind(val code: String, val labelDe: String, val isCloud: Boolean) {
  ANDROID_OFFLINE("android_offline", "Android Offline-STT (de-DE)", isCloud = false),
  GROQ_WHISPER("groq_whisper", "Groq Whisper (whisper-large-v3-turbo)", isCloud = true),
  OPENAI_WHISPER("openai_whisper", "OpenAI Whisper / Transcribe", isCloud = true),
  LOCAL_LAN_WHISPER("local_lan_whisper", "Lokaler LAN Whisper-Server", isCloud = false);

  companion object {
    fun fromCode(code: String?): SttEngineKind =
      entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) } ?: ANDROID_OFFLINE
  }
}

enum class LiveVisionBridgeMode(val code: String, val labelDe: String) {
  AUTO("auto", "Automatisch (nativ falls verfügbar, sonst Vision-Slot)"),
  NATIVE_LIVE_VIDEO("native_live_video", "Direkt im Live-Stream (Gemini Live Kamera)"),
  EXTERNAL_VISION_SLOT("external_vision_slot", "Separates Vision-Modell als Augen-Brücke"),
  DISABLED("disabled", "Kamera-Brücke im Live-Modus aus");

  companion object {
    fun fromCode(code: String?): LiveVisionBridgeMode =
      entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) } ?: AUTO
  }
}

data class SttTtsProfile(
  val sttEngine: SttEngineKind = SttEngineKind.ANDROID_OFFLINE,
  val sttModelId: String = "whisper-large-v3-turbo",
  val ttsVoiceName: String = "",
  val languageTag: String = "de-DE",
  val preferOfflineTts: Boolean = true,
)

/**
 * Split-modality AI routing configuration allowing independent provider/model selection
 * for Live Voice, Chat/Reasoning, Vision/Camera, and STT/TTS.
 */
data class ModalityRoutingConfig(
  val voiceLiveModel: ModelSelectionRef? = null,
  val chatModel: ModelSelectionRef = ModelSelectionRef(
    provider = ProviderKind.LOCAL,
    modelId = "gemma-4-e4b-it",
    displayName = "Gemma 4 E4B (Lokal)",
  ),
  val visionModel: ModelSelectionRef = ModelSelectionRef(
    provider = ProviderKind.LOCAL,
    modelId = "gemma-4-e4b-it",
    displayName = "Gemma 4 E4B (Lokal)",
  ),
  val useRealtimeVoiceWhenAvailable: Boolean = false,
  val liveVisionBridge: LiveVisionBridgeMode = LiveVisionBridgeMode.AUTO,
  val sttTts: SttTtsProfile = SttTtsProfile(),
) {
  val usesAnyCloud: Boolean
    get() = (useRealtimeVoiceWhenAvailable && voiceLiveModel?.isCloud == true) ||
      chatModel.isCloud ||
      visionModel.isCloud ||
      sttTts.sttEngine.isCloud

  fun toJson(): JSONObject = ProviderPrefsCodec.routingConfigToJson(this)

  companion object {
    fun fromJson(obj: JSONObject?): ModalityRoutingConfig =
      ProviderPrefsCodec.routingConfigFromJson(obj)
  }
}

/**
 * Security boundary validating provider endpoints before any network request is made.
 * - Cloud providers: strictly HTTPS or WSS only, never link-local metadata ranges (`169.254.0.0/16`, `fe80::/10`).
 * - LOCAL_LAN: strictly loopback, RFC-1918 private LAN, or `.local` mDNS (both HTTP/WS and HTTPS/WSS) —
 *   always blocks `169.254.0.0/16`, `fe80::/10` link-local SSRF and public hosts.
 * - LOCAL: on-device `local://` only.
 */
object ProviderEndpointGuard {
  fun validate(provider: ProviderKind, rawUrl: String): Pair<Boolean, String> {
    val trimmed = rawUrl.trim()
    if (provider == ProviderKind.LOCAL) {
      return if (trimmed.isEmpty() || trimmed.startsWith("local://", ignoreCase = true)) {
        true to "Lokal auf diesem Gerät (kein Netzwerkzugriff)."
      } else {
        false to "On-Device-Anbieter akzeptiert keine externe URL ('$trimmed')."
      }
    }
    if (trimmed.isEmpty()) {
      return false to "Bitte eine gültige Server-URL für ${provider.labelDe} angeben."
    }
    if (trimmed.any { it.isWhitespace() }) {
      return false to "Ungültige URL: Leerzeichen sind nicht erlaubt."
    }

    val uri = try {
      URI(trimmed)
    } catch (e: Exception) {
      return false to "Ungültige URL-Syntax: ${e.message ?: "konnte nicht gelesen werden"}"
    }

    val scheme = uri.scheme?.lowercase(Locale.ROOT)
      ?: return false to "Fehlendes Protokoll (z. B. https:// oder http:// im LAN)."
    val rawHost = uri.host?.trim()
      ?: return false to "Fehlender Hostname oder fehlende IP-Adresse in der URL."
    val host = rawHost.removePrefix("[").removeSuffix("]").lowercase(Locale.ROOT)
    if (host.isEmpty()) {
      return false to "Fehlender Hostname in der URL."
    }
    if (uri.port < -1 || uri.port > 65535) {
      return false to "Ungültiger Port (${uri.port}) in der URL."
    }

    if (isLinkLocalSsrfHost(host)) {
      return false to "Link-Local-/Metadaten-Adresse '$host' (169.254.0.0/16 oder fe80::/10) aus SSRF-Sicherheitsgründen blockiert."
    }

    if (provider.isCloud) {
      return when (scheme) {
        "https", "wss" -> true to "HTTPS/WSS-Endpunkt gültig ($host)."
        "http", "ws" -> false to
          "Klartext-Protokoll ($scheme://) für Cloud-Anbieter ${provider.labelDe} blockiert – nur HTTPS/WSS erlaubt."
        else -> false to "Ungültiges Protokoll '$scheme://' – für Cloud-Anbieter nur HTTPS/WSS erlaubt."
      }
    }

    // ProviderKind.LOCAL_LAN: strictly private LAN / loopback / *.local even over HTTPS/WSS
    return when (scheme) {
      "http", "ws", "https", "wss" -> {
        if (isAllowedLocalLanHost(host)) {
          true to "Lokaler LAN-Endpunkt gültig ($host)."
        } else {
          false to
            "Öffentlicher oder nicht-lokaler Host '$host' für LOCAL_LAN blockiert! Erlaubt nur für privates LAN (10.x, 172.16–31.x, 192.168.x, localhost, ::1, *.local)."
        }
      }
      else -> false to "Ungültiges Protokoll '$scheme://' – erlaubt sind http:// oder https:// im lokalen LAN."
    }
  }

  internal fun isLinkLocalSsrfHost(rawHost: String): Boolean {
    val host = rawHost.trim().removePrefix("[").removeSuffix("]").lowercase(Locale.ROOT)
    if (host.isEmpty()) return false
    val hostNoZone = host.substringBefore('%')
    // IPv6 link-local fe80::/10 (fe80..febf)
    if (hostNoZone.length >= 4 && hostNoZone.startsWith("fe")) {
      val third = hostNoZone[2]
      if (third in listOf('8', '9', 'a', 'b') && (hostNoZone.length == 4 || hostNoZone[4] == ':')) {
        return true
      }
    }
    val octets = parseIpv4(hostNoZone) ?: return false
    return octets[0] == 169 && octets[1] == 254
  }

  internal fun isAllowedLocalLanHost(rawHost: String): Boolean {
    val host = rawHost.trim().removePrefix("[").removeSuffix("]").lowercase(Locale.ROOT)
    if (host.isEmpty()) return false
    if (isLinkLocalSsrfHost(host)) return false

    // Loopback hostnames & IPv6 loopback
    val hostNoZone = host.substringBefore('%')
    if (hostNoZone == "localhost" || hostNoZone == "::1" || hostNoZone == "0:0:0:0:0:0:0:1") return true

    // mDNS .local hostnames (e.g. spark.local, my-pc.local)
    if (host.endsWith(".local")) {
      val prefix = host.removeSuffix(".local")
      val validLabels = prefix.isNotEmpty() &&
        !prefix.startsWith(".") &&
        !prefix.endsWith(".") &&
        !prefix.contains("..") &&
        prefix.all { it.isLetterOrDigit() || it == '-' || it == '.' }
      if (validLabels) return true
    }

    // Strict IPv4 check (4 decimal octets 0..255) — RFC-1918 & loopback only (NO 169.254.0.0/16)
    val octets = parseIpv4(host) ?: return false
    val o0 = octets[0]
    val o1 = octets[1]
    return when {
      o0 == 127 -> true // 127.0.0.0/8 loopback
      o0 == 10 -> true // 10.0.0.0/8 RFC-1918
      o0 == 172 && o1 in 16..31 -> true // 172.16.0.0/12 RFC-1918
      o0 == 192 && o1 == 168 -> true // 192.168.0.0/16 RFC-1918
      else -> false
    }
  }

  private fun parseIpv4(host: String): IntArray? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    val out = IntArray(4)
    for (i in 0 until 4) {
      val p = parts[i]
      if (p.isEmpty() || p.length > 3 || !p.all { it.isDigit() }) return null
      val v = p.toIntOrNull() ?: return null
      if (v !in 0..255) return null
      out[i] = v
    }
    return out
  }
}

/**
 * Pure JSON parser for live model discovery endpoints across all 7 remote/LAN providers.
 */
object ModelDiscoveryParser {
  fun parse(
    provider: ProviderKind,
    rawJson: String,
    ollamaTagsJson: String? = null,
    assumeVisionForLan: Boolean = true,
  ): List<DiscoveredModel> {
    if (provider == ProviderKind.LOCAL) return emptyList()
    return when (provider) {
      ProviderKind.OPENAI -> parseOpenAi(rawJson)
      ProviderKind.GEMINI -> parseGemini(rawJson)
      ProviderKind.ANTHROPIC -> parseAnthropic(rawJson)
      ProviderKind.OPENROUTER -> parseOpenRouter(rawJson)
      ProviderKind.GROQ -> parseGroq(rawJson)
      ProviderKind.MISTRAL -> parseMistral(rawJson)
      ProviderKind.LOCAL_LAN -> parseLocalLan(rawJson, ollamaTagsJson, assumeVisionForLan)
      ProviderKind.LOCAL -> emptyList()
    }
  }

  private fun parseOpenAi(rawJson: String): List<DiscoveredModel> {
    val root = parseObjectOrNull(rawJson) ?: return emptyList()
    val data = root.optJSONArray("data") ?: return emptyList()
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<DiscoveredModel>()
    for (i in 0 until data.length()) {
      val o = data.optJSONObject(i) ?: continue
      val id = o.optString("id").trim()
      if (id.isEmpty() || !seen.add(id)) continue
      val low = id.lowercase(Locale.ROOT)
      if (isNonConversationalOpenAiModel(low)) continue

      val caps = mutableSetOf<ModelCapability>()
      when {
        low.contains("whisper") || low.contains("transcribe") -> {
          caps += ModelCapability.STT_WHISPER
        }
        low.contains("realtime") -> {
          caps += ModelCapability.REALTIME_AUDIO
          caps += ModelCapability.CHAT
        }
        else -> {
          caps += ModelCapability.CHAT
          if (isOpenAiVisionModel(low)) {
            caps += ModelCapability.VISION
          }
        }
      }
      result += DiscoveredModel(
        provider = ProviderKind.OPENAI,
        modelId = id,
        displayName = id,
        capabilities = caps,
        ownedBy = o.optString("owned_by", ""),
      )
    }
    return result
  }

  private fun isNonConversationalOpenAiModel(low: String): Boolean {
    val excluded = listOf(
      "embedding", "moderation", "dall-e", "babbage", "davinci",
      "tts-", "sora", "gpt-image", "text-similarity", "text-search", "code-search",
    )
    return excluded.any { low.contains(it) }
  }

  private fun isOpenAiVisionModel(low: String): Boolean {
    if (low.contains("audio-preview") || low.contains("mini-tts")) return false
    return low.startsWith("gpt-4o") ||
      low.startsWith("chatgpt-4o") ||
      low.startsWith("gpt-4.1") ||
      low.startsWith("gpt-4.5") ||
      low.startsWith("gpt-4-turbo") ||
      low.contains("vision") ||
      low.startsWith("gpt-5") ||
      low.startsWith("gpt-6") ||
      low.startsWith("o1") && !low.startsWith("o1-mini") ||
      low.startsWith("o3") ||
      low.startsWith("o4")
  }

  private fun parseGemini(rawJson: String): List<DiscoveredModel> {
    val root = parseObjectOrNull(rawJson) ?: return emptyList()
    val models = root.optJSONArray("models") ?: return emptyList()
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<DiscoveredModel>()
    for (i in 0 until models.length()) {
      val o = models.optJSONObject(i) ?: continue
      val rawName = o.optString("name").trim()
      val id = rawName.removePrefix("models/").trim()
      if (id.isEmpty() || !seen.add(id)) continue
      val low = id.lowercase(Locale.ROOT)

      val methodsArr = o.optJSONArray("supportedGenerationMethods")
      val methods = mutableSetOf<String>()
      if (methodsArr != null) {
        for (j in 0 until methodsArr.length()) {
          val m = methodsArr.optString(j).trim()
          if (m.isNotEmpty()) methods += m.lowercase(Locale.ROOT)
        }
      }
      val hasBidi = "bidigeneratecontent" in methods
      val hasGen = "generatecontent" in methods
      if (!hasBidi && !hasGen) continue
      if (low.contains("embedding") || low == "aqa" || low.startsWith("imagen") || low.startsWith("veo")) continue

      val caps = mutableSetOf<ModelCapability>()
      if (hasBidi || low.contains("live")) {
        caps += ModelCapability.REALTIME_AUDIO
        caps += ModelCapability.VISION
      }
      if (hasGen) {
        caps += ModelCapability.CHAT
        val isTextOnlyLegacy = low == "gemini-pro" || low == "gemini-1.0-pro" || low.startsWith("gemma-2")
        if (!isTextOnlyLegacy) {
          caps += ModelCapability.VISION
        }
      }
      if (caps.isEmpty()) continue

      result += DiscoveredModel(
        provider = ProviderKind.GEMINI,
        modelId = id,
        displayName = o.optString("displayName").trim().ifEmpty { id },
        capabilities = caps,
        contextLength = o.optInt("inputTokenLimit", 0).takeIf { it > 0 },
        description = o.optString("description", "").trim(),
      )
    }
    return result
  }

  private fun parseAnthropic(rawJson: String): List<DiscoveredModel> {
    val root = parseObjectOrNull(rawJson) ?: return emptyList()
    val data = root.optJSONArray("data") ?: return emptyList()
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<DiscoveredModel>()
    for (i in 0 until data.length()) {
      val o = data.optJSONObject(i) ?: continue
      val id = o.optString("id").trim()
      if (id.isEmpty() || !seen.add(id)) continue
      val low = id.lowercase(Locale.ROOT)
      val caps = mutableSetOf(ModelCapability.CHAT)
      val isLegacyTextOnly = low.startsWith("claude-2") || low.startsWith("claude-instant")
      if (!isLegacyTextOnly) {
        caps += ModelCapability.VISION
      }
      result += DiscoveredModel(
        provider = ProviderKind.ANTHROPIC,
        modelId = id,
        displayName = o.optString("display_name").trim().ifEmpty { id },
        capabilities = caps,
        ownedBy = "anthropic",
      )
    }
    return result
  }

  private fun parseOpenRouter(rawJson: String): List<DiscoveredModel> {
    val root = parseObjectOrNull(rawJson) ?: return emptyList()
    val data = root.optJSONArray("data") ?: return emptyList()
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<DiscoveredModel>()
    for (i in 0 until data.length()) {
      val o = data.optJSONObject(i) ?: continue
      val id = o.optString("id").trim()
      if (id.isEmpty() || !seen.add(id)) continue

      val arch = o.optJSONObject("architecture")
      val inputModalities = mutableSetOf<String>()
      val inArr = arch?.optJSONArray("input_modalities")
      if (inArr != null) {
        for (j in 0 until inArr.length()) {
          val mod = inArr.optString(j).trim().lowercase(Locale.ROOT)
          if (mod.isNotEmpty()) inputModalities += mod
        }
      }
      val outputModalities = mutableSetOf<String>()
      val outArr = arch?.optJSONArray("output_modalities")
      if (outArr != null) {
        for (j in 0 until outArr.length()) {
          val mod = outArr.optString(j).trim().lowercase(Locale.ROOT)
          if (mod.isNotEmpty()) outputModalities += mod
        }
      }
      // Skip image-generation-only models that do not output text
      if (outputModalities.isNotEmpty() && "text" !in outputModalities) continue

      val modalityStr = arch?.optString("modality", "")?.lowercase(Locale.ROOT).orEmpty()
      val inputSide = modalityStr.substringBefore("->")
      val hasVision = "image" in inputModalities ||
        inputSide.contains("image") ||
        inputSide.contains("vision") ||
        modalityStr.contains("multimodal")

      val caps = mutableSetOf(ModelCapability.CHAT)
      if (hasVision) caps += ModelCapability.VISION

      result += DiscoveredModel(
        provider = ProviderKind.OPENROUTER,
        modelId = id,
        displayName = o.optString("name").trim().ifEmpty { id },
        capabilities = caps,
        contextLength = o.optInt("context_length", 0).takeIf { it > 0 },
        ownedBy = id.substringBefore('/', ""),
        description = o.optString("description", "").trim().take(200),
      )
    }
    return result
  }

  private fun parseGroq(rawJson: String): List<DiscoveredModel> {
    val root = parseObjectOrNull(rawJson) ?: return emptyList()
    val data = root.optJSONArray("data") ?: return emptyList()
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<DiscoveredModel>()
    for (i in 0 until data.length()) {
      val o = data.optJSONObject(i) ?: continue
      if (o.has("active") && !o.optBoolean("active", true)) continue
      val id = o.optString("id").trim()
      if (id.isEmpty() || !seen.add(id)) continue
      val low = id.lowercase(Locale.ROOT)
      if (low.contains("tts") || low.contains("guard") && low.contains("prompt")) continue

      val caps = mutableSetOf<ModelCapability>()
      if (low.contains("whisper")) {
        caps += ModelCapability.STT_WHISPER
      } else {
        caps += ModelCapability.CHAT
        val visionHints = listOf(
          "vision", "llama-4-scout", "llama-4-maverick", "llava", "pixtral",
          "qwen2-vl", "qwen2.5-vl", "gemma-3", "gemma-4",
        )
        if (visionHints.any { low.contains(it) }) {
          caps += ModelCapability.VISION
        }
      }
      result += DiscoveredModel(
        provider = ProviderKind.GROQ,
        modelId = id,
        displayName = id,
        capabilities = caps,
        contextLength = o.optInt("context_window", 0).takeIf { it > 0 },
        ownedBy = o.optString("owned_by", ""),
      )
    }
    return result
  }

  private fun parseMistral(rawJson: String): List<DiscoveredModel> {
    val root = parseObjectOrNull(rawJson) ?: return emptyList()
    val data = root.optJSONArray("data") ?: return emptyList()
    val seen = LinkedHashSet<String>()
    val result = mutableListOf<DiscoveredModel>()
    for (i in 0 until data.length()) {
      val o = data.optJSONObject(i) ?: continue
      val id = o.optString("id").trim()
      if (id.isEmpty() || !seen.add(id)) continue
      val low = id.lowercase(Locale.ROOT)

      val capsObj = o.optJSONObject("capabilities")
      val completionChat = capsObj?.optBoolean("completion_chat", true) ?: !low.contains("embed")
      val visionCap = capsObj?.optBoolean("vision", false) ?: false
      if (!completionChat && !visionCap) continue
      if (low.contains("embed") || low.contains("moderation")) continue

      val caps = mutableSetOf(ModelCapability.CHAT)
      if (visionCap || low.contains("pixtral")) {
        caps += ModelCapability.VISION
      }
      result += DiscoveredModel(
        provider = ProviderKind.MISTRAL,
        modelId = id,
        displayName = o.optString("name").trim().ifEmpty { id },
        capabilities = caps,
        contextLength = o.optInt("max_context_length", 0).takeIf { it > 0 },
        ownedBy = o.optString("owned_by", "mistralai"),
        description = o.optString("description", "").trim().take(200),
      )
    }
    return result
  }

  private data class OllamaTagMeta(
    val name: String,
    val parameterSize: String,
    val family: String,
    val families: Set<String>,
    val quantization: String,
  )

  private fun parseLocalLan(
    rawJson: String,
    ollamaTagsJson: String?,
    assumeVisionForLan: Boolean,
  ): List<DiscoveredModel> {
    val ollamaByName = LinkedHashMap<String, OllamaTagMeta>()
    val tagSources = listOfNotNull(
      ollamaTagsJson?.takeIf { it.isNotBlank() },
      rawJson.takeIf { it.isNotBlank() && parseObjectOrNull(it)?.has("models") == true },
    )
    for (src in tagSources) {
      val tagRoot = parseObjectOrNull(src) ?: continue
      val modelsArr = tagRoot.optJSONArray("models") ?: continue
      for (i in 0 until modelsArr.length()) {
        val o = modelsArr.optJSONObject(i) ?: continue
        val name = o.optString("name").trim().ifEmpty { o.optString("model").trim() }
        if (name.isEmpty()) continue
        val details = o.optJSONObject("details")
        val fams = mutableSetOf<String>()
        val famArr = details?.optJSONArray("families")
        if (famArr != null) {
          for (j in 0 until famArr.length()) {
            val f = famArr.optString(j).trim().lowercase(Locale.ROOT)
            if (f.isNotEmpty()) fams += f
          }
        }
        val famSingle = details?.optString("family", "")?.trim().orEmpty()
        if (famSingle.isNotEmpty()) fams += famSingle.lowercase(Locale.ROOT)
        ollamaByName[name] = OllamaTagMeta(
          name = name,
          parameterSize = details?.optString("parameter_size", "")?.trim().orEmpty(),
          family = famSingle,
          families = fams,
          quantization = details?.optString("quantization_level", "")?.trim().orEmpty(),
        )
      }
    }

    val orderedIds = LinkedHashMap<String, String>() // id -> ownedBy
    val v1Root = parseObjectOrNull(rawJson)
    val dataArr = v1Root?.optJSONArray("data")
    if (dataArr != null) {
      for (i in 0 until dataArr.length()) {
        val o = dataArr.optJSONObject(i) ?: continue
        val id = o.optString("id").trim()
        if (id.isNotEmpty() && id !in orderedIds) {
          orderedIds[id] = o.optString("owned_by", "")
        }
      }
    }
    for (tagName in ollamaByName.keys) {
      if (tagName !in orderedIds) {
        orderedIds[tagName] = "ollama"
      }
    }

    val result = mutableListOf<DiscoveredModel>()
    for ((id, ownedBy) in orderedIds) {
      val low = id.lowercase(Locale.ROOT)
      if (low.contains("embed") || low.contains("rerank")) continue

      val meta = ollamaByName[id]
      val caps = mutableSetOf<ModelCapability>()
      if (low.contains("whisper")) {
        caps += ModelCapability.STT_WHISPER
      } else {
        caps += ModelCapability.CHAT
        val explicitVision = isLanExplicitVision(low, meta?.families.orEmpty())
        if (explicitVision || assumeVisionForLan) {
          caps += ModelCapability.VISION
        }
      }
      val descParts = listOfNotNull(
        meta?.family?.takeIf { it.isNotEmpty() },
        meta?.parameterSize?.takeIf { it.isNotEmpty() },
        meta?.quantization?.takeIf { it.isNotEmpty() },
      )
      val paramSize = meta?.parameterSize.orEmpty()
      result += DiscoveredModel(
        provider = ProviderKind.LOCAL_LAN,
        modelId = id,
        displayName = if (paramSize.isNotEmpty()) "$id ($paramSize)" else id,
        capabilities = caps,
        ownedBy = ownedBy,
        parameterSize = paramSize,
        description = descParts.joinToString(" · "),
      )
    }
    return result
  }

  private fun isLanExplicitVision(lowId: String, families: Set<String>): Boolean {
    val nameHints = listOf(
      "-vl", "_vl", "vl:", "vl-", "vision", "llava", "pixtral", "minicpm-v",
      "minicpm-o", "gemma3", "gemma-3", "gemma4", "gemma-4", "moondream",
      "bakllava", "internvl", "llama-4", "llama4", "phi-4-multimodal", "omni",
    )
    if (nameHints.any { lowId.contains(it) }) return true
    val familyHints = setOf("clip", "mllama", "vision", "gemma3", "gemma4", "qwen2vl", "qwen25vl", "llava")
    return families.any { fam -> familyHints.any { fam.contains(it) } }
  }

  private fun parseObjectOrNull(raw: String): JSONObject? {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("{")) return null
    return try {
      JSONObject(trimmed)
    } catch (_: Exception) {
      null
    }
  }
}

/**
 * Unified v2.0 multi-provider HTTP client for live connection testing, model discovery,
 * and text + Base64 JPEG vision invocation across OpenAI, Gemini, Anthropic, OpenRouter,
 * Groq, Mistral, and Local LAN (Ollama / LM Studio / llama.cpp / vLLM).
 */
object ProviderRegistryClient {
  private const val ANTHROPIC_VERSION = "2023-06-01"
  private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

  private val httpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(12, TimeUnit.SECONDS)
      .readTimeout(30, TimeUnit.SECONDS)
      .writeTimeout(15, TimeUnit.SECONDS)
      .build()
  }

  private val lanProbeClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
      .connectTimeout(4, TimeUnit.SECONDS)
      .readTimeout(6, TimeUnit.SECONDS)
      .build()
  }

  fun offlineGuardMessage(provider: ProviderKind): String =
    "Offline-Schutz aktiv: Cloud-Zugriff für ${provider.labelDe} ist blockiert. Aktiviere zuerst den Cloud-Schalter."

  fun missingKeyMessage(provider: ProviderKind): String =
    "Kein API-Key für ${provider.labelDe} im Android Keystore gespeichert."

  fun mapHttpErrorDe(provider: ProviderKind, statusCode: Int, responseBody: String = ""): String {
    val detail = extractErrorMessage(responseBody)
    val suffix = if (detail.isNotEmpty()) " ($detail)" else ""
    return when (statusCode) {
      401 -> "Authentifizierung fehlgeschlagen (HTTP 401) – API-Key für ${provider.labelDe} ungültig oder abgelaufen$suffix."
      403 -> "Zugriff verweigert (HTTP 403) – fehlende Berechtigung oder Region/Guthaben bei ${provider.labelDe} gesperrt$suffix."
      404 -> "Endpunkt oder Modell nicht gefunden (HTTP 404) – prüfe Basis-URL und Modell-ID bei ${provider.labelDe}$suffix."
      429 -> "Rate-Limit oder Guthaben erschöpft (HTTP 429) bei ${provider.labelDe} – bitte kurz warten oder Kontingent prüfen$suffix."
      in 500..599 -> "Serverfehler beim Anbieter (HTTP $statusCode) – ${provider.labelDe} ist vorübergehend nicht erreichbar$suffix."
      else -> "${provider.labelDe} Fehler (HTTP $statusCode)$suffix."
    }
  }

  fun mapExceptionErrorDe(provider: ProviderKind, error: Throwable): String {
    val msg = error.message.orEmpty()
    val low = msg.lowercase(Locale.ROOT)
    return when {
      error is SocketTimeoutException || low.contains("timed out") || low.contains("timeout") ->
        "Zeitüberschreitung (Timeout) – ${provider.labelDe} hat nicht rechtzeitig geantwortet."
      error is UnknownHostException || low.contains("unable to resolve host") ->
        "Hostname nicht auflösbar (DNS-Fehler) – prüfe WLAN/Internet und die Basis-URL."
      error is ConnectException || low.contains("econnrefused") || low.contains("connection refused") ->
        "Verbindung abgelehnt (Connection refused) – läuft der Server (z. B. Ollama/LM Studio) auf dem angegebenen Port?"
      error is SecurityException || low.contains("eacces") || low.contains("permission denied") || low.contains("cleartext") ->
        "Netzwerkzugriff blockiert (EACCES / Berechtigung) – prüfe Android-WLAN/Cleartext-Freigabe oder lokale Firewall."
      error is SSLException ->
        "TLS/SSL-Fehler bei ${provider.labelDe} – Zertifikat oder HTTPS-Verbindung ungültig."
      error is SocketException && low.contains("network is unreachable") ->
        "Netzwerk nicht erreichbar – prüfe WLAN-Verbindung."
      else -> "Verbindungsfehler bei ${provider.labelDe}: ${msg.ifEmpty { error.javaClass.simpleName }}"
    }
  }

  /** Pure payload builder for Anthropic `POST /v1/messages` (text + optional Base64 JPEG vision). */
  internal fun buildAnthropicPayload(
    modelId: String,
    systemPrompt: String,
    userText: String,
    imageJpegBytes: ByteArray? = null,
    maxOutputTokens: Int = 220,
  ): JSONObject {
    val userContent: Any = if (imageJpegBytes != null && imageJpegBytes.isNotEmpty()) {
      val b64 = Base64.getEncoder().encodeToString(imageJpegBytes)
      JSONArray()
        .put(
          JSONObject()
            .put("type", "image")
            .put(
              "source",
              JSONObject()
                .put("type", "base64")
                .put("media_type", "image/jpeg")
                .put("data", b64),
            ),
        )
        .put(
          JSONObject()
            .put("type", "text")
            .put("text", userText),
        )
    } else {
      userText
    }
    return JSONObject().apply {
      put("model", modelId)
      put("max_tokens", maxOutputTokens.coerceAtLeast(1))
      if (systemPrompt.isNotBlank()) {
        put("system", systemPrompt)
      }
      put(
        "messages",
        JSONArray().put(
          JSONObject()
            .put("role", "user")
            .put("content", userContent),
        ),
      )
    }
  }

  /**
   * Pure payload builder for OpenAI-compatible `POST .../chat/completions`
   * (OpenAI, OpenRouter, Groq, Mistral, Local LAN).
   */
  internal fun buildOpenAiCompatPayload(
    provider: ProviderKind,
    modelId: String,
    systemPrompt: String,
    userText: String,
    imageJpegBytes: ByteArray? = null,
    maxOutputTokens: Int = 220,
  ): JSONObject {
    val messages = JSONArray()
    if (systemPrompt.isNotBlank()) {
      messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
    }
    val userContent: Any = if (imageJpegBytes != null && imageJpegBytes.isNotEmpty()) {
      val b64 = Base64.getEncoder().encodeToString(imageJpegBytes)
      JSONArray()
        .put(JSONObject().put("type", "text").put("text", userText))
        .put(
          JSONObject()
            .put("type", "image_url")
            .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")),
        )
    } else {
      userText
    }
    messages.put(JSONObject().put("role", "user").put("content", userContent))

    return JSONObject().apply {
      put("model", modelId)
      put("messages", messages)
      if (provider == ProviderKind.OPENAI) {
        put("max_completion_tokens", maxOutputTokens.coerceAtLeast(1))
      } else {
        put("max_tokens", maxOutputTokens.coerceAtLeast(1))
      }
    }
  }

  /** Pure payload builder for Google Gemini `POST /v1beta/models/{model}:generateContent`. */
  internal fun buildGeminiPayload(
    systemPrompt: String,
    userText: String,
    imageJpegBytes: ByteArray? = null,
    maxOutputTokens: Int = 220,
  ): JSONObject {
    val userParts = JSONArray()
    if (imageJpegBytes != null && imageJpegBytes.isNotEmpty()) {
      val b64 = Base64.getEncoder().encodeToString(imageJpegBytes)
      userParts.put(
        JSONObject().put(
          "inline_data",
          JSONObject()
            .put("mime_type", "image/jpeg")
            .put("data", b64),
        ),
      )
    }
    userParts.put(JSONObject().put("text", userText))

    return JSONObject().apply {
      if (systemPrompt.isNotBlank()) {
        put(
          "system_instruction",
          JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))),
        )
      }
      put(
        "contents",
        JSONArray().put(
          JSONObject()
            .put("role", "user")
            .put("parts", userParts),
        ),
      )
      put(
        "generationConfig",
        JSONObject()
          .put("maxOutputTokens", maxOutputTokens.coerceAtLeast(1))
          .put("temperature", 0.4),
      )
    }
  }

  internal fun parseAnthropicReply(rawJson: String): String {
    val obj = JSONObject(rawJson)
    val content = obj.optJSONArray("content") ?: return ""
    return buildString {
      for (i in 0 until content.length()) {
        val block = content.optJSONObject(i) ?: continue
        if (block.optString("type") == "text") {
          append(block.optString("text", ""))
        }
      }
    }.trim()
  }

  internal fun parseOpenAiCompatReply(rawJson: String): String {
    val obj = JSONObject(rawJson)
    val choices = obj.optJSONArray("choices") ?: return ""
    val msg = choices.optJSONObject(0)?.optJSONObject("message") ?: return ""
    val contentVal = msg.opt("content") ?: return ""
    return when (contentVal) {
      is String -> contentVal.trim()
      is JSONArray -> buildString {
        for (i in 0 until contentVal.length()) {
          val item = contentVal.optJSONObject(i)
          if (item != null && item.optString("type") == "text") {
            append(item.optString("text", ""))
          } else if (contentVal.opt(i) is String) {
            append(contentVal.optString(i))
          }
        }
      }.trim()
      else -> contentVal.toString().trim()
    }
  }

  internal fun parseGeminiReply(rawJson: String): String {
    val obj = JSONObject(rawJson)
    val candidates = obj.optJSONArray("candidates") ?: return ""
    val parts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
    return buildString {
      for (i in 0 until parts.length()) {
        append(parts.optJSONObject(i)?.optString("text", "").orEmpty())
      }
    }.trim()
  }

  suspend fun testConnectionAndFetchModels(
    config: ProviderConfig,
    apiKey: String?,
    allowCloud: Boolean,
    cachedLocalModels: List<CachedLiteRtModel> = emptyList(),
  ): ConnectionTestResult = withContext(Dispatchers.IO) {
    val provider = config.provider
    val t0 = System.nanoTime()

    if (provider == ProviderKind.LOCAL) {
      val discovered = cachedLocalModels.map { cached ->
        val low = cached.name.lowercase(Locale.ROOT)
        val caps = mutableSetOf(ModelCapability.CHAT)
        if (low.contains("gemma-4") || low.contains("gemma4") || low.contains("gemma-3") ||
          low.contains("vision") || low.contains("omni") || low.contains("minicpm-o")
        ) {
          caps += ModelCapability.VISION
        }
        if (low.contains("omni") || low.contains("minicpm-o")) {
          caps += ModelCapability.REALTIME_AUDIO
        }
        DiscoveredModel(
          provider = ProviderKind.LOCAL,
          modelId = cached.name,
          displayName = "${cached.name} (${cached.sizeMb} MiB)",
          capabilities = caps,
          isCachedLocal = true,
          description = "Lokal im App-Cache gespeichert",
        )
      }
      val ms = (System.nanoTime() - t0) / 1_000_000L
      val msg = if (discovered.isEmpty()) {
        "LiteRT-LM bereit – noch keine .litertlm-Datei im lokalen Cache importiert."
      } else {
        "LiteRT-LM lokal bereit · ${discovered.size} Modell(e) im Cache."
      }
      return@withContext ConnectionTestResult(
        ok = true,
        provider = provider,
        messageDe = msg,
        latencyMs = ms,
        models = discovered,
      )
    }

    if (provider.isCloud && !allowCloud) {
      return@withContext ConnectionTestResult(
        ok = false,
        provider = provider,
        messageDe = offlineGuardMessage(provider),
      )
    }

    val baseUrl = config.normalizedBaseUrl()
    val (urlOk, urlReason) = ProviderEndpointGuard.validate(provider, baseUrl)
    if (!urlOk) {
      return@withContext ConnectionTestResult(
        ok = false,
        provider = provider,
        messageDe = urlReason,
      )
    }

    val cleanKey = apiKey?.trim().orEmpty()
    if (provider.requiresApiKey && cleanKey.isEmpty()) {
      return@withContext ConnectionTestResult(
        ok = false,
        provider = provider,
        messageDe = missingKeyMessage(provider),
      )
    }

    try {
      when (provider) {
        ProviderKind.OPENROUTER -> testOpenRouter(config, baseUrl, cleanKey, t0)
        ProviderKind.LOCAL_LAN -> testLocalLan(config, baseUrl, cleanKey, t0)
        ProviderKind.GEMINI -> {
          val req = Request.Builder()
            .url("$baseUrl/models?pageSize=200")
            .header("x-goog-api-key", cleanKey)
            .applyCustomHeaders(config.customHeaders)
            .get()
            .build()
          executeModelsFetch(provider, req, t0)
        }
        ProviderKind.ANTHROPIC -> {
          val req = Request.Builder()
            .url("$baseUrl/models")
            .header("x-api-key", cleanKey)
            .header("anthropic-version", ANTHROPIC_VERSION)
            .applyCustomHeaders(config.customHeaders)
            .get()
            .build()
          executeModelsFetch(provider, req, t0)
        }
        ProviderKind.OPENAI, ProviderKind.GROQ, ProviderKind.MISTRAL -> {
          val req = Request.Builder()
            .url("$baseUrl/models")
            .header("Authorization", "Bearer $cleanKey")
            .applyCustomHeaders(config.customHeaders)
            .get()
            .build()
          executeModelsFetch(provider, req, t0)
        }
        ProviderKind.LOCAL -> error("Unreachable")
      }
    } catch (e: CancellationException) {
      throw e
    } catch (t: Throwable) {
      val ms = (System.nanoTime() - t0) / 1_000_000L
      ConnectionTestResult(
        ok = false,
        provider = provider,
        messageDe = mapExceptionErrorDe(provider, t),
        latencyMs = ms,
      )
    }
  }

  private fun testOpenRouter(
    config: ProviderConfig,
    baseUrl: String,
    apiKey: String,
    t0: Long,
  ): ConnectionTestResult {
    // 1. Verify API key against /api/v1/auth/key (OpenRouter /models is public and ignores invalid keys)
    val authReq = Request.Builder()
      .url("$baseUrl/auth/key")
      .header("Authorization", "Bearer $apiKey")
      .header("HTTP-Referer", "https://microduck.local")
      .header("X-Title", "Microduck")
      .applyCustomHeaders(config.customHeaders)
      .get()
      .build()

    var accountInfo: String? = null
    httpClient.newCall(authReq).execute().use { resp ->
      val body = resp.body?.string().orEmpty()
      if (!resp.isSuccessful) {
        val ms = (System.nanoTime() - t0) / 1_000_000L
        return ConnectionTestResult(
          ok = false,
          provider = ProviderKind.OPENROUTER,
          messageDe = mapHttpErrorDe(ProviderKind.OPENROUTER, resp.code, body),
          latencyMs = ms,
          httpStatus = resp.code,
        )
      }
      accountInfo = try {
        val d = JSONObject(body).optJSONObject("data")
        val label = d?.optString("label").orEmpty()
        val isFree = d?.optBoolean("is_free_tier", false) ?: false
        buildString {
          if (label.isNotEmpty()) append(label)
          if (isFree) {
            if (isNotEmpty()) append(" · ")
            append("Free-Tier")
          }
        }.ifEmpty { "Key bestätigt" }
      } catch (_: Exception) {
        "Key bestätigt"
      }
    }

    // 2. Fetch live OpenRouter model catalog
    val modelsReq = Request.Builder()
      .url("$baseUrl/models")
      .header("Authorization", "Bearer $apiKey")
      .header("HTTP-Referer", "https://microduck.local")
      .header("X-Title", "Microduck")
      .applyCustomHeaders(config.customHeaders)
      .get()
      .build()

    httpClient.newCall(modelsReq).execute().use { resp ->
      val body = resp.body?.string().orEmpty()
      val ms = (System.nanoTime() - t0) / 1_000_000L
      if (!resp.isSuccessful) {
        return ConnectionTestResult(
          ok = false,
          provider = ProviderKind.OPENROUTER,
          messageDe = mapHttpErrorDe(ProviderKind.OPENROUTER, resp.code, body),
          latencyMs = ms,
          httpStatus = resp.code,
          accountInfo = accountInfo,
        )
      }
      val models = ModelDiscoveryParser.parse(ProviderKind.OPENROUTER, body)
      return ConnectionTestResult(
        ok = true,
        provider = ProviderKind.OPENROUTER,
        messageDe = "Verbunden (${accountInfo ?: "Key OK"}) · ${models.size} Modelle geladen ($ms ms).",
        latencyMs = ms,
        httpStatus = resp.code,
        models = models,
        accountInfo = accountInfo,
      )
    }
  }

  private fun testLocalLan(
    config: ProviderConfig,
    baseUrl: String,
    apiKey: String,
    t0: Long,
  ): ConnectionTestResult {
    val modelsUrl = if (baseUrl.endsWith("/v1")) "$baseUrl/models" else "$baseUrl/v1/models"
    val rootUrl = baseUrl.removeSuffix("/v1").trimEnd('/')

    // Probe Ollama /api/tags (optional, best-effort for flavor + vision families + parameter sizes)
    var ollamaTagsJson: String? = null
    try {
      val tagReq = Request.Builder()
        .url("$rootUrl/api/tags")
        .apply { if (apiKey.isNotEmpty()) header("Authorization", "Bearer $apiKey") }
        .applyCustomHeaders(config.customHeaders)
        .get()
        .build()
      lanProbeClient.newCall(tagReq).execute().use { resp ->
        if (resp.isSuccessful) {
          val txt = resp.body?.string().orEmpty()
          if (txt.trim().startsWith("{") && txt.contains("\"models\"")) {
            ollamaTagsJson = txt
          }
        }
      }
    } catch (_: Exception) {
      // Non-Ollama LAN servers (LM Studio, llama.cpp, vLLM) do not expose /api/tags
    }

    val v1Req = Request.Builder()
      .url(modelsUrl)
      .apply { if (apiKey.isNotEmpty()) header("Authorization", "Bearer $apiKey") }
      .applyCustomHeaders(config.customHeaders)
      .get()
      .build()

    var v1Body = ""
    var v1Code: Int? = null
    var v1Error: Throwable? = null
    try {
      httpClient.newCall(v1Req).execute().use { resp ->
        v1Code = resp.code
        v1Body = resp.body?.string().orEmpty()
      }
    } catch (t: Throwable) {
      v1Error = t
    }

    val ms = (System.nanoTime() - t0) / 1_000_000L
    val code = v1Code
    val v1Ok = code != null && code in 200..299
    if (!v1Ok && ollamaTagsJson == null) {
      val msg = when {
        code != null -> mapHttpErrorDe(ProviderKind.LOCAL_LAN, code, v1Body)
        v1Error != null -> mapExceptionErrorDe(ProviderKind.LOCAL_LAN, v1Error)
        else -> "LAN-Server antwortet nicht."
      }
      return ConnectionTestResult(
        ok = false,
        provider = ProviderKind.LOCAL_LAN,
        messageDe = msg,
        latencyMs = ms,
        httpStatus = code,
      )
    }

    val models = ModelDiscoveryParser.parse(
      provider = ProviderKind.LOCAL_LAN,
      rawJson = if (v1Ok) v1Body else "",
      ollamaTagsJson = ollamaTagsJson,
      assumeVisionForLan = config.assumeVisionForLan,
    )
    val detectedFlavor = detectLanFlavor(baseUrl, ollamaTagsJson != null, config.localFlavor)
    return ConnectionTestResult(
      ok = true,
      provider = ProviderKind.LOCAL_LAN,
      messageDe = "LAN-Server erreichbar (${detectedFlavor.labelDe}) · ${models.size} Modell(e) ($ms ms).",
      latencyMs = ms,
      httpStatus = v1Code ?: 200,
      models = models,
      detectedFlavor = detectedFlavor,
    )
  }

  private fun detectLanFlavor(
    baseUrl: String,
    hasOllamaTags: Boolean,
    configured: LocalServerFlavor,
  ): LocalServerFlavor {
    if (hasOllamaTags) return LocalServerFlavor.OLLAMA
    if (configured != LocalServerFlavor.AUTO) return configured
    val port = try { URI(baseUrl).port } catch (_: Exception) { -1 }
    return when (port) {
      11434 -> LocalServerFlavor.OLLAMA
      1234 -> LocalServerFlavor.LM_STUDIO
      8080 -> LocalServerFlavor.LLAMA_CPP
      8000 -> LocalServerFlavor.VLLM
      else -> LocalServerFlavor.AUTO
    }
  }

  private fun executeModelsFetch(
    provider: ProviderKind,
    req: Request,
    t0: Long,
  ): ConnectionTestResult {
    httpClient.newCall(req).execute().use { resp ->
      val body = resp.body?.string().orEmpty()
      val ms = (System.nanoTime() - t0) / 1_000_000L
      if (!resp.isSuccessful) {
        return ConnectionTestResult(
          ok = false,
          provider = provider,
          messageDe = mapHttpErrorDe(provider, resp.code, body),
          latencyMs = ms,
          httpStatus = resp.code,
        )
      }
      val models = ModelDiscoveryParser.parse(provider, body)
      return ConnectionTestResult(
        ok = true,
        provider = provider,
        messageDe = "Verbunden · ${models.size} Modelle geladen ($ms ms).",
        latencyMs = ms,
        httpStatus = resp.code,
        models = models,
      )
    }
  }

  suspend fun invoke(
    config: ProviderConfig,
    target: ModelSelectionRef,
    apiKey: String?,
    allowCloud: Boolean,
    systemPrompt: String,
    userText: String,
    imageJpegBytes: ByteArray? = null,
    maxOutputTokens: Int = 220,
  ): CloudCallResult = withContext(Dispatchers.IO) {
    val provider = config.provider
    val modelId = target.modelId.trim()
    if (provider == ProviderKind.LOCAL) {
      return@withContext CloudCallResult(
        ok = false,
        reply = "Lokales On-Device-Modell wird direkt über LiteRT-LM ausgeführt.",
        latencyMs = 0L,
        provider = provider.code,
        model = modelId,
      )
    }
    if (modelId.isEmpty()) {
      return@withContext CloudCallResult(
        ok = false,
        reply = "Kein Modell für ${provider.labelDe} ausgewählt.",
        latencyMs = 0L,
        provider = provider.code,
        model = modelId,
      )
    }
    if (provider.isCloud && !allowCloud) {
      return@withContext CloudCallResult(
        ok = false,
        reply = offlineGuardMessage(provider),
        latencyMs = 0L,
        provider = provider.code,
        model = modelId,
      )
    }

    val baseUrl = config.normalizedBaseUrl()
    val (urlOk, urlReason) = ProviderEndpointGuard.validate(provider, baseUrl)
    if (!urlOk) {
      return@withContext CloudCallResult(
        ok = false,
        reply = urlReason,
        latencyMs = 0L,
        provider = provider.code,
        model = modelId,
      )
    }

    val cleanKey = apiKey?.trim().orEmpty()
    if (provider.requiresApiKey && cleanKey.isEmpty()) {
      return@withContext CloudCallResult(
        ok = false,
        reply = missingKeyMessage(provider),
        latencyMs = 0L,
        provider = provider.code,
        model = modelId,
      )
    }

    val lowModel = modelId.lowercase(Locale.ROOT)
    if (lowModel.contains("realtime") || lowModel.startsWith("gemini-live")) {
      return@withContext CloudCallResult(
        ok = false,
        reply = "$modelId ist ein Echtzeit-WebSocket-Modell. Wähle für Einzelanfragen/Vision ein Chat- oder Vision-Modell.",
        latencyMs = 0L,
        provider = provider.code,
        model = modelId,
      )
    }

    val t0 = System.nanoTime()
    try {
      val (req, parser) = when (provider) {
        ProviderKind.ANTHROPIC -> {
          val payload = buildAnthropicPayload(modelId, systemPrompt, userText, imageJpegBytes, maxOutputTokens)
          val request = Request.Builder()
            .url("$baseUrl/messages")
            .header("x-api-key", cleanKey)
            .header("anthropic-version", ANTHROPIC_VERSION)
            .applyCustomHeaders(config.customHeaders)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
          request to ::parseAnthropicReply
        }

        ProviderKind.GEMINI -> {
          val cleanModel = modelId.removePrefix("models/")
          val encodedModel = URLEncoder.encode(cleanModel, "UTF-8").replace("+", "%20")
          val payload = buildGeminiPayload(systemPrompt, userText, imageJpegBytes, maxOutputTokens)
          val request = Request.Builder()
            .url("$baseUrl/models/$encodedModel:generateContent")
            .header("x-goog-api-key", cleanKey)
            .applyCustomHeaders(config.customHeaders)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
          request to ::parseGeminiReply
        }

        ProviderKind.OPENAI, ProviderKind.OPENROUTER, ProviderKind.GROQ, ProviderKind.MISTRAL, ProviderKind.LOCAL_LAN -> {
          val completionsUrl = when {
            baseUrl.endsWith("/chat/completions") -> baseUrl
            provider == ProviderKind.LOCAL_LAN && !baseUrl.endsWith("/v1") -> "$baseUrl/v1/chat/completions"
            else -> "$baseUrl/chat/completions"
          }
          val payload = buildOpenAiCompatPayload(
            provider = provider,
            modelId = modelId,
            systemPrompt = systemPrompt,
            userText = userText,
            imageJpegBytes = imageJpegBytes,
            maxOutputTokens = maxOutputTokens,
          )
          val builder = Request.Builder()
            .url(completionsUrl)
            .apply {
              if (cleanKey.isNotEmpty()) header("Authorization", "Bearer $cleanKey")
              if (provider == ProviderKind.OPENROUTER) {
                header("HTTP-Referer", "https://microduck.local")
                header("X-Title", "Microduck")
              }
            }
            .applyCustomHeaders(config.customHeaders)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
          builder.build() to ::parseOpenAiCompatReply
        }

        ProviderKind.LOCAL -> error("Unreachable")
      }

      httpClient.newCall(req).execute().use { resp ->
        val respText = resp.body?.string().orEmpty()
        val ms = (System.nanoTime() - t0) / 1_000_000L
        if (!resp.isSuccessful) {
          return@withContext CloudCallResult(
            ok = false,
            reply = mapHttpErrorDe(provider, resp.code, respText),
            latencyMs = ms,
            provider = provider.code,
            model = modelId,
          )
        }
        val reply = parser(respText).ifEmpty { "(Leere Antwort)" }
        CloudCallResult(
          ok = true,
          reply = reply,
          latencyMs = ms,
          provider = provider.code,
          model = modelId,
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (t: Throwable) {
      val ms = (System.nanoTime() - t0) / 1_000_000L
      CloudCallResult(
        ok = false,
        reply = mapExceptionErrorDe(provider, t),
        latencyMs = ms,
        provider = provider.code,
        model = modelId,
      )
    }
  }

  private fun Request.Builder.applyCustomHeaders(headers: Map<String, String>): Request.Builder {
    for ((k, v) in headers) {
      if (k.isNotBlank() && v.isNotBlank()) header(k.trim(), v.trim())
    }
    return this
  }

  private fun extractErrorMessage(body: String): String {
    val trimmed = body.trim()
    if (trimmed.isEmpty()) return ""
    return try {
      val obj = JSONObject(trimmed)
      val errObj = obj.optJSONObject("error")
      val msg = errObj?.optString("message")?.takeIf { it.isNotBlank() }
        ?: obj.optString("message").takeIf { it.isNotBlank() }
        ?: obj.optString("detail").takeIf { it.isNotBlank() }
        ?: ""
      msg.trim().take(160)
    } catch (_: Exception) {
      trimmed.replace(Regex("\\s+"), " ").take(120)
    }
  }
}

/**
 * Pure JSON codec for persisting v2.0 provider configs, modality routing, and discovered model cache.
 */
object ProviderPrefsCodec {
  fun selectionRefToJson(ref: ModelSelectionRef): JSONObject = JSONObject().apply {
    put("provider", ref.provider.code)
    put("modelId", ref.modelId)
    put("displayName", ref.displayName)
  }

  fun selectionRefFromJson(obj: JSONObject?): ModelSelectionRef? {
    if (obj == null) return null
    val prov = ProviderKind.fromCode(obj.optString("provider")) ?: return null
    val modelId = obj.optString("modelId").trim()
    if (modelId.isEmpty()) return null
    return ModelSelectionRef(
      provider = prov,
      modelId = modelId,
      displayName = obj.optString("displayName").trim().ifEmpty { modelId },
    )
  }

  fun routingConfigToJson(config: ModalityRoutingConfig): JSONObject = JSONObject().apply {
    if (config.voiceLiveModel != null) {
      put("voiceLiveModel", selectionRefToJson(config.voiceLiveModel))
    }
    put("chatModel", selectionRefToJson(config.chatModel))
    put("visionModel", selectionRefToJson(config.visionModel))
    put("useRealtimeVoiceWhenAvailable", config.useRealtimeVoiceWhenAvailable)
    put("liveVisionBridge", config.liveVisionBridge.code)
    put(
      "sttTts",
      JSONObject().apply {
        put("sttEngine", config.sttTts.sttEngine.code)
        put("sttModelId", config.sttTts.sttModelId)
        put("ttsVoiceName", config.sttTts.ttsVoiceName)
        put("languageTag", config.sttTts.languageTag)
        put("preferOfflineTts", config.sttTts.preferOfflineTts)
      },
    )
  }

  fun routingConfigFromJson(obj: JSONObject?): ModalityRoutingConfig {
    if (obj == null) return ModalityRoutingConfig()
    val default = ModalityRoutingConfig()
    val sttObj = obj.optJSONObject("sttTts")
    val sttProfile = if (sttObj != null) {
      SttTtsProfile(
        sttEngine = SttEngineKind.fromCode(sttObj.optString("sttEngine")),
        sttModelId = sttObj.optString("sttModelId", default.sttTts.sttModelId),
        ttsVoiceName = sttObj.optString("ttsVoiceName", default.sttTts.ttsVoiceName),
        languageTag = sttObj.optString("languageTag", default.sttTts.languageTag),
        preferOfflineTts = sttObj.optBoolean("preferOfflineTts", default.sttTts.preferOfflineTts),
      )
    } else {
      default.sttTts
    }
    return ModalityRoutingConfig(
      voiceLiveModel = selectionRefFromJson(obj.optJSONObject("voiceLiveModel")),
      chatModel = selectionRefFromJson(obj.optJSONObject("chatModel")) ?: default.chatModel,
      visionModel = selectionRefFromJson(obj.optJSONObject("visionModel")) ?: default.visionModel,
      useRealtimeVoiceWhenAvailable = obj.optBoolean("useRealtimeVoiceWhenAvailable", default.useRealtimeVoiceWhenAvailable),
      liveVisionBridge = LiveVisionBridgeMode.fromCode(obj.optString("liveVisionBridge")),
      sttTts = sttProfile,
    )
  }

  fun encodeRoutingConfig(config: ModalityRoutingConfig): String = routingConfigToJson(config).toString()

  fun decodeRoutingConfig(raw: String?): ModalityRoutingConfig {
    if (raw.isNullOrBlank()) return ModalityRoutingConfig()
    return try {
      routingConfigFromJson(JSONObject(raw))
    } catch (_: Exception) {
      ModalityRoutingConfig()
    }
  }

  fun encodeProviderConfigs(configs: Map<ProviderKind, ProviderConfig>): String {
    val root = JSONObject()
    for ((kind, cfg) in configs) {
      root.put(
        kind.code,
        JSONObject().apply {
          put("baseUrl", cfg.baseUrl)
          put("enabled", cfg.enabled)
          put("localFlavor", cfg.localFlavor.code)
          put("assumeVisionForLan", cfg.assumeVisionForLan)
          if (cfg.customHeaders.isNotEmpty()) {
            put("customHeaders", JSONObject(cfg.customHeaders))
          }
          put("lastTestedAtMs", cfg.lastTestedAtMs)
          if (cfg.lastTestOk != null) put("lastTestOk", cfg.lastTestOk)
          put("lastTestMessage", cfg.lastTestMessage)
        },
      )
    }
    return root.toString()
  }

  fun decodeProviderConfigs(raw: String?): Map<ProviderKind, ProviderConfig> {
    val defaults = ProviderConfig.defaultsMap().toMutableMap()
    if (raw.isNullOrBlank()) return defaults
    try {
      val root = JSONObject(raw)
      for (kind in ProviderKind.entries) {
        val o = root.optJSONObject(kind.code) ?: continue
        val headersObj = o.optJSONObject("customHeaders")
        val headers = LinkedHashMap<String, String>()
        if (headersObj != null) {
          val keys = headersObj.keys()
          while (keys.hasNext()) {
            val k = keys.next()
            headers[k] = headersObj.optString(k, "")
          }
        }
        defaults[kind] = ProviderConfig(
          provider = kind,
          baseUrl = o.optString("baseUrl", kind.defaultBaseUrl).ifBlank { kind.defaultBaseUrl },
          enabled = o.optBoolean("enabled", !kind.isCloud),
          localFlavor = LocalServerFlavor.fromCode(o.optString("localFlavor")),
          assumeVisionForLan = o.optBoolean("assumeVisionForLan", true),
          customHeaders = headers,
          lastTestedAtMs = o.optLong("lastTestedAtMs", 0L),
          lastTestOk = if (o.has("lastTestOk") && !o.isNull("lastTestOk")) o.optBoolean("lastTestOk") else null,
          lastTestMessage = o.optString("lastTestMessage", ""),
        )
      }
    } catch (_: Exception) {
      return ProviderConfig.defaultsMap()
    }
    return defaults
  }

  fun encodeCachedModels(models: Map<ProviderKind, List<DiscoveredModel>>): String {
    val root = JSONObject()
    for ((kind, list) in models) {
      val arr = JSONArray()
      for (m in list) {
        arr.put(
          JSONObject().apply {
            put("modelId", m.modelId)
            put("displayName", m.displayName)
            put("capabilities", JSONArray(m.capabilities.map { it.code }))
            if (m.contextLength != null) put("contextLength", m.contextLength)
            put("ownedBy", m.ownedBy)
            put("parameterSize", m.parameterSize)
            put("description", m.description)
            put("isCachedLocal", m.isCachedLocal)
          },
        )
      }
      root.put(kind.code, arr)
    }
    return root.toString()
  }

  fun decodeCachedModels(raw: String?): Map<ProviderKind, List<DiscoveredModel>> {
    if (raw.isNullOrBlank()) return emptyMap()
    val result = LinkedHashMap<ProviderKind, List<DiscoveredModel>>()
    try {
      val root = JSONObject(raw)
      for (kind in ProviderKind.entries) {
        val arr = root.optJSONArray(kind.code) ?: continue
        val list = mutableListOf<DiscoveredModel>()
        for (i in 0 until arr.length()) {
          val o = arr.optJSONObject(i) ?: continue
          val id = o.optString("modelId").trim()
          if (id.isEmpty()) continue
          val capsArr = o.optJSONArray("capabilities")
          val caps = mutableSetOf<ModelCapability>()
          if (capsArr != null) {
            for (j in 0 until capsArr.length()) {
              ModelCapability.fromCode(capsArr.optString(j))?.let { caps += it }
            }
          }
          if (caps.isEmpty()) caps += ModelCapability.CHAT
          list += DiscoveredModel(
            provider = kind,
            modelId = id,
            displayName = o.optString("displayName", id).ifEmpty { id },
            capabilities = caps,
            contextLength = if (o.has("contextLength") && !o.isNull("contextLength")) o.optInt("contextLength") else null,
            ownedBy = o.optString("ownedBy", ""),
            parameterSize = o.optString("parameterSize", ""),
            description = o.optString("description", ""),
            isCachedLocal = o.optBoolean("isCachedLocal", false),
          )
        }
        result[kind] = list
      }
    } catch (_: Exception) {
      return emptyMap()
    }
    return result
  }
}

/**
 * SharedPreferences (`microduck_provider_v2`) persistence for v2.0 provider configs,
 * split-modality routing, and discovered model cache.
 */
class ProviderPrefsStore(context: Context) {
  private val prefs = context.getSharedPreferences("microduck_provider_v2", Context.MODE_PRIVATE)

  fun loadRoutingConfig(): ModalityRoutingConfig =
    ProviderPrefsCodec.decodeRoutingConfig(prefs.getString(KEY_ROUTING, null))

  fun saveRoutingConfig(config: ModalityRoutingConfig) {
    prefs.edit().putString(KEY_ROUTING, ProviderPrefsCodec.encodeRoutingConfig(config)).apply()
  }

  fun loadProviderConfigs(): Map<ProviderKind, ProviderConfig> =
    ProviderPrefsCodec.decodeProviderConfigs(prefs.getString(KEY_CONFIGS, null))

  fun saveProviderConfigs(configs: Map<ProviderKind, ProviderConfig>) {
    prefs.edit().putString(KEY_CONFIGS, ProviderPrefsCodec.encodeProviderConfigs(configs)).apply()
  }

  fun saveProviderConfig(config: ProviderConfig) {
    val updated = loadProviderConfigs().toMutableMap()
    updated[config.provider] = config
    saveProviderConfigs(updated)
  }

  fun loadCachedModels(): Map<ProviderKind, List<DiscoveredModel>> =
    ProviderPrefsCodec.decodeCachedModels(prefs.getString(KEY_CACHED_MODELS, null))

  fun saveCachedModels(models: Map<ProviderKind, List<DiscoveredModel>>) {
    prefs.edit().putString(KEY_CACHED_MODELS, ProviderPrefsCodec.encodeCachedModels(models)).apply()
  }

  fun saveCachedModelsForProvider(provider: ProviderKind, models: List<DiscoveredModel>) {
    val updated = loadCachedModels().toMutableMap()
    updated[provider] = models
    saveCachedModels(updated)
  }

  fun clearAll() {
    prefs.edit().clear().apply()
  }

  companion object {
    private const val KEY_ROUTING = "modality_routing_json"
    private const val KEY_CONFIGS = "provider_configs_json"
    private const val KEY_CACHED_MODELS = "cached_models_json"
  }
}

// ---------------------------------------------------------------------------
// Backwards-compatible v1.x catalog, custom model store & CloudApiClient
// ---------------------------------------------------------------------------

data class ModelProfile(
  val id: String,
  val label: String,
  val provider: ProviderKind,
  val modelName: String,
  val isCloud: Boolean,
  val supportsRealtimeAudio: Boolean = false,
  val notes: String = "",
  val isCustom: Boolean = false,
)

data class CloudCallResult(
  val ok: Boolean,
  val reply: String,
  val latencyMs: Long = 0L,
  val provider: String = "",
  val model: String = "",
)

object ModelCatalog {
  val defaults: List<ModelProfile> = listOf(
    ModelProfile(
      id = "local-gemma4-e4b",
      label = "Lokal · Gemma 4 E4B (.litertlm) + Offline-TTS",
      provider = ProviderKind.LOCAL,
      modelName = "gemma-4-e4b-it",
      isCloud = false,
      notes = "Android NPU / GPU (LiteRT-LM) – starkes multimodales On-Device-Modell (128k Kontext)",
    ),
    ModelProfile(
      id = "local-gemma4-e2b",
      label = "Lokal · Gemma 4 E2B (.litertlm) + Offline-TTS",
      provider = ProviderKind.LOCAL,
      modelName = "gemma-4-e2b-it",
      isCloud = false,
      notes = "Android NPU / GPU (LiteRT-LM) – besonders sparsam für den mobilen Alltag",
    ),
    ModelProfile(
      id = "local-lfm3-omni-2b",
      label = "Lokal · LFM3-Omni-2B (LiteRT, native Stimme)",
      provider = ProviderKind.LOCAL,
      modelName = "LFM3-Omni-2B-LiteRT",
      isCloud = false,
      supportsRealtimeAudio = true,
      notes = "4 LiteRT-Dateien (~4 GB), Referenz photo_voice_chat, Vergleichskandidat",
    ),
    ModelProfile(
      id = "local-minicpm-o-slot",
      label = "Lokal · MiniCPM-o 5.5 (Modulare Schnittstelle)",
      provider = ProviderKind.LOCAL,
      modelName = "MiniCPM-o-5_5",
      isCloud = false,
      supportsRealtimeAudio = true,
      notes = "DuFlex/LES 2.0 vorbereitet (Android NPU / GPU (LiteRT-LM) oder LAN-GPU-Server)",
    ),
    ModelProfile(
      id = "cloud-gemini-live-1",
      label = "Cloud · Gemini Live 1 (Empfohlen · Stimme, Kamera & Bewegung)",
      provider = ProviderKind.GEMINI,
      modelName = "gemini-live-1",
      isCloud = true,
      supportsRealtimeAudio = true,
      notes = "Stabiler GA-Standard mittlerer Preisklasse (~$0.005/min In, ~$0.018/min Out), natives Roboter-Tool-Calling, 1-FPS-Kamera & Barge-In",
    ),
    ModelProfile(
      id = "cloud-gemini-helium",
      label = "Cloud · Gemini Helium (Mittlere Preisklasse · Vision & Chat)",
      provider = ProviderKind.GEMINI,
      modelName = "gemini-helium",
      isCloud = true,
      notes = "Offizieller schneller Google-Allrounder für Vision, Alltag & Tool-Calling (1M Kontext)",
    ),
    ModelProfile(
      id = "cloud-gemini-4-hydrogen",
      label = "Cloud · Gemini 4 Hydrogen (Allrounder · Free Tier)",
      provider = ProviderKind.GEMINI,
      modelName = "gemini-4-hydrogen",
      isCloud = true,
      notes = "Starker Allrounder mit Free-Tier-Option ($1.50/$7.50 pro 1M Tokens)",
    ),
    ModelProfile(
      id = "cloud-gemini-4-neon",
      label = "Cloud · Gemini 4 Neon (schnell & kreativ)",
      provider = ProviderKind.GEMINI,
      modelName = "gemini-4-neon",
      isCloud = true,
      notes = "Stark für kreative Sprachspiele, Humor & Logopädie-Experimente",
    ),
    ModelProfile(
      id = "cloud-gemini-3.5-flash-lite",
      label = "Cloud · Gemini 3.5 Flash-Lite (sehr günstig & schnell)",
      provider = ProviderKind.GEMINI,
      modelName = "gemini-3.5-flash-lite",
      isCloud = true,
      notes = "Minimaler Preis & hohe Geschwindigkeit für schnelle Vision-/Kurzantworten",
    ),
    ModelProfile(
      id = "cloud-openai-realtime-2.1-mini",
      label = "Cloud · OpenAI gpt-realtime-2.1-mini (schnell & günstig)",
      provider = ProviderKind.OPENAI,
      modelName = "gpt-realtime-2.1-mini",
      isCloud = true,
      supportsRealtimeAudio = true,
      notes = "Aktuelle günstige OpenAI-Echtzeitstimme mit Roboter-Tool-Calling",
    ),
    ModelProfile(
      id = "cloud-openai-realtime-2.1",
      label = "Cloud · OpenAI gpt-realtime-2.1 (Flaggschiff Stimme)",
      provider = ProviderKind.OPENAI,
      modelName = "gpt-realtime-2.1",
      isCloud = true,
      supportsRealtimeAudio = true,
      notes = "Flaggschiff OpenAI-Echtzeitstimme mit Roboter-Tool-Calling",
    ),
    ModelProfile(
      id = "cloud-openai-gpt-4o",
      label = "Cloud · OpenAI GPT-4o (stabil · Vision & Chat)",
      provider = ProviderKind.OPENAI,
      modelName = "gpt-4o",
      isCloud = true,
      notes = "Bewährtes, garantiert verfügbares OpenAI-Multimodalmodell für Bild & Text",
    ),
    ModelProfile(
      id = "cloud-openai-gpt-4o-mini",
      label = "Cloud · OpenAI GPT-4o mini (günstig & schnell)",
      provider = ProviderKind.OPENAI,
      modelName = "gpt-4o-mini",
      isCloud = true,
      notes = "Sehr günstiges, schnelles OpenAI-Modell für Alltag & Vision",
    ),
    ModelProfile(
      id = "cloud-openai-o4-mini",
      label = "Cloud · OpenAI o4-mini (Reasoning & Vision)",
      provider = ProviderKind.OPENAI,
      modelName = "o4-mini",
      isCloud = true,
      notes = "Schnelles OpenAI-Reasoning-Modell für komplexere Aufgaben",
    ),
  )
}

class CustomModelStore(context: Context) {
  private val prefs = context.getSharedPreferences("microduck_custom_models", Context.MODE_PRIVATE)

  fun loadCustomModels(): List<ModelProfile> {
    val raw = prefs.getString("models_json", "[]") ?: "[]"
    return try {
      val arr = JSONArray(raw)
      (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        val prov = ProviderKind.fromCode(o.optString("provider")) ?: ProviderKind.GEMINI
        ModelProfile(
          id = o.getString("id"),
          label = o.getString("label"),
          provider = prov,
          modelName = o.getString("modelName"),
          isCloud = prov.isCloud,
          notes = o.optString("notes", "Eigenes Modell"),
          isCustom = true,
        )
      }
    } catch (_: Exception) {
      emptyList()
    }
  }

  fun saveCustomModel(profile: ModelProfile) {
    val list = loadCustomModels().filter { it.id != profile.id } + profile
    val arr = JSONArray().apply {
      list.forEach { m ->
        put(
          JSONObject().apply {
            put("id", m.id)
            put("label", m.label)
            put("provider", m.provider.code)
            put("modelName", m.modelName)
            put("notes", m.notes)
          },
        )
      }
    }
    prefs.edit().putString("models_json", arr.toString()).apply()
  }

  fun deleteCustomModel(id: String) {
    val list = loadCustomModels().filter { it.id != id }
    val arr = JSONArray().apply {
      list.forEach { m ->
        put(
          JSONObject().apply {
            put("id", m.id)
            put("label", m.label)
            put("provider", m.provider.code)
            put("modelName", m.modelName)
            put("notes", m.notes)
          },
        )
      }
    }
    prefs.edit().putString("models_json", arr.toString()).apply()
  }
}

/**
 * Direct HTTPS REST caller for opted-in cloud providers (backwards-compatible v1.x entry point
 * delegating to `ProviderRegistryClient.invoke`).
 */
object CloudApiClient {
  suspend fun ask(
    profile: ModelProfile,
    apiKey: String?,
    systemPrompt: String,
    userText: String,
  ): CloudCallResult {
    if (profile.provider == ProviderKind.LOCAL) {
      return CloudCallResult(false, "Lokales Modell.", 0L, "local", profile.modelName)
    }
    if (profile.supportsRealtimeAudio && (profile.modelName.contains("live") || profile.modelName.contains("realtime"))) {
      return CloudCallResult(
        ok = false,
        reply = "${profile.modelName} ist ein Echtzeit-Streaming-Modell. Für Einzelfragen wähle z. B. gemini-3.8-flash oder gpt-6.1-terra.",
        provider = profile.provider.code,
        model = profile.modelName,
      )
    }
    return ProviderRegistryClient.invoke(
      config = ProviderConfig(provider = profile.provider, enabled = true),
      target = ModelSelectionRef(
        provider = profile.provider,
        modelId = profile.modelName,
        displayName = profile.label,
      ),
      apiKey = apiKey,
      allowCloud = true,
      systemPrompt = systemPrompt,
      userText = userText,
      imageJpegBytes = null,
      maxOutputTokens = 180,
    )
  }
}
