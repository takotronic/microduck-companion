package org.microduck.companion.core

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real on-device Pixel 11 Pro XL instrumentation tests:
 *  1. German offline TextToSpeech synthesis to PCM WAV in RAM (temp file deleted immediately)
 *  2. SQLite persistence + AES-256-GCM encrypted .mduck round-trip + tombstone non-resurrection
 *  3. Android Keystore robot setup-code encryption (excluded from export)
 */
@RunWith(AndroidJUnit4::class)
class OfflineTtsAndDbInstrumentedTest {

  @Test
  fun pixelOfflineGermanTtsSynthesizesWavInRam() = runBlocking {
    val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    val tts = OfflineGermanTts(ctx)
    try {
      val (wavCold, coldRes) = tts.synthesizeOfflineWav("Siebenundvierzig.")
      val (wavWarm, warmRes) = tts.synthesizeOfflineWav("Das Häferl ist blau.")
      Log.i("MicroduckTtsBench", "COLD: ${coldRes.detail} | offline=${coldRes.offlineOnly}")
      Log.i("MicroduckTtsBench", "WARM: ${warmRes.detail} | offline=${warmRes.offlineOnly}")
      assertTrue("Cold TTS failed: ${coldRes.detail}", coldRes.ok && wavCold != null && wavCold.size > 1000)
      assertTrue("Warm TTS failed: ${warmRes.detail}", warmRes.ok && wavWarm != null && wavWarm.size > 1000)
      val env = DuckLanAudioClient.computeMouthEnvelope(wavWarm!!.copyOfRange(44, wavWarm.size))
      assertEquals(0f, env.last(), 0.0001f)
    } finally {
      tts.shutdown()
    }
  }

  @Test
  fun pixelSqliteSyncTombstoneAndKeystoreWorkOffline() {
    val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    val testDbName = "microduck_test_memory.db"
    ctx.deleteDatabase(testDbName)
    val db = MicroduckMemoryDb(ctx, dbName = testDbName)
    try {
      db.upsertRoutine("r-prof", "Professor", listOf("head_tilt", "nod"))
      db.upsertObject("o-mug", "Mein Lieblingshäferl", "tasse", listOf(listOf(0.1, 0.2, 0.9)))
      db.registerPerson("p-alice", "Alice", true, listOf(listOf(1.0, 0.0, 0.0)))

      val bundle1 = db.exportEncrypted("geheim123")
      val decrypted = EncryptedSyncCodec.decrypt(bundle1, "geheim123")
      assertFalse("Biometric profiles must NEVER be exported", decrypted.has("person_profiles"))

      // Delete routine -> tombstone prevents resurrection on older bundle re-import
      Thread.sleep(25)
      assertTrue(db.deleteRoutine("r-prof"))
      assertEquals(0, db.listRoutines().size)
      db.applyEncryptedImport(bundle1, "geheim123")
      assertEquals("Deleted routine must not resurrect!", 0, db.listRoutines().size)

      // Keystore setup code & OpenAI/Gemini API key round-trip
      val ks = KeystoreCredentialStore(ctx)
      ks.clearAll()
      ks.savePairing("duck-test", "10.0.0.42", "md1:duck-test:" + "a".repeat(64))
      assertTrue(ks.hasSetupCode())
      assertEquals("md1:duck-test:" + "a".repeat(64), ks.loadSetupCode())
      ks.saveApiKey("gemini", "TEST-GEMINI-KEY-PIXEL-123456")
      ks.saveApiKey("openai", "sk-pixel-test-987654321")
      assertTrue(ks.hasApiKey("gemini") && ks.hasApiKey("openai"))
      assertEquals("TEST-GEMINI-KEY-PIXEL-123456", ks.loadApiKey("gemini"))
      assertEquals("sk-pixel-test-987654321", ks.loadApiKey("openai"))
      ks.clearAll()
    } finally {
      db.close()
      ctx.deleteDatabase("microduck_test_memory.db")
    }
  }
}
