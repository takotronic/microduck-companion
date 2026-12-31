package org.microduck.companion.core

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Gemma4BenchmarkInstrumentedTest {

  @Test
  fun benchmarkCachedGemma4ModelsOnPixelTensorG6() = runBlocking {
    val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    val runner = LiteRtLmRunner(ctx)
    val models = runner.listCachedModels()
    assertTrue("Erwarte mindestens 1 gecachtes Gemma-4-.litertlm-Modell", models.isNotEmpty())

    // Diagnose Tensor G6 NPU backends on E2B if present
    models.firstOrNull { it.name.contains("Tensor_G6") }?.let { g6 ->
      for ((lbl, bk) in listOf(
        "GOOGLE_TENSOR" to Backend.GOOGLE_TENSOR(),
        "NPU_default" to Backend.NPU(),
        "NPU_vendor" to Backend.NPU("/vendor/lib64"),
        "NPU_system_ext" to Backend.NPU("/system_ext/lib64"),
      )) {
        try {
          val e = Engine(EngineConfig(modelPath = g6.file.absolutePath, backend = bk, cacheDir = ctx.cacheDir.absolutePath))
          e.initialize()
          Log.i("GEMMA4_BENCH", "DIAG $lbl on ${g6.name} -> INIT OK!")
          e.close()
        } catch (t: Throwable) {
          Log.i("GEMMA4_BENCH", "DIAG $lbl on ${g6.name} -> FAIL: ${t.message?.take(220)}")
        }
      }
    }

    val sys = "Du bist Microduck, ein neugieriges, liebenswertes Roboter-Haustier mit leichtem österreichischem Schmäh. Antworte in maximal 2 kurzen Sätzen auf Deutsch."
    val prompt = "Hallo Ente! Ich bin Alice und zeige dir mein blaues Lieblingshäferl."
    var anyOk = false

    try {
      for (m in models.sortedByDescending { it.name.contains("E4B") }) {
        val r1 = runner.generate(m.file, sys, prompt)
        Log.i("GEMMA4_BENCH", "COLD model=${m.name} ok=${r1.ok} backend=${r1.backendUsed} ttft=${r1.ttftMs}ms total=${r1.totalMs}ms reply=${r1.reply}")
        if (r1.ok) {
          anyOk = true
          val r2 = runner.generate(m.file, sys, "Sag nur die Zahl siebenundvierzig und ein kurzes Quak.")
          Log.i("GEMMA4_BENCH", "WARM model=${m.name} ok=${r2.ok} backend=${r2.backendUsed} ttft=${r2.ttftMs}ms total=${r2.totalMs}ms reply=${r2.reply}")
        }
      }
      assertTrue("Mindestens ein Gemma-4-Modell muss am Pixel 11 Pro XL erfolgreich antworten!", anyOk)
    } finally {
      runner.closeEngine()
    }
  }
}
