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

import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class WakeWordHit(
  val matched: Boolean,
  val wakePhrase: String = "",
  val trailingCommand: String = "",
  val language: SupportedLanguage? = null,
)

/**
 * Low-power deterministic multilingual wake-word detector supporting all 5 app languages
 * (`de`, `en`, `fr`, `es`, `zh`).
 *
 * Strips punctuation and case, respects word boundaries for Latin scripts and substring
 * boundaries for Chinese, and extracts any trailing command immediately
 * (e.g. `"Hey Ente, schau mich an"` -> `WakeWordHit(true, "hey ente", "schau mich an", DE)`).
 */
object WakeWordMatcher {
  val phrasesByLanguage: Map<SupportedLanguage, List<String>> = mapOf(
    SupportedLanguage.DE to listOf("hey ente", "hallo ente", "kleine ente", "microduck"),
    SupportedLanguage.EN to listOf("hey duck", "hello duck", "microduck"),
    SupportedLanguage.FR to listOf("salut canard", "bonjour canard"),
    SupportedLanguage.ES to listOf("hola pato", "oye pato"),
    SupportedLanguage.ZH to listOf("你好小鸭", "小鸭"),
  )

  private val PUNCT_REGEX = Regex("""[.,!?;:¡¿„“"'«»()\[\]{}—–\-，。！？；：、…]+""")
  private val MULTI_SPACE_REGEX = Regex("""\s+""")
  private val EDGE_PUNCT_REGEX = Regex("""^[\s.,!?;:¡¿„“"'«»()\[\]{}—–\-，。！？；：、…]+|[\s.,!?;:¡¿„“"'«»()\[\]{}—–\-，。！？；：、…]+$""")

  fun phrasesFor(language: SupportedLanguage): List<String> =
    phrasesByLanguage[language].orEmpty()

  /**
   * Matches any supported wake phrase in [transcript].
   * When [preferredLanguage] is set, its phrases are checked first (for shared terms like `"microduck"`),
   * followed by all remaining languages so multilingual wake words always trigger reliably.
   */
  fun match(
    transcript: String,
    preferredLanguage: SupportedLanguage? = null,
  ): WakeWordHit {
    val raw = transcript.trim()
    if (raw.isEmpty()) return WakeWordHit(matched = false)

    val orderedLanguages = buildList {
      if (preferredLanguage != null) add(preferredLanguage)
      for (lang in SupportedLanguage.entries) {
        if (lang != preferredLanguage) add(lang)
      }
    }

    val normalizedLatin = normalizeLatin(raw)
    val strippedCjk = stripCjkPunctuationAndSpaces(raw)

    for (lang in orderedLanguages) {
      val phrases = phrasesByLanguage[lang].orEmpty().sortedByDescending { it.length }
      if (lang == SupportedLanguage.ZH) {
        for (phrase in phrases) {
          val idx = raw.indexOf(phrase)
          if (idx >= 0) {
            val trailing = cleanTrailing(raw.substring(idx + phrase.length))
            return WakeWordHit(
              matched = true,
              wakePhrase = phrase,
              trailingCommand = trailing,
              language = SupportedLanguage.ZH,
            )
          }
          val compactIdx = strippedCjk.indexOf(phrase)
          if (compactIdx >= 0) {
            val trailing = cleanTrailing(strippedCjk.substring(compactIdx + phrase.length))
            return WakeWordHit(
              matched = true,
              wakePhrase = phrase,
              trailingCommand = trailing,
              language = SupportedLanguage.ZH,
            )
          }
        }
      } else {
        for (phrase in phrases) {
          val regex = Regex("""(?:^|\s)(${Regex.escape(phrase)})(?=\s|$)""")
          val m = regex.find(normalizedLatin)
          if (m != null) {
            val phraseRange = m.groups[1]?.range ?: m.range
            val afterNorm = normalizedLatin.substring(phraseRange.last + 1).trim()
            val trailing = cleanTrailing(afterNorm)
            return WakeWordHit(
              matched = true,
              wakePhrase = phrase,
              trailingCommand = trailing,
              language = lang,
            )
          }
        }
      }
    }

    return WakeWordHit(matched = false)
  }

  private fun normalizeLatin(input: String): String =
    input.lowercase(Locale.ROOT)
      .replace(PUNCT_REGEX, " ")
      .replace(MULTI_SPACE_REGEX, " ")
      .trim()

  private fun stripCjkPunctuationAndSpaces(input: String): String =
    input.replace(PUNCT_REGEX, "")
      .replace(MULTI_SPACE_REGEX, "")
      .trim()

  private fun cleanTrailing(rawTrailing: String): String =
    rawTrailing
      .replace(EDGE_PUNCT_REGEX, "")
      .replace(MULTI_SPACE_REGEX, " ")
      .trim()
}

data class PocketModeState(
  val active: Boolean = false,
  val isListening: Boolean = false,
  val pausedForLowBattery: Boolean = false,
  val pausedByUser: Boolean = false,
  val screenOff: Boolean = false,
  val batteryPct: Int? = null,
  val listeningCadenceMs: Long = 0L,
  val lastWakeHit: WakeWordHit? = null,
  val lastWakeAtMs: Long = 0L,
  val statusDe: String = "Pocket-Modus aus",
)

/**
 * Manages hands-free Pocket Mode listening state, screen-off cadence throttling,
 * an automatic low-battery guard (auto-pauses strictly below 15%), and clean
 * synchronization with [MicroduckForegroundService].
 */
class PocketModeController(
  val lowBatteryThresholdPct: Int = DEFAULT_LOW_BATTERY_THRESHOLD_PCT,
  val screenOnCadenceMs: Long = 1_200L,
  val screenOffCadenceMs: Long = 3_000L,
  private val onStateChanged: ((PocketModeState) -> Unit)? = null,
) {
  companion object {
    const val DEFAULT_LOW_BATTERY_THRESHOLD_PCT = 15
  }

  private val lock = Any()
  private val _state = MutableStateFlow(PocketModeState())
  val state: StateFlow<PocketModeState> = _state.asStateFlow()

  private var lastListenPollMs: Long = Long.MIN_VALUE

  fun currentState(): PocketModeState = _state.value

  fun enable(batteryPct: Int? = _state.value.batteryPct): PocketModeState = update { cur ->
    val resolvedBattery = batteryPct ?: cur.batteryPct
    val lowBattery = resolvedBattery != null && resolvedBattery < lowBatteryThresholdPct
    recompute(
      cur.copy(
        active = true,
        pausedByUser = false,
        batteryPct = resolvedBattery,
        pausedForLowBattery = lowBattery,
      )
    )
  }

  fun disable(): PocketModeState = update { cur ->
    lastListenPollMs = Long.MIN_VALUE
    recompute(
      cur.copy(
        active = false,
        pausedByUser = false,
        pausedForLowBattery = false,
      )
    )
  }

  fun toggle(batteryPct: Int? = _state.value.batteryPct): PocketModeState =
    if (_state.value.active) disable() else enable(batteryPct)

  fun setUserPaused(paused: Boolean): PocketModeState = update { cur ->
    recompute(cur.copy(pausedByUser = paused))
  }

  fun setScreenOff(screenOff: Boolean): PocketModeState = update { cur ->
    recompute(cur.copy(screenOff = screenOff))
  }

  /**
   * Updates the current phone battery level (0..100).
   * Automatically pauses Pocket Mode listening when battery falls strictly below [lowBatteryThresholdPct] (15%)
   * and resumes once battery reaches or exceeds [lowBatteryThresholdPct].
   */
  fun updateBatteryLevel(percent: Int): PocketModeState {
    val clamped = percent.coerceIn(0, 100)
    return update { cur ->
      val lowBattery = clamped < lowBatteryThresholdPct
      recompute(
        cur.copy(
          batteryPct = clamped,
          pausedForLowBattery = cur.active && lowBattery,
        )
      )
    }
  }

  /**
   * Returns true if Pocket Mode is actively listening and the screen-on/screen-off cadence interval has elapsed.
   */
  fun shouldPollListening(nowMs: Long): Boolean = synchronized(lock) {
    val cur = _state.value
    if (!cur.isListening || cur.listeningCadenceMs <= 0L) return false
    if (lastListenPollMs == Long.MIN_VALUE) return true
    (nowMs - lastListenPollMs) >= cur.listeningCadenceMs
  }

  fun recordListenPoll(nowMs: Long) = synchronized(lock) {
    lastListenPollMs = nowMs
  }

  /**
   * Evaluates a low-power transcript snippet while Pocket Mode is actively listening.
   * Returns an unmatched [WakeWordHit] whenever Pocket Mode is inactive or paused (e.g. battery guard).
   */
  fun processTranscript(
    transcript: String,
    preferredLanguage: SupportedLanguage? = null,
    nowMs: Long = System.currentTimeMillis(),
  ): WakeWordHit {
    if (!_state.value.isListening) {
      return WakeWordHit(matched = false)
    }
    val hit = WakeWordMatcher.match(transcript, preferredLanguage)
    if (hit.matched) {
      update { cur ->
        cur.copy(
          lastWakeHit = hit,
          lastWakeAtMs = nowMs,
          statusDe = if (hit.trailingCommand.isNotBlank()) {
            "Wake-Word erkannt („${hit.wakePhrase}“) → „${hit.trailingCommand}“"
          } else {
            "Wake-Word erkannt („${hit.wakePhrase}“) – höre zu …"
          },
        )
      }
    }
    return hit
  }

  /**
   * Builds a foreground-service intent reflecting the current Pocket/Live status for notification updates.
   */
  fun buildServiceIntent(
    context: Context,
    liveActive: Boolean = false,
    language: SupportedLanguage = SupportedLanguage.DE,
  ): Intent {
    val cur = _state.value
    val action = if (cur.active || liveActive) {
      MicroduckForegroundService.ACTION_START
    } else {
      MicroduckForegroundService.ACTION_STOP
    }
    return Intent(context, MicroduckForegroundService::class.java).apply {
      this.action = action
      putExtra(MicroduckForegroundService.EXTRA_POCKET_ACTIVE, cur.active && !cur.pausedForLowBattery)
      putExtra(MicroduckForegroundService.EXTRA_LIVE_ACTIVE, liveActive)
      putExtra(MicroduckForegroundService.EXTRA_LANG_CODE, language.code)
      putExtra(MicroduckForegroundService.EXTRA_STATUS_TEXT, cur.statusDe)
    }
  }

  /**
   * Safely synchronizes Pocket Mode state with [MicroduckForegroundService] without crashing on headless/test runs.
   */
  fun syncWithForegroundService(
    context: Context,
    liveActive: Boolean = false,
    language: SupportedLanguage = SupportedLanguage.DE,
  ): Boolean = runCatching {
    val intent = buildServiceIntent(context, liveActive = liveActive, language = language)
    if (intent.action == MicroduckForegroundService.ACTION_START && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      context.startForegroundService(intent)
    } else {
      context.startService(intent)
    }
    true
  }.getOrDefault(false)

  private fun recompute(raw: PocketModeState): PocketModeState {
    val listening = raw.active && !raw.pausedForLowBattery && !raw.pausedByUser
    val cadence = when {
      !listening -> 0L
      raw.screenOff -> screenOffCadenceMs
      else -> screenOnCadenceMs
    }
    val status = when {
      !raw.active -> "Pocket-Modus aus"
      raw.pausedForLowBattery -> "Pocket-Modus pausiert (Akku < $lowBatteryThresholdPct %)"
      raw.pausedByUser -> "Pocket-Modus manuell pausiert"
      raw.screenOff -> "Pocket-Modus aktiv (Bildschirm aus · Spar-Takt ${cadence / 1000}s)"
      else -> "Pocket-Modus aktiv · wartet auf Wake-Word"
    }
    return raw.copy(
      isListening = listening,
      listeningCadenceMs = cadence,
      statusDe = status,
    )
  }

  private fun update(transform: (PocketModeState) -> PocketModeState): PocketModeState {
    val next = synchronized(lock) {
      val updated = transform(_state.value)
      _state.value = updated
      updated
    }
    runCatching { onStateChanged?.invoke(next) }
    return next
  }
}
