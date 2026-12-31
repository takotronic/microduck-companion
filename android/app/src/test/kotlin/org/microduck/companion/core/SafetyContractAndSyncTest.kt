package org.microduck.companion.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mirrors shared/contract/test_vectors.json on the JVM for Android Kotlin core parity with Windows.
 */
class SafetyContractAndSyncTest {

  @Test
  fun deterministicSafetyCommandVectorsMatchSharedContract() {
    val cases = listOf(
      Triple("Stopp", InputSource.USER_VOICE, Intent.STOP to true),
      Triple("Aus!", InputSource.USER_VOICE, Intent.STOP to true),
      Triple("Bleib bitte stehen", InputSource.USER_VOICE, Intent.STOP to true),
      Triple("Sei still", InputSource.USER_VOICE, Intent.QUIET to true),
      Triple("Ruhe", InputSource.USER_VOICE, Intent.QUIET to true),
      Triple("Schlaf gut", InputSource.USER_VOICE, Intent.SLEEP to true),
      Triple("Sitz", InputSource.USER_VOICE, Intent.SIT to true),
      Triple("Setz di hin", InputSource.USER_VOICE, Intent.SIT to true),
      Triple("Steh auf bitte", InputSource.USER_VOICE, Intent.STAND to true),
      Triple("Ente, schau mich an", InputSource.USER_VOICE, Intent.LOOK_AT_USER to true),
      Triple("Schau nach links", InputSource.USER_VOICE, Intent.LOOK_LEFT to true),
      Triple("Schau nach rechts", InputSource.USER_VOICE, Intent.LOOK_RIGHT to true),
      Triple("Nick einmal", InputSource.USER_VOICE, Intent.NOD to true),
      Triple("Sag nein", InputSource.USER_VOICE, Intent.SHAKE_NO to true),
      Triple("Freu dich", InputSource.USER_VOICE, Intent.HAPPY to true),
      Triple("Sei neugierig", InputSource.USER_VOICE, Intent.CURIOUS to true),
      Triple("Quak", InputSource.USER_VOICE, Intent.QUACK to true),
      Triple("Setz dich nicht", InputSource.USER_VOICE, Intent.NONE to false),
      Triple("Bitte nicht hinsetzen", InputSource.USER_VOICE, Intent.NONE to false),
      Triple("Steh nicht auf", InputSource.USER_VOICE, Intent.NONE to false),
      Triple("Was bedeutet Sitz?", InputSource.USER_VOICE, Intent.NONE to false),
      Triple("Sag einmal Steh auf", InputSource.USER_VOICE, Intent.NONE to false),
      Triple("Er hat gesagt Sitz", InputSource.USER_VOICE, Intent.NONE to false),
      Triple("Sitz", InputSource.DUCK_ECHO, Intent.NONE to false),
      Triple("Steh auf", InputSource.CAMERA_OCR, Intent.NONE to false),
      Triple("Sitz", InputSource.BACKGROUND_SPEECH, Intent.NONE to false),
      Triple("Sitz", InputSource.LLM_OUTPUT, Intent.NONE to false),
    )

    for ((text, source, expected) in cases) {
      val parsed = SafetyParser.parse(text, source)
      assertEquals("Intent mismatch for '$text' ($source)", expected.first, parsed.intent)
      assertEquals("Bypass mismatch for '$text' ($source)", expected.second, parsed.mustBypassLlm)
    }
  }

  @Test
  fun sitToggleSafetyGatekeeperVectors() {
    val now = 1_000_000L
    fun check(intent: Intent, posture: Posture, level: OperatingLevel, motors: Boolean, expected: String) {
      val gate = SafetyGatekeeper()
      if (level.level >= 3) {
        assertTrue(gate.setOperatingLevel(level, floorConfirmed = true, gamepadReady = true).first)
      } else {
        gate.setOperatingLevel(level)
      }
      val tel = RobotTelemetry(
        connected = true,
        posture = posture,
        motorsEnabled = motors,
        batteryPct = 80,
        motorTempC = 40f,
        lastUpdatedMs = now,
      )
      assertEquals(expected, gate.evaluate(intent, tel, now).actionCode)
    }

    check(Intent.SIT, Posture.STANDING, OperatingLevel.SUPERVISED_PLAY, true, "send_sit_toggle")
    check(Intent.SIT, Posture.SITTING, OperatingLevel.SUPERVISED_PLAY, true, "noop_already_at_target")
    check(Intent.STAND, Posture.SITTING, OperatingLevel.SUPERVISED_PLAY, true, "send_sit_toggle")
    check(Intent.STAND, Posture.STANDING, OperatingLevel.SUPERVISED_PLAY, true, "noop_already_at_target")
    check(Intent.SIT, Posture.UNKNOWN, OperatingLevel.SUPERVISED_PLAY, true, "reject_unknown_state")
    check(Intent.STAND, Posture.FALLEN, OperatingLevel.SUPERVISED_PLAY, true, "reject_unsafe_posture")
    check(Intent.SIT, Posture.STANDING, OperatingLevel.DIAGNOSTIC, true, "reject_operating_level")
    check(Intent.SIT, Posture.STANDING, OperatingLevel.SEATED_COMPANION, true, "reject_operating_level")
    check(Intent.SIT, Posture.STANDING, OperatingLevel.SUPERVISED_PLAY, false, "reject_motors_unavailable")
  }

  @Test
  fun protectedWordsAndPetGamesAndMouthEnvelope() {
    assertFalse(SafetyParser.validateCustomRoutine("Stopp", listOf("nod")).first)
    assertFalse(SafetyParser.validateCustomRoutine("Professor", listOf("head_tilt", "nod", "quack", "happy")).first)
    assertTrue(SafetyParser.validateCustomRoutine("Professor", listOf("head_tilt", "nod")).first)

    val pet = PetStateMachine()
    val t0 = 10_000_000L
    assertNotNull(pet.onPersonSeen(t0, 14, "Alice"))
    assertNull(pet.onPersonSeen(t0 + 20_000L, 14, "Alice"))
    assertFalse(pet.canInitiateSpeech(t0 + 900_000L, 23))
    pet.onRejection(t0 + 900_000L)
    assertFalse(pet.canInitiateSpeech(t0 + 900_000L + 600_000L, 15))

    val games = DuckGames()
    assertTrue(games.startWhatsMissing(listOf("Häferl", "Schlüssel", "Stift")).contains("Häferl"))
    assertTrue(games.evaluateWhatsMissing(listOf("Häferl", "Stift")).contains("Schlüssel"))
    assertTrue(games.startFindMug("Lieblingshäferl", "links").contains("links"))
    assertTrue(games.feedbackFindMug(true).contains("gemerkt"))
    assertTrue(games.startCopyMe(seed = 7).contains("Runde 1"))
    assertTrue(games.submitCopyMe(true).contains("Nächste Folge"))

    val loudPcm = ByteArray(9600) { if (it % 2 == 1) 0x40 else 0x00 }
    val env = DuckLanAudioClient.computeMouthEnvelope(loudPcm)
    assertTrue(env.all { it in 0f..0.75f })
    assertEquals(0f, env.last(), 0.0001f)
  }
}
