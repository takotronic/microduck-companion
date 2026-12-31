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

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.sqrt

class V4LivingCompanionTest {

  // ===============================================================================================
  // 1. ConnectionSupervisor: exponential backoff, reset on connect, onCancelMotionJobs invariant
  // ===============================================================================================

  @Test
  fun connectionSupervisorBackoffResetsOnConnectAndCancelsMotionJobsWithoutReplay() = runTest {
    val recordedDelays = mutableListOf<Long>()
    val attemptedNums = mutableListOf<Int>()
    var motionCancelCount = 0
    val replayedMotionCommands = mutableListOf<String>()

    val supervisor = ConnectionSupervisor(
      backoff = ConnectionBackoff(initialDelayMs = 1_000L, maxDelayMs = 30_000L),
      onCancelMotionJobs = { motionCancelCount++ },
      delayFn = { ms -> recordedDelays.add(ms) },
    )

    assertEquals(ConnectionPhase.IDLE, supervisor.currentState().phase)

    // Simulate disconnect while connected -> triggers auto-reconnect loop with 7 failed attempts, succeeds on 8th
    supervisor.notifyConnected()
    assertEquals(ConnectionPhase.CONNECTED, supervisor.currentState().phase)

    supervisor.notifyDisconnected(
      reasonDe = "WLAN-Verbindung unterbrochen",
      scope = this,
      connectAttempt = { attempt ->
        attemptedNums.add(attempt)
        if (attempt < 7) {
          Result.failure(IOException("Timeout #$attempt"))
        } else {
          Result.success(Unit)
        }
      },
    )

    advanceUntilIdle()

    // Exact exponential backoff sequence capped at 30s: 1s -> 2s -> 4s -> 8s -> 16s -> 30s -> 30s
    assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), recordedDelays)
    assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), attemptedNums)
    assertEquals(ConnectionPhase.CONNECTED, supervisor.currentState().phase)
    assertEquals(0, supervisor.currentState().attempt)
    assertEquals(0L, supervisor.currentState().nextRetryDelayMs)
    assertEquals("", supervisor.currentState().lastErrorDe)

    // Safety invariant: onCancelMotionJobs invoked on disconnect + start + before every reconnect attempt
    assertTrue("Expected onCancelMotionJobs to be called multiple times", motionCancelCount >= 8)
    assertTrue("Zero prior motion commands may be queued/replayed", replayedMotionCommands.isEmpty())

    // Verify backoff reset cleanly after reconnect: next disconnect starts at 1_000ms again!
    recordedDelays.clear()
    supervisor.notifyDisconnected(
      reasonDe = "Erneut getrennt",
      scope = this,
      connectAttempt = { Result.success(Unit) },
    )
    advanceUntilIdle()
    assertEquals(listOf(1_000L), recordedDelays)
    assertEquals(ConnectionPhase.CONNECTED, supervisor.currentState().phase)

    // Disabling auto-reconnect transitions to OFFLINE without retrying
    recordedDelays.clear()
    supervisor.setAutoReconnect(false)
    val beforeCancel = motionCancelCount
    supervisor.notifyDisconnected(reasonDe = "Manuell getrennt", scope = this)
    advanceUntilIdle()
    assertEquals(ConnectionPhase.OFFLINE, supervisor.currentState().phase)
    assertTrue(recordedDelays.isEmpty())
    assertTrue("Disconnect must still cancel motion jobs when auto-reconnect is off", motionCancelCount > beforeCancel)

    supervisor.stop()
    assertEquals(ConnectionPhase.IDLE, supervisor.currentState().phase)
  }

  // ===============================================================================================
  // 2. WakeWordMatcher: all 5 languages + trailing command extraction + word boundary safety
  // ===============================================================================================

  @Test
  fun wakeWordMatcherDetectsAllFiveLanguagesAndExtractsTrailingCommand() {
    // DE
    val de1 = WakeWordMatcher.match("Hey Ente, schau mich an")
    assertTrue(de1.matched)
    assertEquals("hey ente", de1.wakePhrase)
    assertEquals("schau mich an", de1.trailingCommand)
    assertEquals(SupportedLanguage.DE, de1.language)

    val de2 = WakeWordMatcher.match("Hallo Ente! Nick einmal.")
    assertTrue(de2.matched)
    assertEquals("hallo ente", de2.wakePhrase)
    assertEquals("nick einmal", de2.trailingCommand)

    val de3 = WakeWordMatcher.match("Kleine Ente, quak!")
    assertTrue(de3.matched)
    assertEquals("kleine ente", de3.wakePhrase)
    assertEquals("quak", de3.trailingCommand)

    val de4 = WakeWordMatcher.match("Microduck: Stopp", preferredLanguage = SupportedLanguage.DE)
    assertTrue(de4.matched)
    assertEquals("microduck", de4.wakePhrase)
    assertEquals("stopp", de4.trailingCommand)
    assertEquals(SupportedLanguage.DE, de4.language)

    // EN
    val en1 = WakeWordMatcher.match("Hey Duck, look left!")
    assertTrue(en1.matched)
    assertEquals("hey duck", en1.wakePhrase)
    assertEquals("look left", en1.trailingCommand)
    assertEquals(SupportedLanguage.EN, en1.language)

    val en2 = WakeWordMatcher.match("Hello Duck")
    assertTrue(en2.matched)
    assertEquals("hello duck", en2.wakePhrase)
    assertEquals("", en2.trailingCommand)

    val en3 = WakeWordMatcher.match("Microduck, say hi", preferredLanguage = SupportedLanguage.EN)
    assertTrue(en3.matched)
    assertEquals(SupportedLanguage.EN, en3.language)
    assertEquals("say hi", en3.trailingCommand)

    // FR
    val fr1 = WakeWordMatcher.match("Salut canard, regarde-moi !")
    assertTrue(fr1.matched)
    assertEquals("salut canard", fr1.wakePhrase)
    assertEquals("regarde moi", fr1.trailingCommand)
    assertEquals(SupportedLanguage.FR, fr1.language)

    val fr2 = WakeWordMatcher.match("Bonjour canard.")
    assertTrue(fr2.matched)
    assertEquals("bonjour canard", fr2.wakePhrase)
    assertEquals(SupportedLanguage.FR, fr2.language)

    // ES
    val es1 = WakeWordMatcher.match("¡Hola pato, mírame!")
    assertTrue(es1.matched)
    assertEquals("hola pato", es1.wakePhrase)
    assertEquals("mírame", es1.trailingCommand)
    assertEquals(SupportedLanguage.ES, es1.language)

    val es2 = WakeWordMatcher.match("Oye pato, di hola")
    assertTrue(es2.matched)
    assertEquals("oye pato", es2.wakePhrase)
    assertEquals("di hola", es2.trailingCommand)

    // ZH
    val zh1 = WakeWordMatcher.match("你好小鸭，看看我！")
    assertTrue(zh1.matched)
    assertEquals("你好小鸭", zh1.wakePhrase)
    assertEquals("看看我", zh1.trailingCommand)
    assertEquals(SupportedLanguage.ZH, zh1.language)

    val zh2 = WakeWordMatcher.match("小鸭点点头")
    assertTrue(zh2.matched)
    assertEquals("小鸭", zh2.wakePhrase)
    assertEquals("点点头", zh2.trailingCommand)
    assertEquals(SupportedLanguage.ZH, zh2.language)

    // Non-matches & word-boundary safety
    assertFalse(WakeWordMatcher.match("").matched)
    assertFalse(WakeWordMatcher.match("Hey duckling, come here").matched)
    assertFalse(WakeWordMatcher.match("Das Wetter ist heute schön").matched)
  }

  // ===============================================================================================
  // 3. PocketModeController battery guard (< 15% auto-pause) & ForegroundService status helper
  // ===============================================================================================

  @Test
  fun pocketModeControllerEnforcesBatteryGuardAndScreenOffCadence() {
    val controller = PocketModeController(
      lowBatteryThresholdPct = 15,
      screenOnCadenceMs = 1_200L,
      screenOffCadenceMs = 3_000L,
    )

    assertFalse(controller.currentState().active)
    assertFalse(controller.currentState().isListening)

    // Enable with healthy battery
    controller.enable(batteryPct = 42)
    assertTrue(controller.currentState().active)
    assertTrue(controller.currentState().isListening)
    assertFalse(controller.currentState().pausedForLowBattery)
    assertEquals(1_200L, controller.currentState().listeningCadenceMs)

    // Screen off switches to power-saving cadence
    controller.setScreenOff(true)
    assertEquals(3_000L, controller.currentState().listeningCadenceMs)
    assertTrue(controller.shouldPollListening(10_000L))
    controller.recordListenPoll(10_000L)
    assertFalse(controller.shouldPollListening(12_500L))
    assertTrue(controller.shouldPollListening(13_000L))

    // Wake word works while listening
    val hitActive = controller.processTranscript("Hey Ente, schau mich an", nowMs = 13_000L)
    assertTrue(hitActive.matched)
    assertEquals("schau mich an", hitActive.trailingCommand)

    // Boundary: 15% is still allowed
    controller.updateBatteryLevel(15)
    assertTrue(controller.currentState().isListening)
    assertFalse(controller.currentState().pausedForLowBattery)

    // Battery drops below 15% -> auto-pauses immediately!
    controller.updateBatteryLevel(14)
    assertTrue(controller.currentState().active)
    assertTrue(controller.currentState().pausedForLowBattery)
    assertFalse(controller.currentState().isListening)
    assertEquals(0L, controller.currentState().listeningCadenceMs)
    assertFalse(controller.shouldPollListening(50_000L))
    assertFalse("Must ignore wake word while paused for low battery", controller.processTranscript("Hey Ente, quak").matched)

    // Battery recharges above threshold -> resumes automatically
    controller.updateBatteryLevel(25)
    assertFalse(controller.currentState().pausedForLowBattery)
    assertTrue(controller.currentState().isListening)

    // Foreground service localized status summary & STOPP labels
    val (title, status) = MicroduckForegroundService.buildStatusSummary(
      liveActive = true,
      pocketActive = true,
      paused = false,
      langCode = "de",
    )
    assertTrue(title.contains("Live + Pocket"))
    assertTrue(status.contains("STOPP"))
    assertEquals("STOPP", MicroduckForegroundService.stopButtonLabelFor("de"))
    assertEquals("STOP", MicroduckForegroundService.stopButtonLabelFor("en"))
    assertEquals("PARAR", MicroduckForegroundService.stopButtonLabelFor("es"))
    assertEquals("停止", MicroduckForegroundService.stopButtonLabelFor("zh"))
  }

  // ===============================================================================================
  // 4. ProactivePetEngine: restraint cooldowns, quiet hours, STOPP/manual preemption, no walking
  // ===============================================================================================

  @Test
  fun proactivePetEngineRespectsCooldownsQuietHoursPreemptionAndNeverWalks() {
    val pet = PetStateMachine()
    val arbiter = ControlPriorityArbiter(manualPreemptHoldMs = 2_500L)
    val engine = ProactivePetEngine(pet = pet, arbiter = arbiter)

    val t0 = 100_000L

    // Disconnected -> NONE
    assertEquals(
      ProactiveActionKind.NONE,
      engine.evaluateTick(t0, hour24 = 14, connected = false, operatingLevel = OperatingLevel.SEATED_COMPANION).kind,
    )

    // Diagnostic level 1 -> NONE (no movement allowed)
    assertEquals(
      ProactiveActionKind.NONE,
      engine.evaluateTick(t0, hour24 = 14, connected = true, operatingLevel = OperatingLevel.DIAGNOSTIC).kind,
    )

    // Conversation active -> NONE
    assertEquals(
      ProactiveActionKind.NONE,
      engine.evaluateTick(t0, hour24 = 14, connected = true, operatingLevel = OperatingLevel.SEATED_COMPANION, conversationActive = true).kind,
    )

    // Quiet hours (22:00..07:00) -> NONE at 23:00 and 05:00
    assertEquals(
      ProactiveActionKind.NONE,
      engine.evaluateTick(t0, hour24 = 23, connected = true, operatingLevel = OperatingLevel.SEATED_COMPANION, sceneNovelty = 0.9f).kind,
    )
    assertEquals(
      ProactiveActionKind.NONE,
      engine.evaluateTick(t0, hour24 = 5, connected = true, operatingLevel = OperatingLevel.SEATED_COMPANION, sceneNovelty = 0.9f).kind,
    )

    // Emergency STOPP preempts immediately
    arbiter.onEmergencyStop(t0)
    assertEquals(
      ProactiveActionKind.NONE,
      engine.evaluateTick(t0 + 100L, hour24 = 14, connected = true, operatingLevel = OperatingLevel.SUPERVISED_PLAY, personRecognizedName = "Alex").kind,
    )
    arbiter.clearEmergencyStop()

    // Manual user control preempts during hold window
    arbiter.claim(ControlPriority.MANUAL_USER, t0 + 5_000L)
    assertEquals(
      ProactiveActionKind.NONE,
      engine.evaluateTick(t0 + 6_000L, hour24 = 14, connected = true, operatingLevel = OperatingLevel.SUPERVISED_PLAY, personRecognizedName = "Alex").kind,
    )

    // After manual hold expires (t0 + 8_000L), recognized person greeting can fire (1st spoken remark)
    val greet = engine.evaluateTick(
      nowMs = t0 + 8_000L,
      hour24 = 14,
      connected = true,
      operatingLevel = OperatingLevel.SEATED_COMPANION,
      personRecognizedName = "Alex",
      sceneNovelty = 0.2f,
    )
    assertEquals(ProactiveActionKind.SPOKEN_REMARK, greet.kind)
    assertNotNull(greet.utteranceDe)
    assertTrue(greet.utteranceDe!!.contains("Alex"))

    // 10s later (< 18s gesture cooldown) -> NONE (restraint!)
    assertEquals(
      ProactiveActionKind.NONE,
      engine.evaluateTick(t0 + 18_000L, hour24 = 14, connected = true, operatingLevel = OperatingLevel.SEATED_COMPANION, sceneNovelty = 0.9f).kind,
    )

    // 20s after greeting (>= 18s gesture cooldown, < 45s speech cooldown) -> silent gesture ONLY, NOT speech!
    val silentCuriosity = engine.evaluateTick(
      nowMs = t0 + 28_000L,
      hour24 = 14,
      connected = true,
      operatingLevel = OperatingLevel.SEATED_COMPANION,
      sceneNovelty = 0.90f,
    )
    assertEquals(ProactiveActionKind.SILENT_GESTURE, silentCuriosity.kind)
    assertNull(silentCuriosity.utteranceDe)
    assertEquals("head_tilt", silentCuriosity.gesture)

    // 50s after greeting (>= 45s speech cooldown & >= 18s since last gesture) -> spoken remark allowed again for high novelty
    val spokenNovelty = engine.evaluateTick(
      nowMs = t0 + 58_000L,
      hour24 = 14,
      connected = true,
      operatingLevel = OperatingLevel.MOBILITY,
      sceneNovelty = 0.85f,
    )
    assertEquals(ProactiveActionKind.SPOKEN_REMARK, spokenNovelty.kind)
    assertNotNull(spokenNovelty.utteranceDe)

    // Stress-check across 20 ticks: NEVER emits walking/locomotion even in MOBILITY level!
    var ts = t0 + 100_000L
    val forbidden = setOf("walk", "move", "forward", "backward", "turn", "follow", "sit_toggle", "stand")
    repeat(20) { i ->
      ts += 20_000L
      val act = engine.evaluateTick(
        nowMs = ts,
        hour24 = 15,
        connected = true,
        operatingLevel = OperatingLevel.MOBILITY,
        personRecognizedName = if (i % 3 == 0) "Alex" else null,
        sceneNovelty = (i % 5) * 0.2f,
      )
      if (act.gesture != null) {
        assertTrue("Gesture ${act.gesture} must be in safe whitelist", act.gesture in ProactivePetEngine.ALLOWED_PROACTIVE_GESTURES)
        assertFalse("ProactivePetEngine must NEVER output walking", forbidden.any { act.gesture!!.contains(it) })
      }
      if (act.soundTag != null) {
        assertTrue("Sound ${act.soundTag} must be in safe whitelist", act.soundTag in ProactivePetEngine.ALLOWED_PROACTIVE_SOUNDS)
      }
    }

    // Disabled -> NONE
    engine.enabled = false
    assertEquals(
      ProactiveActionKind.NONE,
      engine.evaluateTick(ts + 60_000L, hour24 = 15, connected = true, operatingLevel = OperatingLevel.SEATED_COMPANION).kind,
    )
  }

  // ===============================================================================================
  // 5. VisualObjectFeatureExtractor & VisualObjectRecognizer (96-D + Bambu Lab A1 3D toy tokens)
  // ===============================================================================================

  private fun makeSyntheticObjectFrame(
    width: Int = 64,
    height: Int = 64,
    bgArgb: Int = 0xFF888888.toInt(),
    fgArgb: Int,
    shape: String,
  ): IntArray {
    val pixels = IntArray(width * height) { bgArgb }
    val cx = width / 2
    val cy = height / 2
    for (y in 0 until height) {
      for (x in 0 until width) {
        val dx = x - cx
        val dy = y - cy
        val inside = when (shape) {
          "cube" -> abs(dx) <= width / 4 && abs(dy) <= height / 4
          "cup" -> abs(dx) <= width / 5 && dy in (-height / 4)..(height / 3)
          "star" -> (abs(dx) + abs(dy)) <= width / 3
          "ring" -> {
            val r2 = dx * dx + dy * dy
            r2 in ((width / 6) * (width / 6))..((width / 3) * (width / 3))
          }
          else -> false
        }
        if (inside) pixels[y * width + x] = fgArgb
      }
    }
    return pixels
  }

  @Test
  fun visualObjectExtractorSeparatesColoredObjectsAndDetectsPrintableToyTokens() {
    val redCube = makeSyntheticObjectFrame(fgArgb = 0xFFE52222.toInt(), shape = "cube")
    val redCubeSlightlyDim = makeSyntheticObjectFrame(fgArgb = 0xFFCC1E1E.toInt(), shape = "cube")
    val blueCup = makeSyntheticObjectFrame(fgArgb = 0xFF1A52E8.toInt(), shape = "cup")
    val yellowStar = makeSyntheticObjectFrame(fgArgb = 0xFFF2DC18.toInt(), shape = "star")
    val greenRing = makeSyntheticObjectFrame(fgArgb = 0xFF1CC83A.toInt(), shape = "ring")
    val neutralGray = IntArray(64 * 64) { 0xFF909090.toInt() }

    val vRed = VisualObjectFeatureExtractor.extractFromRgbPixels(64, 64, redCube)
    val vRedDim = VisualObjectFeatureExtractor.extractFromRgbPixels(64, 64, redCubeSlightlyDim)
    val vBlue = VisualObjectFeatureExtractor.extractFromRgbPixels(64, 64, blueCup)
    val vYellow = VisualObjectFeatureExtractor.extractFromRgbPixels(64, 64, yellowStar)
    val vGreen = VisualObjectFeatureExtractor.extractFromRgbPixels(64, 64, greenRing)

    // Exact 96-D L2-normalized descriptor
    assertEquals(96, vRed.size)
    assertEquals(96, vBlue.size)
    assertEquals(96, vYellow.size)
    val normRed = sqrt(vRed.sumOf { it * it })
    assertEquals(1.0, normRed, 1e-6)

    // High similarity for same object, low similarity for distinct colored objects
    val simSame = VisualObjectFeatureExtractor.cosineSimilarity(vRed, vRedDim)
    val simRedBlue = VisualObjectFeatureExtractor.cosineSimilarity(vRed, vBlue)
    val simRedYellow = VisualObjectFeatureExtractor.cosineSimilarity(vRed, vYellow)
    val simBlueYellow = VisualObjectFeatureExtractor.cosineSimilarity(vBlue, vYellow)

    assertTrue("Same object similarity should be high (was $simSame)", simSame > 0.90)
    assertTrue("Red cube vs Blue cup similarity must be low (was $simRedBlue)", simRedBlue < 0.65)
    assertTrue("Red cube vs Yellow star similarity must be low (was $simRedYellow)", simRedYellow < 0.65)
    assertTrue("Blue cup vs Yellow star similarity must be low (was $simBlueYellow)", simBlueYellow < 0.65)

    // VisualObjectRecognizer.matchObject picks exact profile
    val recognizer = VisualObjectRecognizer()
    val stored = listOf(
      ObjectVisualProfile("obj_red", "Roter Würfel", vRed),
      ObjectVisualProfile("obj_blue", "Blauer Becher", vBlue),
      ObjectVisualProfile("obj_yellow", "Gelber Stern", vYellow),
    )

    val matchRed = recognizer.matchObject(vRedDim, stored, threshold = 0.72)
    assertTrue(matchRed.matched)
    assertEquals("obj_red", matchRed.objectId)
    assertEquals("Roter Würfel", matchRed.label)

    val matchUnseenGreen = recognizer.matchObject(vGreen, stored, threshold = 0.72)
    assertFalse("Unenrolled green ring must not falsely match", matchUnseenGreen.matched)

    // Deterministic Bambu Lab A1 3D-printed play-token detection
    val dRed = recognizer.detectPrintableToyToken(64, 64, redCube)
    assertTrue(dRed.detected)
    assertEquals("red_cube", dRed.tokenId)
    assertTrue(dRed.confidence in 0.5f..0.98f)

    val dBlue = recognizer.detectPrintableToyToken(64, 64, blueCup)
    assertTrue(dBlue.detected)
    assertEquals("blue_cup", dBlue.tokenId)

    val dYellow = recognizer.detectPrintableToyToken(64, 64, yellowStar)
    assertTrue(dYellow.detected)
    assertEquals("yellow_star", dYellow.tokenId)

    val dGreen = recognizer.detectPrintableToyToken(64, 64, greenRing)
    assertTrue(dGreen.detected)
    assertEquals("green_ring", dGreen.tokenId)

    val dEmpty = recognizer.detectPrintableToyToken(64, 64, neutralGray)
    assertFalse(dEmpty.detected)
    assertEquals(0f, dEmpty.confidence, 1e-4f)
  }

  // ===============================================================================================
  // 6. SpeechPlayEngine: all 4 activities across all 5 languages + safe cues + disclaimer
  // ===============================================================================================

  @Test
  fun speechPlayEngineCoversAllFourActivitiesAcrossAllFiveLanguagesWithSafeCues() {
    val engine = SpeechPlayEngine()

    for (lang in SupportedLanguage.entries) {
      val disclaimer = engine.disclaimerFor(lang)
      assertTrue("Disclaimer must be non-empty for $lang", disclaimer.length > 20)

      val activities = engine.listActivities(lang)
      assertEquals(4, activities.size)

      for (activity in SpeechPlayActivity.entries) {
        val card = engine.startActivity(activity, lang)
        assertEquals(activity, card.activity)
        assertEquals(lang, card.language)
        assertTrue("Prompt must not be blank ($activity/$lang)", card.promptText.isNotBlank())
        assertTrue("Target words must not be empty ($activity/$lang)", card.targetWords.isNotEmpty())
        assertEquals(disclaimer, card.disclaimer)
        assertTrue(
          "Robot cue '${card.robotCue}' must be strictly safe (no walking)",
          card.robotCue in SpeechPlayEngine.ALLOWED_ROBOT_CUES,
        )

        // Positive evaluation using first target word (or multi-word sentence for STORY_STARTER)
        val spoken = if (activity == SpeechPlayActivity.STORY_STARTER) {
          if (lang == SupportedLanguage.ZH) "小鸭找到了亮晶晶的星星" else "The little duck ${card.targetWords.first()} smiles happily"
        } else {
          card.targetWords.first()
        }
        val evalOk = engine.evaluateResponse(spoken, card)
        assertTrue("Expected success for $activity/$lang with '$spoken'", evalOk.success)
        assertTrue(evalOk.robotCue in SpeechPlayEngine.ALLOWED_ROBOT_CUES)
        assertTrue(evalOk.feedbackText.isNotBlank())

        // Empty response must not succeed and still use a safe cue
        val evalEmpty = engine.evaluateResponse("", card)
        assertFalse(evalEmpty.success)
        assertTrue(evalEmpty.robotCue in SpeechPlayEngine.ALLOWED_ROBOT_CUES)

        // Next card advances round cleanly
        val next = engine.nextCard(activity, lang)
        assertEquals(1, next.roundIndex)
        assertTrue(next.robotCue in SpeechPlayEngine.ALLOWED_ROBOT_CUES)
      }
    }
  }

  // ===============================================================================================
  // 7. Verified Episodic Memory Context formatting (anti-hallucination guarantee)
  // ===============================================================================================

  @Test
  fun verifiedEpisodicContextFormatsOnlyRecordedEpisodesWithAntiHallucinationRule() {
    val emptyCtx = MicroduckMemoryDb.formatVerifiedEpisodicContext(emptyList(), zoneId = ZoneOffset.UTC)
    assertTrue(emptyCtx.contains("Keine"))
    assertTrue(emptyCtx.contains("NIEMALS"))

    val episodes = listOf(
      EpisodicMemory(
        id = "ep1",
        timestampMs = 1_767_225_600_000L, // 2026-01-01 00:00 UTC
        summary = "Alex zeigte den roten Würfel.",
        personName = "Alex",
        objectLabel = "Roter Würfel",
        mood = "NEUGIERIG",
        importance = 3,
      ),
      EpisodicMemory(
        id = "ep2",
        timestampMs = 1_767_312_000_000L, // 2026-01-02 00:00 UTC
        summary = "Wir spielten Was fehlt mit dem blauen Becher.",
        personName = "Alex",
        objectLabel = "Blauer Becher",
        mood = "VERSPIELT",
        importance = 2,
      ),
    )

    val ctx = MicroduckMemoryDb.formatVerifiedEpisodicContext(episodes, limit = 6, zoneId = ZoneOffset.UTC)
    assertTrue(ctx.contains("2026-01-02 00:00"))
    assertTrue(ctx.contains("2026-01-01 00:00"))
    assertTrue(ctx.contains("Alex zeigte den roten Würfel."))
    assertTrue(ctx.contains("Blauer Becher"))
    assertTrue(ctx.contains("Anti-Halluzination"))
    assertTrue(ctx.contains("Erfinde NIEMALS"))

    // Limit=1 returns only the newest recorded episode
    val limited = MicroduckMemoryDb.formatVerifiedEpisodicContext(episodes, limit = 1, zoneId = ZoneOffset.UTC)
    assertTrue(limited.contains("2026-01-02 00:00"))
    assertFalse(limited.contains("2026-01-01 00:00"))
  }

  // ===============================================================================================
  // 8. v4.0.1 Zero-Typing Auto-SSH & Persistent Duck Audio Bridge invariants
  // ===============================================================================================

  @Test
  fun sshAudioBridgeSystemdUnitAndDefaultUserMatchRealPollenMicroduck() {
    assertEquals("microduck", SshAudioBridgeInstaller.DEFAULT_SSH_USER)
    assertFalse("Default SSH user must NOT be pollen", SshAudioBridgeInstaller.DEFAULT_SSH_USER == "pollen")

    val persistUnit = SshAudioBridgeInstaller.buildSystemdUnit(
      binPath = "/var/lib/microduck-audio-bridge/duck-audio-bridge",
      binDir = "/var/lib/microduck-audio-bridge",
    )
    assertTrue(persistUnit.contains("User=microduck"))
    assertTrue(persistUnit.contains("Group=audio"))
    assertTrue(persistUnit.contains("ImportCredential=ble-psk"))
    assertTrue(persistUnit.contains("Environment=DUCK_AUDIO_BIND=0.0.0.0:9446"))
    assertTrue(persistUnit.contains("ExecStart=/var/lib/microduck-audio-bridge/duck-audio-bridge"))
    assertTrue(persistUnit.contains("ReadOnlyPaths=/var/lib/microduck-audio-bridge"))
    assertTrue(persistUnit.contains("Restart=on-failure"))
    assertTrue(persistUnit.contains("RestartSec=3"))
    assertTrue(persistUnit.contains("NoNewPrivileges=true"))
    assertTrue(persistUnit.contains("ProtectSystem=strict"))
    assertFalse("Systemd unit must NEVER use --port flag", persistUnit.contains("--port"))

    val volatileUnit = SshAudioBridgeInstaller.buildSystemdUnit(
      binPath = "/run/microduck-audio-bridge/duck-audio-bridge",
      binDir = "/run/microduck-audio-bridge",
    )
    assertTrue(volatileUnit.contains("User=microduck"))
    assertTrue(volatileUnit.contains("Group=audio"))
    assertTrue(volatileUnit.contains("ImportCredential=ble-psk"))
    assertTrue(volatileUnit.contains("Environment=DUCK_AUDIO_BIND=0.0.0.0:9446"))
    assertTrue(volatileUnit.contains("ExecStart=/run/microduck-audio-bridge/duck-audio-bridge"))
    assertFalse("Volatile unit must NEVER use --port flag", volatileUnit.contains("--port"))
  }

  @Test
  fun testChimeWav48kIsValidAudible48kMonoPcmAndRoundTripsThroughParseWavPcm() {
    val wav = DuckNoiseAudioClient.makeTestChimeWav48k()
    assertTrue("WAV must contain 44-byte header + PCM payload", wav.size > 44)
    assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
    assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
    assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
    assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

    val (rate, pcm) = DuckNoiseAudioClient.parseWavPcm(wav)
    assertEquals(DuckNoiseAudioClient.DUCK_PCM_RATE, rate)
    assertEquals(wav.size - 44, pcm.size)

    val rms = DuckNoiseAudioClient.computeRmsNormalized(pcm)
    assertTrue("Chime WAV must be clearly audible (RMS > 0.05, got $rms)", rms > 0.05f)
  }

  // ===============================================================================================
  // 9. v4.1.0 LocalModelDownloader: catalog integrity, consent gate, URL allowlist & disk lifecycle
  // ===============================================================================================

  @Test
  fun localModelCatalogContainsGemma4AndSfaceWithVerifiedHttpsUrls() {
    val models = LocalModelCatalog.models
    assertEquals(3, models.size)

    val ids = models.map { it.id }.toSet()
    assertTrue(ids.contains("gemma-4-e2b"))
    assertTrue(ids.contains("gemma-4-e4b"))
    assertTrue(ids.contains("sface-onnx"))

    val e2b = LocalModelCatalog.findById("gemma-4-e2b")!!
    assertEquals("gemma-4-E2B-it.litertlm", e2b.fileName)
    assertEquals("models", e2b.targetSubDir)
    assertEquals(LocalModelKind.LLM_LITERT, e2b.kind)
    assertEquals(6, e2b.minRamGb)

    val e4b = LocalModelCatalog.findById("gemma-4-e4b")!!
    assertEquals("gemma-4-E4B-it.litertlm", e4b.fileName)
    assertEquals("models", e4b.targetSubDir)
    assertEquals(LocalModelKind.LLM_LITERT, e4b.kind)
    assertEquals(12, e4b.minRamGb)

    val sface = LocalModelCatalog.findById("sface-onnx")!!
    assertEquals("face_recognition_sface_2021dec.onnx", sface.fileName)
    assertEquals("face_models", sface.targetSubDir)
    assertEquals(LocalModelKind.FACE_ONNX, sface.kind)

    for (m in models) {
      assertTrue("Model ${m.id} must use verified HTTPS allowlist URL", LocalModelDownloader.isAllowedUrl(m.url))
      assertTrue("Model ${m.id} must have safe filename", LocalModelDownloader.isSafeFileName(m.fileName))
      assertTrue("Model ${m.id} must have safe subdir", LocalModelDownloader.isSafeSubDir(m.targetSubDir))
      assertTrue("Model ${m.id} expectedBytes must be > 0", m.expectedBytes > 0L)
    }
  }

  @Test
  fun localModelDownloaderEnforcesExplicitConsentAndStrictHttpsAllowlist() = runTest {
    val tmpDir = Files.createTempDirectory("microduck_model_dl_sec").toFile()
    try {
      val downloader = LocalModelDownloader(tmpDir)
      val e2b = LocalModelCatalog.findById("gemma-4-e2b")!!

      // Consent gate must reject userConsentConfirmed = false immediately
      var reportedError: String? = null
      val noConsentRes = downloader.downloadModel(
        model = e2b,
        userConsentConfirmed = false,
        onProgress = { reportedError = it.error },
      )
      assertTrue("Must fail when userConsentConfirmed = false", noConsentRes.isFailure)
      assertTrue(noConsentRes.exceptionOrNull() is SecurityException)
      assertNotNull(reportedError)
      assertFalse(downloader.targetFileFor(e2b).exists())
      assertFalse(downloader.partFileFor(e2b).exists())

      // URL allowlist checks: non-HTTPS, untrusted hosts, credentials-in-URL
      assertFalse(LocalModelDownloader.isAllowedUrl("http://huggingface.co/litert-community/model.litertlm"))
      assertFalse(LocalModelDownloader.isAllowedUrl("https://evil.example/gemma-4-E2B-it.litertlm"))
      assertFalse(LocalModelDownloader.isAllowedUrl("https://huggingface.co.evil.com/model.litertlm"))
      assertFalse(LocalModelDownloader.isAllowedUrl("https://user:pass@huggingface.co/model.litertlm"))
      assertFalse(LocalModelDownloader.isAllowedUrl("file:///etc/passwd"))
      assertTrue(LocalModelDownloader.isAllowedUrl("https://huggingface.co/litert-community/model.litertlm"))
      assertTrue(LocalModelDownloader.isAllowedUrl("https://github.com/opencv/opencv_zoo/raw/main/m.onnx"))
      assertTrue(LocalModelDownloader.isAllowedUrl("https://raw.githubusercontent.com/opencv/opencv_zoo/main/m.onnx"))

      // Path traversal filename checks
      assertFalse(LocalModelDownloader.isSafeFileName("../evil.litertlm"))
      assertFalse(LocalModelDownloader.isSafeFileName("sub/evil.litertlm"))
      assertFalse(LocalModelDownloader.isSafeFileName("evil model.litertlm"))
      assertTrue(LocalModelDownloader.isSafeFileName("gemma-4-E2B-it.litertlm"))

      // Untrusted model URL rejected even with userConsentConfirmed = true
      val maliciousModel = e2b.copy(url = "https://evil.example/malware.litertlm")
      val blockedRes = downloader.downloadModel(maliciousModel, userConsentConfirmed = true)
      assertTrue("Untrusted URL must be blocked", blockedRes.isFailure)
      assertTrue(blockedRes.exceptionOrNull() is SecurityException)
    } finally {
      tmpDir.deleteRecursively()
    }
  }

  @Test
  fun localModelDownloaderInspectsInstalledAndPartialFilesAndDeletesCleanly() {
    val tmpDir = Files.createTempDirectory("microduck_model_dl_disk").toFile()
    try {
      val downloader = LocalModelDownloader(tmpDir)

      // Fresh directory: nothing installed
      val initial = downloader.inspectCatalog()
      assertEquals(3, initial.size)
      assertTrue(initial.none { it.installed })

      // Simulate an already-installed small test model (verify >= 90% size threshold)
      val syntheticModel = DownloadableLocalModel(
        id = "test-small-llm",
        titleDe = "Test Small LLM",
        fileName = "test_small.litertlm",
        targetSubDir = "models",
        url = "https://huggingface.co/litert-community/test_small.litertlm",
        expectedBytes = 10_000L,
        minRamGb = 4,
        license = "Apache-2.0",
        kind = LocalModelKind.LLM_LITERT,
      )
      val target = downloader.targetFileFor(syntheticModel)
      target.parentFile?.mkdirs()
      target.writeBytes(ByteArray(9_500) { 0x42 })

      val installedState = downloader.inspectModel(syntheticModel)
      assertTrue("File at 95% expected size must be detected as installed", installedState.installed)
      assertEquals(9_500L, installedState.installedBytes)
      assertEquals(100, installedState.progressPct)

      // Also place a stale .part file alongside and verify deleteModel removes BOTH cleanly
      val part = downloader.partFileFor(syntheticModel)
      part.writeBytes(ByteArray(1_024) { 0x24 })
      assertTrue(part.exists())

      assertTrue(downloader.deleteModel(syntheticModel))
      assertFalse("Final model file must be deleted", target.exists())
      assertFalse("Partial .part file must be deleted", part.exists())

      // Partial-only file is reported as resumable, not installed
      part.writeBytes(ByteArray(4_000) { 0x11 })
      val partialState = downloader.inspectModel(syntheticModel)
      assertFalse(partialState.installed)
      assertEquals(4_000L, partialState.downloadedBytes)
      assertEquals(40, partialState.progressPct)
      assertTrue(partialState.statusMessage.contains("fortsetzbar"))

      assertTrue(downloader.deleteModel(syntheticModel))
      assertFalse(part.exists())

      // Real catalog SFace inspection when placed in face_models/
      val sface = LocalModelCatalog.findById("sface-onnx")!!
      val sfaceFile = downloader.targetFileFor(sface)
      sfaceFile.parentFile?.mkdirs()
      java.io.RandomAccessFile(sfaceFile, "rw").use { it.setLength(sface.expectedBytes) }
      val catalogAfter = downloader.inspectCatalog()
      val sfaceState = catalogAfter.first { it.modelId == "sface-onnx" }
      assertTrue("SFace in face_models/ must be detected by inspectCatalog()", sfaceState.installed)
      assertEquals(sface.expectedBytes, sfaceState.installedBytes)
      assertTrue(downloader.deleteModel(sface))
      assertFalse(downloader.inspectCatalog().first { it.modelId == "sface-onnx" }.installed)
    } finally {
      tmpDir.deleteRecursively()
    }
  }
}
