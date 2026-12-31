package org.microduck.companion.core

import kotlin.random.Random

enum class PetMood(val labelDe: String) {
  RUHE("Ruhe"),
  AUFMERKSAM("Aufmerksam"),
  NEUGIERIG("Neugierig"),
  VERSPIELT("Verspielt"),
  BESCHAEFTIGT("Beschäftigt"),
  MUEDE("Müde"),
}

data class PetConfig(
  val spontaneousIntervalMs: Long = 600_000L, // Max 1 spoken initiative / 10 min
  val rejectionCooldownMs: Long = 1_800_000L, // >= 30 min pause after rejection
  val reunionAbsenceMs: Long = 1_800_000L,
  val quietHourStart: Int = 22,
  val quietHourEnd: Int = 7,
  val talkativeness: Float = 0.45f,
)

data class PetStateSnapshot(
  val mood: PetMood,
  val curiosity: Float,
  val attention: Float,
  val energy: Float,
  val playfulness: Float,
  val familiarity: Float,
  val boredom: Float,
  val uncertainty: Float,
  val valence: Float,
  val fatigue: Float,
  val quietMode: Boolean,
)

data class DuFlexDecision(
  val mode: String,
  val gesture: String?,
  val utterance: String?,
  val factors: List<String>,
)

/** Dynamic 9-state interacting pet personality model + DuFlex restraint policy. */
class PetStateMachine(val config: PetConfig = PetConfig()) {
  var mood: PetMood = PetMood.RUHE
    private set
  var curiosity: Float = 0.58f
    private set
  var attention: Float = 0.50f
    private set
  var energy: Float = 0.80f // Strictly separate from real battery level
    private set
  var playfulness: Float = 0.52f
    private set
  var familiarity: Float = 0.45f
    private set
  var boredom: Float = 0.20f
    private set
  var uncertainty: Float = 0.15f
    private set
  var valence: Float = 0.72f
    private set
  var fatigue: Float = 0.18f
    private set
  var quietMode: Boolean = false
    private set

  private var lastSpokenInitiativeMs: Long = 0L
  private var rejectedUntilMs: Long = 0L
  private var lastPersonSeenMs: Long = 0L

  private fun recomputeMood() {
    mood = when {
      quietMode || fatigue >= 0.78f -> if (fatigue >= 0.78f) PetMood.MUEDE else PetMood.RUHE
      playfulness >= 0.72f && energy >= 0.45f -> PetMood.VERSPIELT
      curiosity >= 0.68f || uncertainty >= 0.55f -> PetMood.NEUGIERIG
      attention >= 0.60f -> PetMood.AUFMERKSAM
      else -> PetMood.RUHE
    }
  }

  fun isQuietHours(hour24: Int): Boolean =
    if (config.quietHourStart > config.quietHourEnd) {
      hour24 >= config.quietHourStart || hour24 < config.quietHourEnd
    } else {
      hour24 in config.quietHourStart until config.quietHourEnd
    }

  fun canInitiateSpeech(nowMs: Long, hour24: Int, micMuted: Boolean = false): Boolean {
    if (quietMode || micMuted || isQuietHours(hour24)) return false
    if (nowMs < rejectedUntilMs) return false
    if (lastSpokenInitiativeMs > 0L && (nowMs - lastSpokenInitiativeMs) < config.spontaneousIntervalMs) return false
    return true
  }

  fun onRejection(nowMs: Long): String {
    quietMode = true
    playfulness = (playfulness - 0.20f).coerceIn(0f, 1f)
    rejectedUntilMs = nowMs + config.rejectionCooldownMs
    recomputeMood()
    return "Passt schon, ich geb Ruh."
  }

  fun onWake(nowMs: Long): String {
    quietMode = false
    attention = (attention + 0.25f).coerceIn(0f, 1f)
    fatigue = (fatigue - 0.15f).coerceIn(0f, 1f)
    recomputeMood()
    return "Servus, bin wieder da!"
  }

  fun onPraise(): String {
    valence = (valence + 0.14f).coerceIn(0f, 1f)
    playfulness = (playfulness + 0.12f).coerceIn(0f, 1f)
    familiarity = (familiarity + 0.06f).coerceIn(0f, 1f)
    boredom = (boredom - 0.25f).coerceIn(0f, 1f)
    uncertainty = (uncertainty - 0.15f).coerceIn(0f, 1f)
    recomputeMood()
    return "Danke dir, das tut gut!"
  }

  fun onNegativeFeedback(): String {
    uncertainty = (uncertainty + 0.20f).coerceIn(0f, 1f)
    playfulness = (playfulness - 0.15f).coerceIn(0f, 1f)
    valence = (valence - 0.08f).coerceIn(0f, 1f)
    recomputeMood()
    return "Alles klar, das mach ich nicht mehr."
  }

  fun onPersonSeen(nowMs: Long, hour24: Int, knownName: String? = null): String? {
    val absentMs = if (lastPersonSeenMs > 0L) nowMs - lastPersonSeenMs else config.reunionAbsenceMs + 1L
    lastPersonSeenMs = nowMs
    attention = (attention + 0.25f).coerceIn(0f, 1f)
    boredom = (boredom - 0.20f).coerceIn(0f, 1f)
    if (knownName != null) {
      familiarity = (familiarity + 0.08f).coerceIn(0f, 1f)
      uncertainty = (uncertainty - 0.10f).coerceIn(0f, 1f)
    }
    recomputeMood()
    if (absentMs >= config.reunionAbsenceMs && canInitiateSpeech(nowMs, hour24)) {
      lastSpokenInitiativeMs = nowMs
      return if (knownName != null) "Servas $knownName, schön dass du wieder da bist!" else "Hallo! Schön, dich wieder zu sehen."
    }
    return null
  }

  fun evaluateDuFlexInitiative(
    nowMs: Long,
    hour24: Int,
    sceneNovelty: Float,
    personPresent: Boolean,
    knownName: String? = null,
    micMuted: Boolean = false,
  ): DuFlexDecision {
    val factors = mutableListOf(
      "Neugier=${(curiosity * 100).toInt()}%",
      "Langeweile=${(boredom * 100).toInt()}%",
      "Müdigkeit=${(fatigue * 100).toInt()}%",
      "Neuheit=${(sceneNovelty * 100).toInt()}%",
    )
    if (quietMode || isQuietHours(hour24)) {
      return DuFlexDecision("stay_silent", null, null, factors + "Ruhemodus")
    }
    if (fatigue > 0.78f) {
      return DuFlexDecision("body_language_only", "head_tilt", null, factors + "Müde → zurückhaltend")
    }
    if (sceneNovelty >= 0.70f) {
      curiosity = (curiosity + 0.15f).coerceIn(0f, 1f)
      recomputeMood()
      if (canInitiateSpeech(nowMs, hour24, micMuted) && config.talkativeness >= 0.35f) {
        lastSpokenInitiativeMs = nowMs
        return DuFlexDecision(
          "speak_and_gesture",
          "curious",
          "Na schau, was liegt denn da Neues? Darf ich wissen, was das ist?",
          factors + "Neuer Gegenstand",
        )
      }
      return DuFlexDecision("body_language_only", "curious", null, factors + "Stille Neugier (Cooldown)")
    }
    if (personPresent) {
      return DuFlexDecision("body_language_only", "look_center", null, factors + "Zurückhaltender Blickkontakt")
    }
    return DuFlexDecision("stay_silent", null, null, factors + "Ruhige Szene")
  }

  fun snapshot(): PetStateSnapshot = PetStateSnapshot(
    mood = mood,
    curiosity = curiosity,
    attention = attention,
    energy = energy,
    playfulness = playfulness,
    familiarity = familiarity,
    boredom = boredom,
    uncertainty = uncertainty,
    valence = valence,
    fatigue = fatigue,
    quietMode = quietMode,
  )
}

class DuckGames {
  var activeGame: String? = null
    private set
  private var missingInitial: List<String> = emptyList()
  private var copySequence: MutableList<String> = mutableListOf()
  var score: Int = 0
    private set

  fun startWhatsMissing(objects: List<String>): String {
    val clean = objects.map { it.trim() }.filter { it.isNotEmpty() }
    if (clean.size !in 2..4) return "Bitte zeig 2 bis 4 Gegenstände für 'Was fehlt?'."
    activeGame = "Was fehlt?"
    missingInitial = clean
    return "Gemerkte Szene: ${clean.joinToString(", ")}. Nimm einen Gegenstand weg!"
  }

  fun evaluateWhatsMissing(current: List<String>, confidence: Float = 0.9f): String {
    if (activeGame != "Was fehlt?") return "Spiel 'Was fehlt?' läuft nicht."
    if (confidence < 0.65f) return "Bin mir nicht sicher – bitte besser ins Bild halten."
    val curLower = current.map { it.trim().lowercase() }.toSet()
    val missing = missingInitial.filter { it.lowercase() !in curLower }
    return when (missing.size) {
      1 -> {
        score += 1
        "Ich glaub, das fehlt: ${missing.first()}! Stimmt das?"
      }
      0 -> "Schaut aus, als wär noch alles da."
      else -> "Es fehlen mehrere Dinge (${missing.joinToString(", ")}). Welches hast du weggenommen?"
    }
  }

  fun startFindMug(target: String, bestPosition: String = "links"): String {
    activeGame = "Finde das Häferl"
    return "Ich schau nach $bestPosition – das ist dein $target, oder?"
  }

  fun feedbackFindMug(confirmed: Boolean): String {
    if (activeGame != "Finde das Häferl") return "Spiel läuft nicht."
    return if (confirmed) {
      score += 1
      "Jawohl! Hab mir dein Häferl gemerkt."
    } else {
      "Ah, daneben! Zeig mir bitte nochmal dein echtes Häferl, dann lern ich die Korrektur."
    }
  }

  fun startCopyMe(seed: Int? = null): String {
    val rng = if (seed != null) Random(seed) else Random.Default
    val pool = listOf("Nicken", "Kopf schütteln", "Links schauen", "Rechts schauen", "Neugierig")
    copySequence = mutableListOf(pool.random(rng), pool.random(rng))
    activeGame = "Mach's mir nach"
    return "Runde 1 – Mach mir nach: ${copySequence.joinToString(" → ")} (Bestätigung per Stimme oder App)"
  }

  fun submitCopyMe(matched: Boolean): String {
    if (activeGame != "Mach's mir nach") return "Spiel läuft nicht."
    return if (matched) {
      score += 1
      val pool = listOf("Nicken", "Kopf schütteln", "Links schauen", "Rechts schauen", "Neugierig")
      if (copySequence.size < 5) copySequence.add(pool.random())
      "Super! Nächste Folge: ${copySequence.joinToString(" → ")}"
    } else {
      activeGame = null
      "Knapp daneben! Erreichte Runden: $score."
    }
  }
}
