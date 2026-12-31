package org.microduck.companion.core

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Base64
import javax.net.ssl.SSLHandshakeException

class MultiProviderAndRoutingTest {

  @Test
  fun providerKindCatalogCoversAllEightProvidersWithExpectedMetadata() {
    assertEquals(8, ProviderKind.entries.size)
    assertEquals(ProviderKind.LOCAL, ProviderKind.fromCode("local"))
    assertEquals(ProviderKind.LOCAL_LAN, ProviderKind.fromCode("local_lan"))
    assertEquals(ProviderKind.GEMINI, ProviderKind.fromCode("gemini"))
    assertEquals(ProviderKind.OPENAI, ProviderKind.fromCode("openai"))
    assertEquals(ProviderKind.ANTHROPIC, ProviderKind.fromCode("anthropic"))
    assertEquals(ProviderKind.OPENROUTER, ProviderKind.fromCode("openrouter"))
    assertEquals(ProviderKind.GROQ, ProviderKind.fromCode("groq"))
    assertEquals(ProviderKind.MISTRAL, ProviderKind.fromCode("mistral"))

    assertFalse(ProviderKind.LOCAL.isCloud)
    assertFalse(ProviderKind.LOCAL_LAN.isCloud)
    assertFalse(ProviderKind.LOCAL.requiresApiKey)
    assertFalse(ProviderKind.LOCAL_LAN.requiresApiKey)
    assertTrue(ProviderKind.GEMINI.supportsRealtimeWs)
    assertTrue(ProviderKind.OPENAI.supportsRealtimeWs)
    assertFalse(ProviderKind.ANTHROPIC.supportsRealtimeWs)
    assertTrue(ProviderKind.OPENAI.supportsWhisperStt)
    assertTrue(ProviderKind.GROQ.supportsWhisperStt)
    assertFalse(ProviderKind.MISTRAL.supportsWhisperStt)
  }

  @Test
  fun endpointGuardEnforcesHttpsWssForCloudAndAllowsOnlyLanForHttp() {
    val cloudProviders = listOf(
      ProviderKind.GEMINI,
      ProviderKind.OPENAI,
      ProviderKind.ANTHROPIC,
      ProviderKind.OPENROUTER,
      ProviderKind.GROQ,
      ProviderKind.MISTRAL,
    )
    for (p in cloudProviders) {
      assertTrue("${p.code} default URL must pass", ProviderEndpointGuard.validate(p, p.defaultBaseUrl).first)
      assertTrue("${p.code} wss must pass", ProviderEndpointGuard.validate(p, "wss://example.com/ws").first)
      val httpRes = ProviderEndpointGuard.validate(p, "http://api.example.com/v1")
      assertFalse("${p.code} must reject http", httpRes.first)
      assertTrue(httpRes.second.contains("HTTPS/WSS"))
      assertFalse("${p.code} must reject LAN http", ProviderEndpointGuard.validate(p, "http://192.168.1.100:11434/v1").first)
      assertFalse("${p.code} must reject ws", ProviderEndpointGuard.validate(p, "ws://example.com/ws").first)
      assertFalse("${p.code} must reject ftp", ProviderEndpointGuard.validate(p, "ftp://example.com/v1").first)
    }

    // LOCAL_LAN valid http/https targets (strictly loopback, RFC-1918, or *.local)
    val validLanUrls = listOf(
      "http://127.0.0.1:11434/v1",
      "http://localhost:11434/v1",
      "http://[::1]:11434/v1",
      "http://10.0.0.42:8000/v1",
      "http://172.16.0.1:1234/v1",
      "http://172.31.255.254:1234/v1",
      "http://192.168.1.100:11434/v1",
      "http://rtx-spark.local:11434/v1",
      "http://mac.studio.local:1234/v1",
      "https://192.168.1.100:11434/v1",
      "https://rtx-spark.local/v1",
    )
    for (url in validLanUrls) {
      val (ok, msg) = ProviderEndpointGuard.validate(ProviderKind.LOCAL_LAN, url)
      assertTrue("Expected LAN URL to pass ($url): $msg", ok)
    }

    // LOCAL_LAN rejected targets (public IPs/domains even over HTTPS, link-local SSRF, boundary violations)
    val invalidLanUrls = listOf(
      "http://8.8.8.8:11434/v1",
      "http://1.1.1.1/v1",
      "http://172.15.255.255:11434/v1",
      "http://172.32.0.1:11434/v1",
      "http://192.167.1.10:11434/v1",
      "http://169.253.0.1:8080/v1",
      "http://169.254.169.254/latest/meta-data",
      "http://169.254.12.34:8080/v1",
      "http://[fe80::1]:11434/v1",
      "https://spark.example.com/v1",
      "http://api.openai.com/v1",
      "http://evil.local.attacker.com/v1",
      "http://.local/v1",
      "http://[2001:4860:4860::8888]:11434/v1",
      "",
      "not a url",
    )
    for (url in invalidLanUrls) {
      val (ok, _) = ProviderEndpointGuard.validate(ProviderKind.LOCAL_LAN, url)
      assertFalse("Expected public/invalid LAN URL to be blocked: $url", ok)
    }

    // On-device LOCAL provider
    assertTrue(ProviderEndpointGuard.validate(ProviderKind.LOCAL, "local://litert-lm").first)
    assertFalse(ProviderEndpointGuard.validate(ProviderKind.LOCAL, "https://api.openai.com/v1").first)
  }

  @Test
  fun discoveryParserHandlesOpenAiFixture() {
    val json = """
      {
        "object": "list",
        "data": [
          {"id": "gpt-realtime-2.1", "owned_by": "openai"},
          {"id": "gpt-4o-mini", "owned_by": "system"},
          {"id": "gpt-3.5-turbo", "owned_by": "openai"},
          {"id": "whisper-1", "owned_by": "openai-internal"},
          {"id": "text-embedding-3-large", "owned_by": "system"},
          {"id": "dall-e-3", "owned_by": "system"},
          {"id": "tts-1", "owned_by": "system"}
        ]
      }
    """.trimIndent()
    val models = ModelDiscoveryParser.parse(ProviderKind.OPENAI, json).associateBy { it.modelId }
    assertEquals(4, models.size)
    assertTrue(models["gpt-realtime-2.1"]!!.supportsRealtimeAudio)
    assertTrue(models["gpt-4o-mini"]!!.supportsVision)
    assertTrue(models["gpt-4o-mini"]!!.supportsChat)
    assertFalse(models["gpt-3.5-turbo"]!!.supportsVision)
    assertTrue(models["whisper-1"]!!.supportsSttWhisper)
    assertNull(models["text-embedding-3-large"])
    assertNull(models["dall-e-3"])
    assertNull(models["tts-1"])
  }

  @Test
  fun discoveryParserHandlesGeminiFixtureAndStripsModelsPrefix() {
    val json = """
      {
        "models": [
          {
            "name": "models/gemini-live-1",
            "displayName": "Gemini Live 1",
            "inputTokenLimit": 128000,
            "supportedGenerationMethods": ["bidiGenerateContent"]
          },
          {
            "name": "models/gemini-3.8-flash",
            "displayName": "Gemini 3.8 Flash",
            "inputTokenLimit": 1048576,
            "supportedGenerationMethods": ["generateContent", "countTokens"]
          },
          {
            "name": "models/text-embedding-004",
            "displayName": "Text Embedding 004",
            "supportedGenerationMethods": ["embedContent"]
          }
        ]
      }
    """.trimIndent()
    val models = ModelDiscoveryParser.parse(ProviderKind.GEMINI, json).associateBy { it.modelId }
    assertEquals(2, models.size)
    val live = models["gemini-live-1"]!!
    assertEquals("Gemini Live 1", live.displayName)
    assertEquals(128000, live.contextLength)
    assertTrue(live.supportsRealtimeAudio)
    assertTrue(live.supportsVision)
    assertFalse(live.supportsChat)

    val flash = models["gemini-3.8-flash"]!!
    assertTrue(flash.supportsChat)
    assertTrue(flash.supportsVision)
    assertFalse(flash.supportsRealtimeAudio)
    assertNull(models["text-embedding-004"])
  }

  @Test
  fun discoveryParserHandlesAnthropicFixture() {
    val json = """
      {
        "data": [
          {"type": "model", "id": "claude-sonnet-4-20250514", "display_name": "Claude Sonnet 4"},
          {"type": "model", "id": "claude-2.1", "display_name": "Claude 2.1"}
        ],
        "has_more": false
      }
    """.trimIndent()
    val models = ModelDiscoveryParser.parse(ProviderKind.ANTHROPIC, json).associateBy { it.modelId }
    assertEquals(2, models.size)
    assertEquals("Claude Sonnet 4", models["claude-sonnet-4-20250514"]!!.displayName)
    assertTrue(models["claude-sonnet-4-20250514"]!!.supportsVision)
    assertTrue(models["claude-sonnet-4-20250514"]!!.supportsChat)
    assertFalse(models["claude-2.1"]!!.supportsVision)
  }

  @Test
  fun discoveryParserHandlesOpenRouterArchitectureModalities() {
    val json = """
      {
        "data": [
          {
            "id": "anthropic/claude-sonnet-4",
            "name": "Anthropic: Claude Sonnet 4",
            "context_length": 200000,
            "architecture": {
              "modality": "text+image->text",
              "input_modalities": ["text", "image"],
              "output_modalities": ["text"]
            }
          },
          {
            "id": "qwen/qwen2.5-vl-72b",
            "name": "Qwen 2.5 VL 72B",
            "architecture": {
              "modality": "text+image->text"
            }
          },
          {
            "id": "deepseek/deepseek-r1",
            "name": "DeepSeek R1",
            "architecture": {
              "modality": "text->text",
              "input_modalities": ["text"],
              "output_modalities": ["text"]
            }
          },
          {
            "id": "black-forest-labs/flux-pro",
            "name": "Flux Pro",
            "architecture": {
              "input_modalities": ["text"],
              "output_modalities": ["image"]
            }
          }
        ]
      }
    """.trimIndent()
    val models = ModelDiscoveryParser.parse(ProviderKind.OPENROUTER, json).associateBy { it.modelId }
    assertEquals(3, models.size)
    assertTrue(models["anthropic/claude-sonnet-4"]!!.supportsVision)
    assertEquals(200000, models["anthropic/claude-sonnet-4"]!!.contextLength)
    assertTrue(models["qwen/qwen2.5-vl-72b"]!!.supportsVision)
    assertFalse(models["deepseek/deepseek-r1"]!!.supportsVision)
    assertNull(models["black-forest-labs/flux-pro"])
  }

  @Test
  fun discoveryParserHandlesGroqActiveFilterAndWhisper() {
    val json = """
      {
        "object": "list",
        "data": [
          {"id": "whisper-large-v3-turbo", "owned_by": "OpenAI", "active": true, "context_window": 448},
          {"id": "meta-llama/llama-4-scout-17b-16e-instruct", "owned_by": "Meta", "active": true, "context_window": 131072},
          {"id": "llama-3.3-70b-versatile", "owned_by": "Meta", "active": true, "context_window": 128000},
          {"id": "llama3-70b-deprecated", "owned_by": "Meta", "active": false}
        ]
      }
    """.trimIndent()
    val models = ModelDiscoveryParser.parse(ProviderKind.GROQ, json).associateBy { it.modelId }
    assertEquals(3, models.size)
    assertTrue(models["whisper-large-v3-turbo"]!!.supportsSttWhisper)
    assertFalse(models["whisper-large-v3-turbo"]!!.supportsChat)
    assertTrue(models["meta-llama/llama-4-scout-17b-16e-instruct"]!!.supportsVision)
    assertFalse(models["llama-3.3-70b-versatile"]!!.supportsVision)
    assertNull(models["llama3-70b-deprecated"])
  }

  @Test
  fun discoveryParserHandlesMistralCapabilities() {
    val json = """
      {
        "object": "list",
        "data": [
          {
            "id": "pixtral-large-latest",
            "name": "Pixtral Large",
            "max_context_length": 131072,
            "capabilities": {"completion_chat": true, "vision": true}
          },
          {
            "id": "mistral-small-latest",
            "name": "Mistral Small",
            "max_context_length": 32768,
            "capabilities": {"completion_chat": true, "vision": false}
          },
          {
            "id": "mistral-embed",
            "capabilities": {"completion_chat": false, "vision": false}
          }
        ]
      }
    """.trimIndent()
    val models = ModelDiscoveryParser.parse(ProviderKind.MISTRAL, json).associateBy { it.modelId }
    assertEquals(2, models.size)
    assertTrue(models["pixtral-large-latest"]!!.supportsVision)
    assertEquals(131072, models["pixtral-large-latest"]!!.contextLength)
    assertFalse(models["mistral-small-latest"]!!.supportsVision)
    assertNull(models["mistral-embed"])
  }

  @Test
  fun discoveryParserMergesLocalLanV1ModelsAndOllamaTags() {
    val v1ModelsJson = """
      {
        "object": "list",
        "data": [
          {"id": "llama3.2:3b", "owned_by": "library"},
          {"id": "nomic-embed-text:latest", "owned_by": "library"}
        ]
      }
    """.trimIndent()
    val ollamaTagsJson = """
      {
        "models": [
          {
            "name": "llama3.2:3b",
            "details": {"family": "llama", "families": ["llama"], "parameter_size": "3.2B", "quantization_level": "Q4_K_M"}
          },
          {
            "name": "gemma3:12b",
            "details": {"family": "gemma3", "families": ["gemma3", "clip"], "parameter_size": "12.2B", "quantization_level": "Q4_K_M"}
          }
        ]
      }
    """.trimIndent()

    // With assumeVisionForLan = false: only gemma3 (clip family) gets VISION
    val strictModels = ModelDiscoveryParser.parse(
      provider = ProviderKind.LOCAL_LAN,
      rawJson = v1ModelsJson,
      ollamaTagsJson = ollamaTagsJson,
      assumeVisionForLan = false,
    ).associateBy { it.modelId }
    assertEquals(2, strictModels.size)
    assertNull(strictModels["nomic-embed-text:latest"])
    assertFalse(strictModels["llama3.2:3b"]!!.supportsVision)
    assertEquals("3.2B", strictModels["llama3.2:3b"]!!.parameterSize)
    assertTrue(strictModels["gemma3:12b"]!!.supportsVision)
    assertEquals("12.2B", strictModels["gemma3:12b"]!!.parameterSize)

    // With assumeVisionForLan = true: both chat models are selectable for vision testing
    val permissiveModels = ModelDiscoveryParser.parse(
      provider = ProviderKind.LOCAL_LAN,
      rawJson = v1ModelsJson,
      ollamaTagsJson = ollamaTagsJson,
      assumeVisionForLan = true,
    ).associateBy { it.modelId }
    assertTrue(permissiveModels["llama3.2:3b"]!!.supportsVision)
    assertTrue(permissiveModels["gemma3:12b"]!!.supportsVision)

    // Pure Ollama /api/tags fallback without /v1/models
    val tagsOnly = ModelDiscoveryParser.parse(ProviderKind.LOCAL_LAN, ollamaTagsJson, assumeVisionForLan = false)
    assertEquals(2, tagsOnly.size)
  }

  @Test
  fun payloadBuildersEncodeTextAndBase64JpegVisionForAnthropicOpenAiAndGemini() {
    val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x11, 0x22)
    val expectedB64 = Base64.getEncoder().encodeToString(fakeJpeg)

    // Anthropic vision payload
    val anthropicVis = ProviderRegistryClient.buildAnthropicPayload(
      modelId = "claude-sonnet-4-20250514",
      systemPrompt = "Du bist Microduck.",
      userText = "Was siehst du?",
      imageJpegBytes = fakeJpeg,
      maxOutputTokens = 160,
    )
    assertEquals("claude-sonnet-4-20250514", anthropicVis.getString("model"))
    assertEquals(160, anthropicVis.getInt("max_tokens"))
    assertEquals("Du bist Microduck.", anthropicVis.getString("system"))
    val antContent = anthropicVis.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
    assertEquals("image", antContent.getJSONObject(0).getString("type"))
    assertEquals("base64", antContent.getJSONObject(0).getJSONObject("source").getString("type"))
    assertEquals("image/jpeg", antContent.getJSONObject(0).getJSONObject("source").getString("media_type"))
    assertEquals(expectedB64, antContent.getJSONObject(0).getJSONObject("source").getString("data"))
    assertEquals("Was siehst du?", antContent.getJSONObject(1).getString("text"))

    // OpenAI vision payload (uses max_completion_tokens)
    val openAiVis = ProviderRegistryClient.buildOpenAiCompatPayload(
      provider = ProviderKind.OPENAI,
      modelId = "gpt-6.1-terra",
      systemPrompt = "Sys",
      userText = "Beschreibe das Bild",
      imageJpegBytes = fakeJpeg,
      maxOutputTokens = 200,
    )
    assertEquals(200, openAiVis.getInt("max_completion_tokens"))
    assertFalse(openAiVis.has("max_tokens"))
    val oaiContent = openAiVis.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
    assertEquals("text", oaiContent.getJSONObject(0).getString("type"))
    assertEquals("image_url", oaiContent.getJSONObject(1).getString("type"))
    assertEquals(
      "data:image/jpeg;base64,$expectedB64",
      oaiContent.getJSONObject(1).getJSONObject("image_url").getString("url"),
    )

    // OpenRouter / Groq / Mistral / Local LAN uses max_tokens
    val lanText = ProviderRegistryClient.buildOpenAiCompatPayload(
      provider = ProviderKind.LOCAL_LAN,
      modelId = "gemma3:12b",
      systemPrompt = "Sys",
      userText = "Hallo",
      imageJpegBytes = null,
      maxOutputTokens = 150,
    )
    assertEquals(150, lanText.getInt("max_tokens"))
    assertFalse(lanText.has("max_completion_tokens"))
    assertEquals("Hallo", lanText.getJSONArray("messages").getJSONObject(1).getString("content"))

    // Gemini vision payload
    val geminiVis = ProviderRegistryClient.buildGeminiPayload(
      systemPrompt = "Du bist Microduck.",
      userText = "Welche Farbe hat die Tasse?",
      imageJpegBytes = fakeJpeg,
      maxOutputTokens = 180,
    )
    val gemParts = geminiVis.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
    assertEquals("image/jpeg", gemParts.getJSONObject(0).getJSONObject("inline_data").getString("mime_type"))
    assertEquals(expectedB64, gemParts.getJSONObject(0).getJSONObject("inline_data").getString("data"))
    assertEquals("Welche Farbe hat die Tasse?", gemParts.getJSONObject(1).getString("text"))

    // Reply parsers
    assertEquals(
      "Ich sehe eine blaue Tasse.",
      ProviderRegistryClient.parseAnthropicReply("""{"content":[{"type":"text","text":"Ich sehe eine blaue Tasse."}]}"""),
    )
    assertEquals(
      "Quak!",
      ProviderRegistryClient.parseOpenAiCompatReply("""{"choices":[{"message":{"content":"Quak!"}}]}"""),
    )
    assertEquals(
      "Hallo!",
      ProviderRegistryClient.parseGeminiReply("""{"candidates":[{"content":{"parts":[{"text":"Hallo!"}]}}]}"""),
    )
  }

  @Test
  fun germanErrorMappingCoversHttpCodesExceptionsAndOfflineGuard() = runTest {
    assertTrue(ProviderRegistryClient.mapHttpErrorDe(ProviderKind.OPENAI, 401, """{"error":{"message":"bad key"}}""").contains("HTTP 401"))
    assertTrue(ProviderRegistryClient.mapHttpErrorDe(ProviderKind.ANTHROPIC, 403).contains("HTTP 403"))
    assertTrue(ProviderRegistryClient.mapHttpErrorDe(ProviderKind.GEMINI, 404).contains("HTTP 404"))
    assertTrue(ProviderRegistryClient.mapHttpErrorDe(ProviderKind.GROQ, 429).contains("HTTP 429"))
    assertTrue(ProviderRegistryClient.mapHttpErrorDe(ProviderKind.MISTRAL, 503).contains("HTTP 503"))

    assertTrue(ProviderRegistryClient.mapExceptionErrorDe(ProviderKind.LOCAL_LAN, SocketTimeoutException("timeout")).contains("Timeout"))
    assertTrue(ProviderRegistryClient.mapExceptionErrorDe(ProviderKind.OPENAI, UnknownHostException("api.openai.com")).contains("DNS"))
    assertTrue(ProviderRegistryClient.mapExceptionErrorDe(ProviderKind.LOCAL_LAN, ConnectException("ECONNREFUSED")).contains("abgelehnt"))
    assertTrue(ProviderRegistryClient.mapExceptionErrorDe(ProviderKind.LOCAL_LAN, SocketException("EACCES (Permission denied)")).contains("EACCES"))
    assertTrue(ProviderRegistryClient.mapExceptionErrorDe(ProviderKind.OPENROUTER, SSLHandshakeException("cert")).contains("TLS/SSL"))

    // Offline guard blocks cloud calls without ever hitting network
    val offlineTest = ProviderRegistryClient.testConnectionAndFetchModels(
      config = ProviderConfig(ProviderKind.ANTHROPIC),
      apiKey = "sk-ant-test",
      allowCloud = false,
    )
    assertFalse(offlineTest.ok)
    assertTrue(offlineTest.messageDe.contains("Offline-Schutz"))

    val offlineInvoke = ProviderRegistryClient.invoke(
      config = ProviderConfig(ProviderKind.OPENAI),
      target = ModelSelectionRef(ProviderKind.OPENAI, "gpt-6.1-terra"),
      apiKey = "sk-test",
      allowCloud = false,
      systemPrompt = "Sys",
      userText = "Hi",
    )
    assertFalse(offlineInvoke.ok)
    assertTrue(offlineInvoke.reply.contains("Offline-Schutz"))

    // On-device LOCAL discovery lists cached LiteRT models offline
    val localRes = ProviderRegistryClient.testConnectionAndFetchModels(
      config = ProviderConfig(ProviderKind.LOCAL),
      apiKey = null,
      allowCloud = false,
      cachedLocalModels = listOf(
        CachedLiteRtModel(File("gemma-4-e4b-it.litertlm"), "gemma-4-e4b-it.litertlm", 3650L),
      ),
    )
    assertTrue(localRes.ok)
    assertEquals(1, localRes.models.size)
    assertTrue(localRes.models.first().supportsVision)
    assertTrue(localRes.models.first().isCachedLocal)
  }

  @Test
  fun modalityRoutingConfigPreservesSplitSlotsAndRoundTripsCleanly() {
    val splitConfig = ModalityRoutingConfig(
      voiceLiveModel = ModelSelectionRef(ProviderKind.GEMINI, "gemini-live-1", "Gemini Live 1"),
      chatModel = ModelSelectionRef(ProviderKind.ANTHROPIC, "claude-sonnet-4-20250514", "Claude Sonnet 4"),
      visionModel = ModelSelectionRef(ProviderKind.LOCAL_LAN, "gemma3:12b", "Gemma 3 12B (LAN)"),
      useRealtimeVoiceWhenAvailable = true,
      liveVisionBridge = LiveVisionBridgeMode.EXTERNAL_VISION_SLOT,
      sttTts = SttTtsProfile(
        sttEngine = SttEngineKind.GROQ_WHISPER,
        sttModelId = "whisper-large-v3-turbo",
        ttsVoiceName = "de-de-x-deb-local",
        languageTag = "de-DE",
        preferOfflineTts = true,
      ),
    )

    // Verify independent split slots
    assertEquals(ProviderKind.GEMINI, splitConfig.voiceLiveModel?.provider)
    assertEquals(ProviderKind.ANTHROPIC, splitConfig.chatModel.provider)
    assertEquals(ProviderKind.LOCAL_LAN, splitConfig.visionModel.provider)
    assertEquals(SttEngineKind.GROQ_WHISPER, splitConfig.sttTts.sttEngine)
    assertTrue(splitConfig.usesAnyCloud)

    // JSON round-trip
    val encoded = ProviderPrefsCodec.encodeRoutingConfig(splitConfig)
    val decoded = ProviderPrefsCodec.decodeRoutingConfig(encoded)
    assertEquals(splitConfig, decoded)

    // Pure offline routing reports usesAnyCloud == false
    val offlineConfig = ModalityRoutingConfig(
      voiceLiveModel = null,
      chatModel = ModelSelectionRef(ProviderKind.LOCAL, "gemma-4-e4b-it"),
      visionModel = ModelSelectionRef(ProviderKind.LOCAL_LAN, "gemma3:12b"),
      useRealtimeVoiceWhenAvailable = false,
      sttTts = SttTtsProfile(sttEngine = SttEngineKind.ANDROID_OFFLINE),
    )
    assertFalse(offlineConfig.usesAnyCloud)

    // Provider configs & cached models round-trip
    val cfgMap = ProviderConfig.defaultsMap().toMutableMap()
    cfgMap[ProviderKind.LOCAL_LAN] = ProviderConfig(
      provider = ProviderKind.LOCAL_LAN,
      baseUrl = "http://192.168.178.50:11434/v1",
      enabled = true,
      localFlavor = LocalServerFlavor.OLLAMA,
      assumeVisionForLan = false,
      lastTestedAtMs = 123456L,
      lastTestOk = true,
      lastTestMessage = "OK",
    )
    val decodedCfgs = ProviderPrefsCodec.decodeProviderConfigs(ProviderPrefsCodec.encodeProviderConfigs(cfgMap))
    assertEquals(8, decodedCfgs.size)
    assertEquals("http://192.168.178.50:11434/v1", decodedCfgs[ProviderKind.LOCAL_LAN]?.baseUrl)
    assertEquals(LocalServerFlavor.OLLAMA, decodedCfgs[ProviderKind.LOCAL_LAN]?.localFlavor)
    assertFalse(decodedCfgs[ProviderKind.LOCAL_LAN]!!.assumeVisionForLan)
    assertEquals(true, decodedCfgs[ProviderKind.LOCAL_LAN]?.lastTestOk)

    val modelCache = mapOf(
      ProviderKind.ANTHROPIC to listOf(
        DiscoveredModel(
          provider = ProviderKind.ANTHROPIC,
          modelId = "claude-sonnet-4-20250514",
          displayName = "Claude Sonnet 4",
          capabilities = setOf(ModelCapability.CHAT, ModelCapability.VISION),
          contextLength = 200000,
        ),
      ),
    )
    val decodedCache = ProviderPrefsCodec.decodeCachedModels(ProviderPrefsCodec.encodeCachedModels(modelCache))
    assertNotNull(decodedCache[ProviderKind.ANTHROPIC])
    assertEquals(modelCache[ProviderKind.ANTHROPIC], decodedCache[ProviderKind.ANTHROPIC])
  }

  @Test
  fun liveProtocolCodecIncludesRobotToolsContextCompressionAndParsesGeminiAndOpenAiGaToolCalls() {
    // 1. Gemini setup maps incompatible duplex model safely to gemini-live-1, includes slidingWindow compression & robot tools
    val setupJson = org.json.JSONObject(
      LiveProtocolCodec.buildGeminiSetup("gemini-live-duplex-1", "Du bist Microduck."),
    ).getJSONObject("setup")
    assertEquals("models/gemini-live-1", setupJson.getString("model"))
    assertTrue(setupJson.has("contextWindowCompression"))
    assertTrue(setupJson.getJSONObject("contextWindowCompression").has("slidingWindow"))
    val decls = setupJson.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
    val declNames = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }.toSet()
    assertTrue("duck_move" in declNames)
    assertTrue("duck_posture" in declNames)
    assertTrue("duck_head" in declNames)
    assertTrue("duck_recognize_person" in declNames)
    assertTrue("duck_search_and_go" in declNames)

    // 2. Gemini toolCall parsing & toolResponse framing
    val gemCallEv = LiveProtocolCodec.parseServerJson(
      LiveProvider.GEMINI_LIVE,
      """{"toolCall":{"functionCalls":[{"id":"fc-42","name":"duck_move","args":{"direction":"forward","steps":3}}]}}""",
      decodeBase64 = { ByteArray(0) },
    )
    assertEquals(1, gemCallEv.toolCalls.size)
    assertEquals("fc-42", gemCallEv.toolCalls[0].id)
    assertEquals("duck_move", gemCallEv.toolCalls[0].name)
    assertEquals("forward", gemCallEv.toolCalls[0].args.getString("direction"))
    assertEquals(3, gemCallEv.toolCalls[0].args.getInt("steps"))

    val gemResp = org.json.JSONObject(LiveProtocolCodec.buildGeminiToolResponse("fc-42", "duck_move", "Gelaufen!", true))
    val fr = gemResp.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
    assertEquals("fc-42", fr.getString("id"))
    assertEquals("duck_move", fr.getString("name"))
    assertTrue(fr.getJSONObject("response").getBoolean("ok"))

    // 3. OpenAI GA output_audio.delta & function_call_arguments.done parsing
    val oaiAudio = LiveProtocolCodec.parseServerJson(
      LiveProvider.OPENAI_REALTIME,
      """{"type":"response.output_audio.delta","delta":"AAAA"}""",
      decodeBase64 = { byteArrayOf(1, 2, 3, 4, 5, 6) },
    )
    assertEquals(6, oaiAudio.pcm24k?.size)

    val oaiCall = LiveProtocolCodec.parseServerJson(
      LiveProvider.OPENAI_REALTIME,
      """{"type":"response.function_call_arguments.done","call_id":"oai-7","name":"duck_recognize_person","arguments":"{}"}""",
      decodeBase64 = { ByteArray(0) },
    )
    assertEquals(1, oaiCall.toolCalls.size)
    assertEquals("oai-7", oaiCall.toolCalls[0].id)
    assertEquals("duck_recognize_person", oaiCall.toolCalls[0].name)
  }
}
