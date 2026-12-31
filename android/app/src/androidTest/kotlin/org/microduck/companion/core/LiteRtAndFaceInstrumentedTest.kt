package org.microduck.companion.core

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiteRtAndFaceInstrumentedTest {

  @Test
  fun liteRtLmSdkLinkedAndFaceProfileLocalStorageVerifiedOnPixel() {
    val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    val runner = LiteRtLmRunner(ctx)
    assertTrue("LiteRT-LM 0.21.0 Engine SDK must be linked on Pixel", runner.isRuntimeLinked())

    val faceRec = LocalFaceRecognizer(ctx)
    assertTrue("SFace 128-D ONNX Runtime must initialize on Pixel Tensor G6", faceRec.isSfaceReady())
    faceRec.close()

    // Verify local-only person vector storage & export exclusion on real SQLite
    val db = MicroduckMemoryDb(ctx, embeddingModelVersion = "face-128d-v1")
    try {
      val patchA = IntArray(32 * 32 * 3) { i -> (i * 7) % 256 }
      val patchB = IntArray(32 * 32 * 3) { i -> (255 - (i * 11) % 256) }
      val vA = FaceDescriptorCodec.extractFromRgbPatch32(patchA)
      val vB = FaceDescriptorCodec.extractFromRgbPatch32(patchB)

      db.appendPersonVectors("test-alice", "Alice", true, listOf(vA))
      db.appendPersonVectors("test-bob", "Bob", true, listOf(vB))
      val profiles = db.loadConsentedPersonVectors()
      val matchA = FaceDescriptorCodec.match(vA, profiles, enabled = true, guestMode = false)
      assertEquals("recognized", matchA.status)
      assertEquals("Alice", matchA.personName)

      // Export bundle MUST never leak person_profiles
      val env = db.exportEncrypted("geheim123")
      val decoded = EncryptedSyncCodec.decrypt(env, "geheim123")
      assertTrue(!decoded.has("person_profiles"))

      // Verify Gemini Live 1 & OpenAI Realtime protocol framing on real Pixel ART
      val gSetup = org.json.JSONObject(LiveProtocolCodec.buildGeminiSetup("gemini-live-1", "Du bist Microduck."))
      assertEquals("models/gemini-live-1", gSetup.getJSONObject("setup").getString("model"))
      val oSetup = org.json.JSONObject(LiveProtocolCodec.buildOpenAiSessionUpdate("Du bist Microduck."))
      assertEquals("session.update", oSetup.getString("type"))
    } finally {
      db.deletePerson("test-alice")
      db.deletePerson("test-bob")
      db.close()
    }
  }
}
