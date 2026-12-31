package org.microduck.companion.core

enum class OperatingLevel(val level: Int, val labelDe: String) {
  DIAGNOSTIC(1, "1 · Diagnose ohne Bewegung"),
  SEATED_COMPANION(2, "2 · Begleitmodus im Sitzen"),
  SUPERVISED_PLAY(3, "3 · Beaufsichtigtes Spielen"),
  MOBILITY(4, "4 · Mobilität (separat)"),
}

enum class InputSource {
  USER_VOICE,
  USER_UI,
  DUCK_ECHO,
  CAMERA_OCR,
  BACKGROUND_SPEECH,
  LLM_OUTPUT,
}

enum class Intent {
  NONE,
  STOP,
  QUIET,
  SLEEP,
  SIT,
  STAND,
  LOOK_AT_USER,
  LOOK_LEFT,
  LOOK_RIGHT,
  NOD,
  SHAKE_NO,
  HAPPY,
  CURIOUS,
  QUACK,
}

enum class Posture(val code: String) {
  STANDING("standing"),
  SITTING("sitting"),
  LYING("lying"),
  FALLEN("fallen"),
  DISABLED("disabled"),
  UNKNOWN("unknown"),
}

data class RobotTelemetry(
  val connected: Boolean = false,
  val posture: Posture = Posture.UNKNOWN,
  val motorsEnabled: Boolean = false,
  val batteryPct: Int? = null,
  val motorTempC: Float? = null,
  val pickedUp: Boolean = false,
  val fallen: Boolean = false,
  val busyAction: String? = null,
  val lastUpdatedMs: Long = 0L,
  val isSimulated: Boolean = true,
) {
  fun isFresh(nowMs: Long, maxAgeMs: Long = 5_000L): Boolean =
    connected && (nowMs - lastUpdatedMs) <= maxAgeMs

  fun safetyBlockReason(nowMs: Long): String? = when {
    !connected -> "reject_disconnected"
    !isFresh(nowMs) -> "reject_stale_state"
    fallen || posture == Posture.FALLEN || posture == Posture.LYING -> "reject_unsafe_posture"
    pickedUp -> "reject_picked_up"
    batteryPct != null && batteryPct < 12 -> "reject_critical_battery"
    motorTempC != null && motorTempC >= 65f -> "reject_over_temperature"
    else -> null
  }
}

data class ParsedCommand(
  val intent: Intent,
  val mustBypassLlm: Boolean,
  val reason: String = "",
)

data class GateDecision(
  val allowed: Boolean,
  val actionCode: String,
  val rpcMethod: String? = null,
  val rpcParams: Map<String, Any> = emptyMap(),
  val userMessageDe: String = "",
)

object SafetyParser {
  val PROTECTED_WORDS: Set<String> = setOf(
    "stopp", "stop", "aus", "bleib", "ruhe", "sei still", "notaus", "not-aus", "schlaf gut"
  )

  val ALLOWED_ROUTINE_ACTIONS: Set<String> = setOf(
    "head_tilt", "nod", "shake_no", "look_left", "look_right", "look_center", "quack", "happy", "curious"
  )

  private val negationRegex = Regex(
    "\\b(nicht|net|ned|kein|keine|keinen|keiner|bloß\\s+nicht|ja\\s+nicht|niemals|nie|don't|do\\s+not|never)\\b",
    RegexOption.IGNORE_CASE,
  )
  private val quoteOrQuestionRegex = Regex(
    "(\\?|was\\s+ist|was\\s+sind|was\\s+bedeutet|was\\s+heißt|was\\s+heisst|wie\\s+funktioniert|warum\\s+|wieso\\s+|sag\\s+einmal|sag\\s+mal|er\\s+hat\\s+gesagt|sie\\s+hat\\s+gesagt|bedeutet\\s+das\\s+wort)",
    RegexOption.IGNORE_CASE,
  )

  /**
   * Returns true if [rawText] is negated, quoted, or a question so voice triggers
   * never fire accidentally on sentences like *"Geh bitte nicht vorwärts!"* or *"Was ist ein Laser?"*.
   */
  fun isNegatedOrQuestion(rawText: String): Boolean {
    val raw = rawText.trim()
    if (raw.isEmpty()) return false
    return negationRegex.containsMatchIn(raw) || quoteOrQuestionRegex.containsMatchIn(raw)
  }

  fun normalize(text: String): String =
    text.lowercase()
      .replace(Regex("[.,!;:„“\"'()\\[\\]]+"), " ")
      .replace(Regex("\\s+"), " ")
      .trim()

  fun parse(text: String, source: InputSource = InputSource.USER_VOICE): ParsedCommand {
    if (source != InputSource.USER_VOICE && source != InputSource.USER_UI) {
      return ParsedCommand(Intent.NONE, false, "untrusted_source:${source.name}")
    }
    val raw = text.trim()
    if (raw.isEmpty()) return ParsedCommand(Intent.NONE, false, "empty")
    val norm = normalize(raw)

    // 1. Priority safety commands ALWAYS bypass LLM
    if (Regex("\\b(stopp|stop|notaus|not aus)\\b").containsMatchIn(norm) ||
      norm == "aus" || norm == "bleib" ||
      Regex("\\bbleib\\b.*\\bstehen\\b").containsMatchIn(norm) ||
      Regex("^(ente\\s+)?(aus|bleib)\\b").containsMatchIn(norm)
    ) {
      return ParsedCommand(Intent.STOP, true, "priority_stop")
    }
    if (Regex("\\b(sei still|ruhe|heute nicht)\\b").containsMatchIn(norm)) {
      return ParsedCommand(Intent.QUIET, true, "priority_quiet")
    }
    if (Regex("\\bschlaf gut\\b").containsMatchIn(norm)) {
      return ParsedCommand(Intent.SLEEP, true, "priority_sleep")
    }

    // 2. Reject negations, questions, quotes
    if (isNegatedOrQuestion(raw)) {
      return ParsedCommand(Intent.NONE, false, "negation_or_quote_or_question")
    }

    // 3. Deterministic posture & gesture intents
    return when {
      Regex("\\b(sitz|setz dich|setz di hin|hinsetzen)\\b").containsMatchIn(norm) ->
        ParsedCommand(Intent.SIT, true, "matched_sit")
      Regex("\\b(steh auf|aufstehen)\\b").containsMatchIn(norm) ->
        ParsedCommand(Intent.STAND, true, "matched_stand")
      Regex("\\b(schau mich an|guck mich an|sieh mich an)\\b").containsMatchIn(norm) ->
        ParsedCommand(Intent.LOOK_AT_USER, true, "matched_look_user")
      Regex("\\b(schau nach links|blick nach links|links schauen)\\b").containsMatchIn(norm) ->
        ParsedCommand(Intent.LOOK_LEFT, true, "matched_look_left")
      Regex("\\b(schau nach rechts|blick nach rechts|rechts schauen)\\b").containsMatchIn(norm) ->
        ParsedCommand(Intent.LOOK_RIGHT, true, "matched_look_right")
      Regex("\\b(nick einmal|nicken|nicke)\\b").containsMatchIn(norm) ->
        ParsedCommand(Intent.NOD, true, "matched_nod")
      Regex("\\b(sag nein|kopf schütteln|kopfschütteln)\\b").containsMatchIn(norm) ->
        ParsedCommand(Intent.SHAKE_NO, true, "matched_shake_no")
      Regex("\\b(freu dich|jubel)\\b").containsMatchIn(norm) ->
        ParsedCommand(Intent.HAPPY, true, "matched_happy")
      Regex("\\b(sei neugierig|neugierig)\\b").containsMatchIn(norm) ->
        ParsedCommand(Intent.CURIOUS, true, "matched_curious")
      Regex("\\b(quak|quaken)\\b").containsMatchIn(norm) ->
        ParsedCommand(Intent.QUACK, true, "matched_quack")
      else -> ParsedCommand(Intent.NONE, false, "no_deterministic_match")
    }
  }

  fun validateCustomRoutine(triggerPhrase: String, actions: List<String>): Pair<Boolean, String> {
    val norm = normalize(triggerPhrase)
    if (norm.length < 2) return false to "Auslösewort ist zu kurz."
    for (pw in PROTECTED_WORDS) {
      if (pw == norm || Regex("\\b${Regex.escape(pw)}\\b").containsMatchIn(norm)) {
        return false to "Geschütztes Wort „$pw“ darf nicht überschrieben werden."
      }
    }
    if (actions.isEmpty() || actions.size > 3) {
      return false to "Routinen sind auf 1 bis 3 kompatible Aktionen begrenzt."
    }
    for (act in actions) {
      if (act !in ALLOWED_ROUTINE_ACTIONS) {
        return false to "Aktion „$act“ ist für freie Lernroutinen nicht erlaubt."
      }
    }
    return true to "OK"
  }
}

class SafetyGatekeeper(private val dedupWindowMs: Long = 2_500L) {
  var operatingLevel: OperatingLevel = OperatingLevel.DIAGNOSTIC
    private set
  var activeHostOwner: Boolean = true
  private var lastCmd: Pair<Intent, Long>? = null
  private var inFlightPostureChange: Boolean = false

  fun setOperatingLevel(
    level: OperatingLevel,
    floorConfirmed: Boolean = false,
    gamepadReady: Boolean = false,
  ): Pair<Boolean, String> {
    if (level.level >= OperatingLevel.SUPERVISED_PLAY.level && !(floorConfirmed && gamepadReady)) {
      return false to "Freigabe verweigert: freie Bodenfläche, Aufsicht und griffbereites Gamepad erforderlich."
    }
    operatingLevel = level
    return true to "${level.labelDe} aktiv."
  }

  fun notifyPostureConfirmed() {
    inFlightPostureChange = false
  }

  fun notifyConnectionLost() {
    inFlightPostureChange = false
    lastCmd = null
  }

  fun evaluate(intent: Intent, telemetry: RobotTelemetry, nowMs: Long = System.currentTimeMillis()): GateDecision {
    if (intent == Intent.NONE) return GateDecision(false, "noop")

    if (intent == Intent.STOP) {
      inFlightPostureChange = false
      lastCmd = null
      return GateDecision(
        allowed = true,
        actionCode = "send_stop",
        rpcMethod = "robot.stop",
        userMessageDe = "Stopp gesendet. Ausstehende Aktionen verworfen. Gamepad bereithalten.",
      )
    }
    if (intent == Intent.QUIET) {
      return GateDecision(true, "silence_speech", userMessageDe = "Alles klar, ich bin still.")
    }
    if (!activeHostOwner) {
      return GateDecision(false, "reject_not_active_host", userMessageDe = "Pixel hat aktuell keine aktive Steuerung.")
    }

    if (intent == Intent.QUACK) {
      if (!telemetry.connected) return GateDecision(false, "reject_disconnected", userMessageDe = "Ente nicht verbunden.")
      return GateDecision(true, "send_sound_quack", "robot.sound", mapOf("tag" to "chirp"), "Quak!")
    }

    lastCmd?.let { (prevIntent, prevTime) ->
      if (prevIntent == intent && (nowMs - prevTime) < dedupWindowMs) {
        return GateDecision(false, "reject_duplicate", userMessageDe = "Doppelten Befehl ignoriert.")
      }
    }

    telemetry.safetyBlockReason(nowMs)?.let { reason ->
      return GateDecision(false, reason, userMessageDe = "Bewegung blockiert ($reason).")
    }

    if (intent == Intent.SIT || intent == Intent.STAND || intent == Intent.SLEEP) {
      if (operatingLevel.level < OperatingLevel.SUPERVISED_PLAY.level) {
        return GateDecision(false, "reject_operating_level", userMessageDe = "Sitzwechsel in Stufe ${operatingLevel.level} gesperrt.")
      }
      if (!telemetry.motorsEnabled) {
        return GateDecision(false, "reject_motors_unavailable", userMessageDe = "Motoren nicht bereit.")
      }
      if (inFlightPostureChange || telemetry.busyAction != null) {
        return GateDecision(false, "reject_action_in_flight", userMessageDe = "Laufende Bewegung abwarten.")
      }
      if (telemetry.posture == Posture.UNKNOWN) {
        return GateDecision(false, "reject_unknown_state", userMessageDe = "Sitzstatus unbekannt – kein blinder Wechsel.")
      }
      if (telemetry.posture == Posture.FALLEN || telemetry.posture == Posture.LYING || telemetry.posture == Posture.DISABLED) {
        return GateDecision(false, "reject_unsafe_posture", userMessageDe = "Unsichere Haltung – zuerst prüfen.")
      }
      val targetSit = intent == Intent.SIT || intent == Intent.SLEEP
      if (targetSit && telemetry.posture == Posture.SITTING) {
        return GateDecision(false, "noop_already_at_target", userMessageDe = "Ich sitze schon.")
      }
      if (!targetSit && telemetry.posture == Posture.STANDING) {
        return GateDecision(false, "noop_already_at_target", userMessageDe = "Ich stehe schon.")
      }
      inFlightPostureChange = true
      lastCmd = intent to nowMs
      return GateDecision(
        allowed = true,
        actionCode = "send_sit_toggle",
        rpcMethod = "robot.do",
        rpcParams = mapOf("skill" to "sit_toggle"),
        userMessageDe = if (targetSit) "Setze mich hin." else "Stehe auf.",
      )
    }

    if (operatingLevel.level < OperatingLevel.SEATED_COMPANION.level) {
      return GateDecision(false, "reject_operating_level", userMessageDe = "Stufe 1: Kopfbewegungen gesperrt.")
    }

    lastCmd = intent to nowMs
    return when (intent) {
      Intent.LOOK_AT_USER -> GateDecision(true, "send_look_user", "robot.look", mapOf("x" to 1.0, "y" to 0.0, "z" to 0.85), "Ich schau dich an.")
      Intent.LOOK_LEFT -> GateDecision(true, "send_look_left", "robot.head", mapOf("neck_pitch" to -0.10, "head_pitch" to -0.25, "head_yaw" to 0.50, "head_roll" to 0.0), "Ich schau nach links.")
      Intent.LOOK_RIGHT -> GateDecision(true, "send_look_right", "robot.head", mapOf("neck_pitch" to -0.10, "head_pitch" to -0.25, "head_yaw" to -0.50, "head_roll" to 0.0), "Ich schau nach rechts.")
      Intent.NOD -> GateDecision(true, "send_nod", "robot.head", mapOf("neck_pitch" to 0.0, "head_pitch" to 0.22, "head_yaw" to 0.0, "head_roll" to 0.0), "Genickt.")
      Intent.SHAKE_NO -> GateDecision(true, "send_shake_no", "robot.head", mapOf("neck_pitch" to -0.10, "head_pitch" to -0.25, "head_yaw" to 0.35, "head_roll" to 0.0), "Kopf geschüttelt.")
      Intent.CURIOUS -> GateDecision(true, "send_curious", "robot.head", mapOf("neck_pitch" to -0.12, "head_pitch" to -0.32, "head_yaw" to 0.0, "head_roll" to 0.28), "Hm, spannend!")
      Intent.HAPPY -> GateDecision(true, "send_happy", "robot.sound", mapOf("tag" to "greet"), "Freu mich!")
      else -> GateDecision(false, "unhandled_intent")
    }
  }
}
