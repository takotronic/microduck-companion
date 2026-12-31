package org.microduck.companion.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class FaceAndLiveProtocolTest {

  private fun makeSyntheticFacePatch(seed: Int): IntArray {
    val rgb = IntArray(32 * 32 * 3)
    for (y in 0 until 32) {
      for (x in 0 until 32) {
        val idx = (y * 32 + x) * 3
        when (seed) {
          1 -> { // Alice synthetic pattern
            rgb[idx] = minOf(255, 40 + x * 6)
            rgb[idx + 1] = minOf(255, 30 + y * 5)
            rgb[idx + 2] = if (y < 12) 60 else 180
          }
          2 -> { // Bob synthetic pattern
            rgb[idx] = minOf(255, 220 - y * 4)
            rgb[idx + 1] = minOf(255, 180 - x * 3)
            rgb[idx + 2] = minOf(255, 90 + x * 4)
          }
          else -> { // Unknown checkerboard
            val v = if (((x / 4) + (y / 4)) % 2 == 0) 230 else 20
            rgb[idx] = v
            rgb[idx + 1] = 255 - v
            rgb[idx + 2] = v
          }
        }
      }
    }
    return rgb
  }

  @Test
  fun localFaceDescriptorRecognizesAliceAndBobAndRejectsStranger() {
    val vAlice = FaceDescriptorCodec.extractFromRgbPatch32(makeSyntheticFacePatch(1))
    val vBob = FaceDescriptorCodec.extractFromRgbPatch32(makeSyntheticFacePatch(2))
    val vStranger = FaceDescriptorCodec.extractFromRgbPatch32(makeSyntheticFacePatch(3))
    assertEquals(128, vAlice.size)

    val profiles = listOf(
      "Alice" to listOf(vAlice),
      "Bob" to listOf(vBob),
    )

    val hitA = FaceDescriptorCodec.match(vAlice, profiles, enabled = true, guestMode = false)
    assertEquals("recognized", hitA.status)
    assertEquals("Alice", hitA.personName)

    val hitB = FaceDescriptorCodec.match(vBob, profiles, enabled = true, guestMode = false)
    assertEquals("recognized", hitB.status)
    assertEquals("Bob", hitB.personName)

    val miss = FaceDescriptorCodec.match(vStranger, profiles, enabled = true, guestMode = false)
    assertEquals("unknown", miss.status)
    assertNull(miss.personName)

    val guestBlocked = FaceDescriptorCodec.match(vAlice, profiles, enabled = true, guestMode = true)
    assertEquals("disabled", guestBlocked.status)
  }

  @Test
  fun geminiLive1AndOpenAiRealtimeFramingMatchesSpec() {
    val setup = JSONObject(LiveProtocolCodec.buildGeminiSetup("gemini-live-1", "Du bist Microduck."))
    assertEquals("models/gemini-live-1", setup.getJSONObject("setup").getString("model"))
    val audioFrame = JSONObject(LiveProtocolCodec.buildGeminiAudioChunk("AAAA"))
    assertEquals("audio/pcm;rate=16000", audioFrame.getJSONObject("realtimeInput").getJSONObject("audio").getString("mimeType"))

    val fourZero = Base64.getEncoder().encodeToString(byteArrayOf(0, 0, 0, 0))
    val realPcm = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
    val geminiEvent = LiveProtocolCodec.parseServerJson(
      provider = LiveProvider.GEMINI_LIVE,
      rawJson = """
        {
          "serverContent": {
            "interrupted": true,
            "outputTranscription": {"text": "Hallo Alice!"},
            "modelTurn": {
              "parts": [
                {"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "$fourZero"}},
                {"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "$realPcm"}}
              ]
            }
          }
        }
      """.trimIndent(),
      decodeBase64 = { Base64.getDecoder().decode(it) },
    )
    assertTrue(geminiEvent.interrupted)
    assertEquals("Hallo Alice!", geminiEvent.modelTranscriptDelta)
    assertNotNull(geminiEvent.pcm24k)
    assertEquals(8, geminiEvent.pcm24k!!.size)

    val oaiSetup = JSONObject(LiveProtocolCodec.buildOpenAiSessionUpdate("Du bist Microduck."))
    assertEquals("session.update", oaiSetup.getString("type"))
    assertEquals("pcm16", oaiSetup.getJSONObject("session").getString("input_audio_format"))
    val oaiBarge = LiveProtocolCodec.parseServerJson(
      provider = LiveProvider.OPENAI_REALTIME,
      rawJson = """{"type":"input_audio_buffer.speech_started"}""",
      decodeBase64 = { Base64.getDecoder().decode(it) },
    )
    assertTrue(oaiBarge.interrupted)
    assertFalse(oaiBarge.ready)
  }
}
