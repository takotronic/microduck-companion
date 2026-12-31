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

enum class ProactiveActionKind {
  NONE,
  SILENT_GESTURE,
  SOUND_CUE,
  SPOKEN_REMARK,
}

data class ProactiveAction(
  val kind: ProactiveActionKind,
  val gesture: String? = null,
  val soundTag: String? = null,
  val utteranceDe: String? = null,
  val reasonDe: String = "",
)

/**
 * Restrained DuFlex background companion engine (*Zurückhaltung*).
 *
 * Safety & behavioral invariants:
 * - Immediately yields ([ProactiveActionKind.NONE]) when disabled, disconnected, in active conversation,
 *   during quiet hours, in diagnostic level 1, in pet quiet mode, or whenever [ControlPriorityArbiter]
 *   denies [ControlPriority.AUTONOMOUS] (STOPP, manual control, skills, and gaze tracking ALWAYS win).
 * - Enforces generous cooldowns: >= 45 s between spoken remarks, >= 18 s between silent gestures.
 * - Strongly prefers subtle silent body language (`head_tilt`, `nod`, `look_around`, `chirp`) over talking.
 * - ONLY emits safe head/sound cues — NEVER walking, locomotion, or posture changes.
 */
class ProactivePetEngine(
  private val pet: PetStateMachine,
  private val arbiter: ControlPriorityArbiter,
  val speechCooldownMs: Long = DEFAULT_SPEECH_COOLDOWN_MS,
  val gestureCooldownMs: Long = DEFAULT_GESTURE_COOLDOWN_MS,
) {
  companion object {
    const val DEFAULT_SPEECH_COOLDOWN_MS = 45_000L
    const val DEFAULT_GESTURE_COOLDOWN_MS = 18_000L

    val ALLOWED_PROACTIVE_GESTURES: Set<String> = setOf(
      "head_tilt",
      "nod",
      "look_around",
      "look_center",
    )

    val ALLOWED_PROACTIVE_SOUNDS: Set<String> = setOf(
      "chirp",
      "greet",
    )

    fun isQuietHour(hour24: Int, quietHoursStart: Int, quietHoursEnd: Int): Boolean {
      val h = ((hour24 % 24) + 24) % 24
      return if (quietHoursStart > quietHoursEnd) {
        h >= quietHoursStart || h < quietHoursEnd
      } else if (quietHoursStart < quietHoursEnd) {
        h in quietHoursStart until quietHoursEnd
      } else {
        false
      }
    }
  }

  private val lock = Any()

  @Volatile
  var enabled: Boolean = true

  private var lastSpeechMs: Long = Long.MIN_VALUE
  private var lastGestureMs: Long = Long.MIN_VALUE
  private var lastGreetedPerson: String? = null
  private var idleCycleIndex: Int = 0

  fun recordExternalSpeech(nowMs: Long) = synchronized(lock) {
    lastSpeechMs = nowMs
  }

  fun resetCooldowns() = synchronized(lock) {
    lastSpeechMs = Long.MIN_VALUE
    lastGestureMs = Long.MIN_VALUE
    lastGreetedPerson = null
    idleCycleIndex = 0
  }

  fun evaluateTick(
    nowMs: Long,
    hour24: Int,
    connected: Boolean,
    operatingLevel: OperatingLevel,
    personRecognizedName: String? = null,
    sceneNovelty: Float = 0f,
    conversationActive: Boolean = false,
    quietHoursStart: Int = 22,
    quietHoursEnd: Int = 7,
  ): ProactiveAction = synchronized(lock) {
    // 1. Hard safety and restraint gates
    if (!enabled) {
      return@synchronized ProactiveAction(ProactiveActionKind.NONE, reasonDe = "Proaktiver Modus ausgeschaltet.")
    }
    if (!connected) {
      return@synchronized ProactiveAction(ProactiveActionKind.NONE, reasonDe = "Ente nicht verbunden.")
    }
    if (conversationActive) {
      return@synchronized ProactiveAction(ProactiveActionKind.NONE, reasonDe = "Gespräch aktiv – Ente unterbricht nicht.")
    }
    if (pet.quietMode) {
      return@synchronized ProactiveAction(ProactiveActionKind.NONE, reasonDe = "Ruhemodus aktiv.")
    }
    if (isQuietHour(hour24, quietHoursStart, quietHoursEnd)) {
      return@synchronized ProactiveAction(ProactiveActionKind.NONE, reasonDe = "Ruhezeit ($quietHoursStart:00–$quietHoursEnd:00 Uhr).")
    }
    if (operatingLevel.level < OperatingLevel.SEATED_COMPANION.level) {
      return@synchronized ProactiveAction(ProactiveActionKind.NONE, reasonDe = "Stufe 1 (Diagnose ohne Bewegung) – keine Gesten.")
    }
    if (!arbiter.canAct(ControlPriority.AUTONOMOUS, nowMs)) {
      return@synchronized ProactiveAction(ProactiveActionKind.NONE, reasonDe = "Höhere Priorität aktiv (STOPP / Manuell / Skill / Blick).")
    }

    val gestureReady = lastGestureMs == Long.MIN_VALUE || (nowMs - lastGestureMs) >= gestureCooldownMs
    if (!gestureReady) {
      return@synchronized ProactiveAction(ProactiveActionKind.NONE, reasonDe = "Zurückhaltung: Gesten-Cooldown aktiv.")
    }

    val speechReady = lastSpeechMs == Long.MIN_VALUE || (nowMs - lastSpeechMs) >= speechCooldownMs
    val novelty = sceneNovelty.coerceIn(0f, 1f)
    val cleanName = personRecognizedName?.trim()?.takeIf { it.isNotEmpty() }

    // 2. Fatigue overrides speech -> gentle silent tilt only
    if (pet.fatigue >= 0.78f) {
      lastGestureMs = nowMs
      return@synchronized ProactiveAction(
        kind = ProactiveActionKind.SILENT_GESTURE,
        gesture = "head_tilt",
        soundTag = null,
        utteranceDe = null,
        reasonDe = "Müde – nur sanfte stille Kopfneigung.",
      )
    }

    // 3. New recognized person greeting (spoken only when speech cooldown allows, else silent nod)
    if (cleanName != null && !cleanName.equals(lastGreetedPerson, ignoreCase = true)) {
      lastGreetedPerson = cleanName
      lastGestureMs = nowMs
      return@synchronized if (speechReady) {
        lastSpeechMs = nowMs
        ProactiveAction(
          kind = ProactiveActionKind.SPOKEN_REMARK,
          gesture = "nod",
          soundTag = "greet",
          utteranceDe = "Servas $cleanName, schön dass du da bist!",
          reasonDe = "Bekannte Person freundlich begrüßt.",
        )
      } else {
        ProactiveAction(
          kind = ProactiveActionKind.SILENT_GESTURE,
          gesture = "nod",
          soundTag = null,
          utteranceDe = null,
          reasonDe = "Stilles Begrüßungsnicken für $cleanName (Sprech-Cooldown aktiv).",
        )
      }
    }

    // 4. High scene novelty (>= 0.75): brief curious remark if speech cooldown allows, else silent head_tilt
    if (novelty >= 0.75f) {
      lastGestureMs = nowMs
      return@synchronized if (speechReady) {
        lastSpeechMs = nowMs
        ProactiveAction(
          kind = ProactiveActionKind.SPOKEN_REMARK,
          gesture = "head_tilt",
          soundTag = "chirp",
          utteranceDe = "Na schau, da ist ja etwas Neues!",
          reasonDe = "Hohe Szenen-Neuheit (${(novelty * 100).toInt()} %).",
        )
      } else {
        ProactiveAction(
          kind = ProactiveActionKind.SILENT_GESTURE,
          gesture = "head_tilt",
          soundTag = null,
          utteranceDe = null,
          reasonDe = "Stille Neugier bei neuer Szene (Sprech-Cooldown aktiv).",
        )
      }
    }

    // 5. Moderate novelty or familiar person already greeted -> prefer silent body language
    if (novelty >= 0.45f) {
      lastGestureMs = nowMs
      return@synchronized ProactiveAction(
        kind = ProactiveActionKind.SILENT_GESTURE,
        gesture = "head_tilt",
        soundTag = null,
        utteranceDe = null,
        reasonDe = "Zurückhaltende Neugier ohne Sprechen.",
      )
    }

    if (cleanName != null) {
      lastGestureMs = nowMs
      return@synchronized ProactiveAction(
        kind = ProactiveActionKind.SILENT_GESTURE,
        gesture = "nod",
        soundTag = null,
        utteranceDe = null,
        reasonDe = "Ruhiges, stilles Nicken Richtung $cleanName.",
      )
    }

    // 6. Calm ambient presence: gentle silent head motion or occasional soft chirp (never walking)
    lastGestureMs = nowMs
    val step = idleCycleIndex++ % 3
    return@synchronized when (step) {
      0 -> ProactiveAction(
        kind = ProactiveActionKind.SILENT_GESTURE,
        gesture = "look_around",
        soundTag = null,
        utteranceDe = null,
        reasonDe = "Ruhiges Umsehen im Raum.",
      )
      1 -> ProactiveAction(
        kind = ProactiveActionKind.SILENT_GESTURE,
        gesture = "head_tilt",
        soundTag = null,
        utteranceDe = null,
        reasonDe = "Sanfte, neugierige Kopfneigung.",
      )
      else -> ProactiveAction(
        kind = ProactiveActionKind.SOUND_CUE,
        gesture = "head_tilt",
        soundTag = "chirp",
        utteranceDe = null,
        reasonDe = "Leises Enten-Zwitschern ohne Sprache.",
      )
    }
  }
}
