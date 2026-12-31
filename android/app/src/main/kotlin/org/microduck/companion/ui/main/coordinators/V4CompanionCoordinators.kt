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

package org.microduck.companion.ui.main.coordinators

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.microduck.companion.core.ConnectionSupervisor
import org.microduck.companion.core.ConnectionSupervisorState
import org.microduck.companion.core.ControlPriorityArbiter
import org.microduck.companion.core.MicroduckForegroundService
import org.microduck.companion.core.MicroduckMemoryDb
import org.microduck.companion.core.ObjectMatchResult
import org.microduck.companion.core.ObjectVisualProfile
import org.microduck.companion.core.OperatingLevel
import org.microduck.companion.core.PetStateMachine
import org.microduck.companion.core.PocketModeController
import org.microduck.companion.core.PocketModeState
import org.microduck.companion.core.ProactiveAction
import org.microduck.companion.core.ProactiveActionKind
import org.microduck.companion.core.ProactivePetEngine
import org.microduck.companion.core.SafetyParser
import org.microduck.companion.core.SpeechPlayActivity
import org.microduck.companion.core.SpeechPlayEngine
import org.microduck.companion.core.SpeechPlayEvaluation
import org.microduck.companion.core.SpeechPlayPromptCard
import org.microduck.companion.core.SupportedLanguage
import org.microduck.companion.core.ToyTokenDetection
import org.microduck.companion.core.VisualObjectFeatureExtractor
import org.microduck.companion.core.VisualObjectRecognizer
import org.microduck.companion.core.WakeWordHit
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Snapshot passed to [V4LivingCompanionCoordinator.runProactiveTickNow] and the background
 * DuFlex companion tick loop so safety invariants are evaluated against live app state.
 */
data class ProactiveTickContext(
  val connected: Boolean,
  val operatingLevel: OperatingLevel,
  val recognizedPersonName: String?,
  val conversationActive: Boolean,
  val sceneNovelty: Float = 0f,
  val quietHoursStart: Int = 22,
  val quietHoursEnd: Int = 7,
)

/**
 * Outcome of an offline (< 15 ms) visual object recognition check that evaluates both
 * user-learned 96-D object profiles and the 4 Bambu Lab A1 3D-printed play tokens.
 */
data class VisualRecognitionSummary(
  val matched: Boolean,
  val objectMatch: ObjectMatchResult,
  val toyToken: ToyTokenDetection,
  val elapsedMs: Long,
  val statusDe: String,
  val replyDe: String,
)

/**
 * Modular v4.0 coordinator encapsulating the four Living Companion subsystems:
 * 1. [ConnectionSupervisor]: exponential auto-reconnect with strict zero motion replay.
 * 2. [PocketModeController] + [MicroduckForegroundService]: hands-free pocket mode and
 *    notification STOPP / TOGGLE_POCKET callback synchronization.
 * 3. [ProactivePetEngine]: restrained 20 s background DuFlex companion loop that ONLY emits
 *    safe seated head/chirp gestures (NEVER walking) and yields immediately to STOPP/manual/chat.
 * 4. [VisualObjectRecognizer] + [SpeechPlayEngine]: offline (< 15 ms) object & 3D play-token
 *    recognition plus modular multilingual speech-and-play prompt rounds.
 */
class V4LivingCompanionCoordinator(
  pet: PetStateMachine,
  arbiter: ControlPriorityArbiter,
  onCancelMotionJobs: () -> Unit,
  onConnectionStateChanged: (ConnectionSupervisorState) -> Unit,
  onPocketStateChanged: (PocketModeState) -> Unit,
) {
  companion object {
    const val PROACTIVE_TICK_INTERVAL_MS = 20_000L
  }

  val connectionSupervisor = ConnectionSupervisor(
    onCancelMotionJobs = onCancelMotionJobs,
    onStateChanged = onConnectionStateChanged,
  )

  val pocketController = PocketModeController(
    onStateChanged = onPocketStateChanged,
  )

  val proactiveEngine = ProactivePetEngine(
    pet = pet,
    arbiter = arbiter,
  ).apply {
    enabled = false
  }

  val visualRecognizer = VisualObjectRecognizer()
  val speechPlayEngine = SpeechPlayEngine()

  private var proactiveLoopJob: Job? = null

  // ===============================================================================================
  // 1. Foreground Service Notification Callbacks & Pocket Mode
  // ===============================================================================================

  fun bindForegroundServiceCallbacks(
    onStopRobot: () -> Unit,
    onTogglePocket: () -> Unit,
  ) {
    MicroduckForegroundService.onStopRobotRequested = onStopRobot
    MicroduckForegroundService.onTogglePocketRequested = onTogglePocket
  }

  fun unbindForegroundServiceCallbacks() {
    MicroduckForegroundService.onStopRobotRequested = null
    MicroduckForegroundService.onTogglePocketRequested = null
  }

  fun togglePocketMode(
    context: Context,
    liveActive: Boolean,
    language: SupportedLanguage,
  ): PocketModeState {
    val batteryPct = readDeviceBatteryPct(context)
    val next = pocketController.toggle(batteryPct = batteryPct)
    pocketController.syncWithForegroundService(
      context = context,
      liveActive = liveActive,
      language = language,
    )
    return next
  }

  fun syncForegroundService(
    context: Context,
    liveActive: Boolean,
    language: SupportedLanguage,
  ) {
    pocketController.syncWithForegroundService(
      context = context,
      liveActive = liveActive,
      language = language,
    )
  }

  fun processPocketTranscript(
    transcript: String,
    preferredLanguage: SupportedLanguage,
  ): WakeWordHit = pocketController.processTranscript(
    transcript = transcript,
    preferredLanguage = preferredLanguage,
  )

  private fun readDeviceBatteryPct(context: Context): Int? = runCatching {
    val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else null
  }.getOrNull()

  // ===============================================================================================
  // 2. Connection Supervisor (Exponential Backoff, Zero Motion Replay)
  // ===============================================================================================

  fun setAutoReconnect(enabled: Boolean) {
    connectionSupervisor.setAutoReconnect(enabled)
  }

  fun notifyConnecting() {
    connectionSupervisor.notifyConnecting()
  }

  fun notifyConnected() {
    connectionSupervisor.notifyConnected()
  }

  fun notifyUnexpectedDisconnect(
    reasonDe: String,
    scope: CoroutineScope,
    connectAttempt: suspend (attempt: Int) -> Result<Unit>,
  ) {
    connectionSupervisor.notifyDisconnected(
      reasonDe = reasonDe,
      scope = scope,
      connectAttempt = connectAttempt,
    )
  }

  fun cancelAutoReconnect() {
    connectionSupervisor.stop()
  }

  // ===============================================================================================
  // 3. Proactive DuFlex Pet Engine (20 s Calm Loop, Safe Head/Chirp Only, Never Walking)
  // ===============================================================================================

  fun setProactivePetEnabled(
    enabled: Boolean,
    scope: CoroutineScope,
    contextProvider: () -> ProactiveTickContext,
    onActionEvaluated: (ProactiveAction) -> Unit,
  ) {
    proactiveEngine.enabled = enabled
    proactiveLoopJob?.cancel()
    proactiveLoopJob = null

    if (!enabled) return

    proactiveLoopJob = scope.launch {
      while (isActive && proactiveEngine.enabled) {
        delay(PROACTIVE_TICK_INTERVAL_MS)
        if (!isActive || !proactiveEngine.enabled) break
        val action = runProactiveTickNow(contextProvider())
        onActionEvaluated(action)
      }
    }
  }

  fun runProactiveTickNow(
    ctx: ProactiveTickContext,
    nowMs: Long = System.currentTimeMillis(),
    hour24: Int = ZonedDateTime.now().hour,
  ): ProactiveAction {
    val raw = proactiveEngine.evaluateTick(
      nowMs = nowMs,
      hour24 = hour24,
      connected = ctx.connected,
      operatingLevel = ctx.operatingLevel,
      personRecognizedName = ctx.recognizedPersonName,
      sceneNovelty = ctx.sceneNovelty,
      conversationActive = ctx.conversationActive,
      quietHoursStart = ctx.quietHoursStart,
      quietHoursEnd = ctx.quietHoursEnd,
    )
    // Belt-and-suspenders whitelist guard: never allow non-whitelisted gestures or walking cues.
    if (raw.kind == ProactiveActionKind.NONE) return raw
    val safeGesture = raw.gesture?.takeIf { it in ProactivePetEngine.ALLOWED_PROACTIVE_GESTURES }
    val safeSound = raw.soundTag?.takeIf { it in ProactivePetEngine.ALLOWED_PROACTIVE_SOUNDS }
    return raw.copy(gesture = safeGesture, soundTag = safeSound)
  }

  fun recordExternalSpeech(nowMs: Long = System.currentTimeMillis()) {
    proactiveEngine.recordExternalSpeech(nowMs)
  }

  fun stopProactiveLoop() {
    proactiveLoopJob?.cancel()
    proactiveLoopJob = null
  }

  // ===============================================================================================
  // 4. Offline Visual Object Recognition (< 15 ms) + 3D Play Tokens
  // ===============================================================================================

  fun learnVisualObjectFromJpeg(
    label: String,
    jpegBytes: ByteArray,
    db: MicroduckMemoryDb,
  ): Pair<ObjectVisualProfile?, String> {
    val cleanLabel = label.trim().ifEmpty { "Lieblingsding" }
    val t0 = System.nanoTime()
    val vector = VisualObjectFeatureExtractor.extractFromJpegBytes(jpegBytes)
      ?: return null to "Foto konnte lokal nicht dekodiert werden."
    val objectId = "vobj-${SafetyParser.normalize(cleanLabel).replace(" ", "-").ifBlank { "objekt" }}"
    val profile = db.upsertObjectVisualVector(
      objectId = objectId,
      label = cleanLabel,
      vector = vector,
    )
    val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
    return profile to "„$cleanLabel“ offline visuell gelernt (${vector.size}-D Vektor in ${elapsedMs} ms, Rohfoto verworfen)."
  }

  fun recognizeVisualObjectFromJpeg(
    jpegBytes: ByteArray,
    db: MicroduckMemoryDb,
  ): VisualRecognitionSummary {
    val t0 = System.nanoTime()
    val queryVec = VisualObjectFeatureExtractor.extractFromJpegBytes(jpegBytes).orEmpty()
    val stored = db.listObjectVisualVectors()
    val objMatch = visualRecognizer.matchObject(queryVec, stored)
    val toyMatch = visualRecognizer.detectPrintableToyTokenFromJpeg(jpegBytes)
    val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)

    return when {
      objMatch.matched && toyMatch.detected -> {
        val status = "Erkannt (${elapsedMs} ms): ${objMatch.label} (${(objMatch.score * 100).toInt()} %) · 3D-Spielstein: ${toyMatch.token?.labelDe}."
        VisualRecognitionSummary(
          matched = true,
          objectMatch = objMatch,
          toyToken = toyMatch,
          elapsedMs = elapsedMs,
          statusDe = status,
          replyDe = "Ich erkenne „${objMatch.label}“ und den 3D-Spielstein ${toyMatch.token?.labelDe} (100 % offline).",
        )
      }
      objMatch.matched -> {
        val status = "Erkannt (${elapsedMs} ms): ${objMatch.label} (${(objMatch.score * 100).toInt()} % lokal, ohne Cloud)."
        VisualRecognitionSummary(
          matched = true,
          objectMatch = objMatch,
          toyToken = toyMatch,
          elapsedMs = elapsedMs,
          statusDe = status,
          replyDe = "Das ist „${objMatch.label}“! (${(objMatch.score * 100).toInt()} % sicher, 100 % offline)",
        )
      }
      toyMatch.detected -> {
        val tokenName = toyMatch.token?.labelDe ?: toyMatch.tokenId.orEmpty()
        val status = "3D-Spielstein erkannt (${elapsedMs} ms): $tokenName (${(toyMatch.confidence * 100).toInt()} % sicher)."
        VisualRecognitionSummary(
          matched = true,
          objectMatch = objMatch,
          toyToken = toyMatch,
          elapsedMs = elapsedMs,
          statusDe = status,
          replyDe = "Ich sehe den 3D-Spielstein: $tokenName! (${(toyMatch.confidence * 100).toInt()} % sicher, offline)",
        )
      }
      else -> {
        val status = "Kein bekanntes Objekt oder 3D-Spielstein eindeutig erkannt (${elapsedMs} ms). ${objMatch.detail}"
        VisualRecognitionSummary(
          matched = false,
          objectMatch = objMatch,
          toyToken = toyMatch,
          elapsedMs = elapsedMs,
          statusDe = status,
          replyDe = "Diesen Gegenstand kenne ich noch nicht sicher – lerne ihn gern lokal per Foto ein!",
        )
      }
    }
  }

  // ===============================================================================================
  // 5. Experimental Speech-and-Play Engine
  // ===============================================================================================

  fun speechPlayDisclaimer(language: SupportedLanguage): String =
    speechPlayEngine.disclaimerFor(language)

  fun startSpeechPlay(
    activity: SpeechPlayActivity,
    language: SupportedLanguage,
  ): SpeechPlayPromptCard = speechPlayEngine.startActivity(activity, language)

  fun nextSpeechPlayPrompt(language: SupportedLanguage): SpeechPlayPromptCard =
    speechPlayEngine.nextCard(language = language)

  fun evaluateSpeechPlay(spokenText: String): SpeechPlayEvaluation =
    speechPlayEngine.evaluateResponse(spokenText)

  fun formatPromptCard(card: SpeechPlayPromptCard): String =
    "${card.title}: ${card.promptText}"

  fun shutdown() {
    stopProactiveLoop()
    connectionSupervisor.stop()
    pocketController.disable()
    unbindForegroundServiceCallbacks()
  }
}
