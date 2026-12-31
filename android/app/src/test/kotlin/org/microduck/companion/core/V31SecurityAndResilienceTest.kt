/*
 * Copyright 2026 Microduck Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.microduck.companion.core

import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

class V31SecurityAndResilienceTest {

  private class FakeRpc(
    override var isConnected: Boolean = true,
    private val handler: (String, JSONObject?) -> Result<JSONObject>,
  ) : RobotRpcClient {
    val calls = mutableListOf<Pair<String, JSONObject?>>()

    override suspend fun call(
      method: String,
      params: JSONObject?,
      timeoutMs: Long,
    ): Result<JSONObject> {
      calls.add(method to params)
      if (!isConnected) return Result.failure(IOException("disconnected"))
      return handler(method, params)
    }
  }

  private fun sampleCompatibleSkill(name: String): SkillCatalogItem {
    val manifest = PolicyManifestParser.parseManifestJson(
      """
      {
        "schema_version": 2,
        "name": "$name",
        "robot": {"model": "microduck", "model_api": 1},
        "io": {"obs_dim": 61, "action_dim": 14},
        "entry_pose": "standing",
        "kind": "episodic",
        "onnx": "policy.onnx"
      }
      """.trimIndent(),
      listOf("manifest.json", "policy.onnx"),
    )!!
    return SkillCatalogItem(
      repoId = "pollen-robotics/microduck-$name",
      name = name,
      author = "pollen-robotics",
      descriptionDe = "Test skill $name",
      category = "Trick",
      sha = "deadbeef",
      downloads = 10,
      likes = 5,
      lastModified = "2026-04-01T00:00:00Z",
      license = "apache-2.0",
      previewUrl = null,
      onnxFilename = "policy.onnx",
      onnxSizeBytes = 1024L,
      onnxSha256 = null,
      manifest = manifest,
      origin = SkillOrigin.OFFICIAL,
      compatStatus = SkillCompatStatus.COMPATIBLE,
      compatReasonDe = "OK",
      hwVerification = HardwareVerification.TESTED_ON_HARDWARE,
      hasForbiddenFiles = false,
    )
  }

  // ===============================================================================================
  // 1. P0.5: ControlPriorityArbiter expires stale MANUAL_USER after manualHoldUntilMs
  // ===============================================================================================

  @Test
  fun controlPriorityArbiterExpiresStaleManualUserWithoutPermanentLockout() {
    val arbiter = ControlPriorityArbiter(manualPreemptHoldMs = 2_500L)

    // User touches joystick (claim without explicit release)
    assertTrue(arbiter.claim(ControlPriority.MANUAL_USER, nowMs = 10_000L))
    // During hold window, lower-priority sources remain blocked
    assertFalse(arbiter.canAct(ControlPriority.EXPLICIT_SKILL, nowMs = 12_499L))
    assertFalse(arbiter.canAct(ControlPriority.ATTENTION_TRACKING, nowMs = 12_499L))
    assertEquals(ControlPriority.MANUAL_USER, arbiter.snapshot().activeSource)

    // Once nowMs >= manualHoldUntilMs (12_500L), stale MANUAL_USER auto-expires!
    assertTrue(arbiter.canAct(ControlPriority.ATTENTION_TRACKING, nowMs = 12_500L))
    assertNull(arbiter.snapshot().activeSource)
    assertTrue(arbiter.claim(ControlPriority.EXPLICIT_SKILL, nowMs = 12_500L))
    assertEquals(ControlPriority.EXPLICIT_SKILL, arbiter.snapshot().activeSource)
  }

  // ===============================================================================================
  // 2. P1.8: ParsedSetupCode.toString() redacts PSK and canonicalCode
  // ===============================================================================================

  @Test
  fun parsedSetupCodeToStringRedactsPskAndCanonicalCode() {
    val secretHex = "ab".repeat(32)
    val parsed = PollenSetupCodeParser.parse("md1:duck-77aa:$secretHex")!!
    val rendered = parsed.toString()

    assertTrue("Should still identify robotId", rendered.contains("duck-77aa"))
    assertFalse("Must NEVER leak raw hex PSK", rendered.contains(secretHex))
    assertFalse("Must NEVER leak canonical setup code", rendered.contains("md1:duck-77aa:$secretHex"))
    assertTrue("Must mark redacted fields", rendered.contains("[REDACTED]"))
  }

  // ===============================================================================================
  // 3. SafetyParser.isNegatedOrQuestion()
  // ===============================================================================================

  @Test
  fun safetyParserIsNegatedOrQuestionBlocksNegationsAndQuestions() {
    assertTrue(SafetyParser.isNegatedOrQuestion("Geh bitte nicht vorwärts!"))
    assertTrue(SafetyParser.isNegatedOrQuestion("Was ist ein Laser?"))
    assertTrue(SafetyParser.isNegatedOrQuestion("Setz dich niemals hin"))
    assertTrue(SafetyParser.isNegatedOrQuestion("Was bedeutet Sitz?"))
    assertTrue(SafetyParser.isNegatedOrQuestion("Don't move forward"))

    assertFalse(SafetyParser.isNegatedOrQuestion("Geh bitte vorwärts!"))
    assertFalse(SafetyParser.isNegatedOrQuestion("Sitz"))
    assertFalse(SafetyParser.isNegatedOrQuestion("Sag nein"))

    // Verify parse() still matches "Sag nein" -> SHAKE_NO and blocks negated sentences
    assertEquals(Intent.SHAKE_NO, SafetyParser.parse("Sag nein").intent)
    assertEquals(Intent.NONE, SafetyParser.parse("Geh bitte nicht vorwärts!").intent)
    assertEquals(Intent.NONE, SafetyParser.parse("Was ist ein Laser?").intent)
  }

  // ===============================================================================================
  // 4. ProviderEndpointGuard SSRF & LOCAL_LAN HTTPS restriction
  // ===============================================================================================

  @Test
  fun providerEndpointGuardBlocksLinkLocalSsrfAndPublicHttpsForLocalLan() {
    // Cloud metadata SSRF blocked for BOTH LOCAL_LAN and cloud providers
    assertFalse(ProviderEndpointGuard.validate(ProviderKind.LOCAL_LAN, "http://169.254.169.254/latest/meta-data").first)
    assertFalse(ProviderEndpointGuard.validate(ProviderKind.LOCAL_LAN, "https://169.254.169.254/v1").first)
    assertFalse(ProviderEndpointGuard.validate(ProviderKind.OPENAI, "https://169.254.169.254/v1").first)
    assertFalse(ProviderEndpointGuard.validate(ProviderKind.LOCAL_LAN, "http://[fe80::1]:11434/v1").first)
    assertFalse(ProviderEndpointGuard.validate(ProviderKind.LOCAL_LAN, "https://[fe80::1234]:11434/v1").first)
    assertFalse(ProviderEndpointGuard.validate(ProviderKind.GEMINI, "https://[fe80::1]/v1").first)

    // Public hosts blocked for LOCAL_LAN even over HTTPS/WSS
    assertFalse(ProviderEndpointGuard.validate(ProviderKind.LOCAL_LAN, "https://evil.example/v1").first)
    assertFalse(ProviderEndpointGuard.validate(ProviderKind.LOCAL_LAN, "wss://evil.example/ws").first)

    // Private RFC-1918, loopback, and *.local allowed for LOCAL_LAN (both HTTP and HTTPS)
    assertTrue(ProviderEndpointGuard.validate(ProviderKind.LOCAL_LAN, "http://192.168.1.50:11434/v1").first)
    assertTrue(ProviderEndpointGuard.validate(ProviderKind.LOCAL_LAN, "https://192.168.1.50:11434/v1").first)
    assertTrue(ProviderEndpointGuard.validate(ProviderKind.LOCAL_LAN, "https://ollama.local/v1").first)
    assertTrue(ProviderEndpointGuard.validate(ProviderKind.LOCAL_LAN, "http://127.0.0.1:11434/v1").first)
  }

  // ===============================================================================================
  // 5. P1.4: RobotSettingsRepository rejects accepted=false & builds `sudo robotctl configure`
  // ===============================================================================================

  @Test
  fun robotSettingsRepositoryRejectsAcceptedFalseAndUsesSudoRobotctlConfigure() = runTest {
    val repo = RobotSettingsRepository(InMemoryKeyValueStore())
    val rejectingRpc = FakeRpc(isConnected = true) { method, _ ->
      when (method) {
        "robot.setVolume" -> Result.success(
          JSONObject().put("accepted", false).put("reason", "volume locked by hardware switch")
        )
        else -> Result.success(JSONObject())
      }
    }

    val entry = repo.applySetting("duck1", "robot.volume", "90", rejectingRpc)
    assertEquals(SettingSaveState.FAILED, entry.saveState)
    assertNotNull(entry.errorMessageDe)
    assertTrue(entry.errorMessageDe!!.contains("volume locked by hardware switch"))
    // Default value must remain untouched
    assertEquals("80", repo.getValue("duck1", "robot.volume"))

    // Verify unified Pollen syntax: `sudo robotctl configure <key> <value>`
    val cmd = repo.buildRobotctlCommand("follow.enabled", "true")
    assertEquals("sudo robotctl configure follow.enabled true", cmd)

    val restartCmd = repo.buildRobotctlCommand("media.quality", "720p30")
    assertEquals("sudo robotctl configure media.quality 720p30 && sudo systemctl restart mediad", restartCmd)
  }

  // ===============================================================================================
  // 6. P1.4: SkillRegistryStore rollback + exact JSON array verification ("bow" vs "rainbow")
  // ===============================================================================================

  @Test
  fun skillRegistryInstallRollsBackOnFailureAndRejectsSubstringFalsePositive() = runTest {
    val store = SkillRegistryStore(InMemoryKeyValueStore())
    val bowItem = sampleCompatibleSkill("bow")

    // Case A: robot.skills only contains "rainbow" — must NOT match "bow" as substring, and MUST roll back!
    val substringRpc = FakeRpc(isConnected = true) { method, _ ->
      when (method) {
        "policy.fetch" -> Result.success(JSONObject().put("accepted", true))
        "robot.setSkill" -> Result.success(JSONObject().put("accepted", true))
        "robot.skills" -> Result.success(JSONObject().put("installed", JSONArray(listOf("rainbow"))))
        "robot.removeSkill" -> Result.success(JSONObject().put("ok", true))
        else -> Result.success(JSONObject())
      }
    }
    val subRes = store.installFromHub("duck1", bowItem, substringRpc, robotModelApi = 3, communityAllowed = true)
    assertTrue("Substring 'rainbow' must NOT satisfy 'bow'", subRes.isFailure)
    assertTrue(
      "Must roll back via robot.removeSkill on verification failure",
      substringRpc.calls.any { it.first == "robot.removeSkill" && it.second?.optString("name") == "bow" },
    )
    assertTrue(store.listInstalled("duck1").isEmpty())

    // Case B: robot.setSkill returns accepted=false -> must roll back via robot.removeSkill
    val setFailRpc = FakeRpc(isConnected = true) { method, _ ->
      when (method) {
        "policy.fetch" -> Result.success(JSONObject().put("accepted", true))
        "robot.setSkill" -> Result.success(JSONObject().put("accepted", false).put("reason", "policy invalid"))
        "robot.removeSkill" -> Result.success(JSONObject().put("ok", true))
        else -> Result.success(JSONObject())
      }
    }
    val failRes = store.installFromHub("duck1", bowItem, setFailRpc, robotModelApi = 3, communityAllowed = true)
    assertTrue(failRes.isFailure)
    assertTrue(failRes.exceptionOrNull()!!.message!!.contains("policy invalid"))
    assertTrue(setFailRpc.calls.any { it.first == "robot.removeSkill" && it.second?.optString("name") == "bow" })

    // Case C: executeSkill and bindButton reject accepted=false
    val arbiter = ControlPriorityArbiter()
    val rejectDoRpc = FakeRpc(isConnected = true) { _, _ ->
      Result.success(JSONObject().put("accepted", false).put("reason", "robot busy"))
    }
    val execRes = store.executeSkill(
      duckId = "duck1",
      item = bowItem,
      rpc = rejectDoRpc,
      posture = Posture.STANDING,
      mode = "walk",
      busy = false,
      movementAllowed = true,
      arbiter = arbiter,
    )
    assertTrue(execRes.isFailure)
    assertTrue(execRes.exceptionOrNull()!!.message!!.contains("robot busy"))

    val padMgr = ControllerConfigManager(InMemoryKeyValueStore())
    val bindRes = padMgr.bindButton(rejectDoRpc, "x", "excited")
    assertTrue(bindRes.isFailure)
    assertTrue(bindRes.exceptionOrNull()!!.message!!.contains("robot busy"))
  }

  // ===============================================================================================
  // 7. P0.7 & P2.4: Bounded metadata reader & WAV Long chunk offset safety
  // ===============================================================================================

  @Test
  fun boundedReaderCapsStreamAndWavParserHandlesLargeUnsignedChunkWithoutOverflow() {
    val exact = ByteArray(100) { 0x41 }
    val ok = HuggingFaceSkillCatalog.readBoundedBytes(ByteArrayInputStream(exact), 100L)
    assertNotNull(ok)
    assertEquals(100, ok!!.size)

    val tooBig = ByteArray(101) { 0x41 }
    val rejected = HuggingFaceSkillCatalog.readBoundedBytes(ByteArrayInputStream(tooBig), 100L)
    assertNull(rejected)

    // Crafted WAV with 0x7FFF_FFF8 chunk size in an unknown chunk (would overflow 32-bit Int pos += chunkSize)
    val crafted = ByteBuffer.allocate(52).order(ByteOrder.LITTLE_ENDIAN).apply {
      put("RIFF".toByteArray())
      putInt(44)
      put("WAVE".toByteArray())
      put("fmt ".toByteArray())
      putInt(16)
      putShort(1); putShort(1); putInt(48000); putInt(96000); putShort(2); putShort(16)
      put("JUNK".toByteArray())
      putInt(0x7FFF_FFF8) // Would overflow signed 32-bit Int!
    }.array()
    val (rate, pcm) = DuckNoiseAudioClient.parseWavPcm(crafted)
    assertEquals(48000, rate)
    assertTrue(pcm.size <= crafted.size)
  }

  // ===============================================================================================
  // 8. ConnectionBackoff exponential growth (1s..30s) & reset
  // ===============================================================================================

  @Test
  fun connectionBackoffGrowsExponentiallyCapsAt30sAndResetsCleanly() {
    val backoff = ConnectionBackoff(initialDelayMs = 1_000L, maxDelayMs = 30_000L)
    assertEquals(0, backoff.attemptCount())
    assertEquals(1_000L, backoff.nextDelayMs())
    assertEquals(2_000L, backoff.nextDelayMs())
    assertEquals(4_000L, backoff.nextDelayMs())
    assertEquals(8_000L, backoff.nextDelayMs())
    assertEquals(16_000L, backoff.nextDelayMs())
    assertEquals(30_000L, backoff.nextDelayMs())
    assertEquals(30_000L, backoff.nextDelayMs())
    assertEquals(7, backoff.attemptCount())

    backoff.reset()
    assertEquals(0, backoff.attemptCount())
    assertEquals(1_000L, backoff.nextDelayMs())
  }

  // ===============================================================================================
  // 9. I18n: 5 languages (de, en, fr, es, zh), placeholders, fallback chain, locale detection, help JSON
  // ===============================================================================================

  @Test
  fun i18nResolvesAllFiveLanguagesInterpolatesPlaceholdersAndFallsBackGracefully() {
    val helpJson = """
      {
        "chapters": [
          {
            "id": "getting_started",
            "title": {"de": "Erste Schritte", "en": "Getting Started", "fr": "Premiers pas", "es": "Primeros pasos", "zh": "快速开始"},
            "summary": {"de": "Ente verbinden", "en": "Connect your duck"},
            "steps": {"de": ["Einschalten", "Verbinden"], "en": ["Power on", "Connect"]}
          }
        ],
        "troubleshooting": [
          {
            "id": "no_wifi",
            "icon": "wifi_off",
            "quick_action": "open_pairing",
            "symptom": {"de": "Keine WLAN-Verbindung", "en": "No Wi-Fi connection"},
            "causes": {"de": "Anderes WLAN", "en": "Different Wi-Fi"},
            "fixes": {"de": ["WLAN prüfen", "LAN scannen"], "en": ["Check Wi-Fi", "Scan LAN"]}
          }
        ]
      }
    """.trimIndent()

    val i18n = I18n.fromJsonMap(
      jsonByLangCode = mapOf(
        "de" to """{"greeting": "Hallo {name}!", "only_de": "Nur Deutsch", "nested": {"btn": "Starten"}}""",
        "en" to """{"greeting": "Hello {name}!", "only_en": "English Fallback", "nested": {"btn": "Start"}}""",
        "fr" to """{"greeting": "Bonjour {name} !"}""",
        "es" to """{"greeting": "¡Hola {name}!"}""",
        "zh" to """{"greeting": "你好，{name}！"}""",
      ),
      initialLanguage = SupportedLanguage.DE,
      helpJson = helpJson,
    )

    // All 5 languages with placeholder interpolation
    assertEquals("Hallo Alex!", i18n.tFor(SupportedLanguage.DE, "greeting", "name" to "Alex"))
    assertEquals("Hello Alex!", i18n.tFor(SupportedLanguage.EN, "greeting", "name" to "Alex"))
    assertEquals("Bonjour Alex !", i18n.tFor(SupportedLanguage.FR, "greeting", "name" to "Alex"))
    assertEquals("¡Hola Alex!", i18n.tFor(SupportedLanguage.ES, "greeting", "name" to "Alex"))
    assertEquals("你好，Alex！", i18n.tFor(SupportedLanguage.ZH, "greeting", "name" to "Alex"))

    // Nested JSON flattening
    assertEquals("Starten", i18n.tFor(SupportedLanguage.DE, "nested.btn"))
    assertEquals("Start", i18n.tFor(SupportedLanguage.EN, "nested.btn"))

    // Fallback chain: requested (FR) -> EN -> DE -> built-in default -> raw key
    i18n.setLanguage(SupportedLanguage.FR)
    assertEquals("English Fallback", i18n.t("only_en"))
    assertEquals("Nur Deutsch", i18n.t("only_de"))
    assertEquals("Paramètres", i18n.t("nav.settings")) // built-in FR default
    assertEquals("completely.unknown.key", i18n.t("completely.unknown.key"))

    // Locale auto-detection
    assertEquals(SupportedLanguage.DE, detectDefaultLanguage(Locale.GERMANY))
    assertEquals(SupportedLanguage.EN, detectDefaultLanguage(Locale.US))
    assertEquals(SupportedLanguage.FR, detectDefaultLanguage(Locale.FRANCE))
    assertEquals(SupportedLanguage.ES, detectDefaultLanguage(Locale.forLanguageTag("es-ES")))
    assertEquals(SupportedLanguage.ZH, detectDefaultLanguage(Locale.SIMPLIFIED_CHINESE))
    assertEquals(SupportedLanguage.EN, detectDefaultLanguage(Locale.JAPANESE)) // unsupported -> EN

    // Help & troubleshooting parsing
    val chaptersDe = i18n.helpChapters(SupportedLanguage.DE)
    assertEquals(1, chaptersDe.size)
    assertEquals("Erste Schritte", chaptersDe[0].title)
    assertEquals(listOf("Einschalten", "Verbinden"), chaptersDe[0].steps)

    val chaptersZh = i18n.helpChapters(SupportedLanguage.ZH)
    assertEquals("快速开始", chaptersZh[0].title)
    assertEquals("Connect your duck", chaptersZh[0].summary) // fallback to EN

    val issuesEn = i18n.troubleshootItems(SupportedLanguage.EN)
    assertEquals(1, issuesEn.size)
    assertEquals("No Wi-Fi connection", issuesEn[0].symptom)
    assertEquals("Different Wi-Fi", issuesEn[0].cause)
    assertEquals(listOf("Check Wi-Fi", "Scan LAN"), issuesEn[0].steps)
    assertEquals("open_pairing", issuesEn[0].quickAction)
  }
}
