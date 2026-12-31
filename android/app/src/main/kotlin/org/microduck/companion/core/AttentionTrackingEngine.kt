/*
 * Copyright 2026 Microduck Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.microduck.companion.core

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign

/**
 * Attention and tracking modes for Microduck v3.
 * Note: [LOOK_AT_ME] operates strictly on ephemeral geometric bounding boxes ([FaceBoxHint])
 * without storing or comparing any biometric identity vectors.
 */
enum class AttentionMode(
  val labelDe: String,
  val descriptionDe: String,
  val requiresWalkConfirm: Boolean,
  val nativeFollowTarget: String?,
  val usesLocalFaceGaze: Boolean,
) {
  OFF(
    labelDe = "Aus",
    descriptionDe = "Keine automatische Blick- oder Personenverfolgung aktiv.",
    requiresWalkConfirm = false,
    nativeFollowTarget = null,
    usesLocalFaceGaze = false,
  ),
  LOOK_AT_ME(
    labelDe = "Schau mich an",
    descriptionDe = "Führt den Kopf weich und direkt auf ein Gesicht im Bild nach – rein geometrisch ohne Gesichtsprofile.",
    requiresWalkConfirm = false,
    nativeFollowTarget = null,
    usesLocalFaceGaze = true,
  ),
  WATCH_PEOPLE(
    labelDe = "Personen beobachten",
    descriptionDe = "Nutzt den nativen Personen-Detektor der Ente zum ruhigen Nachschauen (ohne Laufen).",
    requiresWalkConfirm = false,
    nativeFollowTarget = "person",
    usesLocalFaceGaze = false,
  ),
  WATCH_DUCKS(
    labelDe = "Enten beobachten",
    descriptionDe = "Beobachtet andere Microducks im Sichtfeld (ohne Laufen).",
    requiresWalkConfirm = false,
    nativeFollowTarget = "duck",
    usesLocalFaceGaze = false,
  ),
  WATCH_ALL(
    labelDe = "Alle beobachten",
    descriptionDe = "Beobachtet Menschen und andere Enten im Sichtfeld (ohne Laufen).",
    requiresWalkConfirm = false,
    nativeFollowTarget = "any",
    usesLocalFaceGaze = false,
  ),
  FOLLOW_ME(
    labelDe = "Folge mir",
    descriptionDe = "Die Ente läuft dir aktiv hinterher. Nur nach ausdrücklicher Bestätigung auf freiem Boden!",
    requiresWalkConfirm = true,
    nativeFollowTarget = "person",
    usesLocalFaceGaze = false,
  ),
}

data class FaceGazeConfig(
  val deadzone: Float = 0.06f,
  val smoothingAlpha: Float = 0.35f,
  val maxAngularVelRadS: Float = 0.65f,
  val maxAccelRadS2: Float = 1.8f,
  val pauseDurationMs: Long = 450L,
  val lossTimeoutMs: Long = 2_200L,
  val neutralPitch: Float = -0.34f,
  val neutralYaw: Float = 0f,
  val neutralNeckPitch: Float = -0.10f,
  val neutralRoll: Float = 0f,
  val yawGain: Float = 0.90f,
  val pitchGain: Float = 0.65f,
  val maxYawRad: Float = 0.75f,
  val minPitchRad: Float = -0.60f,
  val maxPitchRad: Float = 0.30f,
  val lockHysteresisRadius: Float = 0.28f,
)

data class HeadPoseCommand(
  val neckPitch: Float,
  val headPitch: Float,
  val headYaw: Float,
  val headRoll: Float,
) {
  fun toRpcParams(): JSONObject = JSONObject().apply {
    put("neck_pitch", neckPitch.toDouble())
    put("head_pitch", headPitch.toDouble())
    put("head_yaw", headYaw.toDouble())
    put("head_roll", headRoll.toDouble())
  }
}

data class TrackingOverlayState(
  val mode: AttentionMode = AttentionMode.OFF,
  val statusDe: String = "Aufmerksamkeit aus",
  val targetLocked: Boolean = false,
  val faceBoxes: List<FaceBoxHint> = emptyList(),
  val nativeFollowTarget: String? = null,
  val distanceM: Float? = null,
  val clipped: Boolean = false,
  val personCount: Int = 0,
  val duckCount: Int = 0,
  val isSearching: Boolean = false,
  val preemptedByManual: Boolean = false,
)

data class FaceGazeStepResult(
  val pose: HeadPoseCommand,
  val shouldSendCommand: Boolean,
  val targetLocked: Boolean,
  val selectedFace: FaceBoxHint?,
  val isSearching: Boolean,
  val isReturningToNeutral: Boolean,
  val inDeadzonePause: Boolean,
  val preemptedByManual: Boolean,
  val statusDe: String,
)

/**
 * Pure, deterministic, biometric-free gaze tracking controller.
 *
 * Consumes ONLY geometric [FaceBoxHint] bounding boxes (never SFace embeddings or person names),
 * applies deadzone anti-jitter, hysteresis lock across multiple faces, exponential smoothing,
 * angular acceleration & velocity limits, graceful return to neutral on target loss, and immediate
 * yielding when [ControlPriorityArbiter] reports manual control or emergency stop.
 */
class SmoothFaceGazeController(
  private var config: FaceGazeConfig = FaceGazeConfig(),
  private val arbiter: ControlPriorityArbiter = ControlPriorityArbiter(),
) {
  private var currentYaw: Float = config.neutralYaw
  private var currentPitch: Float = config.neutralPitch
  private var currentNeckPitch: Float = config.neutralNeckPitch
  private var currentRoll: Float = config.neutralRoll

  private var velYaw: Float = 0f
  private var velPitch: Float = 0f

  private var smoothedErrX: Float = 0f
  private var smoothedErrY: Float = 0f

  private var lockedCenterX: Float? = null
  private var lockedCenterY: Float? = null
  private var lastSeenMs: Long = -1L
  private var deadzoneEnteredMs: Long = -1L

  fun currentPose(): HeadPoseCommand = HeadPoseCommand(
    neckPitch = currentNeckPitch,
    headPitch = currentPitch,
    headYaw = currentYaw,
    headRoll = currentRoll,
  )

  fun updateConfig(newConfig: FaceGazeConfig) {
    config = newConfig
  }

  fun reset() {
    currentYaw = config.neutralYaw
    currentPitch = config.neutralPitch
    currentNeckPitch = config.neutralNeckPitch
    currentRoll = config.neutralRoll
    velYaw = 0f
    velPitch = 0f
    smoothedErrX = 0f
    smoothedErrY = 0f
    lockedCenterX = null
    lockedCenterY = null
    lastSeenMs = -1L
    deadzoneEnteredMs = -1L
    arbiter.release(ControlPriority.ATTENTION_TRACKING)
  }

  fun update(
    faces: List<FaceBoxHint>,
    dtSeconds: Float,
    nowMs: Long,
  ): FaceGazeStepResult {
    // 1. Respect higher-priority manual control, skills, or emergency stop immediately.
    if (!arbiter.canAct(ControlPriority.ATTENTION_TRACKING, nowMs)) {
      velYaw = 0f
      velPitch = 0f
      return FaceGazeStepResult(
        pose = currentPose(),
        shouldSendCommand = false,
        targetLocked = false,
        selectedFace = null,
        isSearching = false,
        isReturningToNeutral = false,
        inDeadzonePause = false,
        preemptedByManual = true,
        statusDe = "Blickführung pausiert – manuelle Steuerung oder STOPP aktiv.",
      )
    }

    arbiter.claim(ControlPriority.ATTENTION_TRACKING, nowMs)
    val dt = dtSeconds.coerceIn(0.005f, 0.25f)

    // 2. No face visible: brief search hold, then smooth return to neutral pose.
    if (faces.isEmpty()) {
      deadzoneEnteredMs = -1L
      val elapsedSinceSeen = if (lastSeenMs < 0L) Long.MAX_VALUE else (nowMs - lastSeenMs)
      if (elapsedSinceSeen < config.lossTimeoutMs) {
        velYaw = approachZero(velYaw, config.maxAccelRadS2 * dt)
        velPitch = approachZero(velPitch, config.maxAccelRadS2 * dt)
        return FaceGazeStepResult(
          pose = currentPose(),
          shouldSendCommand = false,
          targetLocked = false,
          selectedFace = null,
          isSearching = true,
          isReturningToNeutral = false,
          inDeadzonePause = false,
          preemptedByManual = false,
          statusDe = "Gesicht kurz aus dem Blick – warte ruhig …",
        )
      }

      // Sight lost longer than lossTimeoutMs: clear lock and smoothly return to neutral.
      lockedCenterX = null
      lockedCenterY = null
      smoothedErrX = 0f
      smoothedErrY = 0f

      val yawDiff = config.neutralYaw - currentYaw
      val pitchDiff = config.neutralPitch - currentPitch
      if (abs(yawDiff) < 0.004f && abs(pitchDiff) < 0.004f) {
        currentYaw = config.neutralYaw
        currentPitch = config.neutralPitch
        currentNeckPitch = config.neutralNeckPitch
        currentRoll = config.neutralRoll
        velYaw = 0f
        velPitch = 0f
        return FaceGazeStepResult(
          pose = currentPose(),
          shouldSendCommand = false,
          targetLocked = false,
          selectedFace = null,
          isSearching = true,
          isReturningToNeutral = false,
          inDeadzonePause = false,
          preemptedByManual = false,
          statusDe = "Neutrale Blickposition – suche Gesicht …",
        )
      }

      stepAxisToward(
        targetDelta = yawDiff,
        currentVel = velYaw,
        dt = dt,
      ).also { (deltaPos, nextVel) ->
        currentYaw = (currentYaw + deltaPos).coerceIn(-config.maxYawRad, config.maxYawRad)
        velYaw = nextVel
      }

      stepAxisToward(
        targetDelta = pitchDiff,
        currentVel = velPitch,
        dt = dt,
      ).also { (deltaPos, nextVel) ->
        currentPitch = (currentPitch + deltaPos).coerceIn(config.minPitchRad, config.maxPitchRad)
        velPitch = nextVel
      }
      currentNeckPitch = computeCoupledNeckPitch(currentPitch)
      currentRoll = config.neutralRoll

      return FaceGazeStepResult(
        pose = currentPose(),
        shouldSendCommand = true,
        targetLocked = false,
        selectedFace = null,
        isSearching = true,
        isReturningToNeutral = true,
        inDeadzonePause = false,
        preemptedByManual = false,
        statusDe = "Sichtverlust – kehre sanft in Neutralposition zurück.",
      )
    }

    // 3. Multi-person target selection with hysteresis lock on nearest face to previous lock.
    val chosen = selectFaceWithHysteresis(faces)
    lockedCenterX = chosen.centerX
    lockedCenterY = chosen.centerY
    lastSeenMs = nowMs

    // Positive yaw turns head left (face left of center => 0.5 - centerX > 0).
    // Positive pitch tilts head down (face below center => centerY - 0.5 > 0).
    val rawErrX = 0.5f - chosen.centerX
    val rawErrY = chosen.centerY - 0.5f

    // 4. Deadzone prevents micro-jitter and inserts natural gaze pauses.
    if (abs(rawErrX) < config.deadzone && abs(rawErrY) < config.deadzone) {
      if (deadzoneEnteredMs < 0L) {
        deadzoneEnteredMs = nowMs
      }
      velYaw = approachZero(velYaw, config.maxAccelRadS2 * dt)
      velPitch = approachZero(velPitch, config.maxAccelRadS2 * dt)
      smoothedErrX *= (1f - config.smoothingAlpha)
      smoothedErrY *= (1f - config.smoothingAlpha)
      val inPause = (nowMs - deadzoneEnteredMs) <= config.pauseDurationMs
      return FaceGazeStepResult(
        pose = currentPose(),
        shouldSendCommand = false,
        targetLocked = true,
        selectedFace = chosen,
        isSearching = false,
        isReturningToNeutral = false,
        inDeadzonePause = inPause,
        preemptedByManual = false,
        statusDe = "Blickkontakt stabil (zentriert).",
      )
    }

    deadzoneEnteredMs = -1L

    // 5. Exponential smoothing + slew-rate (acceleration) + angular velocity cap.
    val alpha = config.smoothingAlpha.coerceIn(0.05f, 1.0f)
    smoothedErrX = alpha * rawErrX + (1f - alpha) * smoothedErrX
    smoothedErrY = alpha * rawErrY + (1f - alpha) * smoothedErrY

    val targetYaw = (currentYaw + smoothedErrX * config.yawGain).coerceIn(-config.maxYawRad, config.maxYawRad)
    val targetPitch = (currentPitch + smoothedErrY * config.pitchGain).coerceIn(config.minPitchRad, config.maxPitchRad)

    val (yawStep, nextVelYaw) = stepAxisToward(targetYaw - currentYaw, velYaw, dt)
    val (pitchStep, nextVelPitch) = stepAxisToward(targetPitch - currentPitch, velPitch, dt)

    currentYaw = (currentYaw + yawStep).coerceIn(-config.maxYawRad, config.maxYawRad)
    currentPitch = (currentPitch + pitchStep).coerceIn(config.minPitchRad, config.maxPitchRad)
    velYaw = nextVelYaw
    velPitch = nextVelPitch
    currentNeckPitch = computeCoupledNeckPitch(currentPitch)
    currentRoll = config.neutralRoll

    val moved = abs(yawStep) > 1e-4f || abs(pitchStep) > 1e-4f
    return FaceGazeStepResult(
      pose = currentPose(),
      shouldSendCommand = moved,
      targetLocked = true,
      selectedFace = chosen,
      isSearching = false,
      isReturningToNeutral = false,
      inDeadzonePause = false,
      preemptedByManual = false,
      statusDe = "Gesicht im Blick – führe Kopf sanft nach.",
    )
  }

  fun buildOverlayState(
    mode: AttentionMode,
    faces: List<FaceBoxHint>,
    step: FaceGazeStepResult,
    nativeTelemetry: NativeFollowTelemetry? = null,
  ): TrackingOverlayState = TrackingOverlayState(
    mode = mode,
    statusDe = step.statusDe,
    targetLocked = step.targetLocked || (nativeTelemetry?.seen == true),
    faceBoxes = faces,
    nativeFollowTarget = nativeTelemetry?.target ?: mode.nativeFollowTarget,
    distanceM = nativeTelemetry?.targetM,
    clipped = nativeTelemetry?.clipped ?: false,
    personCount = nativeTelemetry?.personCount ?: faces.size,
    duckCount = nativeTelemetry?.duckCount ?: 0,
    isSearching = step.isSearching,
    preemptedByManual = step.preemptedByManual,
  )

  private fun selectFaceWithHysteresis(faces: List<FaceBoxHint>): FaceBoxHint {
    if (faces.size == 1) return faces[0]
    val prevX = lockedCenterX
    val prevY = lockedCenterY
    if (prevX != null && prevY != null) {
      val nearest = faces.minBy { f ->
        hypot((f.centerX - prevX).toDouble(), (f.centerY - prevY).toDouble())
      }
      val dist = hypot((nearest.centerX - prevX).toDouble(), (nearest.centerY - prevY).toDouble()).toFloat()
      if (dist <= config.lockHysteresisRadius) {
        return nearest
      }
    }
    return faces.maxBy { it.widthRatio }
  }

  private fun stepAxisToward(
    targetDelta: Float,
    currentVel: Float,
    dt: Float,
  ): Pair<Float, Float> {
    val desiredVel = (targetDelta / dt).coerceIn(-config.maxAngularVelRadS, config.maxAngularVelRadS)
    val maxDeltaV = config.maxAccelRadS2 * dt
    val dv = (desiredVel - currentVel).coerceIn(-maxDeltaV, maxDeltaV)
    val nextVel = (currentVel + dv).coerceIn(-config.maxAngularVelRadS, config.maxAngularVelRadS)
    val rawStep = nextVel * dt
    // Never overshoot the target delta on a single tick.
    val step = if (abs(rawStep) > abs(targetDelta) && sign(rawStep) == sign(targetDelta)) {
      targetDelta
    } else {
      rawStep
    }
    return step to nextVel
  }

  private fun approachZero(v: Float, maxDelta: Float): Float = when {
    abs(v) <= maxDelta -> 0f
    v > 0f -> v - maxDelta
    else -> v + maxDelta
  }

  private fun computeCoupledNeckPitch(headPitch: Float): Float =
    (config.neutralNeckPitch + (headPitch - config.neutralPitch) * 0.35f).coerceIn(-0.40f, 0.25f)
}

data class NativeFollowTelemetry(
  val enabled: Boolean,
  val camera: String,
  val target: String,
  val targetM: Float?,
  val stopM: Float?,
  val clipped: Boolean,
  val ageMs: Long?,
  val seen: Boolean,
  val personCount: Int,
  val duckCount: Int,
)

/**
 * Parses the native `follow` telemetry object inside `robot.state` JSON replies.
 */
object NativeFollowTelemetryParser {
  fun parse(robotStateJson: JSONObject): NativeFollowTelemetry? {
    val followObj = robotStateJson.optJSONObject("follow")
      ?: if (robotStateJson.has("target") || robotStateJson.has("seen") || robotStateJson.has("target_m")) {
        robotStateJson
      } else {
        return null
      }

    val target = followObj.optString("target", "person").ifBlank { "person" }
    val seen = followObj.optBoolean("seen", false)
    val enabled = followObj.optBoolean("enabled", true)
    val camera = followObj.optString("camera", "front")
    val targetM = if (followObj.has("target_m") && !followObj.isNull("target_m")) {
      followObj.optDouble("target_m").takeIf { it.isFinite() }?.toFloat()
    } else null
    val stopM = if (followObj.has("stop_m") && !followObj.isNull("stop_m")) {
      followObj.optDouble("stop_m").takeIf { it.isFinite() }?.toFloat()
    } else null
    val clipped = followObj.optBoolean("clipped", false)
    val ageMs = if (followObj.has("age_ms") && !followObj.isNull("age_ms")) {
      followObj.optLong("age_ms", -1L).takeIf { it >= 0L }
    } else null

    val personCount = if (followObj.has("person_count")) {
      followObj.optInt("person_count", 0).coerceAtLeast(0)
    } else if (seen && (target == "person" || target == "any")) {
      1
    } else 0

    val duckCount = if (followObj.has("duck_count")) {
      followObj.optInt("duck_count", 0).coerceAtLeast(0)
    } else if (seen && target == "duck") {
      1
    } else 0

    return NativeFollowTelemetry(
      enabled = enabled,
      camera = camera,
      target = target,
      targetM = targetM,
      stopM = stopM,
      clipped = clipped,
      ageMs = ageMs,
      seen = seen,
      personCount = personCount,
      duckCount = duckCount,
    )
  }
}
